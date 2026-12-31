package com.hinnka.mycamera.raw

import android.content.Context
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.raw.fotufilm.FotufilmRuntime
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.Image
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLES31
import android.os.Build
import android.util.Size
import androidx.core.graphics.createBitmap
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.RawBlackBorderCrop
import com.hinnka.mycamera.data.ContentRepository
import com.hinnka.mycamera.data.RawTuningImagingCodec
import com.hinnka.mycamera.hdr.RawGainmapMath
import com.hinnka.mycamera.hdr.RawHdrSidecarEncoding
import com.hinnka.mycamera.hdr.RawHdrSidecarPixels
import com.hinnka.mycamera.hdr.RawHdrSidecarTexture
import com.hinnka.mycamera.lut.LutImageProcessor
import com.hinnka.mycamera.lut.LutRenderLayer
import com.hinnka.mycamera.ml.SharedDepthEstimator
import com.hinnka.mycamera.processor.GlesGpuCompletion
import com.hinnka.mycamera.processor.GlesGpuScheduler
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.processor.GlesMgcQuadBayerReconstruction
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.processor.GpuBayerSource
import com.hinnka.mycamera.processor.GpuLinearRgbSource
import com.hinnka.mycamera.processor.GpuLinearRgbStorage
import com.hinnka.mycamera.processor.GpuStackCompletionTimeline
import com.hinnka.mycamera.processor.PhotonStackDenoiseNoiseSource
import com.hinnka.mycamera.processor.RawStackResult
import com.hinnka.mycamera.processor.RawStackRuntimeDebug
import com.hinnka.mycamera.processor.samplePhotonResampleCurve
import com.hinnka.mycamera.utils.DngCaptureDiagnostics
import com.hinnka.mycamera.utils.DirectBufferPixelPacker
import com.hinnka.mycamera.utils.LargeDirectBuffer
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.RawProcessor
import com.hinnka.mycamera.utils.SuperResolutionDngWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.firstOrNull
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import android.opengl.Matrix as GlMatrix

private typealias ProfileExposureUniforms = RawProfileExposureGl.Uniforms

private data class ShadowsHighlightsParams(
    val highlights: Float,
    val shadows: Float,
) {
    companion object {
        val NEUTRAL = ShadowsHighlightsParams(highlights = 0f, shadows = 0f)
    }
}

internal data class MgcSabreGpuDenoiseResult(
    val gpuLinearRgbSource: GpuLinearRgbSource,
    val pixelsIncludeLensShadingCorrection: Boolean,
)

internal enum class MgcSabreGpuDenoiseMode {
    SABRE_DEFAULT,
    BYPASS_DEFAULT_DENOISE,
}

/**
 * RAW 图像解马赛克处理器
 *
 * 使用 OpenGL ES 3.0 离屏渲染实现 GPU 加速的 RAW 处理管线：
 * Capture One 风格处理流程:
 * 1. 黑电平扣除
 * 2. 线性白平衡增益
 * 3. 输入锐化/反卷积 (Richardson-Lucy Deconvolution)
 * 4. 解马赛克 (RCD - Ratio Corrected Demosaicing)
 * 5. 色彩转换 (CCM)
 * 6. Gamma 曲线 (Filmic: 短趾部 + Gamma 2.2 + 长肩部)
 * 7. 结构增强 (Structure/Clarity - L通道高通滤波)
 * 8. 最终锐化 (Unsharp Mask)
 */
class RawDemosaicProcessor {

    /**
     * DNG 数据容器（包含原始 DngRawData 用于清理）
     */

    /**
     * 将 DngRawData 转换为 RawMetadata
     */
    private fun convertDngRawDataToMetadata(
        dngRawData: DngRawData,
        exposureBias: Float,
        baseMetadata: RawMetadata? = null
    ): RawMetadata {
        // CFA 模式：使用从 JNI 传递过来的实际值
        val cfaPattern = dngRawData.cfaPattern

        // 黑电平：DngRawData 提供的是 [R, Gr, Gb, B] 四通道
        val blackLevel = dngRawData.blackLevel
        val preMul = dngRawData.preMul

        // 白电平
        val whiteLevel = dngRawData.whiteLevel

        // 白平衡增益：DngRawData 提供的是 [R, Gr, Gb, B]
        val whiteBalanceGains = dngRawData.whiteBalance

        // 色彩校正矩阵：DNG 提供的是 3x3 矩阵（行主序）
        val colorCorrectionMatrix = if (dngRawData.colorMatrix.size == 9) {
            dngRawData.colorMatrix
        } else {
            // 默认单位矩阵
            floatArrayOf(
                1.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 1.0f
            )
        }
        val cameraWhite = dngRawData.cameraWhite
            .takeIf { values ->
                values.size >= 3 && values.take(3).all { value -> value.isFinite() && value > 0f }
            }
            ?.copyOf(3)
            ?: baseMetadata?.cameraWhite
            ?: floatArrayOf(1f, 1f, 1f)

        val activeArray = if (dngRawData.activeArray != null && dngRawData.activeArray.size == 4) {
            Rect(
                dngRawData.activeArray[0],
                dngRawData.activeArray[1],
                dngRawData.activeArray[2],
                dngRawData.activeArray[3]
            )
        } else baseMetadata?.activeArray
        val defaultCrop = sanitizeDngDefaultCrop(
            crop = dngRawData.defaultCrop,
            width = dngRawData.width,
            height = dngRawData.height
        )
        val channelNoiseProfile =
            dngRawData.noiseProfile ?: baseMetadata?.channelNoiseProfile ?: FloatArray(0)
        val noiseProfileLayout = if (dngRawData.noiseProfile != null) {
            RawNoiseProfileLayout.DNG_RGB
        } else {
            baseMetadata?.noiseProfileLayout ?: RawNoiseProfileLayout.NONE
        }
        return RawMetadata(
            width = dngRawData.width,
            height = dngRawData.height,
            cfaPattern = cfaPattern,
            blackLevel = blackLevel,
            whiteLevel = whiteLevel,
            whiteBalanceGains = whiteBalanceGains,
            preMul = preMul,
            colorCorrectionMatrix = colorCorrectionMatrix,
            camera2ColorCorrectionGains = baseMetadata
                ?.camera2ColorCorrectionGains
                ?.copyOf(),
            camera2ColorCorrectionTransform = baseMetadata
                ?.camera2ColorCorrectionTransform
                ?.copyOf(),
            cameraWhite = cameraWhite,
            whitePointXy = dngRawData.whitePointXy
                .takeIf { it.size >= 2 && it.take(2).all(Float::isFinite) }
                ?.copyOf(2)
                ?: baseMetadata?.whitePointXy,
            colorTemperature = DngSdkColorSpec.colorTemperatureForXy(
                dngRawData.whitePointXy
            ) ?: baseMetadata?.colorTemperature,
            cameraMake = dngRawData.cameraMake.takeIf(String::isNotBlank)
                ?: baseMetadata?.cameraMake,
            cameraModel = dngRawData.cameraModel.takeIf(String::isNotBlank)
                ?: baseMetadata?.cameraModel,
            lensShadingMap = dngRawData.lensShadingMap,
            lensShadingMapWidth = dngRawData.lensShadingMapWidth,
            lensShadingMapHeight = dngRawData.lensShadingMapHeight,
            lensShadingMapGrid = dngRawData.lensShadingMapGrid,
            baselineExposure = DngBaselineExposure.sanitize(dngRawData.baselineExposure),
            shadowScale = dngRawData.shadowScale.takeIf { it > 0f && it <= 1f } ?: 1f,
            dngOutputReferred = dngRawData.dngOutputReferred,
            exposureBias = if (dngRawData.exposureBias == 0f) {
                if (baseMetadata != null && baseMetadata.exposureBias != 0f) baseMetadata.exposureBias else exposureBias
            } else dngRawData.exposureBias,
            iso = if (dngRawData.iso == 0) (baseMetadata?.iso ?: 100) else dngRawData.iso,
            minimumSensitivityIso = baseMetadata?.minimumSensitivityIso ?: 0,
            maximumSensitivityIso = baseMetadata?.maximumSensitivityIso ?: 0,
            maxAnalogSensitivity = baseMetadata?.maxAnalogSensitivity ?: 0,
            shutterSpeed = if (dngRawData.shutterSpeed == 0L) (baseMetadata?.shutterSpeed
                ?: 0L) else dngRawData.shutterSpeed,
            maxExposureTimeNs = baseMetadata?.maxExposureTimeNs ?: 0L,
            aperture = resolveRawApertureFNumber(
                frameAperture = dngRawData.aperture,
                inheritedAperture = baseMetadata?.aperture,
            ),
            sensorPhysicalWidthMm = baseMetadata?.sensorPhysicalWidthMm ?: 0f,
            sensorPhysicalHeightMm = baseMetadata?.sensorPhysicalHeightMm ?: 0f,
            sensorPixelArrayWidth = baseMetadata?.sensorPixelArrayWidth ?: 0,
            sensorPixelArrayHeight = baseMetadata?.sensorPixelArrayHeight ?: 0,
            activeArray = activeArray,
            channelNoiseProfile = channelNoiseProfile,
            noiseProfileLayout = noiseProfileLayout,
            postRawSensitivityBoost = baseMetadata?.postRawSensitivityBoost ?: 1.0f,
            // DNG persists the capture AE compensation as ExposureBiasValue. Restore it into
            // the process-local MGC ShotParams field; downstream ML AE reads only
            // exposureCompensation, never exposureBias.
            exposureCompensation = baseMetadata?.exposureCompensation
                ?: dngRawData.exposureBias.takeIf(Float::isFinite)
                ?: 0f,
            aeMode = baseMetadata?.aeMode ?: 1,
            afRegions = baseMetadata?.afRegions,
            defaultCrop = defaultCrop,
            frameCount = baseMetadata?.frameCount ?: 1,
            mgcDenoiseCorrelation = baseMetadata?.mgcDenoiseCorrelation,
            mgcDenoiseReadNoise = baseMetadata?.mgcDenoiseReadNoise,
            mgcDenoiseShotNoise = baseMetadata?.mgcDenoiseShotNoise,
            mgcSpatialStrengthMap = baseMetadata?.mgcSpatialStrengthMap,
            mgcDenoiseTuningSnr = baseMetadata?.mgcDenoiseTuningSnr,
            mgcSharpenTuningSnr = baseMetadata?.mgcSharpenTuningSnr,
            mgcSharpenAttenuationScale = baseMetadata?.mgcSharpenAttenuationScale,
            rotation = dngRawData.rotation,
            profileGainTableMap = baseMetadata?.profileGainTableMap,
            sceneHasFace = baseMetadata?.sceneHasFace ?: false,
            faceRects = baseMetadata?.faceRects ?: emptyList(),
            exposureMetering = baseMetadata?.exposureMetering ?: RawExposureMeteringContext(),
            photonSensorSizeGroup = baseMetadata?.photonSensorSizeGroup,
            photonImagingTuning = baseMetadata?.photonImagingTuning,
        )
    }

    /**
     * Native 方法：使用 LibRaw 处理 DNG 文件
     */
    private external fun processDngNative(
        filePath: String,
        xr: Float, yr: Float,
        xg: Float, yg: Float,
        xb: Float, yb: Float,
        xw: Float, yw: Float,
        embeddedCalibrationOnly: Boolean,
        colorCalibrationMode: Int,
    ): DngRawData?

    private external fun estimateMgcReferenceSignalNative(
        rawData: ByteBuffer,
        bufferOffset: Int,
        bufferLimit: Int,
        width: Int,
        height: Int,
        rowStride: Int,
        samplesPerPixel: Int,
        firstRowGreenPhase: Int,
        blackLevel: Float,
        whiteLevel: Int,
        normalizationRange: Float,
    ): Float

    companion object {
        private const val TAG = "RawDemosaicProcessor"
        private const val EGL_CONTEXT_PRIORITY_LEVEL_IMG = 0x3100
        private const val EGL_CONTEXT_PRIORITY_LOW_IMG = 0x3103
        // Engine tone programs already reserve 0..6 for input/profile/HNCS/SpectralFilm LUTs.
        private const val PROFILE_GAIN_TABLE_TEXTURE_UNIT = 7
        private const val LINEAR_DCP_HUE_SAT_TEXTURE_UNIT = 3
        private const val RCD_RAW_TEXTURE_UNIT = 0
        private const val RCD_LENS_SHADING_TEXTURE_UNIT = 1
        private const val RCD_OUTPUT_IMAGE_UNIT = 0
        private const val RCD_PQ_WRITE_BINDING = 5
        private const val RCD_PQ_READ_BINDING = 4
        private const val RCD_VH_DIR_BINDING = 4
        private const val CAPTURE_PROGRAM_PREWARM_LONG_EDGE = 256
        private const val LINEAR_RAW_RGB_EXPANSION_ROWS = 128
        private const val RCD_HIGHLIGHT_RECONSTRUCTION_MIN_WB_GAIN = 1e-3f
        private const val RCD_HIGHLIGHT_RECONSTRUCTION_MAX_WB_GAIN = 64.0f
        private const val RAW_TILE_MAX_CORE_EDGE_PX = 3072
        // Phocus GetStripMargin(50) returns 60 pixels for gradient/color-noise interpolation.
        // The remaining 52 pixels cover chroma denoise, NLM, shadows/highlights and sharpening.
        private const val RAW_TILE_SUPPORT_PX = 112
        private const val RAW_TILE_MIN_FOTUFILM_CORE_EDGE_PX = 1024
        private const val FILMIC_GREY_SOURCE = 0.1845f
        private const val FILMIC_OUTPUT_POWER = 3.614815775f
        private const val FILMIC_DISPLAY_BLACK = 0.0001517634f
        private const val FILMIC_DEFAULT_DYNAMIC_RANGE = 12.21f
        private const val FILMIC_DEFAULT_CONTRAST = 1.433801098f
        private const val FILMIC_LATITUDE = 0.0001f
        private const val FILMIC_SAFETY_MARGIN = 0.01f
        private val BRADFORD_D65_TO_D50 = floatArrayOf(
            1.0478112f, 0.0228866f, -0.0501270f,
            0.0295424f, 0.9904844f, -0.0170491f,
            -0.0092345f, 0.0150436f, 0.7521316f
        )

        init {
            // 加载 JNI 库
            System.loadLibrary("my-native-lib")
        }

        @Volatile
        private var instance: RawDemosaicProcessor? = null

        fun getInstance(): RawDemosaicProcessor {
            return instance ?: synchronized(this) {
                instance ?: RawDemosaicProcessor().also { instance = it }
            }
        }
    }

    // 单线程调度器，确保所有 EGL 操作在同一线程
    private val glDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(
            {
                GlesGpuScheduler.lowerCurrentThreadPriority(TAG)
                r.run()
            },
            "RawDemosaicProcessor-GL",
        ).apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val exportedStackTextureIds = mutableSetOf<Int>()
    private val hdrSidecarTextures = mutableMapOf<Int, RawHdrSidecarTexture>()

    /** Prepares the persistent RAW renderer and first-use capture passes during camera idle time. */
    suspend fun prewarmCapturePipeline(
        context: Context,
        colorEngine: RawRenderingEngine,
        captureWidth: Int,
        captureHeight: Int,
    ): Boolean =
        withContext(glDispatcher) {
            val start = System.currentTimeMillis()
            val warmupWidth = captureWidth.coerceAtLeast(1)
            val warmupHeight = captureHeight.coerceAtLeast(1)
            if (!isInitialized && !initialize()) {
                PLog.e(TAG, "Unable to prewarm RAW capture pipeline")
                return@withContext false
            }
            val captureProfileReady = runCatching {
                prewarmCaptureProfilePasses(
                    captureWidth = warmupWidth,
                    captureHeight = warmupHeight,
                )
            }.onFailure { error ->
                PLog.w(TAG, "RAW capture profile pass prewarm failed", error)
            }.getOrDefault(false)
            currentCoroutineContext().ensureActive()
            val renderEngineReady = runCatching {
                prewarmRenderEnginePass(
                    context = context.applicationContext,
                    colorEngine = colorEngine,
                    captureWidth = warmupWidth,
                    captureHeight = warmupHeight,
                    inputTextureId = linearOutputTextureId,
                )
            }.onFailure { error ->
                PLog.w(TAG, "RAW render engine prewarm failed", error)
            }.getOrDefault(false)
            currentCoroutineContext().ensureActive()
            GlesGpuCompletion.awaitSubmittedWork(
                label = "RAW capture prewarm",
                checkGlError = ::checkGlError,
            )
            val ready = captureProfileReady && renderEngineReady
            PLog.d(
                TAG,
                "RAW capture pipeline prewarmed ready=$ready engine=$colorEngine " +
                    "capture=${warmupWidth}x$warmupHeight " +
                    "took=${System.currentTimeMillis() - start}ms",
            )
            ready
        }

    /** Executes capture input shaders that drivers may compile lazily. */
    private fun prewarmCaptureProfilePasses(
        captureWidth: Int,
        captureHeight: Int,
    ): Boolean {
        val programSize = resolveLongEdgePreviewSize(
            captureWidth,
            captureHeight,
            CAPTURE_PROGRAM_PREWARM_LONG_EDGE,
        )
        val identity = identityMatrix3x3()
        val metadata = RawMetadata(
            width = programSize.width,
            height = programSize.height,
            cfaPattern = RawMetadata.CFA_RGGB,
            blackLevel = FloatArray(4),
            whiteLevel = 65535f,
            whiteBalanceGains = FloatArray(4) { 1f },
            colorCorrectionMatrix = identity,
            cameraWhite = floatArrayOf(1f, 1f, 1f),
            frameCount = 1,
        )
        val textures = IntArray(1)
        GLES30.glGenTextures(textures.size, textures, 0)
        return try {
            val linearRawTexture = textures[0]
            createCaptureWarmupTexture(
                textureId = linearRawTexture,
                internalFormat = GLES30.GL_RGBA16UI,
                format = GLES30.GL_RGBA_INTEGER,
                type = GLES30.GL_UNSIGNED_SHORT,
                width = programSize.width,
                height = programSize.height,
                pixels = null,
            )
            setupFullResFramebuffer(programSize.width, programSize.height)
            renderLinearRawRgbToTexture(
                sourceTextureId = linearRawTexture,
                sourceSamplesPerPixel = 4,
                targetTextureId = demosaicTextureId,
                width = programSize.width,
                height = programSize.height,
            )

            // Execute only a small viewport to force deferred driver compilation.
            renderLinearRcdPass(
                metadata = metadata,
                sourceTextureId = demosaicTextureId,
                targetFramebufferId = linearOutputFramebufferId,
                viewportWidth = programSize.width,
                viewportHeight = programSize.height,
                rawExposureCompensation = 0f,
                colorCorrectionMatrix = identity,
                cameraWhite = metadata.cameraWhite,
                hueSatMap = null,
                applyDngBaselineExposure = false,
                clampProfileRgb = true,
                hueSatMapSupportsOverrange = false,
                label = "CaptureWarmupLinearRcdPass",
            )
            PLog.d(
                TAG,
                "RAW reusable capture state prewarmed: capture=${captureWidth}x$captureHeight " +
                    "resource=${programSize.width}x${programSize.height} " +
                    "programViewport=${programSize.width}x${programSize.height}",
            )
            true
        } finally {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glDeleteTextures(textures.size, textures, 0)
        }
    }

    private fun prewarmRenderEnginePass(
        context: Context,
        colorEngine: RawRenderingEngine,
        captureWidth: Int,
        captureHeight: Int,
        inputTextureId: Int,
    ): Boolean {
        check(inputTextureId != 0) { "Full-resolution RAW warmup input is unavailable" }
        val warmupColorEngine = colorEngine
        val programSize = resolveLongEdgePreviewSize(
            captureWidth,
            captureHeight,
            CAPTURE_PROGRAM_PREWARM_LONG_EDGE,
        )
        setupEngineToneFramebuffer(programSize.width, programSize.height)
        val outputTransform = computeWorkingToOutputTransform(
            warmupColorEngine.workingColorSpace,
            ColorSpace.SRGB,
        )
        // Lens calibration is unavailable during synthetic startup warmup. Compile calibrated engines
        // here; only actual photos with calibrated render plans execute its tone shader.
        val engineToneReady = if (warmupColorEngine.usesCameraInputDomain || warmupColorEngine.isFotufilm) {
            engineTonePass.prewarm(warmupColorEngine)
        } else renderEngineTonePass(
            inputTextureId = inputTextureId,
            dcpRenderPlan = null,
            applyDcpHueSatMap = false,
            spectralFilmLut = null,
            hncsRenderPlan = null,
            lumixRenderPlan = null,
            canonRenderPlan = null,
            leicaRenderPlan = if (warmupColorEngine.isLeica) LeicaProfile.createRenderPlan(context) else null,
            oppoFrame = null,
            colorEngine = warmupColorEngine,
            profileToEngineTransform = identityMatrix3x3(),
            profileExposureUniforms = ProfileExposureUniforms.NEUTRAL,
            metadata = null,
            applyProfileGainTableMap = false,
            profileBaselineExposureOffsetEv = 0f,
            globalOriginX = 0,
            globalOriginY = 0,
            fullImageWidth = programSize.width,
            fullImageHeight = programSize.height,
            rawToneMappingParameters = RawToneMappingParameters.DEFAULT,
            outputTransform = outputTransform,
            viewportWidth = programSize.width,
            viewportHeight = programSize.height,
        )
        val srgbInputTextureId = if (warmupColorEngine.isLumix || warmupColorEngine.isCanon) {
            inputTextureId
        } else if (engineToneReady && warmupColorEngine.isHncs) {
            setupAdjustmentFramebuffer(programSize.width, programSize.height)
            val outputReady = renderHncsOutputLinearPass(
                inputTextureId = engineToneTextureId,
                outputTransform = outputTransform,
                targetFramebufferId = adjustmentFramebufferId,
                viewportWidth = programSize.width,
                viewportHeight = programSize.height,
            )
            if (!outputReady) return false
            adjustmentTextureId
        } else {
            engineToneTextureId
        }
        setupCombinedFramebuffer(programSize.width, programSize.height)
        val srgbReady = engineToneReady && renderSrgbPass(
            inputTextureId = srgbInputTextureId,
            viewportWidth = programSize.width,
            viewportHeight = programSize.height,
        )
        if (!srgbReady) return false
        setupSharpenFramebuffer(programSize.width, programSize.height)
        val sharpenReady = sharpenPass.render(
            RawSharpenPass.Input(
                textureId = combinedTextureId,
                targetFramebufferId = sharpenFramebufferId,
                targetTextureId = sharpenTextureId,
                width = programSize.width,
                height = programSize.height,
                strength = RawSharpeningDefaults.toAlgorithmStrength(
                    RawSharpeningDefaults.DEFAULT_STRENGTH,
                ),
            ),
        ) != null
        if (!sharpenReady) return false
        setupOutputFramebuffer(programSize.width, programSize.height)
        renderOutputPass(
            rotation = 0,
            width = programSize.width,
            height = programSize.height,
            bounds = Rect(0, 0, programSize.width, programSize.height),
            sourceTextureId = sharpenTextureId,
        )
        return true
    }

    private fun createCaptureWarmupTexture(
        textureId: Int,
        internalFormat: Int,
        format: Int,
        type: Int,
        width: Int,
        height: Int,
        pixels: ByteBuffer?,
    ) {
        check(textureId != 0) { "Unable to allocate capture warmup texture" }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        // This texture is consumed through glBindImageTexture during prewarm. OpenGL ES 3.1
        // requires image-bound textures to have immutable storage.
        GLES30.glTexStorage2D(
            GLES30.GL_TEXTURE_2D,
            1,
            internalFormat,
            width,
            height,
        )
        if (pixels != null) {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                0,
                0,
                width,
                height,
                format,
                type,
                pixels,
            )
        }
        checkGlError("createCaptureWarmupTexture")
    }

    /** Runs the stacker in this renderer's persistent EGL context and registers its GPU result. */
    internal suspend fun runStackingOnGlContext(
        block: () -> RawStackResult?,
    ): RawStackResult? = withContext(glDispatcher) {
        if (!isInitialized && !initialize()) {
            PLog.e(TAG, "Unable to initialize shared RAW stacking context")
            return@withContext null
        }
        block()?.also { result ->
            result.gpuLinearRgbSource?.let { source ->
                check(source.textureId != 0)
                exportedStackTextureIds += source.textureId
            }
            result.gpuBayerSource?.let { source ->
                check(source.textureId != 0)
                exportedStackTextureIds += source.textureId
            }
        }
    }

    internal suspend fun releaseGpuLinearRgbSource(source: GpuLinearRgbSource?) {
        if (source == null) return
        withContext(glDispatcher) {
            source.stackCompletionTimeline?.releasePending()
            if (exportedStackTextureIds.remove(source.textureId)) {
                GLES30.glDeleteTextures(1, intArrayOf(source.textureId), 0)
                checkGlError("release stacked LinearRaw texture")
            }
        }
    }

    internal suspend fun releaseGpuDemosaicedRawSource(source: GpuDemosaicedRawSource?) {
        if (source == null) return
        withContext(glDispatcher) {
            if (exportedStackTextureIds.remove(source.textureId)) {
                GLES30.glDeleteTextures(1, intArrayOf(source.textureId), 0)
                checkGlError("release prepared single-frame demosaic texture")
            }
        }
    }

    internal suspend fun releaseGpuSdrTextureSource(source: GpuSdrTextureSource?) {
        if (source == null || source.released) return
        withContext(glDispatcher) {
            if (source.released) return@withContext
            source.released = true
            if (exportedStackTextureIds.remove(source.textureId)) {
                if (isInitialized && eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
                    GLES30.glDeleteTextures(1, intArrayOf(source.textureId), 0)
                    checkGlError("release ungraded SDR GPU texture")
                }
            }
        }
    }

    private suspend fun <T> consumeGpuSdrTextureRgba(
        source: GpuSdrTextureSource?,
        label: String,
        consume: (ByteBuffer, Int, Int) -> T?,
    ): T? {
        if (source == null || source.released) return null
        return withContext(glDispatcher) {
            if (source.released || !isInitialized) return@withContext null
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                PLog.e(TAG, "Unable to make EGL current for $label")
                return@withContext null
            }
            try {
                var result: T? = null
                var transferReady = outputRgba8TransferAvailable
                if (transferReady) {
                    try {
                        outputRgba8Transfer.read(
                            texture = source.textureId,
                            width = source.width,
                            height = source.height,
                            label = label,
                            writable = false,
                            logTag = TAG,
                            consume = { pixels ->
                                result = consume(pixels, source.width, source.height)
                            },
                        )
                    } catch (error: RawFloatTextureTransfer.BufferUnavailableException) {
                        outputRgba8Transfer.releaseBuffers()
                        outputRgba8TransferAvailable = false
                        transferReady = false
                        PLog.w(TAG, "$label SSBO unavailable; using direct readback: ${error.message}")
                    }
                }
                if (!transferReady && result == null) {
                    val byteCount = source.width.toLong() * source.height * 4L
                    val pixels = LargeDirectBuffer.allocate(byteCount, "$label readback")
                    val fbos = IntArray(1)
                    if (pixels != null) {
                        try {
                            GLES30.glGenFramebuffers(1, fbos, 0)
                            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbos[0])
                            GLES30.glFramebufferTexture2D(
                                GLES30.GL_READ_FRAMEBUFFER,
                                GLES30.GL_COLOR_ATTACHMENT0,
                                GLES30.GL_TEXTURE_2D,
                                source.textureId,
                                0,
                            )
                            GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
                            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
                            GLES30.glReadPixels(
                                0, 0, source.width, source.height,
                                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels,
                            )
                            checkGlError("$label direct readback")
                            pixels.position(0)
                            result = consume(pixels, source.width, source.height)
                        } finally {
                            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                            if (fbos[0] != 0) GLES30.glDeleteFramebuffers(1, fbos, 0)
                            LargeDirectBuffer.free(pixels)
                        }
                    }
                }
                result
            } catch (e: Exception) {
                PLog.w(TAG, "Failed to materialize $label", e)
                null
            } finally {
                source.released = true
                if (exportedStackTextureIds.remove(source.textureId)) {
                    GLES30.glDeleteTextures(1, intArrayOf(source.textureId), 0)
                }
                releaseOutputTransfers()
            }
        }
    }

    internal suspend fun materializeGpuSdrTextureToDngPreview(
        source: GpuSdrTextureSource?,
        rotationDegrees: Int,
        quality: Int = 85,
        originalJpegOutputFile: File? = null,
        originalQuality: Int = 95,
    ): SuperResolutionDngWriter.EncodedDngPreview? = consumeGpuSdrTextureRgba(
        source = source,
        label = "DNG ungraded preview",
    ) { pixels, width, height ->
        SuperResolutionDngWriter.encodeSensorOrientedPreviewJpegFromRgbaBuffer(
            rgbaBuffer = pixels,
            width = width,
            height = height,
            rotationDegrees = rotationDegrees,
            quality = quality,
            originalJpegOutputFile = originalJpegOutputFile,
            originalQuality = originalQuality,
        )
    }

    internal suspend fun materializeGpuSdrTextureToJpeg(
        source: GpuSdrTextureSource?,
        outputFile: File,
        quality: Int = 95,
    ): Boolean = consumeGpuSdrTextureRgba(
        source = source,
        label = "ungraded internal JPEG",
    ) { pixels, width, height ->
        val parentDir = outputFile.parentFile ?: return@consumeGpuSdrTextureRgba false
        if (!parentDir.exists() && !parentDir.mkdirs()) return@consumeGpuSdrTextureRgba false
        val tempFile = File(parentDir, "temp_original_${System.nanoTime()}.jpg")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            pixels.rewind()
            bitmap.copyPixelsFromBuffer(pixels)
            val compressed = java.io.FileOutputStream(tempFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 100), out)
            }
            if (!compressed || !tempFile.exists() || tempFile.length() <= 0L) {
                tempFile.delete()
                return@consumeGpuSdrTextureRgba false
            }
            val published = tempFile.renameTo(outputFile) || (
                (!outputFile.exists() || outputFile.delete()) && tempFile.renameTo(outputFile)
            )
            if (!published) tempFile.delete()
            published
        } catch (e: Exception) {
            tempFile.delete()
            PLog.w(TAG, "Failed to write ungraded internal JPEG to ${outputFile.name}", e)
            false
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    } == true

    internal suspend fun releaseGpuBayerSource(source: GpuBayerSource?) {
        if (source == null) return
        withContext(glDispatcher) {
            source.stackCompletionTimeline?.releasePending()
            if (exportedStackTextureIds.remove(source.textureId)) {
                GLES30.glDeleteTextures(1, intArrayOf(source.textureId), 0)
                checkGlError("release stacked Bayer texture")
            }
        }
    }

    internal suspend fun <T> withHdrSidecarTexture(
        sidecar: RawHdrSidecarTexture,
        block: (Int) -> T,
    ): T = withContext(glDispatcher) {
        check(hdrSidecarTextures[sidecar.textureId] === sidecar) { "RAW HDR sidecar texture is no longer available" }
        check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            "Unable to activate RAW HDR sidecar context"
        }
        block(sidecar.textureId)
    }

    internal suspend fun releaseHdrSidecarTexture(sidecar: RawHdrSidecarTexture) {
        withContext(glDispatcher + NonCancellable) {
            if (hdrSidecarTextures[sidecar.textureId] === sidecar) {
                check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                    "Unable to activate RAW HDR sidecar context for release"
                }
                hdrSidecarTextures.remove(sidecar.textureId)
                MgcGlesSurfaces.deleteTextures(sidecar.textureId)
            }
        }
    }

    internal suspend fun snapshotHdrSidecarPixels(sidecar: RawHdrSidecarTexture): RawHdrSidecarPixels? =
        withContext(glDispatcher) {
            if (hdrSidecarTextures[sidecar.textureId] !== sidecar) return@withContext null
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                "Unable to activate RAW HDR sidecar context"
            }
            readHdrSidecarPixels(sidecar)
        }

    private fun readHdrSidecarPixels(sidecar: RawHdrSidecarTexture): RawHdrSidecarPixels? {
        val packedWidth = sidecar.encoding.packedWidth(sidecar.width)
        val byteCount = packedWidth.toLong() * sidecar.height * 4
        val buffer = LargeDirectBuffer.allocate(byteCount, "RAW HDR sidecar readback") ?: return null
        var framebuffer = 0
        try {
            framebuffer = MgcGlesSurfaces.framebuffer("RAW HDR sidecar readback", sidecar.textureId)
            val gpuWaitMs = GlesGpuCompletion.awaitSubmittedWork("RAW HDR sidecar readback", ::checkGlError)
            val startNs = System.nanoTime()
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, framebuffer)
            GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0)
            GLES30.glReadPixels(0, 0, packedWidth, sidecar.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
            checkGlError("read RAW HDR sidecar")
            val readMs = (System.nanoTime() - startNs) / 1_000_000.0
            buffer.position(0)
            val bytes = ByteArray(byteCount.toInt()).also { buffer.get(it) }
            PLog.i(TAG, "RAW HDR sidecar readback size=${sidecar.width}x${sidecar.height} " +
                "bytes=$byteCount gpuQueueWaitMs=$gpuWaitMs readMs=$readMs " +
                "readAndCopyMs=${(System.nanoTime() - startNs) / 1_000_000.0}")
            return RawHdrSidecarPixels(
                sidecar.width, sidecar.height, sidecar.sdrWidth, sidecar.sdrHeight, bytes,
                encoding = sidecar.encoding,
            )
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
            MgcGlesSurfaces.deleteFramebuffers(framebuffer)
            LargeDirectBuffer.free(buffer)
        }
    }

    /**
     * Materializes a stacked RGBA16UI texture as packed RGB16 only when a CPU/DNG consumer asks
     * for it. The foreground RAW renderer consumes the texture directly before this work starts.
     */
    internal suspend fun materializeGpuLinearRgbSource(
        source: GpuLinearRgbSource,
    ): ByteBuffer? = withContext(glDispatcher) {
        val valid = source.textureId != 0 &&
            source.width > 0 && source.height > 0 &&
            source.samplesPerPixel == 4 &&
            source.storage == GpuLinearRgbStorage.RGBA16UI &&
            exportedStackTextureIds.contains(source.textureId)
        if (!valid) {
            PLog.e(
                TAG,
                "Unable to materialize invalid stacked GPU source texture=${source.textureId} " +
                    "size=${source.width}x${source.height}x${source.samplesPerPixel}",
            )
            return@withContext null
        }

        val totalStartNs = System.nanoTime()
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                GLES31.GL_FRAMEBUFFER_BARRIER_BIT or
                GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
        )
        val upstreamStackTiming = source.stackCompletionTimeline?.awaitPending(
            syncPoint = "DNG_MATERIALIZATION",
            checkGlError = ::checkGlError,
        )
        val gpuQueueWaitMs = GlesGpuCompletion.awaitSubmittedWork(
            label = "stacked LinearRaw before DNG materialization",
            checkGlError = ::checkGlError,
        )

        val tileEdge = 1024
        val scratchWidth = min(source.width, tileEdge)
        val scratchHeight = min(source.height, tileEdge)
        val outputBytes = source.width.toLong() * source.height.toLong() * 3L * Short.SIZE_BYTES
        val scratchBytes = scratchWidth.toLong() * scratchHeight.toLong() * 4L * Short.SIZE_BYTES
        val allocationStartNs = System.nanoTime()
        val output = LargeDirectBuffer.allocate(
            outputBytes,
            "Stacked LinearRaw deferred RGB16 materialization",
        )?.order(ByteOrder.nativeOrder()) ?: return@withContext null
        val scratch = LargeDirectBuffer.allocate(
            scratchBytes,
            "Stacked LinearRaw deferred RGBA16 tile",
        )?.order(ByteOrder.nativeOrder())
        if (scratch == null) {
            LargeDirectBuffer.free(output)
            return@withContext null
        }
        val allocationMs = (System.nanoTime() - allocationStartNs) / 1_000_000L

        val framebufferIds = IntArray(1)
        GLES30.glGenFramebuffers(1, framebufferIds, 0)
        val framebuffer = framebufferIds[0]
        if (framebuffer == 0) {
            LargeDirectBuffer.free(scratch)
            LargeDirectBuffer.free(output)
            return@withContext null
        }

        var pixelTransferMs = 0L
        var cpuPackMs = 0L
        var completed = false
        try {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                source.textureId,
                0,
            )
            GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
            check(
                GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) ==
                    GLES30.GL_FRAMEBUFFER_COMPLETE
            ) { "Stacked LinearRaw materialization framebuffer is incomplete" }
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 8)

            for (top in 0 until source.height step tileEdge) {
                val tileHeight = min(tileEdge, source.height - top)
                for (left in 0 until source.width step tileEdge) {
                    val tileWidth = min(tileEdge, source.width - left)
                    scratch.clear()
                    val transferStartNs = System.nanoTime()
                    GLES30.glReadPixels(
                        left,
                        top,
                        tileWidth,
                        tileHeight,
                        GLES30.GL_RGBA_INTEGER,
                        GLES30.GL_UNSIGNED_SHORT,
                        scratch,
                    )
                    pixelTransferMs += (System.nanoTime() - transferStartNs) / 1_000_000L
                    checkGlError("materialize stacked LinearRaw tile ($left,$top)")

                    val packStartNs = System.nanoTime()
                    check(
                        DirectBufferPixelPacker.unpackRgba16TileToRgb16(
                            source = scratch,
                            sourceWidth = tileWidth,
                            sourceHeight = tileHeight,
                            destination = output,
                            destinationWidth = source.width,
                            destinationHeight = source.height,
                            destinationLeft = left,
                            destinationTop = top,
                        )
                    ) { "Unable to pack stacked LinearRaw tile ($left,$top)" }
                    cpuPackMs += (System.nanoTime() - packStartNs) / 1_000_000L
                    GlesGpuScheduler.yieldToUiRenderer()
                }
            }
            output.rewind()
            completed = true
            val totalMs = (System.nanoTime() - totalStartNs) / 1_000_000L
            val upstreamStackWaitMs = upstreamStackTiming?.totalWaitMs ?: 0L
            val accountedMs = upstreamStackWaitMs + gpuQueueWaitMs + allocationMs +
                pixelTransferMs + cpuPackMs
            PLog.i(
                TAG,
                "Stacked LinearRaw DNG materialization timing total=${totalMs}ms " +
                    "upstreamStackGpuWait=${upstreamStackWaitMs}ms " +
                    "materializationGpuWait=${gpuQueueWaitMs}ms " +
                    "pixelTransfer=${pixelTransferMs}ms " +
                    "cpuPack=${cpuPackMs}ms allocation=${allocationMs}ms " +
                    "setup=${(totalMs - accountedMs).coerceAtLeast(0L)}ms " +
                    "bytes=$outputBytes",
            )
            output
        } catch (error: Exception) {
            PLog.e(TAG, "Failed to materialize stacked LinearRaw GPU source", error)
            null
        } finally {
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                0,
                0,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, framebufferIds, 0)
            LargeDirectBuffer.free(scratch)
            if (!completed) {
                LargeDirectBuffer.free(output)
            }
        }
    }

    /**
     * Produces normalized RGBA16UI LinearRaw while keeping the MGC merge pipeline GPU-resident.
     * Sabre's merged input stays in un-white-balanced camera RGB through luma and chroma denoise.
     * MeasureMoire reads the Q14 Y plane and quarter-resolution strength map for eligible captures.
     */
    internal suspend fun processMgcSabreGpuLinearRgb(
        rawData: ByteBuffer?,
        width: Int,
        height: Int,
        rowStride: Int,
        samplesPerPixel: Int,
        gpuLinearRgbSource: GpuLinearRgbSource?,
        metadata: RawMetadata,
        sourcePixelsIncludeLensShadingCorrection: Boolean,
        applyLensShadingCorrection: Boolean,
        mode: MgcSabreGpuDenoiseMode,
        lumaStrengthScale: Float = RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
        chromaStrengthScale: Float = RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
    ): MgcSabreGpuDenoiseResult? = withContext(glDispatcher) {
        val requestedLumaStrength = DenoiseStrength.clamp(lumaStrengthScale)
        val requestedChromaStrength = DenoiseStrength.clamp(chromaStrengthScale)
        val applyDefaultDenoise = mode != MgcSabreGpuDenoiseMode.BYPASS_DEFAULT_DENOISE &&
            (requestedLumaStrength > 0f || requestedChromaStrength > 0f)
        val resolvedLumaStrength = if (applyDefaultDenoise) {
            requestedLumaStrength
        } else {
            0f
        }
        val resolvedChromaStrength = if (applyDefaultDenoise) {
            requestedChromaStrength
        } else {
            0f
        }
        val rgbaBytes = width.toLong() * height.toLong() * 4L * Short.SIZE_BYTES
        val rgbBytes = width.toLong() * height.toLong() * 3L * Short.SIZE_BYTES
        val validGeometry = width > 0 && height > 0 &&
            rgbaBytes in 1..Int.MAX_VALUE.toLong() &&
            rgbBytes in 1..Int.MAX_VALUE.toLong()
        val validLayout = samplesPerPixel in 3..4
        val validSource = rawData != null || gpuLinearRgbSource != null
        if (!validGeometry || !validLayout || !validSource || rowStride <= 0) {
            PLog.e(
                TAG,
                "MGC Sabre GPU denoise rejected input: size=${width}x$height " +
                    "rowStride=$rowStride samples=$samplesPerPixel",
            )
            return@withContext null
        }
        if (gpuLinearRgbSource != null) {
            // The stacker exports either transient RGBA16F for default denoise or
            // persistent RGBA16UI. samplesPerPixel still describes the logical/persisted
            // LinearRaw layout (normally packed RGB16), so the storage alpha channel must not
            // leak into the LinearRaw/DNG contract.
            val validGpuSource = gpuLinearRgbSource.textureId != 0 &&
                gpuLinearRgbSource.width == width &&
                gpuLinearRgbSource.height == height &&
                gpuLinearRgbSource.samplesPerPixel == 4 &&
                exportedStackTextureIds.contains(gpuLinearRgbSource.textureId)
            if (!validGpuSource) {
                PLog.e(
                    TAG,
                    "MGC Sabre default denoise rejected GPU source " +
                        "texture=${gpuLinearRgbSource.textureId} " +
                        "source=${gpuLinearRgbSource.width}x${gpuLinearRgbSource.height}" +
                        "x${gpuLinearRgbSource.samplesPerPixel} " +
                        "expected=${width}x${height}x4 " +
                        "logicalSamples=$samplesPerPixel",
                )
                return@withContext null
            }
        }
        if (!isInitialized && !initializeOnGlThread()) {
            PLog.e(TAG, "Unable to initialize RAW context for MGC $mode denoise")
            return@withContext null
        }
        if (width > maxTextureSize || height > maxTextureSize) {
            PLog.e(
                TAG,
                "MGC $mode denoise input ${width}x$height exceeds " +
                    "GL_MAX_TEXTURE_SIZE=$maxTextureSize",
            )
            return@withContext null
        }
        DngCaptureDiagnostics.recordCurrentGl()

        val hasLensShading = hasValidLensShadingMap(metadata)
        if (applyLensShadingCorrection && hasLensShading && !sourcePixelsIncludeLensShadingCorrection) {
            PLog.e(TAG, "Sabre merge output is missing the requested lens-shading correction")
            return@withContext null
        }
        val denoiseMetadata = if (sourcePixelsIncludeLensShadingCorrection && hasLensShading) {
            metadata
        } else {
            metadata.copy(
                lensShadingMap = null,
                lensShadingMapWidth = 0,
                lensShadingMapHeight = 0,
                lensShadingMapGrid = null,
            )
        }
        var exportedTexture = 0
        var createdExportedTexture = false
        var completed = false
        var borrowedTexture = false
        var workingFloatTexture: Int
        var transientDenoiseTargetTexture = 0
        val timing = MgcDenoiseTiming(applyDefaultDenoise && RawStackRuntimeDebug.mgcDefaultDenoiseTimingEnabled)
        val sourceTimeline = gpuLinearRgbSource?.stackCompletionTimeline
        val totalStartNs = System.nanoTime()
        try {
            if (!applyDefaultDenoise &&
                gpuLinearRgbSource != null &&
                gpuLinearRgbSource.storage == GpuLinearRgbStorage.RGBA16UI
            ) {
                exportedTexture = gpuLinearRgbSource.textureId
                exportedStackTextureIds += exportedTexture
                completed = true
                PLog.i(
                    TAG,
                    "MGC Sabre GPU LinearRaw ready: source=SABRE_RGB16UI_GPU " +
                        "size=${width}x$height " +
                        "pass=${MgcSabreGpuDenoiseMode.BYPASS_DEFAULT_DENOISE.name} " +
                        "luma=$resolvedLumaStrength chroma=$resolvedChromaStrength " +
                        "noiseModel=not-applied frames=${metadata.frameCount} " +
                        "readNoise=${metadata.mgcDenoiseReadNoise?.contentToString()} " +
                        "shotNoise=${metadata.mgcDenoiseShotNoise?.contentToString()} " +
                        "strengthMap=${metadata.mgcSpatialStrengthMap?.let { "${it.width}x${it.height}" } ?: "none"} " +
                        "lsc=$sourcePixelsIncludeLensShadingCorrection " +
                        "directHandoff=true textureReuse=true result=RGBA16UI_GPU " +
                        "totalMs=${(System.nanoTime() - totalStartNs) / 1_000_000L}",
                )
                return@withContext MgcSabreGpuDenoiseResult(
                    gpuLinearRgbSource = gpuLinearRgbSource,
                    pixelsIncludeLensShadingCorrection = sourcePixelsIncludeLensShadingCorrection,
                )
            }
            val hasDirectFloatSource =
                gpuLinearRgbSource?.storage == GpuLinearRgbStorage.RGBA16F
            if (!hasDirectFloatSource) {
                setupFullResFramebuffer(width, height)
            }
            val preparationStartNs = System.nanoTime()
            val sourceLabel = if (gpuLinearRgbSource != null) {
                GLES31.glMemoryBarrier(
                    GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                        GLES31.GL_FRAMEBUFFER_BARRIER_BIT or
                        GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
                )
                // Producer and consumer share this GL context and submit in command order.
                if (!timing.enabled) sourceTimeline?.releasePending()
                if (gpuLinearRgbSource.storage == GpuLinearRgbStorage.RGBA16F) {
                    workingFloatTexture = gpuLinearRgbSource.textureId
                    "SABRE_RGB16F_GPU"
                } else {
                    if (rawTextureId != 0 && rawTextureId != gpuLinearRgbSource.textureId) {
                        GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
                    }
                    rawTextureId = gpuLinearRgbSource.textureId
                    borrowedTexture = true
                    renderLinearRawRgbToTexture(
                        sourceTextureId = rawTextureId,
                        sourceSamplesPerPixel = gpuLinearRgbSource.samplesPerPixel,
                        targetTextureId = demosaicTextureId,
                        width = width,
                        height = height,
                    )
                    workingFloatTexture = demosaicTextureId
                    "SABRE_RGB16UI_GPU"
                }
            } else {
                uploadLinearRawRgbTextureFromBuffer(
                    buffer = requireNotNull(rawData).duplicate().order(ByteOrder.nativeOrder()),
                    width = width,
                    height = height,
                    rowStride = rowStride,
                    samplesPerPixel = samplesPerPixel,
                )
                renderLinearRawRgbToTexture(
                    sourceTextureId = rawTextureId,
                    sourceSamplesPerPixel = samplesPerPixel,
                    targetTextureId = demosaicTextureId,
                    width = width,
                    height = height,
                )
                workingFloatTexture = demosaicTextureId
                "SABRE_RGB_CPU"
            }
            val preparationMs = (System.nanoTime() - preparationStartNs) / 1_000_000L
            var parameterMs = 0L
            var denoiseMs = 0L
            var noiseModel = "not-applied"
            if (applyDefaultDenoise) {
                val parameterStartNs = System.nanoTime()
                val defaultDenoiseMetadata = sabreOutputNoiseMetadata(denoiseMetadata)
                val propagatedSnr = checkNotNull(metadata.mgcDenoiseTuningSnr?.takeIf {
                    it.isFinite() && it >= 0f
                }) {
                    "MGC $mode default denoise is missing output-frame SNR"
                }
                if (timing.enabled && sourceTimeline != null) {
                    timing.measure("noiseUpstreamCheckpoints") {
                        sourceTimeline.awaitPending("MGC_DENOISE_NOISE_INPUT", ::checkGlError)
                    }
                }
                timing.awaitGpu("noiseInputGpuBoundary", ::checkGlError)
                val observedStackNoise = runCatching {
                    mgcDenoise.observeRawStackNoise(
                        source = workingFloatTexture,
                        width = width,
                        height = height,
                        metadata = defaultDenoiseMetadata,
                        timing = timing,
                    )
                }.onFailure { error ->
                    PLog.w(TAG, "MGC $mode could not measure merged noise", error)
                }.getOrNull()
                val profile = defaultDenoiseMetadata.resolvedPhotonImagingTuning
                val usesObservedNoise =
                    profile.noiseModel.stackDenoiseNoiseSource ==
                        PhotonStackDenoiseNoiseSource.OBSERVED && observedStackNoise != null
                noiseModel = if (usesObservedNoise) "observed" else "metadata"
                val denoiseConfig = timing.measure("noiseConfig") {
                    checkNotNull(
                        MgcFullResolutionDenoise.prepareRawGpuDenoiseConfig(
                            fullWidth = width,
                            fullHeight = height,
                            outputScale = 1f,
                            metadata = defaultDenoiseMetadata,
                            sourceIsBayer = false,
                            applyLensShadingToDenoiseStrength = true,
                            tuningSnr = propagatedSnr,
                            pass = MgcFullResolutionDenoise.Pass.SABRE_DEFAULT,
                            lumaStrengthScale = resolvedLumaStrength,
                            chromaStrengthScale = resolvedChromaStrength,
                            observedStackNoise = observedStackNoise,
                        ),
                    ) { "MGC $mode GPU denoise config failed" }
                }
                DngCaptureDiagnostics.put("denoise.measureMoire", denoiseConfig.measureMoireEnabled)
                DngCaptureDiagnostics.put("denoise.propagatedSnr", propagatedSnr)
                DngCaptureDiagnostics.put("denoise.tuningSnr", observedStackNoise?.snr ?: propagatedSnr)
                DngCaptureDiagnostics.put(
                    "denoise.filterNoiseVarianceScale",
                    profile.denoise.rawMax.filterNoiseVarianceScale,
                )
                if (observedStackNoise != null) {
                    DngCaptureDiagnostics.put("denoise.observedSnr", observedStackNoise.snr)
                    DngCaptureDiagnostics.put("denoise.observedTiles", observedStackNoise.tileCount)
                    DngCaptureDiagnostics.put("denoise.tuning.luma", denoiseConfig.luma?.strength?.contentToString())
                    DngCaptureDiagnostics.put("denoise.tuning.lumaRevert", denoiseConfig.luma?.revertFactor?.contentToString())
                    DngCaptureDiagnostics.put("denoise.tuning.chroma", denoiseConfig.chroma?.strength?.contentToString())
                }
                parameterMs = (System.nanoTime() - parameterStartNs) / 1_000_000L

                val denoiseStartNs = System.nanoTime()
                transientDenoiseTargetTexture = timing.measure("denoiseTargetAllocation") {
                    MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, width, height, "MGC default denoise target")
                }
                timing.measure("denoiseSubmit", trackThreadCpu = true) {
                    mgcDenoise.render(
                        source = workingFloatTexture,
                        target = transientDenoiseTargetTexture,
                        width = width,
                        height = height,
                        globalOriginX = 0,
                        globalOriginY = 0,
                        fullWidth = width,
                        fullHeight = height,
                        config = denoiseConfig,
                    )
                }
                workingFloatTexture = transientDenoiseTargetTexture
                denoiseMs = (System.nanoTime() - denoiseStartNs) / 1_000_000L
                timing.awaitGpu("denoiseGpuBoundary", ::checkGlError)
            } else {
                PLog.i(
                    TAG,
                    "MGC GPU handoff: default luma/chroma denoise bypassed",
                )
            }

            val gpuReturnStartNs = System.nanoTime()
            exportedTexture = timing.measure("exportTargetAllocation") {
                gpuLinearRgbSource?.takeIf { it.storage == GpuLinearRgbStorage.RGBA16UI }?.textureId
                    ?: createNormalizedLinearRawTexture(width, height).also {
                        createdExportedTexture = true
                    }
            }
            if (timing.enabled) {
                timing.measure("exportProgram") {
                    check(linearFloatToUintPass.initialize()) { "Linear RAW float-to-uint program unavailable" }
                }
            }
            timing.measure("exportSubmit") {
                renderLinearRawFloatToUint(
                    sourceTextureId = workingFloatTexture,
                    targetTextureId = exportedTexture,
                    width = width,
                    height = height,
                )
            }
            val gpuReturnSubmitMs =
                (System.nanoTime() - gpuReturnStartNs) / 1_000_000L
            timing.awaitGpu("exportGpuBoundary", ::checkGlError)
            exportedStackTextureIds += exportedTexture
            if (timing.enabled) {
                PLog.i(TAG, "MGC default denoise diagnostic pass=$mode size=${width}x$height ${timing.logFields()}")
            }
            completed = true
            PLog.i(
                TAG,
                "MGC Sabre GPU LinearRaw ready: source=$sourceLabel " +
                    "size=${width}x$height " +
                    "pass=${if (applyDefaultDenoise) {
                        mode.name
                    } else {
                        MgcSabreGpuDenoiseMode.BYPASS_DEFAULT_DENOISE.name
                    }} " +
                    "luma=$resolvedLumaStrength " +
                    "chroma=$resolvedChromaStrength " +
                    "noiseModel=$noiseModel " +
                    "frames=${metadata.frameCount} " +
                    "readNoise=${metadata.mgcDenoiseReadNoise?.contentToString()} " +
                    "shotNoise=${metadata.mgcDenoiseShotNoise?.contentToString()} " +
                    "strengthMap=${metadata.mgcSpatialStrengthMap?.let {
                        "${it.width}x${it.height}"
                    } ?: "none"} " +
                    "lsc=$sourcePixelsIncludeLensShadingCorrection " +
                    "prepareSubmitMs=$preparationMs " +
                    "parameterMs=$parameterMs denoiseMs=$denoiseMs " +
                    "gpuReturnSubmitMs=$gpuReturnSubmitMs " +
                    "cpuPackMs=0 textureReuse=${!createdExportedTexture} " +
                    "result=RGBA16UI_GPU " +
                    "totalMs=${(System.nanoTime() - totalStartNs) / 1_000_000L}",
            )
            MgcSabreGpuDenoiseResult(
                gpuLinearRgbSource = GpuLinearRgbSource(
                    textureId = exportedTexture,
                    width = width,
                    height = height,
                    samplesPerPixel = 4,
                    stackCompletionTimeline = null,
                    storage = GpuLinearRgbStorage.RGBA16UI,
                ),
                pixelsIncludeLensShadingCorrection = sourcePixelsIncludeLensShadingCorrection,
            )
        } catch (error: Exception) {
            PLog.e(TAG, "Failed to process MGC Sabre GPU output", error)
            null
        } finally {
            if (timing.enabled) sourceTimeline?.releasePending()
            mgcDenoise.clearPool()
            if (transientDenoiseTargetTexture != 0) {
                MgcGlesSurfaces.deleteTextures(transientDenoiseTargetTexture)
            }
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            releaseFullResFramebuffers()
            if (borrowedTexture) {
                rawTextureId = 0
            }
            if (!completed && createdExportedTexture && exportedTexture != 0) {
                exportedStackTextureIds.remove(exportedTexture)
                GLES30.glDeleteTextures(1, intArrayOf(exportedTexture), 0)
            }
        }
    }

    // EGL 资源
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    // Fullscreen passes own their shader programs and lifecycle.
    private val fullscreenQuad = RawFullscreenQuad()
    private val profileGainTableAlgorithm = DngPhotonProfileGainTableAlgorithm()
    private val filmicHighlightReconstructionAlgorithm =
        DarktableFilmicHighlightReconstructionAlgorithm(fullscreenQuad)
    private val dcpTextureResources = DcpTextureResources()
    private val curveTextureResources = RawCurveTextureResources()
    private val engineTonePass = RawEngineTonePass(
        fullscreenQuad,
        dcpTextureResources,
        curveTextureResources,
    )
    private val hncsOutputLinearPass = HncsOutputLinearPass(fullscreenQuad)
    private val adjustmentPass = RawAdjustmentPass(fullscreenQuad)
    private val srgbPass = RawSrgbPass(fullscreenQuad)
    private val sharpenPass = RawSharpenPass(fullscreenQuad)
    private val mgcSharpen = MgcSharpen()
    private val mgcDenoise = GlesMgcDenoise()
    /** Final SDR/HDR pixels keep the RGBA16F layout all the way into the Bitmap. */
    private val outputTransfer = RawFloatTextureTransfer(RawFloatTextureTransfer.Layout.HALF)
    private val outputRgba8Transfer = RawFloatTextureTransfer(RawFloatTextureTransfer.Layout.RGBA8)
    private var outputTransferAvailable = false
    private var outputRgba8TransferAvailable = false
    private var outputTextureIsRgba8 = false
    /** RAISR reads the finalized tile as float RGBA, so it needs its own transfer layout. */
    private val raisrTransfer = RawFloatTextureTransfer(RawFloatTextureTransfer.Layout.FLOAT)
    /** Lifted MGC RAISR finish-stage magnification; only used at the 2x output scale. */
    private val mgcRaisrUpscale = MgcRaisrUpscale()
    private val outputPass = RawOutputPass(fullscreenQuad)
    private var inlineLutProcessor: LutImageProcessor? = null
    private val linearUintToFloatPass = RawLinearUintToFloatPass()
    private val linearRgbExpandPass = RawLinearRgbExpandPass()
    private val linearFloatToUintPass = RawLinearFloatToUintPass()
    private val warpRectilinearPass = RawWarpRectilinearPass(fullscreenQuad)
    private val linearRcdPass = RawLinearRcdPass(fullscreenQuad)
    private val hdrReferencePass = RawHdrReferencePass(engineTonePass)
    private val hdrSidecarPass = RawHdrSidecarPass(fullscreenQuad)
    private val quadBayerReconstruction = GlesMgcQuadBayerReconstruction()
    private val vgnDemosaicAlgorithm = VgnDemosaicAlgorithm()
    private val sabreResolveDemosaicAlgorithm = SabreResolveDemosaicAlgorithm()
    private val demosaicNoisePropagationCalibrator = DemosaicNoisePropagationCalibrator(
        initializePipeline = { cfaPattern, algorithm ->
            if (RawMetadata.isQuadBayer(cfaPattern)) {
                ensureQuadReconstructionPrograms()
            } else {
                ensureStandardBayerDemosaicPrograms(algorithm)
            }
        },
        renderDemosaic = { request ->
            if (RawMetadata.isQuadBayer(request.metadata.cfaPattern)) {
                runQuadBayerReconstruction(
                    metadata = request.metadata,
                    width = request.width,
                    height = request.height,
                    highlightReconstructionEnabled = false,
                    rawInputTextureId = request.rawTextureId,
                    outputTargetTextureId = request.outputTextureId,
                )
            } else {
                runStandardBayerDemosaic(
                    algorithm = request.demosaicAlgorithm,
                    metadata = request.metadata,
                    width = request.width,
                    height = request.height,
                    highlightReconstructionEnabled = false,
                    rawInputTextureId = request.rawTextureId,
                    linearOutputTargetTextureId = request.linearOutputTextureId,
                    outputTargetTextureId = request.outputTextureId,
                )
            }
        },
    )

    private var rawTextureId = 0
    private var rawTileTextureWidth = 0
    private var rawTileTextureHeight = 0
    private var profileGainTableTextureId = 0
    private var profileGainTableTextureSource: DngProfileGainTableMap? = null

    private var demosaicFramebufferId = 0
    private var demosaicTextureId = 0
    private var demosaicWidth = 0
    private var demosaicHeight = 0
    private var linearOutputFramebufferId = 0
    private var linearOutputTextureId = 0

    private var combinedFramebufferId = 0
    private var combinedTextureId = 0
    private var combinedWidth = 0
    private var combinedHeight = 0
    private var engineToneFramebufferId = 0
    private var engineToneTextureId = 0
    private var engineToneWidth = 0
    private var engineToneHeight = 0
    private var adjustmentFramebufferId = 0
    private var adjustmentTextureId = 0
    private var adjustmentWidth = 0
    private var adjustmentHeight = 0

    private var hdrReferenceFramebufferId = 0
    private var hdrReferenceTextureId = 0
    private var hdrReferenceWidth = 0
    private var hdrReferenceHeight = 0

    private var sharpenFramebufferId = 0
    private var sharpenTextureId = 0
    private var sharpenWidth = 0
    private var sharpenHeight = 0
    private var outputFramebufferId = 0
    private var outputTextureId = 0

    private var mgcDenoiseTargetTextureId = 0
    private var mgcDenoiseTargetWidth = 0
    private var mgcDenoiseTargetHeight = 0


    suspend fun prewarmDepthEstimator(context: Context) = withContext(Dispatchers.Default) {
        val start = System.currentTimeMillis()
        SharedDepthEstimator.prewarm(context.applicationContext)
        PLog.d(TAG, "RAW DepthEstimator prewarmed, took=${System.currentTimeMillis() - start}ms")
    }

    private var lensShadingTextureId = 0
    private var dummyShadingTextureId = 0

    data class SceneStats(
        val exposureGain: Float,
        val curveLut: FloatArray? = null
    )

    private data class FilmicToneCurveUniforms(
        val blackRelativeExposure: Float,
        val whiteRelativeExposure: Float,
        val dynamicRange: Float,
        val inputMin: Float,
        val inputMax: Float,
        val latitudeMin: Float,
        val latitudeMax: Float,
        val m1: FloatArray,
        val m2: FloatArray,
        val m3: FloatArray,
        val m4: FloatArray,
        val m5: FloatArray
    )

    /**
     * MGC GuidedUpsample develops the tone stage on its box-downsampled grid and regresses the
     * result back onto the full-resolution camera guide. Fotufilm's grain is film-plane texture
     * that no function of the guide carries, so the regression would average it away (and the
     * smaller virtual frame would lay it at that grid's pitch). Spektrafilm's spatial graph and
     * scanner optics also operate at native pixel pitch, independently of the camera guide.
     */
    private fun usesGuidedToneUpsample(
        geometry: RawOutputGeometry,
        colorEngine: RawRenderingEngine,
        spectralFilmLut: SpectralFilmLut?,
    ) = geometry.mgcFinishResolution.needsGuidedUpsample && !colorEngine.isFotufilm &&
        (spectralFilmLut == null ||
            (spectralFilmLut.graph == null && SpektrafilmScannerPass.support(spectralFilmLut.tuning) == 0))

    private data class RawTileRenderConfig(
        val context: Context,
        val rowStride: Int,
        val fullWidth: Int,
        val fullHeight: Int,
        val samplesPerPixel: Int,
        val isMergedCapture: Boolean,
        val rawDemosaicAlgorithm: RawDemosaicAlgorithm,
        val metadata: RawMetadata,
        val tiles: List<RawRenderTile>,
        val outputSourceBounds: Rect,
        val outputGeometry: RawOutputGeometry,
        val rotation: Int,
        val includeHdrReference: Boolean,
        val enableHdrShadowMatch: Boolean,
        val chromaDenoiseValue: Float?,
        val denoiseValue: Float?,
        val sharpeningValue: Float,
        val linearColorCorrectionMatrix: FloatArray,
        val linearCameraWhite: FloatArray,
        val hueSatMap: DcpHueSatMap?,
        val deferDcpHueSatUntilAfterPgtm: Boolean,
        val applyLinearDngBaselineExposure: Boolean,
        val hasProfileGainTableMap: Boolean,
        val applyDcpBaselineExposureOffset: Boolean,
        val clampProfileRgb: Boolean,
        val supportProfileOverrange: Boolean,
        val hueSatMapSupportsOverrange: Boolean,
        val hncsCameraDomainGains: FloatArray?,
        val colorEngine: RawRenderingEngine,
        val activeDcpRenderPlan: DcpRenderPlan?,
        val profileExposureUniforms: ProfileExposureUniforms,
        val spectralFilmLut: SpectralFilmLut?,
        val fotufilm: FotufilmRenderRequest?,
        val hncsRenderPlan: HncsRenderPlan?,
        val lumixRenderPlan: LumixRenderPlan?,
        val canonRenderPlan: CanonRenderPlan?,
        val leicaRenderPlan: LeicaRenderPlan?,
        val oppoFrame: OppoMasterFrame?,
        val engineWorkingColorSpace: ColorSpace,
        val profileToEngineTransform: FloatArray,
        val shadowsHighlightsParams: ShadowsHighlightsParams,
        val rawBlackPointCorrection: Float,
        val rawWhitePointCorrection: Float,
        val rawToneMappingParameters: RawToneMappingParameters,
        val monochromeCamToSrgb: FloatArray? = null,
    )

    private data class RawTileBitmapResult(
        val sdrBitmap: Bitmap,
        val hdrReferenceBitmap: Bitmap?,
    )

    private data class RawCombinedRenderOutput(
        val encodedTextureId: Int,
        val linearSdrTextureId: Int,
    )

    private fun SceneStats.toRenderPlan(): RawRenderPlan {
        return RawRenderPlan(
            sceneNormalizationGain = exposureGain,
            sdrCurveLut = curveLut
        )
    }

    private fun resolveWorkingColorSpace(): android.graphics.ColorSpace =
        android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)


    private var isInitialized = false
    private var maxTextureSize = 8192 // default, queried at init

    fun getRawColorSpace(rawRenderingEngine: RawRenderingEngine = RawRenderingEngine.Standard): ColorSpace {
        return rawRenderingEngine.workingColorSpace
    }

    private fun applyCfaCorrectionOverride(metadata: RawMetadata, mode: String?): RawMetadata {
        val resolvedCfaPattern = RawCfaCorrection.patternFromMode(mode) ?: return metadata
        if (resolvedCfaPattern == metadata.cfaPattern) {
            return metadata
        }
        PLog.d(TAG, "RAW DNG CFA override mode=$mode cfa=${metadata.cfaPattern}->$resolvedCfaPattern")
        return metadata.copy(cfaPattern = resolvedCfaPattern)
    }

    private fun applyBlackLevelOverride(
        metadata: RawMetadata,
        mode: String?,
        customBlackLevel: Float?
    ): RawMetadata {
        val resolvedBlackLevel = RawProcessor.resolveBlackLevelForMode(
            defaultBlackLevel = metadata.blackLevel,
            blackLevelMode = mode,
            customBlackLevel = customBlackLevel
        )
        if (metadata.blackLevel.contentEquals(resolvedBlackLevel)) {
            return metadata
        }
        PLog.d(TAG, "RAW DNG black level override mode=$mode value=${resolvedBlackLevel.joinToString()}")
        return metadata.copy(blackLevel = resolvedBlackLevel)
    }

    private fun applyWhiteLevelOverride(
        metadata: RawMetadata,
        mode: String?,
        customWhiteLevel: Float?
    ): RawMetadata {
        val resolvedWhiteLevel = RawWhiteLevelCorrection.resolveWhiteLevel(
            defaultWhiteLevel = metadata.whiteLevel,
            mode = mode,
            customWhiteLevel = customWhiteLevel
        )
        if (metadata.whiteLevel == resolvedWhiteLevel) {
            return metadata
        }
        PLog.d(TAG, "RAW DNG white level override mode=$mode value=$resolvedWhiteLevel")
        return metadata.copy(whiteLevel = resolvedWhiteLevel)
    }

    private fun applyDngMetadataOverrides(
        metadata: RawMetadata,
        rawBlackLevelMode: String?,
        rawCustomBlackLevel: Float?,
        rawWhiteLevelMode: String?,
        rawCustomWhiteLevel: Float?,
        rawCfaCorrectionMode: String?
    ): RawMetadata {
        return applyCfaCorrectionOverride(
            metadata = applyWhiteLevelOverride(
                metadata = applyBlackLevelOverride(metadata, rawBlackLevelMode, rawCustomBlackLevel),
                mode = rawWhiteLevelMode,
                customWhiteLevel = rawCustomWhiteLevel
            ),
            mode = rawCfaCorrectionMode
        )
    }

    private fun demosaicCalculationWbGains(metadata: RawMetadata): FloatArray {
        val gains = metadata.whiteBalanceGains
        fun safeGain(index: Int, fallback: Float): Float {
            val value = gains.getOrElse(index) { fallback }
            return if (value.isFinite() && value > 0f) value else fallback
        }

        val greenEven = safeGain(1, 1f)
        val greenOdd = safeGain(2, greenEven)
        val greenBase = ((greenEven + greenOdd) * 0.5f)
            .takeIf { it.isFinite() && it > 0f }
            ?: 1f

        fun normalized(value: Float): Float {
            val relative = value / greenBase.coerceAtLeast(1e-6f)
            return if (relative.isFinite()) {
                relative.coerceIn(
                    RCD_HIGHLIGHT_RECONSTRUCTION_MIN_WB_GAIN,
                    RCD_HIGHLIGHT_RECONSTRUCTION_MAX_WB_GAIN
                )
            } else {
                1f
            }
        }

        return floatArrayOf(
            normalized(safeGain(0, greenBase)),
            1f,
            1f,
            normalized(safeGain(3, greenBase))
        )
    }

    /**
     * 处理 DNG 文件
     *
     * @param dngFilePath DNG 文件路径
     * @param aspectRatio 目标宽高比
     * @param cropRegion 可选裁切区域（在 RAW 纹理空间）
     * @param sharpeningValue 锐化强度，范围见 [RawSharpeningDefaults.valueRange]
     * @return 处理后的 Bitmap，失败返回 null
     */
    suspend fun process(
        context: Context,
        dngFilePath: String,
        aspectRatio: AspectRatio?,
        cropRegion: Rect?,
        rotation: Int,
        exposureBias: Float = 0f,
        rawExposureCompensation: Float = 0f,
        rawAutoExposure: Boolean = false,
        rawMeteringMode: MeteringMode? = null,
        capturedRawMeteringMode: MeteringMode? = null,
        rawHighlightsAdjustment: Float = 0f,
        rawShadowsAdjustment: Float = 0f,
        rawBlackPointCorrection: Float = 0f,
        rawWhitePointCorrection: Float = 0f,
        applyLensShadingCorrection: Boolean = true,
        rawBlackLevelMode: String? = null,
        rawCustomBlackLevel: Float? = null,
        rawWhiteLevelMode: String? = null,
        rawCustomWhiteLevel: Float? = null,
        sharpeningValue: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
        denoiseValue: Float? = null,
        chromaDenoiseValue: Float? = null,
        rawDcpId: String? = null,
        rawCalibrationDcpId: String? = null,
        rawEmbeddedDngProfileId: String? = null,
        rawNoiseProfileId: String = RawNoiseProfileManager.DEFAULT_PROFILE_ID,
        rawHncsProfileId: String? = null,
        rawHncsRenderIntent: HncsRenderIntent = HncsRenderIntent.Standard,
        rawHncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
        dcpRenderPlan: DcpRenderPlan? = null,
        spectralFilmStock: String? = null,
        spectralFilmPrint: String? = null,
        spectralFilmTuning: SpectralFilmTuning = SpectralFilmTuning.DEFAULT,
        fotufilmDocument: FotufilmDocument? = null,
        rawRenderingEngine: RawRenderingEngine = RawRenderingEngine.Standard,
        rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
        forceRegeneratePhotonPgtm: Boolean = false,
        photonHdrRatio: Float? = null,
        photonSourceToShortGain: Float? = null,
        /** Persisted tuning SNRs of a merged capture ([RawMgcTuningSnr]). */
        mgcTuningSnr: RawMgcTuningSnr? = null,
        rawCfaCorrectionMode: String? = null,
        rawBlackBorderCrop: RawBlackBorderCrop = RawBlackBorderCrop(),
        rawOutputScale: Float = 1f,
        rawOutputUpscaleMode: RawOutputUpscaleMode = RawOutputUpscaleMode.DEFAULT,
        rawDemosaicAlgorithm: RawDemosaicAlgorithm = RawDemosaicAlgorithm.DEFAULT,
        rawPhysicalOutputSize: Size? = null,
        onMetadata: ((RawMetadata) -> Unit)? = null
    ): Bitmap? = withContext(glDispatcher) {
        val dngFile = File(dngFilePath)
        if (!dngFile.exists() || !dngFile.canRead()) {
            PLog.e(TAG, "DNG file not found or not readable: $dngFilePath")
            return@withContext null
        }

        try {
            processInternal(
                context = context,
                aspectRatio = aspectRatio,
                cropRegion = cropRegion,
                rotation = rotation,
                exposureBias = exposureBias,
                rawExposureCompensation = rawExposureCompensation,
                rawAutoExposure = rawAutoExposure,
                rawMeteringMode = rawMeteringMode,
                capturedRawMeteringMode = capturedRawMeteringMode,
                rawHighlightsAdjustment = rawHighlightsAdjustment,
                rawShadowsAdjustment = rawShadowsAdjustment,
                rawBlackPointCorrection = rawBlackPointCorrection,
                rawWhitePointCorrection = rawWhitePointCorrection,
                applyLensShadingCorrection = applyLensShadingCorrection,
                rawBlackLevelMode = rawBlackLevelMode,
                rawCustomBlackLevel = rawCustomBlackLevel,
                rawWhiteLevelMode = rawWhiteLevelMode,
                rawCustomWhiteLevel = rawCustomWhiteLevel,
                sharpeningValue = sharpeningValue,
                denoiseValue = denoiseValue,
                chromaDenoiseValue = chromaDenoiseValue,
                rawDcpId = rawDcpId,
                rawCalibrationDcpId = rawCalibrationDcpId,
                rawEmbeddedDngProfileId = rawEmbeddedDngProfileId,
                rawNoiseProfileId = rawNoiseProfileId,
                rawHncsProfileId = rawHncsProfileId,
                rawHncsRenderIntent = rawHncsRenderIntent,
                rawHncsFilmCurveMode = rawHncsFilmCurveMode,
                dcpRenderPlan = dcpRenderPlan,
                spectralFilmStock = spectralFilmStock,
                spectralFilmPrint = spectralFilmPrint,
                spectralFilmTuning = spectralFilmTuning,
                fotufilmDocument = fotufilmDocument,
                rawRenderingEngine = rawRenderingEngine,
                rawToneMappingParameters = rawToneMappingParameters,
                forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
                refreshLegacyExposure = forceRegeneratePhotonPgtm,
                photonHdrRatio = photonHdrRatio,
                photonSourceToShortGain = photonSourceToShortGain,
                mgcTuningSnr = mgcTuningSnr,
                rawCfaCorrectionMode = rawCfaCorrectionMode,
                rawBlackBorderCrop = rawBlackBorderCrop,
                rawOutputScale = rawOutputScale,
                rawOutputUpscaleMode = rawOutputUpscaleMode,
                rawDemosaicAlgorithm = rawDemosaicAlgorithm,
                rawPhysicalOutputSize = rawPhysicalOutputSize,
                dngFile = dngFile,
                onMetadata = onMetadata
            )?.sdrBitmap
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to process DNG file: $dngFilePath", e)
            null
        }
    }

    /**
     * 处理 RAW Buffer (例如来自 MultiFrameStacker 的输出)
     */
    suspend fun process(
        context: Context,
        rawData: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        metadata: RawMetadata,
        aspectRatio: AspectRatio,
        cropRegion: Rect?,
        rotation: Int,
        rawExposureCompensation: Float = 0f,
        rawHighlightsAdjustment: Float = 0f,
        rawShadowsAdjustment: Float = 0f,
        rawBlackPointCorrection: Float = 0f,
        rawWhitePointCorrection: Float = 0f,
        applyLensShadingCorrection: Boolean = true,
        sharpeningValue: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
        denoiseValue: Float? = null,
        chromaDenoiseValue: Float? = null,
        rawDcpId: String? = null,
        rawCalibrationDcpId: String? = null,
        rawEmbeddedDngProfileId: String? = null,
        rawNoiseProfileId: String = RawNoiseProfileManager.DEFAULT_PROFILE_ID,
        rawHncsProfileId: String? = null,
        rawHncsRenderIntent: HncsRenderIntent = HncsRenderIntent.Standard,
        rawHncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
        dcpRenderPlan: DcpRenderPlan? = null,
        spectralFilmStock: String? = null,
        spectralFilmPrint: String? = null,
        spectralFilmTuning: SpectralFilmTuning = SpectralFilmTuning.DEFAULT,
        fotufilmDocument: FotufilmDocument? = null,
        rawRenderingEngine: RawRenderingEngine = RawRenderingEngine.Standard,
        rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
        rawBlackBorderCrop: RawBlackBorderCrop = RawBlackBorderCrop(),
        rawOutputScale: Float = 1f,
        rawOutputUpscaleMode: RawOutputUpscaleMode = RawOutputUpscaleMode.DEFAULT,
        rawDemosaicAlgorithm: RawDemosaicAlgorithm = RawDemosaicAlgorithm.DEFAULT,
        rawPhysicalOutputSize: Size? = null,
    ): Bitmap? = withContext(glDispatcher) {
        try {
            if (!isInitialized) {
                if (!initializeOnGlThread()) {
                    PLog.e(TAG, "Failed to initialize processor")
                    return@withContext null
                }
            }

            processInternal(
                context = context,
                rawData = rawData,
                width = width,
                height = height,
                rowStride = rowStride,
                metadata = metadata,
                aspectRatio = aspectRatio,
                cropRegion = cropRegion,
                rotation = rotation,
                rawExposureCompensation = rawExposureCompensation,
                rawHighlightsAdjustment = rawHighlightsAdjustment,
                rawShadowsAdjustment = rawShadowsAdjustment,
                rawBlackPointCorrection = rawBlackPointCorrection,
                rawWhitePointCorrection = rawWhitePointCorrection,
                applyLensShadingCorrection = applyLensShadingCorrection,
                sharpeningValue = sharpeningValue,
                denoiseValue = denoiseValue,
                chromaDenoiseValue = chromaDenoiseValue,
                rawDcpId = rawDcpId,
                rawCalibrationDcpId = rawCalibrationDcpId,
                rawEmbeddedDngProfileId = rawEmbeddedDngProfileId,
                rawNoiseProfileId = rawNoiseProfileId,
                rawHncsProfileId = rawHncsProfileId,
                rawHncsRenderIntent = rawHncsRenderIntent,
                rawHncsFilmCurveMode = rawHncsFilmCurveMode,
                dcpRenderPlan = dcpRenderPlan,
                spectralFilmStock = spectralFilmStock,
                spectralFilmPrint = spectralFilmPrint,
                spectralFilmTuning = spectralFilmTuning,
                fotufilmDocument = fotufilmDocument,
                rawRenderingEngine = rawRenderingEngine,
                rawToneMappingParameters = rawToneMappingParameters,
                rawBlackBorderCrop = rawBlackBorderCrop,
                rawOutputScale = rawOutputScale,
                rawOutputUpscaleMode = rawOutputUpscaleMode,
                rawDemosaicAlgorithm = rawDemosaicAlgorithm,
                rawPhysicalOutputSize = rawPhysicalOutputSize,
            )?.sdrBitmap
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to process RAW buffer", e)
            null
        }
    }

    /** Prepares one mutually exclusive adaptive-exposure path in the capture GL context. */
    internal suspend fun prepareCaptureProfile(
        context: Context,
        input: RawDngCaptureProfileInput,
        aspectRatio: AspectRatio?,
        cropRegion: Rect?,
        rotation: Int,
        hdrNetMaxRatio: Float,
        exposureMode: RawAdaptiveExposureMode,
        autoExposureEnabled: Boolean = false,
        googleLtmDehazeOptions: RawGoogleLtmDehazeOptions,
        statsBounds: Rect?,
        rawBlackPointCorrection: Float = 0f,
        rawWhitePointCorrection: Float = 0f,
        applyLensShadingCorrection: Boolean = true,
        rawBlackBorderCrop: RawBlackBorderCrop = RawBlackBorderCrop(),
        rawNoiseProfileId: String = RawNoiseProfileManager.DEFAULT_PROFILE_ID,
        rawDemosaicAlgorithm: RawDemosaicAlgorithm = RawDemosaicAlgorithm.DEFAULT,
        monochromeMode: Boolean = false,
        monochromeFilter: MonochromeOpticalFilter = MonochromeOpticalFilter.DEFAULT,
        monochromeToneStyle: MonochromeToneStyle = MonochromeToneStyle.DEFAULT,
    ): RawDngCaptureProfileResult? = withContext(glDispatcher) {
        var preparedResult: RawDngCaptureProfileResult? = null
        try {
            val captureMetadata = input.metadata
            val singleCfa = (exposureMode.generatesProfileGainTableMap || autoExposureEnabled) &&
                captureMetadata.captureCfaMeter == null &&
                input.samplesPerPixel == 1 &&
                captureMetadata.cfaPattern in RawMetadata.CFA_RGGB..RawMetadata.CFA_QUAD_8X8_BGGR
            val captureCfaMeter = if (singleCfa) {
                val requested = statsBounds ?: calculateOutputSourceBounds(
                    input.width, input.height, aspectRatio, cropRegion, captureMetadata.defaultCrop,
                )
                val phasePeriod = RawCfaCorrection.expandedBayerBlockSize(captureMetadata.cfaPattern) * 2
                val bounds = RawDefaultCropOverride.alignToBayerPhase(
                    requested, input.width, input.height, phasePeriod = phasePeriod,
                )
                    ?: return@withContext null
                val source = input.rawData?.duplicate()?.order(ByteOrder.nativeOrder())
                    ?: return@withContext null
                val metadataForMeter = if (applyLensShadingCorrection) captureMetadata
                    else captureMetadata.copy(lensShadingMap = null)
                val croppedMetadata = RawPhysicalCrop(
                    sourceBounds = bounds,
                    sourceWidth = input.width,
                    sourceHeight = input.height,
                    activeSourceBounds = Rect(0, 0, input.width, input.height),
                    sensorOriginX = bounds.left,
                    sensorOriginY = bounds.top,
                    activeSensorWidth = input.width,
                    activeSensorHeight = input.height,
                ).rebase(metadataForMeter)
                RawFastMomentsCfaMeter.prepare(
                    samples = source,
                    width = input.width,
                    height = input.height,
                    sourceBounds = bounds,
                    metadata = croppedMetadata,
                    frameNumber = input.captureFrameNumber,
                    rowStrideBytes = input.rowStride,
                ) ?: return@withContext null
            } else {
                captureMetadata.captureCfaMeter
            }
            processInternal(
                context = context,
                rawData = input.rawData,
                width = input.width,
                height = input.height,
                rowStride = input.rowStride,
                samplesPerPixel = input.samplesPerPixel,
                gpuLinearRgbSource = input.gpuLinearRgbSource,
                metadata = captureMetadata.copy(profileGainTableMap = null, captureCfaMeter = captureCfaMeter),
                aspectRatio = aspectRatio,
                cropRegion = cropRegion,
                rotation = rotation,
                rawExposureCompensation = 0f,
                rawHighlightsAdjustment = 0f,
                rawShadowsAdjustment = 0f,
                rawBlackPointCorrection = rawBlackPointCorrection,
                rawWhitePointCorrection = rawWhitePointCorrection,
                applyLensShadingCorrection = applyLensShadingCorrection,
                rawDcpId = null,
                rawNoiseProfileId = rawNoiseProfileId,
                dcpRenderPlan = input.meteringRenderPlan,
                spectralFilmStock = null,
                spectralFilmPrint = null,
                rawRenderingEngine = RawRenderingEngine.Standard,
                rawToneMappingParameters = RawToneMappingParameters.DEFAULT.withProfileToneMapMode(
                    RawProfileToneMapMode.Default
                ).withAdaptiveExposureMode(RawAdaptiveExposureMode.OFF)
                    .withMonochrome(monochromeMode, monochromeFilter, monochromeToneStyle),
                rawBlackBorderCrop = rawBlackBorderCrop,
                rawDemosaicAlgorithm = if (monochromeMode) RawDemosaicAlgorithm.SABRE_RESOLVE else rawDemosaicAlgorithm,
                captureHdrNetMaxRatio = hdrNetMaxRatio,
                captureProfilePreparationRequested = true,
                captureExposureMode = exposureMode,
                captureAutoExposureEnabled = autoExposureEnabled,
                captureGoogleLtmDehazeOptions = googleLtmDehazeOptions,
                captureProfileStatsBounds = statsBounds,
                onCaptureProfilePrepared = { preparedResult = it },
            )
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to prepare RAW capture profile", e)
        }
        preparedResult
    }

    suspend fun processForHdrSources(
        context: Context,
        dngFilePath: String,
        aspectRatio: AspectRatio?,
        cropRegion: Rect?,
        rotation: Int,
        exposureBias: Float = 0f,
        rawExposureCompensation: Float = 0f,
        rawAutoExposure: Boolean = false,
        rawMeteringMode: MeteringMode? = null,
        capturedRawMeteringMode: MeteringMode? = null,
        rawHighlightsAdjustment: Float = 0f,
        rawShadowsAdjustment: Float = 0f,
        rawBlackPointCorrection: Float = 0f,
        rawWhitePointCorrection: Float = 0f,
        applyLensShadingCorrection: Boolean = true,
        rawBlackLevelMode: String? = null,
        rawCustomBlackLevel: Float? = null,
        rawWhiteLevelMode: String? = null,
        rawCustomWhiteLevel: Float? = null,
        sharpeningValue: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
        processLocalMgcSharpenTuningSnr: Float? = null,
        processLocalMgcSharpenAttenuationScale: Float? = null,
        denoiseValue: Float? = null,
        chromaDenoiseValue: Float? = null,
        rawDcpId: String? = null,
        rawCalibrationDcpId: String? = null,
        rawEmbeddedDngProfileId: String? = null,
        rawNoiseProfileId: String = RawNoiseProfileManager.DEFAULT_PROFILE_ID,
        rawHncsProfileId: String? = null,
        rawHncsRenderIntent: HncsRenderIntent = HncsRenderIntent.Standard,
        rawHncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
        dcpRenderPlan: DcpRenderPlan? = null,
        spectralFilmStock: String? = null,
        spectralFilmPrint: String? = null,
        spectralFilmTuning: SpectralFilmTuning = SpectralFilmTuning.DEFAULT,
        fotufilmDocument: FotufilmDocument? = null,
        rawRenderingEngine: RawRenderingEngine = RawRenderingEngine.Standard,
        rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
        rawCfaCorrectionMode: String? = null,
        rawBlackBorderCrop: RawBlackBorderCrop = RawBlackBorderCrop(),
        rawOutputScale: Float = 1f,
        rawOutputUpscaleMode: RawOutputUpscaleMode = RawOutputUpscaleMode.DEFAULT,
        rawDemosaicAlgorithm: RawDemosaicAlgorithm = RawDemosaicAlgorithm.DEFAULT,
        rawPhysicalOutputSize: Size? = null,
        includeHdrReference: Boolean,
        photonHdrRatio: Float? = null,
        photonSourceToShortGain: Float? = null,
        /** Persisted tuning SNRs of a merged capture ([RawMgcTuningSnr]). */
        mgcTuningSnr: RawMgcTuningSnr? = null,
        includeHdrSidecar: Boolean = false,
        forceRegeneratePhotonPgtm: Boolean = false,
        refreshLegacyExposure: Boolean = false,
        inlineLutBaselineLayer: LutRenderLayer? = null,
        inlineLutCreativeLayer: LutRenderLayer? = null,
        retainUngradedSdrGpuTexture: Boolean = false,
        onMetadata: ((RawMetadata) -> Unit)? = null
    ): RawHdrRenderResult? = withRawHdrRenderResult {
        val dngFile = File(dngFilePath)
        if (!dngFile.exists() || !dngFile.canRead()) {
            PLog.e(TAG, "DNG file not found or not readable: $dngFilePath")
            return@withRawHdrRenderResult null
        }

        try {
            processInternal(
                context = context,
                aspectRatio = aspectRatio,
                cropRegion = cropRegion,
                rotation = rotation,
                exposureBias = exposureBias,
                rawExposureCompensation = rawExposureCompensation,
                rawAutoExposure = rawAutoExposure,
                rawMeteringMode = rawMeteringMode,
                capturedRawMeteringMode = capturedRawMeteringMode,
                rawHighlightsAdjustment = rawHighlightsAdjustment,
                rawShadowsAdjustment = rawShadowsAdjustment,
                rawBlackPointCorrection = rawBlackPointCorrection,
                rawWhitePointCorrection = rawWhitePointCorrection,
                applyLensShadingCorrection = applyLensShadingCorrection,
                rawBlackLevelMode = rawBlackLevelMode,
                rawCustomBlackLevel = rawCustomBlackLevel,
                rawWhiteLevelMode = rawWhiteLevelMode,
                rawCustomWhiteLevel = rawCustomWhiteLevel,
                sharpeningValue = sharpeningValue,
                processLocalMgcSharpenTuningSnr = processLocalMgcSharpenTuningSnr,
                processLocalMgcSharpenAttenuationScale = processLocalMgcSharpenAttenuationScale,
                denoiseValue = denoiseValue,
                chromaDenoiseValue = chromaDenoiseValue,
                rawDcpId = rawDcpId,
                rawCalibrationDcpId = rawCalibrationDcpId,
                rawEmbeddedDngProfileId = rawEmbeddedDngProfileId,
                rawNoiseProfileId = rawNoiseProfileId,
                rawHncsProfileId = rawHncsProfileId,
                rawHncsRenderIntent = rawHncsRenderIntent,
                rawHncsFilmCurveMode = rawHncsFilmCurveMode,
                dcpRenderPlan = dcpRenderPlan,
                spectralFilmStock = spectralFilmStock,
                spectralFilmPrint = spectralFilmPrint,
                spectralFilmTuning = spectralFilmTuning,
                fotufilmDocument = fotufilmDocument,
                rawRenderingEngine = rawRenderingEngine,
                rawToneMappingParameters = rawToneMappingParameters,
                rawCfaCorrectionMode = rawCfaCorrectionMode,
                rawBlackBorderCrop = rawBlackBorderCrop,
                rawOutputScale = rawOutputScale,
                rawOutputUpscaleMode = rawOutputUpscaleMode,
                rawDemosaicAlgorithm = rawDemosaicAlgorithm,
                rawPhysicalOutputSize = rawPhysicalOutputSize,
                dngFile = dngFile,
                onMetadata = onMetadata,
                includeHdrReference = includeHdrReference,
                includeHdrSidecar = includeHdrSidecar,
                forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
                refreshLegacyExposure = refreshLegacyExposure,
                photonHdrRatio = photonHdrRatio,
                photonSourceToShortGain = photonSourceToShortGain,
                mgcTuningSnr = mgcTuningSnr,
                inlineLutBaselineLayer = inlineLutBaselineLayer,
                inlineLutCreativeLayer = inlineLutCreativeLayer,
                retainUngradedSdrGpuTexture = retainUngradedSdrGpuTexture,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to process RAW HDR sources: $dngFilePath", e)
            null
        }
    }

    /**
     * Renders the original CFA or LinearRaw buffer with the same prepared metadata/profile passed
     * to the DNG writer. This keeps the established DNG rendering contract while avoiding TIFF
     * decompression and the native pixel-buffer copy performed by [processDngNative].
     */
    suspend fun processDngBufferForHdrSources(
        context: Context,
        rawData: ByteBuffer?,
        width: Int,
        height: Int,
        rowStride: Int,
        samplesPerPixel: Int,
        gpuLinearRgbSource: GpuLinearRgbSource? = null,
        gpuDemosaicedRawSource: GpuDemosaicedRawSource? = null,
        metadata: RawMetadata,
        aspectRatio: AspectRatio?,
        cropRegion: Rect?,
        rotation: Int,
        exposureBias: Float = 0f,
        rawExposureCompensation: Float = 0f,
        rawAutoExposure: Boolean = false,
        rawMeteringMode: MeteringMode? = null,
        capturedRawMeteringMode: MeteringMode? = null,
        rawHighlightsAdjustment: Float = 0f,
        rawShadowsAdjustment: Float = 0f,
        rawBlackPointCorrection: Float = 0f,
        rawWhitePointCorrection: Float = 0f,
        applyLensShadingCorrection: Boolean = true,
        rawBlackLevelMode: String? = null,
        rawCustomBlackLevel: Float? = null,
        rawWhiteLevelMode: String? = null,
        rawCustomWhiteLevel: Float? = null,
        sharpeningValue: Float = RawSharpeningDefaults.DEFAULT_STRENGTH,
        denoiseValue: Float? = null,
        chromaDenoiseValue: Float? = null,
        rawDcpId: String? = null,
        rawCalibrationDcpId: String? = null,
        rawEmbeddedDngProfileId: String? = null,
        rawNoiseProfileId: String = RawNoiseProfileManager.DEFAULT_PROFILE_ID,
        rawHncsProfileId: String? = null,
        rawHncsRenderIntent: HncsRenderIntent = HncsRenderIntent.Standard,
        rawHncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
        dcpRenderPlan: DcpRenderPlan? = null,
        embeddedDngRenderPlan: DcpRenderPlan,
        spectralFilmStock: String? = null,
        spectralFilmPrint: String? = null,
        spectralFilmTuning: SpectralFilmTuning = SpectralFilmTuning.DEFAULT,
        fotufilmDocument: FotufilmDocument? = null,
        rawRenderingEngine: RawRenderingEngine = RawRenderingEngine.Standard,
        rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
        rawCfaCorrectionMode: String? = null,
        rawBlackBorderCrop: RawBlackBorderCrop = RawBlackBorderCrop(),
        rawOutputScale: Float = 1f,
        rawOutputUpscaleMode: RawOutputUpscaleMode = RawOutputUpscaleMode.DEFAULT,
        rawDemosaicAlgorithm: RawDemosaicAlgorithm = RawDemosaicAlgorithm.DEFAULT,
        rawPhysicalOutputSize: Size? = null,
        includeHdrReference: Boolean,
        photonHdrRatio: Float? = null,
        photonSourceToShortGain: Float? = null,
        /** Persisted tuning SNRs of a merged capture ([RawMgcTuningSnr]). */
        mgcTuningSnr: RawMgcTuningSnr? = null,
        includeHdrSidecar: Boolean = false,
        inlineLutBaselineLayer: LutRenderLayer? = null,
        inlineLutCreativeLayer: LutRenderLayer? = null,
        retainUngradedSdrGpuTexture: Boolean = false,
        onMetadata: ((RawMetadata) -> Unit)? = null,
    ): RawHdrRenderResult? = withRawHdrRenderResult {
        if ((rawData == null && gpuLinearRgbSource == null) ||
            samplesPerPixel !in setOf(1, 3, 4) || width <= 0 || height <= 0 || rowStride <= 0
        ) {
            PLog.e(
                TAG,
                "Invalid in-memory DNG source: ${width}x$height " +
                    "samplesPerPixel=$samplesPerPixel rowStride=$rowStride"
            )
            return@withRawHdrRenderResult null
        }
        val renderMetadata = applyDngMetadataOverrides(
            metadata = metadata,
            rawBlackLevelMode = rawBlackLevelMode,
            rawCustomBlackLevel = rawCustomBlackLevel,
            rawWhiteLevelMode = rawWhiteLevelMode,
            rawCustomWhiteLevel = rawCustomWhiteLevel,
            rawCfaCorrectionMode = rawCfaCorrectionMode,
        ).copy(
            colorCorrectionMatrix = embeddedDngRenderPlan.colorCorrectionMatrix.copyOf(),
            cameraWhite = embeddedDngRenderPlan.cameraWhite.copyOf(),
            exposureBias = exposureBias,
        )
        PLog.i(
            TAG,
            "RAW_DNG_BUFFER_BYPASS source=" +
                "${when {
                    gpuLinearRgbSource != null -> "GPU_STACK_TEXTURE"
                    samplesPerPixel == 1 -> "CPU_CFA16_BUFFER"
                    else -> "CPU_RGB16_BUFFER"
                }} " +
                "metadata=SHARED_DNG_PARAMS " +
                "size=${width}x$height samplesPerPixel=$samplesPerPixel rowStride=$rowStride " +
                "baselineExposure=${renderMetadata.baselineExposure} " +
                "defaultCrop=${renderMetadata.defaultCrop} " +
                "black=${renderMetadata.blackLevel.contentToString()} white=${renderMetadata.whiteLevel} " +
                "wb=${renderMetadata.whiteBalanceGains.contentToString()} " +
                "cameraWhite=${renderMetadata.cameraWhite.contentToString()} " +
                "whiteXY=${renderMetadata.whitePointXy?.contentToString()} " +
                "cct=${renderMetadata.colorTemperature} " +
                "ccm=${renderMetadata.colorCorrectionMatrix.contentToString()} " +
                "noise=${renderMetadata.channelNoiseProfile.contentToString()} " +
                "pgtm=${renderMetadata.profileGainTableMap?.let {
                    "${it.mapPointsH}x${it.mapPointsV}x${it.mapPointsN}:tag=${it.sourceTag}"
                } ?: "none"} profile=${embeddedDngRenderPlan.profileName}"
        )

        try {
            processInternal(
                context = context,
                rawData = rawData?.duplicate()?.order(ByteOrder.nativeOrder()),
                width = width,
                height = height,
                rowStride = rowStride,
                samplesPerPixel = samplesPerPixel,
                gpuLinearRgbSource = gpuLinearRgbSource,
                gpuDemosaicedRawSource = gpuDemosaicedRawSource,
                metadata = renderMetadata,
                aspectRatio = aspectRatio,
                cropRegion = cropRegion,
                rotation = rotation,
                exposureBias = exposureBias,
                rawExposureCompensation = rawExposureCompensation,
                rawAutoExposure = rawAutoExposure,
                rawMeteringMode = rawMeteringMode,
                capturedRawMeteringMode = capturedRawMeteringMode,
                rawHighlightsAdjustment = rawHighlightsAdjustment,
                rawShadowsAdjustment = rawShadowsAdjustment,
                rawBlackPointCorrection = rawBlackPointCorrection,
                rawWhitePointCorrection = rawWhitePointCorrection,
                applyLensShadingCorrection = applyLensShadingCorrection,
                rawBlackLevelMode = rawBlackLevelMode,
                rawCustomBlackLevel = rawCustomBlackLevel,
                rawWhiteLevelMode = rawWhiteLevelMode,
                rawCustomWhiteLevel = rawCustomWhiteLevel,
                sharpeningValue = sharpeningValue,
                denoiseValue = denoiseValue,
                chromaDenoiseValue = chromaDenoiseValue,
                rawDcpId = rawDcpId,
                rawCalibrationDcpId = rawCalibrationDcpId,
                rawNoiseProfileId = rawNoiseProfileId,
                rawHncsProfileId = rawHncsProfileId,
                rawHncsRenderIntent = rawHncsRenderIntent,
                rawHncsFilmCurveMode = rawHncsFilmCurveMode,
                dcpRenderPlan = dcpRenderPlan,
                spectralFilmStock = spectralFilmStock,
                spectralFilmPrint = spectralFilmPrint,
                spectralFilmTuning = spectralFilmTuning,
                fotufilmDocument = fotufilmDocument,
                rawRenderingEngine = rawRenderingEngine,
                rawToneMappingParameters = rawToneMappingParameters,
                rawCfaCorrectionMode = rawCfaCorrectionMode,
                rawBlackBorderCrop = rawBlackBorderCrop,
                rawOutputScale = rawOutputScale,
                rawOutputUpscaleMode = rawOutputUpscaleMode,
                rawDemosaicAlgorithm = rawDemosaicAlgorithm,
                rawPhysicalOutputSize = rawPhysicalOutputSize,
                includeHdrReference = includeHdrReference,
                includeHdrSidecar = includeHdrSidecar,
                sourceDngRenderPlan = embeddedDngRenderPlan,
                photonHdrRatio = photonHdrRatio,
                photonSourceToShortGain = photonSourceToShortGain,
                mgcTuningSnr = mgcTuningSnr,
                inlineLutBaselineLayer = inlineLutBaselineLayer,
                inlineLutCreativeLayer = inlineLutCreativeLayer,
                retainUngradedSdrGpuTexture = retainUngradedSdrGpuTexture,
                onMetadata = onMetadata,
                defaultCropIsAuthoritative = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to process in-memory DNG source", e)
            null
        }
    }

    private suspend fun withRawHdrRenderResult(block: suspend () -> RawHdrRenderResult?): RawHdrRenderResult? {
        var rendered: RawHdrRenderResult? = null
        try {
            return withContext(glDispatcher) { block().also { rendered = it } }
        } catch (cancellation: CancellationException) {
            // A cancelled dispatcher handoff can discard a result produced by the GL thread.
            rendered?.hdrSidecarTexture?.release()
            withContext(NonCancellable) {
                releaseGpuSdrTextureSource(rendered?.ungradedSdrGpuSource)
            }
            throw cancellation
        }
    }

    /**
     * 内部处理方法（共享的核心处理逻辑）
     */
    private suspend fun processInternal(
        context: Context,
        rawData: ByteBuffer? = null,
        width: Int = 0,
        height: Int = 0,
        rowStride: Int = 0,
        samplesPerPixel: Int = 1,
        gpuLinearRgbSource: GpuLinearRgbSource? = null,
        gpuDemosaicedRawSource: GpuDemosaicedRawSource? = null,
        metadata: RawMetadata? = null,
        aspectRatio: AspectRatio?,
        cropRegion: Rect?,
        rotation: Int,
        exposureBias: Float = 0f,
        rawExposureCompensation: Float = 0f,
        rawAutoExposure: Boolean = false,
        rawMeteringMode: MeteringMode? = null,
        capturedRawMeteringMode: MeteringMode? = null,
        rawHighlightsAdjustment: Float = 0f,
        rawShadowsAdjustment: Float = 0f,
        rawBlackPointCorrection: Float = 0f,
        rawWhitePointCorrection: Float = 0f,
        applyLensShadingCorrection: Boolean = true,
        rawBlackLevelMode: String? = null,
        rawCustomBlackLevel: Float? = null,
        rawWhiteLevelMode: String? = null,
        rawCustomWhiteLevel: Float? = null,
        sharpeningValue: Float = 0f,
        processLocalMgcSharpenTuningSnr: Float? = null,
        processLocalMgcSharpenAttenuationScale: Float? = null,
        denoiseValue: Float? = null,
        chromaDenoiseValue: Float? = null,
        rawDcpId: String? = null,
        rawCalibrationDcpId: String? = null,
        rawEmbeddedDngProfileId: String? = null,
        rawNoiseProfileId: String = RawNoiseProfileManager.DEFAULT_PROFILE_ID,
        rawHncsProfileId: String? = null,
        rawHncsRenderIntent: HncsRenderIntent = HncsRenderIntent.Standard,
        rawHncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
        dcpRenderPlan: DcpRenderPlan? = null,
        spectralFilmStock: String? = null,
        spectralFilmPrint: String? = null,
        spectralFilmTuning: SpectralFilmTuning = SpectralFilmTuning.DEFAULT,
        fotufilmDocument: FotufilmDocument? = null,
        rawRenderingEngine: RawRenderingEngine = RawRenderingEngine.Standard,
        rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
        forceRegeneratePhotonPgtm: Boolean = false,
        refreshLegacyExposure: Boolean = false,
        photonHdrRatio: Float? = null,
        photonSourceToShortGain: Float? = null,
        /** Persisted tuning SNRs of a merged capture ([RawMgcTuningSnr]). */
        mgcTuningSnr: RawMgcTuningSnr? = null,
        rawCfaCorrectionMode: String? = null,
        rawBlackBorderCrop: RawBlackBorderCrop = RawBlackBorderCrop(),
        rawOutputScale: Float = 1f,
        rawOutputUpscaleMode: RawOutputUpscaleMode = RawOutputUpscaleMode.DEFAULT,
        rawDemosaicAlgorithm: RawDemosaicAlgorithm = RawDemosaicAlgorithm.DEFAULT,
        rawPhysicalOutputSize: Size? = null,
        dngFile: File? = null,
        onMetadata: ((RawMetadata) -> Unit)? = null,
        includeHdrReference: Boolean = false,
        includeHdrSidecar: Boolean = false,
        captureHdrNetMaxRatio: Float = RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO,
        captureProfilePreparationRequested: Boolean = false,
        captureExposureMode: RawAdaptiveExposureMode = RawAdaptiveExposureMode.OFF,
        captureAutoExposureEnabled: Boolean = false,
        captureGoogleLtmDehazeOptions: RawGoogleLtmDehazeOptions = RawGoogleLtmDehazeOptions.DEFAULT,
        captureProfileStatsBounds: Rect? = null,
        onCaptureProfilePrepared: ((RawDngCaptureProfileResult?) -> Unit)? = null,
        sourceDngRenderPlan: DcpRenderPlan? = null,
        defaultCropIsAuthoritative: Boolean = false,
        inlineLutBaselineLayer: LutRenderLayer? = null,
        inlineLutCreativeLayer: LutRenderLayer? = null,
        retainUngradedSdrGpuTexture: Boolean = false,
    ): RawHdrRenderResult? = withContext(glDispatcher) {
        var actualRawData = rawData
        var actualWidth = width
        var actualHeight = height
        var actualRowStride = rowStride
        var actualSamplesPerPixel = samplesPerPixel.coerceAtLeast(1)
        val borrowedGpuSource = gpuLinearRgbSource?.takeIf { source ->
            val valid = source.textureId != 0 &&
                source.width == width && source.height == height &&
                source.samplesPerPixel in 3..4 &&
                source.storage == GpuLinearRgbStorage.RGBA16UI &&
                exportedStackTextureIds.contains(source.textureId)
            if (!valid) {
                PLog.w(
                    TAG,
                    "Ignoring invalid or stale stacked GPU source texture=${source.textureId} " +
                        "source=${source.width}x${source.height}x${source.samplesPerPixel} " +
                        "buffer=${width}x${height}x$samplesPerPixel",
                )
            }
            valid
        }
        val borrowedDemosaicSource = gpuDemosaicedRawSource?.takeIf { source ->
            val valid = source.textureId != 0 &&
                source.width == width && source.height == height &&
                samplesPerPixel == 1 &&
                exportedStackTextureIds.contains(source.textureId)
            if (!valid) {
                PLog.w(
                    TAG,
                    "Ignoring invalid or stale prepared demosaic texture=${source.textureId} " +
                        "source=${source.width}x${source.height} " +
                        "buffer=${width}x$height samplesPerPixel=$samplesPerPixel",
                )
            }
            valid
        }
        if (borrowedGpuSource != null) {
            actualSamplesPerPixel = borrowedGpuSource.samplesPerPixel
        }
        var actualMetadata = metadata
        var actualRotation = rotation
        var dngRawDataCleanup: DngRawData? = null
        var embeddedDngJpegPreview: Bitmap? = null
        var dngWarpRectilinear: FloatArray? = null
        var dngWarpRectilinearFlags: IntArray? = null
        var lumixColorCorrectionCoordinate: Int? = null
        val normalizedRequestedToneParams = rawToneMappingParameters.normalized()
        val isMonochromePipeline = normalizedRequestedToneParams.monochromeMode
        val monochromeFilter = normalizedRequestedToneParams.monochromeFilter
        val requestedColorEngine = if (isMonochromePipeline) RawRenderingEngine.Standard else rawRenderingEngine
        val effectiveRawDemosaicAlgorithm = if (isMonochromePipeline) {
            RawDemosaicAlgorithm.SABRE_RESOLVE
        } else {
            rawDemosaicAlgorithm
        }
        val effectiveDenoiseValue = if (isMonochromePipeline) 0f else denoiseValue
        val effectiveChromaDenoiseValue = if (isMonochromePipeline) 0f else chromaDenoiseValue
        val effectiveProfileId = if (isMonochromePipeline) {
            null
        } else {
            DcpManager.resolveEffectiveProfileId(
                selectedProfileId = rawDcpId,
                toneMappingParameters = normalizedRequestedToneParams,
            )
        }
        val hasDcpSelection = !isMonochromePipeline && (
            dcpRenderPlan != null ||
                effectiveProfileId != null ||
                rawCalibrationDcpId != null
            )
        val profileWorkingColorSpace = ColorSpace.ProPhoto
        val cameraColorMatchingEnabled = rawToneMappingParameters.colorMatchingEnabled(requestedColorEngine)
        val targetCamera = when {
            requestedColorEngine.isLumix -> EquivalentCameraTarget.LumixS9
            requestedColorEngine.isHncs -> EquivalentCameraTarget.HasselbladX2DII100C
            requestedColorEngine.isCanon -> EquivalentCameraTarget.CanonEOSR5
            requestedColorEngine.isLeica -> EquivalentCameraTarget.LeicaM9
            else -> null
        }
        var embeddedDngRenderPlan: DcpRenderPlan? = sourceDngRenderPlan
        var embeddedDngProfiles: List<DngEmbeddedProfileEntry> = emptyList()
        var selectedEmbeddedDngProfile: DngEmbeddedProfileEntry? = null
        val sourceProfileGainTableMap = metadata?.profileGainTableMap?.takeIf { it.isValid }

        if (dngFile != null) {
            if (requestedColorEngine.isLumix) {
                lumixColorCorrectionCoordinate = LumixColorTemperature.readAsShotCoordinate(dngFile)
            }
            val hasClassicTiffHeader = DngProfileGainTableMap.hasClassicTiffHeader(dngFile)
            embeddedDngProfiles = if (hasClassicTiffHeader) {
                DngEmbeddedProfile.readAllFrom(dngFile)
            } else {
                PLog.d(TAG, "Skipping DNG-only metadata for non-classic-TIFF RAW: ${dngFile.name}")
                emptyList()
            }
            selectedEmbeddedDngProfile = DngEmbeddedProfile.resolveSelection(
                embeddedDngProfiles,
                rawEmbeddedDngProfileId,
            )
            val dngRawData = processDngNative(
                dngFile.absolutePath,
                profileWorkingColorSpace.xr, profileWorkingColorSpace.yr,
                profileWorkingColorSpace.xg, profileWorkingColorSpace.yg,
                profileWorkingColorSpace.xb, profileWorkingColorSpace.yb,
                profileWorkingColorSpace.xw, profileWorkingColorSpace.yw,
                embeddedCalibrationOnly = requestedColorEngine.usesCameraInputDomain,
                colorCalibrationMode = RawColorCalibrationPolicy.mode.nativeCode,
            )
            if (dngRawData == null) {
                if (requestedColorEngine.usesCameraInputDomain) {
                    PLog.e(TAG, "Camera RGB engine RAW decode failed; color-converted fallback is disabled")
                    return@withContext null
                }
                return@withContext RawProcessor.processAndToBitmap(
                    dngFile,
                    aspectRatio,
                    // Platform DNG decoding already consumes DefaultCrop.
                    null,
                    rotation
                )?.let {
                    RawHdrRenderResult(
                        sdrBitmap = it,
                        hdrReferenceBitmap = null,
                    )
                }
            }
            dngRawDataCleanup = dngRawData
            PLog.i(
                TAG,
                "RAW_CROP_TRACE stage=DNG_READ raw=${dngRawData.width}x${dngRawData.height} " +
                    "activeArray=${dngRawData.activeArray?.contentToString()} " +
                    "defaultCrop=${dngRawData.defaultCrop?.contentToString()} " +
                    "warpCount=${dngRawData.warpRectilinear?.size?.div(DngWarpRectilinear.RECORD_SIZE) ?: 0} " +
                    "warpFlags=${dngRawData.warpRectilinearFlags?.contentToString()}"
            )
            embeddedDngJpegPreview = dngRawData.embeddedPreview
            dngWarpRectilinear = dngRawData.warpRectilinear
            dngWarpRectilinearFlags = dngRawData.warpRectilinearFlags
            actualRawData = dngRawData.rawData
            actualWidth = dngRawData.width
            actualHeight = dngRawData.height
            actualRowStride = dngRawData.rowStride
            actualSamplesPerPixel = dngRawData.samplesPerPixel.coerceAtLeast(1)
            val primarySourceProfile = embeddedDngProfiles
                .firstOrNull { it.id == DngEmbeddedProfile.PRIMARY_PROFILE_ID }?.profile
            val embeddedCalibration = primarySourceProfile?.let(RawCameraCalibration::fromProfile)
                ?: dngRawData.cameraCalibration
            // Keep the existing handling for FM-only files without an independent scene
            // white. In camera-domain engines that means bypass, not guessed interpolation.
            val sourceCalibration = embeddedCalibration?.takeUnless {
                it.isForwardOnly && !dngRawData.hasAsShotWhiteXy
            }
            val importedMetadata = convertDngRawDataToMetadata(dngRawData, exposureBias, actualMetadata)
            // The TIFF reader can expose embedded standard calibration even when LibRaw
            // does not promote that IFD for a proprietary RAW. Keep the prepass and the
            // engine on the same embedded source, never a LibRaw table matrix.
            val calibratedMetadata = if (sourceCalibration?.isForwardOnly == true) {
                // Do not inherit a previous camera/file's white point. FM cannot recover it
                // from AsShotNeutral; native exports AsShotWhiteXY when it is present.
                val whiteXy = dngRawData.whitePointXy.takeIf {
                    it.size == 2 && it.all { value -> value.isFinite() && value > 0f } && it.sum() < 1f
                }
                val source = primarySourceProfile ?: sourceCalibration.toDcpProfile()
                requireNotNull(DngSdkColorSpec.resolveSourceMetadata(source,
                    importedMetadata.copy(whitePointXy = whiteXy, colorTemperature = whiteXy?.let(DngSdkColorSpec::colorTemperatureForXy)),
                    profileWorkingColorSpace)) {
                    "ForwardMatrix calibration requires an independent scene white for dual-illuminant interpolation"
                }
            } else if (primarySourceProfile != null &&
                sourceCalibration != dngRawData.cameraCalibration
            ) {
                // The Kotlin TIFF reader can resolve a real profile that LibRaw did not
                // expose. Replace native's fixed fallback and its derived white together.
                DngSdkColorSpec.resolveSourceMetadata(primarySourceProfile, importedMetadata, profileWorkingColorSpace)
                    ?: importedMetadata
            } else importedMetadata
            actualMetadata = applyDngMetadataOverrides(
                metadata = calibratedMetadata.copy(
                    cameraCalibration = sourceCalibration,
                ),
                rawBlackLevelMode = rawBlackLevelMode,
                rawCustomBlackLevel = rawCustomBlackLevel,
                rawWhiteLevelMode = rawWhiteLevelMode,
                rawCustomWhiteLevel = rawCustomWhiteLevel,
                rawCfaCorrectionMode = rawCfaCorrectionMode
            ).copy(
                profileGainTableMap = null,
                // A persisted DNG is a new editing source. Spatial merge state is consumed only
                // by the pre-write default pass and must never leak into later slider edits.
                frameCount = 1,
                mgcDenoiseCorrelation = null,
                mgcDenoiseReadNoise = null,
                mgcDenoiseShotNoise = null,
                mgcSpatialStrengthMap = null,
                mgcDenoiseTuningSnr = null,
                mgcSharpenTuningSnr = processLocalMgcSharpenTuningSnr,
                mgcSharpenAttenuationScale =
                    processLocalMgcSharpenAttenuationScale,
            )
            actualRotation = if (dngRawData.rotation != 0) dngRawData.rotation else rotation
            embeddedDngRenderPlan = selectedEmbeddedDngProfile?.let { selectedProfile ->
                // Keep the pre-existing matrix fallback for an unresolved FM-only source.
                // In particular, a derived/fallback CCT must not silently activate its FM.
                val renderProfile = if (embeddedCalibration?.isForwardOnly == true &&
                    sourceCalibration == null && selectedProfile.profile?.colorMatrix1 == null &&
                    selectedProfile.profile?.colorMatrix2 == null
                ) selectedProfile.copy(profile = selectedProfile.profile?.copy(
                    forwardMatrix1 = null, forwardMatrix2 = null,
                )) else selectedProfile
                DngEmbeddedProfile.resolveRenderPlan(
                    entry = renderProfile,
                    metadata = actualMetadata,
                    workingColorSpace = profileWorkingColorSpace
                )
            }
        }

        // An explicit source-matrix selection must not silently use the target matrix
        // when an imported RAW has no source calibration.
        if ((requestedColorEngine.isLeica || requestedColorEngine.isCanon) &&
            cameraColorMatchingEnabled && actualMetadata != null
        ) {
            check(actualMetadata.cameraCalibration != null) {
                "$requestedColorEngine device color matrix requires source camera calibration"
            }
        }
        val engineWhitePointXy = if (targetCamera != null && actualMetadata != null &&
            (!cameraColorMatchingEnabled || actualMetadata.cameraCalibration == null)
        ) {
            // Original processing interprets the sensor as the target camera. The target
            // calibration supplies its white/CCT and a reversible shared-space bridge.
            val whiteXy = targetCamera.calibration.directCameraWhiteXy(context, actualMetadata)
            // Keep calibrated source metadata intact so toggling back to matching never
            // reuses the original-processing target white as the source illuminant.
            if (actualMetadata.cameraCalibration == null) {
                actualMetadata = actualMetadata.copy(
                    whitePointXy = whiteXy,
                    colorTemperature = DngSdkColorSpec.colorTemperatureForXy(whiteXy),
                )
            }
            PLog.i(TAG, "RAW_CAMERA_CALIBRATION engine=$requestedColorEngine " +
                "colorMatching=$cameraColorMatchingEnabled sourceCalibration=${actualMetadata.cameraCalibration != null} " +
                "input=wb-camera-rgb cctSource=target-color-matrix librawMatrixFallback=disabled")
            whiteXy
        } else actualMetadata?.whitePointXy
        val engineColorTemperature = engineWhitePointXy?.let(DngSdkColorSpec::colorTemperatureForXy)
        if (mgcTuningSnr != null) {
            actualMetadata = actualMetadata?.let { source ->
                val restored = source.copy(
                    mgcDenoiseTuningSnr = mgcTuningSnr.denoise ?: source.mgcDenoiseTuningSnr,
                    photonSensorSizeGroup = mgcTuningSnr.photonSensorSizeGroup ?: source.photonSensorSizeGroup,
                    photonImagingTuning = source.photonImagingTuning
                        ?: mgcTuningSnr.imagingTuningJson?.let { json ->
                            runCatching { RawTuningImagingCodec.parse(json) }
                                .onFailure { error -> PLog.w(TAG, "Invalid saved RAW imaging tuning", error) }
                                .getOrNull()
                        },
                )
                val usesFinishSnr = restored.resolvedPhotonImagingTuning.sharpen.v25Nodes != null
                restored.copy(
                    mgcSharpenTuningSnr = mgcTuningSnr.sharpen
                        ?.takeIf { mgcTuningSnr.sharpenUsesFinishSnr == usesFinishSnr }
                        ?: source.mgcSharpenTuningSnr,
                    mgcSharpenAttenuationScale =
                        source.mgcSharpenAttenuationScale ?: mgcTuningSnr.sharpenAttenuationScale,
                )
            }
            PLog.i(
                TAG,
                "MGC capture tuning restored sharpenSnr=${mgcTuningSnr.sharpen} " +
                    "denoiseSnr=${mgcTuningSnr.denoise} imagingSnapshot=${actualMetadata?.photonImagingTuning != null}",
            )
        }
        if (dngFile != null && actualSamplesPerPixel in 3..4 && actualMetadata != null) {
            MgcDenoiseStrengthStore.read(dngFile.parentFile, actualWidth, actualHeight)?.let { ctx ->
                val base = actualMetadata
                actualMetadata = base.copy(
                    mgcSpatialStrengthMap = base.mgcSpatialStrengthMap ?: ctx.strengthMap,
                    lensShadingMap = base.lensShadingMap ?: ctx.lensShadingMap,
                    lensShadingMapWidth = if (base.lensShadingMap != null) {
                        base.lensShadingMapWidth
                    } else ctx.lensShadingMapWidth,
                    lensShadingMapHeight = if (base.lensShadingMap != null) {
                        base.lensShadingMapHeight
                    } else ctx.lensShadingMapHeight,
                    lensShadingMapGrid = base.lensShadingMapGrid ?: ctx.lensShadingMapGrid,
                )
            }
        }
        // A selected denoise profile may override the embedded coefficients. Preserve the DNG's
        // own noise model for the V25 sharpening coordinate before applying that selection.
        val embeddedSharpenNoise = actualMetadata?.takeIf {
            dngFile != null && it.noiseProfileLayout == RawNoiseProfileLayout.DNG_RGB &&
                it.mgcSharpenTuningSnr == null && it.resolvedPhotonImagingTuning.sharpen.v25Nodes != null
        }?.let(MgcFullResolutionDenoise::resolveCanonicalBayerNoise)

        // A merged capture (marked by its group or tuning SNRs) stores the merge output noise
        // model in its DNG, already reduced by sum(w^2)/sum(w)^2 and built from the profile
        // selected at capture. A single-frame profile would overstate its variance by about
        // the effective frame count, so the selection applies to single-frame sources only.
        if (mgcTuningSnr?.isMergedCapture != true) {
            actualMetadata = actualMetadata?.withNoiseProfileSelection(
                ContentRepository.getInstance(context.applicationContext)
                    .rawNoiseProfileManager
                    .resolveSelection(rawNoiseProfileId),
            )
        }
        if (rawMeteringMode != null && actualMetadata != null) {
            actualMetadata = actualMetadata.copy(
                exposureMetering = actualMetadata.exposureMetering.withModeOverride(rawMeteringMode),
                captureCfaMeter = null,
            )
        } else if (dngFile != null && capturedRawMeteringMode != null && actualMetadata != null) {
            actualMetadata = actualMetadata.copy(
                exposureMetering = actualMetadata.exposureMetering.withModeOverride(capturedRawMeteringMode),
            )
        }
        // A source left without a usable noise model (no NoiseProfile and no evaluable selected
        // profile) takes the app's calibrated fallback profile at its own ISO.
        actualMetadata = actualMetadata?.withFallbackNoiseProfile(
            ContentRepository.getInstance(context.applicationContext)
                .rawNoiseProfileManager
                .fallbackProfile,
        )
        val captureProfilePass = captureProfilePreparationRequested
        val capturePhotonPgtmRequested = captureExposureMode.generatesProfileGainTableMap
        if (!captureProfilePass) {
            actualMetadata = actualMetadata?.withMgcRenderTuning(
                rawData = actualRawData,
                rowStride = actualRowStride,
                samplesPerPixel = actualSamplesPerPixel,
                embeddedSharpenNoise = embeddedSharpenNoise,
            )
        }

        if ((actualRawData == null && borrowedGpuSource == null) || actualMetadata == null) {
            PLog.e(TAG, "Missing source data or metadata")
            return@withContext null
        }
        onMetadata?.invoke(actualMetadata)

        if (!applyLensShadingCorrection) {
            if (hasValidLensShadingMap(actualMetadata)) {
                PLog.d(TAG, "RAW lens shading correction disabled by user preference")
            }
            actualMetadata = actualMetadata.copy(
                lensShadingMap = null,
                lensShadingMapWidth = 0,
                lensShadingMapHeight = 0,
                lensShadingMapGrid = null
            )
        }

        val requestedProfilePlanSource = when {
            dcpRenderPlan != null -> "provided"
            effectiveProfileId != null -> effectiveProfileId
            !hasDcpSelection && embeddedDngRenderPlan != null -> "embedded-dng"
            else -> null
        }
        val spektrafilmLut =
            if (requestedColorEngine == RawRenderingEngine.Spektrafilm &&
                spectralFilmStock != null && spectralFilmPrint != null
            ) {
                SpectralFilmProfile.loadCombinedLut(
                    context,
                    spectralFilmStock,
                    spectralFilmPrint,
                    spectralFilmTuning,
                    buildSpatialGraph = true,
                )
            } else {
                null
        }
        val fotufilmRequest = if (
            requestedColorEngine == RawRenderingEngine.Fotufilm && fotufilmDocument != null
        ) {
            FotufilmRenderRequest(context.applicationContext, fotufilmDocument)
        } else {
            null
        }
        val hncsRenderIntent = rawHncsRenderIntent
        val activeHncsCameraGains = if (requestedColorEngine.isHncs) {
            HncsCameraDomain.fromWhiteBalanceGains(actualMetadata.whiteBalanceGains)
        } else {
            null
        }
        val hncsRenderPlan = if (requestedColorEngine.isHncs) {
            val sourceCalibration = actualMetadata.cameraCalibration
            check(dngFile != null || sourceCalibration != null || !cameraColorMatchingEnabled) {
                "HNCS requires fixed source ColorMatrix calibration for camera capture"
            }
            HncsProfileManager(context.applicationContext).resolveLutRenderPlan(
                colorTemperature = engineColorTemperature,
                filmCurveMode = rawHncsFilmCurveMode,
            )
        } else null
        if (requestedColorEngine.isHncs && hncsRenderPlan == null) {
            PLog.e(
                TAG,
                "HNCS rendering rejected: branch=$requestedColorEngine " +
                    "profile=$rawHncsProfileId intent=${hncsRenderIntent.assetValue} " +
                    "cct=${actualMetadata.colorTemperature}"
            )
            return@withContext null
        }
        val colorEngine = when {
            requestedColorEngine == RawRenderingEngine.Spektrafilm && spektrafilmLut == null -> {
                PLog.w(TAG, "SpectralFilm LUT unavailable, falling back to Standard")
                RawRenderingEngine.Standard
            }

            requestedColorEngine == RawRenderingEngine.Fotufilm && fotufilmRequest == null -> {
                PLog.w(TAG, "Fotufilm document unavailable, falling back to Standard")
                RawRenderingEngine.Standard
            }

            else -> requestedColorEngine
        }
        val hdrReferenceSupported = isMonochromePipeline ||
            colorEngine.supportsHdrReference(normalizedRequestedToneParams)
        val normalizedToneMappingParameters = normalizedRequestedToneParams
        val photonHdrRequested = normalizedToneMappingParameters.usePhotonHdr
        val qualcommAdrcRequested = normalizedToneMappingParameters.useQualcommAdrc
        val googleLtmRequested = normalizedToneMappingParameters.useGoogleLtm
        val adaptiveExposureMode = normalizedToneMappingParameters.adaptiveExposureMode
        val googleLtmProfileMap = embeddedDngProfiles.firstOrNull {
            it.hasSceneLinearGoogleLtm && it.hasProfileGainTableMap
        }
            ?.profileGainTableMap ?: sourceProfileGainTableMap?.takeIf { dngFile == null && it.mapPointsN == 1 }
        val inMemoryToneMap = sourceProfileGainTableMap?.takeIf { dngFile == null && it.mapPointsN != 1 }
        val legacyPhotonProfileMap = embeddedDngProfiles.firstOrNull {
            it.isPhotonHdr && !it.isGoogleLtm && !it.isQualcommAdrc && it.hasProfileGainTableMap
        }?.profileGainTableMap
        val photonProfileGainTableMap = legacyPhotonProfileMap ?: inMemoryToneMap
        val qualcommAdrcProfileMap = embeddedDngProfiles.firstOrNull {
            it.isQualcommAdrc && it.hasProfileGainTableMap
        }?.profileGainTableMap ?: legacyPhotonProfileMap?.takeIf { photonHdrRatio == null } ?: inMemoryToneMap
        val hasReusablePhotonPgtm = photonProfileGainTableMap != null
        val hasReusableQualcommAdrcPgtm = qualcommAdrcProfileMap != null
        val useAdobeProfilePipeline = !isMonochromePipeline && colorEngine == RawRenderingEngine.Standard
        val isEmbeddedPhotonProfileOnly = selectedEmbeddedDngProfile?.isPhotonHdr == true &&
            rawEmbeddedDngProfileId != selectedEmbeddedDngProfile.id
        val embeddedProfileDecision = EmbeddedDngProfilePolicy.resolve(
            hasEmbeddedProfile = embeddedDngRenderPlan != null && !isEmbeddedPhotonProfileOnly,
            colorEngine = colorEngine,
            hasDcpSelection = hasDcpSelection,
        )
        val resolvedDcpRenderPlan = if (useAdobeProfilePipeline) {
            resolveRawDcpRenderPlan(
                context = context,
                providedDcpRenderPlan = dcpRenderPlan,
                rawDcpId = effectiveProfileId,
                rawCalibrationDcpId = rawCalibrationDcpId,
                metadata = actualMetadata,
                embeddedDngRenderPlan = embeddedDngRenderPlan
                    ?.takeIf { embeddedProfileDecision.applyEmbeddedProfile },
                embeddedCalibrationProfile = selectedEmbeddedDngProfile?.profile
                    ?.takeIf { !isEmbeddedPhotonProfileOnly && it.hasCameraCalibration },
            )
        } else {
            null
        }
        val activeProfilePgtm = if (useAdobeProfilePipeline) {
            resolvedDcpRenderPlan?.profileGainTableMap?.takeIf { it.isValid }
        } else {
            null
        }
        val droAllowed = activeProfilePgtm == null
        val meteringOverrideActive = rawMeteringMode != null
        // Dynamic Range Optimization (DRO) runs as an independent engine-agnostic local gain
        // stage whenever no Standard Profile PGTM owns the local tone mapping slot.
        val regeneratePhotonPgtm = droAllowed && photonHdrRequested &&
            (forceRegeneratePhotonPgtm || meteringOverrideActive || !hasReusablePhotonPgtm)
        val regenerateQualcommAdrcPgtm = droAllowed && qualcommAdrcRequested &&
            (forceRegeneratePhotonPgtm || meteringOverrideActive || !hasReusableQualcommAdrcPgtm)
        val regenerateGoogleLtmPgtm = droAllowed && googleLtmRequested &&
            (forceRegeneratePhotonPgtm || meteringOverrideActive || googleLtmProfileMap == null)
        val autoExposureActive = !captureProfilePass &&
            rawAutoExposure &&
            adaptiveExposureMode == RawAdaptiveExposureMode.OFF &&
            droAllowed
        val persistedAutoExposureLongGain = if (autoExposureActive && !meteringOverrideActive) {
            val ratio = photonHdrRatio?.takeIf { it.isFinite() && it >= 1f }
            val shortGain = photonSourceToShortGain?.takeIf { it.isFinite() && it > 0f }
            val canMeterForRefresh = actualMetadata.iso > 0 && actualMetadata.shutterSpeed > 0L &&
                actualMetadata.aperture.isFinite() && actualMetadata.aperture > 0f &&
                actualMetadata.exposureCompensation.isFinite()
            val refreshSource = refreshLegacyExposure && canMeterForRefresh &&
                DngBaselineExposure.sanitize(actualMetadata.baselineExposure) != 0f
            if (shortGain != null && ratio != null && !refreshSource) {
                (shortGain * ratio).takeIf { it.isFinite() && it > 0f }
            } else {
                null
            }
        } else {
            null
        }
        val needsLiveMlAutoExposure = autoExposureActive &&
            persistedAutoExposureLongGain == null &&
            actualMetadata.iso > 0 && actualMetadata.shutterSpeed > 0L &&
            actualMetadata.aperture.isFinite() && actualMetadata.aperture > 0f &&
            actualMetadata.exposureCompensation.isFinite()
        val photonPgtmRegenerationTrigger = when {
            !droAllowed -> "profile-pgtm-active"
            !photonHdrRequested -> "disabled"
            !regeneratePhotonPgtm -> "reuse-captured-dro"
            forceRegeneratePhotonPgtm -> "explicit-force"
            else -> "missing-dro-gain"
        }
        val rawBlackBorderDefaultCrop = RawDefaultCropOverride.resolveRawBlackBorderDefaultCrop(
            width = actualWidth,
            height = actualHeight,
            rawBlackBorderCrop = rawBlackBorderCrop,
            metadataDefaultCrop = actualMetadata.defaultCrop
        )
        val effectiveDefaultCrop = rawBlackBorderDefaultCrop ?: actualMetadata.defaultCrop
        val renderCropRegion = if (
            (dngFile != null || defaultCropIsAuthoritative) && effectiveDefaultCrop != null
        ) {
            if (cropRegion != null) {
                PLog.d(TAG, "DNG DefaultCrop is authoritative; ignoring legacy Camera2 crop=$cropRegion")
            }
            null
        } else {
            cropRegion
        }
        val outputSourceBounds = calculateOutputSourceBounds(
            width = actualWidth,
            height = actualHeight,
            aspectRatio = aspectRatio,
            cropRegion = renderCropRegion,
            metadataDefaultCrop = effectiveDefaultCrop
        )
        PLog.i(
            TAG,
            "RAW_CROP_TRACE stage=RENDER_BOUNDS raw=${actualWidth}x$actualHeight " +
                "metadataDefaultCrop=${actualMetadata.defaultCrop} " +
                "blackBorderOverride=$rawBlackBorderDefaultCrop effectiveDefaultCrop=$effectiveDefaultCrop " +
                "legacyCrop=$cropRegion appliedLegacyCrop=$renderCropRegion " +
                "aspectRatio=$aspectRatio rotation=$actualRotation outputSourceBounds=$outputSourceBounds"
        )
        val physicalOutputBounds = rawPhysicalOutputSize?.let { size ->
            calculateOutputSourceBounds(
                width = size.width,
                height = size.height,
                aspectRatio = aspectRatio,
                cropRegion = null,
                metadataDefaultCrop = Rect(0, 0, size.width, size.height),
            )
        }
        val outputGeometry = RawOutputGeometry(
            RawTileRect(outputSourceBounds.left, outputSourceBounds.top,
                outputSourceBounds.right, outputSourceBounds.bottom),
            actualRotation, rawOutputScale,
            referenceWidth = physicalOutputBounds?.width() ?: outputSourceBounds.width(),
            referenceHeight = physicalOutputBounds?.height() ?: outputSourceBounds.height(),
            upscaleMode = rawOutputUpscaleMode,
            superResolutionTuning = actualMetadata.resolvedPhotonImagingTuning.superResolution,
        )
        PLog.i(
            TAG,
            "RAW_OUTPUT_RESAMPLING source=${outputSourceBounds.width()}x${outputSourceBounds.height()} " +
                "physicalSize=$rawPhysicalOutputSize scale=$rawOutputScale " +
                "output=${outputGeometry.width}x${outputGeometry.height} " +
                "lanczos=${outputGeometry.resample && !outputGeometry.raisrUpsample} " +
                "lanczosSharpen=${outputGeometry.lanczosSharpenStrength} " +
                "upscale=${rawOutputUpscaleMode.name} raisr=${outputGeometry.raisrUpsample}",
        )
        val rawOutputBounds = outputSourceBounds.toOutputBounds(actualRotation)
        val applicableDngWarpRectilinear = filterApplicableWarpRectilinear(
            warps = dngWarpRectilinear,
            flags = dngWarpRectilinearFlags,
            width = actualWidth,
            height = actualHeight,
            outputSourceBounds = outputSourceBounds,
        )
        // Photon has historically processed the whole sensor before the final crop, so a small
        // output crop does not make a 100 MP input cheap. Trigger on either effective output or
        // source processing footprint.
        val highResolutionOutput =
            RawTilePlanner.shouldTile(outputSourceBounds.width(), outputSourceBounds.height()) ||
                RawTilePlanner.shouldTile(actualWidth, actualHeight) ||
                (rawPhysicalOutputSize != null &&
                    RawTilePlanner.shouldTile(outputGeometry.width, outputGeometry.height))
        val hasActiveWarp = applicableDngWarpRectilinear?.isNotEmpty() == true
        val captureNeedsContinuousDemosaic = captureProfilePass && (
            capturePhotonPgtmRequested ||
                (captureAutoExposureEnabled && actualMetadata.captureCfaMeter == null)
        )
        val tileBlockingReason = when {
            !highResolutionOutput -> null
            actualSamplesPerPixel !in setOf(1, 3, 4) ->
                "unsupported samplesPerPixel=$actualSamplesPerPixel"
            borrowedGpuSource != null -> "GPU-resident stacked source"
            borrowedDemosaicSource != null -> "GPU-resident prepared demosaic"
            regeneratePhotonPgtm ->
                "HDRNet PGTM regeneration requires continuous linear RGB"
            regenerateQualcommAdrcPgtm ->
                "Qualcomm ADRC PGTM regeneration requires continuous linear RGB"
            regenerateGoogleLtmPgtm ->
                "Google LTM PGTM regeneration requires continuous linear RGB"
            needsLiveMlAutoExposure ->
                "ML auto-exposure requires continuous linear RGB"
            hasActiveWarp && !(captureProfilePreparationRequested && !captureNeedsContinuousDemosaic) ->
                "DNG WarpRectilinear requires a displacement-aware render source region"
            colorEngine == RawRenderingEngine.DarktableFilmic ->
                "Darktable Filmic wavelet reconstruction requires scale-by-scale tiling"
            captureNeedsContinuousDemosaic -> "capture adaptive exposure"
            else -> null
        }
        val rawRenderTiles = if (highResolutionOutput && tileBlockingReason == null) {
            // Keep restored output tiles bounded even when digital zoom exceeds the 2x
            // output-scale setting. Source support and sample positions stay on the native grid.
            val restoredOutputScale = if (rawPhysicalOutputSize != null) {
                val rotatedBounds = outputSourceBounds.toOutputBounds(actualRotation)
                maxOf(
                    1f,
                    outputGeometry.width.toFloat() / rotatedBounds.width(),
                    outputGeometry.height.toFloat() / rotatedBounds.height(),
                )
            } else {
                1f
            }
            // Fotufilm's spatial stages (halation above all) reach `spatialSupport` frame pixels;
            // every tile core needs that apron. The core shrinks by the extra apron so a tile's
            // working area, and with it the tile's GPU footprint, stays within the usual bound.
            val fotufilmSupport = fotufilmRequest?.takeIf { colorEngine.isFotufilm }?.let { request ->
                FotufilmRuntime.buildFrame(
                    request.context, request.document, actualWidth, actualHeight,
                    measureFlareOnDevice = false,
                    bindsFilmGrain = false,
                ).frame.spatialSupport
            } ?: 0
            val spektrafilmSupport = spektrafilmLut?.let { lut ->
                if (lut.graph != null) {
                    SpektrafilmGraphToneStage.support(lut, actualWidth, actualHeight)
                } else {
                    SpektrafilmScannerPass.support(lut.tuning)
                }
            } ?: 0
            val tileSupport = maxOf(RAW_TILE_SUPPORT_PX + spektrafilmSupport, fotufilmSupport)
            val tileCoreEdge = maxOf(
                RAW_TILE_MAX_CORE_EDGE_PX - 2 * (tileSupport - RAW_TILE_SUPPORT_PX),
                RAW_TILE_MIN_FOTUFILM_CORE_EDGE_PX,
            )
            RawTilePlanner.plan(
                sourceWidth = actualWidth,
                sourceHeight = actualHeight,
                outputSourceBounds = RawTileRect(
                    outputSourceBounds.left,
                    outputSourceBounds.top,
                    outputSourceBounds.right,
                    outputSourceBounds.bottom,
                ),
                rotation = actualRotation,
                coreEdgePx = (tileCoreEdge / restoredOutputScale).toInt(),
                supportPx = tileSupport + outputGeometry.resampleSupport,
                cfaPeriod = RawCfaCorrection.repeatPatternDim(actualMetadata.cfaPattern)[0],
                processingPeriod = if (usesGuidedToneUpsample(outputGeometry, colorEngine, spektrafilmLut)) {
                    outputGeometry.mgcFinishResolution.processingPeriod
                } else 1,
            )
        } else {
            emptyList()
        }
        val renderHdrSidecar = includeHdrSidecar &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            rawRenderTiles.isEmpty() && !outputGeometry.raisrUpsample
        val renderHdrReference = hdrReferenceSupported && (includeHdrReference || renderHdrSidecar)
        if (highResolutionOutput && borrowedGpuSource != null) {
            PLog.i(
                TAG,
                "RAW render path=GPU_FULL_FRAME source=STACKED_TEXTURE " +
                    "size=${outputSourceBounds.width()}x${outputSourceBounds.height()} " +
                    "tiledCpuUpload=false",
            )
        } else if (highResolutionOutput && tileBlockingReason != null) {
            if (tileBlockingReason == "capture scene exposure") {
                PLog.i(
                    TAG,
                    "RAW capture scene exposure path=FULL_FRAME " +
                        "source=${actualWidth}x$actualHeight " +
                        "output=${outputSourceBounds.width()}x${outputSourceBounds.height()}",
                )
            } else {
                PLog.w(
                    TAG,
                    "RAW tiled rendering unavailable for this pipeline: $tileBlockingReason; " +
                        "size=${outputSourceBounds.width()}x${outputSourceBounds.height()}",
                )
            }
        }
        val tiledRawData = rawRenderTiles.takeIf { it.isNotEmpty() }?.let {
            requireNotNull(actualRawData).duplicate().order(ByteOrder.nativeOrder())
        }
        try {
            if (!isInitialized && !initializeOnGlThread()) {
                PLog.e(TAG, "Failed to initialize processor")
                return@withContext null
            }
            DngCaptureDiagnostics.recordCurrentGl()
            if (rawRenderTiles.isNotEmpty()) {
                // A singleton renderer may still own size-cached intermediates from the previous
                // image. They are not part of this tile pool and must not overlap the bounded RAW
                // uploads used by PGTM sampling and final rendering.
                releaseTiledRenderFramebuffers()
            }
            if (rawRenderTiles.isEmpty() &&
                (actualWidth > maxTextureSize || actualHeight > maxTextureSize)
            ) {
                PLog.e(
                    TAG,
                    "Input ${actualWidth}x$actualHeight exceeds GL_MAX_TEXTURE_SIZE=$maxTextureSize",
                )
                return@withContext null
            }
            var userAdjustmentNoiseTransfer: DemosaicNoiseTransfer? = null
            val userAdjustmentDenoiseEnabled =
                (denoiseValue ?: 0f) > 0f || (chromaDenoiseValue ?: 0f) > 0f
            if (rawRenderTiles.isEmpty()) {
                when {
                    !captureProfilePreparationRequested || captureNeedsContinuousDemosaic ->
                        setupFullResFramebuffer(actualWidth, actualHeight)
                }
            }
            if (rawRenderTiles.isNotEmpty()) {
                PLog.i(
                    TAG,
                    "RAW full upload deferred to bounded tiles: source=${actualWidth}x$actualHeight " +
                        "tiles=${rawRenderTiles.size} photonPgtm=$photonHdrRequested " +
                        "capturePgtm=$capturePhotonPgtmRequested",
                )
            } else if (borrowedGpuSource != null) {
                if (rawTextureId != 0 && rawTextureId != borrowedGpuSource.textureId) {
                    GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
                }
                rawTextureId = borrowedGpuSource.textureId
                PLog.d(
                    TAG,
                    "Using GPU-resident LinearRaw input: ${actualWidth}x${actualHeight} " +
                        "samplesPerPixel=$actualSamplesPerPixel texture=$rawTextureId",
                )
            } else if (borrowedDemosaicSource != null) {
                // The capture-profile pass already consumed this exact CFA buffer and produced
                // the full-resolution camera-RGB texture. The ordinary render has no remaining
                // RAW-domain work, so uploading the Bayer buffer a second time is unnecessary.
                PLog.d(
                    TAG,
                    "Skipping duplicate CFA upload for prepared demosaic: " +
                        "${actualWidth}x${actualHeight} texture=${borrowedDemosaicSource.textureId}",
                )
            } else if (actualSamplesPerPixel in 3..4) {
                uploadLinearRawRgbTextureFromBuffer(
                    requireNotNull(actualRawData),
                    actualWidth,
                    actualHeight,
                    actualRowStride,
                    actualSamplesPerPixel,
                )
            } else {
                uploadRawTextureFromBuffer(
                    requireNotNull(actualRawData),
                    actualWidth,
                    actualHeight,
                    actualRowStride,
                )
            }
            borrowedDemosaicSource?.let(::adoptPreparedDemosaicSource)
            // Ordinary rendering is GPU-resident from this point onward. Tiled rendering keeps
            // the native decoder buffer alive and re-uploads one CFA-aligned source region.
            if (rawRenderTiles.isEmpty()) {
                actualRawData = null
            }

        val activeDcpRenderPlan = resolvedDcpRenderPlan
        var activeGainMap = when {
            activeProfilePgtm != null -> RawActiveGainMap(
                owner = RawGainStageOwner.PROFILE_PGTM,
                map = activeProfilePgtm,
                replayedPhotonProfile = embeddedProfileDecision.applyEmbeddedProfile &&
                    selectedEmbeddedDngProfile?.isPhotonHdr == true,
            )
            regeneratePhotonPgtm || regenerateQualcommAdrcPgtm || regenerateGoogleLtmPgtm ->
                RawActiveGainMap.NONE
            googleLtmRequested && googleLtmProfileMap != null -> RawActiveGainMap(
                owner = RawGainStageOwner.DRO_LOCAL_TONE,
                map = googleLtmProfileMap,
            )
            qualcommAdrcRequested && qualcommAdrcProfileMap != null -> RawActiveGainMap(
                owner = RawGainStageOwner.DRO_LOCAL_TONE,
                map = qualcommAdrcProfileMap,
            )
            photonHdrRequested && photonProfileGainTableMap != null -> RawActiveGainMap(
                owner = RawGainStageOwner.DRO_LOCAL_TONE,
                map = photonProfileGainTableMap,
            )
            else -> RawActiveGainMap.NONE
        }
        val usesSelectedPhotonPgtm = activeGainMap.isProfilePgtm && activeGainMap.replayedPhotonProfile
        PLog.i(TAG, "RAW_DRO owner=${activeGainMap.owner} " +
            "requested=$adaptiveExposureMode " +
            "profilePgtm=${activeProfilePgtm != null} " +
            "regenerateGoogleLtm=$regenerateGoogleLtmPgtm " +
            "regenerateHdrNet=$regeneratePhotonPgtm regenerateQualcomm=$regenerateQualcommAdrcPgtm " +
            "trigger=$photonPgtmRegenerationTrigger")
        if (embeddedDngProfiles.isNotEmpty() || sourceProfileGainTableMap != null) {
            PLog.i(
                TAG,
                "DNG embedded profile: " +
                    "action=${if (embeddedProfileDecision.applyEmbeddedProfile) "apply" else "disable"} " +
                    "selected=${selectedEmbeddedDngProfile?.profileName ?: "none"} " +
                    "engine=$colorEngine explicitProfile=$hasDcpSelection dro=$adaptiveExposureMode " +
                    "gainOwner=${activeGainMap.owner}"
            )
        }
        actualMetadata = actualMetadata.copy(
            profileGainTableMap = activeGainMap.map
        )
        val profilePlanSource = when {
            activeDcpRenderPlan == null -> null
            dcpRenderPlan != null -> "provided"
            effectiveProfileId != null -> effectiveProfileId
            !hasDcpSelection && embeddedProfileDecision.applyEmbeddedProfile -> "embedded-dng"
            else -> null
        }
        if (!useAdobeProfilePipeline && requestedProfilePlanSource != null) {
            PLog.d(
                TAG,
                "RAW profile not resolved for non-Standard colorEngine=$colorEngine: " +
                    "source=$requestedProfilePlanSource"
            )
        }
        var hasProfileGainTableMap = activeGainMap.isActive
        val hasDngBaselineExposure = shouldApplyLinearDngBaselineExposure(actualMetadata)
        // Match dng_render: PGTM is evaluated first with TotalBaselineExposure folded into its
        // MapInputWeights coordinate, then every engine consumes BaselineExposure in its own
        // exposure preparation immediately after PGTM.
        val applyLinearDngBaselineExposure = false
        val applyProfileDngBaselineExposure = hasDngBaselineExposure
        val applyDcpBaselineExposureOffset =
            shouldApplyDcpBaselineExposureOffset(activeDcpRenderPlan)
        val useProfileExposureRamp = useAdobeProfilePipeline
        val supportProfileOverrange =
            useAdobeProfilePipeline &&
                activeDcpRenderPlan?.supportsOverrange == true
        val hueSatMapSupportsOverrange = useAdobeProfilePipeline &&
            activeDcpRenderPlan?.supportsOverrange == true
        val clampProfileRgb = useAdobeProfilePipeline
        val engineWorkingColorSpace = if (isMonochromePipeline) ColorSpace.SRGB else colorEngine.workingColorSpace
        val linearCameraWhite = resolveLinearCameraWhite(
            metadata = actualMetadata,
            dcpRenderPlan = activeDcpRenderPlan,
        )
        val monochromeCamToSrgb = if (isMonochromePipeline) {
            MonochromeOpticalFilter.buildWhiteBalancedCameraToSrgbMatrix(
                cameraToProPhoto = resolveLinearColorCorrectionMatrix(
                    metadata = actualMetadata,
                    dcpRenderPlan = activeDcpRenderPlan,
                ),
                cameraWhite = linearCameraWhite,
            )
        } else {
            null
        }
        val directCameraInput = !isMonochromePipeline && targetCamera != null &&
            (!cameraColorMatchingEnabled || actualMetadata.cameraCalibration == null)
        val sourceColorCorrectionMatrix = if (isMonochromePipeline) {
            MonochromeOpticalFilter.buildWhiteBalanceMatrix(linearCameraWhite)
        } else if (directCameraInput) {
            EquivalentCameraCalibration.whiteBalanceTransform(actualMetadata)
        } else if ((colorEngine.usesCameraInputDomain) &&
            actualMetadata.cameraCalibration != null
        ) {
            EquivalentCameraCalibration.sourceToProPhoto(actualMetadata)
        } else {
            resolveLinearColorCorrectionMatrix(
                metadata = actualMetadata,
                dcpRenderPlan = activeDcpRenderPlan,
            )
        }
        val targetCameraColorTransform = if (isMonochromePipeline) {
            null
        } else {
            targetCamera?.calibration?.colorTransform(
                context, requireNotNull(engineWhitePointXy) {
                    "Equivalent camera rendering requires the source white point"
                },
            )
        }
        // Every shared consumer (HDRNet, PGTM, tiled and continuous rendering)
        // requires actual linear ProPhoto (or equal-channel linear luminance in Monochrome).
        val linearColorCorrectionMatrix = if (directCameraInput) {
            requireNotNull(targetCameraColorTransform).sensorToProPhoto(
                sourceColorCorrectionMatrix,
            )
        } else sourceColorCorrectionMatrix
        // The shared prepass has already applied source calibration and white balance.
        // Map ProPhoto straight to target WB RGB using its ColorMatrix at the scene white.
        // This replaces source-matrix recovery and both inverse-DCP LUT lookups.
        val cameraInputTransform = if (isMonochromePipeline) {
            identityMatrix3x3()
        } else {
            targetCameraColorTransform?.proPhotoToWhiteBalancedCamera
                ?: computeWorkingToOutputTransform(profileWorkingColorSpace, engineWorkingColorSpace)
        }
        val profileToEngineTransform = cameraInputTransform
        if (directCameraInput) {
            PLog.i(TAG, "RAW_CAMERA_WORKING_SPACE engine=$colorEngine input=direct-camera-rgb " +
                "bridge=target-color-matrix sharedSpace=ProPhoto engineInput=wb-camera-rgb " +
                "sensorToProfile=${linearColorCorrectionMatrix.contentToString()} " +
                "profileToCamera=${cameraInputTransform.contentToString()} " +
                "equivalent=disabled librawMatrixFallback=disabled")
        }
        val lumixRenderPlan = if (colorEngine.isLumix) {
            check(profileWorkingColorSpace == ColorSpace.ProPhoto)
            val sourceCalibration = actualMetadata.cameraCalibration
            check(dngFile != null || sourceCalibration != null || !cameraColorMatchingEnabled) {
                "Lumix requires fixed source ColorMatrix calibration for camera capture"
            }
            LumixProfile.createRenderPlan(
                context, normalizedToneMappingParameters.lumixPhotoStyle, engineColorTemperature,
                iso = actualMetadata.iso,
                colorCorrectionCoordinate = lumixColorCorrectionCoordinate,
            )
        } else null
        val oppoFrame = if (colorEngine == RawRenderingEngine.OppoMaster) OppoMasterFrame() else null
        val leicaRenderPlan = if (colorEngine.isLeica) {
            LeicaProfile.createRenderPlan(context).also {
                PLog.i(TAG, "Leica M9 DSP: input=wb-camera-rgb output=linear-sRGB " +
                    "calibration=${if (directCameraInput) "M9" else "capture-device"} " +
                    "curve=${it.curveIndex} " +
                    "matrix=2 branch=R>=G contrast=2 saturation=2 localMapping=shared-PGTM " +
                    "photonHdr=${normalizedToneMappingParameters.usePhotonHdr}")
            }
        } else null
        val canonRenderPlan = if (colorEngine.isCanon) {
            check(profileWorkingColorSpace == ColorSpace.ProPhoto)
            CanonProfile.createRenderPlan(context, normalizedToneMappingParameters.canonPictureStyle)
        } else null
        if (colorEngine.isCanon) {
            PLog.i(TAG, "Canon EOS R5 rendering: style=${normalizedToneMappingParameters.canonPictureStyle} " +
                "calibration=${if (directCameraInput) "EOS-R5" else "capture-device"} " +
                "input=wb-camera-rgb profileToCamera=${cameraInputTransform.contentToString()} " +
                "target=${targetCamera?.assetPath} position=after-public-pgtm " +
                "kernel=0x1f5b20 nativeOutput=YUV referenceISO=100 " +
                "photonHdr=${normalizedToneMappingParameters.usePhotonHdr}")
        }
        if (colorEngine.isLumix) {
            PLog.i(TAG, "Lumix S9 equivalent Camera RGB pipeline: style=${normalizedToneMappingParameters.lumixPhotoStyle} " +
                "sourceWhite=${actualMetadata.whitePointXy?.contentToString()} " +
                "engineWhite=${engineWhitePointXy?.contentToString()} " +
                "profileSpace=$profileWorkingColorSpace profileToCamera=${cameraInputTransform.contentToString()} " +
                "calibration=ColorMatrix target=${targetCamera?.assetPath} " +
                "colorMatching=$cameraColorMatchingEnabled inputMode=${if (directCameraInput) "original" else "matched"} " +
                "photoStyleCoordinateSource=${if (lumixColorCorrectionCoordinate != null) "rw2-0x011c" else "kelvin-polyline"} " +
                "photoStyleCoordinate=${lumixRenderPlan?.colorCorrectionCoordinate} " +
                "photoStyleHighWeight=${lumixRenderPlan?.highWeight} " +
                "lutInput=shaped-camera-rgb output=display-code-values decoded-for-linear-output-pass")
        }
        // Headroom clipping uses the source sensor's actual gains and source CCM.
        // Target RGB is already white balanced after the profile-to-camera matrix.
        val hncsCameraDomainGains = if (isMonochromePipeline) null else activeHncsCameraGains
        if (colorEngine.isHncs) {
            PLog.i(
                TAG,
                "HNCS pipeline: branch=X2DII100C_equivalent_CbYCrY_LUT " +
                    "profile=${hncsRenderPlan?.profileId} intent=${hncsRenderPlan?.renderIntent} " +
                    "cct=${hncsRenderPlan?.colorTemperature} " +
                    "input=${if (dngFile != null) "DNG_FILE" else "MEMORY"} " +
                    "whiteXY=${actualMetadata.whitePointXy?.contentToString()} " +
                    "wb=${actualMetadata.whiteBalanceGains.contentToString()} " +
                    "baselineEv=${actualMetadata.baselineExposure} " +
                    "filmCurve=${rawHncsFilmCurveMode.persistedValue} " +
                    "source=${hncsRenderPlan?.sourceFile} " +
                    "profileSpace=$profileWorkingColorSpace " +
                    "calibration=ColorMatrix target=${targetCamera?.assetPath} " +
                    "colorMatching=$cameraColorMatchingEnabled inputMode=${if (directCameraInput) "original" else "matched"} " +
                    "gammaFilter=${hncsRenderPlan?.gamma?.filterEnabled}"
            )
        }
        logRawDcpPipeline(
            metadata = actualMetadata,
            profilePlanSource = profilePlanSource,
            requestedColorEngine = requestedColorEngine,
            colorEngine = colorEngine,
            dcpRenderPlan = activeDcpRenderPlan,
            profileWorkingColorSpace = profileWorkingColorSpace,
            engineWorkingColorSpace = engineWorkingColorSpace,
            profileToEngineTransform = profileToEngineTransform,
            useAdobeProfilePipeline = useAdobeProfilePipeline,
            useProfileExposureRamp = useProfileExposureRamp,
            applyDcpBaselineExposureOffset = applyDcpBaselineExposureOffset,
            hueSatMapSupportsOverrange = hueSatMapSupportsOverrange,
        )
        PLog.d(
            TAG,
            "Processing RAW image: ${actualWidth}x${actualHeight}, " +
                "colorEngine=$colorEngine profileSpace=$profileWorkingColorSpace " +
                "engineWorkingSpace=$engineWorkingColorSpace"
        )

            val bounds = rawOutputBounds
            val finalWidth = outputGeometry.width
            val finalHeight = outputGeometry.height

            if (rawRenderTiles.isEmpty()) {
                // 4. A capture-profile pass may hand its full-resolution single-frame demosaic
                // directly to this render. Other high-resolution sources perform the same work
                // from renderRawTiles() after shared profile/exposure state has been resolved.
                if (borrowedDemosaicSource != null) {
                    PLog.i(
                        TAG,
                        "Reusing capture-profile full-resolution demosaic: " +
                            "${demosaicWidth}x$demosaicHeight texture=$demosaicTextureId",
                    )
                    if (userAdjustmentDenoiseEnabled) {
                        userAdjustmentNoiseTransfer =
                            demosaicNoisePropagationCalibrator.prepareUserAdjustment(
                                actualMetadata,
                                demosaicCalculationWbGains(actualMetadata),
                                rawDemosaicAlgorithm,
                            )
                    }
                } else if (
                    captureProfilePreparationRequested &&
                    !captureNeedsContinuousDemosaic &&
                    !capturePhotonPgtmRequested
                ) {
                    PLog.d(
                        TAG,
                        "RAW capture profile preparation skipped demosaic: scene exposure disabled",
                    )
                } else if (actualSamplesPerPixel in 3..4) {
                    renderLinearRawRgbToTexture(
                        sourceTextureId = rawTextureId,
                        sourceSamplesPerPixel = actualSamplesPerPixel,
                        targetTextureId = demosaicTextureId,
                        width = actualWidth,
                        height = actualHeight,
                    )
                    PLog.d(
                        TAG,
                        "LinearRaw input prepared on GPU: ${actualWidth}x${actualHeight} " +
                            "samplesPerPixel=$actualSamplesPerPixel rowStride=$actualRowStride"
                    )
                } else {
                    // darktable feeds Filmic after the raw highlight reconstruction module;
                    // keep the raw-domain repair enabled before Filmic HR.
                    val rawDomainHighlightReconstructionEnabled = true
                    if (!captureProfilePreparationRequested && userAdjustmentDenoiseEnabled) {
                        userAdjustmentNoiseTransfer =
                            demosaicNoisePropagationCalibrator.prepareUserAdjustment(
                                actualMetadata,
                                demosaicCalculationWbGains(actualMetadata),
                                rawDemosaicAlgorithm,
                            )
                    }
                    PLog.i(
                        TAG,
                        "RAW fused input layout=CFA frameCount=${actualMetadata.frameCount} " +
                            "demosaic=${when {
                                RawMetadata.isQuadBayer(actualMetadata.cfaPattern) -> "QUAD_BAYER_SABRE"
                                rawDemosaicAlgorithm == RawDemosaicAlgorithm.VGN -> "STANDARD_BAYER_VGN"
                                else -> "STANDARD_BAYER_SABRE_RESOLVE"
                            }}",
                    )
                    if (RawMetadata.isQuadBayer(actualMetadata.cfaPattern)) {
                        check(ensureQuadReconstructionPrograms()) {
                            "Unable to initialize Quad Bayer demosaic programs"
                        }
                        runQuadBayerReconstruction(
                            actualMetadata,
                            actualWidth,
                            actualHeight,
                            highlightReconstructionEnabled = rawDomainHighlightReconstructionEnabled
                        )
                    } else {
                        check(ensureStandardBayerDemosaicPrograms(effectiveRawDemosaicAlgorithm)) {
                            "Unable to initialize Standard Bayer ${effectiveRawDemosaicAlgorithm.name} demosaic programs"
                        }
                        runStandardBayerDemosaic(
                            algorithm = effectiveRawDemosaicAlgorithm,
                            metadata = actualMetadata,
                            width = actualWidth,
                            height = actualHeight,
                            highlightReconstructionEnabled = rawDomainHighlightReconstructionEnabled,
                            monochromeLumaPriority = isMonochromePipeline,
                            monochromeWeights = MonochromeOpticalFilter.STANDARD.weights,
                        )
                    }
                }
                applicableDngWarpRectilinear
                    ?.takeUnless {
                        borrowedDemosaicSource != null ||
                            (captureProfilePreparationRequested && !captureNeedsContinuousDemosaic)
                    }
                    ?.let { warps ->
                    var appliedWarpCount = 0
                    for (offset in warps.indices step DngWarpRectilinear.RECORD_SIZE) {
                        val parameters =
                            warps.copyOfRange(offset, offset + DngWarpRectilinear.RECORD_SIZE)
                        // dng_opcode_BaseWarpRectilinear::IsNOP skips an identity radial
                        // transform with zero tangential terms. Preserve that Stage 3 behavior.
                        if (isNoOpWarpRectilinear(parameters)) {
                            PLog.d(TAG, "Skipping no-op DNG WarpRectilinear")
                            continue
                        }
                        PLog.d(TAG, "Applying DNG WarpRectilinear: ${parameters.contentToString()}")
                        val warped = renderWarpRectilinearPass(
                            sourceTextureId = demosaicTextureId,
                            targetFramebufferId = linearOutputFramebufferId,
                            width = actualWidth,
                            height = actualHeight,
                            parameters = parameters,
                        )
                        if (!warped) break
                        val tempTex = demosaicTextureId
                        demosaicTextureId = linearOutputTextureId
                        linearOutputTextureId = tempTex
                        val tempFbo = demosaicFramebufferId
                        demosaicFramebufferId = linearOutputFramebufferId
                        linearOutputFramebufferId = tempFbo
                        appliedWarpCount++
                    }
                    PLog.d(TAG, "Applied $appliedWarpCount/${warps.size / DngWarpRectilinear.RECORD_SIZE} DNG WarpRectilinear opcode(s) before color conversion")
                }
            }

            if (captureProfilePass) {
                val capturePgtmMode = when (captureExposureMode) {
                    RawAdaptiveExposureMode.HDR_NET -> DngPhotonProfileGainTableAlgorithm.Mode.HDR_NET
                    RawAdaptiveExposureMode.QUALCOMM_ADRC -> DngPhotonProfileGainTableAlgorithm.Mode.QUALCOMM_ADRC
                    RawAdaptiveExposureMode.GOOGLE_LTM -> DngPhotonProfileGainTableAlgorithm.Mode.GOOGLE_LTM
                    RawAdaptiveExposureMode.OFF -> null
                }
                val processingBounds = captureProfileStatsBounds ?: outputSourceBounds
                val initialBaselineExposureEv = DngBaselineExposure.sanitize(
                    actualMetadata.baselineExposure,
                )
                val dcpBaselineExposureOffsetEv =
                    dcpBaselineExposureOffsetOrZero(activeDcpRenderPlan)
                val effectiveCaptureMaxHdrRatio = captureHdrNetMaxRatio
                val captureProfileOutput = capturePgtmMode?.let { mode ->
                    generateProfileGainTableMapOnGpu(
                        mode = mode,
                        context = context.applicationContext,
                        linearRgbTextureId = demosaicTextureId,
                        width = actualWidth,
                        height = actualHeight,
                        linearRgbTextureWidth = demosaicWidth,
                        linearRgbTextureHeight = demosaicHeight,
                        metadata = actualMetadata.copy(profileGainTableMap = null),
                        statsBounds = processingBounds,
                        captureCfaMeter = actualMetadata.captureCfaMeter,
                        rendererBaselineExposureEv = initialBaselineExposureEv + dcpBaselineExposureOffsetEv,
                        hdrNetMaxRatio = effectiveCaptureMaxHdrRatio,
                        googleLtmDehazeOptions = captureGoogleLtmDehazeOptions,
                        colorCorrectionMatrix = linearColorCorrectionMatrix,
                        warpRectilinear = null,
                    )
                }
                val captureMlAutoExposure = if (capturePgtmMode == null && captureAutoExposureEnabled) {
                    profileGainTableAlgorithm.solveMlExposure(
                        context = context.applicationContext,
                        linearRgbTextureId = if (actualMetadata.captureCfaMeter != null) 0 else demosaicTextureId,
                        width = actualWidth,
                        height = actualHeight,
                        linearRgbTextureWidth = demosaicWidth,
                        linearRgbTextureHeight = demosaicHeight,
                        metadata = actualMetadata.copy(profileGainTableMap = null),
                        statsBounds = processingBounds,
                        hdrNetMaxRatio = effectiveCaptureMaxHdrRatio,
                        captureCfaMeter = actualMetadata.captureCfaMeter,
                        colorCorrectionMatrix = linearColorCorrectionMatrix,
                        warpRectilinear = null,
                        isNoOpWarp = ::isNoOpWarpRectilinear,
                    )
                } else {
                    null
                }
                val captureProfileGainTableMap = captureProfileOutput?.map
                val selectedCaptureHdrRatio = captureProfileOutput?.hdrRatio ?: captureMlAutoExposure?.hdrRatio
                val selectedCaptureSourceToShortGain =
                    captureProfileOutput?.sourceToShortGain ?: captureMlAutoExposure?.shortGain
                val captureSummaryText = if (
                    selectedCaptureSourceToShortGain != null && selectedCaptureHdrRatio != null
                ) {
                    buildString {
                        appendLine("PhotonCamera RAW AE SummaryText v1")
                        appendLine("hdrNetExposureTarget=GPU_AE")
                        appendLine("hdrNetFinalShortGain=$selectedCaptureSourceToShortGain")
                        appendLine("hdrNetFinalLongGain=${selectedCaptureSourceToShortGain * selectedCaptureHdrRatio}")
                        append("hdrNetFinalHdrRatio=$selectedCaptureHdrRatio")
                    }
                } else {
                    null
                }
                val captureProfileFailed =
                    capturePhotonPgtmRequested && captureProfileGainTableMap == null
                val reusableDemosaicSource = if (
                    !captureProfileFailed &&
                    captureNeedsContinuousDemosaic &&
                    actualSamplesPerPixel == 1 &&
                    demosaicTextureId != 0 &&
                    demosaicWidth == actualWidth && demosaicHeight == actualHeight
                ) {
                    exportPreparedDemosaicSource()
                } else {
                    null
                }
                val captureResult = if (captureProfileFailed) {
                    null
                } else {
                    RawDngCaptureProfileResult(
                        hdrRatio = selectedCaptureHdrRatio,
                        finalShortGain = selectedCaptureSourceToShortGain,
                        rawSceneExposureSummaryText = captureSummaryText,
                        profileGainTableMap = captureProfileGainTableMap,
                        gpuDemosaicedRawSource = reusableDemosaicSource,
                    )
                }
                onCaptureProfilePrepared?.invoke(captureResult)
                return@withContext null
            }

            if (regeneratePhotonPgtm || regenerateGoogleLtmPgtm || regenerateQualcommAdrcPgtm) {
                val mode = when {
                    regenerateGoogleLtmPgtm -> DngPhotonProfileGainTableAlgorithm.Mode.GOOGLE_LTM
                    regenerateQualcommAdrcPgtm -> DngPhotonProfileGainTableAlgorithm.Mode.QUALCOMM_ADRC
                    else -> DngPhotonProfileGainTableAlgorithm.Mode.HDR_NET
                }
                // All adaptive tone maps can use the exposure solved from the capture frame.
                val persistedHdrRatio = photonHdrRatio?.takeIf { it.isFinite() && it >= 1f }
                val persistedSourceToShortGain = photonSourceToShortGain
                    ?.takeIf { it.isFinite() && it > 0f }
                val canMeterExposure = actualMetadata.iso > 0 && actualMetadata.shutterSpeed > 0L &&
                    actualMetadata.aperture.isFinite() && actualMetadata.aperture > 0f &&
                    actualMetadata.exposureCompensation.isFinite()
                // Explicit refresh re-meters sources whose saved gain may predate
                // source-baseline calibration. Ordinary rendering can reuse the saved profile.
                val refreshSourceExposure = refreshLegacyExposure && canMeterExposure &&
                    DngBaselineExposure.sanitize(actualMetadata.baselineExposure) != 0f
                val exposureOverride = when {
                    !meteringOverrideActive && persistedSourceToShortGain != null && persistedHdrRatio != null && !refreshSourceExposure ->
                        persistedSourceToShortGain to persistedHdrRatio
                    // Old recipes can contain a ratio alone. Preserve their default short gain
                    // when the source DNG also lacks the physical exposure needed for metering.
                    !meteringOverrideActive && persistedHdrRatio != null && !canMeterExposure -> 1f to persistedHdrRatio
                    else -> null
                }
                val preferences = if (exposureOverride == null || regenerateGoogleLtmPgtm) {
                    ContentRepository.getInstance(context).userPreferencesRepository.userPreferences.firstOrNull()
                } else {
                    null
                }
                val maxHdrRatio = preferences?.mlAeMaxHdrRatio ?: RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO
                val regeneratedPhotonPgtm = generateProfileGainTableMapOnGpu(
                    mode = mode,
                    context = context.applicationContext,
                    linearRgbTextureId = demosaicTextureId,
                    width = actualWidth,
                    height = actualHeight,
                    linearRgbTextureWidth = demosaicWidth,
                    linearRgbTextureHeight = demosaicHeight,
                    metadata = actualMetadata.copy(profileGainTableMap = null),
                    statsBounds = outputSourceBounds,
                    rendererBaselineExposureEv = actualMetadata.baselineExposure +
                        dcpBaselineExposureOffsetOrZero(activeDcpRenderPlan),
                    hdrNetMaxRatio = maxHdrRatio,
                    savedExposureOverride = exposureOverride,
                    googleLtmDehazeOptions = preferences?.googleLtmDehazeOptions ?: RawGoogleLtmDehazeOptions.DEFAULT,
                    colorCorrectionMatrix = linearColorCorrectionMatrix,
                    warpRectilinear = null,
                )
                if (regeneratedPhotonPgtm == null) {
                    PLog.e(TAG, "$mode PGTM regeneration failed for RAW refresh")
                    return@withContext null
                }
                activeGainMap = RawActiveGainMap(
                    owner = RawGainStageOwner.DRO_LOCAL_TONE,
                    map = regeneratedPhotonPgtm.map,
                )
                actualMetadata = actualMetadata.copy(
                    profileGainTableMap = activeGainMap.map,
                )
                hasProfileGainTableMap = activeGainMap.isActive
                PLog.i(
                    TAG,
                    "$mode DRO local gain regenerated for RAW refresh: " +
                        "${regeneratedPhotonPgtm.map.mapPointsH}x" +
                        "${regeneratedPhotonPgtm.map.mapPointsV}x" +
                        regeneratedPhotonPgtm.map.mapPointsN +
                        " hdrRatio=${regeneratedPhotonPgtm.hdrRatio}" +
                        " finalShortGain=${regeneratedPhotonPgtm.sourceToShortGain}" +
                        " savedExposureOverride=$exposureOverride",
                )
            }

            // Per dng_render.cpp, a Profile's PGTM runs AFTER Profile HueSatMap, whereas
            // engine-agnostic DRO runs in scene-linear ProPhoto BEFORE Profile HueSatMap.
            val deferDcpHueSatUntilAfterPgtm = activeGainMap.isDro

            val autoExposureLongEv: Float? = if (autoExposureActive) {
                val resolvedLongGain = persistedAutoExposureLongGain ?: if (needsLiveMlAutoExposure) {
                    val preferences = ContentRepository.getInstance(context)
                        .userPreferencesRepository.userPreferences.firstOrNull()
                    val maxHdrRatio = preferences?.mlAeMaxHdrRatio
                        ?: RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO
                    profileGainTableAlgorithm.solveMlExposure(
                        context = context.applicationContext,
                        linearRgbTextureId = demosaicTextureId,
                        width = actualWidth,
                        height = actualHeight,
                        linearRgbTextureWidth = demosaicWidth,
                        linearRgbTextureHeight = demosaicHeight,
                        metadata = actualMetadata.copy(profileGainTableMap = null),
                        statsBounds = outputSourceBounds,
                        hdrNetMaxRatio = maxHdrRatio,
                        captureCfaMeter = actualMetadata.captureCfaMeter,
                        colorCorrectionMatrix = linearColorCorrectionMatrix,
                        warpRectilinear = null,
                        isNoOpWarp = ::isNoOpWarpRectilinear,
                    )?.longGain
                } else {
                    null
                }
                resolvedLongGain?.let { longGain ->
                    RawProfileExposureGl.longExposureEvFromGain(longGain, actualMetadata.baselineExposure)
                }
            } else {
                null
            }

            // BaselineExposure is source metadata plus an optional classic auto-exposure offset.
            // Photon HDR never changes it. Rendering only applies explicit edit controls.
            val effectiveExposureCompensation = rawExposureCompensation
            val effectiveHighlightsAdjustment = rawHighlightsAdjustment
            val engineDefaultExposureCompensation = if (isMonochromePipeline) {
                0f
            } else {
                colorEngine.defaultExposureCompensationEv
            }
            val preExposureCompensation = RawProfileExposureGl.resolvePreExposureEv(
                engineDefaultEv = engineDefaultExposureCompensation,
                autoExposureLongEv = autoExposureLongEv,
            )
            val engineExposureCompensation =
                normalizedToneMappingParameters.engineExposureCompensationEv(colorEngine)
            val profileExposureCompensation =
                effectiveExposureCompensation + preExposureCompensation + engineExposureCompensation
            val profileExposureUniforms = computeProfileExposureUniforms(
                metadata = actualMetadata,
                profileExposureCompensation = profileExposureCompensation,
                dcpRenderPlan = activeDcpRenderPlan,
                applyDcpBaselineExposureOffset = applyDcpBaselineExposureOffset,
                applyDngBaselineExposure = applyProfileDngBaselineExposure,
                useRamp = useProfileExposureRamp
            )
            val enableHdrShadowMatch = renderHdrReference && hasProfileGainTableMap && activeGainMap.isDro
            if (renderHdrReference) {
                PLog.d(
                    TAG,
                    "RAW HDR mode=$adaptiveExposureMode engine=$colorEngine " +
                        "pgtm=$hasProfileGainTableMap droShadowMatch=$enableHdrShadowMatch " +
                        "recipeEv=$profileExposureCompensation",
                )
            }
            val shadowsHighlightsParams = ShadowsHighlightsParams(
                highlights = effectiveHighlightsAdjustment,
                shadows = rawShadowsAdjustment,
            )
            PLog.d(
                TAG,
                "RAW render exposure: manualEv=$effectiveExposureCompensation " +
                    "engineDefaultEv=$engineDefaultExposureCompensation " +
                    "autoExposureLongEv=$autoExposureLongEv " +
                    "preExposureEv=$preExposureCompensation " +
                    "engineAdjustmentEv=$engineExposureCompensation " +
                    "engineCompensationDomain=${colorEngine.exposureCompensationDomain} " +
                    "profileExposureEv=${profileExposureUniforms.exposureEv} " +
                    "profileSupportOverrange=${profileExposureUniforms.supportOverrange} " +
                    "dngBaselineExposure=${actualMetadata.baselineExposure} " +
                    "linearCameraWhite=${linearCameraWhite.contentToString()} " +
                    "dngBaselineExposureInLinear=$applyLinearDngBaselineExposure " +
                    "dngBaselineExposureInProfileRamp=$applyProfileDngBaselineExposure " +
                    "profileGainTableMapActive=$hasProfileGainTableMap " +
                    "dcpBaselineExposureOffsetApplied=$applyDcpBaselineExposureOffset"
            )

            if (rawRenderTiles.isNotEmpty()) {
                val tiledResult = renderRawTiles(
                    rawData = requireNotNull(tiledRawData),
                    config = RawTileRenderConfig(
                        context = context.applicationContext,
                        rowStride = actualRowStride,
                        fullWidth = actualWidth,
                        fullHeight = actualHeight,
                        samplesPerPixel = actualSamplesPerPixel,
                        isMergedCapture = mgcTuningSnr?.isMergedCapture == true ||
                            actualMetadata.mgcSpatialStrengthMap != null,
                        rawDemosaicAlgorithm = effectiveRawDemosaicAlgorithm,
                        metadata = actualMetadata,
                        tiles = rawRenderTiles,
                        outputSourceBounds = outputSourceBounds,
                        outputGeometry = outputGeometry,
                        rotation = actualRotation,
                        includeHdrReference = renderHdrReference,
                        enableHdrShadowMatch = enableHdrShadowMatch,
                        chromaDenoiseValue = effectiveChromaDenoiseValue,
                        denoiseValue = effectiveDenoiseValue,
                        sharpeningValue = sharpeningValue,
                        linearColorCorrectionMatrix = linearColorCorrectionMatrix,
                        linearCameraWhite = linearCameraWhite,
                        hueSatMap = activeDcpRenderPlan?.hueSatMap,
                        deferDcpHueSatUntilAfterPgtm = deferDcpHueSatUntilAfterPgtm,
                        applyLinearDngBaselineExposure = applyLinearDngBaselineExposure,
                        hasProfileGainTableMap = hasProfileGainTableMap,
                        applyDcpBaselineExposureOffset = applyDcpBaselineExposureOffset,
                        clampProfileRgb = clampProfileRgb,
                        supportProfileOverrange = supportProfileOverrange,
                        hueSatMapSupportsOverrange = hueSatMapSupportsOverrange,
                        hncsCameraDomainGains = hncsCameraDomainGains,
                        colorEngine = colorEngine,
                        activeDcpRenderPlan = activeDcpRenderPlan,
                        profileExposureUniforms = profileExposureUniforms,
                        spectralFilmLut = spektrafilmLut,
                        fotufilm = fotufilmRequest,
                        hncsRenderPlan = hncsRenderPlan,
                        lumixRenderPlan = lumixRenderPlan,
                        canonRenderPlan = canonRenderPlan,
                        leicaRenderPlan = leicaRenderPlan,
                        oppoFrame = oppoFrame,
                        engineWorkingColorSpace = engineWorkingColorSpace,
                        profileToEngineTransform = profileToEngineTransform,
                        shadowsHighlightsParams = shadowsHighlightsParams,
                        rawBlackPointCorrection = rawBlackPointCorrection,
                        rawWhitePointCorrection = rawWhitePointCorrection,
                        rawToneMappingParameters = rawToneMappingParameters,
                        monochromeCamToSrgb = monochromeCamToSrgb,
                    ),
                ) ?: return@withContext null
                return@withContext RawHdrRenderResult(
                    sdrBitmap = tiledResult.sdrBitmap,
                    hdrReferenceBitmap = tiledResult.hdrReferenceBitmap,
                    rawInputWidth = actualWidth,
                    rawInputHeight = actualHeight,
                    outputSourceBounds = Rect(outputSourceBounds),
                    outputRotation = actualRotation,
                    effectiveDefaultCrop = effectiveDefaultCrop?.let(::Rect),
                )
            }

            val denoisedTextureId = renderMgcUserAdjustmentDenoise(
                context = context.applicationContext,
                sourceTextureId = demosaicTextureId,
                width = actualWidth,
                height = actualHeight,
                metadata = actualMetadata,
                sourceIsBayer = actualSamplesPerPixel == 1,
                isMergedCapture = mgcTuningSnr?.isMergedCapture == true ||
                    actualMetadata.mgcSpatialStrengthMap != null,
                demosaicNoiseTransfer = userAdjustmentNoiseTransfer,
                denoiseValue = effectiveDenoiseValue,
                chromaDenoiseValue = effectiveChromaDenoiseValue,
                globalOriginX = 0,
                globalOriginY = 0,
                fullImageWidth = actualWidth,
                fullImageHeight = actualHeight,
                onEffectiveDenoiseSnr = { effectiveSnr ->
                    if (effectiveSnr != actualMetadata.mgcDenoiseTuningSnr) {
                        onMetadata?.invoke(actualMetadata.copy(mgcDenoiseTuningSnr = effectiveSnr))
                    }
                },
            )
            // Full-frame denoise runs once per render; release its pyramid pool before guided
            // sharpen and output passes allocate additional full-resolution surfaces.
            mgcDenoise.clearPool()
            // AdobeCurve keeps BaselineExposure for the DNG SDK exposure ramp. HNCS consumes
            // it through ColorCorrectAll's camera-domain inputEV; other linear engines retain
            // the exact post-matrix 2^EV gain.
            checkGlError("Before LinearRcdPass")

            if (usesGuidedToneUpsample(outputGeometry, colorEngine, spektrafilmLut)) {
                mgcSharpen.guided.prepare(denoisedTextureId, actualWidth, actualHeight,
                    actualMetadata.whiteBalanceGains, outputGeometry.mgcFinishResolution)
                renderLinearRcdPass(
                    metadata = actualMetadata,
                    sourceTextureId = mgcSharpen.guided.cameraTexture,
                    targetFramebufferId = mgcSharpen.guided.profileFramebuffer,
                    viewportWidth = mgcSharpen.guided.lowWidth,
                    viewportHeight = mgcSharpen.guided.lowHeight,
                    rawExposureCompensation = 0f,
                    colorCorrectionMatrix = linearColorCorrectionMatrix,
                    cameraWhite = linearCameraWhite,
                    // Apply HDRNet's DCP color map after the baked tone response.
                    hueSatMap = activeDcpRenderPlan?.hueSatMap
                        ?.takeUnless { deferDcpHueSatUntilAfterPgtm },
                    applyDngBaselineExposure = applyLinearDngBaselineExposure,
                    clampProfileRgb = clampProfileRgb,
                    hueSatMapSupportsOverrange = hueSatMapSupportsOverrange,
                    hncsCameraDomainGains = hncsCameraDomainGains,
                    label = "GuidedLowLinearRcdPass"
                )
            }

            renderLinearRcdPass(
                metadata = actualMetadata,
                sourceTextureId = denoisedTextureId,
                targetFramebufferId = linearOutputFramebufferId,
                viewportWidth = actualWidth,
                viewportHeight = actualHeight,
                rawExposureCompensation = 0f,
                colorCorrectionMatrix = linearColorCorrectionMatrix,
                cameraWhite = linearCameraWhite,
                // Apply HDRNet's DCP color map after the baked tone response.
                hueSatMap = activeDcpRenderPlan?.hueSatMap
                    ?.takeUnless { deferDcpHueSatUntilAfterPgtm },
                applyDngBaselineExposure = applyLinearDngBaselineExposure,
                clampProfileRgb = clampProfileRgb,
                hueSatMapSupportsOverrange = hueSatMapSupportsOverrange,
                hncsCameraDomainGains = hncsCameraDomainGains,
                label = "LinearRcdPass"
            )

            // 重点：使用双缓冲交换 (Swap)，既不销毁任何纹理，也不需要 glGenTextures/glDeleteTextures
            val tempTex = demosaicTextureId
            demosaicTextureId = linearOutputTextureId
            linearOutputTextureId = tempTex

            val tempFbo = demosaicFramebufferId
            demosaicFramebufferId = linearOutputFramebufferId
            linearOutputFramebufferId = tempFbo

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            checkGlError("After LinearRcdPass Swap")
            // LinearRcdPass has consumed the camera-RGB denoise result and pre-swap buffer.
            releaseMgcDenoiseTarget()
            releaseLinearOutputFramebuffer()
            // rawTextureId 已被 RCD populate 消费，提前释放 GPU 显存
            if (rawTextureId != 0) {
                if (rawTextureId != borrowedGpuSource?.textureId) {
                    GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
                }
                rawTextureId = 0
            }
            val workingColorSpace = resolveWorkingColorSpace()
            // 5. 第二步：Combined Pass (HDR Linear -> LDR sRGB + LUT)
            val combinedInputTexture = if (colorEngine == RawRenderingEngine.DarktableFilmic) {
                val reconstructedTexture = renderDarktableFilmicHighlightReconstruction(
                    sourceTextureId = demosaicTextureId,
                    width = actualWidth,
                    height = actualHeight,
                    rawToneMappingParameters = rawToneMappingParameters,
                    profileExposureUniforms = profileExposureUniforms,
                    profileToEngineTransform = profileToEngineTransform,
                    metadata = actualMetadata,
                    applyProfileGainTableMap = hasProfileGainTableMap,
                    profileBaselineExposureOffsetEv =
                        dcpBaselineExposureOffsetOrZero(activeDcpRenderPlan),
                )
                if (reconstructedTexture == 0) {
                    PLog.e(TAG, "Darktable Filmic highlight reconstruction failed")
                    return@withContext null
                }
                reconstructedTexture
            } else {
                demosaicTextureId
            }
            val combinedProfileExposureUniforms =
                if (colorEngine == RawRenderingEngine.DarktableFilmic) {
                    ProfileExposureUniforms.NEUTRAL
                } else {
                    profileExposureUniforms
                }
            val combinedProfileToEngineTransform =
                if (colorEngine == RawRenderingEngine.DarktableFilmic) {
                    identityMatrix3x3()
                } else {
                    profileToEngineTransform
            }
            if (mgcSharpen.guided.isPrepared && colorEngine == RawRenderingEngine.DarktableFilmic) {
                mgcSharpen.guided.downsampleReconstructedColor(combinedInputTexture)
            }
            val toneInputTexture = if (mgcSharpen.guided.isPrepared) {
                mgcSharpen.guided.profileTexture
            } else combinedInputTexture
            val toneWidth = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.lowWidth else actualWidth
            val toneHeight = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.lowHeight else actualHeight
            val toneGlobalWidth = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.globalWidth else actualWidth
            val toneGlobalHeight = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.globalHeight else actualHeight
            setupCombinedFramebuffer(toneWidth, toneHeight)
            val combinedStart = System.currentTimeMillis()
            var hdrReferencePreparedFromCombinedInput = false
            val combinedOutput = try {
                val output = renderCombinedPass(
                    metadata = actualMetadata,
                    inputTextureId = toneInputTexture,
                    dcpRenderPlan = activeDcpRenderPlan,
                    applyDcpHueSatMap = deferDcpHueSatUntilAfterPgtm,
                    profileExposureUniforms = combinedProfileExposureUniforms,
                    spectralFilmLut = spektrafilmLut,
                    fotufilm = fotufilmRequest,
                    hncsRenderPlan = hncsRenderPlan,
                    lumixRenderPlan = lumixRenderPlan,
                    canonRenderPlan = canonRenderPlan,
                    leicaRenderPlan = leicaRenderPlan,
                    oppoFrame = oppoFrame,
                    colorEngine = colorEngine,
                    outputWorkingColorSpace = engineWorkingColorSpace,
                    profileToEngineTransform = combinedProfileToEngineTransform,
                    shadowsHighlightsParams = shadowsHighlightsParams,
                    rawBlacksAdjustment = rawBlackPointCorrection,
                    rawWhitesAdjustment = rawWhitePointCorrection,
                    rawToneMappingParameters = rawToneMappingParameters,
                    monochromeCamToSrgb = monochromeCamToSrgb,
                    applyProfileGainTableMap =
                        hasProfileGainTableMap && colorEngine != RawRenderingEngine.DarktableFilmic,
                    viewportWidth = toneWidth,
                    viewportHeight = toneHeight,
                    globalWidth = toneGlobalWidth,
                    globalHeight = toneGlobalHeight,
                )
                // Filmic's wavelet reconstruction owns its prepared engine-domain source. Render
                // the HDR reference before releasing those framebuffers so SDR and HDR consume
                // the same reconstructed input without applying PGTM/exposure a second time.
                if (output != null && renderHdrReference &&
                    colorEngine == RawRenderingEngine.DarktableFilmic
                ) {
                    hdrReferencePreparedFromCombinedInput = try {
                        setupHdrReferenceFramebuffer(actualWidth, actualHeight)
                        renderHdrReferencePass(
                            metadata = actualMetadata,
                            inputTextureId = combinedInputTexture,
                            dcpRenderPlan = activeDcpRenderPlan,
                            spectralFilmLut = spektrafilmLut,
                            hncsRenderPlan = hncsRenderPlan,
                            lumixRenderPlan = lumixRenderPlan,
                            canonRenderPlan = canonRenderPlan,
                            leicaRenderPlan = leicaRenderPlan,
                            oppoFrame = oppoFrame,
                            colorEngine = colorEngine,
                            outputWorkingColorSpace = engineWorkingColorSpace,
                            profileToEngineTransform = combinedProfileToEngineTransform,
                            profileExposureUniforms = combinedProfileExposureUniforms,
                            enableShadowMatch = enableHdrShadowMatch,
                            rawToneMappingParameters = rawToneMappingParameters,
                            monochromeCamToSrgb = monochromeCamToSrgb,
                            applyProfileGainTableMap = hasProfileGainTableMap,
                            coordinateInput = if (enableHdrShadowMatch) {
                                RawEngineTonePass.HdrCoordinateInput(
                                    textureId = demosaicTextureId,
                                    profileToEngineTransform = profileToEngineTransform,
                                    exposureLinearGain = profileExposureUniforms.linearGain,
                                )
                            } else {
                                null
                            },
                        )
                        true
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: OutOfMemoryError) {
                        PLog.e(TAG, "Unable to prepare Filmic HDR reference; using fallback", error)
                        releaseHdrReferenceFramebuffer()
                        false
                    } catch (error: Exception) {
                        PLog.e(TAG, "Filmic HDR reference preparation failed; using fallback", error)
                        releaseHdrReferenceFramebuffer()
                        false
                    }
                }
                output
            } finally {
                if (colorEngine == RawRenderingEngine.DarktableFilmic) {
                    filmicHighlightReconstructionAlgorithm.releaseFramebuffers()
                }
            }
            if (combinedOutput == null) {
                PLog.e(TAG, "Combined Pass failed for colorEngine=$colorEngine")
                return@withContext null
            }
            PLog.d(TAG, "Combined Pass took: ${System.currentTimeMillis() - combinedStart}ms")
            // 6. 第三步：锐化 (Sharpen Pass)
            setupSharpenFramebuffer(actualWidth, actualHeight)
            val sharpenStart = System.currentTimeMillis()
            renderFinalSharpenPass(
                actualMetadata, sharpeningValue, combinedOutput.encodedTextureId,
                outputGeometry.mgcFinishResolution,
                borrowedGpuSource?.stackCompletionTimeline,
            )
            PLog.d(TAG, "Sharpen Pass took: ${System.currentTimeMillis() - sharpenStart}ms")
            // Release guided sharpen pool and tone intermediates before allocating Output/SSBO/Bitmap.
            mgcSharpen.releaseBuffers()
            releaseCombinedAndToneFramebuffers()
            if (!renderHdrReference || hdrReferencePreparedFromCombinedInput) {
                releaseFullResFramebuffers()
            }

            val sourceTextureForOutput = sharpenTextureId

            // 7. 第四步：输出旋转 (Output Pass)
            val useRgba8SdrOutput = !renderHdrReference
            setupOutputFramebuffer(finalWidth, finalHeight, useRgba8 = useRgba8SdrOutput)
            // MGC RAISR magnifies on its own, so this path finalizes the frame on
            // its native grid and lifts it in one RAISR step instead of letting
            // RawOutputPass resample it with Lanczos-3.
            val raisrNativeGeometry = if (outputGeometry.raisrUpsample) {
                outputGeometry.nativeGrid()
            } else {
                null
            }
            // MGC derives the refine strength from the resample rate between the
            // luma it upscales and the final output, i.e. the crop-to-output
            // ratio including RAW digital zoom.
            val raisrResampleRate = if (outputGeometry.raisrUpsample) {
                outputGeometry.cropToOutputResampleRate
            } else {
                1f
            }
            val outputStart = System.currentTimeMillis()
            renderOutputPass(
                actualRotation,
                actualWidth,
                actualHeight,
                bounds,
                sourceTextureForOutput,
                geometry = raisrNativeGeometry ?: outputGeometry,
            )
            PLog.d(TAG, "Output Pass took: ${System.currentTimeMillis() - outputStart}ms")
            if (raisrNativeGeometry == null) releaseSharpenFramebuffer()

            val inlineLutRequested = useRgba8SdrOutput &&
                raisrNativeGeometry == null &&
                (inlineLutBaselineLayer != null || inlineLutCreativeLayer != null)
            val inlineLutTarget = if (inlineLutRequested) {
                val lutSubmitStartNs = System.nanoTime()
                val lutProcessor = inlineLutProcessor ?: LutImageProcessor(
                    context = context.applicationContext,
                    useExternalEglContext = true,
                ).also { inlineLutProcessor = it }
                lutProcessor.renderLutStackInCurrentContext(
                    inputTextureId = outputTextureId,
                    width = finalWidth,
                    height = finalHeight,
                    inputColorSpace = workingColorSpace,
                    baselineLayer = inlineLutBaselineLayer,
                    creativeLayer = inlineLutCreativeLayer,
                ).also { target ->
                    PLog.i(
                        TAG,
                        "RAW inline LUT GPU pass submitMs=" +
                            "${(System.nanoTime() - lutSubmitStartNs) / 1_000_000.0} " +
                            "applied=${target != null} size=${finalWidth}x$finalHeight",
                    )
                }
            } else {
                null
            }

            // 8. 读取结果。先单独等待 GPU，避免把前面所有异步 shader 工作记到 readPixels。
            val upstreamStackTiming = borrowedGpuSource?.stackCompletionTimeline?.awaitPending(
                syncPoint = "RAW_DISPLAY_OUTPUT",
                checkGlError = ::checkGlError,
            )
            val outputGpuQueueWaitMs = GlesGpuCompletion.awaitSubmittedWork(
                label = if (inlineLutTarget != null) "RAW display+LUT output" else "RAW display output",
                checkGlError = ::checkGlError,
            )
            val materializationStartNs = System.nanoTime()
            var pixelTransferAndBitmapNs = 0L
            var raisrUpscaleNs = 0L
            var fallbackRenderNs = 0L
            fun readSdrPixels(
                width: Int,
                height: Int,
                label: String = "SDR",
                sourceTextureId: Int = outputTextureId,
                sourceFramebufferId: Int = outputFramebufferId,
            ): Bitmap? {
                val startNs = System.nanoTime()
                return try {
                    readPixels(
                        width = width,
                        height = height,
                        colorSpace = workingColorSpace,
                        label = label,
                        useRgba8 = useRgba8SdrOutput,
                        sourceTextureId = sourceTextureId,
                        sourceFramebufferId = sourceFramebufferId,
                    )
                } finally {
                    pixelTransferAndBitmapNs += System.nanoTime() - startNs
                }
            }
            var raisrApplied = false
            val finalBitmap = try {
                if (raisrNativeGeometry != null) {
                    val nativeBitmap = readSdrPixels(
                        raisrNativeGeometry.width,
                        raisrNativeGeometry.height,
                        label = "SDR RAISR input",
                    )
                    val upscaled = nativeBitmap?.let {
                        val raisrStartNs = System.nanoTime()
                        try {
                            mgcRaisrUpscale.upscale(it, raisrResampleRate, outputGeometry.superResolutionTuning)
                        } finally {
                            raisrUpscaleNs += System.nanoTime() - raisrStartNs
                            it.recycle()
                        }
                    }
                    raisrApplied = upscaled != null
                    if (upscaled != null) {
                        releaseSharpenFramebuffer()
                        upscaled
                    } else {
                        // The lifted chain can refuse a frame - no band scratch, or a
                        // driver status - and the shot still has to complete. Reset
                        // the output pass to the Lanczos-3 grid, exactly as when
                        // RAISR is not the selected algorithm at all.
                        PLog.w(
                            TAG,
                            "MGC RAISR unavailable for the untiled ${raisrNativeGeometry.width}x" +
                                "${raisrNativeGeometry.height} output; using Lanczos-3",
                        )
                        val fallbackRenderStartNs = System.nanoTime()
                        renderOutputPass(
                            actualRotation,
                            actualWidth,
                            actualHeight,
                            bounds,
                            sourceTextureForOutput,
                            geometry = outputGeometry,
                        )
                        fallbackRenderNs += System.nanoTime() - fallbackRenderStartNs
                        val fallback = readSdrPixels(finalWidth, finalHeight, "SDR Lanczos fallback")
                        releaseSharpenFramebuffer()
                        fallback
                    }
                } else {
                    readSdrPixels(
                        width = finalWidth,
                        height = finalHeight,
                        label = if (inlineLutTarget != null) "SDR+LUT" else "SDR",
                        sourceTextureId = inlineLutTarget?.textureId ?: outputTextureId,
                        sourceFramebufferId = inlineLutTarget?.framebufferId ?: outputFramebufferId,
                    )
                }
            } finally {
                if (inlineLutRequested) {
                    inlineLutProcessor?.releaseTransientTargetsInCurrentContext()
                }
            }
            val outputMaterializationNs = System.nanoTime() - materializationStartNs
            val outputOverheadNs = outputMaterializationNs - pixelTransferAndBitmapNs -
                raisrUpscaleNs - fallbackRenderNs
            PLog.d(
                TAG,
                "RAW output materialization timing target=SDR " +
                    "upstreamStackGpuWait=${upstreamStackTiming?.totalWaitMs ?: 0L}ms " +
                    "renderGpuQueueWait=${outputGpuQueueWaitMs}ms " +
                    "pixelTransferAndBitmap=${pixelTransferAndBitmapNs / 1_000_000.0}ms " +
                    "raisrUpscale=${raisrUpscaleNs / 1_000_000.0}ms raisrApplied=$raisrApplied " +
                    "fallbackRender=${fallbackRenderNs / 1_000_000.0}ms " +
                    "outputOverhead=${outputOverheadNs / 1_000_000.0}ms " +
                    "total=${outputMaterializationNs / 1_000_000.0}ms",
            )

            if (finalBitmap == null) {
                PLog.e(TAG, "Unable to materialize RAW SDR output")
                return@withContext null
            }
            PLog.i(
                TAG,
                "RAW output schedule stage=SDR_BITMAP_COMPLETE size=" +
                    "${finalBitmap.width}x${finalBitmap.height}",
            )
            // The HDR sidecar path downsamples outputTextureId on GPU without using the full-res
            // readback SSBO; free the SSBO before allocating full-res hdrReferenceTextureId.
            if (!renderHdrReference || renderHdrSidecar) {
                releaseOutputTransfers()
            }

            // Keep the exact finalized HDR color through the gainmap grid sampling point.
            var hdrSidecarTexture: RawHdrSidecarTexture? = null
            val hdrReferenceBitmap = if (renderHdrReference) {
                val hdrStartNs = System.nanoTime()
                try {
                    if (!hdrReferencePreparedFromCombinedInput) {
                        setupHdrReferenceFramebuffer(actualWidth, actualHeight)
                        renderHdrReferencePass(
                            metadata = actualMetadata,
                            inputTextureId = demosaicTextureId,
                            dcpRenderPlan = activeDcpRenderPlan,
                            spectralFilmLut = spektrafilmLut,
                            hncsRenderPlan = hncsRenderPlan,
                            lumixRenderPlan = lumixRenderPlan,
                            canonRenderPlan = canonRenderPlan,
                            leicaRenderPlan = leicaRenderPlan,
                            oppoFrame = oppoFrame,
                            colorEngine = colorEngine,
                            outputWorkingColorSpace = engineWorkingColorSpace,
                            profileToEngineTransform = profileToEngineTransform,
                            profileExposureUniforms = profileExposureUniforms,
                            enableShadowMatch = enableHdrShadowMatch,
                            rawToneMappingParameters = rawToneMappingParameters,
                            monochromeCamToSrgb = monochromeCamToSrgb,
                            applyProfileGainTableMap = hasProfileGainTableMap,
                            applyDcpHueSatMap = deferDcpHueSatUntilAfterPgtm,
                        )
                        releaseFullResFramebuffers()
                    }
                    var hdrSourceTextureId = hdrReferenceTextureId
                    if (needsAdjustmentPass(
                            shadowsHighlightsParams = shadowsHighlightsParams,
                            rawBlacksAdjustment = rawBlackPointCorrection,
                            rawWhitesAdjustment = rawWhitePointCorrection,
                        )
                    ) {
                        setupAdjustmentFramebuffer(actualWidth, actualHeight)
                        if (renderAdjustmentPass(
                                inputTextureId = hdrReferenceTextureId,
                                shadowsHighlightsParams = shadowsHighlightsParams,
                                rawBlacksAdjustment = rawBlackPointCorrection,
                                rawWhitesAdjustment = rawWhitePointCorrection,
                                targetFramebufferId = adjustmentFramebufferId,
                                viewportWidth = actualWidth,
                                viewportHeight = actualHeight,
                            )
                        ) {
                            hdrSourceTextureId = adjustmentTextureId
                        }
                    }
                    if (raisrApplied) {
                        PLog.w(
                            TAG,
                            "MGC RAISR is active; the Ultra HDR reference keeps " +
                                "Lanczos-3 resampling while the SDR base uses RAISR",
                        )
                    }
                    renderOutputPass(
                        actualRotation,
                        actualWidth,
                        actualHeight,
                        bounds,
                        hdrSourceTextureId,
                        unclampedLinearOutput = true,
                        geometry = outputGeometry,
                    )
                    if (renderHdrSidecar) {
                        hdrSidecarTexture = exportHdrSidecarTexture(finalWidth, finalHeight)
                    }
                    if (hdrSidecarTexture != null || !includeHdrReference) {
                        null
                    } else {
                        val hdrGpuQueueWaitMs = GlesGpuCompletion.awaitSubmittedWork(
                            label = "RAW HDR reference output",
                            checkGlError = ::checkGlError,
                        )
                        val hdrReadStartNs = System.nanoTime()
                        val hdrPixels = readPixels(
                            finalWidth,
                            finalHeight,
                            android.graphics.ColorSpace.get(
                                android.graphics.ColorSpace.Named.LINEAR_EXTENDED_SRGB
                            ),
                            label = "HDR",
                        )
                        val hdrMaterializationMs = (System.nanoTime() - hdrReadStartNs) / 1_000_000L
                        PLog.i(
                            TAG,
                            "RAW output materialization timing target=HDR " +
                                "renderGpuQueueWait=${hdrGpuQueueWaitMs}ms " +
                                "pixelTransferAndBitmap=${hdrMaterializationMs}ms " +
                                "total=${(System.nanoTime() - hdrStartNs) / 1_000_000L}ms",
                        )
                        hdrPixels
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: OutOfMemoryError) {
                    PLog.e(
                        TAG,
                        "Unable to allocate RAW HDR output; preserving SDR",
                        error,
                    )
                    null
                } catch (error: Exception) {
                    PLog.e(
                        TAG,
                        "Unable to materialize RAW HDR output; preserving SDR",
                        error,
                    )
                    null
                } finally {
                    releaseCombinedAndToneFramebuffers()
                    releaseHdrReferenceFramebuffer()
                }
            } else {
                null
            }
            if (hdrSidecarTexture != null) {
                PLog.i(TAG, "RAW output schedule stage=HDR_SIDECAR_COMPLETE " +
                    "size=${hdrSidecarTexture.width}x${hdrSidecarTexture.height}")
            } else if (renderHdrReference) {
                PLog.i(
                    TAG,
                    "RAW output schedule stage=HDR_BITMAP_COMPLETE success=" +
                        "${hdrReferenceBitmap != null}",
                )
            } else {
                PLog.i(TAG, "RAW output schedule stage=HDR_BITMAP_SKIPPED reason=disabled")
            }

            val ungradedSdrGpuSource = if (
                retainUngradedSdrGpuTexture &&
                inlineLutTarget != null &&
                useRgba8SdrOutput &&
                outputTextureId != 0
            ) {
                val exportedTex = outputTextureId
                if (outputFramebufferId != 0) {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFramebufferId)
                    GLES30.glFramebufferTexture2D(
                        GLES30.GL_FRAMEBUFFER,
                        GLES30.GL_COLOR_ATTACHMENT0,
                        GLES30.GL_TEXTURE_2D,
                        0,
                        0,
                    )
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    MgcGlesSurfaces.deleteFramebuffers(outputFramebufferId)
                }
                outputFramebufferId = 0
                outputTextureId = 0
                outputTextureIsRgba8 = false
                exportedStackTextureIds += exportedTex
                GpuSdrTextureSource(
                    textureId = exportedTex,
                    width = finalWidth,
                    height = finalHeight,
                )
            } else {
                null
            }

            PLog.d(TAG, "RAW processing complete: ${finalBitmap.width}x${finalBitmap.height}")
            RawHdrRenderResult(
                sdrBitmap = finalBitmap,
                hdrReferenceBitmap = hdrReferenceBitmap,
                rawInputWidth = actualWidth,
                rawInputHeight = actualHeight,
                outputSourceBounds = Rect(outputSourceBounds),
                outputRotation = actualRotation,
                effectiveDefaultCrop = effectiveDefaultCrop?.let(::Rect),
                hdrSidecarTexture = hdrSidecarTexture,
                lutAppliedInGpu = inlineLutTarget != null,
                ungradedSdrGpuSource = ungradedSdrGpuSource,
            )
        } finally {
            mgcDenoise.clearPool()
            mgcSharpen.releaseBuffers()
            releaseMgcDenoiseTarget()
            releaseSharpenFramebuffer()
            releaseHdrReferenceFramebuffer()
            releaseOutputFramebuffer()
            releaseOutputTransfers()
            releaseCombinedAndToneFramebuffers()
            releaseFullResFramebuffers()
            if (rawTextureId != 0) {
                if (rawTextureId != borrowedGpuSource?.textureId) {
                    GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
                }
                rawTextureId = 0
            }
            embeddedDngJpegPreview?.takeIf { !it.isRecycled }?.recycle()
            dngRawDataCleanup?.close()
        }
    }

    private suspend fun renderRawTiles(
        rawData: ByteBuffer,
        config: RawTileRenderConfig,
    ): RawTileBitmapResult? {
        val firstWorking = config.tiles.firstOrNull()?.sourceWorking ?: return null
        check(config.tiles.all {
            it.sourceWorking.width == firstWorking.width &&
                it.sourceWorking.height == firstWorking.height
        }) {
            "RAW tile resource reuse requires a stable working size"
        }
        val outputWidth = config.outputGeometry.width
        val outputHeight = config.outputGeometry.height
        val workingColorSpace = resolveWorkingColorSpace()
        val hdrColorSpace = android.graphics.ColorSpace.get(
            android.graphics.ColorSpace.Named.LINEAR_EXTENDED_SRGB
        )
        // Evict full-frame intermediates retained by a previous render before either tiled
        // destination is allocated.
        releaseTiledRenderFramebuffers()
        val useRgba8SdrOutput = !config.includeHdrReference
        val sdrBitmap = try {
            createBitmap(
                outputWidth,
                outputHeight,
                if (useRgba8SdrOutput) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGBA_F16,
                colorSpace = workingColorSpace,
            ).apply { density = Bitmap.DENSITY_NONE }
        } catch (error: OutOfMemoryError) {
            PLog.e(TAG, "Unable to allocate tiled RAW destination ${outputWidth}x$outputHeight", error)
            return null
        }
        val hdrBitmap = if (config.includeHdrReference) {
            try {
                createBitmap(
                    outputWidth,
                    outputHeight,
                    Bitmap.Config.RGBA_F16,
                    colorSpace = hdrColorSpace,
                ).apply { density = Bitmap.DENSITY_NONE }
            } catch (error: OutOfMemoryError) {
                PLog.e(
                    TAG,
                    "Unable to allocate tiled HDR reference destination ${outputWidth}x$outputHeight",
                    error,
                )
                sdrBitmap.recycle()
                return null
            }
        } else {
            null
        }
        val sdrCanvas = Canvas(sdrBitmap)
        val hdrCanvas = hdrBitmap?.let(::Canvas)
        val copyPaint = Paint().apply {
            isFilterBitmap = false
            blendMode = BlendMode.SRC
        }
        val maximumOutputWidth = config.tiles.maxOf { config.outputGeometry.scaleRegion(it.outputCore).width }
        val maximumOutputHeight = config.tiles.maxOf { config.outputGeometry.scaleRegion(it.outputCore).height }
        val estimatedTileGpuBytes =
            firstWorking.width.toLong() * firstWorking.height.toLong() * 96L
        val destinationBytes = outputWidth.toLong() * outputHeight.toLong() * 8L *
            if (config.includeHdrReference) 2L else 1L
        PLog.i(
            TAG,
            "RAW_TILE_PLAN mode=phocus-output-threaded tiles=${config.tiles.size} " +
                "core=${maximumOutputWidth}x$maximumOutputHeight " +
                "maxCoreEdge=$RAW_TILE_MAX_CORE_EDGE_PX support=${RAW_TILE_SUPPORT_PX}px " +
                "work=${firstWorking.width}x${firstWorking.height} " +
                "output=${outputWidth}x$outputHeight serialGpu=true queueDepth=1 " +
                "estimatedTileGpuMiB=${estimatedTileGpuBytes / (1024L * 1024L)} " +
                "destinationMiB=${destinationBytes / (1024L * 1024L)}",
        )

        var completed = false
        var userAdjustmentNoiseTransfer: DemosaicNoiseTransfer? = null
        val userAdjustmentDenoiseEnabled =
            (config.denoiseValue ?: 0f) > 0f || (config.chromaDenoiseValue ?: 0f) > 0f
        try {
            if (userAdjustmentDenoiseEnabled && config.samplesPerPixel == 1) {
                // The calibration atlas runs once. Do not retain its 1024x256 intermediates in
                // the full-size tile pool for the remainder of this render.
                vgnDemosaicAlgorithm.setTileTexturePoolingEnabled(false)
                sabreResolveDemosaicAlgorithm.setTileTexturePoolingEnabled(false)
                userAdjustmentNoiseTransfer =
                    demosaicNoisePropagationCalibrator.prepareUserAdjustment(
                        config.metadata,
                        demosaicCalculationWbGains(config.metadata),
                        config.rawDemosaicAlgorithm,
                    )
            }
            vgnDemosaicAlgorithm.setTileTexturePoolingEnabled(config.rawDemosaicAlgorithm == RawDemosaicAlgorithm.VGN)
            sabreResolveDemosaicAlgorithm.setTileTexturePoolingEnabled(
                config.rawDemosaicAlgorithm == RawDemosaicAlgorithm.SABRE_RESOLVE,
            )
            // The refine chain derives its strength from this rate, exactly like the
            // untiled path; the tiled path owns its own scope.
            val raisrResampleRate = if (config.outputGeometry.raisrUpsample) {
                config.outputGeometry.cropToOutputResampleRate
            } else {
                1f
            }
            // One tile's source, developed up to the tone stage's input: CFA upload, demosaic,
            // denoise and the linear profile pass, leaving the result in demosaicTextureId.
            suspend fun prepareTileSource(tile: RawRenderTile) {
                val working = tile.sourceWorking
                val workWidth = working.width
                val workHeight = working.height
                uploadRawTextureRegion(
                    buffer = rawData,
                    rowStride = config.rowStride,
                    region = working,
                    samplesPerPixel = config.samplesPerPixel,
                )
                setupFullResFramebuffer(workWidth, workHeight)

                when {
                    config.samplesPerPixel in 3..4 -> {
                        renderLinearRawRgbToTexture(
                            sourceTextureId = rawTextureId,
                            sourceSamplesPerPixel = config.samplesPerPixel,
                            targetTextureId = demosaicTextureId,
                            width = workWidth,
                            height = workHeight,
                        )
                    }

                    RawMetadata.isQuadBayer(config.metadata.cfaPattern) -> {
                        check(ensureQuadReconstructionPrograms()) {
                            "Unable to initialize Quad Bayer tile programs"
                        }
                        runQuadBayerReconstruction(
                            metadata = config.metadata,
                            width = workWidth,
                            height = workHeight,
                            highlightReconstructionEnabled = true,
                            globalOriginX = working.left,
                            globalOriginY = working.top,
                        )
                    }

                    else -> {
                        check(ensureStandardBayerDemosaicPrograms(config.rawDemosaicAlgorithm)) {
                            "Unable to initialize Standard Bayer ${config.rawDemosaicAlgorithm.name} tile programs"
                        }
                        runStandardBayerDemosaic(
                            algorithm = config.rawDemosaicAlgorithm,
                            metadata = config.metadata,
                            width = workWidth,
                            height = workHeight,
                            highlightReconstructionEnabled = true,
                            globalOriginX = working.left,
                            globalOriginY = working.top,
                            monochromeLumaPriority = config.rawToneMappingParameters.monochromeMode,
                            monochromeWeights = MonochromeOpticalFilter.STANDARD.weights,
                        )
                    }
                }

                val denoisedTextureId = renderMgcUserAdjustmentDenoise(
                    context = config.context,
                    sourceTextureId = demosaicTextureId,
                    width = workWidth,
                    height = workHeight,
                    metadata = config.metadata,
                    sourceIsBayer = config.samplesPerPixel == 1,
                    isMergedCapture = config.isMergedCapture,
                    demosaicNoiseTransfer = userAdjustmentNoiseTransfer,
                    denoiseValue = config.denoiseValue,
                    chromaDenoiseValue = config.chromaDenoiseValue,
                    globalOriginX = working.left,
                    globalOriginY = working.top,
                    fullImageWidth = config.fullWidth,
                    fullImageHeight = config.fullHeight,
                )
                if (usesGuidedToneUpsample(config.outputGeometry, config.colorEngine, config.spectralFilmLut)) {
                    val resolution = config.outputGeometry.mgcFinishResolution
                    check(working.left % resolution.processingPeriod == 0 &&
                        working.top % resolution.processingPeriod == 0)
                    mgcSharpen.guided.prepare(denoisedTextureId, workWidth, workHeight,
                        config.metadata.whiteBalanceGains, resolution)
                    renderLinearRcdPass(
                        metadata = config.metadata,
                        sourceTextureId = mgcSharpen.guided.cameraTexture,
                        targetFramebufferId = mgcSharpen.guided.profileFramebuffer,
                        viewportWidth = mgcSharpen.guided.lowWidth,
                        viewportHeight = mgcSharpen.guided.lowHeight,
                        rawExposureCompensation = 0f,
                        colorCorrectionMatrix = config.linearColorCorrectionMatrix,
                        cameraWhite = config.linearCameraWhite,
                        hueSatMap = config.hueSatMap
                            ?.takeUnless { config.deferDcpHueSatUntilAfterPgtm },
                        applyDngBaselineExposure = config.applyLinearDngBaselineExposure,
                        clampProfileRgb = config.clampProfileRgb,
                        hueSatMapSupportsOverrange = config.hueSatMapSupportsOverrange,
                        hncsCameraDomainGains = config.hncsCameraDomainGains,
                        label = "GuidedLowLinearRcdTilePass",
                    )
                }
                renderLinearRcdPass(
                    metadata = config.metadata,
                    sourceTextureId = denoisedTextureId,
                    targetFramebufferId = linearOutputFramebufferId,
                    viewportWidth = workWidth,
                    viewportHeight = workHeight,
                    rawExposureCompensation = 0f,
                    colorCorrectionMatrix = config.linearColorCorrectionMatrix,
                    cameraWhite = config.linearCameraWhite,
                    hueSatMap = config.hueSatMap
                        ?.takeUnless { config.deferDcpHueSatUntilAfterPgtm },
                    applyDngBaselineExposure = config.applyLinearDngBaselineExposure,
                    clampProfileRgb = config.clampProfileRgb,
                    hueSatMapSupportsOverrange = config.hueSatMapSupportsOverrange,
                    hncsCameraDomainGains = config.hncsCameraDomainGains,
                    label = "LinearRcdTilePass",
                )

                val tempTexture = demosaicTextureId
                demosaicTextureId = linearOutputTextureId
                linearOutputTextureId = tempTexture
                val tempFramebuffer = demosaicFramebufferId
                demosaicFramebufferId = linearOutputFramebufferId
                linearOutputFramebufferId = tempFramebuffer
            }

            val tileSpektrafilm = config.spectralFilmLut?.let { lut ->
                if (lut.graph == null || lut.tuning.halation.boostEv <= 0f) {
                    lut
                } else {
                    val meteringStartNs = System.nanoTime()
                    val fullSource = RawTileRect(0, 0, config.fullWidth, config.fullHeight)
                    val outputBounds = config.outputSourceBounds
                    val meteringTiles = if (outputBounds == Rect(0, 0, config.fullWidth, config.fullHeight)) {
                        config.tiles
                    } else {
                        // The highlight reference belongs to the entire exposed frame. Each
                        // core is measured once, with a RAW apron around the demosaic input.
                        RawTilePlanner.plan(
                            sourceWidth = config.fullWidth,
                            sourceHeight = config.fullHeight,
                            outputSourceBounds = fullSource,
                            rotation = 0,
                            coreEdgePx = RAW_TILE_MAX_CORE_EDGE_PX,
                            supportPx = RAW_TILE_SUPPORT_PX,
                            cfaPeriod = RawCfaCorrection.repeatPatternDim(config.metadata.cfaPattern)[0],
                        )
                    }
                    var maximum = 0f
                    for (tile in meteringTiles) {
                        currentCoroutineContext().ensureActive()
                        prepareTileSource(tile)
                        val working = tile.sourceWorking
                        val core = tile.sourceCore
                        maximum = maxOf(
                            maximum,
                            engineTonePass.measureSpectralMaximum(
                                tileToneInput(config, demosaicTextureId, working),
                                core.left - working.left,
                                core.top - working.top,
                                core.width,
                                core.height,
                            ),
                        )
                    }
                    check(maximum.isFinite()) { "Invalid Spektrafilm frame maximum: $maximum" }
                    if (rawTileTextureWidth != firstWorking.width || rawTileTextureHeight != firstWorking.height) {
                        releaseTiledRenderFramebuffers()
                        vgnDemosaicAlgorithm.setTileTexturePoolingEnabled(
                            config.rawDemosaicAlgorithm == RawDemosaicAlgorithm.VGN,
                        )
                        sabreResolveDemosaicAlgorithm.setTileTexturePoolingEnabled(
                            config.rawDemosaicAlgorithm == RawDemosaicAlgorithm.SABRE_RESOLVE,
                        )
                    }
                    PLog.i(
                        TAG,
                        "Spektrafilm tiled highlight reference: tiles=${meteringTiles.size} maximum=$maximum " +
                            "elapsed=${(System.nanoTime() - meteringStartNs) / 1_000_000}ms",
                    )
                    lut.copy(frameMaximum = maximum)
                }
            }

            val tiledShadowMatcher = if (config.includeHdrReference && config.enableHdrShadowMatch) {
                RawHdrReferenceMath.ShadowLevelMatcher()
            } else {
                null
            }
            fun sampleTileShadowMatch(tile: RawRenderTile) {
                val matcher = tiledShadowMatcher ?: return
                val working = tile.sourceWorking
                val core = tile.sourceCore
                val grid = RawHdrReferenceMath.SHADOW_MATCH_GRID_SIZE
                val sampleW = kotlin.math.round(core.width.toDouble() * grid / config.fullWidth.coerceAtLeast(1))
                    .toInt()
                    .coerceIn(1, grid)
                val sampleH = kotlin.math.round(core.height.toDouble() * grid / config.fullHeight.coerceAtLeast(1))
                    .toInt()
                    .coerceIn(1, grid)
                engineTonePass.sampleHdrShadowMatch(
                    input = tileToneInput(config, demosaicTextureId, working),
                    coordinateInput = null,
                    windowX = core.left - working.left,
                    windowY = core.top - working.top,
                    windowWidth = core.width,
                    windowHeight = core.height,
                    sampleWidth = sampleW,
                    sampleHeight = sampleH,
                    matcher = matcher,
                )
            }
            var sampledShadowMatchDuringMetering = false

            suspend fun meterFrame(longEdge: Int): FotufilmMeteringAccumulator? {
                val accumulator = FotufilmMeteringAccumulator(config.fullWidth, config.fullHeight, longEdge)
                val collectShadowMatch = tiledShadowMatcher != null && !sampledShadowMatchDuringMetering
                for (tile in config.tiles) {
                    currentCoroutineContext().ensureActive()
                    prepareTileSource(tile)
                    val working = tile.sourceWorking
                    val cells = engineTonePass.meterSceneTile(
                        input = tileToneInput(config, demosaicTextureId, working),
                        coreLeft = tile.sourceCore.left - working.left,
                        coreTop = tile.sourceCore.top - working.top,
                        coreWidth = tile.sourceCore.width,
                        coreHeight = tile.sourceCore.height,
                        cellSize = accumulator.cellSize,
                    ) ?: return null
                    accumulator.add(cells)
                    if (collectShadowMatch) {
                        sampleTileShadowMatch(tile)
                    }
                }
                if (collectShadowMatch) {
                    sampledShadowMatchDuringMetering = true
                }
                return accumulator
            }

            config.oppoFrame?.let { frame ->
                val meter = meterFrame(OppoMasterScene.METER_EDGE) ?: return null
                frame.scene = OppoMasterScene.measure(meter.image("oppo-tiles"))
            }

            // Fotufilm meters the whole frame before any tile develops (Auto Levels, Lab Scan,
            // regional tone): every tile's core is developed to the tone input once and folded
            // into a reduced whole-frame image, then the frame is built from it for all tiles.
            val tileFotufilm = config.fotufilm?.let { request ->
                val probe = FotufilmRuntime.buildFrame(
                    request.context, request.document, config.fullWidth, config.fullHeight,
                    measureFlareOnDevice = false,
                    bindsFilmGrain = false,
                )
                if (!probe.wantsSceneMetering && !probe.wantsFlareMean) {
                    request
                } else {
                    val meteringStartNs = System.nanoTime()
                    val accumulator = meterFrame(FotufilmToneStage.METERING_LONG_EDGE) ?: return null
                    val image = accumulator.image("tiles-${config.fullWidth}x${config.fullHeight}-$meteringStartNs")
                    PLog.i(
                        TAG,
                        "Fotufilm tiled metering: tiles=${config.tiles.size} image=${image.width}x${image.height} " +
                            "elapsed=${(System.nanoTime() - meteringStartNs) / 1_000_000}ms",
                    )
                    request.copy(metering = image)
                }
            }

            val tiledShadowMatchGain = tiledShadowMatcher?.let { matcher ->
                if (!sampledShadowMatchDuringMetering) {
                    for (tile in config.tiles) {
                        currentCoroutineContext().ensureActive()
                        prepareTileSource(tile)
                        sampleTileShadowMatch(tile)
                    }
                }
                matcher.solve()
            }

            var hdrTileSourceTextureId = 0

            suspend fun developWorkingTile(tile: RawRenderTile): Boolean {
                val working = tile.sourceWorking
                val workWidth = working.width
                val workHeight = working.height
                prepareTileSource(tile)
                val combinedOutput = renderCombinedPass(
                    metadata = config.metadata,
                    inputTextureId = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.profileTexture else demosaicTextureId,
                    dcpRenderPlan = config.activeDcpRenderPlan,
                    applyDcpHueSatMap = config.deferDcpHueSatUntilAfterPgtm,
                    profileExposureUniforms = config.profileExposureUniforms,
                    spectralFilmLut = tileSpektrafilm,
                    fotufilm = tileFotufilm,
                    hncsRenderPlan = config.hncsRenderPlan,
                    lumixRenderPlan = config.lumixRenderPlan,
                    canonRenderPlan = config.canonRenderPlan,
                    leicaRenderPlan = config.leicaRenderPlan,
                    oppoFrame = config.oppoFrame,
                    colorEngine = config.colorEngine,
                    outputWorkingColorSpace = config.engineWorkingColorSpace,
                    profileToEngineTransform = config.profileToEngineTransform,
                    shadowsHighlightsParams = config.shadowsHighlightsParams,
                    rawBlacksAdjustment = config.rawBlackPointCorrection,
                    rawWhitesAdjustment = config.rawWhitePointCorrection,
                    rawToneMappingParameters = config.rawToneMappingParameters,
                    monochromeCamToSrgb = config.monochromeCamToSrgb,
                    applyProfileGainTableMap = config.hasProfileGainTableMap,
                    globalOriginX = working.left,
                    globalOriginY = working.top,
                    fullImageWidth = config.fullWidth,
                    fullImageHeight = config.fullHeight,
                    viewportWidth = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.lowWidth else workWidth,
                    viewportHeight = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.lowHeight else workHeight,
                    globalWidth = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.globalWidth else workWidth,
                    globalHeight = if (mgcSharpen.guided.isPrepared) mgcSharpen.guided.globalHeight else workHeight,
                )
                if (combinedOutput == null) {
                    PLog.e(TAG, "Combined tile pass failed at tile=${tile.index}")
                    return false
                }
                setupSharpenFramebuffer(workWidth, workHeight)
                renderFinalSharpenPass(
                    metadata = config.metadata.copy(width = workWidth, height = workHeight),
                    sharpeningValue = config.sharpeningValue,
                    inputTextureId = combinedOutput.encodedTextureId,
                    finishResolution = config.outputGeometry.mgcFinishResolution,
                    traceFinish = tile.index == 0,
                )
                if (config.includeHdrReference) {
                    setupHdrReferenceFramebuffer(workWidth, workHeight)
                    renderHdrReferencePass(
                        metadata = config.metadata,
                        inputTextureId = demosaicTextureId,
                        dcpRenderPlan = config.activeDcpRenderPlan,
                        spectralFilmLut = tileSpektrafilm,
                        hncsRenderPlan = config.hncsRenderPlan,
                        lumixRenderPlan = config.lumixRenderPlan,
                        canonRenderPlan = config.canonRenderPlan,
                        leicaRenderPlan = config.leicaRenderPlan,
                        oppoFrame = config.oppoFrame,
                        colorEngine = config.colorEngine,
                        outputWorkingColorSpace = config.engineWorkingColorSpace,
                        profileToEngineTransform = config.profileToEngineTransform,
                        profileExposureUniforms = config.profileExposureUniforms,
                        enableShadowMatch = config.enableHdrShadowMatch,
                        shadowMatchGain = tiledShadowMatchGain,
                        rawToneMappingParameters = config.rawToneMappingParameters,
                        monochromeCamToSrgb = config.monochromeCamToSrgb,
                        applyProfileGainTableMap = config.hasProfileGainTableMap,
                        applyDcpHueSatMap = config.deferDcpHueSatUntilAfterPgtm,
                        globalOriginX = working.left,
                        globalOriginY = working.top,
                        fullImageWidth = config.fullWidth,
                        fullImageHeight = config.fullHeight,
                        viewportWidth = workWidth,
                        viewportHeight = workHeight,
                    )
                    hdrTileSourceTextureId = hdrReferenceTextureId
                    if (needsAdjustmentPass(
                            shadowsHighlightsParams = config.shadowsHighlightsParams,
                            rawBlacksAdjustment = config.rawBlackPointCorrection,
                            rawWhitesAdjustment = config.rawWhitePointCorrection,
                        )
                    ) {
                        setupAdjustmentFramebuffer(workWidth, workHeight)
                        if (renderAdjustmentPass(
                                inputTextureId = hdrReferenceTextureId,
                                shadowsHighlightsParams = config.shadowsHighlightsParams,
                                rawBlacksAdjustment = config.rawBlackPointCorrection,
                                rawWhitesAdjustment = config.rawWhitePointCorrection,
                                targetFramebufferId = adjustmentFramebufferId,
                                viewportWidth = workWidth,
                                viewportHeight = workHeight,
                            )
                        ) {
                            hdrTileSourceTextureId = adjustmentTextureId
                        }
                    }
                }
                return true
            }

            // A large optical apron can make distinct output cores share one source rectangle.
            // Keep those cores consecutive so they can read the same sharpened and HDR textures.
            val canReuseWorkingTile = tileSpektrafilm?.let { lut ->
                lut.graph?.let { graph ->
                    lut.tuning.cameraDiffusion.active || (graph.printing && lut.tuning.enlargerDiffusion.active)
                }
            } == true
            val outputTiles = if (canReuseWorkingTile) {
                config.tiles.groupBy { it.sourceWorking }.values.flatten()
            } else {
                config.tiles
            }
            var lastDevelopedWorking: RawTileRect? = null
            var developedWorkingTiles = 0
            val tileRenderingStartNs = System.nanoTime()
            setupOutputFramebuffer(maximumOutputWidth, maximumOutputHeight, useRgba8 = useRgba8SdrOutput)
            for (tile in outputTiles) {
                currentCoroutineContext().ensureActive()
                val tileStartNs = System.nanoTime()
                val scaledCore = config.outputGeometry.scaleRegion(tile.outputCore)
                val working = tile.sourceWorking
                val workWidth = working.width
                val workHeight = working.height
                val localSourceCore = Rect(
                    tile.sourceCore.left - working.left,
                    tile.sourceCore.top - working.top,
                    tile.sourceCore.right - working.left,
                    tile.sourceCore.bottom - working.top,
                )
                val localOutputBounds = localSourceCore.toOutputBounds(config.rotation)
                check(
                    localOutputBounds.width() == tile.outputCore.width &&
                        localOutputBounds.height() == tile.outputCore.height
                ) {
                    "RAW tile rotation mapping mismatch: output=${tile.outputCore} " +
                        "source=${tile.sourceCore}"
                }
                val developWorking = !canReuseWorkingTile || working != lastDevelopedWorking
                if (developWorking) {
                    if (!developWorkingTile(tile)) return null
                    lastDevelopedWorking = working
                    developedWorkingTiles++
                }

                if (config.includeHdrReference) {
                    renderOutputPass(
                        rotation = config.rotation,
                        width = workWidth,
                        height = workHeight,
                        bounds = localOutputBounds,
                        geometry = config.outputGeometry,
                        outputRegion = scaledCore,
                        sourceOriginX = working.left,
                        sourceOriginY = working.top,
                        sourceTextureId = hdrTileSourceTextureId,
                        unclampedLinearOutput = true,
                    )
                    val hdrTileBitmap = readTilePixels(
                        width = scaledCore.width,
                        height = scaledCore.height,
                        colorSpace = hdrColorSpace,
                        label = "HDR tile",
                    ) ?: return null
                    try {
                        hdrCanvas?.drawBitmap(
                            hdrTileBitmap,
                            scaledCore.left.toFloat(),
                            scaledCore.top.toFloat(),
                            copyPaint,
                        )
                    } finally {
                        hdrTileBitmap.recycle()
                    }
                }
                // MGC RAISR magnifies the tile itself. The working texture is in
                // source orientation, so the core is read back in source-local
                // coordinates and upscaled; the native chain adds the halo its
                // RAISR/refine/Polysharp stages need inside the tile and crops it again, then the
                // caller rotates the result into output orientation.
                val raisrTile: Bitmap? = if (config.outputGeometry.raisrUpsample) {
                    var upscaledTile: Bitmap? = null
                    raisrTransfer.read(
                        texture = sharpenTextureId,
                        width = workWidth,
                        height = workHeight,
                        capacityPixels = workWidth.toLong() * workHeight,
                        label = "raisrTile",
                    ) { rgba ->
                        upscaledTile = mgcRaisrUpscale.upscaleTile(
                            buffer = rgba,
                            tileWidth = workWidth,
                            tileHeight = workHeight,
                            coreLeft = localSourceCore.left,
                            coreTop = localSourceCore.top,
                            coreWidth = localSourceCore.width(),
                            coreHeight = localSourceCore.height(),
                            resampleRate = raisrResampleRate,
                            tuning = config.outputGeometry.superResolutionTuning,
                        )
                    }
                    val nativeTile = upscaledTile
                    if (nativeTile == null) {
                        PLog.e(TAG, "MGC RAISR produced no tile for ${localSourceCore}")
                        null
                    } else {
                        val orientedTile =
                            mgcRaisrUpscale.rotateForOutput(nativeTile, config.rotation)
                        if (orientedTile !== nativeTile) {
                            nativeTile.recycle()
                        }
                        // RAISR magnifies by exactly 2x, so the tile must land on
                        // its scaled core. With RAW digital-zoom resampling the
                        // 1x grid is the physical output size and the core is not
                        // exactly doubled; drawing it anyway would misplace pixels,
                        // so this tile falls back to Lanczos-3 instead.
                        if (orientedTile.width != scaledCore.width ||
                            orientedTile.height != scaledCore.height
                        ) {
                            PLog.e(
                                TAG,
                                "MGC RAISR tile is ${orientedTile.width}x${orientedTile.height} " +
                                    "but its scaled core is ${scaledCore.width}x${scaledCore.height}; " +
                                    "this tile falls back to Lanczos-3",
                            )
                            orientedTile.recycle()
                            null
                        } else {
                            orientedTile
                        }
                    }
                } else {
                    null
                }
                if (raisrTile != null) {
                    try {
                        sdrCanvas.drawBitmap(
                            raisrTile,
                            scaledCore.left.toFloat(),
                            scaledCore.top.toFloat(),
                            copyPaint,
                        )
                    } finally {
                        raisrTile.recycle()
                    }
                } else {
                renderOutputPass(
                    rotation = config.rotation,
                    width = workWidth,
                    height = workHeight,
                    bounds = localOutputBounds,
                    geometry = config.outputGeometry,
                    outputRegion = scaledCore,
                    sourceOriginX = working.left,
                    sourceOriginY = working.top,
                    sourceTextureId = sharpenTextureId,
                )
                val tileBitmap = readTilePixels(
                    width = scaledCore.width,
                    height = scaledCore.height,
                    colorSpace = workingColorSpace,
                    useRgba8 = useRgba8SdrOutput,
                ) ?: return null
                try {
                    sdrCanvas.drawBitmap(
                        tileBitmap,
                        scaledCore.left.toFloat(),
                        scaledCore.top.toFloat(),
                        copyPaint,
                    )
                } finally {
                    tileBitmap.recycle()
                }
                }
                GlesGpuScheduler.waitForGpuCheckpoint(TAG, "RAW tile ${tile.index + 1}")
                PLog.d(
                    TAG,
                    "RAW_TILE_DONE index=${tile.index + 1}/${config.tiles.size} " +
                        "output=${tile.outputCore} source=${tile.sourceCore} work=$working " +
                        "scaled=$scaledCore localCore=$localSourceCore " +
                        "developed=$developWorking " +
                        "upscale=${if (config.outputGeometry.raisrUpsample) "raisr" else "lanczos"} " +
                        "tookMs=${(System.nanoTime() - tileStartNs) / 1_000_000}",
                )
            }
            completed = true
            PLog.i(
                TAG,
                "RAW_TILE_COMPLETE tiles=${config.tiles.size} output=${outputWidth}x$outputHeight " +
                    "developedWorkingTiles=$developedWorkingTiles reusedCores=${config.tiles.size - developedWorkingTiles} " +
                    "elapsedMs=${(System.nanoTime() - tileRenderingStartNs) / 1_000_000}",
            )
            return RawTileBitmapResult(
                sdrBitmap = sdrBitmap,
                hdrReferenceBitmap = hdrBitmap,
            )
        } finally {
            releaseTiledRenderFramebuffers()
            if (!completed) {
                if (!sdrBitmap.isRecycled) sdrBitmap.recycle()
                hdrBitmap?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }

    private fun uploadRawTextureRegion(
        buffer: ByteBuffer,
        rowStride: Int,
        region: RawTileRect,
        samplesPerPixel: Int,
    ) {
        require(samplesPerPixel == 1 || samplesPerPixel == 3 || samplesPerPixel == 4)
        val bytesPerPixel = samplesPerPixel * Short.SIZE_BYTES
        require(rowStride >= region.right * bytesPerPixel && rowStride % bytesPerPixel == 0)
        val requiredLimit = (region.bottom - 1).toLong() * rowStride.toLong() +
            region.right.toLong() * bytesPerPixel
        require(requiredLimit <= buffer.limit().toLong()) {
            "RAW tile $region exceeds source buffer: required=$requiredLimit limit=${buffer.limit()}"
        }
        val byteOffset = region.top.toLong() * rowStride.toLong() +
            region.left.toLong() * bytesPerPixel
        val uploadBuffer = buffer.duplicate().order(ByteOrder.nativeOrder()).apply {
            position(byteOffset.toInt())
        }
        val internalFormat = when (samplesPerPixel) {
            4 -> GLES30.GL_RGBA16UI
            3 -> GLES30.GL_RGB16UI
            else -> GLES30.GL_R16UI
        }
        val format = when (samplesPerPixel) {
            4 -> GLES30.GL_RGBA_INTEGER
            3 -> GLES30.GL_RGB_INTEGER
            else -> GLES30.GL_RED_INTEGER
        }
        if (rawTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            rawTextureId = textures[0]
            rawTileTextureWidth = region.width
            rawTileTextureHeight = region.height
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTextureId)
            GLES30.glTexStorage2D(
                GLES30.GL_TEXTURE_2D,
                1,
                internalFormat,
                rawTileTextureWidth,
                rawTileTextureHeight,
            )
        }
        require(
            rawTileTextureWidth == region.width && rawTileTextureHeight == region.height
        ) {
            "RAW tile upload changed dimensions: texture=${rawTileTextureWidth}x" +
                "$rawTileTextureHeight region=${region.width}x${region.height}"
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glPixelStorei(
            GLES30.GL_UNPACK_ROW_LENGTH,
            rowStride / bytesPerPixel,
        )
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            0,
            0,
            region.width,
            region.height,
            format,
            GLES30.GL_UNSIGNED_SHORT,
            uploadBuffer,
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        checkGlError("uploadRawTextureRegion")
    }

    private fun readTilePixels(
        width: Int,
        height: Int,
        colorSpace: android.graphics.ColorSpace,
        label: String = "SDR tile",
        useRgba8: Boolean = false,
    ): Bitmap? = readPixels(width, height, colorSpace, label, useRgba8 = useRgba8)?.apply {
        density = Bitmap.DENSITY_NONE
    }

    private fun releaseTiledRenderFramebuffers() {
        mgcDenoise.clearPool()
        mgcSharpen.releaseBuffers()
        raisrTransfer.releaseBuffers()
        vgnDemosaicAlgorithm.setTileTexturePoolingEnabled(false)
        sabreResolveDemosaicAlgorithm.setTileTexturePoolingEnabled(false)
        if (rawTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
            rawTextureId = 0
        }
        rawTileTextureWidth = 0
        rawTileTextureHeight = 0
        releaseFullResFramebuffers()
        releaseMgcDenoiseTarget()
        releaseHdrReferenceFramebuffer()
        releaseCombinedAndToneFramebuffers()
        releaseSharpenFramebuffer()
        releaseOutputFramebuffer()
        releaseOutputTransfers()
        outputTextureIsRgba8 = false
        checkGlError("releaseTiledRenderFramebuffers")
    }

    private fun releaseLinearOutputFramebuffer() {
        if (linearOutputTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(linearOutputTextureId), 0)
            linearOutputTextureId = 0
        }
        if (linearOutputFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(linearOutputFramebufferId), 0)
            linearOutputFramebufferId = 0
        }
    }

    private fun releaseFullResFramebuffers() {
        if (demosaicTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(demosaicTextureId), 0)
            demosaicTextureId = 0
        }
        if (demosaicFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(demosaicFramebufferId), 0)
            demosaicFramebufferId = 0
        }
        releaseLinearOutputFramebuffer()
        demosaicWidth = 0
        demosaicHeight = 0
    }

    private fun releaseCombinedAndToneFramebuffers() {
        if (combinedTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(combinedTextureId), 0)
        if (combinedFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(combinedFramebufferId), 0)
        }
        combinedTextureId = 0
        combinedFramebufferId = 0
        combinedWidth = 0
        combinedHeight = 0

        if (engineToneTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(engineToneTextureId), 0)
        if (engineToneFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(engineToneFramebufferId), 0)
        }
        engineToneTextureId = 0
        engineToneFramebufferId = 0
        engineToneWidth = 0
        engineToneHeight = 0

        if (adjustmentTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(adjustmentTextureId), 0)
        if (adjustmentFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(adjustmentFramebufferId), 0)
        }
        adjustmentTextureId = 0
        adjustmentFramebufferId = 0
        adjustmentWidth = 0
        adjustmentHeight = 0
    }

    private fun releaseOutputTransfers() {
        outputTransfer.releaseBuffers()
        outputRgba8Transfer.releaseBuffers()
        outputTransferAvailable = false
        outputRgba8TransferAvailable = false
    }

    private fun generateProfileGainTableMapOnGpu(
        mode: DngPhotonProfileGainTableAlgorithm.Mode,
        context: Context,
        linearRgbTextureId: Int,
        width: Int,
        height: Int,
        linearRgbTextureWidth: Int = width,
        linearRgbTextureHeight: Int = height,
        metadata: RawMetadata,
        statsBounds: Rect?,
        rendererBaselineExposureEv: Float,
        colorCorrectionMatrix: FloatArray,
        hdrNetMaxRatio: Float = RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO,
        savedExposureOverride: Pair<Float, Float>? = null,
        warpRectilinear: FloatArray? = null,
        captureCfaMeter: RawCaptureCfaMeter? = null,
        googleLtmDehazeOptions: RawGoogleLtmDehazeOptions,
    ): DngPhotonProfileGainTableAlgorithm.Output? {
        return profileGainTableAlgorithm.execute(
            DngPhotonProfileGainTableAlgorithm.Input(
                mode = mode,
                context = context,
                linearRgbTextureId = linearRgbTextureId,
                width = width,
                height = height,
                linearRgbTextureWidth = linearRgbTextureWidth,
                linearRgbTextureHeight = linearRgbTextureHeight,
                metadata = metadata,
                statsBounds = statsBounds,
                rendererBaselineExposureEv = rendererBaselineExposureEv,
                hdrNetMaxRatio = hdrNetMaxRatio,
                savedExposureOverride = savedExposureOverride,
                captureCfaMeter = captureCfaMeter,
                googleLtmDehazeOptions = googleLtmDehazeOptions,
                colorCorrectionMatrix = colorCorrectionMatrix,
                warpRectilinear = warpRectilinear,
                installProfileGainTableTexture = ::installProfileGainTableTexture,
                isNoOpWarp = ::isNoOpWarpRectilinear,
            ),
        )
    }

    private fun calculateOutputSourceBounds(
        width: Int,
        height: Int,
        aspectRatio: AspectRatio?,
        cropRegion: Rect?,
        metadataDefaultCrop: Rect?
    ): Rect {
        return RawDefaultCropOverride.resolveOutputSourceBounds(
            width = width,
            height = height,
            aspectRatio = aspectRatio,
            userCrop = cropRegion,
            metadataDefaultCrop = metadataDefaultCrop,
        )
    }

    private fun Rect.toOutputBounds(rotation: Int): Rect {
        return if (rotation == 90 || rotation == 270) {
            Rect(top, left, bottom, right)
        } else {
            Rect(this)
        }
    }

    private fun sanitizeDngDefaultCrop(crop: IntArray?, width: Int, height: Int): Rect? {
        if (crop == null || crop.size != 4) return null
        return RawDefaultCropOverride.sanitizeCropWithinImage(
            crop = Rect(crop[0], crop[1], crop[2], crop[3]),
            width = width,
            height = height
        )
    }

    private suspend fun initializeOnGlThread(): Boolean = withContext(glDispatcher) {
        initialize()
    }

    /**
     * 初始化 EGL 环境
     */
    fun initialize(): Boolean {
        if (isInitialized) return true

        try {
            val initializeStart = System.currentTimeMillis()
            // 获取 EGL Display
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                PLog.e(TAG, "Unable to get EGL display")
                return false
            }

            // 初始化 EGL
            val version = IntArray(2)
            val eglInitialized = EGL14.eglInitialize(eglDisplay, version, 0, version, 1)
            if (!eglInitialized) {
                PLog.e(TAG, "Unable to initialize EGL")
                return false
            }

            val eglExtensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS).orEmpty()
            val supportsLowPriorityContext =
                eglExtensions.split(' ').contains("EGL_IMG_context_priority")

            // 配置属性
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
            val configChosen = EGL14.eglChooseConfig(
                eglDisplay,
                configAttribs,
                0,
                configs,
                0,
                1,
                numConfigs,
                0
            )
            if (!configChosen) {
                PLog.e(TAG, "Unable to choose EGL config")
                return false
            }

            val config = configs[0] ?: return false

            // 创建 EGL Context (ES 3.0)
            val normalContextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE
            )
            val lowPriorityContextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL_CONTEXT_PRIORITY_LEVEL_IMG, EGL_CONTEXT_PRIORITY_LOW_IMG,
                EGL14.EGL_NONE
            )
            val contextAttribs = if (supportsLowPriorityContext) {
                lowPriorityContextAttribs
            } else {
                normalContextAttribs
            }
            eglContext = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT && supportsLowPriorityContext) {
                val eglError = EGL14.eglGetError()
                PLog.w(
                    TAG,
                    "Low-priority EGL context unavailable, falling back to normal priority: error=$eglError"
                )
                eglContext = EGL14.eglCreateContext(
                    eglDisplay,
                    config,
                    EGL14.EGL_NO_CONTEXT,
                    normalContextAttribs,
                    0
                )
            }
            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                PLog.e(TAG, "Unable to create EGL context")
                return false
            }

            // 创建 PBuffer Surface（1x1 占位，实际使用 FBO）
            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
            )
            eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, config, surfaceAttribs, 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                PLog.e(TAG, "Unable to create EGL surface")
                return false
            }

            // 激活上下文
            val madeCurrent = EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            if (!madeCurrent) {
                PLog.e(TAG, "Unable to make EGL current")
                return false
            }

            if (!logGlResourceLimits()) {
                return false
            }

            // 创建静默遮挡图
            dummyShadingTextureId = createDummyShadingTexture()

            isInitialized = true
            PLog.d(TAG, "RawDemosaicProcessor initialized, took=${System.currentTimeMillis() - initializeStart}ms")
            return true

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to initialize", e)
            return false
        }
    }

    private fun ensureStandardBayerDemosaicPrograms(algorithm: RawDemosaicAlgorithm): Boolean = when (algorithm) {
        RawDemosaicAlgorithm.SABRE_RESOLVE -> sabreResolveDemosaicAlgorithm.initialize()
        RawDemosaicAlgorithm.VGN -> vgnDemosaicAlgorithm.initialize()
    }

    private fun ensureQuadReconstructionPrograms(): Boolean {
        return quadBayerReconstruction.initialize()
    }

    private fun ensureMgcDenoiseTarget(width: Int, height: Int): Int {
        if (mgcDenoiseTargetTextureId != 0 &&
            mgcDenoiseTargetWidth == width && mgcDenoiseTargetHeight == height
        ) {
            return mgcDenoiseTargetTextureId
        }
        releaseMgcDenoiseTarget()
        mgcDenoiseTargetTextureId = MgcGlesSurfaces.texture(
            GLES30.GL_RGBA16F, width, height, "MGC user denoise target",
        )
        mgcDenoiseTargetWidth = width
        mgcDenoiseTargetHeight = height
        return mgcDenoiseTargetTextureId
    }

    private fun releaseMgcDenoiseTarget() {
        MgcGlesSurfaces.deleteTextures(mgcDenoiseTargetTextureId)
        mgcDenoiseTargetTextureId = 0
        mgcDenoiseTargetWidth = 0
        mgcDenoiseTargetHeight = 0
    }

    /**
     * Executes the extracted non-AI MGC chroma pyramid and/or Pecan luma stage.
     *
     * Camera RGB is already lens-shading corrected by demosaic. The LSC grid is
     * consumed by the denoise strength map. Chroma and luma retain independent user switches.
     */
    private fun renderMgcUserAdjustmentDenoise(
        context: Context,
        sourceTextureId: Int,
        width: Int,
        height: Int,
        metadata: RawMetadata,
        sourceIsBayer: Boolean,
        isMergedCapture: Boolean = false,
        demosaicNoiseTransfer: DemosaicNoiseTransfer?,
        denoiseValue: Float?,
        chromaDenoiseValue: Float?,
        globalOriginX: Int,
        globalOriginY: Int,
        fullImageWidth: Int,
        fullImageHeight: Int,
        onEffectiveDenoiseSnr: ((Float) -> Unit)? = null,
    ): Int {
        val lumaStrength = DenoiseStrength.clamp(denoiseValue)
        val chromaStrength = DenoiseStrength.clamp(chromaDenoiseValue)
        val lumaEnabled = lumaStrength > 0f
        val chromaEnabled = chromaStrength > 0f
        val enabled = lumaEnabled || chromaEnabled
        if (!enabled || width * height < 2) {
            return sourceTextureId
        }
        // withMgcRenderTuning() evaluates the source's noise model (its own, or the app's
        // calibrated fallback profile when it carries none) at its measured green signal; a merged capture restores
        // the SNR its merge produced. MGC is the only RAW denoiser: without an SNR coordinate
        // the tuning curve cannot be indexed and the source is rendered undenoised.
        val tuningSnr = metadata.mgcDenoiseTuningSnr ?: run {
            PLog.w(
                TAG,
                "MGC RAW denoise has no tuning SNR: layout=${metadata.noiseProfileLayout} " +
                    "frames=${metadata.frameCount}",
            )
            return sourceTextureId
        }
        val useSabreMultiFramePass = !sourceIsBayer && isMergedCapture
        val denoisePass = if (useSabreMultiFramePass) {
            MgcFullResolutionDenoise.Pass.SABRE_DEFAULT
        } else {
            MgcFullResolutionDenoise.Pass.USER_ADJUSTMENT
        }
        val observedStackNoise = if (
            useSabreMultiFramePass &&
            width == fullImageWidth &&
            height == fullImageHeight &&
            metadata.resolvedPhotonImagingTuning.noiseModel.stackDenoiseNoiseSource ==
            PhotonStackDenoiseNoiseSource.OBSERVED
        ) {
            runCatching {
                mgcDenoise.observeRawStackNoise(
                    source = sourceTextureId,
                    width = width,
                    height = height,
                    metadata = metadata,
                    timing = MgcDenoiseTiming(false),
                )
            }.onFailure { error ->
                PLog.w(TAG, "MGC multi-frame RAW denoise could not measure merged noise", error)
            }.getOrNull()
        } else null
        val effectiveSnr = if (useSabreMultiFramePass) observedStackNoise?.snr ?: tuningSnr else tuningSnr
        onEffectiveDenoiseSnr?.invoke(effectiveSnr)
        val useLscStrength = hasValidLensShadingMap(metadata)
        val denoiseStartNs = System.nanoTime()
        val denoiseConfig = MgcFullResolutionDenoise.prepareRawGpuDenoiseConfig(
            fullWidth = fullImageWidth,
            fullHeight = fullImageHeight,
            metadata = metadata,
            sourceIsBayer = sourceIsBayer,
            preparedYuvNoiseModel = demosaicNoiseTransfer,
            applyLensShadingToDenoiseStrength = useLscStrength,
            tuningSnr = tuningSnr,
            pass = denoisePass,
            lumaStrengthScale = lumaStrength,
            chromaStrengthScale = chromaStrength,
            observedStackNoise = observedStackNoise,
        ) ?: return sourceTextureId
        val targetTextureId = ensureMgcDenoiseTarget(width, height)
        mgcDenoise.render(
            source = sourceTextureId,
            target = targetTextureId,
            width = width,
            height = height,
            globalOriginX = globalOriginX,
            globalOriginY = globalOriginY,
            fullWidth = fullImageWidth,
            fullHeight = fullImageHeight,
            config = denoiseConfig,
        )
        val denoiseMs = (System.nanoTime() - denoiseStartNs) / 1_000_000L
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        checkGlError("MGC denoise output RGB")
        PLog.d(
            TAG,
            "MGC GPU denoise timing size=${width}x$height " +
                "pass=${denoisePass.name} " +
                "luma=$lumaEnabled($lumaStrength) " +
                "chroma=$chromaEnabled($chromaStrength) " +
                "noiseTransfer=${demosaicNoiseTransfer?.let {
                    if (RawMetadata.isQuadBayer(metadata.cfaPattern)) {
                        "QUAD_BAYER_SABRE"
                    } else {
                        "STANDARD_BAYER"
                    }
                } ?: "identity"} " +
                "strengthMap=${metadata.mgcSpatialStrengthMap?.let { "${it.width}x${it.height}" } ?: "none"} " +
                "lscStrength=${lensShadingLogString(metadata)} " +
                "denoiseMs=$denoiseMs",
        )
        return targetTextureId
    }

    private fun renderWarpRectilinearPass(
        sourceTextureId: Int,
        targetFramebufferId: Int,
        width: Int,
        height: Int,
        parameters: FloatArray,
    ): Boolean {
        return warpRectilinearPass.render(
            RawWarpRectilinearPass.Input(
                textureId = sourceTextureId,
                targetFramebufferId = targetFramebufferId,
                targetTextureId = linearOutputTextureId,
                width = width,
                height = height,
                parameters = parameters,
            ),
        ) != null
    }

    private fun isNoOpWarpRectilinear(parameters: FloatArray): Boolean =
        DngWarpRectilinear.isNoOp(parameters)

    private fun filterApplicableWarpRectilinear(
        warps: FloatArray?,
        flags: IntArray?,
        width: Int,
        height: Int,
        outputSourceBounds: Rect,
    ): FloatArray? {
        if (warps == null || warps.isEmpty()) return null
        if (warps.size % DngWarpRectilinear.RECORD_SIZE != 0) {
            PLog.w(TAG, "Ignoring malformed DNG WarpRectilinear array size=${warps.size}")
            return null
        }
        val opcodeCount = warps.size / DngWarpRectilinear.RECORD_SIZE
        if (flags != null && flags.size != opcodeCount) {
            PLog.w(
                TAG,
                "DNG WarpRectilinear flags count=${flags.size} does not match opcodes=$opcodeCount",
            )
        }

        val applicable = ArrayList<Float>(warps.size)
        for (opcodeIndex in 0 until opcodeCount) {
            val offset = opcodeIndex * DngWarpRectilinear.RECORD_SIZE
            val parameters = warps.copyOfRange(offset, offset + DngWarpRectilinear.RECORD_SIZE)
            if (isNoOpWarpRectilinear(parameters)) {
                PLog.d(TAG, "Skipping no-op DNG WarpRectilinear")
                continue
            }
            val opcodeFlags = flags?.getOrNull(opcodeIndex) ?: 0
            val decision = DngWarpRectilinear.decide(
                parameters = parameters,
                flags = opcodeFlags,
                width = width,
                height = height,
                left = outputSourceBounds.left,
                top = outputSourceBounds.top,
                right = outputSourceBounds.right,
                bottom = outputSourceBounds.bottom,
            )
            when (decision.rejection) {
                DngWarpRectilinear.Rejection.NONE -> {
                    parameters.forEach(applicable::add)
                }
                DngWarpRectilinear.Rejection.MALFORMED_OR_UNSAFE -> {
                    PLog.w(
                        TAG,
                        "Skipping malformed or numerically unsafe DNG WarpRectilinear " +
                            "flags=$opcodeFlags parameters=${parameters.contentToString()}",
                    )
                }
                DngWarpRectilinear.Rejection.OPTIONAL_REQUIRES_EDGE_CLAMPING -> {
                    PLog.w(
                        TAG,
                        "Skipping optional DNG WarpRectilinear without source coverage for " +
                            "DefaultCrop=$outputSourceBounds; applying it would repeat edge pixels. " +
                            "parameters=${parameters.contentToString()}",
                    )
                }
            }
        }
        return applicable.takeIf { it.isNotEmpty() }?.toFloatArray()
    }

    private fun roundUp(value: Int, multiple: Int): Int {
        return ((value + multiple - 1) / multiple) * multiple
    }

    private fun resolveDenoiseProfileNoiseModel(
        metadata: RawMetadata,
        fallbackGain: Float
    ): Pair<Float, Float> {
        val greenProfile = RawMetadata.greenNoiseProfile(
            metadata.channelNoiseProfile,
            metadata.cfaPattern,
            metadata.noiseProfileLayout,
        )
        val averageProfile = averageLegacyNoiseProfile(metadata.channelNoiseProfile)
        var slope = greenProfile[0].takeIf { it > 0f }
            ?: averageProfile[0]
        var offset = greenProfile[1].takeIf { it > 0f }
            ?: averageProfile[1]

        if (!slope.isFinite() || slope <= 0f) {
            slope = 1E-4f * fallbackGain
        }
        if (!offset.isFinite() || offset <= 0f) {
            offset = 4.5E-7f * sqrt(fallbackGain)
        }

        // An average of N registered RAW frames reduces both Poisson and read variance by N.
        val frameNoiseScale = 1f / metadata.frameCount.coerceAtLeast(1).toFloat()
        return (slope * frameNoiseScale).coerceAtLeast(1e-10f) to
            (offset * frameNoiseScale).coerceAtLeast(1e-10f)
    }

    private data class ChromaDenoiseNoiseModel(
        val redSlope: Float,
        val redOffset: Float,
        val greenSlope: Float,
        val greenOffset: Float,
        val blueSlope: Float,
        val blueOffset: Float
    )

    private fun resolveChromaDenoiseNoiseModel(
        metadata: RawMetadata,
        fallbackGain: Float
    ): ChromaDenoiseNoiseModel {
        val redBlueProfile = RawMetadata.redBlueNoiseProfile(
            metadata.channelNoiseProfile,
            metadata.cfaPattern,
            metadata.noiseProfileLayout,
        )
        val averageProfile = averageLegacyNoiseProfile(metadata.channelNoiseProfile)
        val fallbackSlope = averageProfile[0]
            .takeIf { it.isFinite() && it > 0f }
            ?: (1E-4f * fallbackGain)
        val fallbackOffset = averageProfile[1]
            .takeIf { it.isFinite() && it > 0f }
            ?: (4.5E-7f * sqrt(fallbackGain))

        fun coefficient(index: Int, fallback: Float): Float {
            return redBlueProfile.getOrElse(index) { 0f }
                .takeIf { it.isFinite() && it > 0f }
                ?: fallback
        }

        val (greenSlope, greenOffset) =
            resolveDenoiseProfileNoiseModel(metadata, fallbackGain)
        val frameNoiseScale = 1f / metadata.frameCount.coerceAtLeast(1).toFloat()
        return ChromaDenoiseNoiseModel(
            redSlope =
                (coefficient(0, fallbackSlope) * frameNoiseScale)
                    .coerceAtLeast(1e-10f),
            redOffset =
                (coefficient(1, fallbackOffset) * frameNoiseScale)
                    .coerceAtLeast(1e-10f),
            greenSlope = greenSlope,
            greenOffset = greenOffset,
            blueSlope =
                (coefficient(2, fallbackSlope) * frameNoiseScale)
                    .coerceAtLeast(1e-10f),
            blueOffset =
                (coefficient(3, fallbackOffset) * frameNoiseScale)
                    .coerceAtLeast(1e-10f)
        )
    }

    /** Scalar fallback kept local to the legacy darktable-style denoise path. */
    private fun averageLegacyNoiseProfile(channelNoiseProfile: FloatArray): FloatArray {
        var sumShot = 0.0
        var sumRead = 0.0
        var count = 0
        var index = 0
        while (index + 1 < channelNoiseProfile.size) {
            val shot = channelNoiseProfile[index]
                .takeIf { it.isFinite() && it >= 0f } ?: 0f
            val read = channelNoiseProfile[index + 1]
                .takeIf { it.isFinite() && it >= 0f } ?: 0f
            if (shot > 0f || read > 0f) {
                sumShot += shot
                sumRead += read
                count++
            }
            index += 2
        }
        return if (count > 0) {
            floatArrayOf((sumShot / count).toFloat(), (sumRead / count).toFloat())
        } else {
            floatArrayOf(0f, 0f)
        }
    }

    private fun dhtSetCommonUniforms(program: Int, metadata: RawMetadata) {
        val loc = GLES30.glGetUniformLocation(program, "uImageSize")
        if (loc >= 0) GLES30.glUniform2f(loc, metadata.width.toFloat(), metadata.height.toFloat())
        val cfaLoc = GLES30.glGetUniformLocation(program, "uCfaPattern")
        if (cfaLoc >= 0) GLES30.glUniform1i(cfaLoc, metadata.cfaPattern)
        val tmLoc = GLES30.glGetUniformLocation(program, "uTexMatrix")
        if (tmLoc >= 0) {
            val id = FloatArray(16); GlMatrix.setIdentityM(id, 0)
            GLES30.glUniformMatrix4fv(tmLoc, 1, false, id, 0)
        }
    }

    /**
     * 从 ByteBuffer 上传 RAW 数据到纹理
     */
    private fun uploadRawTextureFromBuffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int
    ) {
        if (rawTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            rawTextureId = textures[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTextureId)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        // 确保 buffer 位置从 0 开始
        buffer.position(0)

        // 关键优化：使用 GL_UNPACK_ROW_LENGTH 处理 padding
        val bytesPerPixel = 2 // 16-bit single-channel Bayer
        val rowLength = rowStride / bytesPerPixel

        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rowLength)

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_R16UI,
            width,
            height,
            0,
            GLES30.GL_RED_INTEGER,
            GLES30.GL_UNSIGNED_SHORT,
            buffer
        )

        // 恢复默认设置
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)

        checkGlError("uploadRawTextureFromBuffer")
    }

    private fun uploadLinearRawRgbTextureFromBuffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        samplesPerPixel: Int,
    ) {
        require(samplesPerPixel == 3 || samplesPerPixel == 4) {
            "LinearRaw upload requires RGB or RGBX input, got samplesPerPixel=$samplesPerPixel"
        }
        // LinearRaw may be consumed through glBindImageTexture. Recreate it because immutable
        // texture storage cannot be resized or have its internal format changed in place.
        if (rawTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
        }
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        rawTextureId = textures[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        buffer.position(0)
        val bytesPerPixel = samplesPerPixel * Short.SIZE_BYTES
        val rowLength = rowStride / bytesPerPixel
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rowLength)
        // Only the combinations listed by the ES texture-upload table are legal. RGB16UI is
        // expanded into image-load-compatible RGBA16UI later by an integer-only compute pass.
        val internalFormat = if (samplesPerPixel == 4) GLES30.GL_RGBA16UI else GLES30.GL_RGB16UI
        val format = if (samplesPerPixel == 4) GLES30.GL_RGBA_INTEGER else GLES30.GL_RGB_INTEGER
        GLES30.glTexStorage2D(
            GLES30.GL_TEXTURE_2D,
            1,
            internalFormat,
            width,
            height,
        )
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            0,
            0,
            width,
            height,
            format,
            GLES30.GL_UNSIGNED_SHORT,
            buffer
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        checkGlError("uploadLinearRawRgbTextureFromBuffer samplesPerPixel=$samplesPerPixel")
    }

    private fun renderLinearRawRgbToTexture(
        sourceTextureId: Int,
        sourceSamplesPerPixel: Int,
        targetTextureId: Int,
        width: Int,
        height: Int
    ) {
        require(sourceSamplesPerPixel == 3 || sourceSamplesPerPixel == 4) {
            "LinearRaw rendering requires RGB or RGBA, got $sourceSamplesPerPixel samples"
        }
        if (sourceSamplesPerPixel == 4) {
            checkNotNull(
                linearUintToFloatPass.render(
                    RawLinearUintToFloatPass.Input(
                        textureId = sourceTextureId,
                        targetTextureId = targetTextureId,
                        outputY = 0,
                        rowCount = height,
                        width = width,
                        waitForCpuReuse = false,
                        label = "LinearRaw RGBA16UI to RGBA16F ${width}x$height",
                    ),
                ),
            ) { "Linear RAW uint-to-float pass failed" }
            return
        }

        val expansionHeight = minOf(height, LINEAR_RAW_RGB_EXPANSION_ROWS)
        val expandedTexture = IntArray(1)
        GLES30.glGenTextures(1, expandedTexture, 0)
        val expandedTextureId = expandedTexture[0]
        try {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, expandedTextureId)
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MIN_FILTER,
                GLES30.GL_NEAREST,
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_MAG_FILTER,
                GLES30.GL_NEAREST,
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_S,
                GLES30.GL_CLAMP_TO_EDGE,
            )
            GLES30.glTexParameteri(
                GLES30.GL_TEXTURE_2D,
                GLES30.GL_TEXTURE_WRAP_T,
                GLES30.GL_CLAMP_TO_EDGE,
            )
            GLES30.glTexStorage2D(
                GLES30.GL_TEXTURE_2D,
                1,
                GLES30.GL_RGBA16UI,
                width,
                expansionHeight,
            )

            var sourceY = 0
            while (sourceY < height) {
                val rowCount = minOf(expansionHeight, height - sourceY)
                checkNotNull(
                    linearRgbExpandPass.render(
                        RawLinearRgbExpandPass.Input(
                            textureId = sourceTextureId,
                            targetTextureId = expandedTextureId,
                            sourceY = sourceY,
                            rowCount = rowCount,
                            width = width,
                        ),
                    ),
                ) { "Linear RAW RGB expansion pass failed" }
                checkNotNull(
                    linearUintToFloatPass.render(
                        RawLinearUintToFloatPass.Input(
                            textureId = expandedTextureId,
                            targetTextureId = targetTextureId,
                            outputY = sourceY,
                            rowCount = rowCount,
                            width = width,
                            waitForCpuReuse = true,
                            label =
                                "LinearRaw RGB16UI to RGBA16F rows=$sourceY..${sourceY + rowCount}",
                        ),
                    ),
                ) { "Linear RAW uint-to-float pass failed" }
                sourceY += rowCount
            }
        } finally {
            GLES31.glBindImageTexture(
                0,
                0,
                0,
                false,
                0,
                GLES31.GL_READ_ONLY,
                GLES31.GL_RGBA16UI,
            )
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glDeleteTextures(1, expandedTexture, 0)
        }
    }

    private fun createNormalizedLinearRawTexture(width: Int, height: Int): Int {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        val texture = textures[0]
        check(texture != 0) { "Unable to allocate normalized LinearRaw output texture" }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_NEAREST,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_NEAREST,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexStorage2D(
            GLES30.GL_TEXTURE_2D,
            1,
            GLES30.GL_RGBA16UI,
            width,
            height,
        )
        checkGlError("allocate normalized LinearRaw ${width}x$height")
        return texture
    }

    private fun renderLinearRawFloatToUint(
        sourceTextureId: Int,
        targetTextureId: Int,
        width: Int,
        height: Int,
    ) {
        checkNotNull(
            linearFloatToUintPass.render(
                RawLinearFloatToUintPass.Input(
                    textureId = sourceTextureId,
                    targetTextureId = targetTextureId,
                    width = width,
                    height = height,
                ),
            ),
        ) { "Linear RAW float-to-uint pass failed" }
    }

    internal fun createFramebufferForTexture(textureId: Int, label: String): Int {
        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        val framebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            textureId,
            0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            throw IllegalStateException("$label framebuffer incomplete: $status")
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        checkGlError("createFramebufferForTexture $label")
        return framebufferId
    }

    internal fun deleteTextureAndFramebuffer(textureId: Int, framebufferId: Int) {
        if (textureId != 0) GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
        if (framebufferId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(framebufferId), 0)
    }

    /**
     * 上传 RAW 数据到纹理（从 Image 对象）
     *
     * RAW_SENSOR 格式通常是 16 位（或 10/12 位打包为 16 位）的单通道数据
     */
    private fun uploadRawTexture(image: Image, width: Int, height: Int, rowStride: Int) {
        if (rawTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            rawTextureId = textures[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTextureId)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        // 获取 RAW 数据
        val plane = image.planes[0]
        val buffer = plane.buffer
        buffer.position(0)

        // 关键优化：使用 GL_UNPACK_ROW_LENGTH 处理 padding，避免 CPU 逐行复制
        val bytesPerPixel = 2 // 16-bit
        val rowLength = rowStride / bytesPerPixel

        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, rowLength)

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_R16UI,
            width,
            height,
            0,
            GLES30.GL_RED_INTEGER,
            GLES30.GL_UNSIGNED_SHORT,
            buffer
        )

        // 恢复默认设置
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)

        checkGlError("uploadRawTexture")
    }

    private fun uploadLensShadingTexture(metadata: RawMetadata) {
        if (metadata.lensShadingMap == null) return

        if (lensShadingTextureId == 0) {
            val textures = IntArray(1)
            GLES30.glGenTextures(1, textures, 0)
            lensShadingTextureId = textures[0]
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lensShadingTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        val buffer = ByteBuffer.allocateDirect(metadata.lensShadingMap.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buffer.put(metadata.lensShadingMap)
        buffer.position(0)

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA32F,
            metadata.lensShadingMapWidth, metadata.lensShadingMapHeight, 0,
            GLES30.GL_RGBA, GLES30.GL_FLOAT, buffer
        )
    }

    private fun hasValidLensShadingMap(metadata: RawMetadata): Boolean {
        val map = metadata.lensShadingMap ?: return false
        val width = metadata.lensShadingMapWidth
        val height = metadata.lensShadingMapHeight
        return width > 0 && height > 0 && map.size >= width * height * 4
    }

    private fun lensShadingLogString(metadata: RawMetadata): String {
        if (!hasValidLensShadingMap(metadata)) return "none"
        val grid = metadata.lensShadingMapGrid
        return when {
            grid != null && grid.size >= 8 -> {
                "${metadata.lensShadingMapWidth}x${metadata.lensShadingMapHeight},dng," +
                        "bounds=${grid[4]},${grid[5]},${grid[6]},${grid[7]}"
            }
            grid != null && grid.size >= 4 -> {
                "${metadata.lensShadingMapWidth}x${metadata.lensShadingMapHeight},dng"
            }
            else -> {
                "${metadata.lensShadingMapWidth}x${metadata.lensShadingMapHeight},camera2"
            }
        }
    }



    /** Consume the classic Sabre merged model once, without reference-model or frame-count scaling. */
    private fun sabreOutputNoiseMetadata(metadata: RawMetadata): RawMetadata {
        val read = checkNotNull(metadata.mgcDenoiseReadNoise)
        val shot = checkNotNull(metadata.mgcDenoiseShotNoise)
        val correlation = checkNotNull(metadata.mgcDenoiseCorrelation)
        check(read.size == 3 && shot.size == 3 && correlation.size == 128)
        check(read.all { it.isFinite() && it >= 0f } &&
            shot.all { it.isFinite() && it >= 0f } &&
            correlation.all { it.isFinite() && it >= 0f })
        PLog.i(
            TAG,
            "MGC Sabre default denoise noise source=classic-merged-model " +
                "captureFrames=${metadata.frameCount} " +
                "read=${read.contentToString()} shot=${shot.contentToString()}",
        )
        return metadata.copy(frameCount = 1)
    }

    private fun runStandardBayerDemosaic(
        algorithm: RawDemosaicAlgorithm,
        metadata: RawMetadata,
        width: Int,
        height: Int,
        highlightReconstructionEnabled: Boolean,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        rawInputTextureId: Int = rawTextureId,
        linearOutputTargetTextureId: Int = linearOutputTextureId,
        outputTargetTextureId: Int = demosaicTextureId,
        monochromeLumaPriority: Boolean = false,
        monochromeWeights: FloatArray = MonochromeOpticalFilter.DEFAULT.weights,
    ) {
        when (algorithm) {
            RawDemosaicAlgorithm.SABRE_RESOLVE -> runStandardBayerSabreResolveDemosaic(
                metadata = metadata,
                width = width,
                height = height,
                highlightReconstructionEnabled = highlightReconstructionEnabled,
                globalOriginX = globalOriginX,
                globalOriginY = globalOriginY,
                rawInputTextureId = rawInputTextureId,
                outputTargetTextureId = outputTargetTextureId,
                monochromeLumaPriority = monochromeLumaPriority,
                monochromeWeights = monochromeWeights,
            )
            RawDemosaicAlgorithm.VGN -> runStandardBayerVgnDemosaic(
                metadata = metadata,
                width = width,
                height = height,
                highlightReconstructionEnabled = highlightReconstructionEnabled,
                globalOriginX = globalOriginX,
                globalOriginY = globalOriginY,
                rawInputTextureId = rawInputTextureId,
                linearOutputTargetTextureId = linearOutputTargetTextureId,
                outputTargetTextureId = outputTargetTextureId,
            )
        }
    }

    private fun runStandardBayerSabreResolveDemosaic(
        metadata: RawMetadata,
        width: Int,
        height: Int,
        highlightReconstructionEnabled: Boolean,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        rawInputTextureId: Int = rawTextureId,
        outputTargetTextureId: Int = demosaicTextureId,
        monochromeLumaPriority: Boolean = false,
        monochromeWeights: FloatArray = MonochromeOpticalFilter.DEFAULT.weights,
    ) {
        val hotPixelNoise = resolveChromaDenoiseNoiseModel(metadata, 1f)
        checkNotNull(
            sabreResolveDemosaicAlgorithm.execute(
                SabreResolveDemosaicAlgorithm.Input(
                    metadata = metadata,
                    rawTextureId = rawInputTextureId,
                    outputTextureId = outputTargetTextureId,
                    lensShadingTextureId = lensShadingTextureId,
                    width = width,
                    height = height,
                    highlightReconstructionEnabled = highlightReconstructionEnabled,
                    globalOriginX = globalOriginX,
                    globalOriginY = globalOriginY,
                    calculationWhiteBalanceGains = demosaicCalculationWbGains(metadata),
                    hotPixelNoiseSlope = floatArrayOf(
                        hotPixelNoise.redSlope,
                        hotPixelNoise.greenSlope,
                        hotPixelNoise.blueSlope,
                    ),
                    hotPixelNoiseOffset = floatArrayOf(
                        hotPixelNoise.redOffset,
                        hotPixelNoise.greenOffset,
                        hotPixelNoise.blueOffset,
                    ),
                    lensShadingDescription = lensShadingLogString(metadata),
                    monochromeLumaPriority = monochromeLumaPriority,
                    monochromeWeights = monochromeWeights,
                    bindLensShading = { program, originX, originY ->
                        bindLensShadingForProgram(
                            program = program,
                            metadata = metadata,
                            globalOriginX = originX,
                            globalOriginY = originY,
                        )
                    },
                ),
            )
        ) { "Standard Bayer Sabre Resolve demosaic programs are unavailable" }
    }

    private fun runStandardBayerVgnDemosaic(
        metadata: RawMetadata,
        width: Int,
        height: Int,
        highlightReconstructionEnabled: Boolean,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        rawInputTextureId: Int = rawTextureId,
        linearOutputTargetTextureId: Int = linearOutputTextureId,
        outputTargetTextureId: Int = demosaicTextureId,
    ) {
        val hotPixelNoise = resolveChromaDenoiseNoiseModel(metadata, 1f)
        val (_, denoiseReadNoiseOffset) = resolveDenoiseProfileNoiseModel(metadata, 1f)
        checkNotNull(
            vgnDemosaicAlgorithm.execute(
                VgnDemosaicAlgorithm.Input(
                    metadata = metadata,
                    rawTextureId = rawInputTextureId,
                    linearOutputTextureId = linearOutputTargetTextureId,
                    outputTextureId = outputTargetTextureId,
                    lensShadingTextureId = lensShadingTextureId,
                    width = width,
                    height = height,
                    highlightReconstructionEnabled = highlightReconstructionEnabled,
                    globalOriginX = globalOriginX,
                    globalOriginY = globalOriginY,
                    calculationWhiteBalanceGains = demosaicCalculationWbGains(metadata),
                    denoiseReadNoiseOffset = denoiseReadNoiseOffset,
                    hotPixelNoiseSlope = floatArrayOf(
                        hotPixelNoise.redSlope,
                        hotPixelNoise.greenSlope,
                        hotPixelNoise.blueSlope,
                    ),
                    hotPixelNoiseOffset = floatArrayOf(
                        hotPixelNoise.redOffset,
                        hotPixelNoise.greenOffset,
                        hotPixelNoise.blueOffset,
                    ),
                    lensShadingDescription = lensShadingLogString(metadata),
                    bindLensShading = { program, originX, originY ->
                        bindLensShadingForProgram(
                            program = program,
                            metadata = metadata,
                            globalOriginX = originX,
                            globalOriginY = originY,
                        )
                    },
                ),
            )
        ) { "Standard Bayer VGN demosaic programs are unavailable" }
    }

    private fun runQuadBayerReconstruction(
        metadata: RawMetadata,
        width: Int,
        height: Int,
        highlightReconstructionEnabled: Boolean = true,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        rawInputTextureId: Int = rawTextureId,
        outputTargetTextureId: Int = demosaicTextureId,
    ) {
        val blackLevel4 = FloatArray(4) { index ->
            metadata.blackLevel.getOrElse(index) {
                metadata.blackLevel.firstOrNull() ?: 0f
            }.coerceAtLeast(0f)
        }
        quadBayerReconstruction.render(
            sourceTextureId = rawInputTextureId,
            outputTextureId = outputTargetTextureId,
            width = width,
            height = height,
            cfaPattern = metadata.cfaPattern,
            blackLevels = blackLevel4,
            whiteLevel = metadata.whiteLevel,
            calculationGains = demosaicCalculationWbGains(metadata),
            globalOriginX = globalOriginX,
            globalOriginY = globalOriginY,
            highlightReconstructionEnabled = highlightReconstructionEnabled,
            bindLensShading = { program, originX, originY ->
                bindLensShadingForProgram(
                    program = program,
                    metadata = metadata,
                    globalOriginX = originX,
                    globalOriginY = originY,
                )
            },
        )
    }

    private fun bindLensShadingForProgram(
        program: Int,
        metadata: RawMetadata,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
    ) {
        val enabled = hasValidLensShadingMap(metadata)
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0 + RCD_LENS_SHADING_TEXTURE_UNIT)
        if (enabled) {
            uploadLensShadingTexture(metadata)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, lensShadingTextureId)
        } else {
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, 0)
        }
        GLES31.glUniform1i(
            GLES31.glGetUniformLocation(program, "uLensShadingMap"),
            RCD_LENS_SHADING_TEXTURE_UNIT
        )
        GLES31.glUniform1i(
            GLES31.glGetUniformLocation(program, "uLensShadingEnabled"),
            if (enabled) 1 else 0
        )
        GLES31.glUniform2f(
            GLES31.glGetUniformLocation(program, "uLensShadingMapSize"),
            metadata.lensShadingMapWidth.toFloat(),
            metadata.lensShadingMapHeight.toFloat()
        )
        val grid = metadata.lensShadingMapGrid
        val usesDngGrid = enabled && grid != null && grid.size >= 4
        GLES31.glUniform1i(
            GLES31.glGetUniformLocation(program, "uLensShadingUsesDngGrid"),
            if (usesDngGrid) 1 else 0
        )
        GLES31.glUniform4f(
            GLES31.glGetUniformLocation(program, "uLensShadingGrid"),
            grid?.getOrElse(0) { 0f } ?: 0f,
            grid?.getOrElse(1) { 0f } ?: 0f,
            grid?.getOrElse(2) { 1f } ?: 1f,
            grid?.getOrElse(3) { 1f } ?: 1f
        )
        val boundsLeft = grid?.getOrElse(4) { 0f } ?: 0f
        val boundsTop = grid?.getOrElse(5) { 0f } ?: 0f
        val boundsRight = grid?.getOrElse(6) { metadata.width.toFloat() } ?: metadata.width.toFloat()
        val boundsBottom = grid?.getOrElse(7) { metadata.height.toFloat() } ?: metadata.height.toFloat()
        GLES31.glUniform2f(
            GLES31.glGetUniformLocation(program, "uLensShadingBoundsOrigin"),
            boundsLeft,
            boundsTop
        )
        GLES31.glUniform2f(
            GLES31.glGetUniformLocation(program, "uLensShadingBoundsSize"),
            (boundsRight - boundsLeft).coerceAtLeast(1f),
            (boundsBottom - boundsTop).coerceAtLeast(1f)
        )
        GLES31.glGetUniformLocation(program, "uFullImageSize").takeIf { it >= 0 }?.let { location ->
            GLES31.glUniform2i(location, metadata.width, metadata.height)
        }
        GLES31.glGetUniformLocation(program, "uGlobalOrigin").takeIf { it >= 0 }?.let { location ->
            GLES31.glUniform2i(location, globalOriginX, globalOriginY)
        }
    }

    private fun logGlResourceLimits(): Boolean {
        val vendor = GLES30.glGetString(GLES30.GL_VENDOR).orEmpty()
        val renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty()
        val version = GLES30.glGetString(GLES30.GL_VERSION).orEmpty()
        val shadingLanguageVersion =
            GLES30.glGetString(GLES30.GL_SHADING_LANGUAGE_VERSION).orEmpty()
        PLog.i(
            TAG,
            "GL device: vendor=$vendor renderer=$renderer version=$version " +
                "glsl=$shadingLanguageVersion linearRawDecode=phocus-uimage-load"
        )

        val value = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, value, 0)
        maxTextureSize = value[0]
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_IMAGE_UNITS, value, 0)
        val textureImageUnits = value[0]
        GLES30.glGetIntegerv(GLES31.GL_MAX_IMAGE_UNITS, value, 0)
        val imageUnits = value[0]
        GLES30.glGetIntegerv(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, value, 0)
        val ssboBindings = value[0]
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, value, 0)
        val computeSsboBlocks = value[0]
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, value, 0)
        val maxWorkGroupInvocations = value[0]
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE, value, 0)
        val maxComputeSharedMemory = value[0]
        val maxWorkGroupSize = IntArray(3)
        for (axis in maxWorkGroupSize.indices) {
            GLES30.glGetIntegeri_v(
                GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE,
                axis,
                value,
                0,
            )
            maxWorkGroupSize[axis] = value[0]
        }
        PLog.d(
            TAG,
            "GL limits: maxTextureSize=$maxTextureSize textureImageUnits=$textureImageUnits " +
                "imageUnits=$imageUnits ssboBindings=$ssboBindings " +
                "computeSsboBlocks=$computeSsboBlocks " +
                "computeWorkGroupInvocations=$maxWorkGroupInvocations " +
                "computeWorkGroupSize=${maxWorkGroupSize.contentToString()} " +
                "computeSharedMemory=$maxComputeSharedMemory",
        )
        val supportsRequiredWorkGroups =
            maxWorkGroupInvocations >= GlesComputeWorkGroup.BASELINE_MAX_INVOCATIONS &&
                maxWorkGroupSize[0] >= GlesComputeWorkGroup.LINEAR_SIZE &&
                maxWorkGroupSize[1] >= GlesComputeWorkGroup.IMAGE_TILE_SIZE &&
                maxWorkGroupSize[2] >= 1
        if (!supportsRequiredWorkGroups) {
            PLog.e(
                TAG,
                "GLES compute limits do not satisfy the OpenGL ES 3.1 baseline required by " +
                    "the RAW pipeline: invocations=$maxWorkGroupInvocations " +
                    "size=${maxWorkGroupSize.contentToString()}",
            )
        }
        return supportsRequiredWorkGroups
    }

    private fun createDummyShadingTexture(): Int {
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_NEAREST
        )

        val buffer = ByteBuffer.allocateDirect(4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(floatArrayOf(1f, 1f, 1f, 1f))
        buffer.position(0)

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA32F,
            1, 1, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, buffer
        )
        return textures[0]
    }

    /** Transfers the current full-resolution demosaic to the immediately following RAW render. */
    private fun exportPreparedDemosaicSource(): GpuDemosaicedRawSource {
        check(demosaicTextureId != 0 && demosaicWidth > 0 && demosaicHeight > 0) {
            "Capture-profile demosaic is unavailable"
        }
        val source = GpuDemosaicedRawSource(
            textureId = demosaicTextureId,
            width = demosaicWidth,
            height = demosaicHeight,
        )
        check(exportedStackTextureIds.add(source.textureId)) {
            "Capture-profile demosaic texture is already exported: ${source.textureId}"
        }
        PLog.i(
            TAG,
            "Exporting capture-profile full-resolution demosaic: " +
                "${source.width}x${source.height} texture=${source.textureId}",
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (linearOutputTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(linearOutputTextureId), 0)
        }
        if (demosaicFramebufferId != 0 || linearOutputFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(
                2,
                intArrayOf(demosaicFramebufferId, linearOutputFramebufferId),
                0,
            )
        }
        demosaicTextureId = 0
        linearOutputTextureId = 0
        demosaicFramebufferId = 0
        linearOutputFramebufferId = 0
        demosaicWidth = 0
        demosaicHeight = 0
        checkGlError("export capture-profile demosaic")
        return source
    }

    /** Adopts an exported capture-profile texture into the ordinary renderer without copying it. */
    private fun adoptPreparedDemosaicSource(source: GpuDemosaicedRawSource) {
        check(demosaicWidth == source.width && demosaicHeight == source.height) {
            "Prepared demosaic target mismatch: ${demosaicWidth}x$demosaicHeight, " +
                "source=${source.width}x${source.height}"
        }
        check(exportedStackTextureIds.remove(source.textureId)) {
            "Prepared demosaic texture is no longer owned by this renderer: ${source.textureId}"
        }
        if (demosaicTextureId != 0 && demosaicTextureId != source.textureId) {
            GLES30.glDeleteTextures(1, intArrayOf(demosaicTextureId), 0)
        }
        demosaicTextureId = source.textureId
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, demosaicFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            demosaicTextureId,
            0,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        checkGlError("adopt capture-profile demosaic")
    }

    private fun setupFullResFramebuffer(width: Int, height: Int) {
        if (demosaicFramebufferId != 0 && demosaicTextureId != 0 &&
            linearOutputFramebufferId != 0 && linearOutputTextureId != 0 &&
            demosaicWidth == width && demosaicHeight == height
        ) {
            return
        }
        releaseFullResFramebuffers()

        demosaicWidth = width
        demosaicHeight = height

        val textures = IntArray(2)
        GLES30.glGenTextures(2, textures, 0)
        demosaicTextureId = textures[0]
        linearOutputTextureId = textures[1]

        val fbos = IntArray(2)
        GLES30.glGenFramebuffers(2, fbos, 0)
        demosaicFramebufferId = fbos[0]
        linearOutputFramebufferId = fbos[1]

        // 分配并配置第一个 Immutable 纹理
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, demosaicTextureId)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, width, height)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, demosaicFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, demosaicTextureId, 0
        )

        // 分配并配置第二个 Immutable 纹理
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, linearOutputTextureId)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, width, height)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MAG_FILTER,
            GLES30.GL_NEAREST
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE
        )
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, linearOutputFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, linearOutputTextureId, 0
        )

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        checkGlError("setupFullResFramebuffer Double Buffered")
    }

    private fun setupCombinedFramebuffer(width: Int, height: Int) {
        if (combinedWidth == width && combinedHeight == height && combinedFramebufferId != 0) {
            return
        }

        if (combinedTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(combinedTextureId), 0)
        }
        if (combinedFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(combinedFramebufferId), 0)
        }

        combinedWidth = width
        combinedHeight = height

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        combinedTextureId = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, combinedTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        combinedFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, combinedFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            combinedTextureId,
            0
        )
        requireFramebufferComplete(
            label = "Combined",
            framebufferId = combinedFramebufferId,
            textureId = combinedTextureId,
            width = width,
            height = height,
            internalFormat = "RGBA16F",
        )
        checkGlError("setupCombinedFramebuffer")
    }

    private fun setupEngineToneFramebuffer(width: Int, height: Int) {
        if (engineToneWidth == width && engineToneHeight == height && engineToneFramebufferId != 0) {
            return
        }

        if (engineToneTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(engineToneTextureId), 0)
        }
        if (engineToneFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(engineToneFramebufferId), 0)
        }

        engineToneWidth = width
        engineToneHeight = height

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        engineToneTextureId = textures[0]
        configureLinearIntermediateTexture(engineToneTextureId, width, height)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        engineToneFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, engineToneFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            engineToneTextureId,
            0
        )
        requireFramebufferComplete(
            label = "EngineTone",
            framebufferId = engineToneFramebufferId,
            textureId = engineToneTextureId,
            width = width,
            height = height,
            internalFormat = "RGBA16F",
        )
        checkGlError("setupEngineToneFramebuffer")
    }

    private fun setupAdjustmentFramebuffer(width: Int, height: Int) {
        if (adjustmentWidth == width && adjustmentHeight == height && adjustmentFramebufferId != 0) {
            return
        }

        if (adjustmentTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(adjustmentTextureId), 0)
        }
        if (adjustmentFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(adjustmentFramebufferId), 0)
        }

        adjustmentWidth = width
        adjustmentHeight = height

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        adjustmentTextureId = textures[0]
        configureLinearIntermediateTexture(adjustmentTextureId, width, height)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        adjustmentFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, adjustmentFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            adjustmentTextureId,
            0
        )
        requireFramebufferComplete(
            label = "Adjustment",
            framebufferId = adjustmentFramebufferId,
            textureId = adjustmentTextureId,
            width = width,
            height = height,
            internalFormat = "RGBA16F",
        )
        checkGlError("setupAdjustmentFramebuffer")
    }

    private fun configureLinearIntermediateTexture(textureId: Int, width: Int, height: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_HALF_FLOAT,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun setupHdrReferenceFramebuffer(width: Int, height: Int) {
        if (hdrReferenceWidth == width && hdrReferenceHeight == height && hdrReferenceFramebufferId != 0) {
            return
        }

        if (hdrReferenceTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(hdrReferenceTextureId), 0)
        }
        if (hdrReferenceFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(hdrReferenceFramebufferId), 0)
        }

        hdrReferenceWidth = width
        hdrReferenceHeight = height

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        hdrReferenceTextureId = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrReferenceTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height, 0,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        hdrReferenceFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdrReferenceFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            hdrReferenceTextureId,
            0
        )
        checkGlError("setupHdrReferenceFramebuffer")
    }

    private fun releaseHdrReferenceFramebuffer() {
        if (hdrReferenceTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(hdrReferenceTextureId), 0)
            hdrReferenceTextureId = 0
        }
        if (hdrReferenceFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(hdrReferenceFramebufferId), 0)
            hdrReferenceFramebufferId = 0
        }
        hdrReferenceWidth = 0
        hdrReferenceHeight = 0
    }

    private fun setupSharpenFramebuffer(width: Int, height: Int) {
        if (sharpenWidth == width && sharpenHeight == height && sharpenFramebufferId != 0) {
            return
        }

        if (sharpenTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(sharpenTextureId), 0)
        }
        if (sharpenFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(sharpenFramebufferId), 0)
        }

        sharpenWidth = width
        sharpenHeight = height

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        sharpenTextureId = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sharpenTextureId)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        val framebuffers = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffers, 0)
        sharpenFramebufferId = framebuffers[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sharpenFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            sharpenTextureId,
            0
        )
        requireFramebufferComplete(
            label = "Sharpen",
            framebufferId = sharpenFramebufferId,
            textureId = sharpenTextureId,
            width = width,
            height = height,
            internalFormat = "RGBA16F",
        )
        checkGlError("setupSharpenFramebuffer")
    }

    private fun setupOutputFramebuffer(width: Int, height: Int, useRgba8: Boolean = false) {
        require(width in 1..maxTextureSize && height in 1..maxTextureSize) {
            "RAW output ${width}x$height exceeds GL_MAX_TEXTURE_SIZE=$maxTextureSize"
        }
        releaseOutputFramebuffer()
        outputTextureIsRgba8 = useRgba8

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        outputTextureId = textures[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outputTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            if (useRgba8) GLES30.GL_RGBA8 else GLES30.GL_RGBA16F,
            width,
            height,
            0,
            GLES30.GL_RGBA,
            if (useRgba8) GLES30.GL_UNSIGNED_BYTE else GLES30.GL_HALF_FLOAT,
            null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        outputFramebufferId = fbos[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outputFramebufferId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            outputTextureId,
            0
        )
        requireFramebufferComplete(
            label = "Output",
            framebufferId = outputFramebufferId,
            textureId = outputTextureId,
            width = width,
            height = height,
            internalFormat = if (useRgba8) "RGBA8" else "RGBA16F",
        )
        checkGlError("setupOutputFramebuffer")
        // Allocate/compile before rendering; SDR, HDR and smaller edge tiles reuse this storage.
        val transferPrepareStartNs = System.nanoTime()
        if (useRgba8) {
            outputTransfer.releaseBuffers()
            outputTransferAvailable = false
            outputRgba8TransferAvailable = try {
                outputRgba8Transfer.prepare(width, height)
                true
            } catch (error: RawFloatTextureTransfer.BufferUnavailableException) {
                outputRgba8Transfer.releaseBuffers()
                PLog.w(TAG, "RAW RGBA8 output transfer allocation unavailable; using direct readback: ${error.message}")
                false
            }
        } else {
            outputRgba8Transfer.releaseBuffers()
            outputRgba8TransferAvailable = false
            outputTransferAvailable = try {
                outputTransfer.prepare(width, height)
                true
            } catch (error: RawFloatTextureTransfer.BufferUnavailableException) {
                outputTransfer.releaseBuffers()
                PLog.w(TAG, "RAW output transfer allocation unavailable; using direct readback: ${error.message}")
                false
            }
        }
        PLog.i(
            TAG,
            "RAW output transfer preparation size=${width}x$height format=${if (useRgba8) "RGBA8" else "RGBA16F"} " +
                "prepareMs=${(System.nanoTime() - transferPrepareStartNs) / 1_000_000.0}",
        )
    }

    private fun releaseOutputFramebuffer() {
        MgcGlesSurfaces.deleteFramebuffers(outputFramebufferId)
        MgcGlesSurfaces.deleteTextures(outputTextureId)
        outputFramebufferId = 0
        outputTextureId = 0
    }

    private fun exportHdrSidecarTexture(sdrWidth: Int, sdrHeight: Int): RawHdrSidecarTexture? {
        val downsample = RawGainmapMath.DOWNSAMPLE
        val width = (sdrWidth + downsample - 1) / downsample
        val height = (sdrHeight + downsample - 1) / downsample
        val startNs = System.nanoTime()
        val textureId = try {
            hdrSidecarPass.pack(outputTextureId, width, height)
        } catch (error: IllegalStateException) {
            PLog.w(TAG, "RAW HDR sidecar unavailable: ${error.message}")
            return null
        }
        if (textureId == 0) return null
        val sidecar = RawHdrSidecarTexture(
            width, height, sdrWidth, sdrHeight, textureId, this,
            encoding = RawHdrSidecarEncoding.RGB_F16,
        )
        hdrSidecarTextures[textureId] = sidecar
        releaseOutputFramebuffer()
        PLog.i(TAG, "RAW HDR sidecar submitted size=${width}x$height " +
            "submitMs=${(System.nanoTime() - startNs) / 1_000_000.0}")
        return sidecar
    }

    // 辅助函数: 3x3 矩阵转置 (行主序 -> 列主序)
    private fun transposeMatrix3x3(matrix: FloatArray): FloatArray {
        require(matrix.size >= 9) { "Matrix must have at least 9 elements" }
        return floatArrayOf(
            matrix[0], matrix[3], matrix[6],
            matrix[1], matrix[4], matrix[7],
            matrix[2], matrix[5], matrix[8]
        )
    }

    /**
     * RAW tone processing coordinator.
     *
     * Pass order:
     * 1. engine tone pass
     * 2. HNCS only: decode FilmCurve companding + HNCS -> linear output RGB
     * 3. optional adjustment pass: shadows/highlights + black/white levels in linear output RGB
     * 4. sRGB pass: linear output RGB -> sRGB encoded RGBA16F for GuidedUpsample/sharpen/output
     */
    private fun renderCombinedPass(
        metadata: RawMetadata,
        inputTextureId: Int = demosaicTextureId,
        dcpRenderPlan: DcpRenderPlan? = null,
        applyDcpHueSatMap: Boolean = true,
        spectralFilmLut: SpectralFilmLut? = null,
        fotufilm: FotufilmRenderRequest? = null,
        hncsRenderPlan: HncsRenderPlan? = null,
        lumixRenderPlan: LumixRenderPlan? = null,
        canonRenderPlan: CanonRenderPlan? = null,
        leicaRenderPlan: LeicaRenderPlan? = null,
        oppoFrame: OppoMasterFrame? = null,
        colorEngine: RawRenderingEngine = RawRenderingEngine.Standard,
        outputWorkingColorSpace: ColorSpace = ColorSpace.ProPhoto,
        profileToEngineTransform: FloatArray = identityMatrix3x3(),
        profileExposureUniforms: ProfileExposureUniforms = ProfileExposureUniforms.NEUTRAL,
        shadowsHighlightsParams: ShadowsHighlightsParams = ShadowsHighlightsParams.NEUTRAL,
        rawBlacksAdjustment: Float = 0f,
        rawWhitesAdjustment: Float = 0f,
        rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
        monochromeCamToSrgb: FloatArray? = null,
        applyProfileGainTableMap: Boolean = metadata.profileGainTableMap?.isValid == true,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        fullImageWidth: Int = metadata.width,
        fullImageHeight: Int = metadata.height,
        viewportWidth: Int = metadata.width,
        viewportHeight: Int = metadata.height,
        globalWidth: Int = viewportWidth,
        globalHeight: Int = viewportHeight,
    ): RawCombinedRenderOutput? {
        val outputTransform = computeWorkingToOutputTransform(outputWorkingColorSpace, ColorSpace.SRGB)
        setupEngineToneFramebuffer(viewportWidth, viewportHeight)
        if (!renderEngineTonePass(
                inputTextureId = inputTextureId,
                dcpRenderPlan = dcpRenderPlan,
                applyDcpHueSatMap = applyDcpHueSatMap,
                spectralFilmLut = spectralFilmLut,
                fotufilm = fotufilm,
                hncsRenderPlan = hncsRenderPlan,
                lumixRenderPlan = lumixRenderPlan,
                canonRenderPlan = canonRenderPlan,
                leicaRenderPlan = leicaRenderPlan,
                oppoFrame = oppoFrame,
                colorEngine = colorEngine,
                profileToEngineTransform = profileToEngineTransform,
                profileExposureUniforms = profileExposureUniforms,
                metadata = metadata,
                applyProfileGainTableMap = applyProfileGainTableMap,
                profileBaselineExposureOffsetEv = dcpBaselineExposureOffsetOrZero(dcpRenderPlan),
                globalOriginX = globalOriginX,
                globalOriginY = globalOriginY,
                fullImageWidth = fullImageWidth,
                fullImageHeight = fullImageHeight,
                globalWidth = globalWidth,
                globalHeight = globalHeight,
                rawToneMappingParameters = rawToneMappingParameters,
                monochromeCamToSrgb = monochromeCamToSrgb,
                outputTransform = outputTransform,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight
            )
        ) {
            return null
        }
        var linearOutputTextureId = engineToneTextureId
        if (colorEngine.isHncs) {
            setupAdjustmentFramebuffer(viewportWidth, viewportHeight)
            if (!renderHncsOutputLinearPass(
                    inputTextureId = engineToneTextureId,
                    outputTransform = outputTransform,
                    targetFramebufferId = adjustmentFramebufferId,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                )
            ) {
                return null
            }
            linearOutputTextureId = adjustmentTextureId
        }

        val srgbInputTextureId = if (needsAdjustmentPass(
                shadowsHighlightsParams = shadowsHighlightsParams,
                rawBlacksAdjustment = rawBlacksAdjustment,
                rawWhitesAdjustment = rawWhitesAdjustment
            )
        ) {
            val adjustmentTargetFramebufferId = if (colorEngine.isHncs) {
                engineToneFramebufferId
            } else {
                setupAdjustmentFramebuffer(viewportWidth, viewportHeight)
                adjustmentFramebufferId
            }
            if (!renderAdjustmentPass(
                    inputTextureId = linearOutputTextureId,
                    shadowsHighlightsParams = shadowsHighlightsParams,
                    rawBlacksAdjustment = rawBlacksAdjustment,
                    rawWhitesAdjustment = rawWhitesAdjustment,
                    targetFramebufferId = adjustmentTargetFramebufferId,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight
                )
            ) {
                return null
            }
            if (colorEngine.isHncs) engineToneTextureId else adjustmentTextureId
        } else {
            linearOutputTextureId
        }

        setupCombinedFramebuffer(viewportWidth, viewportHeight)
        if (!renderSrgbPass(
            inputTextureId = srgbInputTextureId,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight
        )) {
            return null
        }
        return RawCombinedRenderOutput(
            encodedTextureId = combinedTextureId,
            linearSdrTextureId = srgbInputTextureId,
        )
    }

    /**
     * Matches the SDR branch of Phocus colorspaceconvert:
     * Gamma22_EOTF -> source RGB to XYZ -> Bradford -> XYZ to destination RGB.
     *
     * [outputTransform] already contains the three linear matrix operations, so
     * this pass keeps their original order while avoiding an unnecessary XYZ
     * intermediate.
     */
    private fun renderHncsOutputLinearPass(
        inputTextureId: Int,
        outputTransform: FloatArray,
        targetFramebufferId: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ): Boolean {
        val targetTextureId = when (targetFramebufferId) {
            adjustmentFramebufferId -> adjustmentTextureId
            engineToneFramebufferId -> engineToneTextureId
            else -> 0
        }
        return hncsOutputLinearPass.render(
            HncsOutputLinearPass.Input(
                textureId = inputTextureId,
                targetFramebufferId = targetFramebufferId,
                targetTextureId = targetTextureId,
                outputTransform = outputTransform,
                width = viewportWidth,
                height = viewportHeight,
            ),
        ) != null
    }

    private fun renderEngineTonePass(
        inputTextureId: Int,
        dcpRenderPlan: DcpRenderPlan?,
        applyDcpHueSatMap: Boolean,
        spectralFilmLut: SpectralFilmLut?,
        fotufilm: FotufilmRenderRequest? = null,
        hncsRenderPlan: HncsRenderPlan?,
        lumixRenderPlan: LumixRenderPlan?,
        canonRenderPlan: CanonRenderPlan?,
        leicaRenderPlan: LeicaRenderPlan?,
        oppoFrame: OppoMasterFrame?,
        colorEngine: RawRenderingEngine,
        profileToEngineTransform: FloatArray,
        profileExposureUniforms: ProfileExposureUniforms,
        metadata: RawMetadata?,
        applyProfileGainTableMap: Boolean,
        profileBaselineExposureOffsetEv: Float,
        globalOriginX: Int,
        globalOriginY: Int,
        fullImageWidth: Int,
        fullImageHeight: Int,
        rawToneMappingParameters: RawToneMappingParameters,
        monochromeCamToSrgb: FloatArray? = null,
        outputTransform: FloatArray,
        viewportWidth: Int,
        viewportHeight: Int,
        globalWidth: Int = viewportWidth,
        globalHeight: Int = viewportHeight,
    ): Boolean {
        return engineTonePass.render(
            RawEngineTonePass.Input(
                textureId = inputTextureId,
                targetFramebufferId = engineToneFramebufferId,
                targetTextureId = engineToneTextureId,
                colorEngine = colorEngine,
                profileToEngineTransform = profileToEngineTransform,
                outputTransform = outputTransform,
                globalOriginX = globalOriginX,
                globalOriginY = globalOriginY,
                fullImageWidth = fullImageWidth,
                fullImageHeight = fullImageHeight,
                width = viewportWidth,
                height = viewportHeight,
                globalWidth = globalWidth,
                globalHeight = globalHeight,
                toneMappingParameters = rawToneMappingParameters,
                profileExposure = profileExposureUniforms,
                dcpRenderPlan = dcpRenderPlan,
                applyDcpHueSatMap = applyDcpHueSatMap,
                spectralFilmLut = spectralFilmLut,
                hncsRenderPlan = hncsRenderPlan,
                lumixRenderPlan = lumixRenderPlan,
                canonRenderPlan = canonRenderPlan,
                leicaRenderPlan = leicaRenderPlan,
                oppoFrame = oppoFrame,
                fotufilm = fotufilm,
                monochromeCamToSrgb = monochromeCamToSrgb,
                bindProfileGainTable = { program ->
                    if (metadata != null) {
                        bindProfileGainTableMap(
                            program = program,
                            metadata = metadata,
                            applyProfileGainTableMap = applyProfileGainTableMap,
                            profileBaselineExposureOffsetEv = profileBaselineExposureOffsetEv,
                        )
                    } else {
                        GLES30.glUniform1i(
                            GLES30.glGetUniformLocation(program, "uProfileGainEnabled"),
                            0,
                        )
                    }
                },
            ),
        ) != null
    }

    /** Meter from the same profile-corrected source used to develop the tile. */
    private fun tileToneInput(
        config: RawTileRenderConfig,
        inputTextureId: Int,
        working: RawTileRect,
    ): RawEngineTonePass.Input = RawEngineTonePass.Input(
        textureId = inputTextureId,
        targetFramebufferId = engineToneFramebufferId,
        targetTextureId = engineToneTextureId,
        colorEngine = config.colorEngine,
        profileToEngineTransform = config.profileToEngineTransform,
        outputTransform = computeWorkingToOutputTransform(config.engineWorkingColorSpace, ColorSpace.SRGB),
        globalOriginX = working.left,
        globalOriginY = working.top,
        fullImageWidth = config.fullWidth,
        fullImageHeight = config.fullHeight,
        width = working.width,
        height = working.height,
        toneMappingParameters = config.rawToneMappingParameters,
        profileExposure = config.profileExposureUniforms,
        dcpRenderPlan = config.activeDcpRenderPlan,
        applyDcpHueSatMap = config.deferDcpHueSatUntilAfterPgtm,
        spectralFilmLut = config.spectralFilmLut,
        hncsRenderPlan = config.hncsRenderPlan,
        lumixRenderPlan = config.lumixRenderPlan,
        canonRenderPlan = config.canonRenderPlan,
        leicaRenderPlan = config.leicaRenderPlan,
        oppoFrame = config.oppoFrame,
        fotufilm = config.fotufilm,
        monochromeCamToSrgb = config.monochromeCamToSrgb,
        bindProfileGainTable = { program ->
            bindProfileGainTableMap(
                program = program,
                metadata = config.metadata,
                applyProfileGainTableMap = config.hasProfileGainTableMap,
                profileBaselineExposureOffsetEv = dcpBaselineExposureOffsetOrZero(config.activeDcpRenderPlan),
            )
        },
    )

    private fun needsAdjustmentPass(
        shadowsHighlightsParams: ShadowsHighlightsParams,
        rawBlacksAdjustment: Float,
        rawWhitesAdjustment: Float
    ): Boolean {
        return abs(shadowsHighlightsParams.highlights) >= 0.001f ||
            abs(shadowsHighlightsParams.shadows) >= 0.001f ||
            abs(rawBlacksAdjustment) >= 0.001f ||
            abs(rawWhitesAdjustment) >= 0.001f
    }

    private fun renderAdjustmentPass(
        inputTextureId: Int,
        shadowsHighlightsParams: ShadowsHighlightsParams,
        rawBlacksAdjustment: Float,
        rawWhitesAdjustment: Float,
        targetFramebufferId: Int = adjustmentFramebufferId,
        viewportWidth: Int,
        viewportHeight: Int
    ): Boolean {
        val targetTextureId = when (targetFramebufferId) {
            adjustmentFramebufferId -> adjustmentTextureId
            engineToneFramebufferId -> engineToneTextureId
            else -> 0
        }
        return adjustmentPass.render(
            RawAdjustmentPass.Input(
                textureId = inputTextureId,
                targetFramebufferId = targetFramebufferId,
                targetTextureId = targetTextureId,
                width = viewportWidth,
                height = viewportHeight,
                highlights = shadowsHighlightsParams.highlights,
                shadows = shadowsHighlightsParams.shadows,
                blacks = rawBlacksAdjustment,
                whites = rawWhitesAdjustment,
            ),
        ) != null
    }

    private fun renderSrgbPass(
        inputTextureId: Int,
        viewportWidth: Int,
        viewportHeight: Int
    ): Boolean {
        return srgbPass.render(
            RawSrgbPass.Input(
                textureId = inputTextureId,
                targetFramebufferId = combinedFramebufferId,
                targetTextureId = combinedTextureId,
                width = viewportWidth,
                height = viewportHeight,
            ),
        ) != null
    }

    private fun renderDarktableFilmicHighlightReconstruction(
        sourceTextureId: Int,
        width: Int,
        height: Int,
        rawToneMappingParameters: RawToneMappingParameters,
        profileExposureUniforms: ProfileExposureUniforms,
        profileToEngineTransform: FloatArray,
        metadata: RawMetadata,
        applyProfileGainTableMap: Boolean,
        profileBaselineExposureOffsetEv: Float,
    ): Int {
        return filmicHighlightReconstructionAlgorithm.execute(
            DarktableFilmicHighlightReconstructionAlgorithm.Input(
                sourceTextureId = sourceTextureId,
                width = width,
                height = height,
                rawToneMappingParameters = rawToneMappingParameters,
                profileExposureEv = profileExposureUniforms.exposureEv,
                profileExposureLinearGain = profileExposureUniforms.linearGain,
                bindPreparedInput = { program ->
                    bindProfileGainTableMap(
                        program = program,
                        metadata = metadata,
                        applyProfileGainTableMap = applyProfileGainTableMap,
                        profileBaselineExposureOffsetEv = profileBaselineExposureOffsetEv,
                    )
                    GLES30.glUniform2f(
                        GLES30.glGetUniformLocation(program, "uGlobalUvOrigin"),
                        0f,
                        0f,
                    )
                    GLES30.glUniform2f(
                        GLES30.glGetUniformLocation(program, "uGlobalUvScale"),
                        1f,
                        1f,
                    )
                    GLES30.glUniform1f(
                        GLES30.glGetUniformLocation(program, "uProfileExposureLinearGain"),
                        profileExposureUniforms.linearGain,
                    )
                    GLES30.glUniformMatrix3fv(
                        GLES30.glGetUniformLocation(program, "uProfileToEngineTransform"),
                        1,
                        false,
                        transposeMatrix3x3(profileToEngineTransform),
                        0,
                    )
                },
            ),
        )?.textureId ?: 0
    }

    private fun computeFilmicToneCurveUniforms(params: RawToneMappingParameters): FilmicToneCurveUniforms {
        val blackSource = min(
            params.filmicBlackRelativeExposure,
            params.filmicWhiteRelativeExposure - RawToneMappingParameters.MIN_DYNAMIC_RANGE_EV
        )
        val whiteSource = max(
            params.filmicWhiteRelativeExposure,
            blackSource + RawToneMappingParameters.MIN_DYNAMIC_RANGE_EV
        )
        val dynamicRange = max(RawToneMappingParameters.MIN_DYNAMIC_RANGE_EV, whiteSource - blackSource)
        val inputMin = 2.0f.pow(blackSource) * FILMIC_GREY_SOURCE
        val inputMax = 2.0f.pow(whiteSource) * FILMIC_GREY_SOURCE

        val blackDisplay = FILMIC_DISPLAY_BLACK.pow(1f / FILMIC_OUTPUT_POWER)
        val whiteDisplay = 1f
        val greyDisplay = FILMIC_GREY_SOURCE.pow(1f / FILMIC_OUTPUT_POWER)
        val greyLog = (abs(blackSource) / dynamicRange).coerceIn(0.001f, 0.999f)

        var contrast = FILMIC_DEFAULT_CONTRAST * (dynamicRange / FILMIC_DEFAULT_DYNAMIC_RANGE)
        var minContrast = 1f
        minContrast = max(minContrast, (whiteDisplay - greyDisplay) / max(1f - greyLog, 1e-5f))
        minContrast = max(minContrast, (greyDisplay - blackDisplay) / max(greyLog, 1e-5f))
        contrast = contrast.coerceIn(minContrast + FILMIC_SAFETY_MARGIN, 100f)

        val linearIntercept = greyDisplay - contrast * greyLog
        val displayRange = whiteDisplay - blackDisplay
        val xmin = (
            blackDisplay + FILMIC_SAFETY_MARGIN * displayRange - linearIntercept
            ) / contrast
        val xmax = (
            whiteDisplay - FILMIC_SAFETY_MARGIN * displayRange - linearIntercept
            ) / contrast

        val toeLog = ((1f - FILMIC_LATITUDE) * greyLog + FILMIC_LATITUDE * xmin)
            .coerceIn(0f, greyLog)
        val shoulderLog = ((1f - FILMIC_LATITUDE) * greyLog + FILMIC_LATITUDE * xmax)
            .coerceIn(greyLog, 1f)
        val toeDisplay = toeLog * contrast + linearIntercept
        val shoulderDisplay = shoulderLog * contrast + linearIntercept

        val m1 = FloatArray(3)
        val m2 = FloatArray(3)
        val m3 = FloatArray(3)
        val m4 = FloatArray(3)
        val m5 = FloatArray(3)

        val toe = solveFilmicToe(toeLog.toDouble(), toeDisplay.toDouble(), blackDisplay.toDouble(), contrast.toDouble())
        val shoulder = solveFilmicShoulder(
            shoulderLog.toDouble(),
            shoulderDisplay.toDouble(),
            whiteDisplay.toDouble(),
            contrast.toDouble()
        )
        m5[0] = toe[0].toFloat()
        m4[0] = toe[1].toFloat()
        m3[0] = toe[2].toFloat()
        m2[0] = toe[3].toFloat()
        m1[0] = toe[4].toFloat()

        m5[1] = shoulder[0].toFloat()
        m4[1] = shoulder[1].toFloat()
        m3[1] = shoulder[2].toFloat()
        m2[1] = shoulder[3].toFloat()
        m1[1] = shoulder[4].toFloat()

        m1[2] = (toeDisplay - contrast * toeLog)
        m2[2] = contrast
        m3[2] = 0f
        m4[2] = 0f
        m5[2] = 0f

        return FilmicToneCurveUniforms(
            blackRelativeExposure = blackSource,
            whiteRelativeExposure = whiteSource,
            dynamicRange = dynamicRange,
            inputMin = max(inputMin, 1e-8f),
            inputMax = max(inputMax, inputMin + 1e-8f),
            latitudeMin = toeLog,
            latitudeMax = shoulderLog,
            m1 = m1,
            m2 = m2,
            m3 = m3,
            m4 = m4,
            m5 = m5
        )
    }

    private fun solveFilmicToe(
        toeLog: Double,
        toeDisplay: Double,
        blackDisplay: Double,
        contrast: Double
    ): DoubleArray {
        val x2 = toeLog * toeLog
        val x3 = x2 * toeLog
        val x4 = x3 * toeLog
        return solveLinearSystem(
            arrayOf(
                doubleArrayOf(0.0, 0.0, 0.0, 0.0, 1.0),
                doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0),
                doubleArrayOf(x4, x3, x2, toeLog, 1.0),
                doubleArrayOf(4.0 * x3, 3.0 * x2, 2.0 * toeLog, 1.0, 0.0),
                doubleArrayOf(12.0 * x2, 6.0 * toeLog, 2.0, 0.0, 0.0)
            ),
            doubleArrayOf(blackDisplay, 0.0, toeDisplay, contrast, 0.0)
        )
    }

    private fun solveFilmicShoulder(
        shoulderLog: Double,
        shoulderDisplay: Double,
        whiteDisplay: Double,
        contrast: Double
    ): DoubleArray {
        val x2 = shoulderLog * shoulderLog
        val x3 = x2 * shoulderLog
        val x4 = x3 * shoulderLog
        return solveLinearSystem(
            arrayOf(
                doubleArrayOf(1.0, 1.0, 1.0, 1.0, 1.0),
                doubleArrayOf(4.0, 3.0, 2.0, 1.0, 0.0),
                doubleArrayOf(x4, x3, x2, shoulderLog, 1.0),
                doubleArrayOf(4.0 * x3, 3.0 * x2, 2.0 * shoulderLog, 1.0, 0.0),
                doubleArrayOf(12.0 * x2, 6.0 * shoulderLog, 2.0, 0.0, 0.0)
            ),
            doubleArrayOf(whiteDisplay, 0.0, shoulderDisplay, contrast, 0.0)
        )
    }

    private fun solveLinearSystem(matrix: Array<DoubleArray>, values: DoubleArray): DoubleArray {
        val size = values.size
        for (column in 0 until size) {
            var pivot = column
            for (row in column + 1 until size) {
                if (abs(matrix[row][column]) > abs(matrix[pivot][column])) {
                    pivot = row
                }
            }
            if (pivot != column) {
                val tmpRow = matrix[column]
                matrix[column] = matrix[pivot]
                matrix[pivot] = tmpRow
                val tmpValue = values[column]
                values[column] = values[pivot]
                values[pivot] = tmpValue
            }

            val pivotValue = matrix[column][column]
            if (abs(pivotValue) < 1e-12) {
                PLog.w(TAG, "Filmic spline solve hit a near-singular matrix; using neutral row")
                continue
            }

            for (row in column + 1 until size) {
                val factor = matrix[row][column] / pivotValue
                for (col in column until size) {
                    matrix[row][col] -= factor * matrix[column][col]
                }
                values[row] -= factor * values[column]
            }
        }

        val result = DoubleArray(size)
        for (row in size - 1 downTo 0) {
            var sum = values[row]
            for (col in row + 1 until size) {
                sum -= matrix[row][col] * result[col]
            }
            val denominator = matrix[row][row]
            result[row] = if (abs(denominator) < 1e-12) 0.0 else sum / denominator
        }
        return result
    }

    private fun computeWorkingToOutputTransform(
        workingSpace: ColorSpace,
        outputSpace: ColorSpace
    ): FloatArray {
        val workingFromXyz = computeXyzD50ToGamut(workingSpace) ?: return identityMatrix3x3()
        val xyzFromWorking = invertMatrix3x3(workingFromXyz) ?: return identityMatrix3x3()
        val outputFromXyz = computeXyzD50ToGamut(outputSpace) ?: return identityMatrix3x3()
        return multiplyMatrix3x3(outputFromXyz, xyzFromWorking)
    }

    private fun computeXyzD50ToGamut(colorSpace: ColorSpace): FloatArray? {
        if (colorSpace == ColorSpace.HNCS) {
            return invertMatrix3x3(HncsProfileManager.HNCS_RGB_TO_XYZ_D50)
        }
        val primaries = colorSpace.primaries
        val whitePoint = colorSpace.whitePoint
        if (primaries.size != 6 || whitePoint.size != 2) return null

        val xr = primaries[0]
        val yr = primaries[1]
        val xg = primaries[2]
        val yg = primaries[3]
        val xb = primaries[4]
        val yb = primaries[5]
        val xw = whitePoint[0]
        val yw = whitePoint[1]

        val mS = floatArrayOf(
            xr / yr, xg / yg, xb / yb,
            1f, 1f, 1f,
            (1 - xr - yr) / yr, (1 - xg - yg) / yg, (1 - xb - yb) / yb
        )
        val invS = invertMatrix3x3(mS) ?: return null

        val xWhite = xw / yw
        val yWhite = 1f
        val zWhite = (1 - xw - yw) / yw

        val sR = invS[0] * xWhite + invS[1] * yWhite + invS[2] * zWhite
        val sG = invS[3] * xWhite + invS[4] * yWhite + invS[5] * zWhite
        val sB = invS[6] * xWhite + invS[7] * yWhite + invS[8] * zWhite

        val gamutToXyzNative = floatArrayOf(
            mS[0] * sR, mS[1] * sG, mS[2] * sB,
            mS[3] * sR, mS[4] * sG, mS[5] * sB,
            mS[6] * sR, mS[7] * sG, mS[8] * sB
        )

        val gamutToXyzD50 = if (isD50WhitePoint(xw, yw)) {
            gamutToXyzNative
        } else {
            multiplyMatrix3x3(BRADFORD_D65_TO_D50, gamutToXyzNative)
        }
        return invertMatrix3x3(gamutToXyzD50)
    }

    private fun isD50WhitePoint(x: Float, y: Float): Boolean {
        return abs(x - 0.3457f) < 0.002f && abs(y - 0.3585f) < 0.002f
    }

    private fun multiplyMatrix3x3(lhs: FloatArray, rhs: FloatArray): FloatArray {
        return FloatArray(9) { index ->
            val row = index / 3
            val col = index % 3
            lhs[row * 3] * rhs[col] +
                    lhs[row * 3 + 1] * rhs[3 + col] +
                    lhs[row * 3 + 2] * rhs[6 + col]
        }
    }

    private fun invertMatrix3x3(matrix: FloatArray): FloatArray? {
        val det = matrix[0] * (matrix[4] * matrix[8] - matrix[5] * matrix[7]) -
                matrix[1] * (matrix[3] * matrix[8] - matrix[5] * matrix[6]) +
                matrix[2] * (matrix[3] * matrix[7] - matrix[4] * matrix[6])

        if (abs(det) < 1e-12f) {
            PLog.e(TAG, "Matrix is singular, cannot invert")
            return null
        }

        val invDet = 1.0f / det
        return floatArrayOf(
            (matrix[4] * matrix[8] - matrix[5] * matrix[7]) * invDet,
            (matrix[2] * matrix[7] - matrix[1] * matrix[8]) * invDet,
            (matrix[1] * matrix[5] - matrix[2] * matrix[4]) * invDet,
            (matrix[5] * matrix[6] - matrix[3] * matrix[8]) * invDet,
            (matrix[0] * matrix[8] - matrix[2] * matrix[6]) * invDet,
            (matrix[2] * matrix[3] - matrix[0] * matrix[5]) * invDet,
            (matrix[3] * matrix[7] - matrix[4] * matrix[6]) * invDet,
            (matrix[1] * matrix[6] - matrix[0] * matrix[7]) * invDet,
            (matrix[0] * matrix[4] - matrix[1] * matrix[3]) * invDet
        )
    }

    private fun identityMatrix3x3(): FloatArray = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    private fun renderHdrReferencePass(
        metadata: RawMetadata,
        inputTextureId: Int,
        dcpRenderPlan: DcpRenderPlan?,
        spectralFilmLut: SpectralFilmLut?,
        hncsRenderPlan: HncsRenderPlan?,
        lumixRenderPlan: LumixRenderPlan?,
        canonRenderPlan: CanonRenderPlan?,
        leicaRenderPlan: LeicaRenderPlan?,
        oppoFrame: OppoMasterFrame?,
        colorEngine: RawRenderingEngine,
        outputWorkingColorSpace: ColorSpace,
        profileToEngineTransform: FloatArray,
        profileExposureUniforms: ProfileExposureUniforms,
        enableShadowMatch: Boolean,
        rawToneMappingParameters: RawToneMappingParameters,
        monochromeCamToSrgb: FloatArray? = null,
        applyProfileGainTableMap: Boolean,
        applyDcpHueSatMap: Boolean = false,
        coordinateInput: RawEngineTonePass.HdrCoordinateInput? = null,
        shadowMatchGain: Float? = null,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        fullImageWidth: Int = metadata.width,
        fullImageHeight: Int = metadata.height,
        viewportWidth: Int = metadata.width,
        viewportHeight: Int = metadata.height,
    ) {
        val outputTransform = computeWorkingToOutputTransform(
            outputWorkingColorSpace,
            ColorSpace.SRGB,
        )
        checkNotNull(
            hdrReferencePass.render(
                RawHdrReferencePass.Input(
                    engineInput = RawEngineTonePass.Input(
                        textureId = inputTextureId,
                        targetFramebufferId = hdrReferenceFramebufferId,
                        targetTextureId = hdrReferenceTextureId,
                        colorEngine = colorEngine,
                        profileToEngineTransform = profileToEngineTransform,
                        outputTransform = outputTransform,
                        globalOriginX = globalOriginX,
                        globalOriginY = globalOriginY,
                        fullImageWidth = fullImageWidth,
                        fullImageHeight = fullImageHeight,
                        width = viewportWidth,
                        height = viewportHeight,
                        toneMappingParameters = rawToneMappingParameters,
                        profileExposure = profileExposureUniforms,
                        dcpRenderPlan = dcpRenderPlan,
                        applyDcpHueSatMap = applyDcpHueSatMap,
                        spectralFilmLut = spectralFilmLut,
                        hncsRenderPlan = hncsRenderPlan,
                        lumixRenderPlan = lumixRenderPlan,
                        canonRenderPlan = canonRenderPlan,
                        leicaRenderPlan = leicaRenderPlan,
                        oppoFrame = oppoFrame,
                        monochromeCamToSrgb = monochromeCamToSrgb,
                        bindProfileGainTable = { program ->
                            bindProfileGainTableMap(
                                program = program,
                                metadata = metadata,
                                applyProfileGainTableMap = applyProfileGainTableMap,
                                profileBaselineExposureOffsetEv =
                                    dcpBaselineExposureOffsetOrZero(dcpRenderPlan),
                            )
                        },
                    ),
                    enableShadowMatch = enableShadowMatch,
                    coordinateInput = coordinateInput,
                    shadowMatchGain = shadowMatchGain,
                ),
            ),
        ) { "RAW HDR reference pass failed" }
    }

    /** Share one native RAW measurement; merged captures already carry reference-frame SNR. */
    private fun RawMetadata.withMgcRenderTuning(
        rawData: ByteBuffer?,
        rowStride: Int,
        samplesPerPixel: Int,
        embeddedSharpenNoise: MgcFullResolutionDenoise.CanonicalBayerNoise?,
    ): RawMetadata {
        // CFA and LinearRaw sources alike: the pixels' own noise model (Camera2 single frame, or
        // a merged DNG's output model) evaluated at the measured green signal.
        val needsSingleFrameDenoiseSnr = frameCount == 1 && mgcDenoiseTuningSnr == null
        // Guided reconstruction is still required when the sharpening slider is zero.
        val needsSharpenSnr = mgcSharpenTuningSnr == null
        if (!needsSingleFrameDenoiseSnr && !needsSharpenSnr) {
            return this
        }
        val signalStartNs = System.nanoTime()
        val measuredSignal = rawData?.let { estimateMgcReferenceSignal(
            rawData = it,
            rowStride = rowStride,
            samplesPerPixel = samplesPerPixel,
        ) }
        // V25 EstimateSnr (0x5EDD674): absent mean and unapplied gain use 0.18.
        // Photon does not carry MGC's unapplied gain; do not substitute display EV.
        val signal = measuredSignal ?: if (needsSingleFrameDenoiseSnr) {
            SingleImageDenoiseTuning.MISSING_REFERENCE_SIGNAL
        } else {
            resolvedPhotonImagingTuning.noiseModel.missingReferenceSignal
        }
        val signalElapsedMs = (System.nanoTime() - signalStartNs) / 1_000_000L
        // The same model MGC denoise consumes.
        val noiseModel = MgcFullResolutionDenoise.resolveCanonicalBayerNoise(this)
        val shot = noiseModel?.shot ?: FloatArray(4)
        val read = noiseModel?.read ?: FloatArray(4)
        val greenShot = 0.5f * (shot[1] + shot[2])
        val greenRead = 0.5f * (read[1] + read[2])
        fun signalToNoise(shot: Float, read: Float): Float {
            val variance = shot * signal + read
            check(variance.isFinite() && signal.isFinite() && signal >= 0f)
            return (if (variance > 0f) signal / sqrt(variance) else 0f).also {
                check(it.isFinite() && it >= 0f)
            }
        }
        val snr = signalToNoise(greenShot, greenRead)
        val sharpenSnr = embeddedSharpenNoise?.let {
            signalToNoise(0.5f * (it.shot[1] + it.shot[2]), 0.5f * (it.read[1] + it.read[2]))
        } ?: snr
        PLog.i(
            TAG,
                "MGC RAW render tuning signal=$signal denoiseSnr=$snr sharpenSnr=$sharpenSnr " +
                    "greenShot=$greenShot greenRead=$greenRead " +
                    "noiseModel=${if (noiseModel == null) "NONE" else noiseProfileLayout.name} " +
                    "singleFrameDenoise=$needsSingleFrameDenoiseSnr " +
                    "sharpen=$needsSharpenSnr embeddedSharpenNoise=${embeddedSharpenNoise != null} " +
                    "signalSource=${if (measuredSignal != null) "NATIVE_OMP" else "MGC_MISSING_MEAN"} " +
                    "signalMs=$signalElapsedMs",
        )
        return copy(
            mgcSharpenTuningSnr = if (needsSharpenSnr) sharpenSnr else mgcSharpenTuningSnr,
            // V25 EstimateSnr uses the 0.18 mean when the source has no CPU pixels to measure.
            mgcDenoiseTuningSnr = if (needsSingleFrameDenoiseSnr && snr > 0f) {
                snr
            } else {
                mgcDenoiseTuningSnr
            },
        )
    }

    private fun RawMetadata.estimateMgcReferenceSignal(
        rawData: ByteBuffer,
        rowStride: Int,
        samplesPerPixel: Int,
    ): Float? {
        if (width <= 0 || height <= 0 || samplesPerPixel !in 1..4) return null
        val pixelStride = samplesPerPixel * Short.SIZE_BYTES
        if (rowStride < width * pixelStride) return null
        val phaseToCanonical = when (cfaPattern.mod(4)) {
            1 -> intArrayOf(1, 0, 3, 2)
            2 -> intArrayOf(2, 3, 0, 1)
            3 -> intArrayOf(3, 2, 1, 0)
            else -> intArrayOf(0, 1, 2, 3)
        }
        val firstRowGreenPhase = when (cfaPattern.mod(4)) {
            0, 3 -> 1
            else -> 0
        }
        val greenChannel = if (samplesPerPixel == 1) {
            phaseToCanonical[firstRowGreenPhase]
        } else {
            1
        }
        val black = blackLevel.getOrElse(greenChannel) {
            blackLevel.firstOrNull() ?: 0f
        }
        val range = whiteLevel - black
        if (!black.isFinite() || !range.isFinite() || range <= 0f) return null
        return estimateMgcReferenceSignalNative(
            rawData = rawData,
            bufferOffset = rawData.position(),
            bufferLimit = rawData.limit(),
            width = width,
            height = height,
            rowStride = rowStride,
            samplesPerPixel = samplesPerPixel,
            firstRowGreenPhase = firstRowGreenPhase,
            blackLevel = black,
            whiteLevel = whiteLevel.toInt().coerceAtLeast(0),
            normalizationRange = range,
        ).takeIf { it.isFinite() && it >= 0f }
    }

    private fun renderFinalSharpenPass(
        metadata: RawMetadata,
        sharpeningValue: Float,
        inputTextureId: Int,
        finishResolution: MgcFinishResolution,
        stackCompletionTimeline: GpuStackCompletionTimeline? = null,
        traceFinish: Boolean = true,
    ) {
        val sharpenTuning = metadata.resolvedPhotonImagingTuning.sharpen
        val usesFinishSnr = sharpenTuning.v25Nodes != null
        val resampleScale = finishResolution.resampleScale
        val finishScale = if (usesFinishSnr) {
            sharpenTuning.strengthScaleByResample.samplePhotonResampleCurve(resampleScale)
        } else {
            1f
        }
        val curveStrength = RawSharpeningDefaults.normalize(sharpeningValue) * finishScale
        val effectiveStrength = curveStrength * sharpenTuning.strengthScale
        val guided = mgcSharpen.guided.isPrepared
        val bypass = effectiveStrength == 0f && !guided
        val haloSuppression = if (usesFinishSnr) {
            sharpenTuning.haloAttenuation.takeIf { resampleScale <= sharpenTuning.haloMaxResample }
        } else {
            metadata.mgcSharpenAttenuationScale ?: 1f
        }
        if (traceFinish) {
            val path = when {
                guided -> "GUIDED"
                bypass -> "COPY"
                else -> "SHARPEN"
            }
            val coordinates = if (usesFinishSnr) "FINISH_SNR" else "REFERENCE_SNR"
            val details = "path=$path coordinates=$coordinates snr=${metadata.mgcSharpenTuningSnr} " +
                "resample=$resampleScale guideDownsample=${if (guided) finishResolution.downsampleFactor else 1} " +
                "slider=$sharpeningValue profileScale=${sharpenTuning.strengthScale} " +
                "finishScale=$finishScale strength=$effectiveStrength halo=$haloSuppression"
            PLog.i(TAG, "RAW finish sharpen $details")
            DngCaptureDiagnostics.put("finish.sharpen", details)
        }
        if (bypass) {
            renderSharpenPass(metadata, 0f, inputTextureId)
            return
        }
        val snr = checkNotNull(metadata.mgcSharpenTuningSnr) { "MGC finish tuning was not prepared" }
        check(snr.isFinite() && snr >= 0f) { "MGC sharpen tuning SNR is invalid: $snr" }
        check(inputTextureId == combinedTextureId) { "MGC sharpen requires the encoded combined output" }
        stackCompletionTimeline?.awaitPending(
            syncPoint = "RAW_SHARPEN_INPUT", checkGlError = ::checkGlError,
        )?.let { PLog.i(TAG, "MGC sharpen upstreamStackGpuWait=${it.totalWaitMs}ms") }
        mgcSharpen.render(
            sourceTexture = inputTextureId,
            targetTexture = sharpenTextureId,
            width = metadata.width,
            height = metadata.height,
            snr = snr,
            curveStrength = curveStrength,
            haloSuppression = haloSuppression,
            tuning = sharpenTuning,
        )
    }

    private fun renderSharpenPass(
        metadata: RawMetadata,
        sharpeningValue: Float,
        inputTextureId: Int
    ) {
        checkNotNull(
            sharpenPass.render(
                RawSharpenPass.Input(
                    textureId = inputTextureId,
                    targetFramebufferId = sharpenFramebufferId,
                    targetTextureId = sharpenTextureId,
                    width = metadata.width,
                    height = metadata.height,
                    strength = sharpeningValue,
                ),
            ),
        ) { "RAW sharpen pass failed" }
    }

    private fun resolveRawDcpRenderPlan(
        context: Context,
        providedDcpRenderPlan: DcpRenderPlan?,
        rawDcpId: String?,
        rawCalibrationDcpId: String? = null,
        metadata: RawMetadata,
        embeddedDngRenderPlan: DcpRenderPlan? = null,
        embeddedCalibrationProfile: DcpProfile? = null,
    ): DcpRenderPlan? {
        providedDcpRenderPlan?.let { plan ->
            PLog.d(TAG, "Using provided RAW DCP plan: ${plan.profileName}")
            return plan
        }

        if (rawDcpId == null && rawCalibrationDcpId == null) {
            return embeddedDngRenderPlan?.also { plan ->
                PLog.d(TAG, "Using embedded DNG profile plan: ${plan.profileName}")
            }
        }

        val availableDcps = ContentRepository.getInstance(context).getAvailableDcps()
        val profileInfo = rawDcpId?.let { id -> availableDcps.firstOrNull { it.id == id } }
        val calibrationInfo = rawCalibrationDcpId?.let { id -> availableDcps.firstOrNull { it.id == id } }

        if (rawDcpId != null && profileInfo == null) {
            PLog.w(TAG, "RAW profile not found: $rawDcpId")
        }
        if (rawCalibrationDcpId != null && calibrationInfo == null) {
            PLog.w(TAG, "RAW camera calibration DCP not found: $rawCalibrationDcpId")
        }

        if (profileInfo == null && calibrationInfo == null) {
            return embeddedDngRenderPlan
        }

        if (calibrationInfo == null && embeddedCalibrationProfile != null && profileInfo != null) {
            val resolvedProfile = DcpProfileParser.resolveProfile(context, profileInfo)
            val composed = DcpProfileParser.composeCalibrationAndProfile(
                baseCalibration = embeddedCalibrationProfile,
                profile = resolvedProfile,
            )
            if (composed != null) {
                return DcpProfileParser.resolveRenderPlan(
                    composed,
                    metadata,
                    ColorSpace.ProPhoto,
                )?.also { plan ->
                    PLog.d(TAG, "Resolved RAW profile with embedded calibration in ProPhoto: ${plan.profileName}")
                }
            }
        }

        return DcpProfileParser.resolveRenderPlan(
            context = context,
            profileInfo = profileInfo,
            calibrationInfo = calibrationInfo,
            metadata = metadata,
            workingColorSpace = ColorSpace.ProPhoto,
        ).also { plan ->
            if (plan == null) {
                PLog.w(TAG, "Failed to resolve RAW DCP render plan: profile=$rawDcpId calibration=$rawCalibrationDcpId")
            } else {
                PLog.d(TAG, "Resolved RAW DCP plan in ProPhoto: ${plan.profileName}")
            }
        }
    }

    private fun resolveLinearColorCorrectionMatrix(
        metadata: RawMetadata,
        dcpRenderPlan: DcpRenderPlan?
    ): FloatArray {
        return dcpRenderPlan?.colorCorrectionMatrix ?: metadata.colorCorrectionMatrix
    }

    private fun resolveLinearCameraWhite(
        metadata: RawMetadata,
        dcpRenderPlan: DcpRenderPlan?
    ): FloatArray {
        return sanitizeCameraWhite(dcpRenderPlan?.cameraWhite ?: metadata.cameraWhite)
    }

    private fun sanitizeCameraWhite(cameraWhite: FloatArray?): FloatArray {
        if (cameraWhite == null || cameraWhite.size < 3) {
            return floatArrayOf(1f, 1f, 1f)
        }
        val red = cameraWhite[0]
        val green = cameraWhite[1]
        val blue = cameraWhite[2]
        if (!red.isFinite() || !green.isFinite() || !blue.isFinite()) {
            return floatArrayOf(1f, 1f, 1f)
        }
        return floatArrayOf(
            red.coerceIn(0.001f, 1f),
            green.coerceIn(0.001f, 1f),
            blue.coerceIn(0.001f, 1f)
        )
    }

    private fun logRawDcpPipeline(
        metadata: RawMetadata,
        profilePlanSource: String?,
        requestedColorEngine: RawRenderingEngine,
        colorEngine: RawRenderingEngine,
        dcpRenderPlan: DcpRenderPlan?,
        profileWorkingColorSpace: ColorSpace,
        engineWorkingColorSpace: ColorSpace,
        profileToEngineTransform: FloatArray,
        useAdobeProfilePipeline: Boolean,
        useProfileExposureRamp: Boolean,
        applyDcpBaselineExposureOffset: Boolean,
        hueSatMapSupportsOverrange: Boolean,
    ) {
        if (profilePlanSource == null) return

        val planSpace = dcpRenderPlan?.workingColorSpace
        if (planSpace != null && planSpace != ColorSpace.ProPhoto) {
            PLog.w(TAG, "RAW DCP render plan is not ProPhoto: planSpace=$planSpace")
        }
        val hueSatEnabled = dcpRenderPlan?.hueSatMap?.isValid == true
        val hueSatMap = dcpRenderPlan?.hueSatMap?.takeIf { it.isValid }
        val hncsColorMap = dcpRenderPlan?.hncsColorCalibration?.takeIf { it.isValid }?.colorMap
        val lookEnabled = dcpRenderPlan?.lookTable?.isValid == true
        val profileToneCurveEnabled = useAdobeProfilePipeline && dcpRenderPlan?.toneCurveLut != null
        val dcpBaselineExposureOffset = if (applyDcpBaselineExposureOffset) {
            dcpBaselineExposureOffsetOrZero(dcpRenderPlan)
        } else {
            0f
        }
        val cameraWhite = sanitizeCameraWhite(dcpRenderPlan?.cameraWhite)
        val matrixSource = if (dcpRenderPlan != null) "DCP" else "metadata-fallback"
        val profileMapsBeforeEngine = dcpRenderPlan != null
        PLog.d(
            TAG,
            "RAW DCP pipeline: source=$profilePlanSource " +
                "profile=${dcpRenderPlan?.profileName ?: "none"} " +
                "matrixSource=$matrixSource planSpace=$planSpace " +
                "profileSpace=$profileWorkingColorSpace engineSpace=$engineWorkingColorSpace " +
                "requestedEngine=$requestedColorEngine actualEngine=$colorEngine " +
                "profileMapsBeforeEngine=$profileMapsBeforeEngine " +
                "hueSat=$hueSatEnabled " +
                "hueSatDims=${hueSatMap?.let { "${it.hueDivisions}x${it.satDivisions}x${it.valueDivisions}" } ?: "none"} " +
                "hueSatEncoding=${hueSatMap?.encoding ?: DcpHueSatMap.ENCODING_LINEAR} " +
                "hncsColorMap=${hncsColorMap?.let { "${it.width}x${it.height}" } ?: "none"} " +
                "look=$lookEnabled " +
                "profileToneCurve=$profileToneCurveEnabled " +
                "profileExposureRamp=$useProfileExposureRamp " +
                "profileSupportsOverrange=${dcpRenderPlan?.supportsOverrange == true} " +
                "hueSatSupportsOverrange=$hueSatMapSupportsOverrange " +
                "baselineExposureOffset=$dcpBaselineExposureOffset " +
                "cameraWhite=${cameraWhite.contentToString()} " +
                "profileToEngine=${formatMatrix3x3(profileToEngineTransform)}"
        )
    }

    private fun shouldApplyDcpBaselineExposureOffset(dcpRenderPlan: DcpRenderPlan?): Boolean {
        return dcpBaselineExposureOffsetOrZero(dcpRenderPlan) != 0f
    }

    private fun shouldApplyLinearDngBaselineExposure(metadata: RawMetadata): Boolean {
        return DngBaselineExposure.sanitize(metadata.baselineExposure) != 0f
    }

    private fun dcpBaselineExposureOffsetOrZero(dcpRenderPlan: DcpRenderPlan?): Float {
        val offset = dcpRenderPlan?.baselineExposureOffset ?: return 0f
        return if (offset.isFinite() && abs(offset) > 1e-6f) offset else 0f
    }

    private fun formatMatrix3x3(matrix: FloatArray): String {
        if (matrix.size != 9) return "invalid"
        return matrix.joinToString(prefix = "[", postfix = "]") { value ->
            String.format(Locale.US, "%.4f", value)
        }
    }

    private fun computeProfileExposureUniforms(
        metadata: RawMetadata,
        profileExposureCompensation: Float,
        dcpRenderPlan: DcpRenderPlan?,
        applyDcpBaselineExposureOffset: Boolean,
        applyDngBaselineExposure: Boolean,
        useRamp: Boolean,
    ): ProfileExposureUniforms {
        val dngBaselineExposure = if (applyDngBaselineExposure) {
            DngBaselineExposure.sanitize(metadata.baselineExposure)
        } else {
            0f
        }
        val dcpBaselineExposureOffset = if (applyDcpBaselineExposureOffset) {
            dcpBaselineExposureOffsetOrZero(dcpRenderPlan)
        } else {
            0f
        }
        return RawProfileExposureGl.compute(
            profileExposureCompensation = profileExposureCompensation,
            dngBaselineExposure = dngBaselineExposure,
            dcpBaselineExposureOffset = dcpBaselineExposureOffset,
            supportOverrange = useRamp && dcpRenderPlan?.supportsOverrange == true,
            useRamp = useRamp
        )
    }

    private fun computeLinearExposureGain(
        metadata: RawMetadata,
        rawExposureCompensation: Float,
        applyDngBaselineExposure: Boolean
    ): Float {
        val normalizationGain = if (applyDngBaselineExposure) {
            exactDngBaselineExposureGain(metadata)
        } else {
            1f
        }
        return normalizationGain * 2.0f.pow(rawExposureCompensation)
    }

    private fun exactDngBaselineExposureGain(metadata: RawMetadata): Float {
        return DngBaselineExposure.exactGain(metadata.baselineExposure)
    }

    private fun renderLinearRcdPass(
        metadata: RawMetadata,
        sourceTextureId: Int,
        targetFramebufferId: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        rawExposureCompensation: Float,
        colorCorrectionMatrix: FloatArray,
        cameraWhite: FloatArray = metadata.cameraWhite,
        hueSatMap: DcpHueSatMap? = null,
        applyDngBaselineExposure: Boolean,
        clampProfileRgb: Boolean,
        hueSatMapSupportsOverrange: Boolean,
        hncsCameraDomainGains: FloatArray? = null,
        textureBounds: FloatArray = floatArrayOf(0f, 0f, 1f, 1f),
        areaSampleFootprint: FloatArray = floatArrayOf(0f, 0f),
        useAreaSampleMaximum: Boolean = false,
        textureRotation: Int = 0,
        label: String
    ) {
        val hncsCameraDomain = hncsCameraDomainGains?.let { gains ->
            HncsCameraDomain.resolve(
                compositeCameraToWorkingMatrix = colorCorrectionMatrix,
                cameraGains = gains,
                baselineExposureEv = if (applyDngBaselineExposure) {
                    metadata.baselineExposure
                } else {
                    0f
                },
                additionalExposureEv = rawExposureCompensation,
            )
        }
        val linearCameraWhite = sanitizeCameraWhite(cameraWhite)
        val exposureGain = computeLinearExposureGain(
            metadata,
            rawExposureCompensation = if (hncsCameraDomain == null) {
                rawExposureCompensation
            } else {
                0f
            },
            applyDngBaselineExposure = hncsCameraDomain == null && applyDngBaselineExposure
        )
        checkNotNull(
            linearRcdPass.render(
                RawLinearRcdPass.Input(
                    textureId = sourceTextureId,
                    targetFramebufferId = targetFramebufferId,
                    targetTextureId = 0,
                    width = viewportWidth,
                    height = viewportHeight,
                    colorCorrectionMatrix =
                        hncsCameraDomain?.cameraToWorkingMatrix ?: colorCorrectionMatrix,
                    cameraWhite = linearCameraWhite,
                    exposureGain = exposureGain,
                    hncsCameraDomainGain = hncsCameraDomain?.normalizedGain,
                    hncsInputEv = hncsCameraDomain?.inputEv ?: 1f,
                    hncsHighlightTruncation = hncsCameraDomain?.hrTrunc ?: 1f,
                    hncsHighlightMaximum = hncsCameraDomain?.hrMax ?: 1f,
                    clampProfileRgb = clampProfileRgb,
                    hueSatMapSupportsOverrange = hueSatMapSupportsOverrange,
                    textureBounds = textureBounds,
                    areaSampleFootprint = areaSampleFootprint,
                    useAreaSampleMaximum = useAreaSampleMaximum,
                    textureRotation = textureRotation,
                    bindHueSatMap = { program -> bindLinearDcpHueSatMap(program, hueSatMap) },
                    label = label,
                ),
            ),
        ) { "$label failed" }
    }

    private fun bindLinearDcpHueSatMap(
        program: Int,
        hueSatMap: DcpHueSatMap?,
    ) {
        val activeMap = hueSatMap?.takeIf { it.isValid }
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uLinearDcpHueSatEnabled"),
            if (activeMap != null) 1 else 0,
        )
        GLES30.glUniform3i(
            GLES30.glGetUniformLocation(program, "uLinearDcpHueSatDivisions"),
            activeMap?.hueDivisions ?: 1,
            activeMap?.satDivisions ?: 1,
            activeMap?.valueDivisions ?: 1,
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uLinearDcpHueSatEncoding"),
            activeMap?.encoding ?: DcpHueSatMap.ENCODING_LINEAR,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + LINEAR_DCP_HUE_SAT_TEXTURE_UNIT)
        val textureId = activeMap?.let { map ->
            dcpTextureResources.ensureHueSatTexture(map)
        } ?: dcpTextureResources.ensureDummyTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, textureId)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uLinearDcpHueSatMap"),
            LINEAR_DCP_HUE_SAT_TEXTURE_UNIT,
        )
    }

    private fun bindProfileGainTableMap(
        program: Int,
        metadata: RawMetadata,
        applyProfileGainTableMap: Boolean,
        profileBaselineExposureOffsetEv: Float,
    ) {
        val profileGainTableMap = metadata.profileGainTableMap?.takeIf { it.isValid }
        if (profileGainTableMap == null || !applyProfileGainTableMap) {
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uProfileGainEnabled"), 0)
            return
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + PROFILE_GAIN_TABLE_TEXTURE_UNIT)
        val textureId = ensureProfileGainTableTexture(profileGainTableMap)
        if (textureId == 0) {
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uProfileGainEnabled"), 0)
            return
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + PROFILE_GAIN_TABLE_TEXTURE_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uProfileGainTableMap"),
            PROFILE_GAIN_TABLE_TEXTURE_UNIT
        )
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uProfileGainEnabled"), 1)
        GLES30.glUniform3i(
            GLES30.glGetUniformLocation(program, "uProfileGainTableSize"),
            profileGainTableMap.mapPointsH,
            profileGainTableMap.mapPointsV,
            profileGainTableMap.mapPointsN
        )
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uProfileGainGrid"),
            profileGainTableMap.mapOriginH.toFloat(),
            profileGainTableMap.mapOriginV.toFloat(),
            profileGainTableMap.mapSpacingH.toFloat(),
            profileGainTableMap.mapSpacingV.toFloat()
        )
        val weights = profileGainTableMap.mapInputWeights
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uProfileGainWeights0"),
            weights.getOrElse(0) { 0f },
            weights.getOrElse(1) { 0f },
            weights.getOrElse(2) { 0f },
            weights.getOrElse(3) { 0f }
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileGainWeightMax"),
            weights.getOrElse(4) { 0f }
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileGainGamma"),
            profileGainTableMap.gamma.coerceIn(0.125f, 8.0f)
        )
        val totalBaselineExposureEv = DngBaselineExposure.sanitize(metadata.baselineExposure) +
            (profileBaselineExposureOffsetEv.takeIf { it.isFinite() } ?: 0f)
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uProfileGainBaselineGain"),
            DngBaselineExposure.exactGain(totalBaselineExposureEv)
        )
    }

    private fun ensureProfileGainTableTexture(profileGainTableMap: DngProfileGainTableMap): Int {
        if (profileGainTableTextureId != 0 &&
            (profileGainTableTextureSource === profileGainTableMap ||
                profileGainTableTextureSource == profileGainTableMap)
        ) {
            return profileGainTableTextureId
        }
        releaseProfileGainTableTexture()
        val spatialOnly = profileGainTableMap.mapPointsN == 1
        val textureWidth = if (spatialOnly) profileGainTableMap.mapPointsH else profileGainTableMap.mapPointsN
        val textureHeight = if (spatialOnly) profileGainTableMap.mapPointsV
            else profileGainTableMap.mapPointsH * profileGainTableMap.mapPointsV
        if (textureWidth <= 0 || textureHeight <= 0 ||
            textureWidth > maxTextureSize || textureHeight > maxTextureSize
        ) {
            PLog.w(
                TAG,
                "ProfileGainTableMap texture too large: ${textureWidth}x$textureHeight max=$maxTextureSize"
            )
            return 0
        }

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        val textureId = textures[0]
        val buffer = ByteBuffer
            .allocateDirect(profileGainTableMap.gains.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        var gainMin = Float.POSITIVE_INFINITY
        var gainMax = Float.NEGATIVE_INFINITY
        profileGainTableMap.gains.forEach { rawGain ->
            val gain = rawGain.takeIf { it.isFinite() } ?: 1f
            gainMin = min(gainMin, gain)
            gainMax = max(gainMax, gain)
            buffer.put(gain)
        }
        buffer.position(0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + PROFILE_GAIN_TABLE_TEXTURE_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        // Pixel-store state is global to the GL context. The 257-wide R32F table has a
        // tightly-packed 1028-byte row, which an inherited 8-byte alignment would advance as
        // 1032 bytes and shift every following spatial cell's curve by one float.
        GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_R32F,
            textureWidth,
            textureHeight,
            0,
            GLES30.GL_RED,
            GLES30.GL_FLOAT,
            buffer
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        checkGlError("ensureProfileGainTableTexture")

        profileGainTableTextureId = textureId
        profileGainTableTextureSource = profileGainTableMap
        PLog.d(
            TAG,
            "ProfileGainTableMap texture uploaded: ${profileGainTableMap.mapPointsH}x" +
                "${profileGainTableMap.mapPointsV}x${profileGainTableMap.mapPointsN} " +
                "texture=${textureWidth}x${textureHeight} format=R32F " +
                "gainMin=$gainMin gainMax=$gainMax tag=${profileGainTableMap.sourceTag}"
        )
        return textureId
    }

    private fun installProfileGainTableTexture(
        profileGainTableMap: DngProfileGainTableMap,
        textureId: Int,
    ) {
        require(textureId != 0) { "GPU-authored ProfileGainTableMap texture is unavailable" }
        releaseProfileGainTableTexture()
        profileGainTableTextureId = textureId
        profileGainTableTextureSource = profileGainTableMap
        PLog.d(
            TAG,
            "ProfileGainTableMap texture retained from GPU: " +
                "${profileGainTableMap.mapPointsH}x${profileGainTableMap.mapPointsV}x" +
                "${profileGainTableMap.mapPointsN} texture=$textureId",
        )
    }

    private fun releaseProfileGainTableTexture() {
        if (profileGainTableTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(profileGainTableTextureId), 0)
        }
        profileGainTableTextureId = 0
        profileGainTableTextureSource = null
    }

    private data class ExposurePreviewSize(
        val width: Int,
        val height: Int
    )

    private fun resolveLongEdgePreviewSize(
        sourceWidth: Int,
        sourceHeight: Int,
        maxLongEdge: Int
    ): ExposurePreviewSize {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return ExposurePreviewSize(1, 1)
        }
        val longEdge = minOf(max(sourceWidth, sourceHeight), maxLongEdge.coerceAtLeast(1))
            .coerceAtLeast(1)
        return if (sourceWidth >= sourceHeight) {
            ExposurePreviewSize(
                width = longEdge,
                height = ((longEdge.toFloat() * sourceHeight.toFloat() / sourceWidth.toFloat()) + 0.5f)
                    .toInt()
                    .coerceAtLeast(1)
            )
        } else {
            ExposurePreviewSize(
                width = ((longEdge.toFloat() * sourceWidth.toFloat() / sourceHeight.toFloat()) + 0.5f)
                    .toInt()
                    .coerceAtLeast(1),
                height = longEdge
            )
        }
    }

    private fun renderOutputPass(
        rotation: Int,
        width: Int,
        height: Int,
        bounds: Rect,
        sourceTextureId: Int,
        unclampedLinearOutput: Boolean = false,
        geometry: RawOutputGeometry? = null,
        outputRegion: RawTileRect? = geometry?.fullRegion,
        sourceOriginX: Int = 0,
        sourceOriginY: Int = 0,
    ) {
        checkNotNull(
            outputPass.render(
                RawOutputPass.Input(
                    textureId = sourceTextureId,
                    sourceWidth = width,
                    sourceHeight = height,
                    rotation = rotation,
                    bounds = bounds,
                    targetFramebufferId = outputFramebufferId,
                    targetTextureId = outputTextureId,
                    unclampedLinearOutput = unclampedLinearOutput,
                    geometry = geometry,
                    outputRegion = outputRegion,
                    sourceOriginX = sourceOriginX,
                    sourceOriginY = sourceOriginY,
                    targetWidth = outputRegion?.width ?: bounds.width(),
                    targetHeight = outputRegion?.height ?: bounds.height(),
                ),
            ),
        ) { "RAW output pass failed" }
    }

    private fun releaseSharpenFramebuffer() {
        mgcSharpen.resetPrepared()
        if (sharpenTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(sharpenTextureId), 0)
            sharpenTextureId = 0
        }
        if (sharpenFramebufferId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(sharpenFramebufferId), 0)
            sharpenFramebufferId = 0
        }
        sharpenWidth = 0
        sharpenHeight = 0
    }

    /**
     * Pack the finalized texture into a half-float SSBO and map it once for Bitmap copying.
     * The transfer owns aligned stripes and the framebuffer fallback for unsupported compute.
     * texelFetch preserves the former readPixels row order, including a tile's partial viewport.
     */
    private fun readPixels(
        width: Int,
        height: Int,
        colorSpace: android.graphics.ColorSpace,
        label: String = "SDR",
        useRgba8: Boolean = false,
        sourceTextureId: Int = outputTextureId,
        sourceFramebufferId: Int = outputFramebufferId,
    ): Bitmap? {
        var bitmap: Bitmap? = null
        var completed = false
        var bitmapAllocationMs = 0.0
        var bitmapCopyMs = 0.0
        val effectiveRgba8 = useRgba8 && outputTextureIsRgba8
        fun allocateBitmap() {
            if (bitmap != null) return
            val startNs = System.nanoTime()
            bitmap = createBitmap(
                width,
                height,
                if (effectiveRgba8) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGBA_F16,
                colorSpace = colorSpace,
            )
            bitmapAllocationMs = (System.nanoTime() - startNs) / 1_000_000.0
        }
        fun copyPixels(pixels: ByteBuffer) {
            val startNs = System.nanoTime()
            checkNotNull(bitmap).copyPixelsFromBuffer(pixels)
            bitmapCopyMs = (System.nanoTime() - startNs) / 1_000_000.0
        }
        try {
            val activeTransfer = if (effectiveRgba8) outputRgba8Transfer else outputTransfer
            var transferReady = if (effectiveRgba8) outputRgba8TransferAvailable else outputTransferAvailable
            if (transferReady) {
                try {
                    activeTransfer.read(
                        texture = sourceTextureId,
                        width = width,
                        height = height,
                        label = "RAW output $label",
                        writable = false,
                        // Packing is submitted before CPU Bitmap allocation starts.
                        beforeMap = ::allocateBitmap,
                        logTag = TAG,
                        consume = ::copyPixels,
                    )
                } catch (error: RawFloatTextureTransfer.BufferUnavailableException) {
                    activeTransfer.releaseBuffers()
                    transferReady = false
                    if (effectiveRgba8) outputRgba8TransferAvailable = false else outputTransferAvailable = false
                    PLog.w(TAG, "RAW output $label transfer unavailable; using direct readback: ${error.message}")
                }
            }
            if (!transferReady) {
                // Preserve the existing native-memory fallback specifically for buffer exhaustion.
                // Shader, dispatch and unmap errors still propagate instead of being hidden.
                val startNs = System.nanoTime()
                val bytesPerPixel = if (effectiveRgba8) 4L else 8L
                val byteCount = width.toLong() * height * bytesPerPixel
                require(byteCount in 1..Int.MAX_VALUE.toLong())
                val pixels = LargeDirectBuffer.allocate(byteCount, "RAW output $label readback")
                    ?: throw OutOfMemoryError("Unable to allocate $byteCount output readback bytes")
                try {
                    GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, sourceFramebufferId)
                    GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
                    GLES30.glReadPixels(
                        0,
                        0,
                        width,
                        height,
                        GLES30.GL_RGBA,
                        if (effectiveRgba8) GLES30.GL_UNSIGNED_BYTE else GLES30.GL_HALF_FLOAT,
                        pixels,
                    )
                    checkGlError("RAW output $label direct readback")
                    PLog.i(TAG, "RAW output $label transfer=DIRECT format=${if (effectiveRgba8) "RGBA8" else "RGBA16F"} " +
                        "allocationAndReadMs=${(System.nanoTime() - startNs) / 1_000_000.0}")
                    allocateBitmap()
                    pixels.position(0)
                    copyPixels(pixels)
                } finally {
                    LargeDirectBuffer.free(pixels)
                    GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
                }
            }
            PLog.i(
                TAG,
                "RAW output bitmap timing target=$label size=${width}x$height " +
                    "config=${if (effectiveRgba8) "ARGB_8888" else "RGBA_F16"} " +
                    "bitmapAllocationMs=$bitmapAllocationMs bitmapCopyMs=$bitmapCopyMs",
            )
            completed = true
            return bitmap
        } catch (error: OutOfMemoryError) {
            PLog.e(TAG, "OOM materializing RAW output $label ${width}x$height", error)
            return null
        } finally {
            // Includes transfer/map/unmap failures after Bitmap allocation.
            if (!completed) bitmap?.recycle()
        }
    }

    /**
     * 裁切 Bitmap 到目标宽高比（居中裁切）
     * GPU 已经处理了裁切，此方法作为降级参考
     */
    private fun cropToAspectRatio(bitmap: Bitmap, aspectRatio: AspectRatio): Bitmap {
        val srcWidth = bitmap.width
        val srcHeight = bitmap.height
        val srcRatio = srcWidth.toFloat() / srcHeight.toFloat()
        val targetRatio = aspectRatio.getValue(false)

        if (abs(srcRatio - targetRatio) < 0.01f) {
            return bitmap
        }

        val cropWidth: Int
        val cropHeight: Int
        val cropX: Int
        val cropY: Int

        if (srcRatio > targetRatio) {
            // 原图更宽，裁切左右
            cropHeight = srcHeight
            cropWidth = (srcHeight * targetRatio).toInt()
            cropX = (srcWidth - cropWidth) / 2
            cropY = 0
        } else {
            // 原图更高，裁切上下
            cropWidth = srcWidth
            cropHeight = (srcWidth / targetRatio).toInt()
            cropX = 0
            cropY = (srcHeight - cropHeight) / 2
        }

        return Bitmap.createBitmap(bitmap, cropX, cropY, cropWidth, cropHeight)
    }

    private fun checkGlError(tag: String) {
        var error: Int
        while (GLES30.glGetError().also { error = it } != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "$tag: glError $error")
        }
    }

    private fun requireFramebufferComplete(
        label: String,
        framebufferId: Int,
        textureId: Int,
        width: Int,
        height: Int,
        internalFormat: String,
    ) {
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            val message =
                "$label framebuffer incomplete: status=0x${status.toString(16)} " +
                    "fbo=$framebufferId texture=$textureId size=${width}x$height " +
                    "format=$internalFormat"
            PLog.e(TAG, message)
            throw IllegalStateException(message)
        }
        PLog.d(
            TAG,
            "RAW_GL target=$label fbo=$framebufferId texture=$textureId " +
                "size=${width}x$height format=$internalFormat status=complete",
        )
    }

    /**
     * 释放资源
     */
    fun release() {
        if (!isInitialized) return

        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        engineTonePass.release()
        hncsOutputLinearPass.release()
        adjustmentPass.release()
        srgbPass.release()
        sharpenPass.release()
        mgcSharpen.release()
        mgcDenoise.release()
        raisrTransfer.release()
        outputPass.release()
        inlineLutProcessor?.releaseInCurrentContext()
        inlineLutProcessor = null
        hdrReferencePass.release()
        hdrSidecarPass.release()
        if (hdrSidecarTextures.isNotEmpty()) {
            MgcGlesSurfaces.deleteTextures(*hdrSidecarTextures.keys.toIntArray())
            hdrSidecarTextures.clear()
        }
        filmicHighlightReconstructionAlgorithm.release()

        demosaicNoisePropagationCalibrator.release()
        vgnDemosaicAlgorithm.release()
        sabreResolveDemosaicAlgorithm.release()
        quadBayerReconstruction.release()
        profileGainTableAlgorithm.release()
        linearRcdPass.release()
        warpRectilinearPass.release()
        linearUintToFloatPass.release()
        linearFloatToUintPass.release()
        linearRgbExpandPass.release()
        releaseMgcDenoiseTarget()

        if (exportedStackTextureIds.isNotEmpty()) {
            if (rawTextureId in exportedStackTextureIds) {
                rawTextureId = 0
            }
            GLES30.glDeleteTextures(
                exportedStackTextureIds.size,
                exportedStackTextureIds.toIntArray(),
                0,
            )
            exportedStackTextureIds.clear()
        }
        if (rawTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(rawTextureId), 0)
        releaseProfileGainTableTexture()
        if (demosaicTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(demosaicTextureId), 0)
        if (linearOutputTextureId != 0) GLES30.glDeleteTextures(
            1,
            intArrayOf(linearOutputTextureId),
            0
        )
        if (demosaicFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(demosaicFramebufferId),
            0
        )
        if (linearOutputFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(linearOutputFramebufferId),
            0
        )
        if (combinedTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(combinedTextureId), 0)
        if (combinedFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(combinedFramebufferId),
            0
        )
        if (engineToneTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(engineToneTextureId), 0)
        if (engineToneFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(engineToneFramebufferId),
            0
        )
        if (adjustmentTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(adjustmentTextureId), 0)
        if (adjustmentFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(adjustmentFramebufferId),
            0
        )
        if (hdrReferenceTextureId != 0) GLES30.glDeleteTextures(
            1,
            intArrayOf(hdrReferenceTextureId),
            0
        )
        if (hdrReferenceFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(hdrReferenceFramebufferId),
            0
        )
        if (sharpenTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(sharpenTextureId), 0)
        if (sharpenFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(sharpenFramebufferId),
            0
        )
        if (outputTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(outputTextureId), 0)

        if (outputFramebufferId != 0) GLES30.glDeleteFramebuffers(
            1,
            intArrayOf(outputFramebufferId),
            0
        )
        outputTransfer.release()
        outputRgba8Transfer.release()

        if (lensShadingTextureId != 0) GLES30.glDeleteTextures(
            1,
            intArrayOf(lensShadingTextureId),
            0
        )
        if (dummyShadingTextureId != 0) GLES30.glDeleteTextures(
            1,
            intArrayOf(dummyShadingTextureId),
            0
        )

        EGL14.eglMakeCurrent(
            eglDisplay,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_SURFACE,
            EGL14.EGL_NO_CONTEXT
        )
        EGL14.eglDestroySurface(eglDisplay, eglSurface)
        EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)

        isInitialized = false
        instance = null
        PLog.d(TAG, "RawDemosaicProcessor released")
    }
}
