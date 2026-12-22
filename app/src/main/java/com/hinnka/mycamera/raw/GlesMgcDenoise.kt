package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.util.Half
import com.hinnka.mycamera.processor.GlesGraphicsShaderSources
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * Unified GPU runner for MGC 9.6.080 V24 full-resolution denoise:
 * - Pecan luma pyramid (`GlesMgcLumaDenoiseShaders`, single-channel `R16I`)
 * - Chroma pyramid + optional low-frequency chroma branch & chroma median filter
 *   (`GlesMgcChromaDenoiseShaders`, `RGBA16I`)
 *
 * Follows GCam ProcessRaw's exact stage ordering:
 * 1. `rgbToYuv` (shared `initYuv`, `R16I` for luma-only, otherwise `RGBA16I`) and
 *    `strengthMap` (shared `strengthTex`, `RGBA16UI`).
 * 2. Optional Pecan luma pyramid on `initYuv.r` with pre-MeasureMoire `strengthTex`, writing level 0
 *    either to `R16I` (luma-only) or `RGBA16I` `[denoisedY, initCb, initCr, 0]` (luma+chroma).
 * 3. Optional MeasureMoire reads the original `initYuv.r` and writes a separate strength map for chroma.
 * 4. Optional full-resolution and low-frequency chroma pyramids on `[denoisedY (or initY), Cb, Cr]`.
 * 5. Single-pass `applyDenoiseDelta` adding luma and/or chroma deltas back onto linear `RGBA16F`.
 *
 * Passes submit in order on the current context and share one framebuffer. Temporary textures
 * are retired at their last consumer. The last chroma pass can write into the original YUV
 * allocation once reconstruction has finished reading it.
 */
internal class GlesMgcDenoise {
    private data class PoolKey(val format: Int, val width: Int, val height: Int)

    private val programs = HashMap<String, Int>()
    private val uniformLocations = HashMap<Int, MutableMap<String, Int>>()
    private val validatedTargets = HashSet<Int>()
    private val texturePool = HashMap<PoolKey, ArrayDeque<Int>>()
    private val textureKeys = HashMap<Int, PoolKey>()
    private var pooledExtentWidth = 0
    private var pooledExtentHeight = 0
    private var renderFramebuffer = 0
    private var attachedTexture = 0
    private var placeholderU16Texture = 0
    private var placeholderF32Texture = 0
    private var placeholderI16Texture = 0

    /** Sparse, bounded readback of the actual FinishRaw input, before either filter. */
    fun observeRawStackNoise(
        source: Int,
        width: Int,
        height: Int,
        metadata: RawMetadata,
        timing: MgcDenoiseTiming,
    ): MgcRawStackNoiseObservation? {
        val tileSize = 8
        if (width < tileSize || height < tileSize) return null
        val gridWidth = minOf(64, width / tileSize)
        val gridHeight = minOf(64, height / tileSize)
        val scratch = ScratchTextures(usePool = false)
        try {
            timing.measure("noiseTileSubmit") {
                val destination = scratch.allocate(GLES30.GL_RGBA32UI, gridWidth, gridHeight, "MGC RAW noise tiles")
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
                GLES30.glDisable(GLES30.GL_BLEND)
                draw("rawNoiseTiles", destination, gridWidth, gridHeight) { p ->
                    bindTexture(p, "uSource", 0, source)
                    GLES30.glUniform2i(loc(p, "uInputSize"), width, height)
                    GLES30.glUniform2i(loc(p, "uTileGrid"), gridWidth, gridHeight)
                    val wb = MgcFullResolutionDenoise.normalizedRgbWhiteBalance(metadata.whiteBalanceGains)
                    val exposureGain = MgcFullResolutionDenoise.resolveDenoiseExposureGain(metadata)
                    val effectiveWb = if (exposureGain == 1f) wb else FloatArray(3) { wb[it] * exposureGain }
                    GLES30.glUniform3fv(loc(p, "uWhiteBalance"), 1, effectiveWb, 0)
                }
            }
            val wordCount = gridWidth * gridHeight * 4
            val readback = ByteBuffer.allocateDirect(wordCount * Int.SIZE_BYTES)
                .order(ByteOrder.nativeOrder()).asIntBuffer()
            timing.awaitGpu("noiseTileGpuBoundary", ::checkGlError)
            timing.measure("noiseReadback") {
                GLES30.glReadPixels(
                    0, 0, gridWidth, gridHeight, GLES30.GL_RGBA_INTEGER, GLES30.GL_UNSIGNED_INT, readback,
                )
                checkGlError("RAW stack noise observation")
            }
            val tiles = timing.measure("noiseDecode", trackThreadCpu = true) {
                val samples = IntArray(wordCount)
                // Android's direct buffer has a native call for each scalar get.
                readback.get(samples)
                decodeRawStackNoise(samples, gridWidth, gridHeight, width, height, metadata)
            }
            return timing.measure("noiseFit", trackThreadCpu = true) {
                MgcRawStackNoiseObservation.fit(tiles)
            }
        } finally {
            resetBindings()
            scratch.close()
        }
    }

    private fun decodeRawStackNoise(
        samples: IntArray,
        gridWidth: Int,
        gridHeight: Int,
        width: Int,
        height: Int,
        metadata: RawMetadata,
    ): MgcRawStackNoiseObservation.Tiles {
        val strength = metadata.mgcSpatialStrengthMap?.takeIf {
            it.width == (width + 3) / 4 && it.height == (height + 3) / 4 &&
                it.q8.size == it.width * it.height
        }
        val lensWidth = metadata.lensShadingMapWidth
        val lensHeight = metadata.lensShadingMapHeight
        val lens = metadata.lensShadingMap?.takeIf {
            lensWidth > 0 && lensHeight > 0 && it.size.toLong() == lensWidth.toLong() * lensHeight * 4
        }
        val lensGrid = lensShadingGridTransform(metadata.lensShadingMapGrid, lensWidth, lensHeight, width, height)
        val centerXs = IntArray(gridWidth) { x -> ((2 * x + 1) * width / (2 * gridWidth)).coerceIn(4, width - 4) }
        val tiles = MgcRawStackNoiseObservation.Tiles(gridWidth * gridHeight)
        val variance = FloatArray(3)
        val differenceVariance = FloatArray(3)
        for (y in 0 until gridHeight) {
            val centerY = ((2 * y + 1) * height / (2 * gridHeight)).coerceIn(4, height - 4)
            val lensY = if (lens != null) {
                (centerY * lensGrid[1] + lensGrid[3]).coerceIn(0f, lensHeight - 1f)
            } else 0f
            for (x in 0 until gridWidth) {
                val offset = (y * gridWidth + x) * 4
                val mean = Float.fromBits(samples[offset + 3]) / 16383f
                if (!mean.isFinite() || mean <= 0f) continue
                val centerX = centerXs[x]
                val q8 = strength?.let { it.q8[(centerY / 4) * it.width + centerX / 4].toInt() and 0xffff }
                    ?: 256
                if (q8 == 0) continue
                val gain = if (lens != null) {
                    val lensX = (centerX * lensGrid[0] + lensGrid[2]).coerceIn(0f, lensWidth - 1f)
                    sampleLensLumaGain(lens, lensWidth, lensHeight, lensX, lensY)
                } else 1f
                val signal = mean / gain
                if (!signal.isFinite() || signal <= 0f) continue
                val varianceScale = (256f / q8) / (16383f * 16383f * gain * gain)
                for (channel in 0..2) {
                    val packed = samples[offset + channel]
                    val sigma = Half.toFloat(packed.toShort())
                    val diffSigma = Half.toFloat((packed ushr 16).toShort())
                    variance[channel] = sigma * sigma * varianceScale
                    differenceVariance[channel] = diffSigma * diffSigma * varianceScale
                }
                if (variance.all(Float::isFinite) && differenceVariance.all(Float::isFinite)) {
                    tiles.add(signal, variance, differenceVariance)
                }
            }
        }
        return tiles
    }

    private fun sampleLensLumaGain(lens: FloatArray, width: Int, height: Int, x: Float, y: Float): Float {
        fun luma(ix: Int, iy: Int): Float {
            val index = (iy * width + ix) * 4
            return 0.2126f * lens[index] + 0.3576f * (lens[index + 1] + lens[index + 2]) +
                0.0722f * lens[index + 3]
        }
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val fx = x - x0
        val fy = y - y0
        val top = luma(x0, y0) * (1f - fx) + luma(x1, y0) * fx
        val bottom = luma(x0, y1) * (1f - fx) + luma(x1, y1) * fx
        return top * (1f - fy) + bottom * fy
    }

    fun render(
        source: Int,
        target: Int,
        width: Int,
        height: Int,
        globalOriginX: Int,
        globalOriginY: Int,
        fullWidth: Int,
        fullHeight: Int,
        config: MgcFullResolutionDenoise.GpuDenoiseConfig,
        bitmapStrengthTexture: Int = 0,
    ) {
        val lumaConfig = config.luma
        val chromaConfig = config.chroma
        require(lumaConfig != null || chromaConfig != null) {
            "GlesMgcDenoise requires at least luma or chroma config"
        }
        require(width > 0 && height > 0 && source != 0 && target != 0 && source != target)
        require(config.whiteBalance.size == 3 && config.whiteBalance.all { it.isFinite() && it > 0f })

        val wholeImage = globalOriginX == 0 && globalOriginY == 0 &&
            width == fullWidth && height == fullHeight
        require(bitmapStrengthTexture == 0 ||
            (wholeImage && config.spatialStrengthQ8 == null && config.lensShadingMap == null)
        )
        val lowFreqLog2 = chromaConfig?.lowFrequencyLog2 ?: 0
        val runLowFreq = lowFreqLog2 in 1..2 && wholeImage
        val paddedW = roundUp(width, 128)
        val paddedH = roundUp(height, 16)
        val strengthW = paddedW / 4
        val strengthH = paddedH / 4
        val halo = maxOf(
            if (lumaConfig != null) GlesMgcLumaDenoiseShaders.RECON_HALO else 0,
            if (chromaConfig != null) GlesMgcChromaDenoiseShaders.RECON_HALO else 0,
            if (config.measureMoireEnabled) GlesMgcMeasureMoireShaders.SCORE_HALO else 0,
        )
        val limits = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limits, 0)
        require(maxOf(paddedW, paddedH) + 2 * halo <= limits[0]) {
            "MGC denoise padded extent ${paddedW}x$paddedH with $halo-pixel halo exceeds GL_MAX_TEXTURE_SIZE=${limits[0]}"
        }

        val lumaParams = lumaConfig?.let {
            MgcLumaNoiseModel.buildPyramidParams(
                noise = it.q14Noise,
                responseOffset = config.responseOffset,
                responseCosineOffset = config.responseCosineOffset,
                strength = it.strength,
                outlierDistance = it.outlierDistance,
                revertFactor = it.revertFactor,
            )
        }
        val chromaFullParams = chromaConfig?.let {
            MgcChromaNoiseModel.buildPyramidParams(
                noise = it.q14Noise,
                responseOffset = config.responseOffset,
                responseCosineOffset = config.responseCosineOffset,
                strength = it.strength,
                outlierThreshold = it.outlierThreshold,
            )
        }
        val chromaLowParams = chromaConfig?.takeIf { runLowFreq }?.let {
            val lowNoise = MgcChromaNoiseModel.boxDownsample(it.q14Noise, lowFreqLog2)
            MgcChromaNoiseModel.buildPyramidParams(
                noise = lowNoise,
                responseOffset = config.responseOffset,
                responseCosineOffset = config.responseCosineOffset,
                strength = it.strength,
                outlierThreshold = it.outlierThreshold,
            )
        }

        if (textureKeys.isNotEmpty() &&
            (paddedW != pooledExtentWidth || paddedH != pooledExtentHeight)
        ) {
            clearPool()
        }
        pooledExtentWidth = paddedW
        pooledExtentHeight = paddedH
        val scratch = ScratchTextures(usePool = true)
        var renderFailed = false
        val startNs = System.nanoTime()
        var initEndNs = startNs
        var lumaEndNs = startNs
        var moireEndNs = startNs
        var chromaEndNs = startNs
        var lowFreqEndNs = startNs
        try {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glDisable(GLES30.GL_BLEND)
            ensurePlaceholders()
            // 1. Convert source RGBA16F -> padded Q14 S16 Y or YUV.
            val yuvFormat = if (chromaConfig != null) GLES30.GL_RGBA16I else GLES30.GL_R16I
            // When luma writes its own YUV output, the initial YUV storage can become the
            // chroma reconstruction target. Only its logical extent is used until then.
            val chromaReconHalo = if (lumaConfig != null && chromaConfig != null) {
                GlesMgcChromaDenoiseShaders.RECON_HALO
            } else 0
            val initYuv = scratch.allocate(
                yuvFormat, paddedW + 2 * chromaReconHalo, paddedH + 2 * chromaReconHalo,
                "MGC denoise init YUV",
            )
            draw("rgbToYuv", initYuv, paddedW, paddedH) { p ->
                bindTexture(p, "uSource", 0, source)
                GLES30.glUniform2i(loc(p, "uSourceMax"), width - 1, height - 1)
                GLES30.glUniform3fv(loc(p, "uWhiteBalance"), 1, config.whiteBalance, 0)
            }

            // 2. Build 3-channel Q8 strength map (RGBA16UI, strengthW x strengthH)
            var strengthTex = scratch.allocate(GLES30.GL_RGBA16UI, strengthW, strengthH, "MGC denoise strength")
            if (bitmapStrengthTexture != 0) {
                draw("bitmapStrengthMap", strengthTex, strengthW, strengthH) { p ->
                    bindTexture(p, "uBitmapStrength", 0, bitmapStrengthTexture)
                    GLES30.glUniform2i(loc(p, "uLogicalMax"), (width - 1) / 4, (height - 1) / 4)
                }
            } else {
                val baseTex = if (config.spatialStrengthQ8 != null &&
                    config.spatialStrengthWidth > 0 && config.spatialStrengthHeight > 0
                ) {
                    scratch.allocate(
                        GLES30.GL_R16UI, config.spatialStrengthWidth, config.spatialStrengthHeight,
                        "MGC denoise base strength",
                    ).also {
                        uploadR16ui(it, config.spatialStrengthWidth, config.spatialStrengthHeight, config.spatialStrengthQ8)
                    }
                } else 0
                val lscTex = if (config.lensShadingMap != null &&
                    config.lensWidth > 0 && config.lensHeight > 0
                ) {
                    scratch.allocate(
                        GLES30.GL_RGBA32F, config.lensWidth, config.lensHeight, "MGC denoise LSC",
                    ).also {
                        uploadRgba32f(it, config.lensWidth, config.lensHeight, config.lensShadingMap)
                    }
                } else 0
                val lensGrid = lensShadingGridTransform(
                    config.lensShadingMapGrid, config.lensWidth, config.lensHeight, fullWidth, fullHeight,
                )
                draw("strengthMap", strengthTex, strengthW, strengthH) { p ->
                    bindTexture(p, "uBaseStrength", 0, if (baseTex != 0) baseTex else placeholderU16Texture)
                    bindTexture(p, "uLensShading", 1, if (lscTex != 0) lscTex else placeholderF32Texture)
                    GLES30.glUniform1i(loc(p, "uHasBaseStrength"), if (baseTex != 0) 1 else 0)
                    GLES30.glUniform1i(loc(p, "uHasLensShading"), if (lscTex != 0) 1 else 0)
                    GLES30.glUniform2i(loc(p, "uLocalMax"), width - 1, height - 1)
                    GLES30.glUniform2i(loc(p, "uGlobalOrigin"), globalOriginX, globalOriginY)
                    GLES30.glUniform2i(
                        loc(p, "uBaseMax"),
                        maxOf(config.spatialStrengthWidth - 1, 0),
                        maxOf(config.spatialStrengthHeight - 1, 0),
                    )
                    GLES30.glUniform2i(
                        loc(p, "uLensMax"),
                        maxOf(config.lensWidth - 1, 0),
                        maxOf(config.lensHeight - 1, 0),
                    )
                    GLES30.glUniform4fv(loc(p, "uLensGridScaleOffset"), 1, lensGrid, 0)
                }
                scratch.discard(baseTex)
                scratch.discard(lscTex)
            }
            initEndNs = System.nanoTime()

            // 3. Optional Pecan 4-level luma pyramid (uses pre-MeasureMoire strengthTex).
            // When chroma is also enabled, level 0 writes RGBA16I [denoisedY, initCb, initCr, 0]
            // so ChromaDenoise sees clean Pecan luma directly with zero extra merge pass.
            var lumaOutTex = 0
            if (lumaParams != null) {
                lumaOutTex = scratch.allocate(yuvFormat, paddedW, paddedH, "MGC luma denoised")
                runLumaPyramid(
                    scratch = scratch,
                    inputTex = initYuv,
                    outputTex = lumaOutTex,
                    width = paddedW,
                    height = paddedH,
                    strengthTex = strengthTex,
                    strengthW = strengthW,
                    strengthH = strengthH,
                    params = lumaParams,
                )
            }
            lumaEndNs = System.nanoTime()
            moireEndNs = lumaEndNs

            // 4. Optional chroma denoise (+ MeasureMoire on raw initYuv.r, + low-frequency branch)
            var finalYuvTex = lumaOutTex
            var lowCorrection = placeholderI16Texture
            var lowW = 1
            var lowH = 1
            if (chromaConfig != null && chromaFullParams != null) {
                if (config.measureMoireEnabled) {
                    val moireStrength = scratch.allocate(
                        GLES30.GL_RGBA16UI, strengthW, strengthH, "MGC MeasureMoire strength",
                    )
                    runMeasureMoire(scratch, initYuv, strengthTex, moireStrength, paddedW, paddedH)
                    scratch.discard(strengthTex)
                    strengthTex = moireStrength
                }
                moireEndNs = System.nanoTime()

                val chromaInputTex = if (lumaOutTex != 0) lumaOutTex else initYuv
                runChromaPyramid(
                    scratch = scratch,
                    inputTex = chromaInputTex,
                    // Level 0 finishes reading its input during reconstruction, before the
                    // final bilateral pass writes the result back into that allocation.
                    outputTex = chromaInputTex,
                    width = paddedW,
                    height = paddedH,
                    strengthTex = strengthTex,
                    strengthW = strengthW,
                    strengthH = strengthH,
                    log2StrengthDecimation = 2,
                    params = chromaFullParams,
                    reconstructionScratch = if (lumaOutTex != 0) initYuv else 0,
                )
                finalYuvTex = chromaInputTex
                chromaEndNs = System.nanoTime()
                lowFreqEndNs = chromaEndNs

                if (chromaLowParams != null) {
                    lowW = paddedW shr lowFreqLog2
                    lowH = paddedH shr lowFreqLog2
                    // Only this branch needs extra padding to halve the low-resolution grid three times.
                    val lowPaddedW = roundUp(lowW, 8)
                    val lowPaddedH = roundUp(lowH, 8)
                    val lowInput = scratch.allocate(GLES30.GL_RGBA16I, lowPaddedW, lowPaddedH, "MGC chroma low input")
                    draw("boxDownsample", lowInput, lowPaddedW, lowPaddedH) { p ->
                        bindTexture(p, "uInput", 0, finalYuvTex)
                        GLES30.glUniform2i(loc(p, "uInputMax"), lowW - 1, lowH - 1)
                        GLES30.glUniform1i(loc(p, "uLog2Factor"), lowFreqLog2)
                    }
                    var medianTex = 0
                    if (chromaConfig.chromaMedianFilterType in 1..2) {
                        medianTex = scratch.allocate(
                            GLES30.GL_RGBA16I, lowPaddedW, lowPaddedH, "MGC chroma low median",
                        )
                        draw("chromaMedian", medianTex, lowPaddedW, lowPaddedH) { p ->
                            bindTexture(p, "uInput", 0, lowInput)
                            GLES30.glUniform2i(loc(p, "uMax"), lowW - 1, lowH - 1)
                            GLES30.glUniform1i(loc(p, "uFilterType"), chromaConfig.chromaMedianFilterType)
                        }
                    }
                    lowCorrection = scratch.allocate(GLES30.GL_RG32I, lowPaddedW, lowPaddedH, "MGC chroma low correction")
                    runChromaPyramid(
                        scratch = scratch,
                        inputTex = if (medianTex != 0) medianTex else lowInput,
                        outputTex = lowCorrection,
                        lowBaseline = lowInput,
                        width = lowPaddedW,
                        height = lowPaddedH,
                        strengthTex = strengthTex,
                        strengthW = strengthW,
                        strengthH = strengthH,
                        log2StrengthDecimation = 2 - lowFreqLog2,
                        params = chromaLowParams,
                    )
                    scratch.discard(medianTex)
                    scratch.discard(lowInput)
                    lowFreqEndNs = System.nanoTime()
                }
            } else {
                scratch.discard(initYuv)
                chromaEndNs = lumaEndNs
                lowFreqEndNs = lumaEndNs
            }
            scratch.discard(strengthTex)

            // 5. Apply luma and/or chroma delta (+ low-frequency chroma correction) onto source RGBA16F
            val invWb = floatArrayOf(
                1f / config.whiteBalance[0],
                1f / config.whiteBalance[1],
                1f / config.whiteBalance[2],
            )
            draw("applyDenoiseDelta", target, width, height) { p ->
                bindTexture(p, "uSource", 0, source)
                bindTexture(p, "uFinalYuv", 1, finalYuvTex)
                bindTexture(p, "uLowCorrection", 2, lowCorrection)
                GLES30.glUniform3fv(loc(p, "uWhiteBalance"), 1, config.whiteBalance, 0)
                GLES30.glUniform1i(loc(p, "uApplyLuma"), if (lumaConfig != null) 1 else 0)
                GLES30.glUniform1i(loc(p, "uApplyChroma"), if (chromaConfig != null) 1 else 0)
                GLES30.glUniform1i(loc(p, "uApplyLowFreq"), if (runLowFreq) 1 else 0)
                GLES30.glUniform2i(loc(p, "uLowMax"), lowW - 1, lowH - 1)
                GLES30.glUniform1f(loc(p, "uLowFactor"), (1 shl lowFreqLog2).toFloat())
                GLES30.glUniform3fv(loc(p, "uInvWhiteBalance"), 1, invWb, 0)
                GLES30.glUniform1i(
                    loc(p, "uHighlightGuard"),
                    if (config.denoiseExposureGain > 1f) 1 else 0,
                )
            }

            checkGlError("passes")
            val endNs = System.nanoTime()
            PLog.d(
                TAG,
                "MGC denoise phases size=${width}x$height padded=${paddedW}x$paddedH " +
                    "expGain=${config.denoiseExposureGain} " +
                    "poolReused=${scratch.reusedCount} poolAllocated=${scratch.allocatedCount} " +
                    "initMs=${(initEndNs - startNs) / 1_000_000L} " +
                    "lumaMs=${(lumaEndNs - initEndNs) / 1_000_000L} " +
                    "moireMs=${(moireEndNs - lumaEndNs) / 1_000_000L} " +
                    "chromaMs=${(chromaEndNs - moireEndNs) / 1_000_000L} " +
                    "lowFreqMs=${(lowFreqEndNs - chromaEndNs) / 1_000_000L} " +
                    "applyMs=${(endNs - lowFreqEndNs) / 1_000_000L}",
            )
        } catch (error: Throwable) {
            renderFailed = true
            throw error
        } finally {
            resetBindings()
            scratch.close()
            if (renderFailed) clearPool()
        }
    }

    private fun lensShadingGridTransform(
        grid: FloatArray?,
        lensWidth: Int,
        lensHeight: Int,
        fullWidth: Int,
        fullHeight: Int,
    ): FloatArray {
        if (grid == null || grid.size < 4) {
            // Camera2 samples the lens map at full-image UV with GL_LINEAR texel centers.
            return floatArrayOf(
                lensWidth.toFloat() / fullWidth,
                lensHeight.toFloat() / fullHeight,
                -0.5f,
                -0.5f,
            )
        }
        // DNG stores the grid in coordinates normalized to the GainMap bounds.
        val left = grid.getOrElse(4) { 0f }
        val top = grid.getOrElse(5) { 0f }
        val boundsWidth = (grid.getOrElse(6) { fullWidth.toFloat() } - left).coerceAtLeast(1f)
        val boundsHeight = (grid.getOrElse(7) { fullHeight.toFloat() } - top).coerceAtLeast(1f)
        val spacingX = grid[2].coerceAtLeast(1e-8f)
        val spacingY = grid[3].coerceAtLeast(1e-8f)
        val scaleX = 1f / (boundsWidth * spacingX)
        val scaleY = 1f / (boundsHeight * spacingY)
        return floatArrayOf(
            scaleX,
            scaleY,
            -left * scaleX - grid[0] / spacingX,
            -top * scaleY - grid[1] / spacingY,
        )
    }

    private fun runMeasureMoire(
        scratch: ScratchTextures,
        yuv: Int,
        strength: Int,
        destination: Int,
        width: Int,
        height: Int,
    ) {
        val scoreW = width + 2 * GlesMgcMeasureMoireShaders.SCORE_HALO
        val scoreH = height + 2 * GlesMgcMeasureMoireShaders.SCORE_HALO
        val halfW = width / 2 + 2 * GlesMgcMeasureMoireShaders.HALF_HALO
        val halfH = height / 2 + 2 * GlesMgcMeasureMoireShaders.HALF_HALO

        val blur = scratch.allocate(GLES30.GL_RG16I, width, scoreH, "MGC MeasureMoire blur")
        draw("moireBlurVertical", blur, width, scoreH) { p ->
            bindTexture(p, "uYuv", 0, yuv)
            GLES30.glUniform1i(loc(p, "uMaxY"), height - 1)
        }
        val score = scratch.allocate(GLES30.GL_R8UI, scoreW, scoreH, "MGC MeasureMoire score")
        draw("moireScore", score, scoreW, scoreH) { p ->
            bindTexture(p, "uYuv", 0, yuv)
            bindTexture(p, "uBlurred", 1, blur)
            GLES30.glUniform2i(loc(p, "uImageMax"), width - 1, height - 1)
        }
        scratch.discard(blur)
        val half = scratch.allocate(GLES30.GL_R8UI, halfW, halfH, "MGC MeasureMoire half score")
        draw("moireHalveScore", half, halfW, halfH) { p ->
            bindTexture(p, "uScore", 0, score)
        }
        scratch.discard(score)
        draw("moireUpdateStrength", destination, width / 4, height / 4) { p ->
            bindTexture(p, "uScore", 0, half)
            bindTexture(p, "uStrength", 1, strength)
        }
        scratch.discard(half)
    }

    private fun runLumaPyramid(
        scratch: ScratchTextures,
        inputTex: Int,
        outputTex: Int,
        width: Int,
        height: Int,
        strengthTex: Int,
        strengthW: Int,
        strengthH: Int,
        params: MgcLumaNoiseModel.PyramidParams,
    ) {
        val w = IntArray(4)
        val h = IntArray(4)
        w[0] = width
        h[0] = height
        for (level in 1..3) {
            w[level] = roundUp(w[level - 1] / 2, 128)
            h[level] = roundUp(h[level - 1] / 2, 16)
        }

        val reconHalo = GlesMgcLumaDenoiseShaders.RECON_HALO
        val blf0Halo = GlesMgcLumaDenoiseShaders.BLF0_HALO
        // The vertical scratch is dead after the final horizontal downsample.
        val recon = scratch.allocate(
            GLES30.GL_R16I, width + 2 * reconHalo, height + 2 * reconHalo, "MGC luma recon",
        )
        val inTex = IntArray(4)
        inTex[0] = inputTex
        for (level in 1..3) {
            draw("lumaDownsampleV", recon, w[level - 1], h[level]) { p ->
                bindTexture(p, "uInput", 0, inTex[level - 1])
                GLES30.glUniform2i(loc(p, "uInputMax"), w[level - 1] - 1, h[level - 1] - 1)
            }
            val downsampled = scratch.allocate(GLES30.GL_R16I, w[level], h[level], "MGC luma in$level")
            draw("lumaDownsampleH", downsampled, w[level], h[level]) { p ->
                bindTexture(p, "uInput", 0, recon)
                GLES30.glUniform2i(loc(p, "uInputMax"), w[level - 1] - 1, h[level] - 1)
            }
            inTex[level] = downsampled
        }

        val blf0 = scratch.allocate(
            GLES30.GL_R16I, width + 2 * blf0Halo, height + 2 * blf0Halo, "MGC luma blf0",
        )
        var previousOutput = 0
        for (level in 3 downTo 0) {
            val lw = w[level]
            val lh = h[level]
            val shift = 2 - level
            val isLast = level == 0
            val lp = params[level]
            val lowPass = if (isLast) {
                scratch.allocate(GLES30.GL_R16I, w[1] + 2, h[1] + 2, "MGC luma low pass").also {
                    draw("lumaLowPass", it, w[1] + 2, h[1] + 2) { p ->
                        bindTexture(p, "uPrevDenoised", 0, previousOutput)
                        GLES30.glUniform2i(loc(p, "uCoarseMax"), w[1] - 1, h[1] - 1)
                    }
                }
            } else 0

            val coarsest = level == 3
            val reconInput = if (coarsest) inTex[level] else recon
            val reconOffset = if (coarsest) 0 else -reconHalo
            if (!coarsest) {
                draw("lumaReconstruct", recon, lw + 2 * reconHalo, lh + 2 * reconHalo) { p ->
                    bindTexture(p, "uInput", 0, inTex[level])
                    bindTexture(p, "uPrevInput", 1, inTex[level + 1])
                    bindTexture(p, "uPrevDenoised", 2, previousOutput)
                    bindTexture(p, "uLowPass", 3, if (isLast) lowPass else placeholderI16Texture)
                    GLES30.glUniform2i(loc(p, "uInputMax"), lw - 1, lh - 1)
                    GLES30.glUniform2i(loc(p, "uCoarseMax"), w[level + 1] - 1, h[level + 1] - 1)
                    GLES30.glUniform1i(loc(p, "uIsLastLevel"), if (isLast) 1 else 0)
                }
                scratch.discard(inTex[level + 1])
                scratch.discard(previousOutput)
            }
            draw("lumaBlf", blf0, lw + 2 * blf0Halo, lh + 2 * blf0Halo) { p ->
                bindLumaBlfUniforms(
                    program = p,
                    srcTex = reconInput,
                    lumaRefTex = inTex[level],
                    strengthTex = strengthTex,
                    hasLumaRef = isLast,
                    srcOrigin = reconOffset,
                    lumaMaxX = lw - 1,
                    lumaMaxY = lh - 1,
                    strengthW = strengthW,
                    strengthH = strengthH,
                    strengthShift = shift,
                    coeffs = lp.branch0,
                )
                GLES30.glUniform2i(loc(p, "uDstOrigin"), -blf0Halo, -blf0Halo)
                GLES30.glUniform2i(loc(p, "uSrcMax"), lw - 1, lh - 1)
                GLES30.glUniform1i(loc(p, "uClampSrc"), if (coarsest) 1 else 0)
                GLES30.glUniform1i(loc(p, "uStep"), 2)
            }

            val destination = if (isLast) outputTex else {
                scratch.allocate(GLES30.GL_R16I, lw, lh, "MGC luma out$level")
            }
            draw("lumaBlfRevert", destination, lw, lh) { p ->
                bindLumaBlfUniforms(
                    program = p,
                    srcTex = blf0,
                    lumaRefTex = inTex[level],
                    strengthTex = strengthTex,
                    hasLumaRef = isLast,
                    srcOrigin = -blf0Halo,
                    lumaMaxX = lw - 1,
                    lumaMaxY = lh - 1,
                    strengthW = strengthW,
                    strengthH = strengthH,
                    strengthShift = shift,
                    coeffs = lp.branch1,
                )
                bindTexture(p, "uInput", 3, inTex[level])
                bindTexture(p, "uRecon", 4, reconInput)
                bindTexture(p, "uLowPass", 5, if (isLast) lowPass else placeholderI16Texture)
                GLES30.glUniform2i(loc(p, "uReconOrigin"), reconOffset, reconOffset)
                GLES30.glUniform2i(loc(p, "uCoarseMax"), w[1] - 1, h[1] - 1)
                GLES30.glUniform1i(loc(p, "uIsLastLevel"), if (isLast) 1 else 0)
                GLES30.glUniform1ui(loc(p, "uRevQ8"), lp.revQ8)
                GLES30.glUniform3ui(loc(p, "uRevLut"), lp.revLut0, lp.revLut1, lp.revLut2)
            }
            previousOutput = destination
            scratch.discard(lowPass)
        }
        scratch.discard(recon)
        scratch.discard(blf0)
    }

    private fun runChromaPyramid(
        scratch: ScratchTextures,
        inputTex: Int,
        outputTex: Int,
        width: Int,
        height: Int,
        strengthTex: Int,
        strengthW: Int,
        strengthH: Int,
        log2StrengthDecimation: Int,
        params: MgcChromaNoiseModel.PyramidParams,
        lowBaseline: Int = 0,
        reconstructionScratch: Int = 0,
    ) {
        val w = IntArray(4) { level -> width shr level }
        val h = IntArray(4) { level -> height shr level }
        val inTex = IntArray(4)
        inTex[0] = inputTex
        for (level in 1..3) {
            val downsampled = scratch.allocate(GLES30.GL_RGBA16I, w[level], h[level], "MGC chroma in$level")
            draw("chromaDownsample", downsampled, w[level], h[level]) { p ->
                bindTexture(p, "uInput", 0, inTex[level - 1])
                GLES30.glUniform2i(loc(p, "uInputMax"), w[level - 1] - 1, h[level - 1] - 1)
            }
            inTex[level] = downsampled
        }

        val reconHalo = GlesMgcChromaDenoiseShaders.RECON_HALO
        val blf0Halo = GlesMgcChromaDenoiseShaders.BLF0_HALO
        val recon = if (reconstructionScratch != 0) reconstructionScratch else {
            scratch.allocate(
                GLES30.GL_RGBA16I, width + 2 * reconHalo, height + 2 * reconHalo, "MGC chroma recon",
            )
        }
        val blf0 = scratch.allocate(
            GLES30.GL_RGBA16I, width + 2 * blf0Halo, height + 2 * blf0Halo, "MGC chroma blf0",
        )

        var coarseCorrection = 0
        for (level in 3 downTo 0) {
            val lw = w[level]
            val lh = h[level]
            val shift = log2StrengthDecimation - level
            val coarsest = level == 3
            if (!coarsest) {
                draw("chromaReconstruct", recon, lw + 2 * reconHalo, lh + 2 * reconHalo) { p ->
                    bindTexture(p, "uInput", 0, inTex[level])
                    bindTexture(p, "uCorrection", 1, coarseCorrection)
                    GLES30.glUniform2i(loc(p, "uInputMax"), lw - 1, lh - 1)
                    GLES30.glUniform2i(loc(p, "uCoarseMax"), w[level + 1] - 1, h[level + 1] - 1)
                }
                scratch.discard(coarseCorrection)
            }

            draw("chromaBlf", blf0, lw + 2 * blf0Halo, lh + 2 * blf0Halo) { p ->
                bindChromaBlfUniforms(
                    program = p,
                    srcTex = if (coarsest) inTex[level] else recon,
                    strengthTex = strengthTex,
                    srcOrigin = if (coarsest) 0 else -reconHalo,
                    dstOrigin = -blf0Halo,
                    srcMaxX = lw - 1,
                    srcMaxY = lh - 1,
                    clampSrc = coarsest,
                    strengthW = strengthW,
                    strengthH = strengthH,
                    strengthShift = shift,
                    step = 2,
                    coeffs = params[level, 0],
                )
                bindTexture(p, "uReference", 2, placeholderI16Texture)
                GLES30.glUniform1i(loc(p, "uOutputMode"), 0)
            }

            val destination: Int
            val reference: Int
            val outputMode: Int
            if (level > 0) {
                destination = scratch.allocate(GLES30.GL_RG16I, lw, lh, "MGC chroma correction$level")
                reference = inTex[level]
                outputMode = 1
            } else {
                destination = outputTex
                reference = if (lowBaseline == 0) placeholderI16Texture else lowBaseline
                outputMode = if (lowBaseline == 0) 0 else 2
            }
            draw("chromaBlf", destination, lw, lh) { p ->
                bindChromaBlfUniforms(
                    program = p,
                    srcTex = blf0,
                    strengthTex = strengthTex,
                    srcOrigin = -blf0Halo,
                    dstOrigin = 0,
                    srcMaxX = lw + 2 * blf0Halo - 1,
                    srcMaxY = lh + 2 * blf0Halo - 1,
                    clampSrc = false,
                    strengthW = strengthW,
                    strengthH = strengthH,
                    strengthShift = shift,
                    step = 1,
                    coeffs = params[level, 1],
                )
                bindTexture(p, "uReference", 2, reference)
                GLES30.glUniform1i(loc(p, "uOutputMode"), outputMode)
            }
            coarseCorrection = destination
            if (level > 0) scratch.discard(inTex[level])
        }
        scratch.discard(recon)
        scratch.discard(blf0)
    }

    private fun bindLumaBlfUniforms(
        program: Int,
        srcTex: Int,
        lumaRefTex: Int,
        strengthTex: Int,
        hasLumaRef: Boolean,
        srcOrigin: Int,
        lumaMaxX: Int,
        lumaMaxY: Int,
        strengthW: Int,
        strengthH: Int,
        strengthShift: Int,
        coeffs: MgcLumaNoiseModel.BranchCoeffs,
    ) {
        bindTexture(program, "uSrc", 0, srcTex)
        bindTexture(program, "uLumaRef", 1, lumaRefTex)
        bindTexture(program, "uStrength", 2, strengthTex)
        GLES30.glUniform1i(loc(program, "uHasLumaRef"), if (hasLumaRef) 1 else 0)
        GLES30.glUniform2i(loc(program, "uSrcOrigin"), srcOrigin, srcOrigin)
        GLES30.glUniform2i(loc(program, "uLumaMax"), lumaMaxX, lumaMaxY)
        GLES30.glUniform2i(loc(program, "uStrengthMax"), strengthW - 1, strengthH - 1)
        GLES30.glUniform1i(loc(program, "uStrengthShift"), strengthShift)
        GLES30.glUniform1i(loc(program, "uReadCoeff"), coeffs.readCoeff)
        GLES30.glUniform1i(loc(program, "uShotCoeff"), coeffs.shotCoeff)
        GLES30.glUniform1i(loc(program, "uQuadCoeff"), coeffs.quadCoeff)
        GLES30.glUniform1ui(loc(program, "uOutlierQ4"), coeffs.outlierQ4)
    }

    private fun bindChromaBlfUniforms(
        program: Int,
        srcTex: Int,
        strengthTex: Int,
        srcOrigin: Int,
        dstOrigin: Int,
        srcMaxX: Int,
        srcMaxY: Int,
        clampSrc: Boolean,
        strengthW: Int,
        strengthH: Int,
        strengthShift: Int,
        step: Int,
        coeffs: MgcChromaNoiseModel.BranchCoeffs,
    ) {
        bindTexture(program, "uSrc", 0, srcTex)
        bindTexture(program, "uStrength", 1, strengthTex)
        GLES30.glUniform2i(loc(program, "uSrcOrigin"), srcOrigin, srcOrigin)
        GLES30.glUniform2i(loc(program, "uDstOrigin"), dstOrigin, dstOrigin)
        GLES30.glUniform2i(loc(program, "uSrcMax"), srcMaxX, srcMaxY)
        GLES30.glUniform1i(loc(program, "uClampSrc"), if (clampSrc) 1 else 0)
        GLES30.glUniform2i(loc(program, "uStrengthMax"), strengthW - 1, strengthH - 1)
        GLES30.glUniform1i(loc(program, "uStrengthShift"), strengthShift)
        GLES30.glUniform1i(loc(program, "uStep"), step)
        GLES30.glUniform1i(loc(program, "uReadCoeff"), coeffs.readCoeff)
        GLES30.glUniform1i(loc(program, "uShotCoeff"), coeffs.shotCoeff)
        GLES30.glUniform1i(loc(program, "uQuadCoeff"), coeffs.quadCoeff)
        GLES30.glUniform2ui(loc(program, "uScaleUV"), coeffs.scaleU, coeffs.scaleV)
        GLES30.glUniform1ui(loc(program, "uOutlierThreshold"), coeffs.outlierThreshold)
    }

    private fun draw(pass: String, target: Int, width: Int, height: Int, setup: (Int) -> Unit) {
        val program = program(pass)
        if (renderFramebuffer == 0) {
            val names = IntArray(1)
            GLES30.glGenFramebuffers(1, names, 0)
            renderFramebuffer = names[0]
            check(renderFramebuffer != 0) { "Could not allocate MGC denoise framebuffer" }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, renderFramebuffer)
            GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0), 0)
        } else {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, renderFramebuffer)
        }
        if (attachedTexture != target) attachTarget(target)
        val isPooledTarget = target in textureKeys
        if (!isPooledTarget || validatedTargets.add(target)) {
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "MGC denoise $pass framebuffer incomplete: 0x${status.toString(16)}"
            }
        }
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(program)
        setup(program)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun attachTarget(texture: Int) {
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0,
        )
        attachedTexture = texture
    }

    private inner class ScratchTextures(private val usePool: Boolean) {
        private val textures = LinkedHashSet<Int>()
        var reusedCount = 0
            private set
        var allocatedCount = 0
            private set

        fun allocate(format: Int, width: Int, height: Int, label: String): Int {
            if (usePool) {
                val key = PoolKey(format, width, height)
                val pooled = texturePool[key]?.removeFirstOrNull()
                if (pooled != null) {
                    reusedCount++
                    textures += pooled
                    return pooled
                }
                val created = MgcGlesSurfaces.texture(format, width, height, label)
                allocatedCount++
                textureKeys[created] = key
                textures += created
                return created
            }
            val created = MgcGlesSurfaces.texture(format, width, height, label)
            allocatedCount++
            textures += created
            return created
        }

        fun discard(texture: Int) {
            if (texture == 0) return
            check(textures.remove(texture)) { "MGC denoise scratch texture $texture is not owned" }
            if (attachedTexture == texture) attachTarget(0)
            if (usePool) {
                val key = textureKeys[texture]
                if (key != null) {
                    texturePool.getOrPut(key) { ArrayDeque() }.addLast(texture)
                    return
                }
            }
            validatedTargets.remove(texture)
            MgcGlesSurfaces.deleteTextures(texture)
        }

        fun close() {
            if (usePool) {
                for (texture in textures) {
                    if (attachedTexture == texture) attachTarget(0)
                    val key = textureKeys[texture]
                    if (key != null) {
                        texturePool.getOrPut(key) { ArrayDeque() }.addLast(texture)
                    } else {
                        validatedTargets.remove(texture)
                        MgcGlesSurfaces.deleteTextures(texture)
                    }
                }
                textures.clear()
            } else {
                for (texture in textures) {
                    validatedTargets.remove(texture)
                }
                MgcGlesSurfaces.deleteTextures(*textures.toIntArray())
                textures.clear()
            }
        }
    }

    fun clearPool() {
        if (textureKeys.isEmpty() && texturePool.isEmpty()) return
        val allPooled = textureKeys.keys.toIntArray()
        for (texture in allPooled) {
            if (attachedTexture == texture) attachTarget(0)
            validatedTargets.remove(texture)
        }
        MgcGlesSurfaces.deleteTextures(*allPooled)
        texturePool.clear()
        textureKeys.clear()
        pooledExtentWidth = 0
        pooledExtentHeight = 0
    }

    private fun program(pass: String): Int = programs.getOrPut(pass) {
        val source = when (pass) {
            "rawNoiseTiles" -> GlesMgcRawNoiseTiles.fragment
            "rgbToYuv" -> GlesMgcChromaDenoiseShaders.rgbToYuvShader
            "strengthMap" -> GlesMgcChromaDenoiseShaders.strengthMapShader
            "bitmapStrengthMap" -> GlesMgcBitmapStrengthMapShader.fragment
            "moireBlurVertical" -> GlesMgcMeasureMoireShaders.blurVerticalShader
            "moireScore" -> GlesMgcMeasureMoireShaders.scoreShader
            "moireHalveScore" -> GlesMgcMeasureMoireShaders.halveScoreShader
            "moireUpdateStrength" -> GlesMgcMeasureMoireShaders.updateStrengthShader
            "lumaDownsampleV" -> GlesMgcLumaDenoiseShaders.downsampleVShader
            "lumaDownsampleH" -> GlesMgcLumaDenoiseShaders.downsampleHShader
            "lumaLowPass" -> GlesMgcLumaDenoiseShaders.lowPassShader
            "lumaReconstruct" -> GlesMgcLumaDenoiseShaders.reconstructShader
            "lumaBlf" -> GlesMgcLumaDenoiseShaders.blfShader
            "lumaBlfRevert" -> GlesMgcLumaDenoiseShaders.blfRevertOutputShader
            "chromaDownsample" -> GlesMgcChromaDenoiseShaders.downsampleShader
            "chromaReconstruct" -> GlesMgcChromaDenoiseShaders.reconstructShader
            "chromaBlf" -> GlesMgcChromaDenoiseShaders.blfShader
            "boxDownsample" -> GlesMgcChromaDenoiseShaders.boxDownsampleShader
            "chromaMedian" -> GlesMgcChromaDenoiseShaders.chromaMedianShader
            "applyDenoiseDelta" -> GlesMgcChromaDenoiseShaders.applyDenoiseDeltaShader
            else -> error("Unknown MGC denoise pass: $pass")
        }
        RawGlesProgram.linkFragment(
            GlesGraphicsShaderSources.fullscreenVertexFor(source), source, "MgcDenoise_$pass",
        ).also {
            check(it != 0) { "Failed to link MgcDenoise_$pass" }
        }
    }

    private fun ensurePlaceholders() {
        if (placeholderU16Texture != 0) return
        try {
            placeholderU16Texture = MgcGlesSurfaces.texture(GLES30.GL_R16UI, 1, 1, "MGC denoise ph u16")
            placeholderF32Texture = MgcGlesSurfaces.texture(GLES30.GL_RGBA32F, 1, 1, "MGC denoise ph f32")
            placeholderI16Texture = MgcGlesSurfaces.texture(GLES30.GL_RGBA16I, 1, 1, "MGC denoise ph i16")
            uploadR16ui(placeholderU16Texture, 1, 1, shortArrayOf(256))
            uploadRgba32f(placeholderF32Texture, 1, 1, floatArrayOf(1f, 1f, 1f, 1f))
            val zeroI16 = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, placeholderI16Texture)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0, 1, 1,
                GLES30.GL_RGBA_INTEGER, GLES30.GL_SHORT, zeroI16,
            )
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            checkGlError("placeholder upload")
        } catch (error: Exception) {
            release()
            throw error
        }
    }

    private fun uploadR16ui(texture: Int, width: Int, height: Int, values: ShortArray) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height,
            GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, ShortBuffer.wrap(values),
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun uploadRgba32f(texture: Int, width: Int, height: Int, values: FloatArray) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height,
            GLES30.GL_RGBA, GLES30.GL_FLOAT, FloatBuffer.wrap(values),
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun bindTexture(program: Int, name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(loc(program, name), unit)
    }

    private fun loc(program: Int, name: String): Int =
        uniformLocations.getOrPut(program) { HashMap() }
            .getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun resetBindings() {
        if (attachedTexture != 0) attachTarget(0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        for (unit in 5 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private fun checkGlError(stage: String) {
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) {
            "MGC denoise $stage failed: 0x${Integer.toHexString(error)}"
        }
    }

    fun release() {
        clearPool()
        programs.values.forEach { if (it != 0) GLES30.glDeleteProgram(it) }
        programs.clear()
        uniformLocations.clear()
        validatedTargets.clear()
        MgcGlesSurfaces.deleteFramebuffers(renderFramebuffer)
        renderFramebuffer = 0
        attachedTexture = 0
        MgcGlesSurfaces.deleteTextures(placeholderU16Texture, placeholderF32Texture, placeholderI16Texture)
        placeholderU16Texture = 0
        placeholderF32Texture = 0
        placeholderI16Texture = 0
    }

    companion object {
        private const val TAG = "GlesMgcDenoise"
        private fun roundUp(value: Int, multiple: Int): Int =
            ((value + multiple - 1) / multiple) * multiple
    }
}
