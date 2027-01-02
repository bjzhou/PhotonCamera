package com.hinnka.mycamera.lut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.*
import android.os.SystemClock
import com.hinnka.mycamera.livephoto.LivePhotoRecorder
import com.hinnka.mycamera.livephoto.resolveLivePhotoRotationDegrees
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.preview.EyeFocusPreviewFrame
import com.hinnka.mycamera.preview.EyeFocusProcessingTiming
import com.hinnka.mycamera.raw.ColorSpace
import com.hinnka.mycamera.screencapture.PhantomPipCrop
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.PreviewRawFrame
import com.hinnka.mycamera.camera.PreviewRawFrameChannel
import com.hinnka.mycamera.camera.PreviewRawGpuBenchmarkResult
import com.hinnka.mycamera.camera.PreviewYuvFrameChannel
import com.hinnka.mycamera.stabilization.DEFAULT_VIDEO_STABILIZATION_LOOKAHEAD
import com.hinnka.mycamera.stabilization.RealtimeStabilizationCoordinator
import com.hinnka.mycamera.stabilization.StabilizationImageReader
import com.hinnka.mycamera.stabilization.StabilizationUseCase
import com.hinnka.mycamera.stabilization.normalizeStabilizationLookahead
import com.hinnka.mycamera.stabilization.normalizeStabilizationStrength
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.video.VideoLogProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import com.hinnka.mycamera.raw.RawEnginePreviewPlan
import com.hinnka.mycamera.raw.RawEnginePreviewSettings
import com.hinnka.mycamera.raw.RawForwardPreviewEngineGl
import com.hinnka.mycamera.raw.RawPreviewDemosaicGl
import com.hinnka.mycamera.raw.MgcGlesSurfaces
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * LUT 渲染器
 * 
 * 实现 GLSurfaceView.Renderer 接口，负责：
 * 1. 从相机 SurfaceTexture 获取帧
 * 2. 应用 3D LUT 颜色变换
 * 3. 渲染到屏幕
 */
enum class PreviewCaptureSource {
    FinalDisplay,
    Original
}

class LutRenderer(context: Context) : GLSurfaceView.Renderer {
    private val appContext = context.applicationContext
    companion object {
        private const val TAG = "LutRenderer"

        // 属性位置
        private const val POSITION_COMPONENT_COUNT = 2
        private const val TEXTURE_COORD_COMPONENT_COUNT = 2
        private const val BYTES_PER_FLOAT = 4
        private const val BYTES_PER_SHORT = 2
        private const val DEFAULT_PREVIEW_CAPTURE_MAX_LONG_EDGE = 1080
        private const val EYE_FOCUS_SAMPLE_MAX_LONG_EDGE = 480
        private const val EYE_FOCUS_MAX_SAMPLE_FPS = 30L
        private const val EYE_FOCUS_MIN_SAMPLE_INTERVAL_NS =
            (1_000_000_000L + EYE_FOCUS_MAX_SAMPLE_FPS - 1L) / EYE_FOCUS_MAX_SAMPLE_FPS
        private const val EYE_FOCUS_INITIAL_SAMPLE_INTERVAL_NS = 100_000_000L
        private const val EYE_FOCUS_MAX_SAMPLE_INTERVAL_NS = 5_000_000_000L
        private const val EYE_FOCUS_TIMING_EMA_ALPHA = 0.25
        private const val EYE_FOCUS_TIMING_HEADROOM = 1.15
        private const val EYE_FOCUS_TIMING_LOG_INTERVAL_MS = 2_000L
        private const val CLARITY_PYRAMID_LEVELS = 3
    }

    private val colorProgramCache = PreviewColorProgramCache()
    private val yuvEnginePreview = RawEnginePreviewGl()
    private var yuvEnginePreviewPlan: RawEnginePreviewPlan? = null
    private val previewTiming = VideoRenderTiming.create("viewfinder")
    private val rawTiming = previewTiming ?: VideoRenderTiming.forRawPreviewBenchmark()
    private val eyeFocusReadback = PreviewEyeFocusReadbackGl(previewTiming)
    private val rawPreviewDemosaic = RawPreviewDemosaicGl(rawTiming)
    private val rawPreviewEngine = RawForwardPreviewEngineGl(appContext, rawTiming) {
        requestPreviewRender(PreviewRenderRequest.SETTINGS)
    }
    private val rawPreviewStabilization = RawPreviewStabilizationGl()
    private val adaptivePreview = RawAdaptivePreviewGl(appContext, rawTiming)
    private val mgcEisRenderer = MgcEisRenderer(TAG, previewTiming)
    private val previewYuvRenderer = PreviewYuvRenderer(TAG, previewTiming)
    private val sharedRgbPreviewRenderer = SharedEisRgbPreviewRenderer(TAG)
    private val focusMagnifier = FocusMagnifierGl(context.resources.displayMetrics.density)
    private var focusMagnifierTopInsetPx: Int? = null
    private var sharedRgbChannel: SharedEisRgbFrameChannel? = null
    private var sharedRgbConsumer: SharedEisRgbFrameChannel.Consumer? = null
    private var previewYuvChannel: PreviewYuvFrameChannel? = null
    private val previewYuvFrameAvailable: () -> Unit = { requestPreviewRender(PreviewRenderRequest.YUV) }
    private val previewYuvMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private var previewRawChannel: PreviewRawFrameChannel? = null
    private val previewRawFrameAvailable: () -> Unit = { requestPreviewRender(PreviewRenderRequest.RAW) }

    private data class PreviewCaptureRequest(
        val width: Int,
        val height: Int,
        val source: PreviewCaptureSource,
        val onCaptured: (Bitmap, RawThumbnailSnapshot?) -> Unit,
        val captureRawSnapshot: Boolean = false,
        val usesViewportGeometry: Boolean = false,
        val deferEyeFocusReadback: Boolean = false,
    )

    // 纹理 ID
    private var cameraTextureId: Int = 0
    private var lutTextureId: Int = 0
    private var baselineLutTextureId: Int = 0
    private val basicToneTextures = BasicToneGlTextures()

    // 缓冲区
    private var vertexBufferId: Int = 0
    private var texCoordBufferId: Int = 0
    private var indexBufferId: Int = 0
    private var pboId: Int = 0
    private val meteringPboIds = IntArray(2)
    private val histogramPboIds = IntArray(2)
    private val meteringPboFences = LongArray(2)
    private val meteringPboSettings = arrayOfNulls<PreviewMeteringSettings>(meteringPboIds.size)
    private val meteringPboHasSeparateHistogram = BooleanArray(meteringPboIds.size)
    private var meteringPboIndex = 0

    // 测光相关纹理和 FBO
    private var meteringFboId: Int = 0
    private var meteringTextureId: Int = 0
    private val METERING_SIZE = 32

    private val meteringExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val meteringDispatchInFlight = AtomicBoolean(false)
    private var captureFboId: Int = 0
    private var captureTextureId: Int = 0
    private var passthroughProgramId: Int = 0
    private var uPassMVPMatrixLocation: Int = 0
    private var uPassSTMatrixLocation: Int = 0
    private var uPassCropRectLocation: Int = 0
    private var uPassCameraTextureLocation: Int = 0
    private var aPassPositionLocation: Int = 0
    private var aPassTexCoordLocation: Int = 0
    
    // FBO 相关
    private var fboId: Int = 0
    private var fboTextureId: Int = 0
    private var fboWidth: Int = 0
    private var fboHeight: Int = 0
    private var stackFboId: Int = 0
    private var stackTextureId: Int = 0
    private var stackFboWidth: Int = 0
    private var stackFboHeight: Int = 0

    // Copy Shader (FBO -> Screen)
    private var copyProgramId: Int = 0
    private var uCopyTextureLoc: Int = 0
    private var uCopyMVPMatrixLoc: Int = 0
    private var uCopySTMatrixLoc: Int = 0
    private var uCopyCropRectLoc: Int = 0
    private var aCopyPositionLoc: Int = 0
    private var aCopyTexCoordLoc: Int = 0

    // 曲线纹理
    private var curveTextureId: Int = 0
    private var baselineCurveTextureId: Int = 0

    @Volatile
    var curveEnabled: Boolean = false

    @Volatile
    var baselineCurveEnabled: Boolean = false

    @Volatile
    var pendingCurveBuffer: java.nio.ByteBuffer? = null

    @Volatile
    var baselinePendingCurveBuffer: java.nio.ByteBuffer? = null

    @Volatile
    var masterCurvePoints: FloatArray? = null

    @Volatile
    var redCurvePoints: FloatArray? = null

    @Volatile
    var greenCurvePoints: FloatArray? = null

    @Volatile
    var blueCurvePoints: FloatArray? = null

    @Volatile
    var baselineRecipeParams: com.hinnka.mycamera.model.ColorRecipeParams =
        com.hinnka.mycamera.model.ColorRecipeParams.DEFAULT

    // HDF 实时预览资源
    private var hdfExtractBlurHProgram: Int = 0
    private var hdfBlurVProgram: Int = 0
    private var hdfCompositeProgram: Int = 0
    private var softLightBlurHProgram: Int = 0
    private var hdfTexId = IntArray(2)
    private var hdfFboId = IntArray(2)
    private var hdfWidth: Int = 0
    private var hdfHeight: Int = 0
    private var softLightTexId = IntArray(2)
    private var softLightFboId = IntArray(2)
    private var softLightWidth: Int = 0
    private var softLightHeight: Int = 0
    private var postProcessScratchFboId: Int = 0
    private var postProcessScratchTextureId: Int = 0
    private var postProcessScratchWidth: Int = 0
    private var postProcessScratchHeight: Int = 0

    // 清晰度实时预览资源（仅参数非零时懒加载和执行）
    private var clarityDownsampleProgram: Int = 0
    private var clarityCompositeProgram: Int = 0
    private var clarityPyramidTextureIds = IntArray(CLARITY_PYRAMID_LEVELS)
    private var clarityPyramidFboIds = IntArray(CLARITY_PYRAMID_LEVELS)
    private var clarityPyramidWidths = IntArray(CLARITY_PYRAMID_LEVELS)
    private var clarityPyramidHeights = IntArray(CLARITY_PYRAMID_LEVELS)
    private var clarityOutputTextureId: Int = 0
    private var clarityOutputFboId: Int = 0
    private var clarityOutputWidth: Int = 0
    private var clarityOutputHeight: Int = 0
    private val filmGrainGl = FilmGrainGl(TAG)
    private val highlightDiffusionGl = HighlightDiffusionGl(TAG)
    private val previewLiteEffects = PreviewLiteEffectsGl(TAG)
    private val toneBase = ToneBaseGl(TAG)
    private var filmGrainSourceTextureId: Int = 0
    private var filmGrainSourceFboId: Int = 0
    private var filmGrainSourceWidth: Int = 0
    private var filmGrainSourceHeight: Int = 0

    // Focus Peaking 实时预览资源
    private var focusPeakingProgramId: Int = 0
    private var uPeakInputTexLoc: Int = 0
    private var uPeakTexelSizeLoc: Int = 0
    private var uPeakColorLoc: Int = 0
    private var aPeakPositionLoc: Int = 0
    private var aPeakTexCoordLoc: Int = 0
    private var focusPeakingFboId: Int = 0
    private var focusPeakingTextureId: Int = 0
    private var focusPeakingFboWidth: Int = 0
    private var focusPeakingFboHeight: Int = 0

    // SurfaceTexture 变换矩阵
    private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val mgcEisPresentationTransform = MgcEisPresentationTransform()

    // MVP 变换矩阵（用于 center crop）
    private val mvpMatrix = FloatArray(16)

    // 相机 SurfaceTexture
    private var surfaceTexture: SurfaceTexture? = null

    private val frameAvailable = AtomicBoolean(false)
    private var stabilizationCoordinator: RealtimeStabilizationCoordinator? = null
    @Volatile
    private var stabilizationSession: RealtimeStabilizationCoordinator.Session? = null
    @Volatile
    private var stabilizationSessionStarted = false
    private var previewStabilizationUseCase: StabilizationUseCase? = null
    private var previewStabilizationStrength = 0f
    private var currentCameraTextureSource = PreviewColorTextureSource.EXTERNAL_OES
    /** Transfer of the buffer currently latched in [surfaceTexture]. */
    private var oesFrameIsHlg = false
    private var currentCameraTextureTarget = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
    private var currentCameraTextureId = 0
    private var currentCameraTextureMatrix: FloatArray = stMatrix
    private var currentCameraTextureWidth = 0
    private var currentCameraTextureHeight = 0
    private var currentFrameTimestampNs = 0L
    private var currentFrameOpticallyInverted = false
    var frameOpticalInversionResolver: ((Long) -> Boolean)? = null
    private var lastDrawnCameraFrameTimestampNs = 0L
    private data class RawPreview(
        val source: RawPreviewDemosaicGl.Frame,
        val sessionGeneration: Long,
        val cameraId: String,
        val timestampNs: Long,
        val matrix: FloatArray,
    )

    private var currentRawPreview: RawPreview? = null
    private var currentTextureIsRaw = false
    private var lastQueuedRawTimestampNs = 0L
    private var rawStreamGeneration = Long.MIN_VALUE
    private var presentedRawGeneration = Long.MIN_VALUE
    private var lastSubmittedRawTimestampNs = 0L
    private var lastRawAdaptiveMode: RawAdaptiveExposureMode? = null
    private var lastDevelopedRawInput: RawForwardPreviewEngineGl.PreparedFrame? = null
    private var lastDevelopedRawGainRevision = 0L
    private var lastDevelopedRawTexture = 0
    private var rawStabilizationActive = false

    @Volatile private var adaptivePreviewSettings = RawAdaptivePreviewSettings()

    // 标记 Surface 是否已创建（GL 上下文是否可用）
    private var surfaceReady = false
    @Volatile
    private var renderingPaused = false

    // 待处理的 LUT 配置（Surface 创建前设置的 LUT）
    private var pendingLutConfig: LutConfig? = null
    private var pendingBaselineLutConfig: LutConfig? = null
    private var creativeRecipeParams: ColorRecipeParams? = null

    // LUT 配置
    private var currentLutConfig: LutConfig? = null
    private var currentBaselineLutConfig: LutConfig? = null
    private var lutSize: Float = 32f
    private var baselineLutSize: Float = 32f

    // LUT 强度 (0.0 - 2.0)，超过 1.0 沿 LUT 色差外推。
    @Volatile
    var lutIntensity: Float = 1.0f

    // LUT 是否启用
    @Volatile
    var lutEnabled: Boolean = false

    @Volatile
    var isAutoFocus: Boolean = true

    @Volatile
    var focusPeakingEnabled: Boolean = true

    @Volatile
    var isEyeFocusBusy: Boolean = false

    @Volatile
    var onEyeFocusInputAvailable: ((EyeFocusPreviewFrame) -> Unit)? = null

    private val eyeFocusTimingLock = Any()
    @Volatile
    private var eyeFocusSampleIntervalNanos = EYE_FOCUS_INITIAL_SAMPLE_INTERVAL_NS
    private var eyeFocusCaptureDurationEmaNanos = 0.0
    private var eyeFocusProcessingDurationEmaNanos = 0.0
    private var eyeFocusEndToEndDurationEmaNanos = 0.0
    private var lastEyeFocusTimingLogElapsedMs = 0L
    private var lastEyeFocusSampleTimeNanos = 0L
    @Volatile
    private var eyeFocusPauseGeneration = 0L

    fun updateEyeFocusTiming(timing: EyeFocusProcessingTiming) {
        if (
            timing.captureDurationNanos <= 0L ||
            timing.processingDurationNanos <= 0L ||
            timing.endToEndDurationNanos <= 0L
        ) {
            return
        }

        synchronized(eyeFocusTimingLock) {
            eyeFocusCaptureDurationEmaNanos = updateTimingEma(
                eyeFocusCaptureDurationEmaNanos,
                timing.captureDurationNanos.toDouble(),
            )
            eyeFocusProcessingDurationEmaNanos = updateTimingEma(
                eyeFocusProcessingDurationEmaNanos,
                timing.processingDurationNanos.toDouble(),
            )
            eyeFocusEndToEndDurationEmaNanos = updateTimingEma(
                eyeFocusEndToEndDurationEmaNanos,
                timing.endToEndDurationNanos.toDouble(),
            )

            val measuredWorkNanos = maxOf(
                eyeFocusEndToEndDurationEmaNanos,
                eyeFocusCaptureDurationEmaNanos + eyeFocusProcessingDurationEmaNanos,
            )
            eyeFocusSampleIntervalNanos =
                (measuredWorkNanos * EYE_FOCUS_TIMING_HEADROOM)
                    .toLong()
                    .coerceIn(
                        EYE_FOCUS_MIN_SAMPLE_INTERVAL_NS,
                        EYE_FOCUS_MAX_SAMPLE_INTERVAL_NS,
                    )

            val nowElapsedMs = SystemClock.elapsedRealtime()
            if (nowElapsedMs - lastEyeFocusTimingLogElapsedMs >= EYE_FOCUS_TIMING_LOG_INTERVAL_MS) {
                lastEyeFocusTimingLogElapsedMs = nowElapsedMs
                /*PLog.d(
                    TAG,
                    "Eye focus cadence: intervalMs=${eyeFocusSampleIntervalNanos / 1_000_000f}, " +
                        "captureMs=${eyeFocusCaptureDurationEmaNanos / 1_000_000.0}, " +
                        "processingMs=${eyeFocusProcessingDurationEmaNanos / 1_000_000.0}, " +
                        "endToEndMs=${eyeFocusEndToEndDurationEmaNanos / 1_000_000.0}",
                )*/
            }
        }
    }

    private fun updateTimingEma(previous: Double, sample: Double): Double {
        return if (previous <= 0.0) {
            sample
        } else {
            previous + (sample - previous) * EYE_FOCUS_TIMING_EMA_ALPHA
        }
    }

    private fun resetEyeFocusTiming() {
        synchronized(eyeFocusTimingLock) {
            eyeFocusSampleIntervalNanos = EYE_FOCUS_INITIAL_SAMPLE_INTERVAL_NS
            eyeFocusCaptureDurationEmaNanos = 0.0
            eyeFocusProcessingDurationEmaNanos = 0.0
            eyeFocusEndToEndDurationEmaNanos = 0.0
            lastEyeFocusTimingLogElapsedMs = 0L
        }
        lastEyeFocusSampleTimeNanos = 0L
    }

    @Volatile
    var baselineLutEnabled: Boolean = false

    // 色彩配方参数
    @Volatile
    var colorRecipeEnabled: Boolean = false

    /**
     * Replaces the multi-pass preview effects (highlights / shadows tone map, clarity pyramid,
     * soft light, bloom, red halation, film grain pass) with single-pass approximations inside the
     * colour pass. Capture and video keep the full implementations.
     */
    @Volatile
    var previewLiteEffectsEnabled: Boolean = true

    @Volatile
    var baselineColorRecipeEnabled: Boolean = false

    private data class PreviewMeteringSettings(
        val point: Pair<Float, Float>? = null,
        val mode: MeteringMode = MeteringMode.SYSTEM_DEFAULT,
        val followsEye: Boolean = false,
    )

    @Volatile
    private var previewMetering = PreviewMeteringSettings()

    fun setPreviewMetering(point: Pair<Float, Float>?, mode: MeteringMode, followsEye: Boolean) {
        previewMetering = PreviewMeteringSettings(point, mode, followsEye && point != null)
    }

    private val cropRect = floatArrayOf(0f, 0f, 1f, 1f)

    @Volatile
    var meteringEnabled: Boolean = true

    @Volatile
    var exposure: Float = 0f // -2.0 ~ +2.0

    @Volatile
    var contrast: Float = 1f // 0.5 ~ 1.5

    @Volatile
    var saturation: Float = 1f // 0.0 ~ 2.0

    @Volatile
    var temperature: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var tint: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var fade: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var vibrance: Float = 1f // 0.0 ~ 2.0

    @Volatile
    var tonality: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var highlights: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var shadows: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var filmGrain: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var vignette: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var flash: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var bleachBypass: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var clarity: Float = 0f // -1.0 ~ +1.0

    @Volatile
    var sharpness: Float = 0f // -1.0 ~ +1.0，sRGB 锐度

    @Volatile
    var bloom: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var softLight: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var chromaticAberration: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var noise: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var lowRes: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var halation: Float = 0f // 0.0 ~ 1.0

    @Volatile
    var redHalation: Float = 0f // 0.0 ~ 1.0

    @Volatile var primaryRedHue: Float = 0f
    @Volatile var primaryRedSaturation: Float = 0f
    @Volatile var primaryRedLightness: Float = 0f
    @Volatile var primaryGreenHue: Float = 0f
    @Volatile var primaryGreenSaturation: Float = 0f
    @Volatile var primaryGreenLightness: Float = 0f
    @Volatile var primaryBlueHue: Float = 0f
    @Volatile var primaryBlueSaturation: Float = 0f
    @Volatile var primaryBlueLightness: Float = 0f
    @Volatile var gradingShadowHue: Float = 0f
    @Volatile var gradingShadowAmount: Float = 0f
    @Volatile var gradingShadowLuminance: Float = 0f
    @Volatile var gradingMidtoneHue: Float = 0f
    @Volatile var gradingMidtoneAmount: Float = 0f
    @Volatile var gradingMidtoneLuminance: Float = 0f
    @Volatile var gradingHighlightHue: Float = 0f
    @Volatile var gradingHighlightAmount: Float = 0f
    @Volatile var gradingHighlightLuminance: Float = 0f
    @Volatile var gradingBalance: Float = 0f
    @Volatile var gradingBlending: Float = 0.5f

    private val lchHueAdjustments = FloatArray(LCH_COLOR_BAND_COUNT)
    private val lchChromaAdjustments = FloatArray(LCH_COLOR_BAND_COUNT)
    private val lchLightnessAdjustments = FloatArray(LCH_COLOR_BAND_COUNT)

    // 渲染尺寸
    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0
    private var photoCaptureWidth: Int = 0
    private var photoCaptureHeight: Int = 0
    private var lastLoggedSpatialEffectScale: Float = -1f

    // 历史高光点记录（用于增加稳定性，减少跳动）
    private var lastBestX = -1
    private var lastBestY = -1

    // 预览尺寸
    private var previewWidth: Int = 1920
    private var previewHeight: Int = 1080
    private var stabilizationInputWidth: Int = 1920
    private var stabilizationInputHeight: Int = 1080
    private var sensorOrientation: Int = 0
    private var calibrationOffset: Int = 0
    private var deviceRotation: Int = 0
    private var lensFacing: Int = 1 // CameraCharacteristics.LENS_FACING_BACK

    // 回调
    var onSurfaceTextureAvailable: ((SurfaceTexture) -> Unit)? = null
    @Volatile var onRequestRender: (() -> Unit)? = null
    var onHistogramUpdated: ((IntArray) -> Unit)? = null
    var onMeteringUpdated: ((Double, Double) -> Unit)? = null
    var onHighlightPointUpdated: ((Float, Float) -> Unit)? = null
    var onFirstFrameRendered: (() -> Unit)? = null
    // 仅在有等待者时安装；时间戳属于已经完成所有预览 pass 的画面。
    var onPreviewFrameRendered: ((Long) -> Unit)? = null

    internal fun recordPreviewRenderRequest(reason: PreviewRenderRequest) {
        previewTiming?.recordPreviewRequest(reason)
    }

    private fun requestPreviewRender(reason: PreviewRenderRequest) {
        val requestRender = onRequestRender ?: return
        recordPreviewRenderRequest(reason)
        requestRender()
    }

    // Live Photo 录制器
    var livePhotoRecorder: LivePhotoRecorder? = null
    private class LivePhotoFrameSlot(
        val fboId: Int,
        val textureId: Int,
        val width: Int,
        val height: Int,
        val inUse: AtomicBoolean = AtomicBoolean(false),
        @Volatile var retired: Boolean = false,
        var deleted: Boolean = false,
    )
    private val livePhotoSlots = mutableListOf<LivePhotoFrameSlot>()
    private val retiredLivePhotoSlots = ConcurrentLinkedQueue<LivePhotoFrameSlot>()
    private var livePhotoSlotWidth = 0
    private var livePhotoSlotHeight = 0
    private var nextLivePhotoSlotIndex = 0
    private var lastLivePhotoFrameTimestampNs = 0L
    private var lastLivePhotoRecorderRef: LivePhotoRecorder? = null
    @Volatile
    var videoLogProfile: VideoLogProfile = VideoLogProfile.OFF

    // 预览帧捕获请求仅在 GL 线程中写入和消费。
    private val pendingPreviewCaptureRequests = ArrayDeque<PreviewCaptureRequest>()
    private var captureWidth = 512
    private var captureHeight = 512
    private var captureAspectRatio = 0f
    private var captureMaxLongEdge = DEFAULT_PREVIEW_CAPTURE_MAX_LONG_EDGE
    private var lastCaptureWidth = 0
    private var lastCaptureHeight = 0
    private var firstFrameRendered = false

    /**
     * Surface 创建时调用
     */
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        PLog.d(TAG, "onSurfaceCreated")
        previewRawChannel?.noteRenderReconfigured()

        // Context lost or new, reset all resource IDs and cached state
        resetGlResourceState()

        // 设置清屏颜色
        GLES30.glClearColor(0f, 0f, 0f, 1f)

        // 创建着色器程序
        initShaderProgram()

        // 创建顶点缓冲
        initBuffers()

        // 创建相机纹理
        cameraTextureId = GlUtils.createOESTexture()

        // 创建 SurfaceTexture
        frameAvailable.set(false)
        surfaceTexture = SurfaceTexture(cameraTextureId).apply {
            setDefaultBufferSize(previewWidth, previewHeight)
            setOnFrameAvailableListener {
                frameAvailable.set(true)
                if (previewStabilizationUseCase == null ||
                    stabilizationCoordinator?.isCurrentCameraSupported != true
                ) {
                    requestPreviewRender(PreviewRenderRequest.OES)
                }
            }
        }

        // 初始化测光 FBO
        initMeteringFbo()

        // 标记 Surface 已创建
        surfaceReady = true

        // 如果有 LUT 配置，现在设置它（恢复由于 Context 丢失失效的纹理）
        (pendingLutConfig ?: currentLutConfig)?.let { config ->
            pendingLutConfig = null
            setLutInternal(config)
        }
        (pendingBaselineLutConfig ?: currentBaselineLutConfig)?.let { config ->
            pendingBaselineLutConfig = null
            setBaselineLutInternal(config)
        }
        // The recipe survives EGL recreation. Requeue its texture independently of UI updates.
        if (needsCreativeCurveTexture()) queueCreativeCurveTexture()
        if (needsBaselineCurveTexture()) queueBaselineCurveTexture()

        // 通知调用者 SurfaceTexture 已准备好
        surfaceTexture?.let { onSurfaceTextureAvailable?.invoke(it) }

        GlUtils.checkGlError("initShaderProgram")
    }

    /**
     * 重置所有 GL 资源 ID 和缓存状态。
     * 当 GL Context 被重新创建时（例如 App 切回前台），旧的资源 ID 已失效。
     * 重置状态可确保在后续渲染中按需重新创建有效资源。
     */
    private fun resetGlResourceState() {
        colorProgramCache.reset()
        yuvEnginePreview.reset()
        previewLiteEffects.reset()
        toneBase.reset()
        rawPreviewDemosaic.resetAfterContextLoss()
        rawPreviewEngine.resetAfterContextLoss()
        rawPreviewStabilization.resetAfterContextLoss()
        adaptivePreview.reset()
        mgcEisRenderer.resetAfterContextLoss()
        previewYuvRenderer.resetAfterContextLoss()
        previewTiming?.resetAfterContextLoss()
        sharedRgbPreviewRenderer.resetAfterContextLoss()
        focusMagnifier.resetAfterContextLoss()
        cameraTextureId = 0
        currentCameraTextureId = 0
        oesFrameIsHlg = false
        currentCameraTextureSource = PreviewColorTextureSource.EXTERNAL_OES
        currentCameraTextureTarget = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        currentCameraTextureMatrix = stMatrix
        currentFrameTimestampNs = 0L
        currentFrameOpticallyInverted = false
        lastDrawnCameraFrameTimestampNs = 0L
        currentRawPreview = null
        currentTextureIsRaw = false
        lastQueuedRawTimestampNs = 0L
        rawStreamGeneration = Long.MIN_VALUE
        presentedRawGeneration = Long.MIN_VALUE
        lastSubmittedRawTimestampNs = 0L
        lastDevelopedRawInput = null
        lastDevelopedRawGainRevision = 0L
        lastDevelopedRawTexture = 0
        rawStabilizationActive = false
        lutTextureId = 0
        baselineLutTextureId = 0
        basicToneTextures.reset()
        vertexBufferId = 0
        texCoordBufferId = 0
        indexBufferId = 0
        pboId = 0
        eyeFocusReadback.resetAfterContextLoss()
        resetPixelPackState(meteringPboIds, meteringPboFences)
        histogramPboIds.fill(0)
        meteringPboSettings.fill(null)
        meteringPboHasSeparateHistogram.fill(false)
        meteringPboIndex = 0
        meteringFboId = 0
        meteringTextureId = 0
        captureFboId = 0
        captureTextureId = 0
        passthroughProgramId = 0
        isEyeFocusBusy = false
        resetEyeFocusTiming()
        fboId = 0
        fboTextureId = 0
        fboWidth = 0
        fboHeight = 0
        stackFboId = 0
        stackTextureId = 0
        stackFboWidth = 0
        stackFboHeight = 0
        livePhotoSlots.clear()
        retiredLivePhotoSlots.clear()
        livePhotoSlotWidth = 0
        livePhotoSlotHeight = 0
        nextLivePhotoSlotIndex = 0
        lastLivePhotoFrameTimestampNs = 0L
        lastLivePhotoRecorderRef = null
        copyProgramId = 0
        hdfExtractBlurHProgram = 0
        hdfBlurVProgram = 0
        hdfCompositeProgram = 0
        softLightBlurHProgram = 0
        hdfTexId = IntArray(2)
        hdfFboId = IntArray(2)
        hdfWidth = 0
        hdfHeight = 0
        softLightTexId = IntArray(2)
        softLightFboId = IntArray(2)
        softLightWidth = 0
        softLightHeight = 0
        postProcessScratchFboId = 0
        postProcessScratchTextureId = 0
        postProcessScratchWidth = 0
        postProcessScratchHeight = 0
        clarityDownsampleProgram = 0
        clarityCompositeProgram = 0
        clarityPyramidTextureIds = IntArray(CLARITY_PYRAMID_LEVELS)
        clarityPyramidFboIds = IntArray(CLARITY_PYRAMID_LEVELS)
        clarityPyramidWidths = IntArray(CLARITY_PYRAMID_LEVELS)
        clarityPyramidHeights = IntArray(CLARITY_PYRAMID_LEVELS)
        clarityOutputTextureId = 0
        clarityOutputFboId = 0
        clarityOutputWidth = 0
        clarityOutputHeight = 0
        filmGrainGl.resetAfterContextLoss()
        highlightDiffusionGl.resetAfterContextLoss()
        filmGrainSourceTextureId = 0
        filmGrainSourceFboId = 0
        filmGrainSourceWidth = 0
        filmGrainSourceHeight = 0
        focusPeakingProgramId = 0
        focusPeakingFboId = 0
        focusPeakingTextureId = 0
        focusPeakingFboWidth = 0
        focusPeakingFboHeight = 0
        lastCaptureWidth = 0
        lastCaptureHeight = 0
        viewportWidth = 0
        viewportHeight = 0
        curveTextureId = 0
        baselineCurveTextureId = 0
        firstFrameRendered = false
    }

    /**
     * Surface 尺寸变化时调用
     */
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        // PLog.d(TAG, "onSurfaceChanged: ${width}x${height}")

        viewportWidth = width
        viewportHeight = height

        GLES30.glViewport(0, 0, width, height)

        initMeteringFbo()

        // 更新 MVP 矩阵以处理 center crop
        updateMVPMatrix()

        GlUtils.checkGlError("onSurfaceChanged")
    }

    private fun initFbo(width: Int, height: Int) {
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            fboId = 0
        }
        if (fboTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(fboTextureId), 0)
            fboTextureId = 0
        }
        if (stackFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(stackFboId), 0)
            stackFboId = 0
        }
        if (stackTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(stackTextureId), 0)
            stackTextureId = 0
        }
        fboWidth = 0
        fboHeight = 0
        stackFboWidth = 0
        stackFboHeight = 0

        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        fboId = ids[0]

        GLES30.glGenTextures(1, ids, 0)
        fboTextureId = ids[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height,
            0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, fboTextureId, 0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            PLog.e(TAG, "FBO init failed: $status")
        }

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        fboWidth = width
        fboHeight = height

        GLES30.glGenFramebuffers(1, ids, 0)
        stackFboId = ids[0]
        GLES30.glGenTextures(1, ids, 0)
        stackTextureId = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, stackTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, width, height,
            0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, stackFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, stackTextureId, 0
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        stackFboWidth = width
        stackFboHeight = height
    }

    private fun isMainFboReady(width: Int, height: Int): Boolean {
        return fboId != 0 &&
            fboTextureId != 0 &&
            stackFboId != 0 &&
            stackTextureId != 0 &&
            fboWidth == width &&
            fboHeight == height &&
            stackFboWidth == width &&
            stackFboHeight == height
    }

    private fun acquireLivePhotoSlot(width: Int, height: Int): LivePhotoFrameSlot? {
        if (width <= 0 || height <= 0) return null
        if (livePhotoSlots.isEmpty() || livePhotoSlotWidth != width || livePhotoSlotHeight != height) {
            retireLivePhotoSlots()
            drainRetiredLivePhotoSlots()
            livePhotoSlotWidth = width
            livePhotoSlotHeight = height
            nextLivePhotoSlotIndex = 0
            val ids = IntArray(1)
            for (i in 0 until 3) {
                GLES30.glGenFramebuffers(1, ids, 0)
                val slotFboId = ids[0]
                GLES30.glGenTextures(1, ids, 0)
                val slotTexId = ids[0]
                if (slotFboId == 0 || slotTexId == 0) {
                    if (slotFboId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(slotFboId), 0)
                    if (slotTexId != 0) GLES30.glDeleteTextures(1, intArrayOf(slotTexId), 0)
                    continue
                }
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, slotTexId)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height,
                    0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
                )
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, slotFboId)
                GLES30.glFramebufferTexture2D(
                    GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, slotTexId, 0,
                )
                val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
                if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                    PLog.e(TAG, "LivePhoto slot FBO init failed: status=$status")
                    GLES30.glDeleteFramebuffers(1, intArrayOf(slotFboId), 0)
                    GLES30.glDeleteTextures(1, intArrayOf(slotTexId), 0)
                } else {
                    livePhotoSlots.add(LivePhotoFrameSlot(slotFboId, slotTexId, width, height))
                }
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
        val count = livePhotoSlots.size
        if (count == 0) return null
        for (offset in 0 until count) {
            val idx = (nextLivePhotoSlotIndex + offset) % count
            val slot = livePhotoSlots[idx]
            if (slot.inUse.compareAndSet(false, true)) {
                nextLivePhotoSlotIndex = (idx + 1) % count
                return slot
            }
        }
        return null
    }

    private fun retireLivePhotoSlots(forceEnqueueAll: Boolean = false) {
        for (slot in livePhotoSlots) {
            slot.retired = true
            if (forceEnqueueAll || !slot.inUse.get()) {
                retiredLivePhotoSlots.add(slot)
            }
        }
        livePhotoSlots.clear()
        livePhotoSlotWidth = 0
        livePhotoSlotHeight = 0
        nextLivePhotoSlotIndex = 0
    }

    private fun drainRetiredLivePhotoSlots(forceDeleteInUse: Boolean = false) {
        while (true) {
            val slot = retiredLivePhotoSlots.poll() ?: break
            if (slot.deleted) continue
            if (!forceDeleteInUse && slot.inUse.get()) continue
            slot.deleted = true
            if (slot.fboId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(slot.fboId), 0)
            if (slot.textureId != 0) GLES30.glDeleteTextures(1, intArrayOf(slot.textureId), 0)
        }
    }

    private fun hasBaselineLayer(): Boolean {
        return (baselineLutEnabled && currentBaselineLutConfig != null) ||
            baselineColorRecipeEnabled ||
            !baselineRecipeParams.isDefault()
    }

    private fun hasCreativeLayer(): Boolean {
        return (lutEnabled && currentLutConfig != null) || colorRecipeEnabled
    }

    private fun getColorPassLocations(
        textureSource: PreviewColorTextureSource,
        lutConfig: LutConfig?,
        lutEnabled: Boolean,
        params: com.hinnka.mycamera.model.ColorRecipeParams,
        enableVideoLog: Boolean,
        sceneLinearInput: Boolean = false,
        includeEnginePreview: Boolean = false,
        hlgInput: Boolean = false,
    ): ColorPassLocations? {
        val variant = PreviewColorShaderVariant.forPass(
            textureSource = textureSource,
            params = params,
            lutConfig = lutConfig,
            lutEnabled = lutEnabled && lutConfig != null,
            videoLogEnabled = enableVideoLog && videoLogProfile.isEnabled,
            previewLite = previewLiteEffectsEnabled,
        )
        return colorProgramCache.get(
            variant.copy(
                sceneLinearInput = sceneLinearInput,
                includeEnginePreview = includeEnginePreview,
                hlgInput = hlgInput,
            )
        )
    }

    private fun drawColorPass(
        locations: ColorPassLocations,
        targetFboId: Int,
        width: Int,
        height: Int,
        sourceTextureTarget: Int,
        sourceTextureId: Int,
        sourceStMatrix: FloatArray,
        sourceCropRect: FloatArray,
        targetMvpMatrix: FloatArray,
        lutConfig: LutConfig?,
        lutTextureId: Int,
        lutSize: Float,
        lutEnabled: Boolean,
        params: com.hinnka.mycamera.model.ColorRecipeParams,
        curveTextureId: Int,
        curveEnabled: Boolean,
        enableVideoLog: Boolean,
        toneBaseOnly: Boolean = false,
        reusePreparedToneBase: Boolean = false,
        sceneLinearInput: Boolean = false,
        hlgInput: Boolean = false,
        sourceWidth: Int = if (sourceTextureTarget == GLES11Ext.GL_TEXTURE_EXTERNAL_OES) previewWidth else width,
        sourceHeight: Int = if (sourceTextureTarget == GLES11Ext.GL_TEXTURE_EXTERNAL_OES) previewHeight else height,
    ) {
        val shadowsHighlightsActive =
            ShadowsHighlightsShader.isActive(params.highlights, params.shadows)
        val shouldBuildToneBase = !toneBaseOnly && shadowsHighlightsActive &&
            !(reusePreparedToneBase && toneBase.isReady)
        if (shouldBuildToneBase &&
            toneBase.prepare(width, height) && toneBase.bindLevel0()
        ) {
            drawColorPass(
                locations = locations,
                targetFboId = targetFboId,
                width = width,
                height = height,
                sourceTextureTarget = sourceTextureTarget,
                sourceTextureId = sourceTextureId,
                sourceStMatrix = sourceStMatrix,
                sourceCropRect = sourceCropRect,
                targetMvpMatrix = targetMvpMatrix,
                lutConfig = lutConfig,
                lutTextureId = lutTextureId,
                lutSize = lutSize,
                lutEnabled = lutEnabled,
                params = params,
                curveTextureId = curveTextureId,
                curveEnabled = curveEnabled,
                enableVideoLog = enableVideoLog,
                toneBaseOnly = true,
                sceneLinearInput = sceneLinearInput,
                hlgInput = hlgInput,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
            )
            toneBase.buildLevels(::drawSimpleQuad)
        }
        val previewBlurTextureId = if (locations.previewBlur && !toneBaseOnly) {
            previewLiteEffects.render(
                sourceTarget = sourceTextureTarget,
                sourceTextureId = sourceTextureId,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                drawQuad = ::drawSimpleQuad,
                sceneLinearInput = sceneLinearInput,
                hlgInput = hlgInput,
            )
        } else {
            0
        }
        if (!toneBaseOnly) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFboId)
            GLES30.glViewport(0, 0, width, height)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glUseProgram(locations.programId)
        GLES30.glUniform1i(locations.uToneBaseOnlyLocation, if (toneBaseOnly) 1 else 0)
        if (locations.previewBlur) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + PreviewLiteEffectsGl.TEXTURE_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, previewBlurTextureId)
            GLES30.glUniform1i(locations.uPreviewBlurLocation, PreviewLiteEffectsGl.TEXTURE_UNIT)
            GLES30.glUniform1f(locations.uPreviewClarityLocation, params.clarity.coerceIn(-1f, 1f))
            GLES30.glUniform1f(locations.uPreviewSoftLightLocation, params.softLight)
            GLES30.glUniform1f(locations.uPreviewBloomLocation, params.bloom)
            GLES30.glUniform1f(locations.uPreviewRedHalationLocation, params.redHalation)
        }
        colorProgramCache.bindLogInput(locations)
        yuvEnginePreview.bind(locations.uEnginePreviewLutLocation)
        if (shadowsHighlightsActive) {
            if (toneBaseOnly) {
                toneBase.bindPlaceholders(locations.programId)
            } else {
                toneBase.bind(locations.programId)
            }
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(sourceTextureTarget, sourceTextureId)
        GLES30.glUniform1i(locations.uCameraTextureLocation, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(
            GLES30.GL_TEXTURE_3D,
            if (lutEnabled && lutTextureId != 0) lutTextureId else 0
        )
        GLES30.glUniform1i(locations.uLutTextureLocation, 1)

        GLES30.glUniformMatrix4fv(locations.uMVPMatrixLocation, 1, false, targetMvpMatrix, 0)
        GLES30.glUniformMatrix4fv(locations.uSTMatrixLocation, 1, false, sourceStMatrix, 0)
        GLES30.glUniform4f(
            locations.uCropRectLocation,
            sourceCropRect[0],
            sourceCropRect[1],
            sourceCropRect[2],
            sourceCropRect[3]
        )
        GLES30.glUniform1f(locations.uLutSizeLocation, lutSize)
        GLES30.glUniform1f(locations.uLutIntensityLocation, params.lutIntensity)
        GLES30.glUniform1i(locations.uLutEnabledLocation, if (lutEnabled && lutTextureId != 0) 1 else 0)
        GLES30.glUniform1i(locations.uLutMaskTypeLocation, 0)
        GLES30.glUniform1i(locations.uLutCurveLocation, LutShaderMappings.transferCurveId(lutConfig?.curve))
        GLES30.glUniform1i(
            locations.uLutColorSpaceLocation,
            LutShaderMappings.colorSpaceId(lutConfig?.colorSpace ?: ColorSpace.SRGB)
        )
        GLES30.glUniform1i(locations.uVideoLogEnabledLocation, if (enableVideoLog && videoLogProfile.isEnabled) 1 else 0)
        GLES30.glUniform1i(locations.uVideoLogCurveLocation, LutShaderMappings.transferCurveId(videoLogProfile.logCurve))
        GLES30.glUniform1i(locations.uVideoColorSpaceLocation, LutShaderMappings.colorSpaceId(videoLogProfile.colorSpace))

        val recipeEnabled = !params.isDefault()
        GLES30.glUniform1i(locations.uColorRecipeEnabledLocation, if (recipeEnabled) 1 else 0)
        if (recipeEnabled) {
            GLES30.glUniform1f(locations.uExposureLocation, params.exposure)
            GLES30.glUniform1f(locations.uContrastLocation, params.contrast)
            GLES30.glUniform1f(locations.uSaturationLocation, params.saturation)
            GLES30.glUniform1f(locations.uTemperatureLocation, params.temperature)
            GLES30.glUniform1f(locations.uTintLocation, params.tint)
            GLES30.glUniform1f(locations.uFadeLocation, params.fade)
            GLES30.glUniform1f(locations.uVibranceLocation, params.color)
            ShadowsHighlightsShader.bindUniformLocations(
                highlightsLocation = locations.uHighlightsLocation,
                shadowsLocation = locations.uShadowsLocation,
                highlights = params.highlights,
                shadows = params.shadows,
            )
            GLES30.glUniform1f(locations.uSharpeningLocation, params.sharpness.coerceIn(-1f, 1f))
            GLES30.glUniform1f(locations.uFilmGrainLocation, params.filmGrain)
            GLES30.glUniform1f(
                locations.uFilmGrainSeedLocation,
                FilmGrainShaders.frameSeed(currentFrameTimestampNs)
            )
            GLES30.glUniform1f(
                locations.uFilmGrainPixelScaleLocation,
                FilmGrainShaders.pixelScale(width, height)
            )
            GLES30.glUniform1f(locations.uVignetteLocation, params.vignette)
            GLES30.glUniform1f(locations.uFlashLocation, params.flash)
            GLES30.glUniform1f(locations.uBleachBypassLocation, params.bleachBypass)
            GLES30.glUniform1f(locations.uNoiseLocation, params.noise)
            GLES30.glUniform1f(locations.uNoiseSeedLocation, (System.currentTimeMillis() % 10000) / 1000f)
            GLES30.glUniform1f(locations.uLowResLocation, params.lowRes)
            GLES30.glUniform1f(locations.uAspectRatioLocation, width.toFloat() / maxOf(1, height).toFloat())
            GLES30.glUniform3f(
                locations.uGradingHuesLocation,
                params.gradingShadowHue,
                params.gradingMidtoneHue,
                params.gradingHighlightHue
            )
            GLES30.glUniform3f(
                locations.uGradingAmountsLocation,
                params.gradingShadowAmount,
                params.gradingMidtoneAmount,
                params.gradingHighlightAmount
            )
            GLES30.glUniform3f(
                locations.uGradingLuminancesLocation,
                params.gradingShadowLuminance,
                params.gradingMidtoneLuminance,
                params.gradingHighlightLuminance,
            )
            GLES30.glUniform1f(locations.uGradingBalanceLocation, params.gradingBalance)
            GLES30.glUniform1f(locations.uGradingBlendingLocation, params.gradingBlending)
            val lch = ColorRecipeGl.lchAdjustments(params)
            val primaryCalibrationMatrix = CameraRawCalibrationMatrix.build(params)
            ColorRecipeGl.bindLchAdjustments(
                locations.uLchHueAdjustmentsLocation,
                locations.uLchChromaAdjustmentsLocation,
                locations.uLchLightnessAdjustmentsLocation,
                lch
            )
            GLES30.glUniformMatrix3fv(locations.uPrimaryCalibrationMatrixLocation, 1, false, primaryCalibrationMatrix, 0)
        }

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (curveEnabled && curveTextureId != 0) curveTextureId else 0)
        GLES30.glUniform1i(locations.uCurveTextureLocation, 2)
        GLES30.glUniform1i(locations.uCurveEnabledLocation, if (curveEnabled && curveTextureId != 0) 1 else 0)

        basicToneTextures.bind(
            context = appContext,
            textureUnit = 3,
            samplerLocation = locations.uBasicToneLutLocation,
            intensityLocation = locations.uBasicToneIntensityLocation,
            amount = params.tonality,
        )

        GLES30.glUniform2f(
            locations.uTexelSizeLocation,
            1.0f / maxOf(1, width).toFloat(),
            1.0f / maxOf(1, height).toFloat()
        )
        GLES30.glUniform1f(locations.uChromaticAberrationLocation, params.chromaticAberration)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBufferId)
        GLES30.glEnableVertexAttribArray(locations.aPositionLocation)
        GLES30.glVertexAttribPointer(
            locations.aPositionLocation,
            POSITION_COMPONENT_COUNT,
            GLES30.GL_FLOAT,
            false,
            0,
            0,
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, texCoordBufferId)
        GLES30.glEnableVertexAttribArray(locations.aTexCoordLocation)
        GLES30.glVertexAttribPointer(
            locations.aTexCoordLocation,
            TEXTURE_COORD_COMPONENT_COUNT,
            GLES30.GL_FLOAT,
            false,
            0,
            0,
        )
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        val timingStage = if (previewTiming == null) "" else {
            val prefix = if (currentTextureIsRaw) "raw.color" else "color"
            when {
                toneBaseOnly -> "$prefix.toneBase"
                lutEnabled && lutTextureId != 0 -> "$prefix.lut${lutSize.toInt()}"
                else -> "$prefix.noLut"
            }
        }
        previewTiming.gpu(timingStage) {
            GLES30.glDrawElements(
                GLES30.GL_TRIANGLES,
                Shaders.DRAW_ORDER.size,
                GLES30.GL_UNSIGNED_SHORT,
                0,
            )
        }
        GLES30.glDisableVertexAttribArray(locations.aPositionLocation)
        GLES30.glDisableVertexAttribArray(locations.aTexCoordLocation)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun uploadPendingCurveTextures() {
        if (pendingCurveBuffer != null) {
            curveTextureId = ColorRecipeGl.ensureCurveTextureUploaded(curveTextureId, pendingCurveBuffer)
            pendingCurveBuffer = null
        }
        if (baselinePendingCurveBuffer != null) {
            baselineCurveTextureId = ColorRecipeGl.ensureCurveTextureUploaded(
                baselineCurveTextureId,
                baselinePendingCurveBuffer
            )
            baselinePendingCurveBuffer = null
        }
    }

    /**
     * 绘制帧
     */
    override fun onDrawFrame(gl: GL10?) {
        if (renderingPaused) return
        if (viewportWidth <= 0 || viewportHeight <= 0) return
        val rawChannel = previewRawChannel?.takeIf { it.isActive }
        previewTiming?.beginFrame()
        try {
            drawPreviewFrame(rawChannel)
        } catch (failure: RuntimeException) {
            if (rawChannel == null) throw failure
            PLog.e(TAG, "RAW preview draw failed", failure)
        } finally {
            previewTiming?.endFrame()
        }
    }

    private fun drawPreviewFrame(rawChannel: PreviewRawFrameChannel?) {
        val rawActive = rawChannel != null
        val delayedStabilizationRequested = previewStabilizationUseCase != null
        val delayedStabilizationEnabled = delayedStabilizationRequested &&
            stabilizationCoordinator?.isCurrentCameraSupported == true
        val sharedVideoPreview = delayedStabilizationEnabled &&
            previewStabilizationUseCase == StabilizationUseCase.VIDEO &&
            sharedRgbConsumer?.isActive == true
        if (sharedVideoPreview && stabilizationSessionStarted) {
            stabilizationSession?.stop()
            stabilizationSessionStarted = false
            PLog.i(TAG, "Video preview switched to shared recording EIS RGB")
        }
        if (!delayedStabilizationEnabled && stabilizationSessionStarted) {
            stabilizationSession?.stop()
            stabilizationSessionStarted = false
            mgcEisPresentationTransform.reset()
        }
        if (delayedStabilizationEnabled && !sharedVideoPreview && !stabilizationSessionStarted) {
            stabilizationSessionStarted = stabilizationSession?.start() == true
        }
        val rawStabilization = rawActive && stabilizationSessionStarted &&
            previewStabilizationUseCase == StabilizationUseCase.PHOTO_PREVIEW
        if (rawStabilizationActive != rawStabilization) {
            if (rawStabilizationActive) rawPreviewStabilization.release()
            lastQueuedRawTimestampNs = 0L
            currentRawPreview = null
            rawStabilizationActive = rawStabilization
        }
        val oesFrameUpdated = frameAvailable.getAndSet(false) && acquireLatestCameraFrame()
        var yuvFrameUpdated = false
        previewYuvChannel?.take()?.let { frame ->
            if (rawActive || delayedStabilizationEnabled) {
                // Discard an ordinary frame queued before the shared input switched to EIS.
                frame.close()
            } else if (usePreviewYuvFrame(frame)) {
                yuvFrameUpdated = true
            }
        }

        if (rawChannel != null) {
            val progress = rawChannel.renderProgress
            if (progress?.isBenchmarkPending == true) {
                benchmarkRawPreview(rawChannel, progress, rawStabilization)
                clearPreviewSurface()
                return
            }
            rawChannel.take()?.use { raw ->
                if (rawChannel.isMonitoring(raw.sessionGeneration)) {
                    previewTiming?.beginRawInput()
                    ingestRawPreview(raw, rawChannel, rawStabilization)
                }
            }
            if (rawChannel.isMonitoring(rawStreamGeneration)) {
                developRawPreview(rawChannel, stabilize = rawStabilization)
                if (!rawChannel.isMonitoring(rawStreamGeneration)) return
                if (rawStabilization) presentStabilizedRawPreview()
            } else if (currentTextureIsRaw) {
                clearPreviewSurface()
                return
            }
            if (!currentTextureIsRaw) {
                clearPreviewSurface()
                return
            }
        } else if (delayedStabilizationEnabled) {
            // Photo mode has no OES stream or ordinary YUV notifications while EIS is active.
            if (!mgcEisPresentationTransform.captureFromSensorOrientation(sensorOrientation)) {
                PLog.w(TAG, "MGC cannot derive presentation from sensor orientation $sensorOrientation")
            }
            val session = stabilizationSession
            if (sharedVideoPreview) {
                sharedRgbConsumer?.take()?.use { frame ->
                    currentCameraTextureId = sharedRgbPreviewRenderer.render(frame)
                    currentCameraTextureSource = PreviewColorTextureSource.TEXTURE_2D
                    currentCameraTextureTarget = GLES30.GL_TEXTURE_2D
                    currentCameraTextureMatrix = mgcEisPresentationTransform.matrix
                    currentFrameTimestampNs = frame.timestampNs
                    currentTextureIsRaw = false
                }
            } else if (!stabilizationSessionStarted) {
                stabilizationSessionStarted = session?.start() == true
            }
            if (stabilizationSessionStarted) {
                // Video has its own FIFO recording consumer. Preview may skip completed
                // frames independently; Live Photo still records through this renderer.
                val completedFrame = if (livePhotoRecorder == null) {
                    session?.dequeueLatestFrame()
                } else {
                    session?.dequeueFrame()
                }
                if (completedFrame != null) {
                    val holdPreviousPhotoPreviewFrame =
                        previewStabilizationUseCase == StabilizationUseCase.PHOTO_PREVIEW &&
                            completedFrame.transform == null &&
                            !currentTextureIsRaw &&
                            currentCameraTextureSource == PreviewColorTextureSource.TEXTURE_2D
                    if (holdPreviousPhotoPreviewFrame) {
                        // A dropped photo-preview frame has no pose. Showing it with an identity
                        // transform would make the view jump for one frame; retain the last fully
                        // stabilized texture until a frame with matching metadata is available.
                        completedFrame.image.close()
                    } else {
                        renderMgcEisFrame(completedFrame)?.let { rendered ->
                            currentCameraTextureSource = PreviewColorTextureSource.TEXTURE_2D
                            currentCameraTextureTarget = GLES30.GL_TEXTURE_2D
                            currentCameraTextureId = rendered.textureId
                            currentCameraTextureMatrix = mgcEisPresentationTransform.matrix
                            currentFrameTimestampNs = rendered.timestampNs
                            if (currentTextureIsRaw) {
                                currentTextureIsRaw = false
                                updateMVPMatrix()
                            }
                        }
                    }
                }
                if ((session?.pendingResultCount() ?: 0) > 0) {
                    requestPreviewRender(PreviewRenderRequest.STABILIZATION)
                }
            }
            if (currentCameraTextureSource != PreviewColorTextureSource.TEXTURE_2D) {
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                return
            }
        } else if (oesFrameUpdated && !yuvFrameUpdated) {
            useCurrentOesFrame()
        }

        if (!rawActive) {
            currentRawPreview = null
            adaptivePreview.clearStream()
            if (currentTextureIsRaw) {
                clearPreviewSurface()
                return
            }
        }
        val opticallyInverted = frameOpticalInversionResolver?.invoke(currentFrameTimestampNs) == true
        if (opticallyInverted != currentFrameOpticallyInverted) {
            currentFrameOpticallyInverted = opticallyInverted
            updateMVPMatrix()
        }
        val cameraFrameUpdated = currentFrameTimestampNs > 0L &&
            currentFrameTimestampNs != lastDrawnCameraFrameTimestampNs
        if (cameraFrameUpdated) lastDrawnCameraFrameTimestampNs = currentFrameTimestampNs

        try {
            eyeFocusReadback.poll()
        } catch (failure: RuntimeException) {
            PLog.e(TAG, "Failed to read eye focus preview frame", failure)
        }
        val rawOutputTiming = if (currentTextureIsRaw) previewTiming else null
        val liveRecorder = livePhotoRecorder
        // Lite mode renders these inside the colour pass instead of as separate passes.
        val fullPostProcess = !previewLiteEffectsEnabled
        val hdfEnabled = fullPostProcess && halation > 0.001f
        val halationEnabled = fullPostProcess && redHalation > 0.001f
        val bloomEnabled = fullPostProcess && bloom > 0.001f
        val softLightEnabled = fullPostProcess && softLight > 0.001f
        val clarityEnabled = fullPostProcess && abs(clarity) > 0.001f
        val suppressBaselineLayerForVideoLog = !currentTextureIsRaw && videoLogProfile.isEnabled
        val preLogFilmGrainEnabled = filmGrain > 0.001f &&
            suppressBaselineLayerForVideoLog &&
            !(lutEnabled && currentLutConfig != null)
        val filmGrainEnabled = fullPostProcess && filmGrain > 0.001f && !preLogFilmGrainEnabled
        val postProcessEffectEnabled = hdfEnabled || halationEnabled || bloomEnabled || softLightEnabled
        val eyeFocusSamplingNeeded = onEyeFocusInputAvailable != null && !isEyeFocusBusy && !eyeFocusReadback.inFlight
        val hasBaselineLayer = hasBaselineLayer() && !suppressBaselineLayerForVideoLog
        val hasCreativeLayer = hasCreativeLayer()
        val hasDualLayer = hasBaselineLayer && hasCreativeLayer
        uploadPendingCurveTextures()
        val requestedFbo = liveRecorder != null ||
            postProcessEffectEnabled ||
            clarityEnabled ||
            filmGrainEnabled ||
            eyeFocusSamplingNeeded ||
            hasDualLayer ||
            (!isAutoFocus && focusPeakingEnabled)
        if (requestedFbo && !isMainFboReady(viewportWidth, viewportHeight)) {
            initFbo(viewportWidth, viewportHeight)
        }
        val needsFbo = requestedFbo && fboId != 0 && fboTextureId != 0

        if (needsFbo) {
            val identityMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
            val fullCropRect = floatArrayOf(0f, 0f, 1f, 1f)

            val currentWidth = viewportWidth
            val currentHeight = viewportHeight

            // 渲染色彩链路到 FBO
            val colorDrawn = drawInternal(
                fboId = fboId,
                width = currentWidth,
                height = currentHeight,
                preferBaselineLayer = hasDualLayer,
                suppressBaselineLayer = suppressBaselineLayerForVideoLog,
                rawOutputChannel = rawChannel,
            )
            if (rawActive && !colorDrawn) return

            var currentTexId = fboTextureId
            if (hasDualLayer && stackFboId != 0 && stackTextureId != 0) {
                val creativeParams = getCurrentRecipeParams()
                val secondPassLocations = getColorPassLocations(
                    textureSource = PreviewColorTextureSource.TEXTURE_2D,
                    lutConfig = currentLutConfig,
                    lutEnabled = lutEnabled && currentLutConfig != null,
                    params = creativeParams,
                    enableVideoLog = false,
                ) ?: run {
                    rawChannel?.noteRenderFailure(rawStreamGeneration, "creative color program unavailable")
                    return
                }
                drawColorPass(
                    locations = secondPassLocations,
                    targetFboId = stackFboId,
                    width = viewportWidth,
                    height = viewportHeight,
                    sourceTextureTarget = GLES30.GL_TEXTURE_2D,
                    sourceTextureId = fboTextureId,
                    sourceStMatrix = identityMatrix,
                    sourceCropRect = fullCropRect,
                    targetMvpMatrix = identityMatrix,
                    lutConfig = currentLutConfig,
                    lutTextureId = lutTextureId,
                    lutSize = lutSize,
                    lutEnabled = lutEnabled && currentLutConfig != null,
                    params = creativeParams,
                    curveTextureId = curveTextureId,
                    curveEnabled = curveEnabled && curveTextureId != 0,
                    enableVideoLog = false,
                )
                currentTexId = stackTextureId
            }

            if (clarityEnabled) {
                currentTexId = rawOutputTiming.cpu("raw.post.clarity") {
                    renderClarityPreview(currentTexId, currentWidth, currentHeight, clarity)
                }
            }

            var postProcessMaterialized = false
            if (
                filmGrainEnabled &&
                postProcessEffectEnabled &&
                setupFilmGrainSourceFramebuffer(currentWidth, currentHeight)
            ) {
                val effectsDrawn = rawOutputTiming.cpu("raw.post.effects") {
                    drawPostProcessEffects(filmGrainSourceFboId, currentWidth, currentHeight, currentTexId)
                }
                if (rawChannel != null && !effectsDrawn) {
                    rawChannel.noteRenderFailure(rawStreamGeneration, "post-process pass unavailable")
                    return
                }
                currentTexId = filmGrainSourceTextureId
                postProcessMaterialized = true
            }

            if (filmGrainEnabled) {
                val grainOutput = rawOutputTiming.cpu("raw.post.grain") {
                    filmGrainGl.renderToTexture(
                        sourceTextureId = currentTexId,
                        width = currentWidth,
                        height = currentHeight,
                        amount = filmGrain,
                        frameSeed = FilmGrainShaders.frameSeed(currentFrameTimestampNs),
                        drawQuad = ::drawSimpleQuad,
                    )
                }
                if (grainOutput != null) {
                    currentTexId = grainOutput.textureId
                }
            }

            val outputTexId = currentTexId

            // Live Photo 录制：严格按新相机帧提交，并通过独立纹理槽位 + EGLSync 隔离跨线程读写
            drainRetiredLivePhotoSlots()
            if (liveRecorder !== lastLivePhotoRecorderRef) {
                lastLivePhotoRecorderRef = liveRecorder
                lastLivePhotoFrameTimestampNs = 0L
            }
            if (liveRecorder == null || !liveRecorder.isRecording()) {
                lastLivePhotoFrameTimestampNs = 0L
                if (liveRecorder == null) {
                    retireLivePhotoSlots()
                    drainRetiredLivePhotoSlots()
                }
            } else if (cameraFrameUpdated &&
                currentFrameTimestampNs > 0L &&
                currentFrameTimestampNs > lastLivePhotoFrameTimestampNs
            ) {
                val slot = acquireLivePhotoSlot(currentWidth, currentHeight)
                if (slot != null) {
                    drawFboToScreen(slot.fboId, currentWidth, currentHeight, outputTexId)
                    val sharedDisplay = EGL14.eglGetCurrentDisplay()
                    val sharedContext = EGL14.eglGetCurrentContext()
                    val fenceSync = if (sharedDisplay != EGL14.EGL_NO_DISPLAY) {
                        EGL15.eglCreateSync(
                            sharedDisplay,
                            EGL15.EGL_SYNC_FENCE,
                            longArrayOf(EGL14.EGL_NONE.toLong()),
                            0,
                        )
                    } else {
                        EGL15.EGL_NO_SYNC
                    }
                    if (fenceSync != EGL15.EGL_NO_SYNC) {
                        GLES30.glFlush()
                    } else {
                        GLES30.glFinish()
                    }
                    lastLivePhotoFrameTimestampNs = currentFrameTimestampNs

                    val applyRotation = getApplyRotation()
                    val isSwapped = applyRotation % 180 != 0
                    val targetWidth = if (isSwapped) viewportHeight else viewportWidth
                    val targetHeight = if (isSwapped) viewportWidth else viewportHeight
                    val rotationMatrix = FloatArray(16)
                    Matrix.setIdentityM(rotationMatrix, 0)
                    if (applyRotation != 0) {
                        Matrix.translateM(rotationMatrix, 0, 0.5f, 0.5f, 0f)
                        Matrix.rotateM(rotationMatrix, 0, applyRotation.toFloat(), 0f, 0f, 1f)
                        Matrix.translateM(rotationMatrix, 0, -0.5f, -0.5f, 0f)
                    }
                    liveRecorder.onPreviewFrame(
                        textureId = slot.textureId,
                        transformMatrix = rotationMatrix,
                        width = targetWidth,
                        height = targetHeight,
                        timestampNs = currentFrameTimestampNs,
                        lutConfig = currentLutConfig,
                        params = getCurrentRecipeParams(),
                        sharedContext = sharedContext,
                        sharedDisplay = sharedDisplay,
                        fenceSync = fenceSync,
                        onFrameConsumed = {
                            slot.inUse.set(false)
                            if (slot.retired) {
                                retiredLivePhotoSlots.add(slot)
                            }
                        },
                    )
                }
            }

            // 峰值对焦仅作用于预览，不进入录制
            if (!isAutoFocus && focusPeakingEnabled) {
                currentTexId = rawOutputTiming.cpu("raw.post.focusPeaking") {
                    renderFocusPeaking(currentTexId, currentWidth, currentHeight)
                }
            }

            // 显示到屏幕
            val displayDrawn = if (postProcessEffectEnabled && !postProcessMaterialized) {
                rawOutputTiming.cpu("raw.post.effects") {
                    drawPostProcessEffects(0, viewportWidth, viewportHeight, currentTexId)
                }
            } else {
                drawFboToScreen(0, viewportWidth, viewportHeight, currentTexId, timing = rawOutputTiming)
            }
            if (rawChannel != null) {
                if (!displayDrawn) {
                    rawChannel.noteRenderFailure(rawStreamGeneration, "display pass unavailable")
                    return
                }
                if (!checkRawPreviewDraw("display")) return
            }
            val finalDisplayTextureId = currentTexId
            val finalDisplayWidth = viewportWidth
            val finalDisplayHeight = viewportHeight
            val needsHdfCompositeForSampling = postProcessEffectEnabled && !postProcessMaterialized
            val sampleTimeNanos = SystemClock.elapsedRealtimeNanos()
            if (
                cameraFrameUpdated &&
                eyeFocusSamplingNeeded &&
                sampleTimeNanos - lastEyeFocusSampleTimeNanos >= eyeFocusSampleIntervalNanos
            ) {
                lastEyeFocusSampleTimeNanos = sampleTimeNanos
                requestEyeFocusSample(sampleTimeNanos)
            }
            capturePendingPreviewFrames(
                finalDisplayTextureId = finalDisplayTextureId,
                finalDisplayWidth = finalDisplayWidth,
                finalDisplayHeight = finalDisplayHeight,
                compositeFinalDisplay = needsHdfCompositeForSampling
            )
            if (meteringEnabled) {
                runMeteringInternal(
                    histogramSourceTextureId = outputTexId,
                    compositeWithHdf = needsHdfCompositeForSampling,
                    suppressBaselineLayerForHistogram = suppressBaselineLayerForVideoLog,
                )
            }
        } else {
            // 直接渲染到屏幕
            val colorDrawn = drawInternal(
                fboId = 0,
                width = viewportWidth,
                height = viewportHeight,
                suppressBaselineLayer = suppressBaselineLayerForVideoLog,
                rawOutputChannel = rawChannel,
            )
            if (rawActive && !colorDrawn) return
            capturePendingPreviewFrames(
                finalDisplayTextureId = null,
                finalDisplayWidth = viewportWidth,
                finalDisplayHeight = viewportHeight,
                compositeFinalDisplay = false
            )
            if (meteringEnabled) {
                runMeteringInternal(
                    histogramSourceTextureId = null,
                    compositeWithHdf = false,
                    suppressBaselineLayerForHistogram = suppressBaselineLayerForVideoLog,
                )
            }
        }
        val magnifierTopInset = focusMagnifierTopInsetPx
        if (magnifierTopInset != null && currentFrameTimestampNs > 0L && copyProgramId != 0) {
            focusMagnifier.draw(viewportWidth, viewportHeight, magnifierTopInset) { drawCopyTexture(it) }
        }
        // A settings redraw can reuse the last texture, and EIS can present a frame ingested in
        // an earlier draw. Only a new viewfinder output for the current RAW session is progress.
        if (rawChannel != null && currentTextureIsRaw && presentedRawGeneration == rawStreamGeneration &&
            currentFrameTimestampNs > lastSubmittedRawTimestampNs
        ) {
            lastSubmittedRawTimestampNs = currentFrameTimestampNs
            rawChannel.noteRenderedFrame(presentedRawGeneration)
        }
        if (cameraFrameUpdated && !firstFrameRendered) {
            firstFrameRendered = true
            onFirstFrameRendered?.invoke()
        }
        if (currentFrameTimestampNs > 0L) {
            onPreviewFrameRendered?.invoke(currentFrameTimestampNs)
        }
    }

    private fun clearPreviewSurface() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private fun benchmarkRawPreview(
        channel: PreviewRawFrameChannel,
        progress: PreviewRawFrameChannel.RenderProgress,
        stabilize: Boolean,
    ) {
        if (progress.benchmarkResult != null || !rawPreviewEngine.isReady) return
        channel.take()?.use { raw ->
            if (raw.sessionGeneration != progress.sessionGeneration || !channel.isMonitoring(raw.sessionGeneration) ||
                !progress.beginBenchmark()
            ) return
            // Use the live sensor layout and the regular RAW develop passes. During the trial the
            // output stays in the develop textures, before the shared viewfinder color pass.
            val result = try {
                rawTiming.measureRawPreview {
                    ingestRawPreview(raw, channel, stabilize)
                    val input = currentRawPreview ?: return@measureRawPreview false
                    input.timestampNs == raw.timestampNs && renderRawPreview(channel, input, benchmark = true) != 0
                }
            } catch (failure: RuntimeException) {
                PLog.e(TAG, "RAW preview GPU benchmark failed", failure)
                PreviewRawGpuBenchmarkResult(null, "render-failed")
            }
            channel.completeBenchmark(progress, result)
        }
    }

    private fun ingestRawPreview(raw: PreviewRawFrame, channel: PreviewRawFrameChannel, stabilize: Boolean) {
        if (rawStreamGeneration != raw.sessionGeneration) {
            rawStreamGeneration = raw.sessionGeneration
            lastSubmittedRawTimestampNs = 0L
            currentRawPreview = null
            clearRawStabilization()
        }
        val matrix = resolvePreviewYuvPresentationMatrix(sensorOrientation, lensFacing == 0) ?: return
        val stabilizationAspect = if (stabilize && stabilizationInputWidth > 0 && stabilizationInputHeight > 0) {
            stabilizationInputWidth.toFloat() / stabilizationInputHeight
        } else null
        val source = rawPreviewDemosaic.render(
            raw,
            streamAspectRatio = stabilizationAspect,
            isCurrent = { channel.isMonitoring(raw.sessionGeneration) },
        )
        if (source == null) {
            if (rawPreviewDemosaic.hasFailedInitialization) {
                channel.noteRenderFailure(raw.sessionGeneration, "demosaic compute program unavailable")
            }
            return
        }
        currentRawPreview = RawPreview(source, raw.sessionGeneration, raw.cameraId, raw.timestampNs, matrix)
    }

    private fun developRawPreview(channel: PreviewRawFrameChannel, stabilize: Boolean) {
        val input = currentRawPreview ?: return
        val source = input.source
        if (stabilize && input.timestampNs <= lastQueuedRawTimestampNs) return
        val texture = renderRawPreview(channel, input)
        if (texture == 0 || !channel.isMonitoring(input.sessionGeneration)) return
        if (stabilize) {
            val queued = previewTiming.cpu("raw.eis.enqueue") {
                rawPreviewStabilization.push(texture, source.width, source.height, input.timestampNs, input.matrix)
            }
            if (queued) {
                lastQueuedRawTimestampNs = input.timestampNs
            }
        } else {
            presentRawTexture(texture, source.width, source.height, input.timestampNs, input.matrix)
        }
    }

    private fun renderRawPreview(channel: PreviewRawFrameChannel, input: RawPreview, benchmark: Boolean = false): Int {
        val source = input.source
        val settings = adaptivePreviewSettings
        if (lastRawAdaptiveMode != settings.mode) {
            lastRawAdaptiveMode = settings.mode
            channel.noteRenderReconfigured()
        }
        val prepared = rawPreviewEngine.prepare(source.textureId, source.width, source.height, source.metadata) ?: return 0
        if (!channel.isMonitoring(input.sessionGeneration)) return 0
        val metadata = source.metadata
        val meteringPlan = previewTiming.cpu("raw.metering.plan") {
            metadata.exposureMetering.inSamplingArea(source.crop.samplingArea)
                .resolve(source.crop.width, source.crop.height, settings.meteringTuning)
        }
        val adapted = adaptivePreview.prepare(
            timestampNs = input.timestampNs,
            frame = prepared,
            width = source.width,
            height = source.height,
            metadata = metadata,
            faceSamplingArea = source.faceSamplingArea,
            streamId = input.sessionGeneration,
            cameraId = input.cameraId,
            settings = settings,
            meteringPlan = meteringPlan,
        )
        if (!channel.isMonitoring(input.sessionGeneration)) return 0
        if (benchmark && adapted.textureId == 0 && settings.mode != RawAdaptiveExposureMode.OFF) return 0
        val gainRevision = if (adapted.isActive) adaptivePreview.outputRevision else 0L
        return if (lastDevelopedRawInput === prepared && lastDevelopedRawGainRevision == gainRevision) {
            lastDevelopedRawTexture
        } else {
            rawPreviewEngine.render(
                prepared = prepared,
                workingTextureId = adapted.textureId.takeIf { it != 0 } ?: prepared.textureId,
                autoExposureLongEv = adapted.autoExposureLongEv,
            ).also {
                if (it != 0) {
                    lastDevelopedRawInput = prepared
                    lastDevelopedRawGainRevision = gainRevision
                    lastDevelopedRawTexture = it
                }
            }
        }
    }

    private fun clearRawStabilization() {
        rawPreviewStabilization.clear()
        lastQueuedRawTimestampNs = 0L
    }

    /** The YUV lease supplies the timestamped MGC pose; the geometry pass samples RAW RGB. */
    private fun presentStabilizedRawPreview() {
        val session = stabilizationSession ?: return
        val pose = if (livePhotoRecorder == null) session.dequeueLatestFrame() else session.dequeueFrame()
        pose?.let { frame ->
            frame.image.close()
            rawPreviewStabilization.take(frame.timestampNs)?.use { raw ->
                if (frame.transform != null || !currentTextureIsRaw || presentedRawGeneration != rawStreamGeneration) {
                    mgcEisRenderer.render(
                        textureId = raw.textureId,
                        width = raw.width,
                        height = raw.height,
                        timestampNs = raw.timestampNs,
                        rowHomographies = frame.transform?.rowHomographies,
                        sceneLinearInput = true,
                    )?.let { presentRawTexture(it.textureId, raw.width, raw.height, raw.timestampNs, raw.matrix) }
                }
            }
        }
        if (session.pendingResultCount() > 0) requestPreviewRender(PreviewRenderRequest.STABILIZATION)
    }

    private fun presentRawTexture(texture: Int, width: Int, height: Int, timestampNs: Long, matrix: FloatArray) {
        val geometryChanged = !currentTextureIsRaw ||
            currentCameraTextureWidth != width || currentCameraTextureHeight != height
        currentCameraTextureSource = PreviewColorTextureSource.TEXTURE_2D
        currentCameraTextureTarget = GLES30.GL_TEXTURE_2D
        currentCameraTextureId = texture
        currentCameraTextureMatrix = matrix
        currentCameraTextureWidth = width
        currentCameraTextureHeight = height
        currentFrameTimestampNs = timestampNs
        currentTextureIsRaw = true
        presentedRawGeneration = rawStreamGeneration
        if (geometryChanged) updateMVPMatrix()
    }

    fun setPreviewRawChannel(channel: PreviewRawFrameChannel?): Boolean {
        if (previewRawChannel === channel) return false
        previewRawChannel?.let { previous ->
            if (previous.clearListener(previewRawFrameAvailable)) previous.take()?.close()
        }
        previewRawChannel = channel
        rawStreamGeneration = Long.MIN_VALUE
        presentedRawGeneration = Long.MIN_VALUE
        lastSubmittedRawTimestampNs = 0L
        currentRawPreview = null
        clearRawStabilization()
        channel?.onFrameAvailable = previewRawFrameAvailable
        return true
    }

    internal fun setAdaptivePreviewSettings(settings: RawAdaptivePreviewSettings): Boolean {
        if (adaptivePreviewSettings == settings) return false
        adaptivePreviewSettings = settings
        return true
    }

    /** Converts a viewfinder YUV frame and makes it the camera texture. Always closes [frame]. */
    private fun usePreviewYuvFrame(image: StabilizationImageReader.AcquiredImage): Boolean = image.use {
        val matrix = resolvePreviewYuvPresentationMatrix(sensorOrientation, lensFacing == 0) ?: run {
            PLog.w(TAG, "Preview YUV frame has non-cardinal sensor orientation $sensorOrientation")
            return false
        }
        val size = cameraPreviewTextureSize(image.width, image.height)
        val textureId = previewTiming.cpu("yuv.total") {
            previewYuvRenderer.render(
                image = image.image,
                width = size.width,
                height = size.height,
                streamId = System.identityHashCode(image.owner),
            )
        }
        if (textureId == 0) return false
        System.arraycopy(matrix, 0, previewYuvMatrix, 0, previewYuvMatrix.size)
        currentCameraTextureSource = PreviewColorTextureSource.TEXTURE_2D
        currentCameraTextureTarget = GLES30.GL_TEXTURE_2D
        currentCameraTextureId = textureId
        currentCameraTextureMatrix = previewYuvMatrix
        currentCameraTextureWidth = size.width
        currentCameraTextureHeight = size.height
        currentFrameTimestampNs = image.timestampNs
        if (currentTextureIsRaw) {
            currentTextureIsRaw = false
            updateMVPMatrix()
        }
        true
    }

    fun setPreviewYuvChannel(channel: PreviewYuvFrameChannel?) {
        if (previewYuvChannel === channel) return
        previewYuvChannel?.let { previous ->
            // A replacement view may already own this shared channel.
            if (previous.clearListener(previewYuvFrameAvailable)) {
                previous.take()?.close()
            }
        }
        previewYuvChannel = channel
        channel?.onFrameAvailable = previewYuvFrameAvailable
    }

    fun setSharedEisRgbFrames(channel: SharedEisRgbFrameChannel?) {
        if (sharedRgbChannel === channel) return
        sharedRgbConsumer?.close()
        sharedRgbChannel = channel
        sharedRgbConsumer = channel?.openConsumer { requestPreviewRender(PreviewRenderRequest.SHARED_RGB) }
    }

    private fun useCurrentOesFrame() {
        currentCameraTextureSource = PreviewColorTextureSource.EXTERNAL_OES
        currentCameraTextureTarget = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        currentCameraTextureId = cameraTextureId
        currentCameraTextureMatrix = stMatrix
        currentCameraTextureWidth = previewWidth
        currentCameraTextureHeight = previewHeight
        currentFrameTimestampNs = surfaceTexture?.timestamp ?: 0L
        if (currentTextureIsRaw) {
            currentTextureIsRaw = false
            updateMVPMatrix()
        }
    }

    private fun acquireLatestCameraFrame(): Boolean {
        return try {
            surfaceTexture?.updateTexImage()
            surfaceTexture?.getTransformMatrix(stMatrix)
            oesFrameIsHlg = surfaceTexture?.let(HlgInputGl::isHlgFrame) == true
            if (previewStabilizationUseCase != null &&
                !mgcEisPresentationTransform.captureFromOes(stMatrix)
            ) {
                PLog.w(TAG, "MGC cannot derive a cardinal presentation orientation yet")
            }
            surfaceTexture != null
        } catch (error: RuntimeException) {
            PLog.e(
                TAG,
                "updateTexImage failed, surfaceReady=$surfaceReady, cameraTextureId=$cameraTextureId",
                error,
            )
            false
        }
    }

    fun setFocusMagnifierTopInset(topInsetPx: Int?) {
        focusMagnifierTopInsetPx = topInsetPx
    }

    /**
     * 将 FBO 纹理绘制到屏幕 (Copy Shader)
     */
    private fun drawFboToScreen(
        fboId: Int,
        width: Int,
        height: Int,
        sourceTextureId: Int,
        targetMvpMatrix: FloatArray? = null,
        timing: VideoRenderTiming? = null,
    ): Boolean {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (copyProgramId == 0 || sourceTextureId == 0) return false
        timing.gpu("raw.post.displayCopy") { drawCopyTexture(sourceTextureId, targetMvpMatrix) }
        return true
    }

    private fun drawCopyTexture(
        sourceTextureId: Int,
        targetMvpMatrix: FloatArray? = null,
        sourceStMatrix: FloatArray? = null,
        sourceCropRect: FloatArray? = null,
    ) {
        GLES30.glUseProgram(copyProgramId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glUniform1i(uCopyTextureLoc, 0)

        // FBO 纹理已经是正向的 (经过 stMatrix/MVP 处理后)，所以这里可能不需要再变换
        // 或者需要 Identity
        val identity = FloatArray(16)
        Matrix.setIdentityM(identity, 0)
        GLES30.glUniformMatrix4fv(uCopyMVPMatrixLoc, 1, false, targetMvpMatrix ?: identity, 0)

        // stMatrix 也设为 Identity，因为 FBO 纹理坐标是标准的
        GLES30.glUniformMatrix4fv(uCopySTMatrixLoc, 1, false, sourceStMatrix ?: identity, 0)
        if (sourceCropRect == null) {
            GLES30.glUniform4f(uCopyCropRectLoc, 0f, 0f, 1f, 1f)
        } else {
            GLES30.glUniform4fv(uCopyCropRectLoc, 1, sourceCropRect, 0)
        }

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBufferId)
        GLES30.glEnableVertexAttribArray(aCopyPositionLoc)
        GLES30.glVertexAttribPointer(aCopyPositionLoc, POSITION_COMPONENT_COUNT, GLES30.GL_FLOAT, false, 0, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, texCoordBufferId)
        GLES30.glEnableVertexAttribArray(aCopyTexCoordLoc)
        GLES30.glVertexAttribPointer(aCopyTexCoordLoc, TEXTURE_COORD_COMPONENT_COUNT, GLES30.GL_FLOAT, false, 0, 0)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, Shaders.DRAW_ORDER.size, GLES30.GL_UNSIGNED_SHORT, 0)

        GLES30.glDisableVertexAttribArray(aCopyPositionLoc)
        GLES30.glDisableVertexAttribArray(aCopyTexCoordLoc)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)

    }

    /**
     * 内部绘图逻辑，支持渲染到 FBO 或屏幕
     */
    private fun drawInternal(
        fboId: Int,
        width: Int,
        height: Int,
        targetMvpMatrix: FloatArray = mvpMatrix,
        preferBaselineLayer: Boolean = false,
        suppressBaselineLayer: Boolean = false,
        suppressCreativeLayer: Boolean = false,
        suppressCameraEngine: Boolean = false,
        reusePreparedToneBase: Boolean = false,
        rawOutputChannel: PreviewRawFrameChannel? = null,
    ): Boolean {
        val sceneLinearInput = currentTextureIsRaw
        val hlgInput = oesFrameIsHlg && currentCameraTextureSource == PreviewColorTextureSource.EXTERNAL_OES
        // Engine previews are fitted to the SDR camera rendering.
        val includeEnginePreview = !sceneLinearInput && !hlgInput && !suppressCameraEngine &&
            yuvEnginePreviewPlan?.let { yuvEnginePreview.prepare(it) } == true
        val baselineLayerAvailable = hasBaselineLayer() && !suppressBaselineLayer
        val creativeLayerAvailable = hasCreativeLayer() && !suppressCreativeLayer
        val useCreativeLayer = creativeLayerAvailable && (!preferBaselineLayer || !baselineLayerAvailable)
        val useBaselineLayer = !useCreativeLayer && baselineLayerAvailable
        val layerLutConfig = when {
            useCreativeLayer -> currentLutConfig
            useBaselineLayer -> currentBaselineLutConfig
            else -> null
        }
        val layerLutTextureId = when {
            useCreativeLayer -> lutTextureId
            useBaselineLayer -> baselineLutTextureId
            else -> 0
        }
        val layerLutSize = if (useBaselineLayer) baselineLutSize else lutSize
        val layerLutEnabled = if (useCreativeLayer) {
            lutEnabled && currentLutConfig != null
        } else if (useBaselineLayer) {
            baselineLutEnabled && currentBaselineLutConfig != null
        } else {
            false
        }
        val layerParams = when {
            useCreativeLayer -> getCurrentRecipeParams()
            useBaselineLayer -> baselineRecipeParams
            else -> com.hinnka.mycamera.model.ColorRecipeParams.DEFAULT
        }
        val layerCurveTextureId = if (useBaselineLayer) baselineCurveTextureId else curveTextureId
        val layerCurveEnabled = if (useCreativeLayer) {
            curveEnabled && curveTextureId != 0
        } else if (useBaselineLayer) {
            baselineCurveEnabled && baselineCurveTextureId != 0
        } else {
            false
        }
        val enableVideoLog = !currentTextureIsRaw
        val locations = getColorPassLocations(
            textureSource = currentCameraTextureSource,
            lutConfig = layerLutConfig,
            lutEnabled = layerLutEnabled,
            params = layerParams,
            enableVideoLog = enableVideoLog,
            sceneLinearInput = sceneLinearInput,
            includeEnginePreview = includeEnginePreview,
            hlgInput = hlgInput,
        ) ?: run {
            rawOutputChannel?.noteRenderFailure(rawStreamGeneration, "color program unavailable")
            return false
        }
        drawColorPass(
            locations = locations,
            targetFboId = fboId,
            width = width,
            height = height,
            sourceTextureTarget = currentCameraTextureTarget,
            sourceTextureId = currentCameraTextureId,
            sourceStMatrix = currentCameraTextureMatrix,
            sourceCropRect = cropRect,
            targetMvpMatrix = targetMvpMatrix,
            lutConfig = layerLutConfig,
            lutTextureId = layerLutTextureId,
            lutSize = layerLutSize,
            lutEnabled = layerLutEnabled,
            params = layerParams,
            curveTextureId = layerCurveTextureId,
            curveEnabled = layerCurveEnabled,
            enableVideoLog = enableVideoLog,
            reusePreparedToneBase = reusePreparedToneBase,
            sceneLinearInput = sceneLinearInput,
            hlgInput = hlgInput,
            sourceWidth = currentCameraTextureWidth.takeIf { sceneLinearInput && it > 0 }
                ?: if (currentCameraTextureSource == PreviewColorTextureSource.EXTERNAL_OES) previewWidth else width,
            sourceHeight = currentCameraTextureHeight.takeIf { it > 0 }
                ?: if (currentCameraTextureSource == PreviewColorTextureSource.EXTERNAL_OES) previewHeight else height,
        )

        val colorDrawn = rawOutputChannel == null || checkRawPreviewDraw("color")

        if (rawOutputChannel == null) GlUtils.checkGlError("onDrawFrame")
        return colorDrawn
    }

    private fun checkRawPreviewDraw(stage: String): Boolean {
        val error = GLES30.glGetError()
        if (error == GLES30.GL_NO_ERROR) return true
        PLog.e(TAG, "RAW preview $stage failed: GL error 0x${error.toString(16)}")
        return false
    }

    /**
     * 初始化着色器程序
     */
    private fun initShaderProgram() {
        colorProgramCache.reset()

        // === 初始化 Passthrough Shader (用于深度采集) ===
        if (passthroughProgramId == 0) {
            val passVs = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, Shaders.VERTEX_SHADER)
            val passFs = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, Shaders.FRAGMENT_SHADER_PASSTHROUGH)
            passthroughProgramId = GlUtils.linkProgram(passVs, passFs)
            GLES30.glDeleteShader(passVs)
            GLES30.glDeleteShader(passFs)
            
            if (passthroughProgramId != 0) {
                uPassMVPMatrixLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uMVPMatrix")
                uPassSTMatrixLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uSTMatrix")
                uPassCropRectLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uCropRect")
                uPassCameraTextureLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uCameraTexture")
                aPassPositionLocation = GLES30.glGetAttribLocation(passthroughProgramId, "aPosition")
                aPassTexCoordLocation = GLES30.glGetAttribLocation(passthroughProgramId, "aTexCoord")
            }
        }

        // === 初始化 Copy Shader (用于 FBO 上屏) ===
        val copyVs = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, Shaders.VERTEX_SHADER)
        val copyFs = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, Shaders.FRAGMENT_SHADER_COPY_2D)
        copyProgramId = GlUtils.linkProgram(copyVs, copyFs)
        GLES30.glDeleteShader(copyVs)
        GLES30.glDeleteShader(copyFs)

        if (copyProgramId == 0) {
            PLog.e(TAG, "Failed to link copy program")
        } else {
            uCopyTextureLoc = GLES30.glGetUniformLocation(copyProgramId, "uCameraTexture")
            uCopyMVPMatrixLoc = GLES30.glGetUniformLocation(copyProgramId, "uMVPMatrix")
            uCopySTMatrixLoc = GLES30.glGetUniformLocation(copyProgramId, "uSTMatrix")
            uCopyCropRectLoc = GLES30.glGetUniformLocation(copyProgramId, "uCropRect")
            aCopyPositionLoc = GLES30.glGetAttribLocation(copyProgramId, "aPosition")
            aCopyTexCoordLoc = GLES30.glGetAttribLocation(copyProgramId, "aTexCoord")
        }
    }

    private fun createPostProcessProgram(fragmentShaderSource: String, label: String): Int {
        val vertexShader = GlUtils.compileShader(
            GLES30.GL_VERTEX_SHADER,
            Shaders.SIMPLE_VERTEX_SHADER,
        )
        val fragmentShader = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentShaderSource)
        if (vertexShader == 0 || fragmentShader == 0) {
            if (vertexShader != 0) GLES30.glDeleteShader(vertexShader)
            if (fragmentShader != 0) GLES30.glDeleteShader(fragmentShader)
            PLog.e(TAG, "Failed to compile $label preview program")
            return 0
        }
        val program = GlUtils.linkProgram(vertexShader, fragmentShader)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)
        if (program == 0) PLog.e(TAG, "Failed to link $label preview program")
        return program
    }

    private fun setupHdfFbos(width: Int, height: Int) {
        val dsW = width / 4
        val dsH = height / 4
        if (hdfWidth == dsW && hdfHeight == dsH && hdfTexId[0] != 0) return
        hdfWidth = dsW
        hdfHeight = dsH
        for (i in 0..1) {
            if (hdfTexId[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(hdfTexId[i]), 0)
            if (hdfFboId[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(hdfFboId[i]), 0)
            val t = IntArray(1);
            val f = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA16F,
                dsW,
                dsH,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_HALF_FLOAT,
                null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenFramebuffers(1, f, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                t[0],
                0
            )
            hdfTexId[i] = t[0]; hdfFboId[i] = f[0]
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun setupSoftLightFbos(width: Int, height: Int) {
        val dsW = maxOf(1, width / 4)
        val dsH = maxOf(1, height / 4)
        if (softLightWidth == dsW && softLightHeight == dsH && softLightTexId[0] != 0) return
        softLightWidth = dsW
        softLightHeight = dsH
        for (i in 0..1) {
            if (softLightTexId[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(softLightTexId[i]), 0)
            if (softLightFboId[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(softLightFboId[i]), 0)
            val t = IntArray(1)
            val f = IntArray(1)
            GLES30.glGenTextures(1, t, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA16F,
                dsW,
                dsH,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_HALF_FLOAT,
                null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenFramebuffers(1, f, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                t[0],
                0
            )
            softLightTexId[i] = t[0]
            softLightFboId[i] = f[0]
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun renderHdfPreviewBlur(sourceTexId: Int, width: Int, height: Int) {
        if (!ensureHdfBlurPrograms()) return
        setupHdfFbos(width, height)
        if (hdfExtractBlurHProgram == 0 || hdfBlurVProgram == 0) return
        val dsW = width / 4;
        val dsH = height / 4
        val spatialScale = getPreviewSpatialEffectScale(width, height)
        val texelW = spatialScale / dsW;
        val texelH = spatialScale / dsH
        val threshold = 0.9f - halation * 0.3f
        // Pass 1: Extract + Horizontal Blur
        GLES30.glUseProgram(hdfExtractBlurHProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdfFboId[0])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uTexelSize"), texelW, texelH)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uThreshold"), threshold)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hdfExtractBlurHProgram, "uStrength"), halation)
        drawSimpleQuad(hdfExtractBlurHProgram)
        // Pass 2: Vertical Blur
        GLES30.glUseProgram(hdfBlurVProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, hdfFboId[1])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdfTexId[0])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfBlurVProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(hdfBlurVProgram, "uTexelSize"), texelW, texelH)
        drawSimpleQuad(hdfBlurVProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun renderSoftLightPreviewBlur(sourceTexId: Int, width: Int, height: Int) {
        if (!ensureSoftLightPrograms()) return
        setupSoftLightFbos(width, height)
        if (softLightBlurHProgram == 0 || hdfBlurVProgram == 0) return
        val dsW = softLightWidth.coerceAtLeast(1)
        val dsH = softLightHeight.coerceAtLeast(1)
        val spatialScale = getPreviewSpatialEffectScale(width, height)
        val texelW = spatialScale / dsW
        val texelH = spatialScale / dsH

        GLES30.glUseProgram(softLightBlurHProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, softLightFboId[0])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(softLightBlurHProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(softLightBlurHProgram, "uTexelSize"), texelW, texelH)
        drawSimpleQuad(softLightBlurHProgram)

        GLES30.glUseProgram(hdfBlurVProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, softLightFboId[1])
        GLES30.glViewport(0, 0, dsW, dsH)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, softLightTexId[0])
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfBlurVProgram, "uInputTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(hdfBlurVProgram, "uTexelSize"), texelW, texelH)
        drawSimpleQuad(hdfBlurVProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun setupPostProcessScratchFbo(width: Int, height: Int) {
        if (postProcessScratchFboId != 0 &&
            postProcessScratchTextureId != 0 &&
            postProcessScratchWidth == width &&
            postProcessScratchHeight == height
        ) {
            return
        }
        if (postProcessScratchFboId != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(postProcessScratchFboId), 0)
        if (postProcessScratchTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(postProcessScratchTextureId), 0)
        val f = IntArray(1)
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t[0], 0)
        postProcessScratchFboId = f[0]
        postProcessScratchTextureId = t[0]
        postProcessScratchWidth = width
        postProcessScratchHeight = height
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun ensureClarityPrograms(): Boolean {
        if (clarityDownsampleProgram != 0 && clarityCompositeProgram != 0) return true

        val vertexShader = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, Shaders.SIMPLE_VERTEX_SHADER)
        val downsampleShader = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, ClarityShaders.DOWNSAMPLE)
        val compositeShader = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, ClarityShaders.COMPOSITE)
        if (vertexShader == 0 || downsampleShader == 0 || compositeShader == 0) {
            if (vertexShader != 0) GLES30.glDeleteShader(vertexShader)
            if (downsampleShader != 0) GLES30.glDeleteShader(downsampleShader)
            if (compositeShader != 0) GLES30.glDeleteShader(compositeShader)
            PLog.e(TAG, "Failed to compile clarity preview shaders")
            return false
        }

        clarityDownsampleProgram = GlUtils.linkProgram(vertexShader, downsampleShader)
        clarityCompositeProgram = GlUtils.linkProgram(vertexShader, compositeShader)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(downsampleShader)
        GLES30.glDeleteShader(compositeShader)
        if (clarityDownsampleProgram == 0 || clarityCompositeProgram == 0) {
            GlUtils.deleteProgram(clarityDownsampleProgram)
            GlUtils.deleteProgram(clarityCompositeProgram)
            clarityDownsampleProgram = 0
            clarityCompositeProgram = 0
            PLog.e(TAG, "Failed to link clarity preview programs")
            return false
        }
        return true
    }

    private fun setupClarityPreviewFramebuffers(width: Int, height: Int): Boolean {
        if (
            clarityOutputWidth == width &&
            clarityOutputHeight == height &&
            clarityOutputTextureId != 0 &&
            clarityOutputFboId != 0 &&
            clarityPyramidTextureIds.all { it != 0 } &&
            clarityPyramidFboIds.all { it != 0 }
        ) {
            return true
        }

        val maxTextureSize = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTextureSize, 0)
        if (width <= 0 || height <= 0 || width > maxTextureSize[0] || height > maxTextureSize[0]) {
            PLog.e(
                TAG,
                "Clarity preview target ${width}x$height exceeds GL_MAX_TEXTURE_SIZE=${maxTextureSize[0]}"
            )
            return false
        }

        releaseClarityPreviewFramebuffers()
        var levelWidth = width
        var levelHeight = height
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            levelWidth = maxOf(1, (levelWidth + 1) / 2)
            levelHeight = maxOf(1, (levelHeight + 1) / 2)
            val target = createClarityPreviewFramebuffer(
                width = levelWidth,
                height = levelHeight,
                internalFormat = GLES30.GL_RGBA16F,
                label = "pyramid[$level]",
            ) ?: run {
                releaseClarityPreviewFramebuffers()
                return false
            }
            clarityPyramidTextureIds[level] = target.first
            clarityPyramidFboIds[level] = target.second
            clarityPyramidWidths[level] = levelWidth
            clarityPyramidHeights[level] = levelHeight
        }

        val output = createClarityPreviewFramebuffer(
            width = width,
            height = height,
            internalFormat = GLES30.GL_RGBA8,
            label = "output",
        ) ?: run {
            releaseClarityPreviewFramebuffers()
            return false
        }
        clarityOutputTextureId = output.first
        clarityOutputFboId = output.second
        clarityOutputWidth = width
        clarityOutputHeight = height
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return true
    }

    private fun createClarityPreviewFramebuffer(
        width: Int,
        height: Int,
        internalFormat: Int,
        label: String,
    ): Pair<Int, Int>? {
        val texture = IntArray(1)
        val framebuffer = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glGenFramebuffers(1, framebuffer, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            texture[0],
            0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        val error = GLES30.glGetError()
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE || error != GLES30.GL_NO_ERROR) {
            PLog.e(
                TAG,
                "Clarity preview $label framebuffer allocation failed: status=$status glError=$error"
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glDeleteFramebuffers(1, framebuffer, 0)
            GLES30.glDeleteTextures(1, texture, 0)
            return null
        }
        return texture[0] to framebuffer[0]
    }

    private fun releaseClarityPreviewFramebuffers() {
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            if (clarityPyramidTextureIds[level] != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(clarityPyramidTextureIds[level]), 0)
                clarityPyramidTextureIds[level] = 0
            }
            if (clarityPyramidFboIds[level] != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(clarityPyramidFboIds[level]), 0)
                clarityPyramidFboIds[level] = 0
            }
            clarityPyramidWidths[level] = 0
            clarityPyramidHeights[level] = 0
        }
        if (clarityOutputTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(clarityOutputTextureId), 0)
            clarityOutputTextureId = 0
        }
        if (clarityOutputFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(clarityOutputFboId), 0)
            clarityOutputFboId = 0
        }
        clarityOutputWidth = 0
        clarityOutputHeight = 0
    }

    private fun setupFilmGrainSourceFramebuffer(width: Int, height: Int): Boolean {
        if (
            filmGrainSourceTextureId != 0 &&
            filmGrainSourceFboId != 0 &&
            filmGrainSourceWidth == width &&
            filmGrainSourceHeight == height
        ) {
            return true
        }

        releaseFilmGrainSourceFramebuffer()
        val maxTextureSize = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTextureSize, 0)
        if (width <= 0 || height <= 0 || width > maxTextureSize[0] || height > maxTextureSize[0]) {
            PLog.e(TAG, "Film grain source ${width}x$height exceeds GL_MAX_TEXTURE_SIZE=${maxTextureSize[0]}")
            return false
        }

        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        filmGrainSourceTextureId = texture[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, filmGrainSourceTextureId)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val framebuffer = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffer, 0)
        filmGrainSourceFboId = framebuffer[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, filmGrainSourceFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            filmGrainSourceTextureId,
            0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        val error = GLES30.glGetError()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE || error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "Film grain source framebuffer incomplete: status=$status glError=$error")
            releaseFilmGrainSourceFramebuffer()
            return false
        }
        filmGrainSourceWidth = width
        filmGrainSourceHeight = height
        return true
    }

    private fun releaseFilmGrainSourceFramebuffer() {
        if (filmGrainSourceFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(filmGrainSourceFboId), 0)
            filmGrainSourceFboId = 0
        }
        if (filmGrainSourceTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(filmGrainSourceTextureId), 0)
            filmGrainSourceTextureId = 0
        }
        filmGrainSourceWidth = 0
        filmGrainSourceHeight = 0
    }

    private fun clearClarityPreviewBindings() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        for (textureUnit in CLARITY_PYRAMID_LEVELS downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + textureUnit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUseProgram(0)
    }

    private fun renderClarityPreview(
        sourceTextureId: Int,
        width: Int,
        height: Int,
        strength: Float,
    ): Int {
        if (abs(strength) <= 0.001f) return sourceTextureId
        if (!ensureClarityPrograms()) return sourceTextureId

        val upstreamError = GLES30.glGetError()
        if (upstreamError != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "renderClarityPreview skipped after upstream glError $upstreamError")
            return sourceTextureId
        }
        if (!setupClarityPreviewFramebuffers(width, height)) return sourceTextureId

        GLES30.glDisable(GLES30.GL_BLEND)
        var inputTextureId = sourceTextureId
        var inputWidth = width
        var inputHeight = height
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, clarityPyramidFboIds[level])
            GLES30.glViewport(0, 0, clarityPyramidWidths[level], clarityPyramidHeights[level])
            GLES30.glUseProgram(clarityDownsampleProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uInputTexture"),
                0,
            )
            GLES30.glUniform2f(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uInputTexelSize"),
                1f / inputWidth,
                1f / inputHeight,
            )
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(clarityDownsampleProgram, "uInputIsLuma"),
                if (level == 0) 0 else 1,
            )
            drawSimpleQuad(clarityDownsampleProgram)
            val error = GLES30.glGetError()
            if (error != GLES30.GL_NO_ERROR) {
                clearClarityPreviewBindings()
                PLog.e(TAG, "renderClarityPreview pyramid[$level] glError $error")
                return sourceTextureId
            }
            inputTextureId = clarityPyramidTextureIds[level]
            inputWidth = clarityPyramidWidths[level]
            inputHeight = clarityPyramidHeights[level]
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, clarityOutputFboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(clarityCompositeProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(clarityCompositeProgram, "uInputTexture"), 0)
        val lumaUniforms = arrayOf(
            "uFineLumaTexture",
            "uMediumLumaTexture",
            "uCoarseLumaTexture",
        )
        for (level in 0 until CLARITY_PYRAMID_LEVELS) {
            val textureUnit = level + 1
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + textureUnit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, clarityPyramidTextureIds[level])
            GLES30.glUniform1i(
                GLES30.glGetUniformLocation(clarityCompositeProgram, lumaUniforms[level]),
                textureUnit,
            )
        }
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(clarityCompositeProgram, "uClarity"),
            strength.coerceIn(-1f, 1f),
        )
        drawSimpleQuad(clarityCompositeProgram)
        val error = GLES30.glGetError()
        clearClarityPreviewBindings()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "renderClarityPreview glError $error")
            return sourceTextureId
        }
        return clarityOutputTextureId
    }

    private fun drawPostProcessEffects(targetFboId: Int, width: Int, height: Int, sourceTextureId: Int): Boolean {
        val hdfEnabled = halation > 0.001f
        val softLightEnabled = softLight > 0.001f
        val compositeEnabled = hdfEnabled || softLightEnabled
        val diffusionEnabled = bloom > 0.001f || redHalation > 0.001f

        if (hdfEnabled) renderHdfPreviewBlur(sourceTextureId, width, height)
        if (softLightEnabled) renderSoftLightPreviewBlur(sourceTextureId, width, height)

        return if (diffusionEnabled) {
            val source = if (compositeEnabled) {
                setupPostProcessScratchFbo(width, height)
                if (postProcessScratchFboId == 0 ||
                    !drawPostProcessComposite(postProcessScratchFboId, width, height, sourceTextureId)
                ) return false
                postProcessScratchTextureId
            } else sourceTextureId
            val output = highlightDiffusionGl.renderToTexture(source, width, height, bloom, redHalation, ::drawSimpleQuad)
            drawFboToScreen(targetFboId, width, height, output?.textureId ?: source)
        } else if (compositeEnabled) {
            drawPostProcessComposite(targetFboId, width, height, sourceTextureId)
        } else {
            drawFboToScreen(targetFboId, width, height, sourceTextureId)
        }
    }

    private fun drawPostProcessComposite(targetFboId: Int, width: Int, height: Int, sourceTextureId: Int): Boolean {
        if (sourceTextureId == 0 || !ensurePostProcessCompositeProgram()) return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(hdfCompositeProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfCompositeProgram, "uOriginalTexture"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (halation > 0.001f) hdfTexId[1] else sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfCompositeProgram, "uBloomTexture"), 1)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hdfCompositeProgram, "uHalation"), halation)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (softLight > 0.001f) softLightTexId[1] else sourceTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(hdfCompositeProgram, "uSoftLightTexture"), 3)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(hdfCompositeProgram, "uSoftLight"), softLight)
        drawSimpleQuad(hdfCompositeProgram)
        return true
    }

    private fun getPreviewSpatialEffectScale(width: Int, height: Int): Float {
        val previewLongEdge = maxOf(width, height).coerceAtLeast(1)
        val captureLongEdge = maxOf(photoCaptureWidth, photoCaptureHeight).coerceAtLeast(previewLongEdge)
        val scale = (previewLongEdge.toFloat() / captureLongEdge.toFloat()).coerceIn(0.25f, 1f)
        if (abs(scale - lastLoggedSpatialEffectScale) > 0.01f) {
            lastLoggedSpatialEffectScale = scale
//            PLog.d(
//                TAG,
//                "Preview spatial effect scale=$scale preview=${width}x${height} capture=${photoCaptureWidth}x${photoCaptureHeight}"
//            )
        }
        return scale
    }

    /** 使用 VBO 绘制全屏四边形（用于 HDF Pass，使用 SIMPLE_VERTEX_SHADER） */
    private fun drawSimpleQuad(program: Int) {
        val posLoc = GLES30.glGetAttribLocation(program, "aPosition")
        val texLoc = GLES30.glGetAttribLocation(program, "aTexCoord")
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBufferId)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, POSITION_COMPONENT_COUNT, GLES30.GL_FLOAT, false, 0, 0)
        if (texLoc >= 0) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, texCoordBufferId)
            GLES30.glEnableVertexAttribArray(texLoc)
            GLES30.glVertexAttribPointer(texLoc, TEXTURE_COORD_COMPONENT_COUNT, GLES30.GL_FLOAT, false, 0, 0)
        }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, Shaders.DRAW_ORDER.size, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glDisableVertexAttribArray(posLoc)
        if (texLoc >= 0) GLES30.glDisableVertexAttribArray(texLoc)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun initPassthroughProgram() {
        val vertexShader = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, Shaders.VERTEX_SHADER)
        val fragmentShader = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, Shaders.FRAGMENT_SHADER_PASSTHROUGH)

        if (vertexShader == 0 || fragmentShader == 0) {
            PLog.e(TAG, "Failed to compile passthrough shaders")
            return
        }

        passthroughProgramId = GlUtils.linkProgram(vertexShader, fragmentShader)
        GLES30.glDeleteShader(vertexShader)
        GLES30.glDeleteShader(fragmentShader)

        if (passthroughProgramId != 0) {
            uPassMVPMatrixLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uMVPMatrix")
            uPassSTMatrixLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uSTMatrix")
            uPassCameraTextureLocation = GLES30.glGetUniformLocation(passthroughProgramId, "uCameraTexture")
            aPassPositionLocation = GLES30.glGetAttribLocation(passthroughProgramId, "aPosition")
            aPassTexCoordLocation = GLES30.glGetAttribLocation(passthroughProgramId, "aTexCoord")
        }
    }

    private fun initMeteringFbo() {
        if (meteringFboId != 0 && meteringTextureId != 0) return
        if (meteringFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(meteringFboId), 0)
            meteringFboId = 0
        }
        if (meteringTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(meteringTextureId), 0)
            meteringTextureId = 0
        }
        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        meteringFboId = fbos[0]

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        meteringTextureId = textures[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, meteringTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            METERING_SIZE, METERING_SIZE, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, meteringFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, meteringTextureId, 0
        )

        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            PLog.e(TAG, "Failed to create metering FBO: $status")
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun initCaptureFbo(width: Int, height: Int) {
        if (captureFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(captureFboId), 0)
            captureFboId = 0
        }
        if (captureTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(captureTextureId), 0)
            captureTextureId = 0
        }

        val fbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        captureFboId = fbos[0]

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        captureTextureId = textures[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, captureTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, captureFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, captureTextureId, 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /**
     * 初始化顶点缓冲
     */
    private fun initBuffers() {
        // 顶点位置缓冲
        val vertexBuffer = GlUtils.createFloatBuffer(Shaders.FULL_QUAD_VERTICES)
        val vertexBufferIds = IntArray(1)
        GLES30.glGenBuffers(1, vertexBufferIds, 0)
        vertexBufferId = vertexBufferIds[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBufferId)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            Shaders.FULL_QUAD_VERTICES.size * BYTES_PER_FLOAT,
            vertexBuffer,
            GLES30.GL_STATIC_DRAW
        )

        // 纹理坐标缓冲
        val texCoordBuffer = GlUtils.createFloatBuffer(Shaders.TEXTURE_COORDS)
        val texCoordBufferIds = IntArray(1)
        GLES30.glGenBuffers(1, texCoordBufferIds, 0)
        texCoordBufferId = texCoordBufferIds[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, texCoordBufferId)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            Shaders.TEXTURE_COORDS.size * BYTES_PER_FLOAT,
            texCoordBuffer,
            GLES30.GL_STATIC_DRAW
        )

        // 索引缓冲
        val indexBuffer = ByteBuffer.allocateDirect(Shaders.DRAW_ORDER.size * BYTES_PER_SHORT)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .put(Shaders.DRAW_ORDER)
        indexBuffer.position(0)

        val indexBufferIds = IntArray(1)
        GLES30.glGenBuffers(1, indexBufferIds, 0)
        indexBufferId = indexBufferIds[0]
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER,
            Shaders.DRAW_ORDER.size * BYTES_PER_SHORT,
            indexBuffer,
            GLES30.GL_STATIC_DRAW
        )

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /**
     * 设置 LUT
     * 注意：需要在 GL 线程中调用
     */
    internal fun setCreativeLook(lutConfig: LutConfig?, recipe: ColorRecipeParams): Boolean {
        val lutChanged = currentLutConfig !== lutConfig ||
            (surfaceReady && lutTextureId == 0 && lutConfig?.isValid() == true)
        if (lutChanged) {
            setLut(lutConfig)
            lutEnabled = lutConfig != null
        }
        val recipeChanged = creativeRecipeParams?.isSameAs(recipe) != true
        val curveMissing = needsCreativeCurveTexture()
        if (recipeChanged) {
            val snapshot = recipe.snapshotCurves()
            setRecipeParams(snapshot)
            creativeRecipeParams = snapshot
            colorRecipeEnabled = !snapshot.isDefault()
        } else if (curveMissing) {
            queueCreativeCurveTexture()
        }
        return lutChanged || recipeChanged || curveMissing
    }

    internal fun setBaselineLook(lutConfig: LutConfig?, recipe: ColorRecipeParams): Boolean {
        val lutChanged = currentBaselineLutConfig !== lutConfig ||
            (surfaceReady && baselineLutTextureId == 0 && lutConfig?.isValid() == true)
        if (lutChanged) {
            setBaselineLut(lutConfig)
            baselineLutEnabled = lutConfig != null
        }
        val recipeChanged = !baselineRecipeParams.isSameAs(recipe)
        val curveMissing = needsBaselineCurveTexture()
        if (recipeChanged) {
            updateBaselineRecipeParams(recipe.snapshotCurves())
        } else if (curveMissing) {
            queueBaselineCurveTexture()
        }
        return lutChanged || recipeChanged || curveMissing
    }

    private fun setLut(lutConfig: LutConfig?) {
        // 如果 Surface 尚未创建，保存配置稍后处理
        if (!surfaceReady) {
            currentLutConfig = lutConfig
            pendingLutConfig = lutConfig
            return
        }

        setLutInternal(lutConfig)
    }

    fun setEnginePreview(settings: RawEnginePreviewSettings?) {
        previewRawChannel?.noteRenderReconfigured()
        rawPreviewEngine.setSettings(settings)
    }

    internal fun setYuvEnginePreview(plan: RawEnginePreviewPlan?) {
        yuvEnginePreviewPlan = plan
    }

    private fun setBaselineLut(lutConfig: LutConfig?) {
        if (!surfaceReady) {
            currentBaselineLutConfig = lutConfig
            pendingBaselineLutConfig = lutConfig
            return
        }
        setBaselineLutInternal(lutConfig)
    }

    /**
     * 内部方法：实际设置 LUT
     * 仅在 Surface 已创建后调用
     */
    private fun setLutInternal(lutConfig: LutConfig?) {
        // 删除旧的 LUT 纹理
        if (lutTextureId != 0) {
            GlUtils.deleteTexture(lutTextureId)
            lutTextureId = 0
        }

        currentLutConfig = lutConfig

        if (lutConfig != null && lutConfig.isValid()) {
            lutTextureId = previewTiming.cpu("lut.upload.creative.${lutConfig.size}") {
                GlUtils.create3DTexture(lutConfig)
            }
            lutSize = lutConfig.size.toFloat()
            lutEnabled = true
//            PLog.d(TAG, "LUT set: ${lutConfig.title}, size: ${lutConfig.size}")
        } else {
            lutEnabled = false
        }
    }

    private fun setBaselineLutInternal(lutConfig: LutConfig?) {
        if (baselineLutTextureId != 0) {
            GlUtils.deleteTexture(baselineLutTextureId)
            baselineLutTextureId = 0
        }

        currentBaselineLutConfig = lutConfig

        if (lutConfig != null && lutConfig.isValid()) {
            baselineLutTextureId = previewTiming.cpu("lut.upload.baseline.${lutConfig.size}") {
                GlUtils.create3DTexture(lutConfig)
            }
            baselineLutSize = lutConfig.size.toFloat()
            baselineLutEnabled = true
        } else {
            baselineLutEnabled = false
        }
    }

    /**
     * App 从后台恢复时，GLSurfaceView 可能保留了 Kotlin 层的 LUT 选择状态，
     * 但底层 GL texture 已随 Surface/Context 生命周期失效。按当前配置强制重建，
     * 避免 UI 仍显示已选 LUT 而预览实际走无 LUT 路径。
     */
    fun restoreLutTexturesAfterResume() {
        if (!surfaceReady) {
            // Surface 还没重建时，保留已经排队的配置，不要被当前缓存的 null 覆盖掉。
            pendingLutConfig = pendingLutConfig ?: currentLutConfig
            pendingBaselineLutConfig = pendingBaselineLutConfig ?: currentBaselineLutConfig
            PLog.d(TAG, "restore LUT deferred: surface not ready")
            return
        }

        currentBaselineLutConfig?.let { config ->
            PLog.d(TAG, "restore baseline LUT texture after resume: ${config.title}")
            setBaselineLutInternal(config)
        }

        currentLutConfig?.let { config ->
            PLog.d(TAG, "restore LUT texture after resume: ${config.title}")
            setLutInternal(config)
        }
    }

    /**
     * 设置预览尺寸
     */
    fun setPreviewSize(width: Int, height: Int) {
        val sizeChanged = previewWidth != width || previewHeight != height
        previewWidth = width
        previewHeight = height
        surfaceTexture?.setDefaultBufferSize(width, height)
        if (sizeChanged && previewStabilizationUseCase != null) {
            mgcEisRenderer.release()
            recreatePreviewStabilizationSession()
        }
        // 更新 MVP 矩阵以处理 center crop
        updateMVPMatrix()
        updateCaptureSize()
    }

    fun setStabilizationInputSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 ||
            (stabilizationInputWidth == width && stabilizationInputHeight == height)
        ) {
            return
        }
        stabilizationInputWidth = width
        stabilizationInputHeight = height
        if (previewStabilizationUseCase != null) {
            mgcEisRenderer.release()
            recreatePreviewStabilizationSession()
        }
    }

    fun setStabilizationCoordinator(coordinator: RealtimeStabilizationCoordinator?) {
        if (stabilizationCoordinator === coordinator) return
        stabilizationCoordinator = coordinator
        recreatePreviewStabilizationSession()
    }

    private var previewStabilizationLookahead = DEFAULT_VIDEO_STABILIZATION_LOOKAHEAD

    fun setPreviewStabilization(
        useCase: StabilizationUseCase?,
        strength: Float,
        lookaheadFrames: Int = DEFAULT_VIDEO_STABILIZATION_LOOKAHEAD,
    ) {
        val normalizedStrength = normalizeStabilizationStrength(strength)
        val normalizedLookahead = normalizeStabilizationLookahead(lookaheadFrames)
        if (previewStabilizationUseCase == useCase &&
            abs(previewStabilizationStrength - normalizedStrength) <= 0.0001f &&
            previewStabilizationLookahead == normalizedLookahead
        ) {
            return
        }
        previewStabilizationUseCase = useCase
        previewStabilizationStrength = normalizedStrength
        previewStabilizationLookahead = normalizedLookahead
        PLog.i(
            TAG,
            "Preview stabilization useCase=${useCase?.name ?: "OFF"}, " +
                "strength=$normalizedStrength, lookahead=$normalizedLookahead"
        )
        recreatePreviewStabilizationSession()
    }

    private fun recreatePreviewStabilizationSession() {
        stabilizationSession?.stop()
        mgcEisPresentationTransform.reset()
        stabilizationSession = previewStabilizationUseCase?.let { useCase ->
            stabilizationCoordinator?.createSession(
                useCase = useCase,
                strength = previewStabilizationStrength,
                frameWidth = stabilizationInputWidth,
                frameHeight = stabilizationInputHeight,
                lookaheadFrames = previewStabilizationLookahead,
                onFrameAvailable = { requestPreviewRender(PreviewRenderRequest.STABILIZATION) },
            )
        }
        val sharedVideoPreview = previewStabilizationUseCase == StabilizationUseCase.VIDEO &&
            sharedRgbConsumer?.isActive == true
        stabilizationSessionStarted = !renderingPaused && !sharedVideoPreview &&
            stabilizationSession?.start() == true
        currentCameraTextureSource = PreviewColorTextureSource.EXTERNAL_OES
        currentCameraTextureTarget = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        currentCameraTextureId = cameraTextureId
        currentCameraTextureMatrix = stMatrix
        currentFrameTimestampNs = 0L
        currentTextureIsRaw = false
    }

    /** Converts with the ordinary preview's color rules, then applies only EIS geometry. */
    private fun renderMgcEisFrame(
        frame: com.hinnka.mycamera.stabilization.StabilizationFrame,
    ): MgcEisRenderer.Frame? {
        return frame.image.use { image ->
            val size = cameraPreviewTextureSize(image.width, image.height)
            val textureId = previewYuvRenderer.render(image.image, size.width, size.height)
            if (textureId == 0) return null
            mgcEisRenderer.render(
                textureId = textureId,
                width = size.width,
                height = size.height,
                timestampNs = frame.timestampNs,
                rowHomographies = frame.transform?.rowHomographies,
            )?.also {
                currentCameraTextureWidth = size.width
                currentCameraTextureHeight = size.height
            }
        }
    }

    fun setCaptureSize(width: Int, height: Int) {
        photoCaptureWidth = width.coerceAtLeast(0)
        photoCaptureHeight = height.coerceAtLeast(0)
    }

    fun setSourceCrop(crop: PhantomPipCrop): Boolean {
        val normalized = crop.normalized()
        if (cropRect[0] == normalized.left && cropRect[1] == normalized.top &&
            cropRect[2] == normalized.right && cropRect[3] == normalized.bottom
        ) return false
        cropRect[0] = normalized.left
        cropRect[1] = normalized.top
        cropRect[2] = normalized.right
        cropRect[3] = normalized.bottom
        updateMVPMatrix()
        return true
    }

    /**
     * 设置传感器方向 (硬件属性)
     */
    fun setSensorOrientation(orientation: Int) {
        if (sensorOrientation != orientation) {
            sensorOrientation = orientation
            updateMVPMatrix()
            updateCaptureSize()
        }
    }

    /**
     * 设置校正偏移 (用户设置)
     */
    fun setCalibrationOffset(offset: Int) {
        if (calibrationOffset != offset) {
            calibrationOffset = offset
            updateMVPMatrix()
            updateCaptureSize()
        }
    }

    /**
     * 设置设备旋转方向 (0, 90, 180, 270)
     */
    fun setDeviceRotation(degrees: Int) {
        if (deviceRotation != degrees) {
            deviceRotation = degrees
            updateMVPMatrix()
            updateCaptureSize()
        }
    }

    /**
     * 设置镜头朝向
     */
    fun setLensFacing(facing: Int) {
        if (lensFacing != facing) {
            lensFacing = facing
            updateMVPMatrix()
            updateCaptureSize()
        }
    }

    fun setCaptureAspectRatio(aspectRatio: Float) {
        val safeAspectRatio = aspectRatio.coerceAtLeast(0f)
        if (kotlin.math.abs(captureAspectRatio - safeAspectRatio) > 0.0001f) {
            captureAspectRatio = safeAspectRatio
            updateCaptureSize()
        }
    }

    /**
     * 计算相对于传感器的总旋转角度 (用于确定最终图片的宽高比)
     * 参考 CameraViewModel.saveImage 的逻辑
     */
    private fun calculateTotalRotation(): Int {
        val baseRotation = if (lensFacing == 0 /* CameraCharacteristics.LENS_FACING_FRONT */) {
            (sensorOrientation - deviceRotation + 360) % 360
        } else {
            (sensorOrientation + deviceRotation) % 360
        }
        return (baseRotation + calibrationOffset) % 360
    }

    /**
     * 计算 Live Photo 相对于竖屏编码画布需要应用的显示旋转。
     *
     * FBO 已经经过 SurfaceTexture 矩阵处理，镜头朝向及前摄镜像不会改变这里的显示旋转方向。
     * 因此必须与普通视频的 orientation hint 一致，直接使用设备旋转；前摄横屏若反向取角度，
     * 90/270 度会相差 180 度。
     */
    private fun getApplyRotation(): Int {
        return resolveLivePhotoRotationDegrees(deviceRotation, calibrationOffset)
    }

    /**
     * 更新 MVP 矩阵以实现 center crop 效果
     * 
     * 当预览尺寸与显示区域比例不匹配时，放大画面并裁切超出部分
     */
    private fun updateMVPMatrix() {
        val computedMatrix = buildMvpMatrix(viewportWidth, viewportHeight)
        System.arraycopy(computedMatrix, 0, mvpMatrix, 0, mvpMatrix.size)

//        PLog.d(
//            TAG,
//            "MVP matrix updated: viewport=${viewportWidth}x${viewportHeight}, preview=${previewWidth}x${previewHeight}"
//        )
    }

    private fun buildMvpMatrix(targetWidth: Int, targetHeight: Int): FloatArray {
        val matrix = FloatArray(16)
        Matrix.setIdentityM(matrix, 0)
        if (targetWidth <= 0 || targetHeight <= 0) {
            return matrix
        }

        // The display FBO also feeds Live Photo and preview snapshots, so the optical rotation
        // belongs here and must be applied only once.
        val opticalOffset = if (currentFrameOpticallyInverted) 180 else 0
        val presentationOffset = (calibrationOffset + opticalOffset) % 360
        val isSwapped = (sensorOrientation + presentationOffset) % 180 != 0
        val cropWidth = (cropRect[2] - cropRect[0]).coerceAtLeast(0.05f)
        val cropHeight = (cropRect[3] - cropRect[1]).coerceAtLeast(0.05f)
        val sourceWidth = if (currentTextureIsRaw) currentCameraTextureWidth else previewWidth
        val sourceHeight = if (currentTextureIsRaw) currentCameraTextureHeight else previewHeight
        val previewAspect = if (isSwapped) {
            (sourceHeight.toFloat() * cropHeight) / (sourceWidth.toFloat() * cropWidth)
        } else {
            (sourceWidth.toFloat() * cropWidth) / (sourceHeight.toFloat() * cropHeight)
        }
        val viewAspect = targetWidth.toFloat() / targetHeight.toFloat()

        if (presentationOffset != 0) {
            Matrix.rotateM(matrix, 0, (-presentationOffset).toFloat(), 0f, 0f, 1f)
        }

        if (previewAspect != viewAspect) {
            val scaleX: Float
            val scaleY: Float
            if (viewAspect > previewAspect) {
                scaleX = 1f
                scaleY = viewAspect / previewAspect
            } else {
                scaleX = previewAspect / viewAspect
                scaleY = 1f
            }
            Matrix.scaleM(matrix, 0, scaleX, scaleY, 1f)
        }
        return matrix
    }

    private fun buildTextureMvpMatrix(
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): FloatArray {
        val matrix = FloatArray(16)
        Matrix.setIdentityM(matrix, 0)
        if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return matrix
        }

        val sourceAspect = sourceWidth.toFloat() / sourceHeight.toFloat()
        val targetAspect = targetWidth.toFloat() / targetHeight.toFloat()

        if (sourceAspect != targetAspect) {
            val scaleX: Float
            val scaleY: Float
            if (targetAspect > sourceAspect) {
                scaleX = 1f
                scaleY = targetAspect / sourceAspect
            } else {
                scaleX = sourceAspect / targetAspect
                scaleY = 1f
            }
            Matrix.scaleM(matrix, 0, scaleX, scaleY, 1f)
        }

        return matrix
    }

    private fun updateCaptureSize() {
        val targetAspectRatio = captureAspectRatio.takeIf { it > 0f } ?: run {
            val totalRotation = calculateTotalRotation()
            val isSwapped = totalRotation % 180 != 0
            val actualWidth = if (isSwapped) previewHeight else previewWidth
            val actualHeight = if (isSwapped) previewWidth else previewHeight
            actualWidth.toFloat() / actualHeight.coerceAtLeast(1).toFloat()
        }

        if (targetAspectRatio >= 1f) {
            captureWidth = captureMaxLongEdge
            captureHeight = (captureMaxLongEdge / targetAspectRatio).toInt()
        } else {
            captureHeight = captureMaxLongEdge
            captureWidth = (captureMaxLongEdge * targetAspectRatio).toInt()
        }
        captureWidth = captureWidth.coerceAtLeast(1)
        captureHeight = captureHeight.coerceAtLeast(1)
//        PLog.d(TAG, "Update capture size: ${captureWidth}x${captureHeight}, totalRotation: $totalRotation")
    }

    /**
     * 请求捕获预览帧
     * 会在下一帧渲染后捕获并通过回调返回
     */
    fun capturePreviewFrame(
        maxLongEdge: Int = DEFAULT_PREVIEW_CAPTURE_MAX_LONG_EDGE,
        source: PreviewCaptureSource = PreviewCaptureSource.FinalDisplay,
        onCaptured: (Bitmap) -> Unit
    ) {
        captureMaxLongEdge = maxLongEdge.coerceAtLeast(1)
        updateCaptureSize()
        pendingPreviewCaptureRequests.addLast(
            PreviewCaptureRequest(
                width = captureWidth,
                height = captureHeight,
                source = source,
                onCaptured = { bitmap, _ -> onCaptured(bitmap) },
            )
        )
    }

    internal fun captureOriginalPreviewFrame(onCaptured: (Bitmap, RawThumbnailSnapshot?) -> Unit) {
        captureMaxLongEdge = DEFAULT_PREVIEW_CAPTURE_MAX_LONG_EDGE
        updateCaptureSize()
        pendingPreviewCaptureRequests.addLast(
            PreviewCaptureRequest(captureWidth, captureHeight, PreviewCaptureSource.Original, onCaptured, captureRawSnapshot = true)
        )
    }

    fun captureRenderedPreviewFrame(onCaptured: (Bitmap) -> Unit) {
        if (viewportWidth <= 0 || viewportHeight <= 0) return
        pendingPreviewCaptureRequests.addLast(
            PreviewCaptureRequest(
                width = viewportWidth,
                height = viewportHeight,
                source = PreviewCaptureSource.FinalDisplay,
                onCaptured = { bitmap, _ -> onCaptured(bitmap) },
            )
        )
    }

    private fun requestEyeFocusSample(sampleTimeNanos: Long) {
        val viewportAspectRatio = viewportWidth.toFloat() / viewportHeight
        val scale = EYE_FOCUS_SAMPLE_MAX_LONG_EDGE.toFloat() / maxOf(viewportWidth, viewportHeight)
        pendingPreviewCaptureRequests.addLast(
            PreviewCaptureRequest(
                width = (viewportWidth * scale).toInt().coerceAtLeast(1),
                height = (viewportHeight * scale).toInt().coerceAtLeast(1),
                source = PreviewCaptureSource.Original,
                usesViewportGeometry = true,
                deferEyeFocusReadback = currentTextureIsRaw,
                onCaptured = { bitmap, _ ->
                    val callback = onEyeFocusInputAvailable
                    if (callback == null) {
                        bitmap.recycle()
                    } else {
                        isEyeFocusBusy = true
                        callback(
                            EyeFocusPreviewFrame(
                                bitmap = bitmap,
                                sampleStartedAtNanos = sampleTimeNanos,
                                captureDurationNanos =
                                    (SystemClock.elapsedRealtimeNanos() - sampleTimeNanos).coerceAtLeast(0L),
                                viewportAspectRatio = viewportAspectRatio,
                            )
                        )
                    }
                },
            )
        )
    }

    private fun capturePendingPreviewFrames(
        finalDisplayTextureId: Int?,
        finalDisplayWidth: Int,
        finalDisplayHeight: Int,
        compositeFinalDisplay: Boolean
    ) {
        while (pendingPreviewCaptureRequests.isNotEmpty()) {
            val request = pendingPreviewCaptureRequests.removeFirst()
            when (request.source) {
                PreviewCaptureSource.Original -> captureOriginalPreviewFrameInternal(request)

                PreviewCaptureSource.FinalDisplay -> capturePreviewFrameInternal(
                    request = request,
                    sourceTextureId = finalDisplayTextureId,
                    sourceWidth = finalDisplayWidth,
                    sourceHeight = finalDisplayHeight,
                    compositeWithHdf = compositeFinalDisplay
                )
            }
        }
    }

    /**
     * 内部方法：捕获当前帧为小尺寸 Bitmap
     * 必须在 GL 线程中调用
     */
    private fun capturePreviewFrameInternal(
        request: PreviewCaptureRequest,
        sourceTextureId: Int? = null,
        sourceWidth: Int = viewportWidth,
        sourceHeight: Int = viewportHeight,
        compositeWithHdf: Boolean = false,
        suppressColorLayers: Boolean = false
    ) {
        try {
            val targetWidth = request.width
            val targetHeight = request.height
            if (targetWidth != lastCaptureWidth || targetHeight != lastCaptureHeight) {
                initCaptureFbo(targetWidth, targetHeight)
                lastCaptureWidth = targetWidth
                lastCaptureHeight = targetHeight
            }

            if (sourceTextureId != null && sourceTextureId != 0) {
                if (compositeWithHdf) {
                    drawPostProcessEffects(captureFboId, targetWidth, targetHeight, sourceTextureId)
                } else {
                    drawFboToScreen(
                        fboId = captureFboId,
                        width = targetWidth,
                        height = targetHeight,
                        sourceTextureId = sourceTextureId,
                        targetMvpMatrix = buildTextureMvpMatrix(
                            sourceWidth = sourceWidth,
                            sourceHeight = sourceHeight,
                            targetWidth = targetWidth,
                            targetHeight = targetHeight
                        )
                    )
                }
            } else {
                drawInternal(
                    fboId = captureFboId,
                    width = targetWidth,
                    height = targetHeight,
                    targetMvpMatrix = if (request.usesViewportGeometry) mvpMatrix else buildMvpMatrix(targetWidth, targetHeight),
                    suppressBaselineLayer = suppressColorLayers,
                    suppressCreativeLayer = suppressColorLayers,
                    suppressCameraEngine = suppressColorLayers,
                )
            }

            // 2. 读取像素
            // drawInternal 中的附加 pass 可能改变 framebuffer；读回必须以本次请求的
            // capture FBO 为唯一来源，不能依赖调用链遗留的 GL 绑定状态。
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, captureFboId)
            GLES30.glViewport(0, 0, targetWidth, targetHeight)
            if (request.deferEyeFocusReadback) {
                val listener = onEyeFocusInputAvailable ?: return
                val channel = previewRawChannel ?: return
                val generation = rawStreamGeneration
                val pauseGeneration = eyeFocusPauseGeneration
                if (renderingPaused) return
                val width = viewportWidth
                val height = viewportHeight
                val transform = mvpMatrix.copyOf()
                eyeFocusReadback.submit(
                    targetWidth, targetHeight,
                    isCurrent = {
                        !renderingPaused && eyeFocusPauseGeneration == pauseGeneration &&
                            currentTextureIsRaw && previewRawChannel === channel && channel.isActive &&
                            rawStreamGeneration == generation && viewportWidth == width && viewportHeight == height &&
                            mvpMatrix.contentEquals(transform) && onEyeFocusInputAvailable === listener && !isEyeFocusBusy
                    },
                    onBitmap = { request.onCaptured(it, null) },
                )
                return
            }
            val pixelSize = targetWidth * targetHeight * 4
            if (pboId == 0) {
                val pbos = IntArray(1)
                GLES30.glGenBuffers(1, pbos, 0)
                pboId = pbos[0]
            }

            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboId)
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, pixelSize, null, GLES30.GL_STREAM_READ)
            GLES30.glReadPixels(0, 0, targetWidth, targetHeight, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
            val finalBitmap = mapPreviewPixelPackBitmap(targetWidth, targetHeight) ?: return
            val rawSnapshot = if (request.captureRawSnapshot && currentTextureIsRaw) {
                captureRawThumbnail(targetWidth, targetHeight)
            } else null
            request.onCaptured(finalBitmap, rawSnapshot)

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to capture preview frame", e)
        } finally {
            restorePixelReadbackState()
        }
    }

    private fun captureOriginalPreviewFrameInternal(request: PreviewCaptureRequest) {
        capturePreviewFrameInternal(
            request = request,
            suppressColorLayers = true
        )
    }

    private fun captureRawThumbnail(width: Int, height: Int): RawThumbnailSnapshot? {
        val input = currentRawPreview ?: return null
        val scale = 320f / maxOf(width, height)
        val resultWidth = (width * scale).toInt().coerceAtLeast(1)
        val resultHeight = (height * scale).toInt().coerceAtLeast(1)
        var texture = 0
        var framebuffer = 0
        return try {
            texture = MgcGlesSurfaces.texture(
                GLES30.GL_RGBA16F, resultWidth, resultHeight, "RAW preset thumbnail", GLES30.GL_LINEAR,
            )
            framebuffer = MgcGlesSurfaces.framebuffer("RAW preset thumbnail", texture)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
            GLES30.glViewport(0, 0, resultWidth, resultHeight)
            GLES30.glDisable(GLES30.GL_BLEND)
            val mvp = buildMvpMatrix(resultWidth, resultHeight)
            for (index in 1..13 step 4) mvp[index] = -mvp[index]
            drawCopyTexture(input.source.textureId, mvp, input.matrix, cropRect)
            val pixels = ByteBuffer.allocateDirect(resultWidth * resultHeight * 4 * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0)
            GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0)
            GLES30.glReadPixels(0, 0, resultWidth, resultHeight, GLES30.GL_RGBA, GLES30.GL_FLOAT, pixels)
            check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "RAW preset thumbnail readback failed" }
            RawThumbnailSnapshot(resultWidth, resultHeight, pixels.asReadOnlyBuffer(), input.source.metadata)
        } catch (error: RuntimeException) {
            PLog.e(TAG, "Unable to capture RAW preset thumbnail", error)
            null
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            MgcGlesSurfaces.deleteFramebuffers(framebuffer)
            MgcGlesSurfaces.deleteTextures(texture)
        }
    }

    private var lastRunMeteringTime = 0L

    private fun runMeteringInternal(
        histogramSourceTextureId: Int? = null,
        compositeWithHdf: Boolean = false,
        suppressBaselineLayerForHistogram: Boolean = false,
    ) {
        if (meteringFboId == 0) return
        val pixelSize = METERING_SIZE * METERING_SIZE * 4
        if (!ensurePixelPackPbos(meteringPboIds, pixelSize)) return

        val writeIndex = meteringPboIndex % 2
        val readIndex = (meteringPboIndex + 1) % 2
        var completedMeteringBytes: ByteArray? = null
        var completedHistogramBytes: ByteArray? = null
        val completedSettings = meteringPboSettings[readIndex]
        if (meteringPboIndex > 0 && isPixelPackFenceReady(meteringPboFences, readIndex)) {
            completedMeteringBytes = mapPixelPackBufferBytes(meteringPboIds[readIndex], pixelSize)
            completedHistogramBytes = if (meteringPboHasSeparateHistogram[readIndex]) {
                mapPixelPackBufferBytes(histogramPboIds[readIndex], pixelSize) ?: completedMeteringBytes
            } else {
                completedMeteringBytes
            }
            deletePixelPackFence(meteringPboFences, readIndex)
            meteringPboHasSeparateHistogram[readIndex] = false
        }
        val currentSettings = previewMetering

        val now = System.currentTimeMillis()
        if (now - lastRunMeteringTime < 100) {
            dispatchMeteringCalculation(completedMeteringBytes, completedHistogramBytes, completedSettings)
            return
        }
        if (!isPixelPackBufferWritable(meteringPboFences, writeIndex)) {
            dispatchMeteringCalculation(completedMeteringBytes, completedHistogramBytes, completedSettings)
            return
        }
        lastRunMeteringTime = now

        val hasSeparateHistogram = onHistogramUpdated != null && (
            (histogramSourceTextureId != null && histogramSourceTextureId != 0) ||
                (!currentTextureIsRaw && yuvEnginePreviewPlan != null) ||
                (hasBaselineLayer() && !suppressBaselineLayerForHistogram) ||
                hasCreativeLayer() ||
                (!currentTextureIsRaw && videoLogProfile.isEnabled)
            )

        try {
            // 半自动测光与高光点始终基于未套用创意调色/YUV 引擎预览的画面，避免滤镜或眼控切 FBO 导致测光波动。
            val meteringDrawn = drawInternal(
                fboId = meteringFboId,
                width = METERING_SIZE,
                height = METERING_SIZE,
                targetMvpMatrix = mvpMatrix,
                suppressBaselineLayer = true,
                suppressCreativeLayer = true,
                suppressCameraEngine = true,
            )
            if (meteringDrawn) {
                readMeteringFboToPbo(meteringPboIds[writeIndex])
                var separateHistogramWritten = false
                if (hasSeparateHistogram && ensurePixelPackPbos(histogramPboIds, pixelSize)) {
                    // 实时直方图始终反映最终预览画面（不含峰值对焦描边），保证 RAW / YUV 预览流与双层 FBO 口径一致。
                    val histogramDrawn = if (histogramSourceTextureId != null && histogramSourceTextureId != 0) {
                        if (compositeWithHdf) {
                            drawPostProcessEffects(
                                meteringFboId,
                                METERING_SIZE,
                                METERING_SIZE,
                                histogramSourceTextureId,
                            )
                        } else {
                            drawFboToScreen(
                                fboId = meteringFboId,
                                width = METERING_SIZE,
                                height = METERING_SIZE,
                                sourceTextureId = histogramSourceTextureId,
                            )
                        }
                    } else {
                        drawInternal(
                            fboId = meteringFboId,
                            width = METERING_SIZE,
                            height = METERING_SIZE,
                            targetMvpMatrix = mvpMatrix,
                            suppressBaselineLayer = suppressBaselineLayerForHistogram,
                            reusePreparedToneBase = true,
                        )
                    }
                    if (histogramDrawn) {
                        readMeteringFboToPbo(histogramPboIds[writeIndex])
                        separateHistogramWritten = true
                    }
                }
                meteringPboFences[writeIndex] = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                meteringPboSettings[writeIndex] = currentSettings
                meteringPboHasSeparateHistogram[writeIndex] = separateHistogramWritten
                meteringPboIndex++
            }
        } finally {
            restorePixelReadbackState()
        }

        dispatchMeteringCalculation(completedMeteringBytes, completedHistogramBytes, completedSettings)
    }

    private fun readMeteringFboToPbo(pboId: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, meteringFboId)
        GLES30.glViewport(0, 0, METERING_SIZE, METERING_SIZE)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
        GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
        GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0)
        GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboId)
        GLES30.glReadPixels(0, 0, METERING_SIZE, METERING_SIZE, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
    }

    private fun mapPixelPackBufferBytes(pboId: Int, pixelSize: Int): ByteArray? {
        if (pboId == 0) return null
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboId)
        val mappedBuffer = GLES30.glMapBufferRange(
            GLES30.GL_PIXEL_PACK_BUFFER,
            0,
            pixelSize,
            GLES30.GL_MAP_READ_BIT
        ) as? ByteBuffer
        val bytes = if (mappedBuffer != null) {
            ByteArray(pixelSize).also {
                mappedBuffer.rewind()
                mappedBuffer.get(it)
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            }
        } else {
            null
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        return bytes
    }

    private fun ensurePixelPackPbos(pboIds: IntArray, pixelSize: Int): Boolean {
        if (pboIds[0] != 0 && pboIds[1] != 0) return true
        if (pboIds.any { it != 0 }) {
            GLES30.glDeleteBuffers(pboIds.size, pboIds, 0)
            for (i in pboIds.indices) {
                pboIds[i] = 0
            }
        }

        GLES30.glGenBuffers(2, pboIds, 0)
        var success = true
        for (i in 0 until 2) {
            if (pboIds[i] == 0) {
                success = false
                break
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pboIds[i])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, pixelSize, null, GLES30.GL_STREAM_READ)
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        if (!success) {
            GLES30.glDeleteBuffers(pboIds.size, pboIds, 0)
            for (i in pboIds.indices) {
                pboIds[i] = 0
            }
        }
        return success
    }

    private fun isPixelPackBufferWritable(fences: LongArray, index: Int): Boolean {
        val fence = fences[index]
        if (fence == 0L) return true
        if (!isPixelPackFenceReady(fences, index)) return false
        deletePixelPackFence(fences, index)
        return true
    }

    private fun isPixelPackFenceReady(fences: LongArray, index: Int): Boolean {
        val fence = fences[index]
        if (fence == 0L) return false
        val result = GLES30.glClientWaitSync(fence, 0, 0)
        return result == GLES30.GL_ALREADY_SIGNALED || result == GLES30.GL_CONDITION_SATISFIED
    }

    private fun deletePixelPackFence(fences: LongArray, index: Int) {
        val fence = fences[index]
        if (fence != 0L) {
            GLES30.glDeleteSync(fence)
            fences[index] = 0L
        }
    }

    private fun releasePixelPackPbos(pboIds: IntArray, fences: LongArray) {
        for (i in fences.indices) {
            deletePixelPackFence(fences, i)
        }
        if (pboIds.any { it != 0 }) {
            GLES30.glDeleteBuffers(pboIds.size, pboIds, 0)
        }
        resetPixelPackState(pboIds, fences)
    }

    private fun resetPixelPackState(pboIds: IntArray, fences: LongArray) {
        for (i in pboIds.indices) {
            pboIds[i] = 0
            fences[i] = 0L
        }
    }

    private fun restorePixelReadbackState() {
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    private fun dispatchMeteringCalculation(
        meteringBytesCopy: ByteArray?,
        histogramBytesCopy: ByteArray?,
        settings: PreviewMeteringSettings?,
    ) {
        if (meteringBytesCopy == null || settings == null) return
        if (!meteringDispatchInFlight.compareAndSet(false, true)) return

        try {
            if (meteringExecutor.isShutdown) {
                meteringDispatchInFlight.set(false)
                return
            }
            meteringExecutor.execute {
                try {
                    calculateMeteringResults(
                        meteringBytes = meteringBytesCopy,
                        histogramBytes = histogramBytesCopy ?: meteringBytesCopy,
                        settings = settings,
                    )
                } catch (e: Exception) {
                    PLog.e(TAG, "Failed to calculate metering results", e)
                } finally {
                    meteringDispatchInFlight.set(false)
                }
            }
        } catch (e: Exception) {
            meteringDispatchInFlight.set(false)
            PLog.e(TAG, "Failed to dispatch metering task", e)
        }
    }

    fun setRenderingPaused(paused: Boolean) {
        renderingPaused = paused
        if (paused) {
            eyeFocusPauseGeneration++
            stabilizationSession?.stop()
            stabilizationSessionStarted = false
            currentFrameTimestampNs = 0L
        }
    }

    private fun calculateMeteringResults(
        meteringBytes: ByteArray,
        histogramBytes: ByteArray,
        settings: PreviewMeteringSettings,
    ) {
        val focus = settings.point
        val mode = settings.mode
        val focusX = (focus?.first ?: 0.5f) * METERING_SIZE
        val focusY = (1f - (focus?.second ?: 0.5f)) * METERING_SIZE
        val followsEye = settings.followsEye
        val halfFrame = METERING_SIZE / 2.0
        val radialScale = kotlin.math.sqrt(2.0) / METERING_SIZE
        val meteringHistogram = IntArray(256)
        var weightedSumLuminance = 0.0
        var totalWeight = 0.0
        val lumaGrid = IntArray(METERING_SIZE * METERING_SIZE)

        // 根据测光模式设置权重参数
        val (weightCenter, weightEdge, radiusSq) = when (mode) {
            MeteringMode.SPOT -> Triple(100.0, 0.0, (METERING_SIZE * METERING_SIZE) / 64.0)   // 绝对统治权重，半径 METERING_SIZE/8
            MeteringMode.CENTER_WEIGHTED -> Triple(20.0, 1.0, (METERING_SIZE * METERING_SIZE) / 16.0) // 统治级权重，半径 METERING_SIZE/4
            MeteringMode.SYSTEM_DEFAULT -> Triple(1.0, 1.0, 0.0) // 不按对焦点或中心加权
            MeteringMode.AVERAGE -> Triple(1.0, 1.0, 0.0)  // 所有像素等权
            MeteringMode.HIGHLIGHT_PRIORITY -> Triple(2.0, 1.0, (METERING_SIZE * METERING_SIZE) / 8.0) // 大区域，亮部加权在下方处理
        }
        for (y in 0 until METERING_SIZE) {
            for (x in 0 until METERING_SIZE) {
                val idx = (y * METERING_SIZE + x) * 4
                val r = meteringBytes[idx].toInt() and 0xFF
                val g = meteringBytes[idx + 1].toInt() and 0xFF
                val b = meteringBytes[idx + 2].toInt() and 0xFF

                // 计算亮度 (Rec.709)，四舍五入避免 < 1.0 暗像素向下截断堆积到 bin 0
                val luma = (0.2126 * r + 0.7152 * g + 0.0722 * b).roundToInt().coerceIn(0, 255)
                meteringHistogram[luma]++
                lumaGrid[y * METERING_SIZE + x] = luma

                val dx = x + 0.5 - focusX
                val dy = y + 0.5 - focusY
                val spatialWeight = when (mode) {
                    MeteringMode.SYSTEM_DEFAULT -> if (followsEye) {
                        val radius = hypot(dx, dy) * radialScale
                        1.0 - 0.616 * ((radius - 0.1) / 0.45).coerceIn(0.0, 1.0)
                    } else 1.0
                    MeteringMode.AVERAGE -> if (!followsEye || (abs(dx) <= halfFrame && abs(dy) <= halfFrame)) 1.0 else 0.0
                    else -> if (dx * dx + dy * dy < radiusSq) weightCenter else weightEdge
                }
                // 高光优先：用亮度^2 加权，亮部像素对测光影响更大
                val weight = if (mode == MeteringMode.HIGHLIGHT_PRIORITY) {
                    val lumaNorm = luma / 255.0
                    spatialWeight * (0.1 + 0.9 * lumaNorm * lumaNorm)
                } else {
                    spatialWeight
                }

                weightedSumLuminance += luma * weight
                totalWeight += weight
            }
        }

        val displayHistogram = if (histogramBytes === meteringBytes) {
            meteringHistogram
        } else {
            calculateLuminanceHistogram(histogramBytes)
        }
        onHistogramUpdated?.invoke(displayHistogram)
        if (settings != previewMetering) return
        onMeteringUpdated?.invoke(totalWeight, weightedSumLuminance)

        // 高光优先模式：通过寻找最亮区域的“核”来精确定位高光
        if (mode == MeteringMode.HIGHLIGHT_PRIORITY) {
            // 1. 根据直方图计算动态阈值 (Top 2% 像素，且不低于 128)
            var countP98 = 0
            var dynamicThreshold = 128
            for (i in 255 downTo 0) {
                countP98 += meteringHistogram[i]
                if (countP98 >= 20) { // 1024 * 0.02 ≈ 20 pixels
                    dynamicThreshold = i.coerceAtLeast(128)
                    break
                }
            }

            // 2. 寻找最亮“簇”的中心
            // 我们通过在 5x5 窗口内寻找最大亮度总和来定位最亮的块
            // 这能有效解决“两个相距较远的光源导致质心落在中间暗处”的问题
            var maxClusterLuma = -1.0
            var bestX = -1
            var bestY = -1

            val kernelSize = 2 // 半径 2 代表 5x5 窗口

            // 遍历所有可能的中心点
            for (y in kernelSize until METERING_SIZE - kernelSize) {
                for (x in kernelSize until METERING_SIZE - kernelSize) {
                    val centerLuma = lumaGrid[y * METERING_SIZE + x]

                    // 只考虑中心像素达到阈值的候选点，减少计算量并过滤背景
                    if (centerLuma < dynamicThreshold) continue

                    var clusterSum = 0.0
                    for (ky in -kernelSize..kernelSize) {
                        for (kx in -kernelSize..kernelSize) {
                            clusterSum += lumaGrid[(y + ky) * METERING_SIZE + (x + kx)]
                        }
                    }

                    // 也可以加入距离权重，优先选择靠近对焦点或中心的高光
                    val bias: Double = if (focus != null) {
                        val dist = hypot(x.toDouble() - focusX, y.toDouble() - focusY)
                        1.0 / (1.0 + dist * 0.05) // 距离越近权重越高
                    } else 1.0

                    // 引入历史偏置（滞后逻辑）：如果当前点靠近上一帧的高光点，给予额外权重加成
                    val historyBias = if (lastBestX != -1 && lastBestY != -1) {
                        val dx = x.toDouble() - lastBestX
                        val dy = y.toDouble() - lastBestY
                        if (dx * dx + dy * dy < 4.0) 1.2 else 1.0 // 半径 2.0 以内给予 20% 加成
                    } else 1.0

                    val score = clusterSum * bias * historyBias
                    if (score > maxClusterLuma) {
                        maxClusterLuma = score
                        bestX = x
                        bestY = y
                    }
                }
            }

            if (bestX != -1) {
                lastBestX = bestX
                lastBestY = bestY
                // 归一化到 0-1，注意 GL 坐标 Y 轴翻转
                val hx = bestX.toFloat() / METERING_SIZE
                val hy = 1.0f - (bestY.toFloat() / METERING_SIZE)
                onHighlightPointUpdated?.invoke(hx, hy)
            }
        }
    }

    private fun calculateLuminanceHistogram(rgbaBytes: ByteArray): IntArray {
        val histogram = IntArray(256)
        val pixelCount = METERING_SIZE * METERING_SIZE
        for (i in 0 until pixelCount) {
            val idx = i * 4
            val r = rgbaBytes[idx].toInt() and 0xFF
            val g = rgbaBytes[idx + 1].toInt() and 0xFF
            val b = rgbaBytes[idx + 2].toInt() and 0xFF
            val luma = (0.2126 * r + 0.7152 * g + 0.0722 * b).roundToInt().coerceIn(0, 255)
            histogram[luma]++
        }
        return histogram
    }

    /**
     * 获取 SurfaceTexture
     */
    fun getSurfaceTexture(): SurfaceTexture? = surfaceTexture

    /** Called only after GLSurfaceView has joined its GL thread and destroyed its EGL context. */
    fun releaseAfterGlThreadExit() {
        releaseNonGlResources()
        resetGlResourceState()
        adaptivePreview.reset()
        rawPreviewEngine.releaseAfterGlThreadExit()
        PLog.d(TAG, "Released preview consumers after GL thread exit")
    }

    private fun releaseNonGlResources() {
        renderingPaused = true
        setPreviewYuvChannel(null)
        setPreviewRawChannel(null)
        sharedRgbConsumer?.close()
        sharedRgbConsumer = null
        sharedRgbChannel = null
        stabilizationSession?.stop()
        stabilizationSession = null
        stabilizationCoordinator = null
        stabilizationSessionStarted = false
        currentFrameTimestampNs = 0L
        try {
            meteringExecutor.shutdown()
        } catch (e: Exception) {
            PLog.e(TAG, "Error shutting down metering executor", e)
        }
        // 释放 SurfaceTexture
        surfaceTexture?.release()
        surfaceTexture = null
        frameAvailable.set(false)

        // 重置状态
        surfaceReady = false
        yuvEnginePreviewPlan = null
        pendingLutConfig = null
        pendingBaselineLutConfig = null
        currentLutConfig = null
        currentBaselineLutConfig = null
        onEyeFocusInputAvailable = null
        isEyeFocusBusy = false
        resetEyeFocusTiming()
        onRequestRender = null
        onSurfaceTextureAvailable = null
    }

    fun release() {
        releaseNonGlResources()
        adaptivePreview.release()
        rawPreviewDemosaic.release()
        rawPreviewEngine.release()
        rawPreviewStabilization.release()
        previewTiming?.closeGl()
        focusMagnifier.release()
        // 删除纹理
        if (cameraTextureId != 0) {
            GlUtils.deleteTexture(cameraTextureId)
            cameraTextureId = 0
        }
        if (lutTextureId != 0) {
            GlUtils.deleteTexture(lutTextureId)
            lutTextureId = 0
        }
        if (baselineLutTextureId != 0) {
            GlUtils.deleteTexture(baselineLutTextureId)
            baselineLutTextureId = 0
        }
        if (curveTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(curveTextureId), 0)
            curveTextureId = 0
        }
        if (baselineCurveTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(baselineCurveTextureId), 0)
            baselineCurveTextureId = 0
        }

        // 释放清晰度实时预览资源
        GlUtils.deleteProgram(clarityDownsampleProgram)
        GlUtils.deleteProgram(clarityCompositeProgram)
        clarityDownsampleProgram = 0
        clarityCompositeProgram = 0
        releaseClarityPreviewFramebuffers()
        previewLiteEffects.release()
        toneBase.release()
        filmGrainGl.release()
        highlightDiffusionGl.release()
        releaseFilmGrainSourceFramebuffer()

        // 释放 HDF 实时预览资源
        if (hdfExtractBlurHProgram != 0) GLES30.glDeleteProgram(hdfExtractBlurHProgram)
        if (hdfBlurVProgram != 0) GLES30.glDeleteProgram(hdfBlurVProgram)
        if (hdfCompositeProgram != 0) GLES30.glDeleteProgram(hdfCompositeProgram)
        if (softLightBlurHProgram != 0) GLES30.glDeleteProgram(softLightBlurHProgram)
        hdfExtractBlurHProgram = 0; hdfBlurVProgram = 0; hdfCompositeProgram = 0; softLightBlurHProgram = 0
        for (i in 0..1) {
            if (hdfTexId[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(hdfTexId[i]), 0)
            if (hdfFboId[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(hdfFboId[i]), 0)
            if (softLightTexId[i] != 0) GLES30.glDeleteTextures(1, intArrayOf(softLightTexId[i]), 0)
            if (softLightFboId[i] != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(softLightFboId[i]), 0)
        }
        hdfTexId = IntArray(2); hdfFboId = IntArray(2)
        softLightTexId = IntArray(2); softLightFboId = IntArray(2)
        hdfWidth = 0; hdfHeight = 0
        softLightWidth = 0; softLightHeight = 0
        if (postProcessScratchFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(postProcessScratchFboId), 0)
            postProcessScratchFboId = 0
        }
        if (postProcessScratchTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(postProcessScratchTextureId), 0)
            postProcessScratchTextureId = 0
        }
        postProcessScratchWidth = 0
        postProcessScratchHeight = 0
        // 删除缓冲
        if (vertexBufferId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(vertexBufferId), 0)
            vertexBufferId = 0
        }
        if (texCoordBufferId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(texCoordBufferId), 0)
            texCoordBufferId = 0
        }
        if (indexBufferId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(indexBufferId), 0)
            indexBufferId = 0
        }
        if (pboId != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(pboId), 0)
            pboId = 0
        }
        eyeFocusReadback.release()
        releasePixelPackPbos(meteringPboIds, meteringPboFences)
        if (histogramPboIds.any { it != 0 }) {
            GLES30.glDeleteBuffers(histogramPboIds.size, histogramPboIds, 0)
        }
        histogramPboIds.fill(0)
        meteringPboHasSeparateHistogram.fill(false)

        if (meteringFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(meteringFboId), 0)
            meteringFboId = 0
        }
        if (meteringTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(meteringTextureId), 0)
            meteringTextureId = 0
        }
        if (captureFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(captureFboId), 0)
            captureFboId = 0
        }
        if (captureTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(captureTextureId), 0)
            captureTextureId = 0
        }
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            fboId = 0
        }
        if (fboTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(fboTextureId), 0)
            fboTextureId = 0
        }
        if (stackFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(stackFboId), 0)
            stackFboId = 0
        }
        if (stackTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(stackTextureId), 0)
            stackTextureId = 0
        }
        retireLivePhotoSlots(forceEnqueueAll = true)
        drainRetiredLivePhotoSlots(forceDeleteInUse = true)
        lastLivePhotoFrameTimestampNs = 0L
        lastLivePhotoRecorderRef = null
        basicToneTextures.release()
        mgcEisRenderer.release()
        previewYuvRenderer.release()
        sharedRgbPreviewRenderer.release()
        // 删除程序
        colorProgramCache.release()
        yuvEnginePreview.release()
        GlUtils.deleteProgram(passthroughProgramId)
        passthroughProgramId = 0
        GlUtils.deleteProgram(copyProgramId)
        copyProgramId = 0


    }

    /**
     * 获取当前色彩配方参数对象
     */
    private fun getCurrentRecipeParams(): com.hinnka.mycamera.model.ColorRecipeParams {
        return com.hinnka.mycamera.model.ColorRecipeParams(
            lutIntensity = lutIntensity,
            exposure = exposure,
            contrast = contrast,
            saturation = saturation,
            temperature = temperature,
            tint = tint,
            color = vibrance,
            highlights = highlights,
            shadows = shadows,
            tonality = tonality,
            fade = fade,
            filmGrain = filmGrain,
            vignette = vignette,
            flash = flash,
            bleachBypass = bleachBypass,
            clarity = clarity,
            sharpness = sharpness,
            bloom = bloom,
            softLight = softLight,
            chromaticAberration = chromaticAberration,
            halation = halation,
            redHalation = redHalation,
            noise = noise,
            lowRes = lowRes,
            skinHue = lchHueAdjustments[0],
            skinChroma = lchChromaAdjustments[0],
            skinLightness = lchLightnessAdjustments[0],
            redHue = lchHueAdjustments[1],
            redChroma = lchChromaAdjustments[1],
            redLightness = lchLightnessAdjustments[1],
            orangeHue = lchHueAdjustments[2],
            orangeChroma = lchChromaAdjustments[2],
            orangeLightness = lchLightnessAdjustments[2],
            yellowHue = lchHueAdjustments[3],
            yellowChroma = lchChromaAdjustments[3],
            yellowLightness = lchLightnessAdjustments[3],
            greenHue = lchHueAdjustments[4],
            greenChroma = lchChromaAdjustments[4],
            greenLightness = lchLightnessAdjustments[4],
            cyanHue = lchHueAdjustments[5],
            cyanChroma = lchChromaAdjustments[5],
            cyanLightness = lchLightnessAdjustments[5],
            blueHue = lchHueAdjustments[6],
            blueChroma = lchChromaAdjustments[6],
            blueLightness = lchLightnessAdjustments[6],
            purpleHue = lchHueAdjustments[7],
            purpleChroma = lchChromaAdjustments[7],
            purpleLightness = lchLightnessAdjustments[7],
            magentaHue = lchHueAdjustments[8],
            magentaChroma = lchChromaAdjustments[8],
            magentaLightness = lchLightnessAdjustments[8],
            masterCurvePoints = masterCurvePoints,
            redCurvePoints = redCurvePoints,
            greenCurvePoints = greenCurvePoints,
            blueCurvePoints = blueCurvePoints,
            primaryRedHue = primaryRedHue,
            primaryRedSaturation = primaryRedSaturation,
            primaryRedLightness = primaryRedLightness,
            primaryGreenHue = primaryGreenHue,
            primaryGreenSaturation = primaryGreenSaturation,
            primaryGreenLightness = primaryGreenLightness,
            primaryBlueHue = primaryBlueHue,
            primaryBlueSaturation = primaryBlueSaturation,
            primaryBlueLightness = primaryBlueLightness,
            gradingShadowHue = gradingShadowHue,
            gradingShadowAmount = gradingShadowAmount,
            gradingShadowLuminance = gradingShadowLuminance,
            gradingMidtoneHue = gradingMidtoneHue,
            gradingMidtoneAmount = gradingMidtoneAmount,
            gradingMidtoneLuminance = gradingMidtoneLuminance,
            gradingHighlightHue = gradingHighlightHue,
            gradingHighlightAmount = gradingHighlightAmount,
            gradingHighlightLuminance = gradingHighlightLuminance,
            gradingBalance = gradingBalance,
            gradingBlending = gradingBlending,
        )
    }

    fun setLchAdjustments(hue: FloatArray, chroma: FloatArray, lightness: FloatArray) {
        for (i in 0 until LCH_COLOR_BAND_COUNT) {
            lchHueAdjustments[i] = hue.getOrElse(i) { 0f }
            lchChromaAdjustments[i] = chroma.getOrElse(i) { 0f }
            lchLightnessAdjustments[i] = lightness.getOrElse(i) { 0f }
        }
    }

    /**
     * 从 ColorRecipeParams 统一设置所有渲染参数
     */
    private fun setRecipeParams(params: ColorRecipeParams) {
        lutIntensity = params.lutIntensity
        exposure = params.exposure
        contrast = params.contrast
        saturation = params.saturation
        temperature = params.temperature
        tint = params.tint
        fade = params.fade
        vibrance = params.color
        highlights = params.highlights
        shadows = params.shadows
        tonality = params.tonality
        filmGrain = params.filmGrain
        vignette = params.vignette
        flash = params.flash
        bleachBypass = params.bleachBypass
        clarity = params.clarity
        sharpness = params.sharpness
        bloom = params.bloom
        softLight = params.softLight
        chromaticAberration = params.chromaticAberration
        halation = 0f
        redHalation = params.redHalation
        noise = params.noise
        lowRes = params.lowRes
        primaryRedHue = params.primaryRedHue
        primaryRedSaturation = params.primaryRedSaturation
        primaryRedLightness = params.primaryRedLightness
        primaryGreenHue = params.primaryGreenHue
        primaryGreenSaturation = params.primaryGreenSaturation
        primaryGreenLightness = params.primaryGreenLightness
        primaryBlueHue = params.primaryBlueHue
        primaryBlueSaturation = params.primaryBlueSaturation
        primaryBlueLightness = params.primaryBlueLightness
        gradingShadowHue = params.gradingShadowHue
        gradingShadowAmount = params.gradingShadowAmount
        gradingShadowLuminance = params.gradingShadowLuminance
        gradingMidtoneHue = params.gradingMidtoneHue
        gradingMidtoneAmount = params.gradingMidtoneAmount
        gradingMidtoneLuminance = params.gradingMidtoneLuminance
        gradingHighlightHue = params.gradingHighlightHue
        gradingHighlightAmount = params.gradingHighlightAmount
        gradingHighlightLuminance = params.gradingHighlightLuminance
        gradingBalance = params.gradingBalance
        gradingBlending = params.gradingBlending
        val lch = ColorRecipeGl.lchAdjustments(params)
        setLchAdjustments(lch.hue, lch.chroma, lch.lightness)
        // 更新曲线纹理
        val masterPts = params.masterCurvePoints
        val redPts = params.redCurvePoints
        val greenPts = params.greenCurvePoints
        val bluePts = params.blueCurvePoints
        masterCurvePoints = masterPts
        redCurvePoints = redPts
        greenCurvePoints = greenPts
        blueCurvePoints = bluePts
        curveEnabled = !CurveUtils.isIdentity(masterPts, redPts, greenPts, bluePts)
        queueCreativeCurveTexture()
    }

    private fun updateBaselineRecipeParams(params: ColorRecipeParams) {
        baselineRecipeParams = params
        baselineColorRecipeEnabled = !params.isDefault()
        baselineCurveEnabled = !CurveUtils.isIdentity(
            params.masterCurvePoints, params.redCurvePoints, params.greenCurvePoints, params.blueCurvePoints,
        )
        queueBaselineCurveTexture()
    }

    private fun needsCreativeCurveTexture() = curveEnabled && curveTextureId == 0 && pendingCurveBuffer == null

    private fun needsBaselineCurveTexture() =
        baselineCurveEnabled && baselineCurveTextureId == 0 && baselinePendingCurveBuffer == null

    private fun queueCreativeCurveTexture() {
        pendingCurveBuffer = if (curveEnabled) {
            CurveUtils.buildCurveTextureBuffer(masterCurvePoints, redCurvePoints, greenCurvePoints, blueCurvePoints)
        } else {
            null
        }
    }

    private fun queueBaselineCurveTexture() {
        val params = baselineRecipeParams
        baselinePendingCurveBuffer = if (baselineCurveEnabled) {
            CurveUtils.buildCurveTextureBuffer(
                params.masterCurvePoints, params.redCurvePoints, params.greenCurvePoints, params.blueCurvePoints,
            )
        } else {
            null
        }
    }

    private fun ColorRecipeParams.snapshotCurves(): ColorRecipeParams {
        if (masterCurvePoints == null && redCurvePoints == null && greenCurvePoints == null && blueCurvePoints == null) {
            return this
        }
        return copy(
            masterCurvePoints = masterCurvePoints?.copyOf(),
            redCurvePoints = redCurvePoints?.copyOf(),
            greenCurvePoints = greenCurvePoints?.copyOf(),
            blueCurvePoints = blueCurvePoints?.copyOf(),
        )
    }

    private fun ensureHdfBlurPrograms(): Boolean {
        if (hdfExtractBlurHProgram == 0) {
            hdfExtractBlurHProgram = createPostProcessProgram(
                Shaders.HDF_PREVIEW_EXTRACT_BLUR_H,
                "HDF extract/blur",
            )
        }
        if (hdfBlurVProgram == 0) {
            hdfBlurVProgram = createPostProcessProgram(
                Shaders.HDF_PREVIEW_BLUR_V,
                "HDF vertical blur",
            )
        }
        return hdfExtractBlurHProgram != 0 && hdfBlurVProgram != 0
    }

    private fun ensureSoftLightPrograms(): Boolean {
        if (softLightBlurHProgram == 0) {
            softLightBlurHProgram = createPostProcessProgram(
                Shaders.SOFT_LIGHT_PREVIEW_BLUR_H,
                "soft light blur",
            )
        }
        if (hdfBlurVProgram == 0) {
            hdfBlurVProgram = createPostProcessProgram(
                Shaders.HDF_PREVIEW_BLUR_V,
                "HDF vertical blur",
            )
        }
        return softLightBlurHProgram != 0 && hdfBlurVProgram != 0
    }

    private fun ensurePostProcessCompositeProgram(): Boolean {
        if (hdfCompositeProgram == 0) {
            hdfCompositeProgram = createPostProcessProgram(
                Shaders.HDF_PREVIEW_COMPOSITE,
                "post-process composite",
            )
        }
        return hdfCompositeProgram != 0
    }

    private fun ensureFocusPeakingProgram(): Boolean {
        if (focusPeakingProgramId != 0) return true

        val vs = GlUtils.compileShader(GLES30.GL_VERTEX_SHADER, Shaders.SIMPLE_VERTEX_SHADER)
        val peakFrag = GlUtils.compileShader(GLES30.GL_FRAGMENT_SHADER, Shaders.FRAGMENT_SHADER_FOCUS_PEAKING)
        focusPeakingProgramId = GlUtils.linkProgram(vs, peakFrag)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(peakFrag)
        if (focusPeakingProgramId != 0) {
            uPeakInputTexLoc = GLES30.glGetUniformLocation(focusPeakingProgramId, "uInputTexture")
            uPeakTexelSizeLoc = GLES30.glGetUniformLocation(focusPeakingProgramId, "uTexelSize")
            uPeakColorLoc = GLES30.glGetUniformLocation(focusPeakingProgramId, "uPeakColor")
            aPeakPositionLoc = GLES30.glGetAttribLocation(focusPeakingProgramId, "aPosition")
            aPeakTexCoordLoc = GLES30.glGetAttribLocation(focusPeakingProgramId, "aTexCoord")
        }
        return focusPeakingProgramId != 0
    }

    private fun renderFocusPeaking(inputTextureId: Int, width: Int, height: Int): Int {
        if (!ensureFocusPeakingProgram()) return inputTextureId

        ensureFocusPeakingFbo(width, height)
        if (focusPeakingFboId == 0) return inputTextureId

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, focusPeakingFboId)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        GLES30.glUseProgram(focusPeakingProgramId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTextureId)
        GLES30.glUniform1i(uPeakInputTexLoc, 0)

        GLES30.glUniform2f(uPeakTexelSizeLoc, 1.0f / width, 1.0f / height)
        GLES30.glUniform3f(uPeakColorLoc, 1.0f, 0.1f, 0.1f)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vertexBufferId)
        GLES30.glEnableVertexAttribArray(aPeakPositionLoc)
        GLES30.glVertexAttribPointer(aPeakPositionLoc, POSITION_COMPONENT_COUNT, GLES30.GL_FLOAT, false, 0, 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, texCoordBufferId)
        GLES30.glEnableVertexAttribArray(aPeakTexCoordLoc)
        GLES30.glVertexAttribPointer(aPeakTexCoordLoc, TEXTURE_COORD_COMPONENT_COUNT, GLES30.GL_FLOAT, false, 0, 0)

        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBufferId)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, 6, GLES30.GL_UNSIGNED_SHORT, 0)

        GLES30.glDisableVertexAttribArray(aPeakPositionLoc)
        GLES30.glDisableVertexAttribArray(aPeakTexCoordLoc)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        return focusPeakingTextureId
    }

    private fun ensureFocusPeakingFbo(width: Int, height: Int) {
        if (focusPeakingFboWidth == width && focusPeakingFboHeight == height && focusPeakingFboId != 0) return

        if (focusPeakingFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(focusPeakingFboId), 0)
        }
        if (focusPeakingTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(focusPeakingTextureId), 0)
        }

        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        focusPeakingFboId = ids[0]

        GLES30.glGenTextures(1, ids, 0)
        focusPeakingTextureId = ids[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, focusPeakingTextureId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height,
            0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, focusPeakingFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, focusPeakingTextureId, 0
        )

        focusPeakingFboWidth = width
        focusPeakingFboHeight = height
    }
}
