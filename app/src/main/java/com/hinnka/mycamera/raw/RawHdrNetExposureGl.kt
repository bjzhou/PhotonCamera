package com.hinnka.mycamera.raw

import android.content.Context
import android.graphics.Rect
import android.opengl.GLES31
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.compute
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Scalar exposure targets solved by Fast Moments ML AE in stored-RAW gain space. */
internal data class RawMlExposureResult(
    val shortGain: Float,
    val hdrRatio: Float,
    val longGain: Float,
    val portraitGain: Float,
    val logSceneBrightness: Float = Float.NaN,
    val shortLogit: Float = Float.NaN,
    val longLogit: Float = Float.NaN,
    val activeFaceWeight: Float = 0f,
) {
    fun longExposureEv(sourceBaselineEv: Float): Float? =
        RawProfileExposureGl.longExposureEvFromGain(longGain, sourceBaselineEv)
}

/** Fast Moments exposure measured from the calibrated linear frame. */
internal class RawHdrNetExposureGl(
    context: Context,
    includePortrait: Boolean = true,
    private val timing: VideoRenderTiming? = null,
) {
    private val model = RawHdrNetExposureModelGl(context.applicationContext, includePortrait, timing)
    private var initialized = false
    private var meterProgram = 0
    private var brightnessProgram = 0
    private var finalProgram = 0
    private var meterTexture = 0
    private var exposureTexture = 0
    private var captureCfaTexture = 0
    private var captureFaceCfaTexture = 0
    private var partialBrightness = 0
    private var sceneBrightness = 0
    private var faceSceneBrightness = 0
    private var resultBuffer = 0
    private var meterUniforms = IntArray(0)
    private var brightnessMeterUniform = -1
    private var brightnessExposureUniform = -1
    private var brightnessMeasureHighlightUniform = -1
    private var finalExposureUniform = -1
    private var finalSourceBaselineGainUniform = -1
    private var compensationUniform = -1
    private var modeAndFaceWeightUniform = -1

    /** Feeds the selected Bayer frame's calibrated box means into the same Fast Moments heads. */
    fun prepareCaptureCfa(
        source: RawCaptureCfaMeter,
        renderingMetadata: RawMetadata,
        maxHdrRatio: Float,
        meteringPlan: RawExposureMeteringPlan = source.metadata.exposureMetering.resolve(
            source.width, source.height, renderingMetadata.resolvedPhotonImagingTuning.exposureMetering,
        ),
    ): Int {
        if (source.linearRgb.size != METER_SIZE * METER_SIZE * 3 || !initialize()) return 0
        captureCfaTexture = uploadCfa64(captureCfaTexture, source.linearRgb, "base CFA input upload")
        if (captureCfaTexture == 0) return 0

        val usePreCroppedPrimary = source.preCroppedPlan?.local != null
        val preCroppedFaceTexture = if (
            source.faceLinearRgb != null &&
            source.faceLinearRgb.size == METER_SIZE * METER_SIZE * 3 &&
            meteringPlan.faceBlendWeight > 0f &&
            source.preCroppedPlan?.primaryFace == meteringPlan.primaryFace
        ) {
            captureFaceCfaTexture = uploadCfa64(captureFaceCfaTexture, source.faceLinearRgb, "face CFA input upload")
            captureFaceCfaTexture
        } else {
            0
        }

        val meteringMetadata = source.metadata.copy(
            baselineExposure = renderingMetadata.baselineExposure,
            exposureCompensation = renderingMetadata.exposureCompensation,
        )
        PLog.i(TAG, "Capture AE source=base_cfa frame=${source.frameNumber} " +
            "size=${source.width}x${source.height} iso=${meteringMetadata.iso} shutterNs=${meteringMetadata.shutterSpeed} " +
            "exposureNormalizationScale=${source.exposureNormalizationScale} baselineEv=${meteringMetadata.baselineExposure} " +
            "mode=${meteringPlan.mode} faceWeight=${meteringPlan.faceBlendWeight}")
        return prepareInternal(
            profileTexture = captureCfaTexture,
            width = METER_SIZE,
            height = METER_SIZE,
            profileToLinearSrgb = IDENTITY_COLOR_MATRIX,
            metadata = meteringMetadata,
            maxHdrRatio = maxHdrRatio,
            bounds = null,
            boxedSourceWidth = METER_SIZE,
            boxedSourceHeight = METER_SIZE,
            meteringPlan = meteringPlan,
            flipSourceRows = false,
            meteringExposureNormalizationScale = source.exposureNormalizationScale,
            usePreCroppedPrimary = usePreCroppedPrimary,
            preCroppedFaceTexture = preCroppedFaceTexture,
        )
    }

    /**
     * Returns short gain, long/short ratio, long gain and portrait gain in a 1x1 RGBA32F texture.
     * Metering uses the source baseline; output gains are relative to the original linear RAW.
     * Set [flipSourceRows] when the profile texture has the bottom sensor row at texture row zero.
     */
    fun prepare(
        profileTexture: Int,
        width: Int,
        height: Int,
        profileToLinearSrgb: FloatArray,
        metadata: RawMetadata,
        maxHdrRatio: Float,
        bounds: Rect? = null,
        boxedSourceWidth: Int = width,
        boxedSourceHeight: Int = height,
        meteringPlan: RawExposureMeteringPlan = metadata.exposureMetering.resolve(
            boxedSourceWidth, boxedSourceHeight, metadata.resolvedPhotonImagingTuning.exposureMetering,
        ),
        flipSourceRows: Boolean = false,
        meteringExposureNormalizationScale: Float = 1f,
    ): Int = prepareInternal(
        profileTexture = profileTexture,
        width = width,
        height = height,
        profileToLinearSrgb = profileToLinearSrgb,
        metadata = metadata,
        maxHdrRatio = maxHdrRatio,
        bounds = bounds,
        boxedSourceWidth = boxedSourceWidth,
        boxedSourceHeight = boxedSourceHeight,
        meteringPlan = meteringPlan,
        flipSourceRows = flipSourceRows,
        meteringExposureNormalizationScale = meteringExposureNormalizationScale,
        usePreCroppedPrimary = false,
        preCroppedFaceTexture = 0,
    )

    private fun prepareInternal(
        profileTexture: Int,
        width: Int,
        height: Int,
        profileToLinearSrgb: FloatArray,
        metadata: RawMetadata,
        maxHdrRatio: Float,
        bounds: Rect?,
        boxedSourceWidth: Int,
        boxedSourceHeight: Int,
        meteringPlan: RawExposureMeteringPlan,
        flipSourceRows: Boolean,
        meteringExposureNormalizationScale: Float,
        usePreCroppedPrimary: Boolean,
        preCroppedFaceTexture: Int,
    ): Int {
        if (profileTexture == 0 || width <= 0 || height <= 0 ||
            boxedSourceWidth <= 0 || boxedSourceHeight <= 0 ||
            profileToLinearSrgb.size != 9 || !profileToLinearSrgb.all(Float::isFinite) ||
            metadata.iso <= 0 || metadata.shutterSpeed <= 0L ||
            !metadata.aperture.isFinite() || metadata.aperture <= 0f ||
            !metadata.exposureCompensation.isFinite()
        ) return 0
        val left = bounds?.left ?: 0
        val top = bounds?.top ?: 0
        val right = bounds?.right ?: width
        val bottom = bounds?.bottom ?: height
        if (left < 0 || top < 0 || right > width || bottom > height ||
            left >= right || top >= bottom || !initialize()
        ) return 0

        val deviceLimits = RawSceneExposureDeviceLimits.fromCamera2Ranges(
            metadata.maxExposureTimeNs, metadata.minimumSensitivityIso, metadata.maximumSensitivityIso,
        )
        val referenceIso = deviceLimits?.referenceSensitivityIso
            ?: RawSceneExposureMath.DNG_REFERENCE_SENSITIVITY_ISO
        val shutterMs = (metadata.shutterSpeed / 1_000_000.0).toFloat()
        val overallGain = metadata.iso.toFloat() / referenceIso.toFloat()
        val currentTet = shutterMs * overallGain
        val shotRange = RawSceneExposureMath.resolveMgcShotRange(
            shutterMs, overallGain, deviceLimits?.minTetMs ?: RawSceneExposureDeviceLimits.MIN_TET_MS,
        ) ?: return 0
        val exposureCoordinate = (1.2 * currentTet.toDouble() / 1000.0).toFloat()
        if (!exposureCoordinate.isFinite() || exposureCoordinate <= 0f) return 0
        val sourceBaselineGain = DngBaselineExposure.exactGain(metadata.baselineExposure)
        // The CFA meter sees the unscaled reference frame. The output gains address the stored RAW.
        val meteringBaselineGain = sourceBaselineGain * meteringExposureNormalizationScale

        val fullBounds = Rect(left, top, right, bottom)
        val flipRowSum = if (flipSourceRows) top + bottom - 1 else -1
        val primaryBounds = if (usePreCroppedPrimary) fullBounds else meteringPlan.meteringPixelBounds(fullBounds)
        val measureHighlight = meteringPlan.mode == MeteringMode.HIGHLIGHT_PRIORITY

        dispatchMeter(
            profileTexture = profileTexture,
            width = width,
            height = height,
            profileToLinearSrgb = profileToLinearSrgb,
            bounds = primaryBounds,
            boxedSourceWidth = boxedSourceWidth,
            boxedSourceHeight = boxedSourceHeight,
            meteringBaselineGain = meteringBaselineGain,
            flipRowSum = flipRowSum,
        )
        dispatchBrightness(
            exposureCoordinate = exposureCoordinate,
            measureHighlight = measureHighlight,
            targetSceneBuffer = sceneBrightness,
        )

        val heads = model.run(meterTexture, sceneBrightness)
        if (heads == 0) return 0

        // Auxiliary single-head long inference on the primary face region in SYSTEM_DEFAULT mode.
        var faceLongBuffer = 0
        var activeFaceWeight = 0f
        if (meteringPlan.faceBlendWeight > 0f && meteringPlan.primaryFace != null) {
            if (preCroppedFaceTexture != 0) {
                dispatchMeter(
                    profileTexture = preCroppedFaceTexture,
                    width = METER_SIZE,
                    height = METER_SIZE,
                    profileToLinearSrgb = IDENTITY_COLOR_MATRIX,
                    bounds = FULL_METER_BOUNDS,
                    boxedSourceWidth = METER_SIZE,
                    boxedSourceHeight = METER_SIZE,
                    meteringBaselineGain = meteringBaselineGain,
                    flipRowSum = -1,
                )
                dispatchBrightness(
                    exposureCoordinate = exposureCoordinate,
                    measureHighlight = false,
                    targetSceneBuffer = faceSceneBrightness,
                )
                faceLongBuffer = model.runLong(meterTexture, faceSceneBrightness)
                if (faceLongBuffer != 0) activeFaceWeight = meteringPlan.faceBlendWeight
            } else if (!usePreCroppedPrimary) {
                val faceBounds = meteringPlan.facePixelBounds(fullBounds)
                if (faceBounds != null) {
                    dispatchMeter(
                        profileTexture = profileTexture,
                        width = width,
                        height = height,
                        profileToLinearSrgb = profileToLinearSrgb,
                        bounds = faceBounds,
                        boxedSourceWidth = boxedSourceWidth,
                        boxedSourceHeight = boxedSourceHeight,
                        meteringBaselineGain = meteringBaselineGain,
                        flipRowSum = flipRowSum,
                    )
                    dispatchBrightness(
                        exposureCoordinate = exposureCoordinate,
                        measureHighlight = false,
                        targetSceneBuffer = faceSceneBrightness,
                    )
                    faceLongBuffer = model.runLong(meterTexture, faceSceneBrightness)
                    if (faceLongBuffer != 0) activeFaceWeight = meteringPlan.faceBlendWeight
                }
            }
        }

        GLES31.glUseProgram(finalProgram)
        GLES31.glUniform4f(
            finalExposureUniform, currentTet, shotRange.minTetMs, shotRange.maxTetMs, shotRange.requestMinTetMs,
        )
        GLES31.glUniform1f(finalSourceBaselineGainUniform, sourceBaselineGain)
        GLES31.glUniform2f(
            compensationUniform, metadata.exposureCompensation,
            RawSceneExposureMath.normalizeConfiguredMaxHdrRatio(maxHdrRatio),
        )
        GLES31.glUniform2f(
            modeAndFaceWeightUniform,
            if (measureHighlight) 1f else 0f,
            activeFaceWeight,
        )
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, heads)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, sceneBrightness)
        // Always bind a valid buffer to every declared SSBO slot across drivers.
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 2, if (faceLongBuffer != 0) faceLongBuffer else heads)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 3, resultBuffer)
        GLES31.glBindImageTexture(0, exposureTexture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        timing.compute("raw.exposure.finalize") {
            GLES31.glDispatchCompute(1, 1, 1)
            GLES31.glMemoryBarrier(
                GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                    GLES31.GL_FRAMEBUFFER_BARRIER_BIT or GLES31.GL_SHADER_STORAGE_BARRIER_BIT or
                    GLES31.GL_BUFFER_UPDATE_BARRIER_BIT,
            )
        }
        for (binding in 0..3) GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, 0)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        return if (checkGl("exposure dispatch")) exposureTexture else 0
    }

    /** Reads back the scalar exposure result and diagnostics written by the latest [prepare] / [prepareCaptureCfa]. */
    fun readResult(): RawMlExposureResult? {
        if (resultBuffer == 0) return null
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, resultBuffer)
        return try {
            val mapped = GLES31.glMapBufferRange(
                GLES31.GL_SHADER_STORAGE_BUFFER,
                0,
                RESULT_BUFFER_FLOATS * Float.SIZE_BYTES,
                GLES31.GL_MAP_READ_BIT,
            ) as? ByteBuffer ?: run {
                checkGl("exposure result map")
                return null
            }
            val values = FloatArray(RESULT_BUFFER_FLOATS)
            try {
                mapped.order(ByteOrder.nativeOrder()).asFloatBuffer().get(values)
            } finally {
                GLES31.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)
            }
            val shortGain = values[0]
            val hdrRatio = values[1]
            val longGain = values[2]
            val portraitGain = values[3]
            val logSceneBrightness = values[4]
            val shortLogit = values[5]
            val longLogit = values[6]
            val activeFaceWeight = values[7]
            if (!shortGain.isFinite() || shortGain <= 0f ||
                !hdrRatio.isFinite() || hdrRatio < 1f ||
                !longGain.isFinite() || longGain <= 0f
            ) {
                null
            } else {
                RawMlExposureResult(
                    shortGain = shortGain,
                    hdrRatio = hdrRatio,
                    longGain = longGain,
                    portraitGain = if (portraitGain.isFinite() && portraitGain >= 0f) portraitGain else 0f,
                    logSceneBrightness = logSceneBrightness,
                    shortLogit = shortLogit,
                    longLogit = longLogit,
                    activeFaceWeight = if (activeFaceWeight.isFinite()) activeFaceWeight else 0f,
                )
            }
        } finally {
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        }
    }

    private fun uploadCfa64(existingTexture: Int, rgb: FloatArray, label: String): Int {
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        var textureId = existingTexture
        if (textureId == 0) {
            val texture = IntArray(1)
            GLES31.glGenTextures(1, texture, 0)
            textureId = texture[0]
            if (textureId == 0) return 0
            allocateTexture(textureId, METER_SIZE)
        }
        val texels = ByteBuffer.allocateDirect(METER_SIZE * METER_SIZE * 4 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (index in rgb.indices step 3) {
            texels.put(rgb[index]).put(rgb[index + 1]).put(rgb[index + 2]).put(1f)
        }
        texels.flip()
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, textureId)
        GLES31.glBindBuffer(GLES31.GL_PIXEL_UNPACK_BUFFER, 0)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ALIGNMENT, 4)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ROW_LENGTH, 0)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_SKIP_PIXELS, 0)
        GLES31.glPixelStorei(GLES31.GL_UNPACK_SKIP_ROWS, 0)
        GLES31.glTexSubImage2D(
            GLES31.GL_TEXTURE_2D, 0, 0, 0, METER_SIZE, METER_SIZE, GLES31.GL_RGBA, GLES31.GL_FLOAT, texels,
        )
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
        return if (checkGl(label)) textureId else 0
    }

    private fun dispatchMeter(
        profileTexture: Int,
        width: Int,
        height: Int,
        profileToLinearSrgb: FloatArray,
        bounds: Rect,
        boxedSourceWidth: Int,
        boxedSourceHeight: Int,
        meteringBaselineGain: Float,
        flipRowSum: Int,
    ) {
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
        )
        GLES31.glUseProgram(meterProgram)
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        GLES31.glBindSampler(0, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, profileTexture)
        GLES31.glUniform1i(meterUniforms[0], 0)
        GLES31.glUniform4i(meterUniforms[1], bounds.left, bounds.top, bounds.right, bounds.bottom)
        GLES31.glUniformMatrix3fv(
            meterUniforms[2], 1, false, RawToneMappingGl.transposeMatrix3x3(profileToLinearSrgb), 0,
        )
        GLES31.glUniform4i(meterUniforms[3], boxedSourceWidth, boxedSourceHeight, width, height)
        GLES31.glUniform1f(meterUniforms[4], meteringBaselineGain)
        GLES31.glUniform1i(meterUniforms[5], flipRowSum)
        GLES31.glBindImageTexture(0, meterTexture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, partialBrightness)
        timing.compute("raw.exposure.meter") {
            GLES31.glDispatchCompute(8, 8, 1)
            GLES31.glMemoryBarrier(
                GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
            )
        }
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA32F)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
    }

    private fun dispatchBrightness(
        exposureCoordinate: Float,
        measureHighlight: Boolean,
        targetSceneBuffer: Int,
    ) {
        GLES31.glUseProgram(brightnessProgram)
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        GLES31.glBindSampler(0, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, meterTexture)
        GLES31.glUniform1i(brightnessMeterUniform, 0)
        GLES31.glUniform1f(brightnessExposureUniform, exposureCoordinate)
        GLES31.glUniform1i(brightnessMeasureHighlightUniform, if (measureHighlight) 1 else 0)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, partialBrightness)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, targetSceneBuffer)
        timing.compute("raw.exposure.brightness") {
            GLES31.glDispatchCompute(1, 1, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
        }
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
    }

    private fun initialize(): Boolean {
        if (initialized) return exposureTexture != 0
        initialized = true
        val limit = IntArray(1)
        GLES31.glGetIntegerv(GLES31.GL_MAJOR_VERSION, limit, 0)
        val major = limit[0]
        GLES31.glGetIntegerv(GLES31.GL_MINOR_VERSION, limit, 0)
        if (major < 3 || (major == 3 && limit[0] < 1)) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, limit, 0)
        if (limit[0] < 4) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, limit, 0)
        if (limit[0] < 4) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_IMAGE_UNITS, limit, 0)
        if (limit[0] < 1) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, limit, 0)
        if (limit[0] < 1) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_TEXTURE_SIZE, limit, 0)
        if (limit[0] < METER_SIZE) return false
        val blockLimit = LongArray(1)
        GLES31.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, blockLimit, 0)
        if (blockLimit[0] < model.featureBufferSizeBytes) return false

        meterProgram = RawGlesProgram.compileCompute(METER_SHADER, "Fast Moments exposure metering")
        brightnessProgram = RawGlesProgram.compileCompute(BRIGHTNESS_SHADER, "Fast Moments scene brightness")
        finalProgram = RawGlesProgram.compileCompute(finalShader(model.headCount), "Fast Moments exposure finalizer")
        if (meterProgram != 0 && brightnessProgram != 0 && finalProgram != 0) {
            meterUniforms = arrayOf(
                "uProfile", "uBounds", "uProfileToSrgb", "uBoxGeometry", "uMeteringBaselineGain", "uFlipRowSum",
            ).map {
                GLES31.glGetUniformLocation(meterProgram, it)
            }.toIntArray()
            brightnessMeterUniform = GLES31.glGetUniformLocation(brightnessProgram, "uMeter")
            brightnessExposureUniform = GLES31.glGetUniformLocation(brightnessProgram, "uNormalizedExposure")
            brightnessMeasureHighlightUniform = GLES31.glGetUniformLocation(brightnessProgram, "uMeasureHighlight")
            finalExposureUniform = GLES31.glGetUniformLocation(finalProgram, "uExposure")
            finalSourceBaselineGainUniform = GLES31.glGetUniformLocation(finalProgram, "uSourceBaselineGain")
            compensationUniform = GLES31.glGetUniformLocation(finalProgram, "uCompensationAndRatio")
            modeAndFaceWeightUniform = GLES31.glGetUniformLocation(finalProgram, "uModeAndFaceWeight")
            val textures = IntArray(2)
            GLES31.glGenTextures(textures.size, textures, 0)
            meterTexture = textures[0]
            exposureTexture = textures[1]
            GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
            allocateTexture(meterTexture, METER_SIZE)
            allocateTexture(exposureTexture, 1)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
            val buffers = IntArray(4)
            GLES31.glGenBuffers(buffers.size, buffers, 0)
            partialBrightness = buffers[0]
            sceneBrightness = buffers[1]
            faceSceneBrightness = buffers[2]
            resultBuffer = buffers[3]
            allocateBuffer(partialBrightness, 64 * Float.SIZE_BYTES)
            allocateBuffer(sceneBrightness, 2 * Float.SIZE_BYTES)
            allocateBuffer(faceSceneBrightness, 2 * Float.SIZE_BYTES)
            allocateBuffer(resultBuffer, RESULT_BUFFER_FLOATS * Float.SIZE_BYTES)
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
            if (textures.all { it != 0 } && buffers.all { it != 0 } && checkGl("resource allocation")) return true
        }
        release()
        initialized = true
        return false
    }

    private fun allocateTexture(texture: Int, side: Int) {
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
        GLES31.glTexStorage2D(GLES31.GL_TEXTURE_2D, 1, GLES31.GL_RGBA32F, side, side)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MIN_FILTER, GLES31.GL_NEAREST)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MAG_FILTER, GLES31.GL_NEAREST)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_WRAP_S, GLES31.GL_CLAMP_TO_EDGE)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_WRAP_T, GLES31.GL_CLAMP_TO_EDGE)
    }

    private fun allocateBuffer(buffer: Int, bytes: Int) {
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, null, GLES31.GL_DYNAMIC_COPY)
    }

    private fun checkGl(operation: String): Boolean {
        val error = GLES31.glGetError()
        if (error == GLES31.GL_NO_ERROR) return true
        PLog.e(TAG, "Fast Moments $operation failed format=RGBA32F GL=$error")
        return false
    }

    fun reset() {
        initialized = false
        meterProgram = 0
        brightnessProgram = 0
        finalProgram = 0
        meterTexture = 0
        exposureTexture = 0
        captureCfaTexture = 0
        captureFaceCfaTexture = 0
        partialBrightness = 0
        sceneBrightness = 0
        faceSceneBrightness = 0
        resultBuffer = 0
        model.reset()
    }

    fun release() {
        for (program in intArrayOf(meterProgram, brightnessProgram, finalProgram)) {
            if (program != 0) GLES31.glDeleteProgram(program)
        }
        GLES31.glDeleteTextures(4, intArrayOf(meterTexture, exposureTexture, captureCfaTexture, captureFaceCfaTexture), 0)
        GLES31.glDeleteBuffers(4, intArrayOf(partialBrightness, sceneBrightness, faceSceneBrightness, resultBuffer), 0)
        model.release()
        reset()
    }

    private companion object {
        const val TAG = "RawHdrNetExposureGl"
        const val METER_SIZE = RawCaptureCfaMeter.SIDE
        const val RESULT_BUFFER_FLOATS = 8
        val FULL_METER_BOUNDS = Rect(0, 0, METER_SIZE, METER_SIZE)
        val IDENTITY_COLOR_MATRIX = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

        val METER_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=8, local_size_y=8) in;
            uniform highp sampler2D uProfile;
            uniform ivec4 uBounds;
            uniform mat3 uProfileToSrgb;
            uniform ivec4 uBoxGeometry;
            uniform float uMeteringBaselineGain;
            uniform int uFlipRowSum;
            layout(rgba32f, binding=0) writeonly uniform highp image2D uMeter;
            layout(std430, binding=0) writeonly buffer BrightnessTiles { float brightnessTiles[64]; };
            shared float sums[64];

            void main() {
                ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
                ivec2 extent = uBounds.zw - uBounds.xy;
                ivec2 first = uBounds.xy + cell * extent / 64;
                ivec2 last = min(uBounds.zw, max(first + 1, uBounds.xy + (cell + 1) * extent / 64));
                ivec2 originalSize = uBoxGeometry.xy;
                ivec2 reducedSize = uBoxGeometry.zw;
                // Recover each source area when the input consists of integer box means.
                // An upsampled box can duplicate original pixels and cannot be inverted.
                bool weighted = all(greaterThanEqual(originalSize, reducedSize)) &&
                    any(notEqual(originalSize, reducedSize));
                vec3 sum = vec3(0.0);
                int count = 0;
                for (int y = first.y; y < last.y; ++y) {
                    int sourceY = uFlipRowSum >= 0 ? uFlipRowSum - y : y;
                    int rows = weighted ? (sourceY + 1) * originalSize.y / reducedSize.y -
                        sourceY * originalSize.y / reducedSize.y : 1;
                    for (int x = first.x; x < last.x; ++x) {
                        int columns = weighted ? (x + 1) * originalSize.x / reducedSize.x -
                            x * originalSize.x / reducedSize.x : 1;
                        int area = rows * columns;
                        sum += texelFetch(uProfile, ivec2(x, sourceY), 0).rgb * float(area);
                        count += area;
                    }
                }
                vec3 calibrated = (uProfileToSrgb * (sum / float(count))) * uMeteringBaselineGain;
                bool valid = !any(isnan(calibrated)) && !any(isinf(calibrated));
                vec3 linear = valid ? max(calibrated, 0.0) : vec3(0.0);
                float peak = max(linear.r, max(linear.g, linear.b));
                vec3 rgb = floor(min(linear, 1.0) * 32767.0 + 0.5) / 32768.0;
                // Fast Moments samples RGB only. Alpha retains overrange peak for highlight-priority metering.
                imageStore(uMeter, cell, vec4(rgb, valid ? peak : -1.0));
                int lane = int(gl_LocalInvocationIndex);
                sums[lane] = log(max(max(rgb.r, rgb.g), rgb.b) + 10.0 / 32768.0);
                barrier();
                for (int step = 32; step > 0; step /= 2) {
                    if (lane < step) sums[lane] += sums[lane + step];
                    barrier();
                }
                if (lane == 0) brightnessTiles[gl_WorkGroupID.y * 8u + gl_WorkGroupID.x] = sums[0];
            }
        """.trimIndent().trimStart()

        val BRIGHTNESS_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=64) in;
            uniform highp sampler2D uMeter;
            uniform float uNormalizedExposure;
            uniform int uMeasureHighlight;
            layout(std430, binding=0) readonly buffer BrightnessTiles { float brightnessTiles[64]; };
            layout(std430, binding=1) writeonly buffer Scene {
                float logSceneBrightness;
                float highlightPeak;
            };
            shared float sums[64];
            shared uint bins[256];
            shared int selectedBin;
            shared vec2 peakSums[64];

            int peakBin(float peak) {
                // Monotonic companding keeps resolution near white and includes overrange values.
                return min(int((1.0 - 1.0 / (1.0 + peak)) * 256.0), 255);
            }

            void main() {
                int lane = int(gl_LocalInvocationIndex);
                sums[lane] = brightnessTiles[lane];
                barrier();
                for (int step = 32; step > 0; step /= 2) {
                    if (lane < step) sums[lane] += sums[lane + step];
                    barrier();
                }
                if (lane == 0) {
                    float signal = max(exp(sums[0] / 4096.0) - 10.0 / 32768.0, 0.0);
                    logSceneBrightness = log(signal / uNormalizedExposure + 1e-4);
                }
                if (uMeasureHighlight == 0) {
                    if (lane == 0) highlightPeak = -1.0;
                    return;
                }
                for (int bin = lane; bin < 256; bin += 64) bins[bin] = 0u;
                barrier();
                for (int row = 0; row < 64; ++row) {
                    float peak = texelFetch(uMeter, ivec2(lane, row), 0).a;
                    if (peak >= 0.0) atomicAdd(bins[peakBin(peak)], 1u);
                }
                barrier();
                if (lane == 0) {
                    uint total = 0u;
                    for (int bin = 0; bin < 256; ++bin) total += bins[bin];
                    // P99 ignores tiny specular pinpoints while catching real highlight areas.
                    uint remaining = max(1u, (total + 99u) / 100u);
                    selectedBin = -1;
                    for (int bin = 255; bin >= 0; --bin) {
                        if (bins[bin] >= remaining) {
                            selectedBin = bin;
                            break;
                        }
                        remaining -= bins[bin];
                    }
                }
                barrier();
                vec2 peakAndCount = vec2(0.0);
                for (int row = 0; row < 64; ++row) {
                    float peak = texelFetch(uMeter, ivec2(lane, row), 0).a;
                    if (peak >= 0.0 && peakBin(peak) == selectedBin) {
                        peakAndCount += vec2(peak, 1.0);
                    }
                }
                peakSums[lane] = peakAndCount;
                barrier();
                for (int step = 32; step > 0; step /= 2) {
                    if (lane < step) peakSums[lane] += peakSums[lane + step];
                    barrier();
                }
                if (lane == 0) {
                    vec2 peaks = peakSums[0];
                    highlightPeak = peaks.y > 0.0 ? peaks.x / peaks.y : -1.0;
                }
            }
        """.trimIndent().trimStart()

        fun finalShader(headCount: Int) = """
            #version 310 es
            #define HEAD_COUNT $headCount
            precision highp float;
            precision highp int;
            layout(local_size_x=1) in;
            layout(std430, binding=0) readonly buffer HeadResults { float headLogit[HEAD_COUNT]; };
            layout(std430, binding=1) readonly buffer SceneExposure {
                float logSceneBrightness;
                float highlightPeak;
            };
            layout(std430, binding=2) readonly buffer FaceLongHead { float faceLongLogit; };
            layout(std430, binding=3) writeonly buffer ResultBuffer {
                vec4 resultValue;
                vec4 debugDiagnostics;
            };
            layout(rgba32f, binding=0) writeonly uniform highp image2D uResult;
            uniform vec4 uExposure;
            uniform vec2 uCompensationAndRatio;
            uniform float uSourceBaselineGain;
            uniform vec2 uModeAndFaceWeight;

            void main() {
                float current = uExposure.x;
            #if HEAD_COUNT == 3
                vec3 ideal = (exp(vec3(headLogit[0], headLogit[1], headLogit[2])) - 1e-6) * current;
                float idealShort = min(ideal.x, min(ideal.y, ideal.z));
            #else
                vec2 ideal = (exp(vec2(headLogit[0], headLogit[1])) - 1e-6) * current;
                float idealShort = min(ideal.x, ideal.y);
            #endif
                bool highlightPriority = uModeAndFaceWeight.x > 0.5;
                // The linear RGB surface has no sensor-CFA clipping predicate. The
                // Fast Moments RGB contract uses a safe underexposure of one here.
                // Highlight-priority metering relaxes the lower bound to requestMinTetMs
                // so overexposed highlights can be pulled down below current / 1.1.
                float minimum = highlightPriority ? uExposure.w : max(uExposure.w, uExposure.y / 1.1);
                float maximum = uExposure.z;
                float compensation = exp2(uCompensationAndRatio.x);
                float maxRatio = uCompensationAndRatio.y;
                float shortTet;
                float longTet;
                float portraitGain = 0.0;
                float faceWeight = uModeAndFaceWeight.y;
                if (highlightPriority) {
                    // Highlight-priority metering targets the highlight-safe short AE directly,
                    // capped by the P99 highlight headroom without lifting shadows via long AE.
                    float targetTet = clamp(idealShort * compensation, minimum, maximum);
                    if (highlightPeak > 0.0) {
                        const float highlightHeadroom = 0.90;
                        float highlightCapTet = clamp(
                            current * (highlightHeadroom / max(highlightPeak, 1e-6)) * compensation,
                            minimum,
                            maximum
                        );
                        targetTet = min(targetTet, highlightCapTet);
                    }
                    shortTet = targetTet;
                    longTet = targetTet;
            #if HEAD_COUNT == 3
                    portraitGain = targetTet / current;
            #endif
                } else {
                    float effectiveLongIdeal = ideal.y;
                    if (faceWeight > 0.0 && ideal.y > 0.0) {
                        float faceIdealLong = (exp(faceLongLogit) - 1e-6) * current;
                        if (faceIdealLong > 0.0) {
                            effectiveLongIdeal = ideal.y * pow(faceIdealLong / ideal.y, faceWeight);
                        }
                    }
                    shortTet = clamp(idealShort * compensation, minimum, maximum);
                    longTet = clamp(effectiveLongIdeal * compensation, minimum, maximum);
                    float reduction = sqrt(max(longTet / (shortTet * maxRatio), 1.0));
                    shortTet *= reduction;
                    longTet /= reduction;
                    float preserved = max(max(ideal.x, minimum), longTet / max(maxRatio, 24.0));
                    float shortLimit = longTet;
            #if HEAD_COUNT == 3
                    float portraitTet = clamp(ideal.z * (longTet / max(ideal.y, 1e-6)), minimum, maximum);
                    shortLimit = min(longTet, portraitTet);
                    portraitGain = portraitTet / current;
            #endif
                    shortTet = min(min(shortTet, preserved), shortLimit);
                }
                // Keep sensor TET constraints in metering space and convert the solution back to RAW.
                // Compare short/long before dividing so GPU reciprocal rounding (e.g. x * rcp(x) < 1.0)
                // never drops a valid equal-exposure ratio below 1.0.
                float hdrRatio = longTet <= shortTet ? 1.0 : max(longTet / shortTet, 1.0);
                vec4 packed = vec4(shortTet / current * uSourceBaselineGain,
                    hdrRatio, longTet / current * uSourceBaselineGain,
                    portraitGain * uSourceBaselineGain);
                imageStore(uResult, ivec2(0), packed);
                resultValue = packed;
                debugDiagnostics = vec4(logSceneBrightness, headLogit[0], headLogit[1], faceWeight);
            }
        """.trimIndent().trimStart()
    }
}
