package com.hinnka.mycamera.hdr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import androidx.annotation.RequiresApi
import com.hinnka.mycamera.processor.GlesGpuCompletion
import com.hinnka.mycamera.raw.RawGlesProgram
import com.hinnka.mycamera.utils.LargeDirectBuffer
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.concurrent.Executors

class GpuReferenceGainmapProducer : GainmapProducer {
    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GpuReferenceGainmapProducer-GL").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var rawLumaResidualProgram = 0
    private var sidecarResidualProgram = 0
    private var packGainmapProgram = 0
    private val colorPrograms = ColorPrograms()
    private var isInitialized = false

    override suspend fun build(source: GainmapSourceSet, strength: Float): GainmapResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || source.sourceKind != SourceKind.RAW) {
            return null
        }
        val sdrBase = source.sdrBase
        if (sdrBase.isRecycled || !sdrBase.colorSpace.isEncodedSrgbFamily()) {
            PLog.e(TAG, "Rejecting RAW gainmap input outside encoded sRGB: ${sdrBase.colorSpace?.name}")
            return null
        }
        val expectedColorSpace = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        val colorReference = source.hdrColorReference
        val width = downsampleDimension(sdrBase.width, RAW_CONFIG.downsample)
        val height = downsampleDimension(sdrBase.height, RAW_CONFIG.downsample)
        if (colorReference != null) {
            val hdr = colorReference.bitmap
            if (colorReference.encoding != HdrBufferEncoding.LINEAR_SRGB || hdr.isRecycled ||
                hdr.config != Bitmap.Config.RGBA_F16 || hdr.colorSpace?.id != expectedColorSpace.id ||
                !RawColorGainmap.hasAlignedGeometry(sdrBase.width, sdrBase.height, hdr.width, hdr.height)
            ) {
                PLog.e(TAG, "Rejecting misaligned or incompatible RAW HDR color reference")
                return null
            }
        } else {
            val lut = source.lutLuminanceGainMap ?: return null
            if (lut.encoding != LuminanceGainMapEncoding.LINEAR_RATIO || lut.bitmap.isRecycled ||
                lut.bitmap.config != Bitmap.Config.RGBA_F16 || lut.bitmap.colorSpace?.id != expectedColorSpace.id ||
                lut.bitmap.width != width || lut.bitmap.height != height
            ) {
                PLog.e(TAG, "Rejecting misaligned or incompatible RAW LUT luminance gainmap input")
                return null
            }
        }
        val liveSidecar = source.rawHdrSidecarTexture
        val storedSidecar = source.rawHdrSidecarPixels
        val start = System.nanoTime()
        val reference = when {
            colorReference?.lutStack != null -> "hdr_color_texture"
            colorReference != null -> "hdr_color"
            liveSidecar != null -> "hdr_luma_texture"
            storedSidecar != null -> "hdr_luma_pixels"
            else -> "full_reference"
        }
        val result = try {
            when {
                colorReference != null -> buildColorGainmap(source, colorReference, width, height, strength)
                liveSidecar != null -> {
                    checkSidecarSize(liveSidecar.width, liveSidecar.height, liveSidecar.sdrWidth, liveSidecar.sdrHeight)
                    liveSidecar.withTexture { texture ->
                        withBorrowedGlState {
                            val residualProgram = createProgram(SIDECAR_RESIDUAL_FRAGMENT_SHADER, "sidecarResidual")
                            var packProgram = 0
                            try {
                                packProgram = createProgram(PACK_GAINMAP_FRAGMENT_SHADER, "packGainmap")
                                check(residualProgram != 0 && packProgram != 0) { "Cannot initialize RAW gainmap GL passes" }
                                renderRawGainmap(
                                    source, width, height, strength,
                                    HdrTexture(texture, liveSidecar.width, liveSidecar.height),
                                    residualProgram, packProgram,
                                )
                            } finally {
                                if (residualProgram != 0) GLES30.glDeleteProgram(residualProgram)
                                if (packProgram != 0) GLES30.glDeleteProgram(packProgram)
                            }
                        }
                    }
                }
                storedSidecar != null -> withContext(dispatcher) {
                    checkSidecarSize(storedSidecar.width, storedSidecar.height, storedSidecar.sdrWidth, storedSidecar.sdrHeight)
                    if (!ensureInitialized()) return@withContext null
                    if (sidecarResidualProgram == 0) {
                        sidecarResidualProgram = createProgram(SIDECAR_RESIDUAL_FRAGMENT_SHADER, "sidecarResidual")
                    }
                    if (sidecarResidualProgram == 0) return@withContext null
                    val uploadStart = System.nanoTime()
                    val texture = uploadSidecarTexture(storedSidecar)
                    try {
                        renderRawGainmap(
                            source, width, height, strength,
                            HdrTexture(texture, storedSidecar.width, storedSidecar.height),
                            sidecarResidualProgram, packGainmapProgram, elapsedMs(uploadStart),
                        )
                    } finally {
                        deleteTexture(texture)
                    }
                }
                else -> withContext(dispatcher) {
                    val hdr = source.hdrReference ?: return@withContext null
                    val bitmap = hdr.bitmap
                    if (hdr.encoding != HdrBufferEncoding.LINEAR_SRGB || bitmap.isRecycled ||
                        bitmap.config != Bitmap.Config.RGBA_F16 || bitmap.colorSpace?.id != expectedColorSpace.id ||
                        bitmap.width != sdrBase.width || bitmap.height != sdrBase.height
                    ) {
                        PLog.e(TAG, "Rejecting misaligned or incompatible RAW HDR bitmap")
                        return@withContext null
                    }
                    if (!ensureInitialized()) return@withContext null
                    val uploadStart = System.nanoTime()
                    withBitmapTexture(bitmap) { texture ->
                        renderRawGainmap(
                            source, width, height, strength,
                            HdrTexture(texture), rawLumaResidualProgram, packGainmapProgram, elapsedMs(uploadStart),
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            PLog.e(TAG, "GPU gainmap failed for ${source.sourceKind}: $reference", failure)
            null
        } catch (failure: OutOfMemoryError) {
            PLog.e(TAG, "GPU gainmap ran out of memory: $reference", failure)
            null
        }
        PLog.d(
            TAG,
            "GPU gainmap build took ${elapsedMs(start)}ms, source=${source.sourceKind}, " +
                "lutTransfer=$reference, success=${result != null}",
        )
        return result
    }

    private fun checkSidecarSize(width: Int, height: Int, sdrWidth: Int, sdrHeight: Int) {
        require(sdrWidth > 0 && sdrHeight > 0 &&
            width == downsampleDimension(sdrWidth, RAW_CONFIG.downsample) &&
            height == downsampleDimension(sdrHeight, RAW_CONFIG.downsample)
        ) { "RAW HDR sidecar size does not match its SDR base" }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun buildColorGainmap(
        source: GainmapSourceSet,
        reference: HdrBuffer,
        width: Int,
        height: Int,
        strength: Float,
    ): GainmapResult? {
        // withContext can discard a completed result when returning to a cancelled caller.
        var result: GainmapResult? = null
        fun render(texture: Int, programs: ColorPrograms): GainmapResult? {
            GLES30.glDisable(GLES30.GL_DITHER)
            return renderColorGainmap(
                source = source,
                hdrTexture = texture,
                requiresExposureMatch = reference.requiresExposureMatch,
                scalarMode = reference.usesScalarGain,
                width = width,
                height = height,
                strength = strength,
                programs = programs,
            ).also { result = it }
        }

        try {
            val stack = reference.lutStack
            return if (stack != null) {
                stack.renderer.withHdrLutStackTexture(reference.bitmap, stack.layers) { texture ->
                    withBorrowedGlState {
                        render(texture, stack.renderer.rawColorGainmapPrograms)
                    }
                }
            } else {
                withContext(dispatcher) {
                    if (!ensureInitialized()) return@withContext null
                    withBorrowedGlState {
                        withBitmapTexture(reference.bitmap) { texture -> render(texture, colorPrograms) }
                    }
                }
            }
        } catch (failure: Throwable) {
            result?.gainmap?.gainmapContents?.recycle()
            throw failure
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun renderColorGainmap(
        source: GainmapSourceSet,
        hdrTexture: Int,
        requiresExposureMatch: Boolean,
        scalarMode: Boolean,
        width: Int,
        height: Int,
        strength: Float,
        programs: ColorPrograms,
    ): GainmapResult? {
        val offset = if (scalarMode) RawColorGainmap.SCALAR_OFFSET else RawColorGainmap.COLOR_OFFSET
        val (residual, exposure) = withBitmapTexture(source.sdrBase) sdrUpload@{ sdrTexture ->
            // The SDR-derived HDR rendition already shares the SDR exposure anchor.
            val alignedExposure = if (requiresExposureMatch) {
                val fitSize = RawColorGainmap.FIT_SIZE
                val fit = createRenderTarget(minOf(width, fitSize), minOf(height, fitSize))
                try {
                    drawColorPair(fit, programs.fit, sdrTexture, hdrTexture, width, height)
                    readColorPixels(fit) { RawColorGainmap.fitExposure(it, fit.width * fit.height) }
                        ?: return@sdrUpload null
                } finally {
                    fit.release()
                }
            } else {
                1f
            }
            val program = programs.residual
            val colorResidual = createRenderTarget(width, height, GLES30.GL_RGBA16F)
            try {
                drawColorPair(colorResidual, program, sdrTexture, hdrTexture, width, height) {
                    GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uExposure"), alignedExposure)
                    GLES30.glUniform1f(
                        GLES30.glGetUniformLocation(program, "uStrength"), HdrGainmapStrength.coerce(strength),
                    )
                    GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uOffset"), offset)
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uScalarMode"), if (scalarMode) 1 else 0)
                }
                colorResidual to alignedExposure
            } catch (failure: Throwable) {
                colorResidual.release()
                throw failure
            }
        } ?: return null

        try {
            val range = measureColorRange(residual, programs) ?: return null
            val program = programs.encode
            val encoded = createRenderTarget(width, height)
            try {
                drawColorPass(encoded, program) {
                    bindSampler(program, "uSource", 0, residual.textureId)
                    GLES30.glUniform2f(
                        GLES30.glGetUniformLocation(program, "uGainRange"), range.minEv, range.maxEv,
                    )
                }
                val bitmap = if (scalarMode) {
                    readColorAlphaBitmap(encoded, programs.packAlpha) ?: return null
                } else {
                    val rgbBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false)
                    var readOk = false
                    try {
                        readColorPixels(encoded, rgbBitmap.rowBytes) { rgbBitmap.copyPixelsFromBuffer(it) }
                            ?: return null
                        readOk = true
                        rgbBitmap
                    } finally {
                        if (!readOk) rgbBitmap.recycle()
                    }
                }
                var complete = false
                try {
                    val gainmap = Gainmap(bitmap).apply {
                        setRatioMin(range.minRatio, range.minRatio, range.minRatio)
                        setRatioMax(range.maxRatio, range.maxRatio, range.maxRatio)
                        setGamma(1f, 1f, 1f)
                        setEpsilonSdr(offset, offset, offset)
                        setEpsilonHdr(offset, offset, offset)
                        setMinDisplayRatioForHdrTransition(1f)
                        setDisplayRatioForFullHdr(range.fullDisplayRatio)
                    }
                    complete = true
                    PLog.d(
                        TAG,
                        "RAW ${if (scalarMode) "luma" else "RGB"} gainmap exposure=$exposure " +
                            "offset=$offset range=$range size=${width}x$height",
                    )
                    return GainmapResult(gainmap, source.sourceKind, source.confidence)
                } finally {
                    if (!complete) bitmap.recycle()
                }
            } finally {
                encoded.release()
            }
        } finally {
            residual.release()
        }
    }

    private fun readColorAlphaBitmap(source: RenderTarget, packProgram: Int): Bitmap? {
        val bitmap = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ALPHA_8)
        var success = false
        try {
            val packedWidth = (bitmap.rowBytes + 3) / 4
            val packedRowBytes = packedWidth.toLong() * 4
            val packedHeight = ((bitmap.byteCount + packedRowBytes - 1) / packedRowBytes).toInt()
            val packed = createRenderTarget(packedWidth, packedHeight)
            try {
                drawColorPass(packed, packProgram) {
                    bindSampler(packProgram, "uSource", 0, source.textureId)
                    GLES30.glUniform2i(GLES30.glGetUniformLocation(packProgram, "uSourceSize"), source.width, source.height)
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(packProgram, "uPackedWidth"), packed.width)
                    GLES30.glUniform1i(GLES30.glGetUniformLocation(packProgram, "uRowBytes"), bitmap.rowBytes)
                }
                readColorPixels(packed) { bitmap.copyPixelsFromBuffer(it) } ?: return null
                success = true
                return bitmap
            } finally {
                packed.release()
            }
        } finally {
            if (!success) bitmap.recycle()
        }
    }

    private fun measureColorRange(residual: RenderTarget, programs: ColorPrograms): RawColorGainmap.Range? {
        val rangeProgram = programs.range
        var previous = residual
        try {
            do {
                val next = createRenderTarget(
                    downsampleDimension(previous.width, RawColorGainmap.REDUCTION_BLOCK),
                    downsampleDimension(previous.height, RawColorGainmap.REDUCTION_BLOCK),
                    GLES30.GL_RGBA16F,
                )
                val input = previous
                previous = next
                try {
                    drawColorPass(next, rangeProgram) {
                        bindSampler(rangeProgram, "uSource", 0, input.textureId)
                        GLES30.glUniform1i(
                            GLES30.glGetUniformLocation(rangeProgram, "uReadResidual"),
                            if (input === residual) 1 else 0,
                        )
                    }
                } finally {
                    if (input !== residual) input.release()
                }
            } while (previous.width > 1 || previous.height > 1)

            val readbackProgram = programs.rangeReadback
            val packed = createRenderTarget(2, 1)
            try {
                drawColorPass(packed, readbackProgram) {
                    bindSampler(readbackProgram, "uSource", 0, previous.textureId)
                }
                return readColorPixels(packed, read = RawColorGainmap::readRange)
            } finally {
                packed.release()
            }
        } finally {
            if (previous !== residual) previous.release()
        }
    }

    private inline fun drawColorPair(
        target: RenderTarget,
        program: Int,
        sdrTexture: Int,
        hdrTexture: Int,
        width: Int,
        height: Int,
        settings: () -> Unit = {},
    ) = drawColorPass(target, program) {
        bindSampler(program, "uSdr", 0, sdrTexture)
        bindSampler(program, "uHdr", 1, hdrTexture)
        GLES30.glUniform2i(GLES30.glGetUniformLocation(program, "uGridSize"), width, height)
        GLES30.glUniform2i(GLES30.glGetUniformLocation(program, "uDrawSize"), target.width, target.height)
        settings()
    }

    private inline fun drawColorPass(target: RenderTarget, program: Int, settings: () -> Unit) {
        GLES30.glUseProgram(program)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebufferId)
        GLES30.glViewport(0, 0, target.width, target.height)
        settings()
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        checkGlError("drawRawColorGainmap")
    }

    private inline fun <T> readColorPixels(
        target: RenderTarget,
        rowBytes: Int = target.width * 4,
        read: (ByteBuffer) -> T,
    ): T? {
        check(rowBytes % 4 == 0 && rowBytes / 4 >= target.width)
        val pixels = LargeDirectBuffer.allocate(rowBytes.toLong() * target.height, "RAW RGB gainmap readback")
            ?: return null
        try {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, target.framebufferId)
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, rowBytes / 4)
            GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
            GLES30.glReadPixels(0, 0, target.width, target.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            checkGlError("readRawColorGainmap")
            pixels.position(0)
            return read(pixels)
        } finally {
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
            LargeDirectBuffer.free(pixels)
        }
    }

    /**
     * Computes the linear-light RAW residual while keeping the LUT-rendered SDR RGB as the
     * playback color base. A single luminance gain is encoded for all three channels.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun renderRawGainmap(
        source: GainmapSourceSet,
        width: Int,
        height: Int,
        strength: Float,
        hdrTexture: HdrTexture,
        residualProgram: Int,
        packProgram: Int,
        hdrUploadMs: Double = 0.0,
    ): GainmapResult? {
        val lut = checkNotNull(source.lutLuminanceGainMap).bitmap
        val lutUploadStartNs = System.nanoTime()
        return withBitmapTexture(lut) { lutTexture ->
            val sdrUploadStartNs = System.nanoTime()
            withBitmapTexture(source.sdrBase) sdrUpload@{ sdrTexture ->
                PLog.d(
                    TAG,
                    "RAW gainmap upload timing lutMs=${elapsedMs(lutUploadStartNs, sdrUploadStartNs)} " +
                        "sdrMs=${elapsedMs(sdrUploadStartNs)} hdrMs=$hdrUploadMs",
                )
                val target = createRenderTarget(width, height)
                try {
                    val renderStartNs = System.nanoTime()
                    renderRawLumaResidualPass(target, lutTexture, sdrTexture, hdrTexture, strength, residualProgram)
                    val gainmapBitmap = readAlphaBitmap(
                        target,
                        renderSubmitMs = elapsedMs(renderStartNs),
                        packProgram = packProgram,
                    ) ?: return@sdrUpload null
                    val config = RAW_CONFIG
                    val gainmap = Gainmap(gainmapBitmap).apply {
                        setRatioMin(config.minGainRatio, config.minGainRatio, config.minGainRatio)
                        setRatioMax(config.maxGainRatio, config.maxGainRatio, config.maxGainRatio)
                        setGamma(1.0f, 1.0f, 1.0f)
                        setEpsilonSdr(EPSILON, EPSILON, EPSILON)
                        setEpsilonHdr(EPSILON, EPSILON, EPSILON)
                        setMinDisplayRatioForHdrTransition(config.minDisplayRatioForHdrTransition)
                        // This describes content gain, independent of the playback display.
                        setDisplayRatioForFullHdr(config.maxGainRatio)
                    }
                    GainmapResult(gainmap, source.sourceKind, source.confidence)
                } finally {
                    target.release()
                }
            }
        }
    }

    private fun renderRawLumaResidualPass(
        target: RenderTarget,
        lutLuminanceGainTexture: Int,
        sdrTexture: Int,
        hdrTexture: HdrTexture,
        strength: Float,
        program: Int,
    ) {
        GLES30.glUseProgram(program)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebufferId)
        GLES30.glViewport(0, 0, target.width, target.height)
        bindSampler(program, "uLutLuminanceGainTexture", 0, lutLuminanceGainTexture)
        bindSampler(program, "uSdrTexture", 1, sdrTexture)
        bindSampler(program, "uHdrTexture", 2, hdrTexture.id)
        if (hdrTexture.width > 0) {
            GLES30.glUniform2i(GLES30.glGetUniformLocation(program, "uHdrSidecarSize"), hdrTexture.width, hdrTexture.height)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(program, "uTargetSize"), target.width, target.height)
        }
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uMinGainRatio"), RAW_CONFIG.minGainRatio)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uMaxGainRatio"), RAW_CONFIG.maxGainRatio)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uOffset"), EPSILON)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uStrength"), strength)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        checkGlError("renderRawLumaResidualPass")
    }

    private fun bindSampler(program: Int, name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), unit)
    }
    private fun downsampleDimension(value: Int, downsample: Int): Int {
        val safeDownsample = downsample.coerceAtLeast(1)
        return ((value + safeDownsample - 1) / safeDownsample).coerceAtLeast(1)
    }

    private fun readAlphaBitmap(source: RenderTarget, renderSubmitMs: Double, packProgram: Int): Bitmap? {
        val setupStartNs = System.nanoTime()
        val bitmap = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ALPHA_8)
        var success = false
        try {
            // RGBA transport requires whole four-byte texels. Pack the bitmap's actual row stride
            // as a contiguous byte stream and allow at most one extra packed row's trailing bytes.
            val packedWidth = (bitmap.rowBytes + 3) / 4
            val packedRowBytes = packedWidth.toLong() * 4
            val packedHeight = ((bitmap.byteCount + packedRowBytes - 1) / packedRowBytes).toInt()
            val byteCount = packedRowBytes * packedHeight
            val packed = createRenderTarget(packedWidth, packedHeight)
            try {
                val pixels = LargeDirectBuffer.allocate(byteCount, "packed gainmap alpha readback") ?: return null
                try {
                    val setupMs = elapsedMs(setupStartNs)
                    val packStartNs = System.nanoTime()
                    renderPackedGainmap(source, packed, bitmap.rowBytes, packProgram)
                    val packSubmitMs = elapsedMs(packStartNs)
                    val gpuWaitMs = GlesGpuCompletion.awaitSubmittedWork("RAW gainmap packing", ::checkGlError)

                    val readStartNs = System.nanoTime()
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0)
                    GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                    GLES30.glReadPixels(0, 0, packed.width, packed.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
                    checkGlError("readPackedGainmap")
                    val bitmapCopyStartNs = System.nanoTime()
                    pixels.position(0)
                    bitmap.copyPixelsFromBuffer(pixels)
                    PLog.d(
                        TAG,
                        "RAW gainmap readback timing size=${source.width}x${source.height} bytes=$byteCount " +
                            "setupMs=$setupMs renderSubmitMs=$renderSubmitMs packSubmitMs=$packSubmitMs " +
                            "gpuQueueWaitMs=$gpuWaitMs readMs=${elapsedMs(readStartNs, bitmapCopyStartNs)} " +
                            "bitmapCopyMs=${elapsedMs(bitmapCopyStartNs)}",
                    )
                    success = true
                    return bitmap
                } finally {
                    LargeDirectBuffer.free(pixels)
                }
            } finally {
                packed.release()
            }
        } finally {
            if (!success) bitmap.recycle()
        }
    }

    private fun renderPackedGainmap(source: RenderTarget, packed: RenderTarget, rowBytes: Int, program: Int) {
        GLES30.glUseProgram(program)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, packed.framebufferId)
        GLES30.glViewport(0, 0, packed.width, packed.height)
        bindSampler(program, "uSource", 0, source.textureId)
        GLES30.glUniform2i(GLES30.glGetUniformLocation(program, "uSourceSize"), source.width, source.height)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uPackedWidth"), packed.width)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uRowBytes"), rowBytes)

        // Copy already-quantized RGBA8 values. Keep the residual pass's dithering state intact.
        val ditherWasEnabled = GLES30.glIsEnabled(GLES30.GL_DITHER)
        GLES30.glDisable(GLES30.GL_DITHER)
        try {
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            checkGlError("renderPackedGainmap")
        } finally {
            if (ditherWasEnabled) GLES30.glEnable(GLES30.GL_DITHER)
        }
    }

    private fun elapsedMs(startNs: Long, endNs: Long = System.nanoTime()): Double =
        (endNs - startNs) / 1_000_000.0

    private inline fun <T> withBitmapTexture(bitmap: Bitmap, block: (Int) -> T): T {
        val upload = prepareUploadBitmap(bitmap)
        try {
            val texture = uploadBitmapTexture(upload.bitmap)
            try {
                return block(texture)
            } finally {
                deleteTexture(texture)
            }
        } finally {
            upload.recycleIfTemporary()
        }
    }

    private fun uploadSidecarTexture(sidecar: RawHdrSidecarPixels): Int {
        val packedWidth = sidecar.width / 2 + sidecar.width % 2
        val byteCount = packedWidth.toLong() * sidecar.height * 4
        require(byteCount == sidecar.bytes.size.toLong()) { "Invalid RAW HDR sidecar byte count" }
        val pixels = checkNotNull(LargeDirectBuffer.allocate(byteCount, "RAW HDR luma upload"))
        try {
            pixels.put(sidecar.bytes)
            pixels.position(0)
            return uploadTexture(GLES30.GL_NEAREST) {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, packedWidth, sidecar.height,
                    0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels,
                )
            }
        } finally {
            LargeDirectBuffer.free(pixels)
        }
    }

    private fun uploadBitmapTexture(bitmap: Bitmap): Int {
        return uploadTexture(GLES30.GL_LINEAR) {
            if (bitmap.config == Bitmap.Config.RGBA_F16) {
                uploadHalfFloatBitmap(bitmap)
            } else {
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            }
        }
    }

    private inline fun uploadTexture(filter: Int, upload: () -> Unit): Int {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        val texture = textures[0]
        try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            upload()
            checkGlError("uploadTexture")
            return texture
        } catch (failure: Throwable) {
            deleteTexture(texture)
            throw failure
        }
    }

    private fun deleteTexture(texture: Int) = GLES30.glDeleteTextures(1, intArrayOf(texture), 0)

    private fun uploadHalfFloatBitmap(bitmap: Bitmap) {
        val byteCount = bitmap.byteCount.toLong()
        val buffer = LargeDirectBuffer.allocate(byteCount, "gainmap RGBA_F16 upload")
            ?: throw OutOfMemoryError("Failed to allocate ${byteCount}B for RGBA_F16 upload")
        try {
            bitmap.copyPixelsToBuffer(buffer)
            buffer.position(0)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA16F,
                bitmap.width,
                bitmap.height,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_HALF_FLOAT,
                buffer
            )
        } finally {
            LargeDirectBuffer.free(buffer)
        }
    }

    private fun prepareUploadBitmap(bitmap: Bitmap): UploadBitmap {
        if (!bitmap.isRecycled && (bitmap.config == Bitmap.Config.ARGB_8888 || bitmap.config == Bitmap.Config.RGBA_F16)) {
            return UploadBitmap(bitmap, isTemporary = false)
        }
        bitmap.copy(Bitmap.Config.ARGB_8888, false)?.let {
            return UploadBitmap(it, isTemporary = true)
        }

        val converted = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(converted).drawBitmap(bitmap, 0f, 0f, null)
        return UploadBitmap(converted, isTemporary = true)
    }

    private fun createRenderTarget(width: Int, height: Int, format: Int = GLES30.GL_RGBA8): RenderTarget {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            format,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            if (format == GLES30.GL_RGBA16F) GLES30.GL_HALF_FLOAT else GLES30.GL_UNSIGNED_BYTE,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffers[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            textures[0],
            0
        )
        val target = RenderTarget(width, height, textures[0], framebuffers[0])
        try {
            checkGlError("createRenderTarget")
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "Gainmap framebuffer is incomplete: ${width}x$height"
            }
            return target
        } catch (failure: Throwable) {
            target.release()
            throw failure
        }
    }

    private fun ensureInitialized(): Boolean {
        if (isInitialized) return true
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return false
        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)) return false
        val eglConfig = configs[0] ?: return false
        eglContext = EGL14.eglCreateContext(
            eglDisplay,
            eglConfig,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE),
            0
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false
        eglSurface = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0
        )
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return false

        rawLumaResidualProgram = createProgram(RAW_LUMA_RESIDUAL_FRAGMENT_SHADER, "rawLumaResidual")
        packGainmapProgram = createProgram(PACK_GAINMAP_FRAGMENT_SHADER, "packGainmap")
        isInitialized = rawLumaResidualProgram != 0 && packGainmapProgram != 0
        return isInitialized
    }

    private fun createProgram(fragmentSource: String, name: String): Int {
        val vertex = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        try {
            return linkProgram(vertex, fragmentSource, name)
        } finally {
            if (vertex != 0) GLES30.glDeleteShader(vertex)
        }
    }

    private inline fun <T> withBorrowedGlState(block: () -> T): T {
        val scratch = IntArray(1)
        val activeTexture = glInt(GLES30.GL_ACTIVE_TEXTURE, scratch)
        val drawFramebuffer = glInt(GLES30.GL_DRAW_FRAMEBUFFER_BINDING, scratch)
        val readFramebuffer = glInt(GLES30.GL_READ_FRAMEBUFFER_BINDING, scratch)
        val pixelPackBuffer = glInt(GLES30.GL_PIXEL_PACK_BUFFER_BINDING, scratch)
        val pixelUnpackBuffer = glInt(GLES30.GL_PIXEL_UNPACK_BUFFER_BINDING, scratch)
        val vertexArray = glInt(GLES30.GL_VERTEX_ARRAY_BINDING, scratch)
        val activeProgram = glInt(GLES30.GL_CURRENT_PROGRAM, scratch)
        val viewport = IntArray(4)
        val colorMask = IntArray(4)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, viewport, 0)
        GLES30.glGetIntegerv(GLES30.GL_COLOR_WRITEMASK, colorMask, 0)
        val pixelStore = BORROWED_PIXEL_STORE.map { glInt(it, scratch) }
        val capabilities = BORROWED_CAPABILITIES.map { GLES30.glIsEnabled(it) }
        val textures = IntArray(3)
        val samplers = IntArray(3)
        for (unit in textures.indices) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            textures[unit] = glInt(GLES30.GL_TEXTURE_BINDING_2D, scratch)
            samplers[unit] = glInt(GLES30.GL_SAMPLER_BINDING, scratch)
        }
        val ownedVao = IntArray(1)
        try {
            GLES30.glGenVertexArrays(1, ownedVao, 0)
            check(ownedVao[0] != 0) { "Cannot allocate gainmap vertex array" }
            GLES30.glBindVertexArray(ownedVao[0])
            for (unit in samplers.indices) GLES30.glBindSampler(unit, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            for (pname in BORROWED_PIXEL_STORE) {
                val value = if (pname == GLES30.GL_PACK_ALIGNMENT || pname == GLES30.GL_UNPACK_ALIGNMENT) 4 else 0
                GLES30.glPixelStorei(pname, value)
            }
            for (capability in BORROWED_CAPABILITIES) {
                if (capability == GLES30.GL_DITHER) GLES30.glEnable(capability) else GLES30.glDisable(capability)
            }
            GLES30.glColorMask(true, true, true, true)
            checkGlError("bindBorrowedGainmapState")
            return block()
        } finally {
            GLES30.glBindVertexArray(vertexArray)
            if (ownedVao[0] != 0) GLES30.glDeleteVertexArrays(1, ownedVao, 0)
            GLES30.glUseProgram(activeProgram)
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, drawFramebuffer)
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, readFramebuffer)
            GLES30.glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pixelPackBuffer)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, pixelUnpackBuffer)
            for (unit in textures.indices) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[unit])
                GLES30.glBindSampler(unit, samplers[unit])
            }
            GLES30.glActiveTexture(activeTexture)
            for (index in BORROWED_PIXEL_STORE.indices) {
                GLES30.glPixelStorei(BORROWED_PIXEL_STORE[index], pixelStore[index])
            }
            for (index in BORROWED_CAPABILITIES.indices) {
                val capability = BORROWED_CAPABILITIES[index]
                if (capabilities[index]) GLES30.glEnable(capability) else GLES30.glDisable(capability)
            }
            GLES30.glColorMask(colorMask[0] != 0, colorMask[1] != 0, colorMask[2] != 0, colorMask[3] != 0)
        }
    }

    private fun glInt(pname: Int, scratch: IntArray): Int {
        GLES30.glGetIntegerv(pname, scratch, 0)
        return scratch[0]
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            PLog.e(TAG, "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun linkProgram(vertexShader: Int, fragmentSource: String, name: String): Int {
        if (vertexShader == 0) return 0
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        if (fragmentShader == 0) return 0
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertexShader)
        GLES30.glAttachShader(program, fragmentShader)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(fragmentShader)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            PLog.e(TAG, "$name link failed: ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun checkGlError(label: String) {
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            throw IllegalStateException("$label GL error: 0x${Integer.toHexString(error)}")
        }
    }

    /** A program cache used and released only with its owning EGL context current. */
    internal class ColorPrograms {
        private val programs = mutableMapOf<String, Int>()

        val fit get() = program("rawColorFit", RawColorGainmap.EXPOSURE_FRAGMENT)
        val residual get() = program("rawColorResidual", RawColorGainmap.RESIDUAL_FRAGMENT)
        val range get() = program("rawColorRange", RawColorGainmap.RANGE_FRAGMENT)
        val rangeReadback get() = program("rawColorRangeReadback", RawColorGainmap.RANGE_READBACK_FRAGMENT)
        val encode get() = program("rawColorEncode", RawColorGainmap.ENCODE_FRAGMENT)
        val packAlpha get() = program("rawColorPackAlpha", RawColorGainmap.PACK_ALPHA_FRAGMENT)

        private fun program(name: String, fragment: String): Int = programs.getOrPut(name) {
            RawGlesProgram.linkFragment(VERTEX_SHADER, fragment, name).also {
                check(it != 0) { "Cannot initialize $name" }
            }
        }

        fun release() {
            programs.values.forEach { GLES30.glDeleteProgram(it) }
            programs.clear()
        }
    }

    private data class Config(
        val minGainRatio: Float,
        val maxGainRatio: Float,
        val minDisplayRatioForHdrTransition: Float = 1.0f,
        val downsample: Int,
    )

    private data class HdrTexture(val id: Int, val width: Int = 0, val height: Int = 0)

    private data class RenderTarget(
        val width: Int,
        val height: Int,
        val textureId: Int,
        val framebufferId: Int,
    ) {
        fun release() {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(framebufferId), 0)
        }
    }

    private data class UploadBitmap(
        val bitmap: Bitmap,
        val isTemporary: Boolean,
    ) {
        fun recycleIfTemporary() {
            if (isTemporary && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    companion object {
        private const val TAG = "GpuReferenceGainmapProducer"
        private const val RAW_DOWNSAMPLE = RawGainmapMath.DOWNSAMPLE
        private const val RAW_MIN_GAIN_RATIO = RawGainmapMath.MIN_GAIN_RATIO
        private const val RAW_MAX_GAIN_RATIO = RawGainmapMath.MAX_GAIN_RATIO
        private const val EPSILON = RawGainmapMath.OFFSET
        private val RAW_CONFIG = Config(
            minGainRatio = RAW_MIN_GAIN_RATIO,
            maxGainRatio = RAW_MAX_GAIN_RATIO,
            downsample = RAW_DOWNSAMPLE,
        )
        private val BORROWED_PIXEL_STORE = intArrayOf(
            GLES30.GL_PACK_ALIGNMENT, GLES30.GL_PACK_ROW_LENGTH,
            GLES30.GL_PACK_SKIP_PIXELS, GLES30.GL_PACK_SKIP_ROWS,
            GLES30.GL_UNPACK_ALIGNMENT, GLES30.GL_UNPACK_ROW_LENGTH,
            GLES30.GL_UNPACK_SKIP_PIXELS, GLES30.GL_UNPACK_SKIP_ROWS,
        )
        private val BORROWED_CAPABILITIES = intArrayOf(
            GLES30.GL_BLEND, GLES30.GL_DEPTH_TEST, GLES30.GL_STENCIL_TEST, GLES30.GL_SCISSOR_TEST,
            GLES30.GL_CULL_FACE, GLES30.GL_RASTERIZER_DISCARD, GLES30.GL_DITHER,
        )

        private val VERTEX_SHADER = """
            #version 300 es
            out vec2 vTexCoord;
            void main() {
                vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
                vTexCoord = vec2(corner.x, 1.0 - corner.y);
            }
        """.trimIndent()

        private val PACK_GAINMAP_FRAGMENT_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;

            uniform highp sampler2D uSource;
            uniform ivec2 uSourceSize;
            uniform int uPackedWidth;
            uniform int uRowBytes;
            out vec4 fragColor;

            float readBitmapByte(ivec2 packedPosition, int lane) {
                int row = packedPosition.y;
                int column = packedPosition.x * 4 + lane;
                int packedRowBytes = uPackedWidth * 4;
                if (uRowBytes != packedRowBytes) {
                    int byteIndex = row * packedRowBytes + column;
                    row = byteIndex / uRowBytes;
                    column = byteIndex - row * uRowBytes;
                }
                if (row >= uSourceSize.y || column >= uSourceSize.x) return 0.0;
                return texelFetch(uSource, ivec2(column, uSourceSize.y - 1 - row), 0).r;
            }

            void main() {
                ivec2 position = ivec2(gl_FragCoord.xy);
                fragColor = vec4(readBitmapByte(position, 0), readBitmapByte(position, 1),
                    readBitmapByte(position, 2), readBitmapByte(position, 3));
            }
        """.trimIndent()

        /**
         * Transfer the LUT's luminance ratio onto the complete linear-sRGB HDR reference.
         * With sidecar = (SDR_after + offset) / (SDR_before + offset), the encoded gain is
         * (HDR_before + offset) / (SDR_before + offset). LUT rendering changes the playback
         * base without introducing a second HDR contrast curve at absolute white.
         */
        private val RAW_LUMA_RESIDUAL_FRAGMENT_SHADER = residualFragmentShader(packedHdr = false)
        private val SIDECAR_RESIDUAL_FRAGMENT_SHADER = residualFragmentShader(packedHdr = true)

        private fun residualFragmentShader(packedHdr: Boolean) = """
            #version 300 es
            #define PACKED_HDR ${if (packedHdr) 1 else 0}
            precision highp float;
            precision highp int;
            in vec2 vTexCoord;
            out vec4 fragColor;
            uniform sampler2D uLutLuminanceGainTexture;
            uniform sampler2D uSdrTexture;
            #if PACKED_HDR
            uniform highp sampler2D uHdrTexture;
            uniform ivec2 uHdrSidecarSize;
            uniform ivec2 uTargetSize;
            #else
            uniform sampler2D uHdrTexture;
            #endif
            uniform float uMinGainRatio;
            uniform float uMaxGainRatio;
            uniform float uOffset;
            uniform float uStrength;

            const vec3 LINEAR_SRGB_LUMA = vec3(0.2126, 0.7152, 0.0722);

            float srgbToLinear(float value) {
                float safeValue = clamp(value, 0.0, 1.0);
                return safeValue <= 0.04045
                    ? safeValue / 12.92
                    : pow((safeValue + 0.055) / 1.055, 2.4);
            }

            vec3 srgbToLinear(vec3 value) {
                return vec3(
                    srgbToLinear(value.r),
                    srgbToLinear(value.g),
                    srgbToLinear(value.b)
                );
            }

            #if PACKED_HDR
            float readSidecarLuma(ivec2 p) {
                p = clamp(p, ivec2(0), uHdrSidecarSize - ivec2(1));
                vec4 rgba = texelFetch(uHdrTexture, ivec2(p.x / 2, p.y), 0);
                uvec4 bytes = uvec4(round(rgba * 255.0));
                uint halfPair = bytes.r | (bytes.g << 8u) | (bytes.b << 16u) | (bytes.a << 24u);
                vec2 pair = unpackHalf2x16(halfPair);
                return (p.x & 1) == 0 ? pair.x : pair.y;
            }
            #endif

            float hdrLuminance() {
                #if PACKED_HDR
                if (all(equal(uHdrSidecarSize, uTargetSize))) {
                    ivec2 p = ivec2(gl_FragCoord.xy);
                    // Packed row 0 is the first Bitmap row. Our draw target uses bottom-left origin.
                    return readSidecarLuma(ivec2(p.x, uTargetSize.y - 1 - p.y));
                }
                vec2 position = vTexCoord * vec2(uHdrSidecarSize) - 0.5;
                ivec2 p = ivec2(floor(position));
                vec2 weight = fract(position);
                float row0 = mix(readSidecarLuma(p), readSidecarLuma(p + ivec2(1, 0)), weight.x);
                float row1 = mix(readSidecarLuma(p + ivec2(0, 1)), readSidecarLuma(p + ivec2(1, 1)), weight.x);
                return mix(row0, row1, weight.y);
                #else
                vec3 linearRgb = max(texture(uHdrTexture, vTexCoord).rgb, vec3(0.0));
                return max(dot(linearRgb, LINEAR_SRGB_LUMA), 0.0);
                #endif
            }

            void main() {
                vec3 sdrLinear = srgbToLinear(texture(uSdrTexture, vTexCoord).rgb);
                float sdrLuma = max(dot(sdrLinear, LINEAR_SRGB_LUMA), 0.0);
                float hdrLuma = hdrLuminance();
                float lutLumaGain = max(
                    texture(uLutLuminanceGainTexture, vTexCoord).r,
                    0.0
                );
                float targetHdrLuma = max(
                    (hdrLuma + uOffset) * lutLumaGain - uOffset,
                    0.0
                );
                float candidateRatio = clamp(
                    (targetHdrLuma + uOffset) / (sdrLuma + uOffset),
                    uMinGainRatio,
                    uMaxGainRatio
                );

                float normalizedStrength = clamp(uStrength, 0.25, 2.0);
                float strengthRatio = clamp(
                    1.0 + (candidateRatio - 1.0) * normalizedStrength,
                    uMinGainRatio,
                    uMaxGainRatio
                );
                float gainEv = log2(strengthRatio);
                float minGainEv = log2(uMinGainRatio);
                float maxGainEv = log2(uMaxGainRatio);
                float normalized = (gainEv - minGainEv) / (maxGainEv - minGainEv);
                fragColor = vec4(vec3(clamp(normalized, 0.0, 1.0)), 1.0);
            }
        """.trimIndent()

    }
}
