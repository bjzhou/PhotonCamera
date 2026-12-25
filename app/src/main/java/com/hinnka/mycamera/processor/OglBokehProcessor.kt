package com.hinnka.mycamera.processor

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.opengl.EGL14
import android.opengl.GLES30
import android.opengl.GLES31
import android.opengl.GLUtils
import android.os.SystemClock
import com.hinnka.mycamera.hdr.isEncodedSrgbFamily
import com.hinnka.mycamera.lut.GlUtils
import com.hinnka.mycamera.lut.Shaders
import com.hinnka.mycamera.ml.RelativeDepthMap
import com.hinnka.mycamera.ml.SubjectMask
import com.hinnka.mycamera.ml.SubjectMaskRegion
import com.hinnka.mycamera.utils.LargeDirectBuffer
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * Lightroom Lens Blur's scalar-depth rendering path with model depth or a portrait matte.
 *
 * 1. Guide the base depth with RGB and refine it with a discontinuity-weighted
 *    median. Use portrait alpha to mix in the estimated subject depth for
 *    focal sampling and CoC calculation.
 * 2. Highlight guide: LoG peaks, disc dilation and tanh weighting of the luminance.
 * 3. Per splat domain: signed CoC from the ramped focal range, far-side spread,
 *    near / far radius histograms.
 * 4. Per row strip, scatter each near band from large to small and each far
 *    band from small to large. Integrate each domain and combine the bands
 *    in one scene accumulator with AlphaBlendRev. The swirl profile stretches
 *    off-axis PSFs tangentially in the same scatter pass.
 * 5. Normalize scene color by coverage.
 */
class OglBokehProcessor {
    companion object {
        private const val TAG = "OglBokehProcessor"
        private const val GUIDE_SHORT_EDGE = 512
        private const val DEPTH_GUIDE_SHORT_EDGE = 1920
        private const val STRIP_ROWS = 256
        /** Rows per full-resolution readback submission. */
        private const val OUTPUT_BAND_ROWS = 512
        private const val SPREAD_CAP_PIXELS = 10f
        private const val BOOST_RADIUS_FRACTION = 0.005f
        private const val NEAR_PASS = true
        private const val FAR_PASS = false

        /** `fast_guided_filter(guide, depth, max(short edge / 512, 5), s = 2, eps = 6.5025 / 255^2)`. */
        private const val GUIDED_KERNEL_DIVISOR = 512
        private const val GUIDED_MIN_KERNEL = 5
        private const val GUIDED_SUBSAMPLING = 2
        private const val GUIDED_EPSILON = 1e-4f

        /** `cr_stage_refine_depth` at internal parameter 10 = 0.5: radius 10 full-resolution px, sigma 50 bins. */
        private const val DEPTH_MEDIAN_RADIUS = 10
        private const val DEPTH_MEDIAN_SIGMA_BINS = 50f
        private const val DEPTH_MEDIAN_FLAT_THRESHOLD = 0.01f
        private const val DEPTH_MEDIAN_EDGE_WEIGHT = 1e-5f

        /** Indirect dispatch arguments (x, y, z) and padding ahead of the median tile list. */
        private const val TILE_LIST_HEADER_WORDS = 4
        private const val GPU_SLICES_IN_FLIGHT = 2
    }

    private sealed interface FocusTarget {
        data class Point(val x: Float, val y: Float) : FocusTarget
        data class Subject(val range: LensBlurFocalRange, val source: DepthBokehSubject.Source) : FocusTarget
        data class Matte(val range: LensBlurFocalRange) : FocusTarget
    }

    private data class MatteTexture(val texture: Int, val region: SubjectMaskRegion)

    private data class PortraitTexture(
        val base: MatteTexture,
        val depth: Float,
        val detail: MatteTexture?,
    )

    private data class FocalLayerTextures(val coverage: Int, val guideGrid: Int?, val rgbEncoding: Int)

    private data class DomainTargets(
        val domain: LensBlurSplatDomain,
        val width: Int,
        val height: Int,
        val cocTexture: Int,
        val psf: LensBlurPsfBank,
        val psfBuffer: Int,
    )

    private data class DomainStrip(
        val domainIndex: Int,
        val rowLow: Int,
        val rowHigh: Int,
        val sourceLow: Int,
        val sourceGroups: Int,
    ) {
        fun hasBand(rows: IntArray, bit: Int): Boolean {
            val tileSize = GlesComputeWorkGroup.IMAGE_TILE_SIZE
            val first = sourceLow / tileSize
            // Keep the padded lanes the scatter dispatch can actually read.
            val end = min(rows.size, GlesComputeWorkGroup.imageGroupCount(sourceLow + sourceGroups * tileSize))
            for (row in first until end) {
                if (rows[row] and bit != 0) return true
            }
            return false
        }
    }

    private var guidedPrefilterProgramId = 0
    private var focalSamplesProgramId = 0
    private var guidedMomentsProgramId = 0
    private var guidedSolveProgramId = 0
    private var guidedMeanProgramId = 0
    private var guidedApplyProgramId = 0
    private var depthMedianMetaProgramId = 0
    private var depthMedianSlidingProgramId = 0
    private var depthMedianTileProgramId = 0
    private var halfMedianSlidingProgramId = 0
    private var halfMedianTileProgramId = 0
    private var cocProgramId = 0
    private var cocSpreadProgramId = 0
    private var guideLuminanceProgramId = 0
    private var guideGradientProgramId = 0
    private var guideCombineProgramId = 0
    private var maxProgramId = 0
    private var bandCoverageProgramId = 0
    private var scatterProgramId = 0
    private var integrateProgramId = 0
    private var upsampleAddProgramId = 0
    private var alphaBlendProgramId = 0
    private var sharpBlendProgramId = 0
    private var storeProgramId = 0
    private var clearProgramId = 0
    private var vertexBufferId = 0
    private var texCoordBufferId = 0
    private var indexBufferId = 0

    private var eglDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface = EGL14.EGL_NO_SURFACE

    private var gpuWindow: GlesGpuScheduler.PassWindow? = null
    private var passTiming: BokehPassTiming? = null
    private val textures = mutableSetOf<Int>()
    private val buffers = mutableSetOf<Int>()
    private var maxStorageBlockSize = 0L

    internal fun applyBokeh(
        originalImage: Bitmap,
        lowResDepthMap: RelativeDepthMap?,
        focusX: Float?,
        focusY: Float?,
        aperture: Float,
        bokehStyle: BokehStyle = BokehStyle.NATURAL,
        automaticSubject: DepthBokehSubject.Range? = null,
        portrait: PortraitBokehDepth.Result? = null,
    ): Bitmap? {
        val startedAtMs = SystemClock.elapsedRealtime()
        try {
            val focus = if (lowResDepthMap == null) {
                FocusTarget.Matte(requireNotNull(portrait).focusRange)
            } else {
                resolveFocus(lowResDepthMap, focusX, focusY, automaticSubject, portrait)
            }
            val halfFloatOutput = originalImage.config == Bitmap.Config.RGBA_F16
            val colorSpace = originalImage.colorSpace
            val linearInput = colorSpace?.id ==
                ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB).id
            val width = originalImage.width
            val height = originalImage.height
            val originalLongEdge = max(width, height)
            val params = LensBlurParams.forAperture(aperture, bokehStyle)
            val tangentialSwirl = bokehStyle == BokehStyle.DEFAULT
            val layout = LensBlurLayout(originalLongEdge, 1f, params)
            if (layout.maxRadius == 0f) return originalImage
            val banks = layout.domains.map { domain ->
                LensBlurPsfBank.obtain(
                    params,
                    maxRadius = domain.maxRadius * domain.scale,
                    domainScale = domain.scale,
                    originalLongEdge = originalLongEdge,
                )
            }
            PLog.d(
                TAG,
                "Lens blur: style=$bokehStyle, fNumber=$aperture, amount=${params.blurAmount}, " +
                    "focus=$focus, maxRadius=${layout.maxRadius}, " +
                    "domains=${layout.domains}, " +
                    "output=${width}x$height",
            )

            initEGL(originalImage.width, originalImage.height)
            gpuWindow = GlesGpuScheduler.PassWindow(TAG, GPU_SLICES_IN_FLIGHT)
            initGL(DEPTH_MEDIAN_RADIUS, halfFloatOutput, useModelDepth = lowResDepthMap != null)
            passTiming = BokehPassTiming.create()
            GLES30.glDisable(GLES30.GL_DITHER)
            GLES30.glDisable(GLES30.GL_BLEND)

            val inputTex = track(createTexture(originalImage))
            val lowResDepthTex = track(if (lowResDepthMap != null) {
                createDepthTexture(lowResDepthMap)
            } else {
                // The portrait matte supplies foreground coverage over a single far background plane.
                createR8Texture(1, 1, GLES30.GL_LINEAR, "portrait background depth") { it.put(255.toByte()) }
            })
            val renderStartedAtMs = SystemClock.elapsedRealtime()

            val fbo = IntArray(1)
            GLES30.glGenFramebuffers(1, fbo, 0)
            try {
                val framebuffer = fbo[0]
                val guidedDepthTex = if (lowResDepthMap != null) {
                    val guideScale = min(1f, DEPTH_GUIDE_SHORT_EDGE.toFloat() / min(width, height))
                    val guidedWidth = max((width * guideScale).roundToInt(), 1)
                    val guidedHeight = max((height * guideScale).roundToInt(), 1)
                    renderGuidedDepth(
                        inputTex, lowResDepthTex, guidedWidth, guidedHeight, log2(1f / guideScale), linearInput,
                    ).also { release(lowResDepthTex) }
                } else lowResDepthTex
                val portraitTexture = portrait?.let {
                    PortraitTexture(
                        MatteTexture(track(createPortraitMatteTexture(it.matte.base)), it.matte.base.region),
                        LensBlurFocalRange.depthCode(it.representativeDisparity) / 255f,
                        it.matte.detail?.let { detail ->
                            MatteTexture(track(createPortraitMatteTexture(detail)), detail.region)
                        },
                    )
                }
                val focalRange = when (focus) {
                    is FocusTarget.Point -> sampleFocalRange(guidedDepthTex, width, height, focus, portraitTexture)
                    is FocusTarget.Subject -> focus.range
                    is FocusTarget.Matte -> focus.range
                }
                PLog.d(TAG, "Lens blur focal range: $focalRange")
                val depthSubmittedAtMs = SystemClock.elapsedRealtime()
                val focalLayer = if (portraitTexture == null && lowResDepthMap != null) {
                    LensBlurFocalMatte.estimate(originalImage, lowResDepthMap, focalRange)
                        ?.let { layer ->
                            val rgbEncoding = when {
                                colorSpace == null || colorSpace.isEncodedSrgbFamily() -> 1
                                linearInput || colorSpace.id == ColorSpace.get(ColorSpace.Named.LINEAR_SRGB).id -> 2
                                else -> 0
                            }
                            FocalLayerTextures(
                                createFocalLayerTexture(layer),
                                if (rgbEncoding == 0) null else createFocalGuideGridTexture(layer),
                                rgbEncoding,
                            )
                        }
                } else null
                val matteFinishedAtMs = SystemClock.elapsedRealtime()

                val guideStartedAtMs = SystemClock.elapsedRealtime()
                val (guideTex, highlightScale) = renderHighlightGuide(framebuffer, inputTex, originalImage, linearInput)
                val guideFinishedAtMs = SystemClock.elapsedRealtime()
                val psfWaitStartedAtMs = SystemClock.elapsedRealtime()
                val psfBanks = banks.map { it.join() }
                val psfWaitMs = SystemClock.elapsedRealtime() - psfWaitStartedAtMs
                val cocStartedAtMs = SystemClock.elapsedRealtime()
                val targets = layout.domains.mapIndexed { index, domain ->
                    val domainWidth = ceilDiv(width, 1 shl domain.level)
                    val domainHeight = ceilDiv(height, 1 shl domain.level)
                    val refinedDepth = if (lowResDepthMap != null) {
                        renderRefinedDepth(guidedDepthTex, domainWidth, domainHeight, domain.level)
                    } else guidedDepthTex
                    val cocTexture = renderCoc(
                        framebuffer, refinedDepth, domain, domainWidth, domainHeight, focalRange, params, layout,
                        portraitTexture, focalLayer, inputTex, width, height,
                    )
                    if (refinedDepth != guidedDepthTex) release(refinedDepth)
                    DomainTargets(
                        domain = domain,
                        width = domainWidth,
                        height = domainHeight,
                        cocTexture = cocTexture,
                        psf = psfBanks[index],
                        psfBuffer = createIntBuffer(psfBanks[index].data, "lens blur PSF bank"),
                    )
                }
                release(guidedDepthTex)
                portraitTexture?.let {
                    release(it.base.texture)
                    it.detail?.let { detail -> release(detail.texture) }
                }
                focalLayer?.let {
                    release(it.coverage)
                    it.guideGrid?.let(::release)
                }

                val bandRows = buildBandCoverage(targets, layout)
                val activeMask = bandRows.fold(0) { mask, rows -> rows.fold(mask, Int::or) }
                val nearBands = layout.activeBands(activeMask, NEAR_PASS).reversed()
                val farBands = layout.activeBands(activeMask, FAR_PASS)
                val cocFinishedAtMs = SystemClock.elapsedRealtime()

                val outputFormat = if (halfFloatOutput) GLES30.GL_RGBA16F else GLES30.GL_RGBA8
                val outputTex = track(createStorageTexture(width, height, outputFormat))
                renderStrips(
                    targets, layout, params, nearBands, farBands, bandRows, inputTex, guideTex, highlightScale,
                    width, height, outputTex, outputFormat, linearInput, tangentialSwirl,
                    hasSharpLayer = portraitTexture != null || focalLayer != null,
                )
                val stripsSubmittedAtMs = SystemClock.elapsedRealtime()
                release(guideTex)
                targets.forEach { target ->
                    release(target.cocTexture)
                    releaseBuffer(target.psfBuffer)
                }
                release(inputTex)
                bindTargets(framebuffer, outputTex)
                requireFramebufferComplete("full-resolution lens blur output")
                GLES30.glFinish()
                val renderFinishedAtMs = SystemClock.elapsedRealtime()

                val result = readback(originalImage, outputTex, halfFloatOutput) ?: return null
                val readbackFinishedAtMs = SystemClock.elapsedRealtime()
                passTiming?.report()
                PLog.d(
                    TAG,
                    "Lens blur completed: nearBands=$nearBands, farBands=$farBands, " +
                        "total=${readbackFinishedAtMs - startedAtMs}ms, " +
                        "depthSubmit=${depthSubmittedAtMs - renderStartedAtMs}ms, " +
                        "focalMatte=${matteFinishedAtMs - depthSubmittedAtMs}ms, " +
                        "highlightGuide=${guideFinishedAtMs - guideStartedAtMs}ms, " +
                        "cocAndBandCoverage=${cocFinishedAtMs - cocStartedAtMs}ms, " +
                        "stripsSubmit=${stripsSubmittedAtMs - cocFinishedAtMs}ms, " +
                        "psfs=${psfBanks.map { it.psfCount }}, psfBuild=${psfBanks.map { it.buildMillis }}ms " +
                        "(wait ${psfWaitMs}ms), " +
                        "setupUpload=${renderStartedAtMs - startedAtMs}ms, " +
                        "render=${renderFinishedAtMs - renderStartedAtMs}ms, " +
                        "readback=${readbackFinishedAtMs - renderFinishedAtMs}ms",
                )
                return result
            } finally {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glDeleteFramebuffers(1, fbo, 0)
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Error applying OGL Bokeh: ${e.message}")
            return null
        } finally {
            passTiming = null
            releaseGL()
        }
    }

    private fun resolveFocus(
        depth: RelativeDepthMap,
        x: Float?,
        y: Float?,
        automaticSubject: DepthBokehSubject.Range?,
        portrait: PortraitBokehDepth.Result?,
    ): FocusTarget {
        val point = if (x != null && y != null && x.isFinite() && y.isFinite()) {
            FocusTarget.Point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        } else {
            null
        }
        if (portrait != null && point == null) {
            return FocusTarget.Matte(portrait.focusRange)
        }
        if (point != null) return point
        val subject = automaticSubject ?: DepthBokehSubject.detect(depth)
        return FocusTarget.Subject(
            LensBlurFocalRange.forSubject(subject.minDisparity, subject.maxDisparity),
            subject.source,
        )
    }

    /**
     * `fast_guided_filter` of the model depth with the colour guide at the
     * depth model guide resolution. Moments and coefficients use fp32 SSBOs.
     * The output's red channel carries normalized Camera Raw depth.
     */
    private fun renderGuidedDepth(
        inputTex: Int,
        depthTex: Int,
        width: Int,
        height: Int,
        sourceLod: Float,
        linearInput: Boolean,
    ): Int {
        val halfWidth = max(width / GUIDED_SUBSAMPLING, 1)
        val halfHeight = max(height / GUIDED_SUBSAMPLING, 1)
        val kernelSize = max(min(width, height) / GUIDED_KERNEL_DIVISOR, GUIDED_MIN_KERNEL)
        val groupsX = GlesComputeWorkGroup.imageGroupCount(halfWidth)
        val outputGroupsX = GlesComputeWorkGroup.imageGroupCount(width)

        val guideTex = track(createStorageTexture(width, height, GLES30.GL_RGBA8))
        useProgram(guidedPrefilterProgramId)
        bindSampler(guidedPrefilterProgramId, "uInputTexture", 0, inputTex)
        bindSampler(guidedPrefilterProgramId, "uDepthTexture", 1, depthTex)
        uniform2i(guidedPrefilterProgramId, "uSize", width, height)
        uniform1f(guidedPrefilterProgramId, "uSourceLod", sourceLod)
        uniform1i(guidedPrefilterProgramId, "uLinearInput", if (linearInput) 1 else 0)
        GLES31.glBindImageTexture(0, guideTex, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8)
        paced("guide prefilter") {
            profileDispatch("guided.prefilter", outputGroupsX, GlesComputeWorkGroup.imageGroupCount(height))
        }
        GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT)
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8)

        // Each output strip needs one bilinear margin and the two vertical box
        // windows. Keep halo pixels in the same global sampling grid as the strip.
        val halo = 2 * (kernelSize / 2) + 1
        val halfStripRows = STRIP_ROWS / GUIDED_SUBSAMPLING
        val stripPixels = halfWidth.toLong() * min(halfHeight, halfStripRows + 2 * halo)
        val moments = createBuffer(stripPixels * 14 * 4, "guided filter moments")
        val coefficients = createBuffer(stripPixels * 16, "guided filter coefficients")
        val meanScratch = createBuffer(stripPixels * 16, "guided filter coefficient mean")
        val depthImage = track(createStorageTexture(width, height, GLES30.GL_RGBA8))
        GLES31.glBindImageTexture(0, depthImage, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8)

        for (first in 0 until height step STRIP_ROWS) {
            val rows = min(STRIP_ROWS, height - first)
            val firstHalfRow = max(first / GUIDED_SUBSAMPLING - halo, 0)
            val lastHalfRow = min(ceilDiv(first + rows, GUIDED_SUBSAMPLING) + halo, halfHeight)
            val readRows = lastHalfRow - firstHalfRow
            val groupsY = GlesComputeWorkGroup.imageGroupCount(readRows)
            paced("guided depth strip") {
                useProgram(guidedMomentsProgramId)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, moments)
                bindSampler(guidedMomentsProgramId, "uGuideTexture", 0, guideTex)
                uniform2i(guidedMomentsProgramId, "uSize", halfWidth, readRows)
                uniform1i(guidedMomentsProgramId, "uFullRows", halfHeight)
                uniform1i(guidedMomentsProgramId, "uFirstRow", firstHalfRow)
                uniform1i(guidedMomentsProgramId, "uKernelSize", kernelSize)
                profileDispatch("guided.moments", groupsX, groupsY)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)

                useProgram(guidedSolveProgramId)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, moments)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, coefficients)
                uniform2i(guidedSolveProgramId, "uSize", halfWidth, readRows)
                uniform1i(guidedSolveProgramId, "uKernelSize", kernelSize)
                uniform1f(guidedSolveProgramId, "uEpsilon", GUIDED_EPSILON)
                profileDispatch("guided.solve", groupsX, groupsY)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)

                useProgram(guidedMeanProgramId)
                uniform2i(guidedMeanProgramId, "uSize", halfWidth, readRows)
                uniform1i(guidedMeanProgramId, "uKernelSize", kernelSize)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, coefficients)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, meanScratch)
                uniform2i(guidedMeanProgramId, "uDirection", 1, 0)
                profileDispatch("guided.meanHorizontal", groupsX, groupsY)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, meanScratch)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, coefficients)
                uniform2i(guidedMeanProgramId, "uDirection", 0, 1)
                profileDispatch("guided.meanVertical", groupsX, groupsY)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)

                useProgram(guidedApplyProgramId)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, coefficients)
                bindSampler(guidedApplyProgramId, "uGuideTexture", 0, guideTex)
                uniform2i(guidedApplyProgramId, "uHalfSize", halfWidth, halfHeight)
                uniform1i(guidedApplyProgramId, "uFirstRow", firstHalfRow)
                uniform1i(guidedApplyProgramId, "uOutputRow", first)
                uniform1i(guidedApplyProgramId, "uOutputRows", rows)
                profileDispatch("guided.apply", outputGroupsX, GlesComputeWorkGroup.imageGroupCount(rows))
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
            }
        }
        GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT)
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA8)
        releaseBuffer(moments)
        releaseBuffer(coefficients)
        releaseBuffer(meanScratch)
        release(guideTex)
        requireNoGlError("guided depth filter")
        return depthImage
    }

    private fun sampleFocalRange(
        depthTex: Int,
        width: Int,
        height: Int,
        point: FocusTarget.Point,
        portrait: PortraitTexture?,
    ): LensBlurFocalRange {
        val x = point.x * width
        val y = point.y * height
        val buffer = createBuffer(4L * Float.SIZE_BYTES, "lens blur focal samples")
        useProgram(focalSamplesProgramId)
        bindSampler(focalSamplesProgramId, "uDepthTexture", 0, depthTex)
        bindPortraitDepth(focalSamplesProgramId, depthTex, portrait)
        uniform2i(focalSamplesProgramId, "uImageSize", width, height)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer)
        GLES31.glUniform4i(
            GLES31.glGetUniformLocation(focalSamplesProgramId, "uBounds"),
            (x - 1f).roundToInt().coerceIn(0, width - 1),
            (y - 1f).roundToInt().coerceIn(0, height - 1),
            ((x + 1f).roundToInt() - 1).coerceIn(0, width - 1),
            ((y + 1f).roundToInt() - 1).coerceIn(0, height - 1),
        )
        profileDispatch("depth.focalSamples", 1, 1)
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
        val disparity = withMappedIntBuffer(buffer, 4) { data ->
            FloatArray(4) { 1f - Float.fromBits(data.get(it)) }
        }
        releaseBuffer(buffer)
        requireNoGlError("lens blur focal samples")
        return LensBlurFocalRange.forPointSamples(disparity)
    }

    private fun renderRefinedDepth(depthTex: Int, width: Int, height: Int, level: Int): Int {
        if (level == 1 && halfMedianSlidingProgramId == 0) {
            halfMedianSlidingProgramId = createComputeProgram(
                BokehShaders.depthMedianSlidingComputeShader(DEPTH_MEDIAN_RADIUS / 2), "half depth median sliding",
            )
            halfMedianTileProgramId = createComputeProgram(
                BokehShaders.depthMedianTileComputeShader(DEPTH_MEDIAN_RADIUS / 2), "half depth median tiles",
            )
        }
        val slidingProgram = if (level == 0) depthMedianSlidingProgramId else halfMedianSlidingProgramId
        val tileProgram = if (level == 0) depthMedianTileProgramId else halfMedianTileProgramId
        val refinedDepthTex = track(createStorageTexture(width, height))
        val metaTex = track(createNearestStorageTexture(width, height, GLES30.GL_R32UI))
        val chunkRows = ceilDiv(height, GlesComputeWorkGroup.IMAGE_TILE_SIZE)
        val chunkTex = track(createNearestStorageTexture(width, chunkRows, GLES30.GL_R32UI))
        val groupsX = GlesComputeWorkGroup.imageGroupCount(width)
        // Alternating lists: resetting one band's header never waits for the previous band's dispatch.
        val tileLists = IntArray(2) {
            createBuffer(
                (TILE_LIST_HEADER_WORDS + groupsX.toLong() * BokehShaders.DEPTH_MEDIAN_BAND_ROWS / 8) * 4,
                "depth median tile list",
            )
        }
        val bandGroupRows = BokehShaders.DEPTH_MEDIAN_BAND_ROWS / GlesComputeWorkGroup.IMAGE_TILE_SIZE
        val bandCount = ceilDiv(height, BokehShaders.DEPTH_MEDIAN_BAND_ROWS)
        val slidingGroupsPerBand = BokehShaders.DEPTH_MEDIAN_BAND_ROWS / BokehShaders.DEPTH_MEDIAN_SLIDING_GROUP_ROWS

        useProgram(depthMedianMetaProgramId)
        GLES31.glBindImageTexture(0, metaTex, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32UI)
        GLES31.glBindImageTexture(1, chunkTex, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32UI)
        bindSampler(depthMedianMetaProgramId, "uDepthTexture", 0, depthTex)
        uniform2i(depthMedianMetaProgramId, "uSize", width, height)
        uniform1f(depthMedianMetaProgramId, "uFlatThreshold", DEPTH_MEDIAN_FLAT_THRESHOLD)
        for (band in 0 until bandCount) {
            paced("depth median meta") {
                uniform1i(depthMedianMetaProgramId, "uGroupRowOffset", band * bandGroupRows)
                profileDispatch("depth.medianMeta", groupsX, min(bandGroupRows, chunkRows - band * bandGroupRows))
            }
        }
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
        GLES31.glBindImageTexture(1, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32UI)

        val header = ByteBuffer.allocateDirect(TILE_LIST_HEADER_WORDS * 4).order(ByteOrder.nativeOrder())
        header.asIntBuffer().put(intArrayOf(0, 1, 1, 0))
        GLES31.glBindImageTexture(0, refinedDepthTex, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
        GLES31.glBindImageTexture(1, metaTex, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32UI)
        GLES31.glBindImageTexture(2, chunkTex, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32UI)
        for (band in 0 until bandCount) {
            val tileList = tileLists[band % 2]
            paced("depth median") {
                header.position(0)
                GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, tileList)
                GLES31.glBufferSubData(GLES31.GL_SHADER_STORAGE_BUFFER, 0, TILE_LIST_HEADER_WORDS * 4, header)
                GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
                GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, tileList)
                GLES31.glBindBuffer(GLES31.GL_DISPATCH_INDIRECT_BUFFER, tileList)

                useProgram(slidingProgram)
                uniform1f(slidingProgram, "uRangeSigmaBins", DEPTH_MEDIAN_SIGMA_BINS)
                uniform1f(slidingProgram, "uEdgeWeight", DEPTH_MEDIAN_EDGE_WEIGHT)
                uniform1i(slidingProgram, "uGroupRowOffset", band)
                profileDispatch("depth.medianSliding", groupsX, slidingGroupsPerBand)
                GLES31.glMemoryBarrier(GLES31.GL_COMMAND_BARRIER_BIT or GLES31.GL_SHADER_STORAGE_BARRIER_BIT)

                useProgram(tileProgram)
                uniform1f(tileProgram, "uRangeSigmaBins", DEPTH_MEDIAN_SIGMA_BINS)
                uniform1f(tileProgram, "uEdgeWeight", DEPTH_MEDIAN_EDGE_WEIGHT)
                profilePass("depth.medianRadix") { GLES31.glDispatchComputeIndirect(0) }
                passTiming?.let { timing ->
                    GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
                    val radixTiles = readIntBuffer(tileList, TILE_LIST_HEADER_WORDS)[0]
                    timing.recordMedianTiles(radixTiles, groupsX * min(bandGroupRows, chunkRows - band * bandGroupRows))
                }
            }
        }
        GLES31.glMemoryBarrier(
            GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_FRAMEBUFFER_BARRIER_BIT or
                GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT,
        )
        GLES31.glBindBuffer(GLES31.GL_DISPATCH_INDIRECT_BUFFER, 0)
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
        GLES31.glBindImageTexture(1, 0, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32UI)
        GLES31.glBindImageTexture(2, 0, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32UI)
        requireNoGlError("layer discontinuity median")
        tileLists.forEach(::releaseBuffer)
        release(metaTex)
        release(chunkTex)
        return refinedDepthTex
    }

    /** Highlight guide at the coarsest image level with a short edge of at least 512 px. */
    private fun renderHighlightGuide(
        framebuffer: Int,
        inputTex: Int,
        originalImage: Bitmap,
        linearInput: Boolean,
    ): Pair<Int, Float> {
        val shortEdge = min(originalImage.width, originalImage.height)
        val lod = max(floor(log2(shortEdge.toFloat() / GUIDE_SHORT_EDGE)).toInt(), 0)
        val width = originalImage.width shr lod
        val height = originalImage.height shr lod

        val luminanceTex = track(createRenderTexture(width, height, filterNearest = true))
        bindTargets(framebuffer, luminanceTex)
        requireFramebufferComplete("highlight guide luminance")
        GLES30.glViewport(0, 0, width, height)
        useProgram(guideLuminanceProgramId)
        bindSampler(guideLuminanceProgramId, "uInputTexture", 0, inputTex)
        uniform1f(guideLuminanceProgramId, "uSourceLod", lod.toFloat())
        uniform1i(guideLuminanceProgramId, "uLinearInput", if (linearInput) 1 else 0)
        profilePass("guide.luminance") { drawQuad(guideLuminanceProgramId) }
        requireNoGlError("highlight guide luminance")
        val maxLuminance = textureMax(luminanceTex, width, height)

        val gradientTex = track(createRenderTexture(width, height, filterNearest = true))
        bindTargets(framebuffer, gradientTex)
        requireFramebufferComplete("highlight guide gradient mask")
        useProgram(guideGradientProgramId)
        bindSampler(guideGradientProgramId, "uLuminanceTexture", 0, luminanceTex)
        uniform1f(guideGradientProgramId, "uInverseMax", if (maxLuminance > 0f) 1f / maxLuminance else 0f)
        profilePass("guide.gradient") { drawQuad(guideGradientProgramId) }
        requireNoGlError("highlight guide gradient mask")
        release(luminanceTex)

        val guideTex = track(createRenderTexture(width, height))
        bindTargets(framebuffer, guideTex)
        requireFramebufferComplete("highlight guide")
        useProgram(guideCombineProgramId)
        bindSampler(guideCombineProgramId, "uGradientTexture", 0, gradientTex)
        profilePass("guide.combine") { drawQuad(guideCombineProgramId) }
        requireNoGlError("highlight guide")
        release(gradientTex)
        val maxGuide = textureMax(guideTex, width, height)
        return guideTex to (if (maxGuide > 0f) 1f / maxGuide else 0f)
    }

    private fun renderCoc(
        framebuffer: Int,
        refinedDepthTex: Int,
        domain: LensBlurSplatDomain,
        width: Int,
        height: Int,
        focalRange: LensBlurFocalRange,
        params: LensBlurParams,
        layout: LensBlurLayout,
        portrait: PortraitTexture?,
        focalLayer: FocalLayerTextures?,
        inputTex: Int,
        originalWidth: Int,
        originalHeight: Int,
    ): Int {
        val cocTex = track(createRenderTexture(width, height, filterNearest = false))
        bindTargets(framebuffer, cocTex)
        requireFramebufferComplete("lens blur CoC")
        GLES30.glViewport(0, 0, width, height)
        useProgram(cocProgramId)
        bindSampler(cocProgramId, "uDepthTexture", 0, refinedDepthTex)
        bindPortraitDepth(cocProgramId, refinedDepthTex, portrait)
        bindSampler(cocProgramId, "uFocalLayer", 3, focalLayer?.coverage ?: refinedDepthTex)
        bindSampler(cocProgramId, "uFocalGuideGrid", 4, focalLayer?.guideGrid ?: refinedDepthTex)
        bindSampler(cocProgramId, "uFocalColorGuide", 5, inputTex)
        uniform1i(cocProgramId, "uHasFocalLayer", if (focalLayer == null) 0 else 1)
        uniform1i(cocProgramId, "uFocalRgbEncoding", focalLayer?.rgbEncoding ?: 0)
        setCocUniforms(cocProgramId, focalRange, params)
        uniform1f(cocProgramId, "uSpreadCap", SPREAD_CAP_PIXELS / layout.maxRadiusFull)
        uniform1f(cocProgramId, "uMaxRadius", layout.maxRadiusFull)
        uniform2i(cocProgramId, "uOriginalSize", originalWidth, originalHeight)
        uniform1i(cocProgramId, "uHalfDomain", if (domain.level == 0) 0 else 1)
        profilePass("coc.signed") { drawQuad(cocProgramId) }
        requireNoGlError("lens blur CoC")
        if (domain.cocSpreadRadius <= 0f) return cocTex

        val spreadTex = track(createRenderTexture(width, height, filterNearest = false))
        for ((source, target, horizontal) in listOf(
            Triple(cocTex, spreadTex, true),
            Triple(spreadTex, cocTex, false),
        )) {
            bindTargets(framebuffer, target)
            requireFramebufferComplete("lens blur CoC spread")
            useProgram(cocSpreadProgramId)
            bindSampler(cocSpreadProgramId, "uCocTexture", 0, source)
            uniform1f(cocSpreadProgramId, "uRadius", domain.cocSpreadRadius)
            GLES30.glUniform2i(
                GLES30.glGetUniformLocation(cocSpreadProgramId, "uDirection"),
                if (horizontal) 1 else 0,
                if (horizontal) 0 else 1,
            )
            uniform1i(cocSpreadProgramId, "uFinalize", if (horizontal) 0 else 1)
            profilePass(if (horizontal) "coc.spreadHorizontal" else "coc.spreadVertical") {
                drawQuad(cocSpreadProgramId)
            }
            requireNoGlError("lens blur CoC spread")
        }
        release(spreadTex)
        return cocTex
    }

    private fun bindPortraitDepth(program: Int, depthTex: Int, portrait: PortraitTexture?) {
        bindSampler(program, "uPortraitMatte", 1, portrait?.base?.texture ?: depthTex)
        bindSampler(program, "uPortraitDetail", 2, portrait?.detail?.texture ?: depthTex)
        uniform1i(program, "uHasPortrait", if (portrait == null) 0 else 1)
        uniform1i(program, "uHasPortraitDetail", if (portrait?.detail == null) 0 else 1)
        uniform1f(program, "uPortraitDepth", portrait?.depth ?: 0f)
        setMatteBounds(program, "uPortraitMatteBounds", portrait?.base?.region ?: SubjectMaskRegion.FULL)
        setMatteBounds(program, "uPortraitDetailBounds", portrait?.detail?.region ?: SubjectMaskRegion.FULL)
    }

    private fun setMatteBounds(program: Int, name: String, bounds: SubjectMaskRegion) {
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, name),
            bounds.left, bounds.top, bounds.right, bounds.bottom,
        )
    }

    private fun setCocUniforms(program: Int, focalRange: LensBlurFocalRange, params: LensBlurParams) {
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uFocalRange"),
            focalRange.lowerNone, focalRange.lowerFull, focalRange.upperFull, focalRange.upperNone,
        )
        uniform1f(program, "uBlurAmount", params.blurAmount)
    }

    private fun buildBandCoverage(targets: List<DomainTargets>, layout: LensBlurLayout): List<IntArray> {
        // Each group covers eight source rows and initializes its own word.
        val groupsByDomain = targets.map { GlesComputeWorkGroup.imageGroupCount(it.height) }
        val words = groupsByDomain.sum()
        val buffer = createBuffer(words * 4L, "lens blur band coverage")
        useProgram(bandCoverageProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer)
        uniform1f(bandCoverageProgramId, "uMaxRadius", layout.maxRadius)
        val firstBins = layout.bands.map(layout::firstBin).toIntArray()
        val lastBins = layout.bands.map(layout::lastBin).toIntArray()
        GLES30.glUniform3iv(GLES30.glGetUniformLocation(bandCoverageProgramId, "uFirstBin"), 1, firstBins, 0)
        GLES30.glUniform3iv(GLES30.glGetUniformLocation(bandCoverageProgramId, "uLastBin"), 1, lastBins, 0)
        val offsetLocation = GLES30.glGetUniformLocation(bandCoverageProgramId, "uRowOffset")
        var offset = 0
        for ((index, target) in targets.withIndex()) {
            bindSampler(bandCoverageProgramId, "uCocTexture", 0, target.cocTexture)
            GLES30.glUniform1ui(offsetLocation, offset)
            profileDispatch(
                "coc.bandCoverage",
                1,
                groupsByDomain[index],
            )
            offset += groupsByDomain[index]
        }
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
        val masks = readIntBuffer(buffer, words)
        releaseBuffer(buffer)
        requireNoGlError("lens blur band coverage")
        offset = 0
        return groupsByDomain.map { groups ->
            masks.copyOfRange(offset, offset + groups).also { offset += groups }
        }
    }

    private fun renderStrips(
        targets: List<DomainTargets>,
        layout: LensBlurLayout,
        params: LensBlurParams,
        nearBands: List<Int>,
        farBands: List<Int>,
        bandRows: List<IntArray>,
        inputTex: Int,
        guideTex: Int,
        guideScale: Float,
        width: Int,
        height: Int,
        outputTex: Int,
        outputFormat: Int,
        linearInput: Boolean,
        tangentialSwirl: Boolean,
        hasSharpLayer: Boolean,
    ) {
        val stripPixels = width.toLong() * STRIP_ROWS
        val deltaBuffers = targets.map { target ->
            val words = target.width.toLong() * domainStripRows(target.domain.level) * 4
            createBuffer(words * 4, "lens blur gradient field").also { clearBuffer(it, words.toInt()) }
        }
        // Integrated field of each downsampled domain, resampled into the working-resolution band.
        val integratedBuffers = targets.map { target ->
            if (target.domain.level == 0) {
                0
            } else {
                createBuffer(
                    target.width.toLong() * domainStripRows(target.domain.level) * 16,
                    "lens blur domain field",
                )
            }
        }
        val bandBuffer = createBuffer(stripPixels * 16, "lens blur band").also {
            clearBuffer(it, (stripPixels * 4).toInt())
        }
        val sceneBuffer = createBuffer(stripPixels * 16, "lens blur scene").also {
            clearBuffer(it, (stripPixels * 4).toInt())
        }
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
        val boostRadius = BOOST_RADIUS_FRACTION * min(width, height)
        val colorFixedScale = if (linearInput) {
            val boostedPeak = textureMax(inputTex, width, height, rgb = true) * (1f + 5f * params.highlightsBoost)
            BokehShaders.DELTA_FIXED_SCALE / max(1f, boostedPeak / BokehShaders.SCATTER_FIXED_POINT_RADIANCE)
        } else {
            BokehShaders.DELTA_FIXED_SCALE
        }

        var stripRow = 0
        var dispatchedDomains = 0
        var emptyDomains = 0
        val fullCocTex = targets.first().cocTexture
        while (stripRow < height) {
            val stripRows = min(STRIP_ROWS, height - stripRow)
            val stripDomains = targets.mapIndexed { index, target ->
                resolveStripDomain(index, target, stripRow, stripRows, tangentialSwirl)
            }
            for ((nearField, bands) in listOf(NEAR_PASS to nearBands, FAR_PASS to farBands)) {
                for (bandIndex in bands) {
                    val band = layout.bands[bandIndex]
                    val bit = layout.bandBit(bandIndex, nearField)
                    val active = stripDomains.filter { strip ->
                        val domain = targets[strip.domainIndex].domain
                        if (!band.overlaps(domain.minRadius, domain.maxRadius)) {
                            false
                        } else if (!strip.hasBand(bandRows[strip.domainIndex], bit)) {
                            emptyDomains++
                            false
                        } else {
                            true
                        }
                    }
                    if (active.isEmpty()) continue
                    dispatchedDomains += active.size
                    paced("lens blur band") {
                        for (strip in active) {
                            val index = strip.domainIndex
                            val target = targets[index]
                            val rows = strip.rowHigh - strip.rowLow
                            scatter(
                                target, deltaBuffers[index], strip, nearField, band, params,
                                layout, inputTex, guideTex, guideScale, boostRadius,
                                linearInput, colorFixedScale, tangentialSwirl, fullCocTex, hasSharpLayer,
                            )
                            if (target.domain.level == 0) {
                                integrate(deltaBuffers[index], bandBuffer, target.width, rows, true, colorFixedScale)
                            } else {
                                val integrated = integratedBuffers[index]
                                integrate(deltaBuffers[index], integrated, target.width, rows, false, colorFixedScale)
                                upsampleAdd(integrated, bandBuffer, width, stripRow, stripRows, target, strip.rowLow, strip.rowHigh)
                            }
                        }
                        alphaBlend(
                            bandBuffer,
                            sceneBuffer,
                            width,
                            stripRows,
                            if (nearField) LensBlurParams.NEAR_ALPHA_GAIN else LensBlurParams.FAR_ALPHA_GAIN,
                        )
                    }
                }
                if (nearField && hasSharpLayer) {
                    paced("lens blur sharp layer") {
                        sharpBlend(sceneBuffer, inputTex, fullCocTex, width, stripRow, stripRows, linearInput)
                    }
                }
            }
            paced("lens blur store") {
                store(sceneBuffer, outputTex, outputFormat, inputTex, linearInput, width, stripRow, stripRows)
            }
            stripRow += stripRows
        }
        GLES31.glMemoryBarrier(GLES31.GL_FRAMEBUFFER_BARRIER_BIT)
        requireNoGlError("lens blur strips")
        deltaBuffers.forEach(::releaseBuffer)
        integratedBuffers.filter { it != 0 }.forEach(::releaseBuffer)
        releaseBuffer(bandBuffer)
        releaseBuffer(sceneBuffer)
        PLog.d(TAG, "Lens blur strips: scatterDispatches=$dispatchedDomains skippedEmptyDomains=$emptyDomains")
    }

    private fun resolveStripDomain(
        index: Int,
        target: DomainTargets,
        stripRow: Int,
        stripRows: Int,
        tangentialSwirl: Boolean,
    ): DomainStrip {
        val domain = target.domain
        val (rowLow, rowHigh) = if (domain.level == 0) {
            stripRow to stripRow + stripRows
        } else {
            // Domain rows of the bilinear upsample taps at (y + 0.5) / 2^level - 0.5.
            val factor = (1 shl domain.level).toDouble()
            val low = max(0, floor((stripRow + 0.5) / factor - 0.5).toInt())
            val high = min(target.height, floor((stripRow + stripRows - 0.5) / factor - 0.5).toInt() + 2)
            low to high
        }
        // The pupil's major axis can project entirely onto the row direction.
        val pupilReach = if (tangentialSwirl) {
            ceil(domain.maxRadius * domain.scale * BokehShaders.SWIRL_MAX_TANGENTIAL_SCALE).toInt()
        } else {
            0
        }
        val reach = max(target.psf.maxHalfSize, pupilReach) + 1
        val sourceLow = max(0, rowLow - reach)
        val sourceHigh = min(target.height, rowHigh + reach)
        val sourceGroups = GlesComputeWorkGroup.imageGroupCount(sourceHigh - sourceLow)
        return DomainStrip(index, rowLow, rowHigh, sourceLow, sourceGroups)
    }

    private fun scatter(
        target: DomainTargets,
        deltaBuffer: Int,
        strip: DomainStrip,
        nearField: Boolean,
        band: LensBlurTent,
        params: LensBlurParams,
        layout: LensBlurLayout,
        inputTex: Int,
        guideTex: Int,
        guideScale: Float,
        boostRadius: Float,
        linearInput: Boolean,
        colorFixedScale: Float,
        tangentialSwirl: Boolean,
        fullCocTex: Int,
        hasSharpLayer: Boolean,
    ) {
        val domain = target.domain
        val program = scatterProgramId
        useProgram(program)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, deltaBuffer)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, target.psfBuffer)
        bindSampler(program, "uCocTexture", 0, target.cocTexture)
        bindSampler(program, "uInputTexture", 1, inputTex)
        bindSampler(program, "uGuideTexture", 2, guideTex)
        bindSampler(program, "uFullCocTexture", 3, fullCocTex)
        uniform1i(program, "uHasSharpLayer", if (hasSharpLayer) 1 else 0)
        GLES31.glUniform2i(GLES31.glGetUniformLocation(program, "uDomainSize"), target.width, target.height)
        uniform1i(program, "uSourceRow", strip.sourceLow)
        GLES31.glUniform2i(GLES31.glGetUniformLocation(program, "uStripRows"), strip.rowLow, strip.rowHigh)
        uniform1i(program, "uNearField", if (nearField) 1 else 0)
        uniform4f(program, "uBandTent", band)
        uniform4f(program, "uDomainTent", domain.tent)
        uniform1f(program, "uMaxRadius", layout.maxRadius)
        uniform1f(program, "uDomainScale", domain.scale)
        uniform1f(program, "uColorLod", domain.level.toFloat())
        uniform1f(program, "uGuideScale", guideScale)
        uniform1f(program, "uHighlightsBoost", params.highlightsBoost)
        uniform1f(program, "uBoostRadius", boostRadius)
        uniform1i(program, "uTangentialSwirl", if (tangentialSwirl) 1 else 0)
        uniform1f(program, "uColorFixedScale", colorFixedScale)
        uniform1i(program, "uLinearInput", if (linearInput) 1 else 0)
        profileDispatch(
            "strips.scatter",
            GlesComputeWorkGroup.imageGroupCount(target.width),
            strip.sourceGroups,
        )
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    /** Delta / integrated rows of one strip in a 2^-level domain, including the upsample's apron. */
    private fun domainStripRows(level: Int): Int =
        if (level == 0) STRIP_ROWS else STRIP_ROWS / (1 shl level) + 3

    private fun integrate(
        deltaBuffer: Int,
        targetBuffer: Int,
        width: Int,
        rows: Int,
        accumulate: Boolean,
        colorFixedScale: Float,
    ) {
        useProgram(integrateProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, deltaBuffer)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, targetBuffer)
        uniform1i(integrateProgramId, "uWidth", width)
        uniform1i(integrateProgramId, "uRows", rows)
        uniform1i(integrateProgramId, "uAccumulate", if (accumulate) 1 else 0)
        uniform1f(integrateProgramId, "uColorFixedScale", colorFixedScale)
        profileDispatch("strips.integrate", rows, 1)
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun upsampleAdd(
        sourceBuffer: Int,
        bandBuffer: Int,
        width: Int,
        stripRow: Int,
        stripRows: Int,
        target: DomainTargets,
        sourceRow: Int,
        sourceRowEnd: Int,
    ) {
        useProgram(upsampleAddProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, sourceBuffer)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, bandBuffer)
        uniform1i(upsampleAddProgramId, "uWidth", width)
        uniform1i(upsampleAddProgramId, "uStripRow", stripRow)
        uniform1i(upsampleAddProgramId, "uStripRows", stripRows)
        uniform1i(upsampleAddProgramId, "uSourceWidth", target.width)
        uniform1i(upsampleAddProgramId, "uSourceRow", sourceRow)
        uniform1i(upsampleAddProgramId, "uSourceRows", sourceRowEnd - sourceRow)
        uniform1f(upsampleAddProgramId, "uScale", target.domain.scale)
        profileDispatch(
            "strips.upsample",
            GlesComputeWorkGroup.imageGroupCount(width),
            GlesComputeWorkGroup.imageGroupCount(stripRows),
        )
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun alphaBlend(bandBuffer: Int, sceneBuffer: Int, width: Int, rows: Int, gain: Float) {
        useProgram(alphaBlendProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, bandBuffer)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 1, sceneBuffer)
        uniform1i(alphaBlendProgramId, "uWidth", width)
        uniform1i(alphaBlendProgramId, "uRows", rows)
        uniform1f(alphaBlendProgramId, "uGain", gain)
        profileDispatch(
            "strips.blend",
            GlesComputeWorkGroup.imageGroupCount(width),
            GlesComputeWorkGroup.imageGroupCount(rows),
        )
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun sharpBlend(
        sceneBuffer: Int,
        inputTex: Int,
        cocTex: Int,
        width: Int,
        stripRow: Int,
        rows: Int,
        linearInput: Boolean,
    ) {
        val program = sharpBlendProgramId
        useProgram(program)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, sceneBuffer)
        bindSampler(program, "uOriginalTexture", 0, inputTex)
        bindSampler(program, "uCocTexture", 1, cocTex)
        uniform1i(program, "uLinearInput", if (linearInput) 1 else 0)
        uniform1i(program, "uWidth", width)
        uniform1i(program, "uStripRow", stripRow)
        uniform1i(program, "uRows", rows)
        profileDispatch("strips.sharp", GlesComputeWorkGroup.imageGroupCount(width), GlesComputeWorkGroup.imageGroupCount(rows))
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun store(
        sceneBuffer: Int,
        outputTex: Int,
        outputFormat: Int,
        inputTex: Int,
        linearInput: Boolean,
        width: Int,
        stripRow: Int,
        rows: Int,
    ) {
        useProgram(storeProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, sceneBuffer)
        GLES31.glBindImageTexture(0, outputTex, 0, false, 0, GLES31.GL_WRITE_ONLY, outputFormat)
        bindSampler(storeProgramId, "uOriginalTexture", 0, inputTex)
        uniform1i(storeProgramId, "uLinearInput", if (linearInput) 1 else 0)
        uniform1i(storeProgramId, "uWidth", width)
        uniform1i(storeProgramId, "uStripRow", stripRow)
        uniform1i(storeProgramId, "uRows", rows)
        profileDispatch(
            "strips.store",
            GlesComputeWorkGroup.imageGroupCount(width),
            GlesComputeWorkGroup.imageGroupCount(rows),
        )
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT,
        )
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, outputFormat)
        GLES31.glBindImageTexture(1, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
    }

    private fun textureMax(texture: Int, width: Int, height: Int, rgb: Boolean = false): Float {
        val buffer = createBuffer(4, "lens blur maximum")
        clearBuffer(buffer, 1)
        useProgram(maxProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer)
        bindSampler(maxProgramId, "uTexture", 0, texture)
        uniform1i(maxProgramId, "uRgbMax", if (rgb) 1 else 0)
        profileDispatch(
            "guide.maximum",
            GlesComputeWorkGroup.imageGroupCount(width),
            GlesComputeWorkGroup.imageGroupCount(height),
        )
        GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
        val bits = readIntBuffer(buffer, 1)[0]
        releaseBuffer(buffer)
        requireNoGlError("lens blur maximum")
        return java.lang.Float.intBitsToFloat(bits)
    }

    private fun createBuffer(byteCount: Long, label: String): Int {
        check(byteCount <= maxStorageBlockSize) {
            "$label needs $byteCount bytes; GL_MAX_SHADER_STORAGE_BLOCK_SIZE is $maxStorageBlockSize"
        }
        val ids = IntArray(1)
        GLES31.glGenBuffers(1, ids, 0)
        check(ids[0] != 0) { "$label glGenBuffers returned 0" }
        buffers += ids[0]
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ids[0])
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, byteCount.toInt(), null, GLES31.GL_DYNAMIC_COPY)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        requireNoGlError("allocate $label")
        return ids[0]
    }

    private fun createIntBuffer(data: IntArray, label: String): Int {
        val byteCount = data.size.toLong() * 4
        check(byteCount <= maxStorageBlockSize) { "$label exceeds GL_MAX_SHADER_STORAGE_BLOCK_SIZE" }
        val upload = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder())
        upload.asIntBuffer().put(data)
        upload.position(0)
        val ids = IntArray(1)
        GLES31.glGenBuffers(1, ids, 0)
        buffers += ids[0]
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ids[0])
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, data.size * 4, upload, GLES31.GL_STATIC_DRAW)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        requireNoGlError("upload $label")
        return ids[0]
    }

    /** `glBufferData(..., null, ...)` contents are undefined; every accumulator starts from an explicit clear. */
    private fun clearBuffer(buffer: Int, words: Int) {
        useProgram(clearProgramId)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffer)
        uniform1i(clearProgramId, "uCount", words)
        GLES31.glDispatchCompute(GlesComputeWorkGroup.linearGroupCount(words), 1, 1)
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun readIntBuffer(buffer: Int, words: Int): IntArray = withMappedIntBuffer(buffer, words) { mapped ->
        IntArray(words).also { mapped.get(it) }
    }

    private inline fun <T> withMappedIntBuffer(buffer: Int, words: Int, read: (IntBuffer) -> T): T {
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
        try {
            val mapped = GLES31.glMapBufferRange(
                GLES31.GL_SHADER_STORAGE_BUFFER, 0, words * Int.SIZE_BYTES, GLES31.GL_MAP_READ_BIT,
            ) as? ByteBuffer ?: error("lens blur buffer map failed")
            try {
                return read(mapped.order(ByteOrder.nativeOrder()).asIntBuffer())
            } finally {
                check(GLES31.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)) { "lens blur buffer unmap failed" }
            }
        } finally {
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        }
    }

    private fun releaseBuffer(buffer: Int) {
        if (buffers.remove(buffer)) GLES31.glDeleteBuffers(1, intArrayOf(buffer), 0)
    }

    private fun readback(originalImage: Bitmap, outputTex: Int, halfFloatOutput: Boolean): Bitmap? {
        val resultBitmap = Bitmap.createBitmap(
            originalImage.width, originalImage.height,
            if (halfFloatOutput) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888,
            false,
            originalImage.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB),
        )
        val bytesPerPixel = if (halfFloatOutput) 8L else 4L
        val byteCount = originalImage.width.toLong() * originalImage.height.toLong() * bytesPerPixel
        val buffer = LargeDirectBuffer.allocate(byteCount, "OGL bokeh readback") ?: return null
        try {
            // Row bands at their byte offsets; the UI renderer runs between transfers.
            val rowBytes = originalImage.width.toLong() * bytesPerPixel
            var bandRow = 0
            while (bandRow < originalImage.height) {
                val rows = min(OUTPUT_BAND_ROWS, originalImage.height - bandRow)
                buffer.position((bandRow * rowBytes).toInt())
                GLES30.glReadPixels(
                    0, bandRow, originalImage.width, rows, GLES30.GL_RGBA,
                    if (halfFloatOutput) GLES30.GL_HALF_FLOAT else GLES30.GL_UNSIGNED_BYTE,
                    buffer,
                )
                GlesGpuScheduler.yieldToUiRenderer()
                bandRow += rows
            }
            requireNoGlError("lens blur readback")
            buffer.position(0)
            resultBitmap.copyPixelsFromBuffer(buffer)
        } finally {
            LargeDirectBuffer.free(buffer)
        }
        release(outputTex)
        return resultBitmap
    }

    private fun ceilDiv(value: Int, divisor: Int): Int = (value + divisor - 1) / divisor

    private fun track(texture: Int): Int = texture.also { textures += it }

    private fun release(texture: Int) {
        if (textures.remove(texture)) GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
    }

    private fun bindTargets(framebuffer: Int, target: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target, 0,
        )
    }

    private fun useProgram(program: Int) = GLES30.glUseProgram(program)

    private fun bindSampler(program: Int, name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), unit)
    }

    private fun uniform1f(program: Int, name: String, value: Float) =
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, name), value)

    private fun uniform1i(program: Int, name: String, value: Int) =
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), value)

    private fun uniform2i(program: Int, name: String, x: Int, y: Int) =
        GLES30.glUniform2i(GLES30.glGetUniformLocation(program, name), x, y)

    private fun uniform4f(program: Int, name: String, tent: LensBlurTent) =
        GLES30.glUniform4f(GLES30.glGetUniformLocation(program, name), tent.a, tent.b, tent.c, tent.d)

    private fun requireFramebufferComplete(label: String) {
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) {
            "$label framebuffer incomplete: 0x${status.toString(16)}"
        }
    }

    private fun requireNoGlError(label: String) {
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "$label: GL error 0x${error.toString(16)}" }
    }

    private fun createRenderTexture(
        width: Int,
        height: Int,
        halfFloat: Boolean = true,
        filterNearest: Boolean = false,
    ): Int {
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0,
            if (halfFloat) GLES30.GL_RGBA16F else GLES30.GL_RGBA8,
            width, height, 0, GLES30.GL_RGBA,
            if (halfFloat) GLES30.GL_HALF_FLOAT else GLES30.GL_UNSIGNED_BYTE,
            null,
        )
        val filter = if (filterNearest) GLES30.GL_NEAREST else GLES30.GL_LINEAR
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        requireNoGlError("lens blur render texture ${width}x$height")
        return texture[0]
    }

    private fun createNearestStorageTexture(width: Int, height: Int, internalFormat: Int): Int {
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        requireNoGlError("lens blur nearest texture ${width}x$height")
        return texture[0]
    }

    /**
     * Submits one bounded slice of GPU work. At most two slices are in flight, so the
     * UI renderer is never queued behind more than one slice of this pipeline.
     */
    private inline fun paced(label: String, block: () -> Unit) {
        val window = checkNotNull(gpuWindow) { "GPU pass window is not initialised" }
        window.beginPass(label)
        try {
            block()
        } finally {
            window.endPass()
        }
    }

    private fun profileDispatch(label: String, groupsX: Int, groupsY: Int) {
        profilePass(label) { GLES31.glDispatchCompute(groupsX, groupsY, 1) }
    }

    private fun profilePass(label: String, submit: () -> Unit) {
        val timing = passTiming
        if (timing == null) submit() else timing.measure(label, submit)
    }

    /** Immutable target for write-only image stores. */
    private fun createStorageTexture(
        width: Int,
        height: Int,
        internalFormat: Int = GLES30.GL_RGBA16F,
    ): Int {
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        requireNoGlError("lens blur storage texture ${width}x$height")
        return texture[0]
    }

    private fun createDepthTexture(depth: RelativeDepthMap): Int =
        createR8Texture(depth.width, depth.height, GLES30.GL_LINEAR, "base depth") { buffer ->
            depth.values.forEach { disparity -> buffer.put(LensBlurFocalRange.depthCode(disparity).toByte()) }
        }

    private fun createPortraitMatteTexture(coverage: SubjectMask): Int {
        return createR8Texture(coverage.width, coverage.height, GLES30.GL_LINEAR, "portrait matte") { buffer ->
            coverage.values.forEach { alpha -> buffer.put(round(alpha * 255f).toInt().toByte()) }
        }
    }

    private fun createFocalLayerTexture(layer: LensBlurFocalMatte.Result): Int {
        val texture = track(createStorageTexture(layer.width, layer.height, GLES30.GL_RGBA8))
        val buffer = LargeDirectBuffer.allocate(layer.pixels.size.toLong(), "OGL focal matte upload")
            ?: error("Unable to allocate focal matte upload buffer")
        try {
            for (index in layer.pixels.indices step 4) {
                val coverage = layer.pixels[index].toInt() and 0xff
                val depth = layer.pixels[index + 1].toInt() and 0xff
                val weight = layer.pixels[index + 2].toInt() and 0xff
                // Keep interpolation at the edge of the trimap from importing an unused depth.
                buffer.put(((coverage * weight + 127) / 255).toByte())
                buffer.put(((depth * weight + 127) / 255).toByte())
                buffer.put(weight.toByte())
                buffer.put(0xff.toByte())
            }
            buffer.flip()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0, layer.width, layer.height,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer,
            )
            requireNoGlError("lens blur focal matte upload")
            return texture
        } finally {
            LargeDirectBuffer.free(buffer)
        }
    }

    private fun createFocalGuideGridTexture(layer: LensBlurFocalMatte.Result): Int {
        val texture = track(createStorageTexture(layer.width, layer.height, GLES30.GL_RGBA8))
        val buffer = LargeDirectBuffer.allocate(layer.guideRgb.size.toLong() * 4, "OGL focal guide grid upload")
            ?: error("Unable to allocate focal guide grid upload buffer")
        try {
            for (color in layer.guideRgb) {
                buffer.put((color ushr 16).toByte())
                buffer.put((color ushr 8).toByte())
                buffer.put(color.toByte())
                buffer.put(0xff.toByte())
            }
            buffer.flip()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0, layer.width, layer.height,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer,
            )
            requireNoGlError("lens blur focal guide grid upload")
            return texture
        } finally {
            LargeDirectBuffer.free(buffer)
        }
    }

    private fun createR8Texture(
        width: Int,
        height: Int,
        filter: Int,
        label: String,
        populate: (ByteBuffer) -> Unit,
    ): Int {
        val texture = IntArray(1)
        val buffer = LargeDirectBuffer.allocate(width.toLong() * height, "OGL $label upload")
            ?: error("Unable to allocate $label upload buffer")
        try {
            populate(buffer)
            buffer.flip()
            GLES30.glGenTextures(1, texture, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, width, height, 0,
                GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buffer,
            )
            requireNoGlError("lens blur $label upload")
            return texture[0]
        } catch (error: Throwable) {
            if (texture[0] != 0) GLES30.glDeleteTextures(1, texture, 0)
            throw error
        } finally {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            LargeDirectBuffer.free(buffer)
        }
    }

    /** Full-resolution input with a mip chain: working, domain and guide samples read coarser levels. */
    private fun createTexture(bitmap: Bitmap): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (bitmap.config == Bitmap.Config.RGBA_F16) {
            val buffer = LargeDirectBuffer.allocate(bitmap.byteCount.toLong(), "OGL bokeh RGBA_F16 upload")
                ?: throw IllegalStateException("Unable to allocate RGBA_F16 upload buffer")
            try {
                bitmap.copyPixelsToBuffer(buffer)
                buffer.position(0)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, bitmap.width, bitmap.height, 0,
                    GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, buffer,
                )
            } finally {
                LargeDirectBuffer.free(buffer)
            }
        } else {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        }
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        requireNoGlError("bokeh input upload")
        return tex[0]
    }

    private fun initEGL(width: Int, height: Int) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
        val config = configs[0]

        // Low priority where supported: the UI renderer preempts the lens blur between submissions.
        eglContext = GlesGpuScheduler.createBackgroundContext(eglDisplay, checkNotNull(config), TAG)
        check(eglContext != EGL14.EGL_NO_CONTEXT) {
            "Bokeh eglCreateContext failed: 0x${EGL14.eglGetError().toString(16)}"
        }

        // Rendering targets FBO textures and SSBOs; the pbuffer only anchors the context.
        val surfaceAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE
        )
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, config, surfaceAttribs, 0)
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            "Bokeh eglMakeCurrent failed: 0x${EGL14.eglGetError().toString(16)}"
        }
        val versionString = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        val (major, minor) = Regex("""OpenGL ES (\d+)\.(\d+)""").find(versionString)
            ?.destructured?.let { (a, b) -> a.toInt() to b.toInt() } ?: (0 to 0)
        check(major > 3 || (major == 3 && minor >= 1)) { "Lens blur requires OpenGL ES 3.1, got $versionString" }

        val limits = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limits, 0)
        val maxTextureSize = limits[0]
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, limits, 0)
        val maxComputeBlocks = limits[0]
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, limits, 0)
        val maxComputeImages = limits[0]
        val blockSize = LongArray(1)
        GLES31.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, blockSize, 0)
        maxStorageBlockSize = blockSize[0]
        PLog.d(
            TAG, "Bokeh GLES: vendor=${GLES30.glGetString(GLES30.GL_VENDOR)}, " +
                "renderer=${GLES30.glGetString(GLES30.GL_RENDERER)}, version=$versionString, " +
                "maxTexture=$maxTextureSize, computeBlocks=$maxComputeBlocks, " +
                "computeImages=$maxComputeImages, storageBlock=$maxStorageBlockSize"
        )
        check(maxOf(width, height) <= maxTextureSize) { "Bokeh image exceeds GL_MAX_TEXTURE_SIZE" }
        check(maxComputeBlocks >= 2) { "Lens blur needs 2 compute storage blocks" }
        check(maxComputeImages >= 3) { "Lens blur needs 3 compute image units" }
    }

    private fun initGL(medianRadius: Int, halfFloatOutput: Boolean, useModelDepth: Boolean) {
        val vs = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, Shaders.SIMPLE_VERTEX_SHADER)
        check(vs != 0) { "Bokeh vertex shader compilation failed" }
        try {
            cocProgramId = createProgram(vs, BokehShaders.COC_FRAGMENT_SHADER, "lens blur CoC")
            cocSpreadProgramId = createProgram(vs, BokehShaders.COC_SPREAD_FRAGMENT_SHADER, "lens blur CoC spread")
            guideLuminanceProgramId = createProgram(
                vs, BokehShaders.GUIDE_LUMINANCE_FRAGMENT_SHADER, "highlight guide luminance",
            )
            guideGradientProgramId = createProgram(
                vs, BokehShaders.GUIDE_GRADIENT_FRAGMENT_SHADER, "highlight guide gradient mask",
            )
            guideCombineProgramId = createProgram(vs, BokehShaders.GUIDE_COMBINE_FRAGMENT_SHADER, "highlight guide")
        } finally {
            GLES30.glDeleteShader(vs)
        }
        if (useModelDepth) {
            guidedPrefilterProgramId = createComputeProgram(BokehShaders.GUIDED_PREFILTER_COMPUTE_SHADER, "guide prefilter")
            focalSamplesProgramId = createComputeProgram(BokehShaders.FOCAL_SAMPLES_COMPUTE_SHADER, "focal samples")
            guidedMomentsProgramId = createComputeProgram(BokehShaders.GUIDED_MOMENTS_COMPUTE_SHADER, "guided depth moments")
            guidedSolveProgramId = createComputeProgram(BokehShaders.GUIDED_SOLVE_COMPUTE_SHADER, "guided depth solve")
            guidedMeanProgramId = createComputeProgram(BokehShaders.GUIDED_MEAN_COMPUTE_SHADER, "guided depth mean")
            guidedApplyProgramId = createComputeProgram(BokehShaders.GUIDED_APPLY_COMPUTE_SHADER, "guided depth apply")
            depthMedianMetaProgramId = createComputeProgram(
                BokehShaders.DEPTH_MEDIAN_META_COMPUTE_SHADER, "depth median meta",
            )
            depthMedianSlidingProgramId = createComputeProgram(
                BokehShaders.depthMedianSlidingComputeShader(medianRadius), "depth median sliding",
            )
            depthMedianTileProgramId = createComputeProgram(
                BokehShaders.depthMedianTileComputeShader(medianRadius), "depth median tiles",
            )
        }
        maxProgramId = createComputeProgram(BokehShaders.MAX_COMPUTE_SHADER, "lens blur maximum")
        bandCoverageProgramId = createComputeProgram(BokehShaders.BAND_COVERAGE_COMPUTE_SHADER, "lens blur band coverage")
        scatterProgramId = createComputeProgram(BokehShaders.SCATTER_COMPUTE_SHADER, "lens blur scatter")
        integrateProgramId = createComputeProgram(BokehShaders.INTEGRATE_COMPUTE_SHADER, "lens blur integrate")
        upsampleAddProgramId = createComputeProgram(BokehShaders.UPSAMPLE_ADD_COMPUTE_SHADER, "lens blur upsample")
        alphaBlendProgramId = createComputeProgram(BokehShaders.ALPHA_BLEND_COMPUTE_SHADER, "lens blur alpha blend")
        sharpBlendProgramId = createComputeProgram(BokehShaders.SHARP_BLEND_COMPUTE_SHADER, "lens blur sharp blend")
        storeProgramId = createComputeProgram(BokehShaders.storeComputeShader(halfFloatOutput), "lens blur store")
        clearProgramId = createComputeProgram(BokehShaders.CLEAR_COMPUTE_SHADER, "lens blur clear")

        vertexBufferId = GlUtils.createBuffer(Shaders.FULL_QUAD_VERTICES)
        texCoordBufferId = GlUtils.createBuffer(Shaders.TEXTURE_COORDS)
        val indexBuffer = ByteBuffer.allocateDirect(Shaders.DRAW_ORDER.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
        indexBuffer.put(Shaders.DRAW_ORDER)
        indexBuffer.position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        indexBufferId = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, Shaders.DRAW_ORDER.size * 2, indexBuffer, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun createProgram(vertexShader: Int, fragmentSource: String, label: String): Int {
        val fragmentShader = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        check(fragmentShader != 0) { "$label fragment shader compilation failed" }
        return try {
            GlUtils.linkProgram(vertexShader, fragmentShader).also { program ->
                check(program != 0) { "$label program linking failed" }
            }
        } finally {
            GLES30.glDeleteShader(fragmentShader)
        }
    }

    private fun createComputeProgram(source: String, label: String): Int {
        GlesComputeWorkGroup.requireBaselineCompatible(source, label)
        val shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES31.glShaderSource(shader, source)
        GLES31.glCompileShader(shader)
        val status = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES31.glGetShaderInfoLog(shader)
            GLES31.glDeleteShader(shader)
            error("$label compile failed: $log")
        }
        val program = GLES31.glCreateProgram()
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        GLES31.glDeleteShader(shader)
        GLES31.glGetProgramiv(program, GLES31.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES31.glGetProgramInfoLog(program)
            GLES31.glDeleteProgram(program)
            error("$label link failed: $log")
        }
        return program
    }

    private fun drawQuad(program: Int) {
        // Passes driven by gl_FragCoord never read vTexCoord; the linker then
        // drops aTexCoord and reports location -1, which must not be enabled.
        val posLoc = enableAttribute(program, "aPosition", vertexBufferId)
        val texLoc = enableAttribute(program, "aTexCoord", texCoordBufferId)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, 0)

        if (posLoc >= 0) GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** Binds a vec2 attribute when it is active in [program]; returns its location or -1. */
    private fun enableAttribute(program: Int, name: String, buffer: Int): Int {
        val location = GLES30.glGetAttribLocation(program, name)
        if (location < 0) return location
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        GLES30.glEnableVertexAttribArray(location)
        GLES30.glVertexAttribPointer(location, 2, GLES30.GL_FLOAT, false, 0, 0)
        return location
    }

    private fun releaseGL() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
            gpuWindow?.drain("lens blur release")
            textures.forEach { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
            buffers.forEach { GLES31.glDeleteBuffers(1, intArrayOf(it), 0) }
            listOf(
                guidedPrefilterProgramId, focalSamplesProgramId, guidedMomentsProgramId, guidedSolveProgramId,
                guidedMeanProgramId, guidedApplyProgramId,
                depthMedianMetaProgramId, depthMedianSlidingProgramId, depthMedianTileProgramId,
                halfMedianSlidingProgramId, halfMedianTileProgramId,
                cocProgramId, cocSpreadProgramId,
                guideLuminanceProgramId, guideGradientProgramId, guideCombineProgramId,
                maxProgramId, bandCoverageProgramId, scatterProgramId, integrateProgramId, upsampleAddProgramId,
                alphaBlendProgramId, sharpBlendProgramId, storeProgramId, clearProgramId,
            ).filter { it != 0 }.forEach(GLES30::glDeleteProgram)
            listOf(vertexBufferId, texCoordBufferId, indexBufferId)
                .filter { it != 0 }
                .forEach { GLES30.glDeleteBuffers(1, intArrayOf(it), 0) }
        }
        gpuWindow = null
        textures.clear()
        buffers.clear()

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
        guidedPrefilterProgramId = 0
        focalSamplesProgramId = 0
        guidedMomentsProgramId = 0
        guidedSolveProgramId = 0
        guidedMeanProgramId = 0
        guidedApplyProgramId = 0
        depthMedianMetaProgramId = 0
        depthMedianSlidingProgramId = 0
        depthMedianTileProgramId = 0
        halfMedianSlidingProgramId = 0
        halfMedianTileProgramId = 0
        cocProgramId = 0
        cocSpreadProgramId = 0
        guideLuminanceProgramId = 0
        guideGradientProgramId = 0
        guideCombineProgramId = 0
        maxProgramId = 0
        bandCoverageProgramId = 0
        scatterProgramId = 0
        integrateProgramId = 0
        upsampleAddProgramId = 0
        alphaBlendProgramId = 0
        sharpBlendProgramId = 0
        storeProgramId = 0
        clearProgramId = 0
        vertexBufferId = 0
        texCoordBufferId = 0
        indexBufferId = 0
        maxStorageBlockSize = 0L
    }
}
