package com.hinnka.mycamera.camera

import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.video.VideoInputMode
import com.hinnka.mycamera.video.VideoPipelineDebugStats
import com.hinnka.mycamera.video.VideoPipelineSettings
import com.hinnka.mycamera.lut.SharedEisRgbFrameChannel
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ColorSpace
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Surface
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.hinnka.mycamera.data.RawTuningConfiguration
import com.hinnka.mycamera.data.RawTuningOverride
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import com.hinnka.mycamera.raw.MonochromeToneStyle
import com.hinnka.mycamera.raw.RawEnginePreviewSource
import com.hinnka.mycamera.raw.RawCameraCalibration
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawProcessingMode
import com.hinnka.mycamera.raw.RawColorCalibrationMode
import com.hinnka.mycamera.raw.RawColorCalibrationPolicy
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import com.hinnka.mycamera.livephoto.LivePhotoRecorder
import com.hinnka.mycamera.lut.LutConfig
import com.hinnka.mycamera.lut.VideoColorEffectLayer
import com.hinnka.mycamera.model.SafeImage
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.stabilization.ExternalLensStabilizationConfig
import com.hinnka.mycamera.stabilization.RealtimeStabilizationCoordinator
import com.hinnka.mycamera.stabilization.StabilizationImageReader
import com.hinnka.mycamera.stabilization.normalizeStabilizationLookahead
import com.hinnka.mycamera.stabilization.normalizeStabilizationStrength
import com.hinnka.mycamera.utils.DeviceUtil
import com.hinnka.mycamera.utils.OrientationObserver
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VideoAspectRatio
import com.hinnka.mycamera.video.VIDEO_AUDIO_INPUT_AUTO
import com.hinnka.mycamera.video.VideoBitratePreset
import com.hinnka.mycamera.video.VideoCapabilitiesResolver
import com.hinnka.mycamera.video.VideoFpsPreset
import com.hinnka.mycamera.video.VideoFrameSnapshot
import com.hinnka.mycamera.video.VideoEncoderColorRequest
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.video.VideoLogLutMode
import com.hinnka.mycamera.video.VideoRecorder
import com.hinnka.mycamera.video.VideoRecordingPath
import com.hinnka.mycamera.video.VideoResolutionPreset
import com.hinnka.mycamera.video.VideoRecordingState
import com.hinnka.mycamera.video.VideoStabilizationMode
import com.hinnka.mycamera.video.resolveSurfaceTextureVideoOrientationDegrees
import java.util.ArrayDeque
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

sealed interface EnhancedStabilizationFallback {
    data class Video(val mode: VideoStabilizationMode) : EnhancedStabilizationFallback
    data object PhotoPreview : EnhancedStabilizationFallback
}

/**
 * Camera2 相机控制器
 *
 * 使用原生 Camera2 API 直接控制相机，支持：
 * - 绑定隐藏的物理摄像头（通过探测发现的 Camera ID）
 * - 手动曝光控制（ISO、快门速度）
 * - 变焦控制
 */
class Camera2Controller(private val context: Context) {

    companion object {
        private const val TAG = "Camera2Controller"

        // 自定义错误代码
        const val ERROR_CAMERA_DISCONNECTED = 1000
        const val ERROR_CAMERA_OPEN_FAILED = 1001
        const val ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE = 1002
        const val ERROR_CAMERA_SESSION_CONFIG_FAILED = 1003

        private const val CAPTURE_READER_MAX_IMAGES = 50
        private const val ULTRA_HIGH_RESOLUTION_PREVIEW_MAX_IMAGES = 6
        private const val CAPTURE_IMAGE_DELIVERY_TIMEOUT_MS = 10_000L
        private const val BURST_CAPTURE_BATCH_SIZE = 8
        private const val REAR_PORTRAIT_FOCAL_LENGTH_MM = 50f
        private const val FRONT_PORTRAIT_FOCAL_LENGTH_MM = 25f

        // 拍照状态机常量
        private const val PRECAPTURE_TIMEOUT_MS = 3_000L
        private const val PRECAPTURE_MAX_WAIT_FRAMES = 60L
        private const val MULTI_FRAME_TORCH_WARMUP_TIMEOUT_MS = 2_000L
        private const val SCREEN_FLASH_UI_APPLY_TIMEOUT_MS = 1_000L
        private const val SCREEN_FLASH_AE_MODE_TIMEOUT_MS = 1_500L
        private const val SCREEN_FLASH_CONVERGENCE_TIMEOUT_MS = 3_000L
        private const val EIS_PLUS_INPUT_WATCHDOG_MS = 2_000L
        private const val OPTICAL_FRAME_HISTORY = 128
        private const val OPPO_SUPER_STABILIZATION_REAR_SESSION_MODE = 0x8028
        private const val OPPO_SUPER_STABILIZATION_FRONT_SESSION_MODE = 0x802B

        // 场景变化检测阈值
        private const val SCENE_CHANGE_EXPOSURE_RATIO = 1.5   // 曝光乘积变化判定为场景变化
        private const val SCENE_CHANGE_FOCUS_DISTANCE_DELTA = 0.2f // 焦距跳变阈值（diopters），对焦锁定后逐帧跟踪
        private const val FOCUS_LOCK_SETTLE_FRAMES = 5        // 对焦锁定后等待镜头稳定的帧数
        private const val SCENE_CHANGE_CONFIRM_FRAMES = 3     // 连续 N 帧检测到变化才确认
        private const val EYE_TARGET_RECENT_MS = 1_500L
        private const val EYE_METERING_MOVE_THRESHOLD = 0.035f
        private const val AF_REGION_WIDTH_FRACTION = 0.10f
        private const val AF_REGION_HEIGHT_FRACTION = 0.10f
        private const val SPOT_AE_REGION_FRACTION = 0.06f
        private const val CENTER_WEIGHTED_AE_REGION_FRACTION = 0.40f
        private const val HIGHLIGHT_AE_REGION_FRACTION = 0.16f
        private const val DEFAULT_HYPERFOCAL_FOCAL_LENGTH_MM = 4.0f
        private const val DEFAULT_HYPERFOCAL_APERTURE = 1.8f
        private const val HYPERFOCAL_COC_DIAGONAL_DIVISOR = 1500.0
        private const val NO_IMAGE_READER_FORMAT = -1
        private const val RAW_PREVIEW_RESULT_HISTORY = 32
        private const val RAW_PREVIEW_FAILURE_HISTORY = 128
        private const val MAX_PENDING_RAW_PREVIEW_IMAGES = 2
        private const val RAW_ZSL_FALLBACK_FRAME_DURATION_NS = 1_000_000_000L / 30
        private const val RAW_ZSL_MAX_HISTORY_NS = 1_000_000_000L
        private const val RAW_BRACKET_SCENE_SAMPLE_INTERVAL_NS = 120_000_000L
        private const val MIN_EFFECTIVE_SHORT_REDUCTION_FACTOR = 1.35
        private const val RAW_PREVIEW_FIRST_IMAGE_TIMEOUT_MS = 3_000L
        private const val RAW_PREVIEW_FIRST_RENDER_TIMEOUT_MS = 15_000L
        private const val RAW_PREVIEW_STALL_TIMEOUT_MS = 3_000L
        private const val RAW_PREVIEW_WATCHDOG_INTERVAL_MS = 500L
        private const val RAW_PREVIEW_FALLBACK_RETRY_MS = 250L
        private const val AUTO_RAW_PREVIEW_GPU_BUDGET_NS = 1_000_000_000L / 60
        private const val RAW_CAPTURE_OUTPUT_RETRY_MS = 250L
        private val FORCED_VENDOR_SESSION_PARAMETER_KEYS = setOf(
            VendorCaptureKey.VIVO_FORCE_SENSOR_MODE
        )
    }

    private data class PhysicalOutputFailureKey(
        val openCameraId: String,
        val physicalCameraId: String,
        val captureMode: CaptureMode,
        val readerFormat: Int
    )

    private enum class SessionOperatingModeSource {
        REGULAR,
        CUSTOM,
        OPPO_SUPER_STABILIZATION,
        ULTRA_HIGH_RESOLUTION,
    }

    private data class ResolvedSessionOperatingMode(
        val mode: Int,
        val source: SessionOperatingModeSource,
    )

    private data class CameraOpenRequest(
        val surfaceTexture: SurfaceTexture,
        val preserveVideoRecording: Boolean,
        val autoYuvLensId: String? = null,
    )

    private enum class CameraDeviceLifecycle {
        CLOSED,
        OPENING,
        OPEN,
        CLOSING,
    }

    private data class HyperfocalFocusResult(
        val cameraId: String,
        val focalLengthMm: Float,
        val aperture: Float,
        val circleOfConfusionMm: Float,
        val distanceMeters: Float,
        val focusDistanceDiopters: Float
    )

    private data class AutoWhiteBalanceReference(
        val kelvin: Int,
        val correction: ManualWhiteBalanceMatrix,
    )

    private data class InitialSessionParametersResult(
        val applied: Boolean,
        val usedVendorParameters: Boolean
    )

    private enum class StillFlashPhase {
        APPLYING_SESSION,
        WAITING_AF_CONVERGENCE,
        WAITING_AE_AF,
    }

    private data class StillFlashRequestTag(
        val generation: Long,
        val phase: StillFlashPhase,
        val isTrigger: Boolean,
    )

    private data class StillFlashPrecapture(
        val generation: Long,
        val afMode: Int,
        val triggerAf: Boolean,
        var phase: StillFlashPhase = StillFlashPhase.APPLYING_SESSION,
        var triggerFrameNumber: Long? = null,
        var triggerSequenceId: Int? = null,
        var repeatingSequenceId: Int? = null,
        var firstResultFrameNumber: Long? = null,
        var lastResult: TotalCaptureResult? = null,
        var aeReady: Boolean = false,
        var afReady: Boolean = false,
    )

    private data class MultiFrameTorchWarmupRequestTag(
        val generation: Long,
        val isAePrecaptureTrigger: Boolean = false,
    )

    private enum class ScreenFlashPhase {
        WAITING_UI_APPLIED,
        APPLYING_EXTERNAL_FLASH_AE_MODE,
        WAITING_PRECAPTURE_CONVERGENCE,
    }

    private data class ScreenFlashRequestTag(
        val generation: Long,
        val phase: ScreenFlashPhase,
        val isTrigger: Boolean,
    )

    private data class ScreenFlashPrecapture(
        val generation: Long,
        val state: CameraState,
        val usesAutoExposure: Boolean,
        val useExternalFlashAeMode: Boolean,
        val triggerAePrecapture: Boolean,
        val onReady: (TotalCaptureResult?) -> Unit,
        var phase: ScreenFlashPhase = ScreenFlashPhase.WAITING_UI_APPLIED,
        var triggerCompleted: Boolean = false,
        var triggerFrameNumber: Long? = null,
        var triggerSequenceId: Int? = null,
        var repeatingSequenceId: Int? = null,
        var firstResultFrameNumber: Long? = null,
        var lastResult: TotalCaptureResult? = null,
    )

    private val cameraManager: CameraManager by lazy {
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    }

    private val cameraDiscovery = CameraDiscovery(context)

    // --- 拍照状态机相关 ---

    // 缓存拍照所需的设备和 Reader，供状态机回调使用
    private var pendingCaptureDevice: CameraDevice? = null
    private var pendingCaptureReader: ImageReader? = null
    private var pendingCaptureBaseExposureResult: CaptureResult? = null
    private var precaptureGeneration = 0L
    private var stillFlashPrecapture: StillFlashPrecapture? = null
    private var stillFlashCaptureState: CameraState? = null
    // Keep the capture-owned AF mode until the still request finishes and AF is cancelled.
    private var stillFlashAfMode: Int? = null
    private var stillFlashFocusDistance: Float? = null
    private var precaptureTimeoutRunnable: Runnable? = null
    private var multiFrameTorchWarmupGeneration = 0L
    private var activeMultiFrameTorchWarmupGeneration = 0L
    private var multiFrameTorchWarmupTimeoutRunnable: Runnable? = null
    private var lastMultiFrameTorchWarmupResult: TotalCaptureResult? = null
    private var pendingMultiFrameTorchWarmupAction: ((TotalCaptureResult?) -> Unit)? = null
    private var multiFrameTorchWarmupNeedsAePrecapture = false
    private var multiFrameTorchWarmupPrecaptureSubmitted = false
    private var multiFrameTorchWarmupTriggerResultSeen = false
    private var isMultiFrameTorchCaptureActive = false
    private var isContinuousBurstTorchActive = false
    private var screenFlashGeneration = 0L
    private var screenFlashPrecapture: ScreenFlashPrecapture? = null
    private var screenFlashCaptureState: CameraState? = null
    private var isScreenFlashCaptureActive = false
    private var screenFlashUsedAePrecapture = false
    private var screenFlashTimeoutRunnable: Runnable? = null
    private var previewModifiedForCapture = false
    @Volatile
    private var isCaptureFocusFrozen = false
    // ---------------------

    private var cameraDevice: CameraDevice? = null
    private var cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSED
    private var pendingCameraOpenRequest: CameraOpenRequest? = null
    @Volatile
    private var releaseCloseLatch: java.util.concurrent.CountDownLatch? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var previewRawMeteringRequest: RawMeteringRequest? = null

    private data class PreviewEyeMeteringRequest(
        val builder: CaptureRequest.Builder,
        val scalerCrop: Rect?,
        val zoomRatio: Float?,
        val viewPoint: Pair<Float, Float>,
        val viewAspectRatio: Float,
        val mapping: PreviewMeteringMapping,
    )

    private var previewEyeMeteringRequest: PreviewEyeMeteringRequest? = null
    private var previewSessionGeneration: Long = 0L
    // Camera-thread state: only this configured input and its request epoch may feed EIS.
    private var activeStabilizationInput: StabilizationImageReader? = null
    private var stabilizationInputFirstTimestampNs: Long = 0L
    private val previewUpdateScheduled = AtomicBoolean(false)
    private var pendingVendorSessionParameterRestart = false
    private var oppoSuperStabilizationEnabled = false
    private var activeSessionOperatingMode = SessionConfiguration.SESSION_REGULAR

    private var previewSurface: Surface? = null
    private var previewSurfaceTexture: SurfaceTexture? = null
    /** YUV input for standard photo and video sessions that require it. */
    private var previewYuvReader: StabilizationImageReader? = null
    private var videoPreviewSurfaceSize: Size? = null
    val previewYuvChannel = PreviewYuvFrameChannel()
    private var imageReader: ImageReader? = null
    val previewRawChannel = PreviewRawFrameChannel()
    private var rawPreviewReader: ImageReader? = null
    private var rawPreviewLensId: String? = null
    @Volatile
    private var rawPreviewLevelOverrides: Map<String, RawPreviewLevelOverrides> = emptyMap()
    @Volatile
    private var requestedRawPreviewStream = RawPreviewStream.deviceDefault
    private var sessionRawPreviewStream = requestedRawPreviewStream
    private var autoYuvRecoveryLensId: String? = null
    private class AutoYuvPreviewCutover {
        var rawTimestampCutoffNs: Long? = null
    }
    private var autoYuvPreviewCutover: AutoYuvPreviewCutover? = null
    private val applyRawPreviewStream = Runnable { reconfigureRawPreviewStreamIfNeeded() }
    @Volatile
    private var rawPreviewLensShadingCorrectionEnabled = true
    private var ultraHighResolutionPreviewReader: ImageReader? = null
    private var ultraHighResolutionCompanionReader: ImageReader? = null
    private data class UltraHighResolutionAttempt(
        val cameraId: String,
        val profile: UltraHighResolutionProfile,
        val variant: UltraHighResolutionVariant,
    )
    private var ultraHighResolutionAttempt: UltraHighResolutionAttempt? = null
    private val failedUltraHighResolutionVariants = mutableMapOf<String, MutableSet<UltraHighResolutionVariant>>()
    private val acquiredUltraHighResolutionStills = AtomicInteger()
    private var rawPreviewBlackBorderCrop: RawBlackBorderCrop? = null

    // These maps and both callbacks run on the camera handler. A shared RAW
    // reader can receive either a viewfinder frame or a shutter frame.
    private data class RawPreviewResult(
        val result: CaptureResult,
        val totalResult: TotalCaptureResult,
        val characteristics: CameraCharacteristics,
        val cameraId: String,
        val cfaPatternOverride: Int?,
        val levelOverrides: RawPreviewLevelOverrides?,
        val timestamps: List<Long>,
        val exposureCompensationEv: Float,
    )

    private enum class RawPreviewFailure {
        RESULT,
        BUFFER,
    }

    private val rawPreviewStartedTimestamps = LinkedHashMap<Long, Long>()
    private val pendingRawPreviewResults = LinkedHashMap<Long, RawPreviewResult>()
    private val pendingRawPreviewImages = TreeMap<Long, SafeImage>()
    private val pendingRawPreviewFailures = LinkedHashMap<Long, RawPreviewFailure>()
    private var lastPublishedRawPreviewTimestampNs = 0L
    private var lastPublishedRawPreviewFrameNumber = -1L
    private var lastPublishedRawPreviewAtMs = -1L
    private var rawPreviewWatchdog: Runnable? = null
    private var pendingRawPreviewFallback: Runnable? = null
    private val rawZslCache = RawZslFrameCache()
    private var latestRawBracketSceneStats: BracketSceneStats? = null
    private var lastRawBracketSceneSampleElapsedNs = 0L
    @Volatile
    private var latestHistogramBracketSceneStats: BracketSceneStats? = null
    private var rawZslRepeatingRequest: CaptureRequest? = null
    private var rawZslCameraId: String? = null
    private var rawZslExpiryScheduled = false
    private val rawZslExpiry = Runnable {
        rawZslExpiryScheduled = false
        rawZslCache.expire(SystemClock.elapsedRealtimeNanos())
        scheduleRawZslExpiry()
    }

    private fun noteRawPreviewStarted(frameNumber: Long, timestamp: Long) {
        rawPreviewStartedTimestamps[frameNumber] = timestamp
        while (rawPreviewStartedTimestamps.size > RAW_PREVIEW_RESULT_HISTORY) {
            rawPreviewStartedTimestamps.remove(rawPreviewStartedTimestamps.keys.first())
        }
        pendingImages.remove(timestamp)?.let(::bufferRawPreviewImage)
    }

    private fun matchRawPreviewResult(result: TotalCaptureResult) {
        val startedTimestamp = rawPreviewStartedTimestamps.remove(result.frameNumber)
        val activePhysicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val physicalId = activeOutputPhysicalCameraId ?: activePhysicalId
        val physicalResult = physicalId?.let { result.physicalCameraResults[it] }
        val frameResult = physicalResult ?: result

        val timestamps = listOfNotNull(
            frameResult.get(CaptureResult.SENSOR_TIMESTAMP),
            result.get(CaptureResult.SENSOR_TIMESTAMP),
            startedTimestamp,
        ).filter { it > 0L }.distinct()
        if (timestamps.isEmpty()) return
        val cameraId = physicalId ?: getActiveOpenCameraId()
        if (result.request === rawZslRepeatingRequest && rawZslCameraId != cameraId) {
            clearRawZslFrames()
            rawZslCameraId = cameraId
        }
        val characteristics = physicalId?.let { getCameraCharacteristicsOrNull(it, "RAW preview") }
            ?: getActiveOpenCameraCharacteristics() ?: return
        val state = _state.value
        if (!supportsRawPreviewCfa(characteristics, state)) {
            for (timestamp in timestamps) {
                pendingRawPreviewImages.remove(timestamp)?.close()
                pendingImages.remove(timestamp)?.close()
            }
            fallbackFromRawPreview("unsupported CFA on camera $cameraId") {
                !supportsRawPreviewCfa(characteristics, _state.value)
            }
            return
        }
        val aeMode = frameResult.get(CaptureResult.CONTROL_AE_MODE) ?: result.request.get(CaptureRequest.CONTROL_AE_MODE)
        val compensationSteps = if (aeMode != null && aeMode != CaptureRequest.CONTROL_AE_MODE_OFF) {
            result.request.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)
                ?: result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: 0
        } else null
        val frame = RawPreviewResult(
            result = frameResult,
            totalResult = result,
            characteristics = characteristics,
            cameraId = cameraId,
            cfaPatternOverride = rawPreviewCfaOverride(state),
            levelOverrides = rawPreviewLensId?.let { rawPreviewLevelOverrides[it] },
            timestamps = timestamps,
            exposureCompensationEv = (compensationSteps ?: 0) * state.getExposureCompensationStep(),
        )
        for (candidate in timestamps) {
            val image = pendingRawPreviewImages.remove(candidate) ?: pendingImages.remove(candidate) ?: continue
            publishRawPreviewImage(image, frame)
            return
        }
        for (candidate in timestamps) pendingRawPreviewResults[candidate] = frame
        while (pendingRawPreviewResults.size > RAW_PREVIEW_RESULT_HISTORY) {
            pendingRawPreviewResults.remove(pendingRawPreviewResults.keys.first())
        }
    }

    private fun processSharedRawImage(reader: ImageReader, image: SafeImage) {
        val timestamp = image.timestamp
        if (timestamp in photoCaptureByTimestamp || timestamp in discardedCaptureTimestamps) {
            processOrBufferImageForCaptureResult(image)
            return
        }
        val rawTimestampCutoffNs = autoYuvPreviewCutover?.rawTimestampCutoffNs
        if (rawTimestampCutoffNs != null && timestamp < rawTimestampCutoffNs) {
            image.close()
            return
        }
        val hasStillCapture = photoCaptures.values.any { it.reader === reader && it.submitted && !it.delivered }
        if (reader !== rawPreviewReader || captureSession == null) {
            if (hasStillCapture) processOrBufferImageForCaptureResult(image) else image.close()
            return
        }
        val frame = pendingRawPreviewResults[timestamp]
        if (frame != null) {
            for (candidate in frame.timestamps) pendingRawPreviewResults.remove(candidate, frame)
            publishRawPreviewImage(image, frame)
        } else if (timestamp in rawPreviewStartedTimestamps.values || !hasStillCapture) {
            bufferRawPreviewImage(image)
        } else {
            // Keep unclassified buffers on the still path while a shutter sequence
            // is outstanding. Its started/completed callback reserves the timestamp.
            processOrBufferImageForCaptureResult(image)
        }
    }

    private fun bufferRawPreviewImage(image: SafeImage) {
        val timestamp = image.timestamp
        if (timestamp <= lastPublishedRawPreviewTimestampNs || !canRetainRawPreviewImage()) {
            image.close()
            return
        }
        pendingRawPreviewImages.put(timestamp, image)?.close()
        while (pendingRawPreviewImages.size > MAX_PENDING_RAW_PREVIEW_IMAGES) {
            pendingRawPreviewImages.pollFirstEntry()?.value?.close()
        }
    }

    private fun canRetainRawPreviewImage(): Boolean =
        openImagesCount.get() + reservedImageCount() <= imageReaderMaxImages

    private fun publishRawPreviewImage(image: SafeImage, frame: RawPreviewResult) {
        val timestamp = image.timestamp
        if (timestamp <= lastPublishedRawPreviewTimestampNs || !canRetainRawPreviewImage()) {
            image.close()
            return
        }
        try {
            image.validateBufferLayout()
        } catch (error: IllegalStateException) {
            image.close()
            fallbackFromRawPreview("invalid RAW buffer: ${error.message}")
            return
        }
        lastPublishedRawPreviewTimestampNs = timestamp
        lastPublishedRawPreviewFrameNumber = frame.totalResult.frameNumber
        lastPublishedRawPreviewAtMs = SystemClock.uptimeMillis()
        val olderImages = pendingRawPreviewImages.headMap(timestamp, true).values.iterator()
        while (olderImages.hasNext()) {
            val staleImage = olderImages.next()
            olderImages.remove()
            staleImage.close()
        }
        sampleRawPreviewBracketSceneStats(image, frame)
        if (previewRawChannel.renderProgress?.isBenchmarkPending != true) {
            cacheRawZslFrame(image, frame)
        }
        previewRawChannel.publish(
            PreviewRawFrame(
                image = image,
                result = frame.result,
                characteristics = frame.characteristics,
                timestampNs = timestamp,
                sessionGeneration = previewSessionGeneration,
                cameraId = frame.cameraId,
                cfaPatternOverride = frame.cfaPatternOverride,
                levelOverrides = frame.levelOverrides,
                rawBlackBorderCrop = rawPreviewBlackBorderCrop,
                exposureCompensationEv = frame.exposureCompensationEv,
                lensShadingCorrectionEnabled = rawPreviewLensShadingCorrectionEnabled,
            )
        )
    }

    private fun sampleRawPreviewBracketSceneStats(image: SafeImage, frame: RawPreviewResult) {
        val state = _state.value
        if (state.isCapturing || !state.isProfessionalMode) return
        val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
        val sameCamera = latestRawBracketSceneStats?.cameraId == frame.cameraId
        if (sameCamera && nowElapsedNs - lastRawBracketSceneSampleElapsedNs < RAW_BRACKET_SCENE_SAMPLE_INTERVAL_NS) {
            return
        }
        val stats = MultiFrameBracketExposureEstimator.analyzeRawImage(
            image = image,
            result = frame.result,
            characteristics = frame.characteristics,
            cameraId = frame.cameraId,
            source = BracketSceneStats.Source.RAW_PREVIEW,
            capturedElapsedNs = nowElapsedNs,
            levelOverrides = frame.levelOverrides,
            blackBorderCrop = rawPreviewBlackBorderCrop,
        ) ?: return
        latestRawBracketSceneStats = stats
        lastRawBracketSceneSampleElapsedNs = nowElapsedNs
    }

    private fun cacheRawZslFrame(image: SafeImage, frame: RawPreviewResult) {
        val state = _state.value
        if (frame.totalResult.request !== rawZslRepeatingRequest || frame.cameraId != rawZslCameraId ||
            !canUseRawZsl(state) || state.isCapturing ||
            openImagesCount.get() + reservedImageCount() + MAX_PENDING_RAW_PREVIEW_IMAGES >= imageReaderMaxImages
        ) return
        val bufferBytes = image.rawBufferByteCount() ?: return
        val timestampSource = frame.characteristics.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
            ?: CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN
        val requestedFrames = state.activeMultiFrameCount
        val frameDurationNs = frame.result.get(CaptureResult.SENSOR_FRAME_DURATION)
            ?.takeIf { it > 0L } ?: RAW_ZSL_FALLBACK_FRAME_DURATION_NS
        val historyNs = (rawZslCache.maxAgeNs +
            (requestedFrames - 1) * frameDurationNs.coerceAtMost(RAW_ZSL_MAX_HISTORY_NS))
            .coerceAtMost(RAW_ZSL_MAX_HISTORY_NS)
        rawZslCache.offer(
            RawZslFrameCache.Frame(
                image = image.retain(),
                result = frame.totalResult,
                sourceResult = frame.result,
                arrivedElapsedNs = SystemClock.elapsedRealtimeNanos(),
                cameraId = frame.cameraId,
                sensorTimestampSource = timestampSource,
                bufferBytes = bufferBytes,
            ),
            frameLimit = requestedFrames,
            retentionAgeNs = historyNs,
        )
        scheduleRawZslExpiry()
    }

    private fun scheduleRawZslExpiry() {
        if (rawZslExpiryScheduled) return
        val deadline = rawZslCache.nextExpiryElapsedNs ?: return
        val delayNs = (deadline - SystemClock.elapsedRealtimeNanos()).coerceAtLeast(1L)
        rawZslExpiryScheduled = cameraHandler?.postDelayed(rawZslExpiry, (delayNs + 999_999L) / 1_000_000L) == true
    }

    private fun clearRawZslFrames() {
        cameraHandler?.removeCallbacks(rawZslExpiry)
        rawZslExpiryScheduled = false
        rawZslCache.clear()
    }

    private fun discardFailedRawPreviewFrame(frameNumber: Long) {
        val timestamp = rawPreviewStartedTimestamps.remove(frameNumber) ?: return
        pendingRawPreviewImages.remove(timestamp)?.close()
        pendingImages.remove(timestamp)?.close()
    }

    private fun noteRawPreviewFailure(request: CaptureRequest, frameNumber: Long, failure: RawPreviewFailure) {
        if (request !== rawZslRepeatingRequest || frameNumber <= lastPublishedRawPreviewFrameNumber) return

        // The result error and the lost RAW buffer for one frame can arrive in either order.
        val previous = pendingRawPreviewFailures.put(frameNumber, failure)
        if (pendingRawPreviewFailures.size > RAW_PREVIEW_FAILURE_HISTORY) {
            pendingRawPreviewFailures.remove(pendingRawPreviewFailures.keys.first())
        }
        if (previous == null || previous == failure) return

        fallbackFromRawPreview("lost both result and RAW buffer for frame $frameNumber") {
            request === rawZslRepeatingRequest && frameNumber > lastPublishedRawPreviewFrameNumber
        }
    }

    private fun clearRawPreview() {
        autoYuvPreviewCutover = null
        rawPreviewReader = null
        rawPreviewLensId = null
        rawPreviewBlackBorderCrop = null
        rawZslRepeatingRequest = null
        rawZslCameraId = null
        clearRawZslFrames()
        rawPreviewWatchdog?.let { cameraHandler?.removeCallbacks(it) }
        rawPreviewWatchdog = null
        pendingRawPreviewFallback?.let { cameraHandler?.removeCallbacks(it) }
        pendingRawPreviewFallback = null
        previewRawChannel.stopMonitoring()
        previewRawChannel.isActive = false
        previewRawChannel.discard()
        rawPreviewStartedTimestamps.clear()
        pendingRawPreviewResults.clear()
        pendingRawPreviewFailures.clear()
        pendingRawPreviewImages.values.forEach(SafeImage::close)
        pendingRawPreviewImages.clear()
        lastPublishedRawPreviewTimestampNs = 0L
        lastPublishedRawPreviewFrameNumber = -1L
        lastPublishedRawPreviewAtMs = -1L
    }

    private fun rawPreviewCfaOverride(state: CameraState): Int? =
        RawCfaCorrection.patternFromMode(state.rawCfaCorrectionModes[state.currentCameraId])
            ?.takeUnless { state.ultraHighResolutionEnabled && RawMetadata.isQuadBayer(it) }

    private fun supportsRawPreviewCfa(characteristics: CameraCharacteristics, state: CameraState): Boolean {
        val cfa = characteristics.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
        val cameraBayerPatterns = CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB..
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR
        return cfa != null && cfa in cameraBayerPatterns &&
            rawPreviewCfaOverride(state)?.let { !RawMetadata.isQuadBayer(it) } != false
    }

    // 锐化等级 (0=Off, 1=Fast, 2=High Quality, 3=Zero Shutter Lag/Real-time)
    private var edgeLevel = 1

    private var videoNrLevel = NoiseReductionLevel.DEFAULT
    private var videoEdgeLevel = 1

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private val burstGyroRecorder = BurstGyroRecorder(context)

    private val cameraCharacteristicsCache = ConcurrentHashMap<String, CameraCharacteristics>()
    private var cachedCharacteristics: CameraCharacteristics? = null
    private var cachedCharacteristicsCameraId: String = ""
    private var activeOpenCameraId: String = ""
    private var activeOutputPhysicalCameraId: String? = null
    @Volatile
    private var activeOpticalCameraId: String? = null
    @Volatile
    private var hasOpticalInversionHistory = false
    private val opticalFrameInversions = TreeMap<Long, Boolean>()
    private var apertureSelectedCameraId: String = ""
    private var apertureCameraId: String? = null
    private var lensAperture = LensApertureCapabilities()
    private var defaultPreviewAperture: Float? = null
    private val requestedAperturesByCamera = mutableMapOf<String, Float>()
    private val failedPhysicalOutputProfiles = mutableSetOf<PhysicalOutputFailureKey>()
    private val failedLogicalRawOutputProfiles = mutableSetOf<Pair<String, Int>>()
    // Stream camera IDs whose HLG10 video session was rejected
    private val failedHlg10VideoCameraIds = mutableSetOf<String>()
    // "streamCameraId:format" profiles whose high-resolution-only capture size failed session configuration
    private val failedHighResolutionCaptureProfiles = mutableSetOf<String>()
    private var activeHighResolutionCaptureProfile: String? = null
    private var cachedSensorOrientation: Int = 0
    private var cachedLensFacing: Int = CameraCharacteristics.LENS_FACING_BACK
    private var cachedHardwareLevel: Int = CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
    private var isManualSensorSupported = false
    private var isManualPostProcessingSupported = false
    private var isFlashSupported = false
    private var maxAfRegions = 0
    private var maxAeRegions = 0
    private var pointMeteringViewAspectRatio: Float? = null
    private var availableAfModes: IntArray = intArrayOf()
    private var availableEdgeModes: IntArray = intArrayOf()
    private var availableNoiseReductionModes: IntArray = intArrayOf()
    private var availableTonemapModes: IntArray = intArrayOf()
    private var availableColorCorrectionAberrationModes: IntArray = intArrayOf()
    private var availableHotPixelModes: IntArray = intArrayOf()
    private var availableShadingModes: IntArray = intArrayOf()
    private var availableDistortionCorrectionModes: IntArray = intArrayOf()
    private var availableVideoStabilizationModes: IntArray = intArrayOf()
    private var availableOpticalStabilizationModes: IntArray = intArrayOf()
    private var availableLensShadingMapModes: IntArray = intArrayOf()
    private var availableFaceDetectModes: IntArray = intArrayOf()
    private var maxFaceCount: Int = 0
    private var faceDetectMode: Int = CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
    private var availableColorCorrectionModes: IntArray = intArrayOf()
    private val calibratedWhiteBalanceRange = Range(
        CameraWhiteBalanceCalibration.MIN_TEMPERATURE,
        CameraWhiteBalanceCalibration.MAX_TEMPERATURE,
    )
    private var cctWhiteBalanceRange: Range<Int>? = null
    private var whiteBalanceCameraId: String? = null
    private var whiteBalanceCalibration: CameraWhiteBalanceCalibration? = null
    private var latestAutoWhiteBalanceReference: AutoWhiteBalanceReference? = null
    private val requestedRawCaptureEnabled: Boolean
        get() = _state.value.useRaw || _state.value.monochromeModeEnabled
    @Volatile
    private var requestedRawCaptureFormat = RawCaptureFormat.AUTO
    private val applyRawCaptureOutput = Runnable { restartCameraForRawCaptureOutputMismatch("RAW settings changed") }
    private val applyPhotoResolutionChange = Runnable {
        restartCameraForPhotoResolutionChange("photo resolution settings changed")
    }
    private var isRawSupported = false
    private var isP010Supported = false
    private var isStreamUseCaseSupported = false
    private var availableStreamUseCases: LongArray = longArrayOf()
    private var isZslControlSupported: Boolean? = null
    private var availableCaptureRequestKeyNames: Set<String>? = null
    private var availableAeModes: IntArray = intArrayOf()
    private var availableAwbModes: IntArray = intArrayOf()
    private val supportsManualSensorExposure: Boolean
        get() = isManualSensorSupported && CaptureRequest.CONTROL_AE_MODE_OFF in availableAeModes
    private val videoTimingDiagnosticsEnabled = BuildConfig.DEBUG &&
        com.hinnka.mycamera.utils.SystemPropertiesUtil.get("debug.photon.video.timing") == "true"
    private var videoCaptureStatsWindowStartMs: Long = 0L
    private var videoCaptureStatsFrames: Int = 0
    private var videoCaptureStatsFirstTimestampNs: Long = 0L
    private var stabilizationInputStatsFirstTimestampNs: Long = 0L
    private var stabilizationInputStatsFrames: Int = 0
    private var stabilizationInputFrameCount: Long = 0L
    private var mirrorFrontCameraEnabled: Boolean = true
    @Volatile
    private var cameraOpenGeneration: Long = 0L

    private val _state = MutableStateFlow(CameraState())
    val state: StateFlow<CameraState> = _state.asStateFlow()

    private val _photoCaptureCapabilities = MutableStateFlow(PhotoCaptureCapabilities())
    val photoCaptureCapabilities: StateFlow<PhotoCaptureCapabilities> = _photoCaptureCapabilities.asStateFlow()

    @Volatile
    var retainCaptureSettingsEnabled: Boolean = false
        private set
    private var retainedCaptureSettings: CustomCaptureSettings? = null
    private var pendingRetainedAwbTemperature: Int? = null

    // Live Photo 录制器
    val livePhotoRecorder = LivePhotoRecorder(context)
    val realtimeStabilizationCoordinator = RealtimeStabilizationCoordinator(context)
    val sharedEisRgbFrames = SharedEisRgbFrameChannel()
    val videoRecorder = VideoRecorder(context, realtimeStabilizationCoordinator, sharedEisRgbFrames)

    /** Live video pipeline diagnostics for the debug overlay; null when not recording. */
    val videoPipelineDebugStats: StateFlow<VideoPipelineDebugStats?> = videoRecorder.pipelineDebugStats

    var onEnhancedStabilizationUnavailable: ((EnhancedStabilizationFallback) -> Unit)? = null
    var onCustomSessionModeFallback: ((CustomSessionModeFallback) -> Unit)? = null
    var onVideoSaved: ((Uri?) -> Unit)? = null
    private var previousVideoStabilizationMode = VideoStabilizationMode.OIS
    private val enhancedStabilizationUnavailableCameraIds =
        ConcurrentHashMap.newKeySet<String>()

    init {
        previewRawChannel.onBenchmarkCompleted = { generation ->
            cameraHandler?.post { finishAutoRawPreviewBenchmark(generation) }
        }
        realtimeStabilizationCoordinator.onEnhancedStabilizationUnavailable = {
            handleEnhancedStabilizationUnavailable(
                reason = "Camera HAL stabilization conflicts with algorithmic stabilization"
            )
        }
    }

    private var videoRecordingStartElapsedMs: Long = 0L
    private var videoRecordingPausedMs: Long = 0L
    private var videoRecordingPauseStartElapsedMs: Long = 0L
    private val videoRecordingTicker = object : Runnable {
        override fun run() {
            val recordingState = _state.value.videoRecordingState
            if (!recordingState.isRecording) return
            if (recordingState.isPaused) {
                cameraHandler?.postDelayed(this, 250)
                return
            }
            val elapsed =
                (SystemClock.elapsedRealtime() - videoRecordingStartElapsedMs - videoRecordingPausedMs).coerceAtLeast(
                    0L
                )
            _state.value = _state.value.copy(
                videoRecordingState = recordingState.copy(elapsedMs = elapsed)
            )
            cameraHandler?.postDelayed(this, 250)
        }
    }

    // 缓存 CaptureResult 和 Image 用于配对 (timestamp -> Data)
    private val pendingResults = ConcurrentHashMap<Long, TotalCaptureResult>()
    private val pendingImages = ConcurrentHashMap<Long, SafeImage>()
    private val pendingFrameMetadata = ConcurrentHashMap<Long, CapturedFrameMetadata>()
    private val pendingCaptureStartedTimestamps = ConcurrentHashMap<Long, Long>()
    private val pendingCloseReaders = mutableListOf<ImageReader>()
    private val openImagesCount = AtomicInteger(0)
    private var imageReaderMaxImages = CAPTURE_READER_MAX_IMAGES

    // Owned by cameraHandler. Acquired images are counted atomically until their
    // processing owner closes them; reservations cover buffers still in the HAL.
    private class PhotoCaptureContext(
        val id: Long,
        var state: CameraState,
        val photoCaptureOptions: PhotoCaptureOptions,
        val reader: ImageReader,
        val expectedFrames: Int,
        val characteristics: CameraCharacteristics?,
        val physicalCameraId: String?,
        val opticalCameraId: String,
        val continuousBurst: Boolean = false,
        val cachedFrameCount: Int = 0,
        val captureTime: Long = System.currentTimeMillis(),
        val exposureCompensationStep: Float,
        val ultraHighResolutionAttempt: UltraHighResolutionAttempt? = null,
    ) {
        val freshFrameCount: Int get() = expectedFrames - cachedFrameCount
        var reservedFrames = expectedFrames
        var submitted = false
        var sequenceCompleted = false
        var failed = false
        var delivered = false
        var livePhotoCapture: LivePhotoRecorder.Capture? = null
        var rawZslAnchorTimestampNs: Long? = null
        var cachedAnchorInfo: CaptureInfo? = null
        var animationCaptureResult: TotalCaptureResult? = null
        var inspectRawIspCcm = false
        var previewColorResult: TotalCaptureResult? = null
        var timeout: Runnable? = null
        val timestamps = mutableSetOf<Long>()
        val startedFrameNumbers = mutableSetOf<Long>()
        val expectedImageTimestamps = mutableSetOf<Long>()
        val timestampByFrameNumber = mutableMapOf<Long, Long>()
        val lostImageFrameNumbers = mutableSetOf<Long>()
        val acquiredTimestamps = mutableSetOf<Long>()
        val frames = sortedMapOf<Long, CapturedPhotoFrame>()
    }

    private var nextPhotoCaptureId = 0L
    private var activePhotoCapture: PhotoCaptureContext? = null
    private var pendingContinuousBurstCapture: PhotoCaptureContext? = null
    private val photoCaptures = mutableMapOf<Long, PhotoCaptureContext>()
    private val photoCaptureByTimestamp = mutableMapOf<Long, PhotoCaptureContext>()
    private val discardedCaptureTimestamps = linkedSetOf<Long>()

    private var burstCapturing = false
    // 保留最近的一个结果作为后备
    @Volatile
    private var lastCaptureResult: TotalCaptureResult? = null

    internal class YuvEnginePreviewSession(val lensId: String) {
        private val _source = MutableStateFlow<RawEnginePreviewSource?>(null)
        val source = _source.asStateFlow()
        private var lastMetadataFailure: String? = null

        val needsMetadata: Boolean
            get() = _source.subscriptionCount.value > 0

        fun publishSource(source: RawEnginePreviewSource?, error: Exception? = null) {
            val failure = error?.toString()
            if (failure != null && failure != lastMetadataFailure) {
                PLog.e(TAG, "Cannot resolve YUV preview metadata for lens $lensId", error)
            }
            lastMetadataFailure = failure
            _source.value = source
        }
    }

    private val _yuvEnginePreviewSession = MutableStateFlow<YuvEnginePreviewSession?>(null)
    internal val yuvEnginePreviewSession = _yuvEnginePreviewSession.asStateFlow()
    private var enginePreviewCharacteristics: CameraCharacteristics? = null
    private var enginePreviewCalibration: RawCameraCalibration? = null
    private var enginePreviewCalibrationMode: RawColorCalibrationMode? = null
    private var latestEnginePreviewResult: TotalCaptureResult? = null

    /** Snapshot metadata on its owning camera thread, without changing live-preview subscriptions. */
    fun captureEnginePreviewSource(onCaptured: (RawEnginePreviewSource?) -> Unit) {
        val handler = cameraHandler
        if (handler == null || !handler.post {
            val source = try {
                latestEnginePreviewResult?.let(::resolveEnginePreviewSource)
            } catch (error: Exception) {
                PLog.e(TAG, "Cannot snapshot preset preview source", error)
                null
            }
            onCaptured(source)
        }) onCaptured(null)
    }

    private fun updateEnginePreviewSource(result: TotalCaptureResult) {
        latestEnginePreviewResult = result
        val session = _yuvEnginePreviewSession.value ?: return
        if (!session.needsMetadata) return
        try {
            session.publishSource(resolveEnginePreviewSource(result))
        } catch (error: Exception) {
            session.publishSource(null, error)
        }
    }

    private fun clearEnginePreviewSession() {
        latestEnginePreviewResult = null
        _yuvEnginePreviewSession.value = null
        enginePreviewCharacteristics = null
        enginePreviewCalibration = null
        enginePreviewCalibrationMode = null
    }

    private fun resolveEnginePreviewSource(result: TotalCaptureResult): RawEnginePreviewSource? {
        val physicalId = activeOutputPhysicalCameraId
            ?: result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val cameraId = physicalId ?: getActiveOpenCameraId()
        val frame = physicalId?.let { result.physicalCameraResults[it] } ?: result
        val characteristics = getCameraCharacteristicsOrNull(cameraId, "Engine preview") ?: return null
        val gains = frame.get(CaptureResult.COLOR_CORRECTION_GAINS)
            ?: result.get(CaptureResult.COLOR_CORRECTION_GAINS)
        if (gains == null) return null
        val calibrationMode = RawColorCalibrationPolicy.mode
        if (enginePreviewCharacteristics !== characteristics || enginePreviewCalibrationMode != calibrationMode) {
            enginePreviewCalibration = RawColorCalibrationPolicy.fromCharacteristics(characteristics).toRawCalibration()
            enginePreviewCharacteristics = characteristics
            enginePreviewCalibrationMode = calibrationMode
            PLog.d(TAG, "Engine preview source camera=$cameraId")
        }
        val mode = frame.get(CaptureResult.COLOR_CORRECTION_MODE)
            ?: result.get(CaptureResult.COLOR_CORRECTION_MODE)
        val transform = if (mode == CaptureResult.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX) {
            frame.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
                ?: result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        } else null
        val source = RawEnginePreviewSource(
            cameraId = cameraId,
            iso = frame.get(CaptureResult.SENSOR_SENSITIVITY) ?: result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100,
            calibration = requireNotNull(enginePreviewCalibration),
            whiteBalanceGains = listOf(gains.red, gains.greenEven, gains.greenOdd, gains.blue),
            camera2Transform = transform?.let { matrix ->
                List(9) { index -> matrix.getElement(index % 3, index / 3).toFloat() }
            },
        )
        return source
    }

    // 场景变化检测：用于替代固定延迟恢复连续对焦
    private var isFocusLockedWaitingForSceneChange = false
    private var focusLockedReferenceIso: Int = 0
    private var focusLockedReferenceExposureNs: Long = 0L
    private var focusLockedReferenceDistance: Float = 0f
    private var focusLockSettleFrames = 0       // 对焦锁定后等待镜头稳定的帧数
    private var sceneChangeFrameCount = 0
    private var eyeTargetLastSeenElapsedMs = 0L
    private var focusModeBeforeHyperfocal: Boolean? = null
    private var focusDistanceBeforeHyperfocal: Float? = null

    // 高光优先测光：最亮区域坐标（归一化 0-1）及平滑状态
    @Volatile
    private var highlightPointX: Float = 0.5f
    @Volatile
    private var highlightPointY: Float = 0.5f
    private var highlightPointSmoothedX: Float = 0.5f
    private var highlightPointSmoothedY: Float = 0.5f
    private var highlightPointInitialized = false
    private var lastSentHighlightPointX: Float = -1f
    private var lastSentHighlightPointY: Float = -1f

    // 图片拍摄回调（携带 CaptureInfo, CameraCharacteristics 和 CaptureResult 用于 RAW 处理）
    var onImageCaptured: ((SafeImage, CaptureInfo, CameraCharacteristics?, CaptureResult?, CapturedFrameMetadata?) -> Unit)? = null
    var onPhotoCaptureReady: ((CapturedPhoto) -> Unit)? = null
    var onPhotoCaptureCompleted: ((Long, CaptureInfo) -> Unit)? = null
    var onPhotoCaptureFailed: ((Long) -> Unit)? = null
    var onHdrBracketCaptureFailed: (() -> Unit)? = null

    private fun reservedImageCount(): Int = photoCaptures.values.sumOf { it.reservedFrames }

    private fun reservePhotoCapture(
        state: CameraState,
        reader: ImageReader,
        photoCaptureOptions: PhotoCaptureOptions,
        continuousBurst: Boolean = false,
        cachedFrames: Collection<RawZslFrameCache.Frame> = emptyList(),
    ): PhotoCaptureContext? {
        val frameCount = if (continuousBurst) BURST_CAPTURE_BATCH_SIZE else captureImageRequestCount(state, reader)
        // The ZSL frames already occupy reader slots. Reserve only the missing frames.
        val requested = frameCount - cachedFrames.size
        check(requested >= 0)
        var occupied = openImagesCount.get() + reservedImageCount()
        while (occupied + requested > CAPTURE_READER_MAX_IMAGES) {
            if (!rawZslCache.evictOldest()) {
                PLog.w(TAG, "Capture rejected: occupied=$occupied requested=$requested capacity=$CAPTURE_READER_MAX_IMAGES")
                return null
            }
            occupied = openImagesCount.get() + reservedImageCount()
        }
        val shot = PhotoCaptureContext(
            id = ++nextPhotoCaptureId,
            state = state,
            photoCaptureOptions = resolvePhotoCaptureOptions(state, reader, photoCaptureOptions),
            reader = reader,
            expectedFrames = frameCount,
            characteristics = activeOutputPhysicalCameraId
                ?.let { getCameraCharacteristicsOrNull(it, "capture snapshot") }
                ?: getActiveOpenCameraCharacteristics(),
            physicalCameraId = activeOutputPhysicalCameraId,
            opticalCameraId = activeOutputPhysicalCameraId ?: activeOpticalCameraId ?: getActiveOpenCameraId(),
            continuousBurst = continuousBurst,
            cachedFrameCount = cachedFrames.size,
            exposureCompensationStep = state.getExposureCompensationStep(),
            ultraHighResolutionAttempt = ultraHighResolutionAttempt,
        )
        cachedFrames.forEach { accountAcquiredPhotoImage(shot, it.timestampNs) }
        photoCaptures[shot.id] = shot
        PLog.d(TAG, "Capture reserved: id=${shot.id} frames=$frameCount cached=${cachedFrames.size} occupied=$occupied")
        return shot
    }

    private fun resolvePhotoCaptureOptions(
        state: CameraState,
        reader: ImageReader,
        requested: PhotoCaptureOptions,
    ): PhotoCaptureOptions {
        if (!state.captureMode.isPhoto || state.isProfessionalMode ||
            ultraHighResolutionAttempt != null || isRawCaptureReader(reader)
        ) return PhotoCaptureOptions()

        val supported = _photoCaptureCapabilities.value
        val template = requested.template.takeIf { it in supported.templates } ?: PhotoCaptureTemplate.STILL_CAPTURE
        val intent = requested.intent.takeIf { it in supported.intents } ?: PhotoCaptureIntent.DEFAULT
        if (template != requested.template || intent != requested.intent) {
            PLog.i(
                TAG,
                "Photo capture options for camera ${getActiveOpenCameraId()}: requested=$requested, " +
                    "template=$template, intent=$intent",
            )
        }
        return PhotoCaptureOptions(template = template, intent = intent)
    }

    private fun registerPhotoTimestamp(shot: PhotoCaptureContext, timestamp: Long) {
        if (shot.delivered) {
            discardCaptureTimestamp(timestamp)
            return
        }
        shot.timestamps.add(timestamp)
        photoCaptureByTimestamp[timestamp] = shot
        if (pendingImages.containsKey(timestamp)) {
            accountAcquiredPhotoImage(shot, timestamp)
            if (shot.failed) pendingImages.remove(timestamp)?.close()
        }
    }

    private fun accountAcquiredPhotoImage(shot: PhotoCaptureContext, timestamp: Long) {
        if (shot.acquiredTimestamps.add(timestamp)) {
            check(shot.reservedFrames > 0) { "Capture ${shot.id} received more images than requested" }
            shot.reservedFrames--
        }
    }

    private fun discardCaptureTimestamp(timestamp: Long) {
        discardedCaptureTimestamps.add(timestamp)
        while (discardedCaptureTimestamps.size > CAPTURE_READER_MAX_IMAGES * 4) {
            discardedCaptureTimestamps.remove(discardedCaptureTimestamps.first())
        }
        photoCaptureByTimestamp.remove(timestamp)
        pendingImages.remove(timestamp)?.close()
        pendingResults.remove(timestamp)
        pendingFrameMetadata.remove(timestamp)
    }

    private fun failPhotoCapture(
        shot: PhotoCaptureContext,
        reason: String,
        drainQueue: Boolean = true,
        retryUltra: Boolean = false,
    ) {
        if (shot.failed || shot.delivered) return
        shot.failed = true
        shot.livePhotoCapture?.let(livePhotoRecorder::cancelCapture)
        shot.livePhotoCapture = null
        clearPhotoCaptureProgress(shot)
        if (shot.ultraHighResolutionAttempt != null && shot.sequenceCompleted) {
            _state.update { it.copy(isCapturing = false) }
        }
        shot.timeout?.let { cameraHandler?.removeCallbacks(it) }
        shot.timeout = null
        shot.timestamps.forEach { timestamp ->
            pendingImages.remove(timestamp)?.close()
            pendingResults.remove(timestamp)
            pendingFrameMetadata.remove(timestamp)
        }
        shot.frames.values.forEach { it.image.close() }
        shot.frames.clear()
        PLog.e(TAG, "Capture failed: id=${shot.id} reason=$reason")
        if (!shot.continuousBurst) onPhotoCaptureFailed?.invoke(shot.id)
        settleFailedPhotoCapture(shot)
        if (drainQueue) deliverNextPhotoCaptureIfReady()
        if (retryUltra) shot.ultraHighResolutionAttempt?.let { attempt ->
            retryUltraHighResolution(attempt, reason, cameraOpenGeneration, notifyCaptureFailure = true)
        }
    }

    private fun disposeFailedPhotoCapture(shot: PhotoCaptureContext) {
        shot.reservedFrames = 0
        shot.delivered = true
        shot.timeout?.let { cameraHandler?.removeCallbacks(it) }
        shot.timeout = null
        photoCaptures.remove(shot.id)
        shot.startedFrameNumbers.forEach { pendingCaptureStartedTimestamps.remove(it) }
        shot.startedFrameNumbers.clear()
        shot.timestamps.forEach(::discardCaptureTimestamp)
    }

    private fun settleFailedPhotoCapture(shot: PhotoCaptureContext) {
        if (!shot.failed || shot.delivered) return
        // A failed frame does not cancel its sibling requests. Hold their slots
        // until the sequence tells us which requests actually produced images.
        if (shot.submitted && !shot.sequenceCompleted) return
        shot.reservedFrames = if (shot.submitted) {
            shot.expectedImageTimestamps.count { it !in shot.acquiredTimestamps }
        } else {
            0
        }
        if (shot.reservedFrames == 0) {
            disposeFailedPhotoCapture(shot)
        } else if (shot.timeout == null) {
            val timeout = Runnable {
                PLog.e(TAG, "Failed capture image drain timed out: id=${shot.id} remaining=${shot.reservedFrames}")
                disposeFailedPhotoCapture(shot)
            }
            shot.timeout = timeout
            cameraHandler?.postDelayed(timeout, CAPTURE_IMAGE_DELIVERY_TIMEOUT_MS)
        }
    }

    private fun finishPhotoCaptureSequence(shot: PhotoCaptureContext, successful: Boolean) {
        shot.sequenceCompleted = true
        shot.timeout?.let { cameraHandler?.removeCallbacks(it) }
        shot.timeout = null
        clearPhotoCaptureProgress(shot)
        if (!successful) failPhotoCapture(shot, "capture sequence aborted")
        if (shot.failed) settleFailedPhotoCapture(shot)
        if (activePhotoCapture === shot) {
            activePhotoCapture = null
            burstGyroRecorder.stop()
            val waitingForUltraImage = shot.ultraHighResolutionAttempt != null &&
                !shot.failed && !hasAllPhotoFrames(shot)
            _state.update {
                it.copy(isCapturing = waitingForUltraImage, hdrBracketCapturing = false, hdrBracketFrameCount = 0)
            }
            resetPreviewAfterCapture()
        }
        if (!shot.failed) {
            if (!shot.continuousBurst) {
                val ultraProfile = shot.ultraHighResolutionAttempt?.profile
                val captureInfo = shot.cachedAnchorInfo ?: rebuildCaptureInfo(
                    result = shot.animationCaptureResult,
                    imageWidth = shot.reader.width,
                    imageHeight = shot.reader.height,
                    latitude = shot.state.latitude,
                    longitude = shot.state.longitude,
                    effectiveCharacteristics = shot.characteristics,
                    captureState = shot.state,
                    captureTime = shot.captureTime,
                    exposureCompensationStep = shot.exposureCompensationStep,
                ).copy(
                    opticalCameraId = shot.physicalCameraId ?: shot.animationCaptureResult
                        ?.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: shot.opticalCameraId,
                    isUltraHighResolutionRaw = ultraProfile != null,
                    ultraHighResolutionCfaMode = ultraProfile?.cfaMode,
                )
                try {
                    onPhotoCaptureCompleted?.invoke(shot.id, captureInfo)
                } catch (e: Exception) {
                    PLog.e(TAG, "Capture completion notification failed: id=${shot.id}", e)
                }
            }
            deliverPhotoCaptureIfReady(shot)
            if (!shot.delivered && !hasAllPhotoFrames(shot)) {
                val timeout = Runnable {
                    failPhotoCapture(shot, "image delivery timed out after sequence completion", retryUltra = true)
                    disposeFailedPhotoCapture(shot)
                }
                shot.timeout = timeout
                cameraHandler?.postDelayed(timeout, CAPTURE_IMAGE_DELIVERY_TIMEOUT_MS)
            }
        }
        if (shot.continuousBurst) {
            if (successful && !shot.failed) {
                checkBurstCaptureContinue(shot.photoCaptureOptions)
            } else if (_state.value.burstCapturing) {
                burstCapturing = false
                _state.update { it.copy(burstCapturing = false, isCapturing = false) }
                resetPreviewAfterCapture()
            }
        }
    }

    private fun hasAllPhotoFrames(shot: PhotoCaptureContext): Boolean =
        shot.acquiredTimestamps.size == shot.expectedFrames &&
            if (shot.continuousBurst) {
                shot.timestamps.none { pendingResults.containsKey(it) || pendingImages.containsKey(it) }
            } else {
                shot.frames.size == shot.expectedFrames
            }

    private fun deliverNextPhotoCaptureIfReady() {
        photoCaptures.values.filter { !it.continuousBurst && !it.failed }.minByOrNull { it.id }
            ?.let(::deliverPhotoCaptureIfReady)
    }

    private fun deliverPhotoCaptureIfReady(shot: PhotoCaptureContext) {
        if (shot.failed || shot.delivered || !shot.sequenceCompleted ||
            !hasAllPhotoFrames(shot)
        ) return
        shot.timeout?.let { cameraHandler?.removeCallbacks(it) }
        shot.timeout = null
        // Delivery preserves shutter order even when a preceding reader buffer is late.
        if (!shot.continuousBurst && photoCaptures.values.any { !it.continuousBurst && !it.failed && it.id < shot.id }) return
        shot.delivered = true
        shot.timeout?.let { cameraHandler?.removeCallbacks(it) }
        shot.timeout = null
        photoCaptures.remove(shot.id)
        shot.timestamps.forEach { photoCaptureByTimestamp.remove(it) }
        if (shot.ultraHighResolutionAttempt != null) {
            _state.update { it.copy(isCapturing = false) }
        }
        if (shot.continuousBurst) return
        val capture = shot.livePhotoCapture
        shot.livePhotoCapture = null
        val photo = CapturedPhoto(
            shot.id, shot.state, shot.frames.values.toList(), shot.rawZslAnchorTimestampNs, capture,
        )
        shot.frames.clear()
        val callback = onPhotoCaptureReady
        if (callback == null) {
            capture?.let(livePhotoRecorder::cancelCapture)
            photo.frames.forEach { it.image.close() }
            onPhotoCaptureFailed?.invoke(shot.id)
            deliverNextPhotoCaptureIfReady()
            return
        }
        try {
            callback(photo)
        } catch (e: Exception) {
            photo.frames.forEach { it.image.close() }
            onPhotoCaptureFailed?.invoke(shot.id)
            PLog.e(TAG, "Photo capture callback failed: id=${shot.id}", e)
        } finally {
            // The callback claims the capture synchronously when it starts the export.
            capture?.let(livePhotoRecorder::cancelCapture)
        }
        deliverNextPhotoCaptureIfReady()
    }

    private fun clearPhotoCaptureProgress(shot: PhotoCaptureContext) {
        _state.update {
            if (it.photoCaptureProgress?.captureId == shot.id) {
                it.copy(photoCaptureProgress = null)
            } else {
                it
            }
        }
    }

    private fun submitPhotoCapture(
        shot: PhotoCaptureContext,
        session: CameraCaptureSession,
        requests: List<CaptureRequest>,
        baseExposureResult: CaptureResult? = lastCaptureResult,
    ) {
        check(requests.size == shot.freshFrameCount) {
            "Capture ${shot.id} needs ${shot.freshFrameCount} new frames but built ${requests.size} requests"
        }
        shot.inspectRawIspCcm = !shot.continuousBurst && isRawCaptureReader(shot.reader) &&
            RawColorCalibrationPolicy.mode == RawColorCalibrationMode.AUTO
        if (shot.inspectRawIspCcm && session === captureSession && _state.value.previewFirstFrameTimestampNs != null) {
            shot.previewColorResult = latestEnginePreviewResult
        }
        val captureSurface = shot.reader.surface
        // Sum the actual request plan so HDR frames with different exposures contribute
        // their own duration. Keep one timeline for the entire photo, including frame gaps.
        val estimatedDurationNs = requests.sumOf { request ->
            val manualExposure = request.get(CaptureRequest.CONTROL_AE_MODE) ==
                CaptureRequest.CONTROL_AE_MODE_OFF
            val exposureNs = if (manualExposure) {
                request.get(CaptureRequest.SENSOR_EXPOSURE_TIME) ?: shot.state.shutterSpeed
            } else {
                baseExposureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: shot.state.shutterSpeed
            }
            val frameDurationNs = if (manualExposure) {
                request.get(CaptureRequest.SENSOR_FRAME_DURATION)
            } else {
                baseExposureResult?.get(CaptureResult.SENSOR_FRAME_DURATION)
            }
            maxOf(exposureNs, frameDurationNs ?: 0L, 1L)
        }
        var progressStarted = false
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureStarted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                timestamp: Long,
                frameNumber: Long,
            ) {
                if (shot.delivered) {
                    discardCaptureTimestamp(timestamp)
                    return
                }
                shot.startedFrameNumbers.add(frameNumber)
                shot.timestampByFrameNumber[frameNumber] = timestamp
                pendingCaptureStartedTimestamps[frameNumber] = timestamp
                registerPhotoTimestamp(shot, timestamp)
                if (!progressStarted && activePhotoCapture === shot && !shot.continuousBurst && !shot.failed) {
                    progressStarted = true
                    val progress = PhotoCaptureProgress(
                        captureId = shot.id,
                        // Sensor timestamps may use a different clock from elapsedRealtime.
                        startedElapsedNs = SystemClock.elapsedRealtimeNanos(),
                        estimatedDurationNs = estimatedDurationNs,
                    )
                    _state.update { it.copy(photoCaptureProgress = progress) }
                }
            }

            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult,
            ) {
                val timestamp = getCaptureTimestamp(result)
                shot.startedFrameNumbers.remove(result.frameNumber)
                if (timestamp == null) {
                    failPhotoCapture(shot, "capture result has no timestamp", retryUltra = true)
                    return
                }
                shot.timestampByFrameNumber[result.frameNumber] = timestamp
                if (result.frameNumber !in shot.lostImageFrameNumbers) {
                    shot.expectedImageTimestamps.add(timestamp)
                }
                registerPhotoTimestamp(shot, timestamp)
                if (shot.failed || shot.delivered) {
                    settleFailedPhotoCapture(shot)
                    return
                }
                captureFrameMetadata(result, timestamp)?.let { pendingFrameMetadata[timestamp] = it }
                if (shot.animationCaptureResult == null) {
                    shot.animationCaptureResult = result
                }
                val image = pendingImages.remove(timestamp)
                if (image != null) {
                    processAndTriggerCapture(image, result, shot)
                } else {
                    pendingResults[timestamp] = result
                }
                val role = request.operationTag as? MultiFrameCaptureRole
                if (role == null || role == MultiFrameCaptureRole.BASE) {
                    lastCaptureResult = result
                }
                if (shot.state.hdrBracketCapturing) logHdrBracketActualExposure(request, result)
            }

            override fun onCaptureSequenceCompleted(
                session: CameraCaptureSession,
                sequenceId: Int,
                frameNumber: Long,
            ) {
                finishPhotoCaptureSequence(shot, successful = true)
            }

            override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) {
                if (shot.ultraHighResolutionAttempt != null && captureSession === session) {
                    failPhotoCapture(shot, "capture sequence aborted", retryUltra = true)
                }
                finishPhotoCaptureSequence(shot, successful = false)
            }

            override fun onCaptureFailed(
                session: CameraCaptureSession,
                request: CaptureRequest,
                failure: CaptureFailure,
            ) {
                val timestamp = pendingCaptureStartedTimestamps.remove(failure.frameNumber)
                shot.startedFrameNumbers.remove(failure.frameNumber)
                if (failure.wasImageCaptured() && timestamp != null) {
                    shot.expectedImageTimestamps.add(timestamp)
                } else if (!failure.wasImageCaptured()) {
                    shot.lostImageFrameNumbers.add(failure.frameNumber)
                    timestamp?.let { shot.expectedImageTimestamps.remove(it) }
                }
                failPhotoCapture(shot, "frame ${failure.frameNumber} failed: ${failure.reason}", retryUltra = true)
            }

            override fun onCaptureBufferLost(
                session: CameraCaptureSession,
                request: CaptureRequest,
                target: Surface,
                frameNumber: Long,
            ) {
                if (target == captureSurface) {
                    shot.lostImageFrameNumbers.add(frameNumber)
                    shot.timestampByFrameNumber[frameNumber]?.let { shot.expectedImageTimestamps.remove(it) }
                    failPhotoCapture(shot, "image buffer lost for frame $frameNumber", retryUltra = true)
                }
            }
        }
        session.captureBurst(requests, callback, cameraHandler)
        shot.submitted = true
        if (shot.ultraHighResolutionAttempt != null) {
            val timeout = Runnable {
                failPhotoCapture(shot, "Ultra HD capture sequence timed out", retryUltra = true)
                finishPhotoCaptureSequence(shot, successful = false)
            }
            shot.timeout = timeout
            cameraHandler?.postDelayed(timeout, CAPTURE_IMAGE_DELIVERY_TIMEOUT_MS + estimatedDurationNs / 1_000_000L)
        }
    }

    private fun trackImage(image: Image?, ultraHighResolutionStill: Boolean = false): SafeImage? {
        image ?: return null
        openImagesCount.incrementAndGet()
        if (!ultraHighResolutionStill) return SafeImage(image, this)
        acquiredUltraHighResolutionStills.incrementAndGet()
        return SafeImage(image, this) { acquiredUltraHighResolutionStills.decrementAndGet() }
    }

    private fun getCaptureTimestamp(result: TotalCaptureResult): Long? {
        val frameNumber = result.frameNumber
        val startedTimestamp = pendingCaptureStartedTimestamps.remove(frameNumber)
        return result.get(CaptureResult.SENSOR_TIMESTAMP) ?: startedTimestamp
    }

    private fun processOrBufferImageForCaptureResult(image: SafeImage) {
        val timestamp = image.timestamp
        if (timestamp in discardedCaptureTimestamps) {
            image.close()
            return
        }
        val shot = photoCaptureByTimestamp[timestamp]
        if (shot != null) {
            if (shot.delivered) {
                image.close()
                return
            }
            accountAcquiredPhotoImage(shot, timestamp)
            if (shot.failed) {
                image.close()
                settleFailedPhotoCapture(shot)
                return
            }
        }
        val pendingResult = pendingResults.remove(timestamp)
        if (pendingResult != null && shot != null) {
            processAndTriggerCapture(image, pendingResult, shot)
        } else {
            pendingImages.put(timestamp, image)?.close()
            // An Image callback can precede onCaptureStarted. Keep it until its
            // request timestamp arrives; never assign it using current UI state.
            if (shot == null) {
                cameraHandler?.postDelayed({
                    if (photoCaptureByTimestamp[timestamp] == null &&
                        pendingImages.remove(timestamp, image)
                    ) {
                        PLog.w(TAG, "Discarding image without a capture request: timestamp=$timestamp")
                        image.close()
                    }
                }, CAPTURE_IMAGE_DELIVERY_TIMEOUT_MS)
            }
        }
    }

    private fun captureFrameMetadata(
        result: TotalCaptureResult,
        sensorTimestampNs: Long,
    ): CapturedFrameMetadata? {
        val exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return null
        val sensitivityIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return null
        val exposureProduct = RawExposureMath.productOrNull(exposureTimeNs, sensitivityIso)
            ?: return null
        val desiredExposureProduct = RawExposureMath.requestedProductOrNull(result.request)
        val channelNoiseProfile = captureChannelNoiseProfile(result)
        val framePhysicalCameraId = activeOutputPhysicalCameraId
            ?: result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val sensorCharacteristics = framePhysicalCameraId
            ?.let { cameraId ->
                getCameraCharacteristicsOrNull(cameraId, "RAW frame gain limits")
            }
            ?: getActiveOpenCameraCharacteristics()
        val sensitivityLimits = sensorSensitivityLimits(sensorCharacteristics)
        return CapturedFrameMetadata(
            sensorTimestampNs = sensorTimestampNs,
            frameNumber = result.frameNumber,
            exposureTimeNs = exposureTimeNs,
            sensitivityIso = sensitivityIso,
            minimumSensitivityIso = sensitivityLimits.minimumIso,
            maximumAnalogSensitivityIso = sensitivityLimits.maximumAnalogIso,
            exposureProduct = exposureProduct,
            focusDistanceDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: Float.NaN,
            lensState = result.get(CaptureResult.LENS_STATE),
            rollingShutterSkewNs = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),
            gyroWindow = burstGyroRecorder.exposureWindow(sensorTimestampNs, exposureTimeNs),
            channelNoiseProfile = channelNoiseProfile,
            multiFrameCaptureRole = result.request.operationTag as? MultiFrameCaptureRole,
            desiredExposureProduct = desiredExposureProduct,
            dynamicBlackLevelByCfaPosition = result
                .get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                ?.takeIf { it.size >= 4 }
                ?.copyOf(4),
        )
    }

    private data class SensorSensitivityLimits(
        val minimumIso: Int,
        val maximumAnalogIso: Int,
    )

    private fun sensorSensitivityLimits(
        characteristics: CameraCharacteristics?,
    ): SensorSensitivityLimits = SensorSensitivityLimits(
        minimumIso = characteristics
            ?.readMetadataOrNull(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            ?.lower
            ?: 0,
        maximumAnalogIso = characteristics
            ?.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY)
            ?: 0,
    )

    private fun captureChannelNoiseProfile(result: CaptureResult): FloatArray? {
        return result.get(CaptureResult.SENSOR_NOISE_PROFILE)
            ?.takeIf { it.isNotEmpty() }
            ?.let { profile ->
                FloatArray(profile.size * 2) { coefficientIndex ->
                    val pair = profile[coefficientIndex / 2]
                    val coefficient = if ((coefficientIndex and 1) == 0) {
                        pair.first
                    } else {
                        pair.second
                    }
                    coefficient.toFloat().takeIf { it.isFinite() && it >= 0f } ?: 0f
                }
            }
    }

    private fun logRawIspCcmComparison(
        shot: PhotoCaptureContext,
        still: CaptureResult,
        stillCameraId: String?,
        stillActivePhysicalId: String?,
    ) {
        shot.inspectRawIspCcm = false
        val preview = shot.previewColorResult
        shot.previewColorResult = null
        val stillCcm = still.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_TRANSFORM, stillCameraId)
            ?.let(::extractMatrix3x3)
        if (stillCcm != null && stillCcm.indices.any { index ->
                val identity = if (index % 4 == 0) 1f else 0f
                abs(stillCcm[index] - identity) >= 0.001f
            }
        ) return

        val previewActivePhysicalId = preview?.readMetadataOrNull(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val previewFrame = if (preview != null) {
            val physicalResults = preview.physicalCameraResults
            stillCameraId?.let(physicalResults::get)
                ?: previewActivePhysicalId?.let(physicalResults::get)
                ?: preview
        } else null
        val previewCcm = previewFrame?.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_TRANSFORM)
            ?.let(::extractMatrix3x3)

        fun describe(frame: CaptureResult, ccm: FloatArray?): String {
            val cameraId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) frame.cameraId else null
            val request = frame.request
            val gains = frame.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_GAINS, cameraId)
                ?.let { listOf(it.red, it.greenEven, it.greenOdd, it.blue) }
            val timestamp = frame.readMetadataOrNull(CaptureResult.SENSOR_TIMESTAMP, cameraId)
            return "frame=${frame.frameNumber} camera=$cameraId ts=$timestamp " +
                "ccmRequest=${request.get(CaptureRequest.COLOR_CORRECTION_MODE)} " +
                "ccmResult=${frame.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_MODE, cameraId)} " +
                "awbRequest=${request.get(CaptureRequest.CONTROL_AWB_MODE)} " +
                "awbLock=${request.get(CaptureRequest.CONTROL_AWB_LOCK)} " +
                "awbState=${frame.readMetadataOrNull(CaptureResult.CONTROL_AWB_STATE, cameraId)} " +
                "gains=$gains ccm=${ccm?.contentToString()}"
        }

        PLog.i(
            TAG,
            "RAW_ISP_CCM_COMPARISON captureId=${shot.id} selected=${shot.state.currentCameraId} " +
                "rawCamera=$stillCameraId stillActivePhysical=$stillActivePhysicalId " +
                "previewActivePhysical=$previewActivePhysicalId " +
                "still={${describe(still, stillCcm)}} preview={${previewFrame?.let { describe(it, previewCcm) }}}",
        )
    }

    // 快门音效播放回调
    var onPlayShutterSound: (() -> Unit)? = null

    // 相机错误回调（供上层处理错误恢复）
    // errorCode: CameraDevice 的错误代码或自定义错误码
    // canRetry: 是否可以重试打开相机
    var onCameraError: ((errorCode: Int, message: String, canRetry: Boolean) -> Unit)? = null
    var onUltraHighResolutionFailure: ((exhausted: Boolean) -> Unit)? = null
    var onRawPreviewFallback: (() -> Unit)? = null

    fun onImageRelease() {
        if (openImagesCount.decrementAndGet() == 0) {
            checkAndClosePendingReaders()
        }
    }

    private fun resolveImageReaderMaxImages(): Int = CAPTURE_READER_MAX_IMAGES

    private fun captureImageRequestCount(state: CameraState, reader: ImageReader): Int = when {
        shouldUseJpgMaxHdrCapture(state, isRawCaptureReader(reader)) && !shouldUseMultiFrameTorch(state) ->
            buildHdrBracketEvOffsets(resolveHdrBracketZeroEvFrameCount(state)).size
        state.requiresMultiFrameCaptureSequence -> state.activeMultiFrameCount
        else -> 1
    }

    private fun canAcquireImage(logPrefix: String): Boolean {
        val openImages = openImagesCount.get()
        if (openImages >= imageReaderMaxImages) {
            PLog.w(TAG, "$logPrefix ($openImages/$imageReaderMaxImages), skipping acquire")
            return false
        }
        return true
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            timestamp: Long,
            frameNumber: Long
        ) {
            super.onCaptureStarted(session, request, timestamp, frameNumber)
            if (session === captureSession && rawPreviewReader != null) {
                noteRawPreviewStarted(frameNumber, timestamp)
            }
            val tag = request.tag as? StillFlashRequestTag ?: return
            val pending = stillFlashPrecapture ?: return
            if (tag.generation == pending.generation && tag.phase == pending.phase && tag.isTrigger) {
                pending.triggerFrameNumber = frameNumber
            }
        }

        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure,
        ) {
            if (session === captureSession && rawPreviewReader != null) {
                discardFailedRawPreviewFrame(failure.frameNumber)
                if (failure.reason == CaptureFailure.REASON_ERROR && failure.wasImageCaptured()) {
                    noteRawPreviewFailure(request, failure.frameNumber, RawPreviewFailure.RESULT)
                }
            }
            val flashTag = request.tag as? StillFlashRequestTag
            if (flashTag != null) {
                val pending = stillFlashPrecapture ?: return
                if (flashTag.generation == pending.generation && flashTag.phase == pending.phase) {
                    abortStillFlashPrecapture("request failed: frame=${failure.frameNumber} reason=${failure.reason}")
                }
                return
            }
            val screenFlashTag = request.tag as? ScreenFlashRequestTag
            if (screenFlashTag != null) {
                val pending = screenFlashPrecapture ?: return
                if (screenFlashTag.generation == pending.generation && screenFlashTag.phase == pending.phase) {
                    abortScreenFlashPrecapture("request failed: frame=${failure.frameNumber} reason=${failure.reason}")
                }
                return
            }
        }

        override fun onCaptureBufferLost(
            session: CameraCaptureSession,
            request: CaptureRequest,
            target: Surface,
            frameNumber: Long,
        ) {
            if (session === captureSession && target == rawPreviewReader?.surface) {
                discardFailedRawPreviewFrame(frameNumber)
                noteRawPreviewFailure(request, frameNumber, RawPreviewFailure.BUFFER)
            }
        }

        override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) {
            if (session !== captureSession) return
            stillFlashPrecapture?.let { pending ->
                if (sequenceId == pending.triggerSequenceId || sequenceId == pending.repeatingSequenceId) {
                    abortStillFlashPrecapture("capture sequence aborted: $sequenceId")
                    return
                }
            }
            screenFlashPrecapture?.let { pending ->
                if (sequenceId == pending.triggerSequenceId || sequenceId == pending.repeatingSequenceId) {
                    abortScreenFlashPrecapture("capture sequence aborted: $sequenceId")
                    return
                }
            }
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            super.onCaptureCompleted(session, request, result)

            if (session === captureSession) {
                val physicalCameraId = activeOutputPhysicalCameraId
                    ?: result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                val cameraId = physicalCameraId ?: getActiveOpenCameraId()
                val physicalResult = physicalCameraId?.let { result.physicalCameraResults[it] }
                val externalLens = realtimeStabilizationCoordinator.externalLensStabilizationConfig
                activeOpticalCameraId = cameraId
                recordOpticalFrameInversion(result, physicalResult, externalLens.isInvertedFor(cameraId))
                if (rawPreviewReader != null) matchRawPreviewResult(result)
                if (session === captureSession && _state.value.previewFirstFrameTimestampNs == null &&
                    previewRawChannel.renderProgress?.isBenchmarkPending != true
                ) {
                    val cutover = autoYuvPreviewCutover
                    if (cutover == null || request.operationTag === cutover) {
                        result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { timestamp ->
                            cutover?.rawTimestampCutoffNs =
                                physicalResult?.get(CaptureResult.SENSOR_TIMESTAMP) ?: timestamp
                            _state.update {
                                it.copy(
                                    previewFirstFrameTimestampNs = timestamp,
                                    isPreviewActive = it.isPreviewActive || cutover != null,
                                )
                            }
                        }
                    }
                }
                if (session === captureSession) {
                    submitCurrentStabilizationResult(request, result, cameraId, physicalResult, externalLens)
                }
            }

            lastCaptureResult = result
            logVideoCaptureStats(result)
            if (session === captureSession && autoYuvPreviewCutover?.let { it.rawTimestampCutoffNs == null } != true) {
                updateEnginePreviewSource(result)
            }

            // 处理拍照状态机
            processStillFlashPrecapture(request, result)
            processScreenFlashPrecapture(request, result)
            processMultiFrameTorchWarmupState(request, result)

            // 监听对焦状态
            val afState = result.get(CaptureResult.CONTROL_AF_STATE)
            val afStateChanged = afState != null && afState != lastAfState
            if (afStateChanged) {
                lastAfState = afState
            }
            if (_state.value.isAutoFocus && _state.value.isFocusing) {
                when (afState) {
                    CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> {
                        logFocusTerminalResult(result, afState)
                        _state.value = _state.value.copy(isFocusing = false, focusSuccess = true)
                        // 只在首次锁定时记录一次，后续 AF 狩猎重新锁定不再覆盖
                        if (!_state.value.isFocusLocked && !isFocusLockedWaitingForSceneChange) {
                            recordFocusLockExposure(result)
                        }
                    }

                    CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> {
                        logFocusTerminalResult(result, afState)
                        _state.value = _state.value.copy(isFocusing = false, focusSuccess = false)
                        if (!_state.value.isFocusLocked && !isFocusLockedWaitingForSceneChange) {
                            recordFocusLockExposure(result)
                        }
                    }
                }
            }

            // 独立测光会主动改变曝光，期间保留用户选定的 AF 点，直到重新点按或解锁。
            // 其余状态在对焦后持续监测曝光变化和焦距跳变。
            if (_state.value.isAutoFocus && isFocusLockedWaitingForSceneChange && _state.value.meteringPoint == null) {
                // 对焦锁定后前几帧镜头还在微调，跳过不检测
                if (focusLockSettleFrames > 0) {
                    focusLockSettleFrames--
                } else {
                    val currentIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                    val currentExposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
                    val currentFocusDistance = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
                    var sceneChanged = false

                    // 1. 曝光变化检测
                    if (focusLockedReferenceIso > 0 && focusLockedReferenceExposureNs > 0 &&
                        currentIso > 0 && currentExposure > 0L
                    ) {
                        val refProduct = focusLockedReferenceIso.toDouble() * focusLockedReferenceExposureNs.toDouble()
                        val curProduct = currentIso.toDouble() * currentExposure.toDouble()
                        if (refProduct > 0) {
                            val ratio = if (curProduct > refProduct) curProduct / refProduct else refProduct / curProduct
                            if (ratio > SCENE_CHANGE_EXPOSURE_RATIO) {
//                                PLog.d(TAG, "scene change: exposure ratio=$ratio")
                                sceneChanged = true
                            }
                        }
                    }

                    // 2. 焦距跳变检测：逐帧跟踪，CONTINUOUS_PICTURE 模式下 AF 系统持续工作
                    //    当场景距离变化时，AF 会重新对焦导致焦距大幅跳变
                    if (focusLockedReferenceDistance > 0f && currentFocusDistance > 0f) {
                        val delta = abs(currentFocusDistance - focusLockedReferenceDistance)
                        if (delta > SCENE_CHANGE_FOCUS_DISTANCE_DELTA) {
//                            PLog.d(TAG, "scene change: focusDistance delta=$delta (ref=$focusLockedReferenceDistance, cur=$currentFocusDistance)")
                            sceneChanged = true
                        }
                    }

                    if (sceneChanged) {
                        if (isEyeTargetRecentlySeen()) {
                            // 人眼目标仍在持续更新时，以当前状态作为新的参考，避免场景变化
                            // 检测把正在跟踪的人眼区域恢复成全画面连续对焦。
                            updateFocusLockSceneReference(result)
                            sceneChangeFrameCount = 0
                        } else {
                            sceneChangeFrameCount++
                            if (sceneChangeFrameCount >= SCENE_CHANGE_CONFIRM_FRAMES) {
                                restoreContinuousAf(preserveMeteringPoint = _state.value.focusPointSource == FocusPointSource.EYE)
                            }
                        }
                    } else {
                        sceneChangeFrameCount = 0
                    }
                }
            }

            // 获取相机实际使用的参数
            val actualIso = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val actualExposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
            // 判断是否为自动曝光模式（包括所有 AE_MODE_ON 的变体）
            val isAutoExposure = aeMode == CaptureResult.CONTROL_AE_MODE_ON
                    || aeMode == CaptureResult.CONTROL_AE_MODE_ON_AUTO_FLASH
                    || aeMode == CaptureResult.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                    || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        aeMode == CaptureResult.CONTROL_AE_MODE_ON_EXTERNAL_FLASH)
            val exposureCompensation = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: 0
            if (session === captureSession && apertureSelectedCameraId == _state.value.currentCameraId) {
                updatePhysicalApertureFromResult(result)
            }
            val focusDistance = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f

            // 关键修复：只在自动曝光模式下更新 ISO 和快门速度
            // 手动模式下保持用户设置不变（因为预览使用的是限制后的曝光时间，不是用户设置的值）
            val currentState = _state.value
            val readAutoExposure = session === captureSession && isAutoExposure &&
                currentState.currentCameraId == apertureSelectedCameraId &&
                usesCameraAutoExposure(currentState)
            _state.value = currentState.copy(
                iso = if (readAutoExposure && currentState.isIsoAuto) actualIso ?: currentState.iso else currentState.iso,
                shutterSpeed = if (readAutoExposure && currentState.isShutterSpeedAuto) actualExposureTimeNs
                    ?: currentState.shutterSpeed else currentState.shutterSpeed,
                // 手动对焦保留用户目标值，避免镜头移动中的回报值改变后续拍摄和预览请求。
                focusDistance = if (_state.value.isAutoFocus) focusDistance else _state.value.focusDistance
            )
            if (session === captureSession && apertureSelectedCameraId == currentState.currentCameraId) {
                updateWhiteBalanceFromPreview(result)
            }
        }
    }

    private var lastAfState: Int? = null

    private fun logVideoCaptureStats(result: TotalCaptureResult) {
        if (_state.value.captureMode != CaptureMode.VIDEO) return
        if (!_state.value.videoRecordingState.isRecording && !videoTimingDiagnosticsEnabled) return

        val sensorTimestampNs = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val nowMs = SystemClock.elapsedRealtime()
        if (videoCaptureStatsWindowStartMs == 0L) {
            videoCaptureStatsWindowStartMs = nowMs
            videoCaptureStatsFrames = 1
            videoCaptureStatsFirstTimestampNs = sensorTimestampNs
            return
        }

        videoCaptureStatsFrames += 1
        val elapsedMs = nowMs - videoCaptureStatsWindowStartMs
        if (elapsedMs < 1000L) return

        val sensorElapsedNs =
            (sensorTimestampNs - videoCaptureStatsFirstTimestampNs).coerceAtLeast(0L)
        val callbackFps = videoCaptureStatsFrames * 1000f / elapsedMs.toFloat()
        val sensorFps = if (sensorElapsedNs > 0L && videoCaptureStatsFrames > 1) {
            (videoCaptureStatsFrames - 1) * 1_000_000_000f / sensorElapsedNs.toFloat()
        } else {
            0f
        }
        val fpsRange = result.readMetadataOrNull(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)
        PLog.i(
            TAG,
            "Video capture stats: requested=${_state.value.videoConfig.fps.fps}, " +
                "aeRange=$fpsRange, callbackFps=${"%.1f".format(callbackFps)}, " +
                "sensorFps=${"%.1f".format(sensorFps)}, preview=${_state.value.currentPreviewSize.width}x${_state.value.currentPreviewSize.height}"
        )

        videoCaptureStatsWindowStartMs = nowMs
        videoCaptureStatsFrames = 1
        videoCaptureStatsFirstTimestampNs = sensorTimestampNs
    }

    /** MGC forced flash: AE converged, AF locked when supported, AWB unrestricted. */
    private fun processStillFlashPrecapture(request: CaptureRequest, result: TotalCaptureResult) {
        val pending = stillFlashPrecapture ?: return
        val tag = request.tag as? StillFlashRequestTag ?: return
        if (tag.generation != pending.generation || tag.phase != pending.phase) return

        if (tag.isTrigger && pending.triggerFrameNumber == null) {
            pending.triggerFrameNumber = result.frameNumber
        }
        if (pending.phase != StillFlashPhase.APPLYING_SESSION) {
            val triggerFrame = pending.triggerFrameNumber ?: return
            if (result.frameNumber < triggerFrame) return
        }
        if (pending.firstResultFrameNumber == null) {
            pending.firstResultFrameNumber = result.frameNumber
        }
        pending.lastResult = result

        val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
        val afMode = result.get(CaptureResult.CONTROL_AF_MODE)
        val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
        val afState = result.get(CaptureResult.CONTROL_AF_STATE)
        PLog.d(
            TAG,
            "Still flash 3A: generation=${pending.generation} phase=${pending.phase} " +
                "frame=${result.frameNumber} trigger=${tag.isTrigger} " +
                "aeMode=$aeMode ae=$aeState afMode=$afMode af=$afState " +
                "awb=${result.get(CaptureResult.CONTROL_AWB_STATE)} " +
                "flash=${result.get(CaptureResult.FLASH_STATE)}",
        )
        when (pending.phase) {
            StillFlashPhase.APPLYING_SESSION -> {
                val flashMode = result.get(CaptureResult.FLASH_MODE)
                if (aeMode == request.get(CaptureRequest.CONTROL_AE_MODE) &&
                    afMode == pending.afMode &&
                    flashMode == request.get(CaptureRequest.FLASH_MODE)
                ) {
                    val continuousAf = pending.afMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
                        pending.afMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    submitStillFlashPhase(
                        pending,
                        if (pending.triggerAf && continuousAf) StillFlashPhase.WAITING_AF_CONVERGENCE
                        else StillFlashPhase.WAITING_AE_AF,
                    )
                    return
                }
            }
            StillFlashPhase.WAITING_AF_CONVERGENCE -> {
                // CANCEL releases any previous continuous-AF lock before starting a new sweep.
                if (afMode == pending.afMode &&
                    (afState == CaptureResult.CONTROL_AF_STATE_INACTIVE ||
                        afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                        afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED)
                ) {
                    submitStillFlashPhase(pending, StillFlashPhase.WAITING_AE_AF)
                    return
                }
            }
            StillFlashPhase.WAITING_AE_AF -> {
                // The trigger result is eligible. Like MGC's per-key listeners, retain each
                // completed condition while waiting for the other; AWB is not a prerequisite.
                // Some (e.g. LEGACY) devices never report AE state; treat null as ready like the
                // Android screen-flash guideline instead of waiting for the full timeout.
                pending.aeReady = pending.aeReady ||
                    ((aeMode == null || aeMode == request.get(CaptureRequest.CONTROL_AE_MODE)) &&
                        (aeState == null ||
                            aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                            aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED))
                pending.afReady = pending.afReady || !pending.triggerAf ||
                    (afMode == pending.afMode &&
                        (afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                            afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED))
                if (pending.aeReady && pending.afReady) {
                    completePrecapture(result, "AE converged and AF ready")
                    return
                }
            }
        }
        if (result.frameNumber - pending.firstResultFrameNumber!! > PRECAPTURE_MAX_WAIT_FRAMES) {
            onStillFlashPhaseTimeout(pending, "frame limit")
        }
    }

    private fun createPhotoPreparationRequestBuilder(device: CameraDevice): CaptureRequest.Builder {
        val previewTarget = checkNotNull(previewSurface) {
            "Preview surface unavailable for photo preparation"
        }
        return device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            // These requests use previewCallback so all their frame timestamps can be matched.
            addPreviewTargets(this, previewTarget, activeStabilizationInput != null)
        }
    }

    private fun addPreviewTargets(
        builder: CaptureRequest.Builder,
        previewTarget: Surface,
        stabilize: Boolean,
    ) {
        val rawTarget = rawPreviewReader?.surface
        rawTarget?.let(builder::addTarget)
        if (rawTarget == null || (stabilize && previewTarget !== rawTarget)) {
            builder.addTarget(previewTarget)
        }
        ultraHighResolutionCompanionReader?.surface?.let(builder::addTarget)
    }

    private fun buildStillFlashPreviewRequest(
        device: CameraDevice,
        pending: StillFlashPrecapture,
        isTrigger: Boolean,
    ): CaptureRequest {
        val triggerAe = isTrigger && pending.phase == StillFlashPhase.WAITING_AE_AF
        return createPhotoPreparationRequestBuilder(device).apply {
            applyBaseCameraSettings(
                builder = this,
                isCapture = false,
                useStillFlashAeMode = true,
                useStillFlashTrigger = triggerAe,
                currentState = checkNotNull(stillFlashCaptureState),
            )
            set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW)
            set(CaptureRequest.CONTROL_AE_LOCK, false)
            set(CaptureRequest.CONTROL_AF_MODE, pending.afMode)
            set(
                CaptureRequest.CONTROL_AF_TRIGGER,
                when {
                    !isTrigger || !pending.triggerAf -> CaptureRequest.CONTROL_AF_TRIGGER_IDLE
                    pending.phase == StillFlashPhase.WAITING_AF_CONVERGENCE -> CaptureRequest.CONTROL_AF_TRIGGER_CANCEL
                    else -> CaptureRequest.CONTROL_AF_TRIGGER_START
                },
            )
            setAePrecaptureTriggerIfSupported(
                this,
                if (triggerAe) CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START
                else CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
            )
            previewRequestBuilder?.let { preview ->
                preview.get(CaptureRequest.CONTROL_AF_REGIONS)?.let { set(CaptureRequest.CONTROL_AF_REGIONS, it) }
                preview.get(CaptureRequest.CONTROL_AE_REGIONS)?.let { set(CaptureRequest.CONTROL_AE_REGIONS, it) }
            }
            setTag(StillFlashRequestTag(pending.generation, pending.phase, isTrigger))
        }.build()
    }

    private fun submitStillFlashPhase(pending: StillFlashPrecapture, phase: StillFlashPhase) {
        if (stillFlashPrecapture !== pending) return
        val session = captureSession
        val device = cameraDevice
        val handler = cameraHandler
        if (session == null || device == null || previewSurface == null || handler == null) {
            abortStillFlashPrecapture("camera unavailable")
            return
        }
        precaptureTimeoutRunnable?.let(handler::removeCallbacks)
        pending.phase = phase
        pending.triggerFrameNumber = null
        pending.triggerSequenceId = null
        pending.repeatingSequenceId = null
        pending.firstResultFrameNumber = null
        pending.lastResult = null
        pending.aeReady = false
        pending.afReady = !pending.triggerAf
        try {
            val repeating = buildStillFlashPreviewRequest(device, pending, isTrigger = false)
            if (phase != StillFlashPhase.APPLYING_SESSION) {
                val trigger = buildStillFlashPreviewRequest(device, pending, isTrigger = true)
                pending.triggerSequenceId = session.capture(trigger, previewCallback, handler)
            }
            pending.repeatingSequenceId = session.setRepeatingRequest(repeating, previewCallback, handler)
            val timeout = Runnable {
                if (stillFlashPrecapture === pending && pending.phase == phase) {
                    onStillFlashPhaseTimeout(pending, "time limit")
                }
            }
            precaptureTimeoutRunnable = timeout
            handler.postDelayed(timeout, PRECAPTURE_TIMEOUT_MS)
            PLog.i(TAG, "Still flash phase submitted: generation=${pending.generation} phase=$phase " +
                "afMode=${pending.afMode} triggerAf=${pending.triggerAf} " +
                "aeMode=${repeating.get(CaptureRequest.CONTROL_AE_MODE)} " +
                "stabilizationTarget=${shouldUseAlgorithmicStabilization()}")
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to submit still flash phase $phase", e)
            abortStillFlashPrecapture("phase submission failed: $phase")
        }
    }

    private fun onStillFlashPhaseTimeout(pending: StillFlashPrecapture, reason: String) {
        PLog.w(TAG, "Still flash wait expired: generation=${pending.generation} phase=${pending.phase} " +
            "reason=$reason aeReady=${pending.aeReady} afReady=${pending.afReady}")
        if (pending.lastResult == null) {
            abortStillFlashPrecapture("no capture results for ${pending.phase}")
            return
        }
        when (pending.phase) {
            StillFlashPhase.APPLYING_SESSION -> abortStillFlashPrecapture("flash session did not apply")
            StillFlashPhase.WAITING_AF_CONVERGENCE -> submitStillFlashPhase(pending, StillFlashPhase.WAITING_AE_AF)
            StillFlashPhase.WAITING_AE_AF -> completePrecapture(pending.lastResult, reason)
        }
    }

    private fun abortStillFlashPrecapture(reason: String) {
        PLog.e(TAG, "Still flash preparation failed: $reason")
        // The reserved shot has not been submitted; resetPreviewAfterCapture fails it and
        // releases its buffers, AF ownership and pending capture references together.
        resetPreviewAfterCapture()
    }

    /**
     * CameraX does not wait for an AF lock when continuous AF, manual focus, or an unknown AF
     * mode is active. For a one-shot AF mode it waits for one of the terminal AF states.
     */
    private fun isTorchWarmupAfReady(result: CaptureResult): Boolean {
        val afMode = result.get(CaptureResult.CONTROL_AF_MODE)
        if (afMode == null ||
            afMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
            afMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO ||
            afMode == CaptureRequest.CONTROL_AF_MODE_OFF
        ) {
            return true
        }

        return when (result.get(CaptureResult.CONTROL_AF_STATE)) {
            CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED,
            CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED,
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED,
            CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> true

            else -> false
        }
    }

    private fun completePrecapture(result: CaptureResult?, reason: String) {
        val pending = stillFlashPrecapture ?: return
        pendingCaptureBaseExposureResult = result ?: pendingCaptureBaseExposureResult
        clearPrecaptureTracking()
        PLog.i(
            TAG,
            "Precapture complete: generation=${pending.generation}, reason=$reason, " +
                "aeReady=${pending.aeReady} afReady=${pending.afReady} " +
                "ae=${result?.get(CaptureResult.CONTROL_AE_STATE)} " +
                "af=${result?.get(CaptureResult.CONTROL_AF_STATE)} " +
                "iso=${result?.get(CaptureResult.SENSOR_SENSITIVITY)} " +
                "shutter=${result?.get(CaptureResult.SENSOR_EXPOSURE_TIME)}",
        )
        runCaptureSequence()
    }

    private fun clearPrecaptureTracking() {
        precaptureTimeoutRunnable?.let { cameraHandler?.removeCallbacks(it) }
        precaptureTimeoutRunnable = null
        stillFlashPrecapture = null
    }

    private fun processMultiFrameTorchWarmupState(
        request: CaptureRequest,
        result: TotalCaptureResult,
    ) {
        val tag = request.tag as? MultiFrameTorchWarmupRequestTag ?: return
        if (tag.generation != activeMultiFrameTorchWarmupGeneration) return

        lastMultiFrameTorchWarmupResult = result
        if (tag.isAePrecaptureTrigger) {
            multiFrameTorchWarmupTriggerResultSeen = true
            return
        }

        if (multiFrameTorchWarmupNeedsAePrecapture &&
            !multiFrameTorchWarmupPrecaptureSubmitted
        ) {
            if (isTorchSessionUpdateApplied(request, result)) {
                submitMultiFrameTorchWarmupPrecapture(tag.generation)
            }
            return
        }

        if (multiFrameTorchWarmupNeedsAePrecapture &&
            !multiFrameTorchWarmupTriggerResultSeen
        ) {
            return
        }

        if (isTorchWarmup3aReady(result)) {
            completeMultiFrameTorchWarmup(result, "torch and 3A ready")
        }
    }

    private fun isTorchSessionUpdateApplied(
        request: CaptureRequest,
        result: TotalCaptureResult,
    ): Boolean {
        val requestedAeMode = request.get(CaptureRequest.CONTROL_AE_MODE)
        val appliedAeMode = result.get(CaptureResult.CONTROL_AE_MODE)
        val requestedFlashMode = request.get(CaptureRequest.FLASH_MODE)
        val appliedFlashMode = result.get(CaptureResult.FLASH_MODE)
        return (appliedAeMode == null || appliedAeMode == requestedAeMode) &&
            (appliedFlashMode == null || appliedFlashMode == requestedFlashMode)
    }

    private fun submitMultiFrameTorchWarmupPrecapture(generation: Long) {
        if (multiFrameTorchWarmupPrecaptureSubmitted) return

        val session = captureSession
        val device = cameraDevice
        val handler = cameraHandler
        if (session == null || device == null || previewSurface == null || handler == null) {
            completeMultiFrameTorchWarmup(lastMultiFrameTorchWarmupResult, "torch precapture unavailable")
            return
        }

        try {
            val triggerRequest = createPhotoPreparationRequestBuilder(device).apply {
                set(
                    CaptureRequest.CONTROL_CAPTURE_INTENT,
                    CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW
                )
                applyBaseCameraSettings(this, isCapture = false)
                if (usesCameraAutoExposure(_state.value)) {
                    set(
                        CaptureRequest.CONTROL_AE_MODE,
                        resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
                    )
                }
                set(CaptureRequest.CONTROL_AE_LOCK, false)
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                setAePrecaptureTriggerIfSupported(
                    this,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START,
                )
                setTag(
                    MultiFrameTorchWarmupRequestTag(
                        generation = generation,
                        isAePrecaptureTrigger = true,
                    )
                )
            }.build()

            multiFrameTorchWarmupPrecaptureSubmitted = true
            session.capture(triggerRequest, previewCallback, handler)
            PLog.d(
                TAG,
                "Multi-frame torch precapture submitted: generation=$generation, " +
                    "aeMode=${triggerRequest.get(CaptureRequest.CONTROL_AE_MODE)}, " +
                    "stabilizationTarget=${shouldUseAlgorithmicStabilization()}"
            )
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to submit multi-frame torch precapture", e)
            completeMultiFrameTorchWarmup(lastMultiFrameTorchWarmupResult, "torch precapture submission failed")
        }
    }

    private fun isTorchWarmup3aReady(result: CaptureResult): Boolean {
        val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
        val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
        val aeReady = aeMode == CaptureResult.CONTROL_AE_MODE_OFF ||
            aeState == null ||
            aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
            aeState == CaptureResult.CONTROL_AE_STATE_LOCKED
        val awbState = result.get(CaptureResult.CONTROL_AWB_STATE)
        val awbReady = result.get(CaptureResult.CONTROL_AWB_MODE) == CaptureResult.CONTROL_AWB_MODE_OFF ||
            awbState == null ||
            awbState == CaptureResult.CONTROL_AWB_STATE_CONVERGED
        return aeReady && awbReady && isTorchWarmupAfReady(result)
    }

    private fun completeMultiFrameTorchWarmup(
        result: TotalCaptureResult?,
        reason: String,
    ) {
        val generation = activeMultiFrameTorchWarmupGeneration
        if (generation == 0L) return

        val onReady = pendingMultiFrameTorchWarmupAction
        clearMultiFrameTorchWarmupTracking()
        PLog.i(
            TAG,
            "Multi-frame torch warm-up complete: generation=$generation, reason=$reason, " +
                "aeState=${result?.get(CaptureResult.CONTROL_AE_STATE)}, " +
                "flashState=${result?.get(CaptureResult.FLASH_STATE)}, " +
                "iso=${result?.get(CaptureResult.SENSOR_SENSITIVITY)}, " +
                "shutter=${result?.get(CaptureResult.SENSOR_EXPOSURE_TIME)}"
        )
        onReady?.invoke(result)
    }

    private fun clearMultiFrameTorchWarmupTracking() {
        multiFrameTorchWarmupTimeoutRunnable?.let { cameraHandler?.removeCallbacks(it) }
        multiFrameTorchWarmupTimeoutRunnable = null
        activeMultiFrameTorchWarmupGeneration = 0L
        lastMultiFrameTorchWarmupResult = null
        pendingMultiFrameTorchWarmupAction = null
        multiFrameTorchWarmupNeedsAePrecapture = false
        multiFrameTorchWarmupPrecaptureSubmitted = false
        multiFrameTorchWarmupTriggerResultSeen = false
    }

    private fun abortMultiFrameTorchWarmup(reason: String, error: Throwable? = null) {
        if (error != null) {
            PLog.e(TAG, "Multi-frame torch warm-up failed: $reason", error)
        } else {
            PLog.e(TAG, "Multi-frame torch warm-up failed: $reason")
        }
        clearMultiFrameTorchWarmupTracking()
        pendingCaptureDevice = null
        pendingCaptureReader = null
        pendingCaptureBaseExposureResult = null
        burstCapturing = false
        pendingContinuousBurstCapture?.let {
            failPhotoCapture(it, "continuous burst preparation cancelled")
        }
        pendingContinuousBurstCapture = null
        isMultiFrameTorchCaptureActive = false
        isContinuousBurstTorchActive = false
        _state.value = _state.value.copy(isCapturing = false, burstCapturing = false)
        resetPreviewAfterCapture()
    }

    /**
     * 运行最终的拍照序列
     */
    private fun runCaptureSequence() {
        val device = pendingCaptureDevice
        val reader = pendingCaptureReader
        val baseExposureResult = pendingCaptureBaseExposureResult
        if (device != null && reader != null) {
            performCapture(device, reader, baseExposureResult)
        }
        // 清理缓存的数据
        pendingCaptureDevice = null
        pendingCaptureReader = null
        pendingCaptureBaseExposureResult = null
    }

    /**
     * 多帧模式不能连续触发单次主闪。先用持续补光让 AE 收敛，再保持补光完成整组拍摄。
     */
    private fun runMultiFrameTorchWarmupSequence(
        onReady: (TotalCaptureResult?) -> Unit,
    ) {
        val session = captureSession
        val device = cameraDevice
        val handler = cameraHandler
        if (session == null || device == null || previewSurface == null || handler == null) {
            abortMultiFrameTorchWarmup("camera session unavailable")
            return
        }

        val generation = ++multiFrameTorchWarmupGeneration
        activeMultiFrameTorchWarmupGeneration = generation
        lastMultiFrameTorchWarmupResult = null
        pendingMultiFrameTorchWarmupAction = onReady
        multiFrameTorchWarmupPrecaptureSubmitted = false
        multiFrameTorchWarmupTriggerResultSeen = false

        try {
            val torchRequestBuilder = createPhotoPreparationRequestBuilder(device).apply {
                set(
                    CaptureRequest.CONTROL_CAPTURE_INTENT,
                    CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW
                )
                applyBaseCameraSettings(this, isCapture = false)
                if (usesCameraAutoExposure(_state.value)) {
                    set(
                        CaptureRequest.CONTROL_AE_MODE,
                        resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
                    )
                }
                set(CaptureRequest.CONTROL_AE_LOCK, false)
                set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                setAePrecaptureTriggerIfSupported(
                    this,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
                )
                setTag(MultiFrameTorchWarmupRequestTag(generation))
            }
            val torchRequest = torchRequestBuilder.build()

            previewModifiedForCapture = true
            session.setRepeatingRequest(torchRequest, previewCallback, handler)
            multiFrameTorchWarmupNeedsAePrecapture = usesCameraAutoExposure(_state.value) &&
                torchRequest.get(CaptureRequest.CONTROL_AE_MODE) != CaptureRequest.CONTROL_AE_MODE_OFF &&
                isAePrecaptureSupported()
            val timeout = Runnable {
                if (activeMultiFrameTorchWarmupGeneration != generation) return@Runnable
                val latestResult = lastMultiFrameTorchWarmupResult
                PLog.w(
                    TAG,
                    "Multi-frame torch warm-up timeout: generation=$generation, " +
                        "aeState=${latestResult?.get(CaptureResult.CONTROL_AE_STATE)}, " +
                        "flashState=${latestResult?.get(CaptureResult.FLASH_STATE)}"
                )
                completeMultiFrameTorchWarmup(latestResult, "timeout")
            }
            multiFrameTorchWarmupTimeoutRunnable = timeout
            handler.postDelayed(timeout, MULTI_FRAME_TORCH_WARMUP_TIMEOUT_MS)
            PLog.i(
                TAG,
                "Multi-frame torch warm-up started: generation=$generation, " +
                    "aeMode=${torchRequest.get(CaptureRequest.CONTROL_AE_MODE)}, " +
                    "flashMode=${torchRequest.get(CaptureRequest.FLASH_MODE)}, " +
                    "stabilizationTarget=${shouldUseAlgorithmicStabilization()}"
            )
        } catch (e: Exception) {
            abortMultiFrameTorchWarmup("request submission", e)
        }
    }

    /**
     * 运行预取序列（预闪）
     */
    private fun runPrecaptureSequence() {
        val state = activePhotoCapture?.state ?: _state.value
        stillFlashCaptureState = state
        val afMode = if (state.isAutoFocus) {
            previewRequestBuilder?.get(CaptureRequest.CONTROL_AF_MODE)
                ?: resolveAutoFocusMode(state.captureMode)
        } else {
            CaptureRequest.CONTROL_AF_MODE_OFF
        }
        val triggerAf = state.isAutoFocus && supportsAfTrigger(afMode) &&
            isCaptureRequestKeyAvailable(CaptureRequest.CONTROL_AF_TRIGGER.name)
        val pending = StillFlashPrecapture(++precaptureGeneration, afMode, triggerAf)
        stillFlashPrecapture = pending
        stillFlashAfMode = afMode
        stillFlashFocusDistance = if (afMode == CaptureRequest.CONTROL_AF_MODE_OFF) {
            previewRequestBuilder?.get(CaptureRequest.LENS_FOCUS_DISTANCE)
                ?: resolveValidFocusDistance(pendingCaptureBaseExposureResult, state)
        } else {
            null
        }
        isCaptureFocusFrozen = true
        previewModifiedForCapture = true
        submitStillFlashPhase(pending, StillFlashPhase.APPLYING_SESSION)
    }

    private fun isExternalFlashAeModeSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON_EXTERNAL_FLASH)

    private fun shouldUseScreenFlash(state: CameraState): Boolean =
        cachedLensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
            !isFlashSupported &&
            state.captureMode.isPhoto &&
            state.flashMode == CameraMetadata.FLASH_MODE_SINGLE

    /**
     * 屏幕闪烁 UI（白色叠加层 + 最大亮度）已渲染完成后由 UI 回调通知，推进 Camera2 预拍与拍摄流程。
     */
    fun onScreenFlashUiApplied(requestId: Long) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { onScreenFlashUiApplied(requestId) }
            return
        }
        val pending = screenFlashPrecapture ?: return
        if (pending.generation != requestId || pending.phase != ScreenFlashPhase.WAITING_UI_APPLIED) {
            return
        }
        screenFlashTimeoutRunnable?.let { handler?.removeCallbacks(it) }
        screenFlashTimeoutRunnable = null
        PLog.d(TAG, "Screen flash UI applied: generation=$requestId")
        advanceScreenFlashAfterUiApplied(pending)
    }

    private fun runScreenFlashSequence(
        state: CameraState,
        onReady: (TotalCaptureResult?) -> Unit,
    ) {
        val session = captureSession
        val device = cameraDevice
        val handler = cameraHandler
        if (session == null || device == null || previewSurface == null || handler == null) {
            abortScreenFlashPrecapture("camera session unavailable")
            return
        }

        val generation = ++screenFlashGeneration
        val usesAutoExposure = usesCameraAutoExposure(state)
        val useExternalFlashAeMode = usesAutoExposure && isExternalFlashAeModeSupported()
        val triggerAePrecapture = usesAutoExposure && isAePrecaptureSupported()
        val pending = ScreenFlashPrecapture(
            generation = generation,
            state = state,
            usesAutoExposure = usesAutoExposure,
            useExternalFlashAeMode = useExternalFlashAeMode,
            triggerAePrecapture = triggerAePrecapture,
            onReady = onReady,
        )
        screenFlashPrecapture = pending
        screenFlashCaptureState = state
        isScreenFlashCaptureActive = true
        screenFlashUsedAePrecapture = false
        previewModifiedForCapture = true

        _state.update {
            it.copy(
                isScreenFlashActive = true,
                screenFlashRequestId = generation,
            )
        }

        val uiTimeout = Runnable {
            if (screenFlashPrecapture === pending && pending.phase == ScreenFlashPhase.WAITING_UI_APPLIED) {
                PLog.w(TAG, "Screen flash UI apply timed out: generation=$generation, proceeding")
                advanceScreenFlashAfterUiApplied(pending)
            }
        }
        screenFlashTimeoutRunnable = uiTimeout
        handler.postDelayed(uiTimeout, SCREEN_FLASH_UI_APPLY_TIMEOUT_MS)
        PLog.i(
            TAG,
            "Screen flash sequence started: generation=$generation, " +
                "usesAutoExposure=$usesAutoExposure, " +
                "externalFlashAeMode=$useExternalFlashAeMode, " +
                "aePrecapture=$triggerAePrecapture",
        )
    }

    private fun advanceScreenFlashAfterUiApplied(pending: ScreenFlashPrecapture) {
        if (screenFlashPrecapture !== pending) return
        if (!pending.usesAutoExposure) {
            completeScreenFlashPrecapture(lastCaptureResult, "manual exposure UI ready")
            return
        }
        val nextPhase = if (pending.useExternalFlashAeMode) {
            ScreenFlashPhase.APPLYING_EXTERNAL_FLASH_AE_MODE
        } else {
            ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE
        }
        submitScreenFlashPhase(pending, nextPhase)
    }

    private fun buildScreenFlashPreviewRequest(
        device: CameraDevice,
        pending: ScreenFlashPrecapture,
        isTrigger: Boolean,
    ): CaptureRequest {
        val triggerAe = isTrigger &&
            pending.phase == ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE &&
            pending.triggerAePrecapture
        return createPhotoPreparationRequestBuilder(device).apply {
            applyBaseCameraSettings(
                builder = this,
                isCapture = false,
                currentState = pending.state,
            )
            set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW)
            if (pending.usesAutoExposure) {
                set(
                    CaptureRequest.CONTROL_AE_MODE,
                    if (pending.useExternalFlashAeMode) {
                        CaptureRequest.CONTROL_AE_MODE_ON_EXTERNAL_FLASH
                    } else {
                        resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
                    },
                )
                set(CaptureRequest.CONTROL_AE_LOCK, false)
            }
            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            setAePrecaptureTriggerIfSupported(
                this,
                if (triggerAe) {
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START
                } else {
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE
                },
            )
            previewRequestBuilder?.let { preview ->
                preview.get(CaptureRequest.CONTROL_AF_MODE)?.let { set(CaptureRequest.CONTROL_AF_MODE, it) }
                preview.get(CaptureRequest.LENS_FOCUS_DISTANCE)?.let { set(CaptureRequest.LENS_FOCUS_DISTANCE, it) }
                preview.get(CaptureRequest.CONTROL_AF_REGIONS)?.let { set(CaptureRequest.CONTROL_AF_REGIONS, it) }
                preview.get(CaptureRequest.CONTROL_AE_REGIONS)?.let { set(CaptureRequest.CONTROL_AE_REGIONS, it) }
            }
            setTag(ScreenFlashRequestTag(pending.generation, pending.phase, isTrigger))
        }.build()
    }

    private fun submitScreenFlashPhase(pending: ScreenFlashPrecapture, phase: ScreenFlashPhase) {
        if (screenFlashPrecapture !== pending) return
        val session = captureSession
        val device = cameraDevice
        val handler = cameraHandler
        if (session == null || device == null || previewSurface == null || handler == null) {
            abortScreenFlashPrecapture("camera unavailable")
            return
        }
        screenFlashTimeoutRunnable?.let(handler::removeCallbacks)
        screenFlashTimeoutRunnable = null
        pending.phase = phase
        pending.triggerCompleted = false
        pending.triggerFrameNumber = null
        pending.triggerSequenceId = null
        pending.repeatingSequenceId = null
        pending.firstResultFrameNumber = null
        pending.lastResult = null
        try {
            val repeating = buildScreenFlashPreviewRequest(device, pending, isTrigger = false)
            pending.repeatingSequenceId = session.setRepeatingRequest(repeating, previewCallback, handler)
            if (phase == ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE && pending.triggerAePrecapture) {
                val trigger = buildScreenFlashPreviewRequest(device, pending, isTrigger = true)
                pending.triggerSequenceId = session.capture(trigger, previewCallback, handler)
                screenFlashUsedAePrecapture = true
            }
            val timeoutMs = when (phase) {
                ScreenFlashPhase.APPLYING_EXTERNAL_FLASH_AE_MODE -> SCREEN_FLASH_AE_MODE_TIMEOUT_MS
                else -> SCREEN_FLASH_CONVERGENCE_TIMEOUT_MS
            }
            val timeout = Runnable {
                if (screenFlashPrecapture === pending && pending.phase == phase) {
                    onScreenFlashPhaseTimeout(pending, "time limit")
                }
            }
            screenFlashTimeoutRunnable = timeout
            handler.postDelayed(timeout, timeoutMs)
            PLog.i(
                TAG,
                "Screen flash phase submitted: generation=${pending.generation} phase=$phase " +
                    "aeMode=${repeating.get(CaptureRequest.CONTROL_AE_MODE)} " +
                    "triggerAe=${phase == ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE && pending.triggerAePrecapture}",
            )
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to submit screen flash phase $phase", e)
            abortScreenFlashPrecapture("phase submission failed: $phase")
        }
    }

    private fun processScreenFlashPrecapture(request: CaptureRequest, result: TotalCaptureResult) {
        val pending = screenFlashPrecapture ?: return
        val tag = request.tag as? ScreenFlashRequestTag ?: return
        if (tag.generation != pending.generation || tag.phase != pending.phase) return

        val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
        val aeState = result.get(CaptureResult.CONTROL_AE_STATE)
        val awbMode = result.get(CaptureResult.CONTROL_AWB_MODE)
        val awbState = result.get(CaptureResult.CONTROL_AWB_STATE)
        PLog.d(
            TAG,
            "Screen flash 3A: generation=${pending.generation} phase=${pending.phase} " +
                "frame=${result.frameNumber} trigger=${tag.isTrigger} " +
                "aeMode=$aeMode ae=$aeState awbMode=$awbMode awb=$awbState",
        )

        when (pending.phase) {
            ScreenFlashPhase.WAITING_UI_APPLIED -> return

            ScreenFlashPhase.APPLYING_EXTERNAL_FLASH_AE_MODE -> {
                if (pending.firstResultFrameNumber == null) {
                    pending.firstResultFrameNumber = result.frameNumber
                }
                pending.lastResult = result
                if (aeMode == CaptureRequest.CONTROL_AE_MODE_ON_EXTERNAL_FLASH) {
                    submitScreenFlashPhase(pending, ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE)
                    return
                }
                if (result.frameNumber - pending.firstResultFrameNumber!! > PRECAPTURE_MAX_WAIT_FRAMES) {
                    onScreenFlashPhaseTimeout(pending, "frame limit")
                }
            }

            ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE -> {
                if (tag.isTrigger) {
                    pending.triggerCompleted = true
                    pending.triggerFrameNumber = result.frameNumber
                    pending.lastResult = result
                    return
                }
                if (pending.triggerAePrecapture) {
                    val triggerFrame = pending.triggerFrameNumber
                    if (!pending.triggerCompleted || triggerFrame == null || result.frameNumber <= triggerFrame) {
                        return
                    }
                }
                if (pending.firstResultFrameNumber == null) {
                    pending.firstResultFrameNumber = result.frameNumber
                }
                pending.lastResult = result

                val isAeReady = aeState == null ||
                    aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                    aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                val isAwbReady = awbMode == CaptureResult.CONTROL_AWB_MODE_OFF ||
                    pending.state.awbMode == CameraMetadata.CONTROL_AWB_MODE_OFF ||
                    awbState == null ||
                    awbState == CaptureResult.CONTROL_AWB_STATE_CONVERGED

                if (isAeReady && isAwbReady) {
                    completeScreenFlashPrecapture(result, "AE and AWB converged")
                    return
                }
                if (result.frameNumber - pending.firstResultFrameNumber!! > PRECAPTURE_MAX_WAIT_FRAMES) {
                    onScreenFlashPhaseTimeout(pending, "frame limit")
                }
            }
        }
    }

    private fun onScreenFlashPhaseTimeout(pending: ScreenFlashPrecapture, reason: String) {
        PLog.w(
            TAG,
            "Screen flash wait expired: generation=${pending.generation} phase=${pending.phase} " +
                "reason=$reason triggerCompleted=${pending.triggerCompleted}",
        )
        when (pending.phase) {
            ScreenFlashPhase.WAITING_UI_APPLIED -> advanceScreenFlashAfterUiApplied(pending)
            ScreenFlashPhase.APPLYING_EXTERNAL_FLASH_AE_MODE -> {
                if (pending.lastResult == null) {
                    abortScreenFlashPrecapture("no capture results while applying external flash AE mode")
                } else {
                    submitScreenFlashPhase(pending, ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE)
                }
            }
            ScreenFlashPhase.WAITING_PRECAPTURE_CONVERGENCE -> {
                completeScreenFlashPrecapture(pending.lastResult ?: lastCaptureResult, reason)
            }
        }
    }

    private fun completeScreenFlashPrecapture(result: TotalCaptureResult?, reason: String) {
        val pending = screenFlashPrecapture ?: return
        clearScreenFlashTracking()
        PLog.i(
            TAG,
            "Screen flash precapture complete: generation=${pending.generation}, reason=$reason, " +
                "aeMode=${result?.get(CaptureResult.CONTROL_AE_MODE)}, " +
                "ae=${result?.get(CaptureResult.CONTROL_AE_STATE)}, " +
                "awb=${result?.get(CaptureResult.CONTROL_AWB_STATE)}, " +
                "iso=${result?.get(CaptureResult.SENSOR_SENSITIVITY)}, " +
                "shutter=${result?.get(CaptureResult.SENSOR_EXPOSURE_TIME)}",
        )
        pending.onReady(result)
    }

    private fun clearScreenFlashTracking() {
        screenFlashTimeoutRunnable?.let { cameraHandler?.removeCallbacks(it) }
        screenFlashTimeoutRunnable = null
        screenFlashPrecapture = null
    }

    private fun clearScreenFlashUiState() {
        _state.update {
            if (it.isScreenFlashActive || it.screenFlashRequestId != 0L) {
                it.copy(isScreenFlashActive = false, screenFlashRequestId = 0L)
            } else {
                it
            }
        }
    }

    private fun abortScreenFlashPrecapture(reason: String) {
        PLog.e(TAG, "Screen flash preparation failed: $reason")
        if (pendingContinuousBurstCapture != null) {
            burstCapturing = false
            _state.update { it.copy(burstCapturing = false, isCapturing = false) }
        }
        resetPreviewAfterCapture()
    }

    // ==================== 初始化 ====================

    /**
     * 初始化相机
     */
    fun initialize() {
        PLog.i(TAG, "初始化相机控制器")
        startBackgroundThread()
    }

    private suspend fun runOnCameraThread(action: () -> Boolean): Boolean =
        suspendCancellableCoroutine { continuation ->
            val handler = cameraHandler
            if (handler == null) {
                continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            handler.post {
                val result = action()
                if (continuation.isActive) continuation.resume(result)
            }
        }

    /**
     * 在首次打开前完成相机发现，让调用方可以先确定最终镜头和倍率。
     */
    suspend fun prepareCameras(): Boolean = runOnCameraThread {
        if (_state.value.availableCameras.isNotEmpty()) {
            return@runOnCameraThread true
        }
        try {
            discoverCameras()
            if (_state.value.availableCameras.isEmpty()) {
                handleCameraOpenFailure(
                    cameraId = "",
                    errorCode = ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE,
                    message = "未发现可用摄像头",
                    error = IllegalStateException("Camera discovery returned no available camera"),
                )
                false
            } else {
                true
            }
        } catch (error: Exception) {
            handleCameraOpenFailure(
                cameraId = "",
                errorCode = ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE,
                message = "摄像头列表加载失败",
                error = error,
            )
            false
        }
    }

    /**
     * 在创建预览 Surface 前确定最终尺寸，避免首次打开过程中因尺寸变化重建 Surface。
     */
    suspend fun preparePreviewSize(): Boolean = runOnCameraThread {
        try {
            val state = _state.value
            val selectedCamera = state.getCurrentCameraInfo()
            val cameraId = selectedCamera?.getOpenCameraId()
                ?: state.currentCameraId
            if (cameraId.isEmpty()) {
                false
            } else {
                val physicalId = resolveRequestedPhysicalCameraId(state, selectedCamera)
                val characteristics = physicalId
                    ?.let { getCameraCharacteristicsOrNull(it, "prepare preview size") }
                    ?: getCameraCharacteristicsCached(cameraId)
                val previewSize = when (state.captureMode) {
                    CaptureMode.PHOTO, CaptureMode.PORTRAIT -> CameraUtils.getFixedPreviewSize(
                        characteristics,
                        state.aspectRatio,
                        preferredSize = state.photoPreviewResolutions[state.currentCameraId],
                    )
                    CaptureMode.VIDEO -> {
                        availableTonemapModes = characteristics.get(
                            CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES
                        ) ?: intArrayOf()
                        availableVideoStabilizationModes = characteristics.get(
                            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
                        ) ?: intArrayOf()
                        availableOpticalStabilizationModes = characteristics.get(
                            CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION
                        ) ?: intArrayOf()
                        isFlashSupported = characteristics.get(
                            CameraCharacteristics.FLASH_INFO_AVAILABLE
                        ) ?: false
                        refreshVideoCapabilities(characteristics)
                    }
                }
                _state.update { it.copy(currentPreviewSize = previewSize) }
                true
            }
        } catch (error: Exception) {
            handleCameraOpenFailure(
                cameraId = _state.value.currentCameraId,
                errorCode = ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE,
                message = "相机特性不可用",
                error = error,
            )
            false
        }
    }

    private fun startBackgroundThread() {
        cameraThread = HandlerThread("CameraBackground").also { it.start() }
        cameraHandler = Handler(cameraThread!!.looper)
    }

    private fun stopBackgroundThread() {
        cameraThread?.quitSafely()
        try {
            cameraThread?.join()
            cameraThread = null
            cameraHandler = null
        } catch (e: InterruptedException) {
            PLog.e(TAG, "Error stopping background thread", e)
        }
    }

    /**
     * 发现所有可用摄像头（包括隐藏摄像头）
     */
    private fun discoverCameras(preferredCameraId: String? = null) {
        val cameras = cameraDiscovery.discoverAllCameras()

        PLog.d(TAG, "Discovered ${cameras.size} cameras:")
        PLog.d(TAG, "发现 ${cameras.size} 个摄像头")
        cameras.forEach { cam ->
            PLog.d(
                TAG,
                "  - ${cam.cameraId}: ${cam.lensType}, intrinsicZoom=${cam.intrinsicZoomRatio}, " +
                        "displayZoom=${cam.displayIntrinsicZoomRatio}"
            )
            PLog.d(
                TAG,
                "摄像头: ${cam.cameraId}, 类型: ${cam.lensType}, 变焦: ${cam.displayIntrinsicZoomRatio}, " +
                        "提交倍率基准: ${cam.intrinsicZoomRatio}"
            )
        }

        val preferredCamera = cameras.firstOrNull { it.cameraId == preferredCameraId }
        val defaultCamera = cameras.firstOrNull { it.lensType == LensType.BACK_MAIN }
            ?: cameras.firstOrNull { it.lensFacing == CameraCharacteristics.LENS_FACING_BACK }
            ?: cameras.firstOrNull()

        _state.update { state ->
            val discovered = state.copy(availableCameras = cameras)
            when {
                preferredCamera != null -> discovered.withSelectedCamera(preferredCamera, state.zoomRatio)
                defaultCamera == null -> discovered.withoutPhysicalAperture().copy(
                    currentCameraId = "",
                    currentLensType = LensType.BACK_MAIN,
                )
                state.captureMode == CaptureMode.PORTRAIT -> discovered
                    .withSelectedCamera(defaultCamera, state.zoomRatio)
                    .withPortraitDefaultLens(defaultCamera.lensFacing)
                else -> discovered.withSelectedCamera(defaultCamera, state.zoomRatio)
            }
        }
        val selected = _state.value
        PLog.i(
            TAG,
            "选择默认摄像头: ${selected.currentCameraId}, 类型: ${selected.currentLensType}, zoom=${selected.zoomRatio}"
        )
    }

    fun refreshCameraList() {
        PLog.i(TAG, "刷新摄像头列表")
        val currentCameraId = _state.value.currentCameraId
        cameraDiscovery.clearCache()
        discoverCameras(preferredCameraId = currentCameraId.takeIf { it.isNotEmpty() })
    }

    private fun getCurrentOpenCameraId(): String {
        val state = _state.value
        return state.getCurrentCameraInfo()?.getOpenCameraId() ?: state.currentCameraId
    }

    private fun getActiveOpenCameraId(): String {
        return activeOpenCameraId.takeIf { it.isNotEmpty() } ?: getCurrentOpenCameraId()
    }

    private fun getCameraCharacteristicsCached(cameraId: String): CameraCharacteristics {
        require(cameraId.isNotEmpty()) { "cameraId must not be empty" }
        cachedCharacteristics?.let { characteristics ->
            if (cachedCharacteristicsCameraId == cameraId) {
                return characteristics
            }
        }
        cameraCharacteristicsCache[cameraId]?.let { return it }
        return cameraManager.getCameraCharacteristics(cameraId).also {
            it.associateMetadataCameraId(cameraId)
            cameraCharacteristicsCache[cameraId] = it
        }
    }

    private fun getCameraCharacteristicsOrNull(cameraId: String, reason: String): CameraCharacteristics? {
        if (cameraId.isEmpty()) return null
        return try {
            getCameraCharacteristicsCached(cameraId)
        } catch (e: Exception) {
            PLog.v(TAG, "Failed to load characteristics for camera $cameraId during $reason: ${e.message}")
            null
        }
    }

    private fun cacheActiveCameraCharacteristics(
        cameraId: String,
        characteristics: CameraCharacteristics
    ) {
        cachedCharacteristics = characteristics
        cachedCharacteristicsCameraId = cameraId
        cameraCharacteristicsCache[cameraId] = characteristics
    }

    private fun getActiveOpenCameraCharacteristics(): CameraCharacteristics? {
        val openCameraId = getActiveOpenCameraId()
        return getCameraCharacteristicsOrNull(openCameraId, "active open camera")
    }

    private fun clearCameraCapabilityCache() {
        clearEnginePreviewSession()
        cachedCharacteristics = null
        cachedCharacteristicsCameraId = ""
        activeOpenCameraId = ""
        activeOutputPhysicalCameraId = null
        activeOpticalCameraId = null
        synchronized(opticalFrameInversions) {
            opticalFrameInversions.clear()
            hasOpticalInversionHistory = false
        }
        apertureCameraId = null
        apertureSelectedCameraId = ""
        lensAperture = LensApertureCapabilities()
        defaultPreviewAperture = null
        _state.update { it.withoutPhysicalAperture() }
        cachedSensorOrientation = 0
        cachedLensFacing = CameraCharacteristics.LENS_FACING_BACK
        cachedHardwareLevel = CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED
        isManualSensorSupported = false
        isManualPostProcessingSupported = false
        isFlashSupported = false
        maxAfRegions = 0
        maxAeRegions = 0
        availableAfModes = intArrayOf()
        availableAeModes = intArrayOf()
        availableAwbModes = intArrayOf()
        availableEdgeModes = intArrayOf()
        availableNoiseReductionModes = intArrayOf()
        availableTonemapModes = intArrayOf()
        availableColorCorrectionAberrationModes = intArrayOf()
        availableHotPixelModes = intArrayOf()
        availableShadingModes = intArrayOf()
        availableDistortionCorrectionModes = intArrayOf()
        availableVideoStabilizationModes = intArrayOf()
        availableOpticalStabilizationModes = intArrayOf()
        availableLensShadingMapModes = intArrayOf()
        availableFaceDetectModes = intArrayOf()
        maxFaceCount = 0
        faceDetectMode = CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
        availableColorCorrectionModes = intArrayOf()
        cctWhiteBalanceRange = null
        whiteBalanceCameraId = null
        whiteBalanceCalibration = null
        latestAutoWhiteBalanceReference = null
        isRawSupported = false
        isP010Supported = false
        isStreamUseCaseSupported = false
        availableStreamUseCases = longArrayOf()
        lastAfState = null
        isZslControlSupported = null
        availableCaptureRequestKeyNames = null
    }

    private fun clearCameraSessionState(reason: String, closeImageReader: Boolean = true) {
        cameraHandler?.removeCallbacks(applyRawCaptureOutput)
        cameraHandler?.removeCallbacks(applyPhotoResolutionChange)
        burstCapturing = false
        _state.update { it.copy(burstCapturing = false) }
        photoCaptures.values.toList().forEach {
            failPhotoCapture(it, "session cleared: $reason", drainQueue = false)
            disposeFailedPhotoCapture(it)
        }
        activePhotoCapture = null
        pendingContinuousBurstCapture = null
        pendingImages.values.toList().forEach(SafeImage::close)
        pendingImages.clear()
        pendingResults.clear()
        pendingFrameMetadata.clear()
        pendingCaptureStartedTimestamps.clear()
        photoCaptureByTimestamp.clear()
        _state.update {
            it.copy(
                isCapturing = false,
                hdrBracketCapturing = false,
                hdrBracketFrameCount = 0,
                previewFirstFrameTimestampNs = null,
                eyeMeteringPoint = null,
            )
        }
        previewSessionGeneration++
        previewUpdateScheduled.set(false)
        clearPrecaptureTracking()
        clearScreenFlashTracking()
        clearMultiFrameTorchWarmupTracking()
        isMultiFrameTorchCaptureActive = false
        isContinuousBurstTorchActive = false
        isScreenFlashCaptureActive = false
        screenFlashCaptureState = null
        screenFlashUsedAePrecapture = false
        clearScreenFlashUiState()
        previewModifiedForCapture = false
        pendingCaptureDevice = null
        pendingCaptureReader = null
        pendingCaptureBaseExposureResult = null
        clearCaptureFocusState("session cleared: $reason")
        safeCloseCaptureSession(captureSession, reason)
        captureSession = null
        clearRawPreview()
        latestRawBracketSceneStats = null
        lastRawBracketSceneSampleElapsedNs = 0L
        latestHistogramBracketSceneStats = null
        clearEnginePreviewSession()
        previewRequestBuilder = null
        previewRawMeteringRequest = null
        previewEyeMeteringRequest = null
        safeReleasePreviewSurface(reason)
        if (closeImageReader) {
            safeCloseImageReader(imageReader)
            imageReader = null
            safeCloseImageReader(ultraHighResolutionPreviewReader)
            ultraHighResolutionPreviewReader = null
            ultraHighResolutionCompanionReader?.close()
            ultraHighResolutionCompanionReader = null
            ultraHighResolutionAttempt = null
        }
    }

    private fun safeReleasePreviewSurface(reason: String) {
        val surface = previewSurface
        val yuvReader = previewYuvReader
        videoPreviewSurfaceSize = null
        previewSurface = null
        previewSurfaceTexture = null
        previewYuvReader = null
        try {
            // The reader owns its surface and outlives frames still leased to the renderer.
            if (yuvReader != null) {
                retirePreviewYuvReader(yuvReader)
            } else if (surface != null && surface !== ultraHighResolutionPreviewReader?.surface) {
                surface.release()
            }
        } catch (e: Exception) {
            PLog.w(TAG, "Ignoring error while releasing preview surface ($reason): ${e.message}")
        }
    }

    private fun retirePreviewYuvReader(reader: StabilizationImageReader) {
        reader.close()
        previewYuvChannel.discardFrom(reader)
        realtimeStabilizationCoordinator.discardStabilizationImages(reader)
    }

    private fun createPreviewYuvReader(size: Size): StabilizationImageReader {
        val handler = checkNotNull(cameraHandler) { "Camera thread is not running" }
        previewYuvReader?.let(::retirePreviewYuvReader)
        return StabilizationImageReader(
            width = size.width,
            height = size.height,
            maxImages = RealtimeStabilizationCoordinator.STABILIZATION_IMAGE_READER_MAX_IMAGES,
        ).also { reader ->
            reader.setOnImageAvailableListener(handler) { source ->
                val stabilize = shouldUseAlgorithmicStabilization()
                val recordYuv = _state.value.captureMode == CaptureMode.VIDEO && videoRecorder.acceptsYuvFrames
                val fifo = stabilize || recordYuv
                while (true) {
                    val image = try {
                        // EIS and recording require FIFO; preview alone only needs the latest.
                        if (fifo) source.acquireNextImage() else source.acquireLatestImage()
                    } catch (error: IllegalStateException) {
                        PLog.w(TAG, "Cannot acquire shared preview YUV image: ${error.message}")
                        null
                    } ?: break
                    when {
                        stabilize -> submitCurrentStabilizationImage(image)
                        captureSession == null -> image.close()
                        else -> {
                            // Retain before publishing: preview may immediately consume and close its lease.
                            if (recordYuv) videoRecorder.submitYuvFrame(image.retain())
                            previewYuvChannel.publish(image)
                        }
                    }
                    if (!fifo) break
                }
            }
            previewYuvReader = reader
            stabilizationInputStatsFirstTimestampNs = 0L
            stabilizationInputStatsFrames = 0
            PLog.i(TAG, "Shared preview/recording YUV input configured: ${size.width}x${size.height}")
        }
    }

    private fun clearCameraRuntimeState(reason: String, closeImageReader: Boolean = true) {
        clearCameraSessionState(reason, closeImageReader)
        clearCameraCapabilityCache()
    }

    private fun setCameraInactive(resetVideoState: Boolean = true) {
        _state.value = if (resetVideoState) {
            _state.value.copy(
                isPreviewActive = false,
                isCapturing = false,
                actualAwbTemperature = null,
                actualAwbTint = null,
                actualAwbGains = null,
                canAdjustWhiteBalance = false,
                videoRecordingState = VideoRecordingState()
            )
        } else {
            _state.value.copy(
                isPreviewActive = false,
                isCapturing = false,
                actualAwbTemperature = null,
                actualAwbTint = null,
                actualAwbGains = null,
                canAdjustWhiteBalance = false
            )
        }
    }

    private fun closeCameraDeviceSafely(camera: CameraDevice?, reason: String) {
        try {
            camera?.close()
        } catch (e: Exception) {
            PLog.w(TAG, "Ignoring exception while closing camera device ($reason): ${e.message}")
        }
    }

    private fun closeCameraDeviceAndAwait(camera: CameraDevice, reason: String) {
        if (cameraDevice === camera) {
            cameraDevice = null
        }
        cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSING
        closeCameraDeviceSafely(camera, reason)
    }

    private fun handleCameraDeviceClosed(camera: CameraDevice) {
        if (cameraDevice === camera) {
            cameraDevice = null
        }
        cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSED
        PLog.d(TAG, "Camera device closed: ${camera.id}")
        openPendingCameraRequest()
        if (cameraDeviceLifecycle == CameraDeviceLifecycle.CLOSED) {
            releaseCloseLatch?.countDown()
        }
    }

    private fun handleCameraDeviceUnavailable(
        camera: CameraDevice,
        reason: String,
        resetVideoState: Boolean = true
    ) {
        cameraOpenGeneration++
        videoRecorder.forceStop()
        stopVideoRecordingTicker()
        clearCameraSessionState(reason)
        closeCameraDeviceAndAwait(camera, reason)
        clearCameraCapabilityCache()
        livePhotoRecorder.stopRecording()
        setCameraInactive(resetVideoState)
    }

    private fun handleCameraOpenFailure(
        cameraId: String,
        errorCode: Int,
        message: String,
        error: Exception
    ) {
        cameraOpenGeneration++
        PLog.e(TAG, "Camera open failed for $cameraId: $message", error)
        val device = cameraDevice
        cameraDevice = null
        if (device != null) {
            closeCameraDeviceAndAwait(device, "open failure")
        } else {
            cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSED
        }
        clearCameraRuntimeState("open failure: $cameraId")
        livePhotoRecorder.stopRecording()
        setCameraInactive(resetVideoState = true)
        onCameraError?.invoke(errorCode, message, true)
    }

    private fun handlePreviewSessionFailure(
        reason: String,
        openGeneration: Long,
        error: Exception? = null
    ) {
        if (openGeneration != cameraOpenGeneration) {
            PLog.w(TAG, "Ignoring stale preview session failure: $reason")
            return
        }
        ultraHighResolutionAttempt?.let { attempt ->
            if (retryUltraHighResolution(attempt, reason, openGeneration)) return
        }
        cameraOpenGeneration++
        if (error != null) {
            PLog.e(TAG, "Preview session failed: $reason", error)
        } else {
            PLog.e(TAG, "Preview session failed: $reason")
        }
        if (videoRecorder.isRecording()) {
            videoRecorder.forceStop()
            stopVideoRecordingTicker()
        }
        val device = cameraDevice
        if (device != null) {
            closeCameraDeviceAndAwait(device, "preview session failure: $reason")
        } else {
            cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSED
        }
        clearCameraRuntimeState("preview session failure: $reason")
        livePhotoRecorder.stopRecording()
        setCameraInactive(resetVideoState = true)
        onCameraError?.invoke(
            ERROR_CAMERA_SESSION_CONFIG_FAILED,
            "预览会话配置失败",
            true
        )
    }

    private fun resolveActiveFocusCharacteristics(
        fallbackCharacteristics: CameraCharacteristics? = null
    ): Pair<String, CameraCharacteristics>? {
        val state = _state.value
        val camera = state.getCurrentCameraInfo()
        val targetZoomRatioByMain = getTargetZoomRatioByMain(state, camera)
        val candidateIds = buildList {
            activeOutputPhysicalCameraId?.let(::add)
            camera?.getBoundPhysicalCameraId(targetZoomRatioByMain)?.let(::add)
            camera?.baseCameraId?.let(::add)
            camera?.cameraId?.takeUnless { camera.isVirtualIszLens }?.let(::add)
            activeOpenCameraId.takeIf { it.isNotEmpty() }?.let(::add)
            state.currentCameraId.takeIf { it.isNotEmpty() }?.let(::add)
        }.distinct()

        for (cameraId in candidateIds) {
            getCameraCharacteristicsOrNull(cameraId, "focus characteristics")?.let {
                return cameraId to it
            }
        }

        return (fallbackCharacteristics ?: getActiveOpenCameraCharacteristics())?.let {
            val fallbackId = activeOpenCameraId.takeIf { id -> id.isNotEmpty() }
                ?: state.currentCameraId
            fallbackId to it
        }
    }

    private fun refreshActiveFocusLimit() {
        val focusCharacteristics = resolveActiveFocusCharacteristics()?.second
        val minimumFocusDistance =
            focusCharacteristics?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (focusCharacteristics != null) {
            maxAfRegions = focusCharacteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
            availableAfModes =
                focusCharacteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        }
        _state.value = _state.value.copy(
            minimumFocusDistance = minimumFocusDistance,
            supportsPointAutoFocus = supportsPointAutoFocus(
                minimumFocusDistance = minimumFocusDistance,
                maxRegions = maxAfRegions,
                afModes = availableAfModes,
            ),
        )
    }

    private fun supportsPointAutoFocus(
        minimumFocusDistance: Float,
        maxRegions: Int,
        afModes: IntArray,
    ): Boolean {
        return minimumFocusDistance > 0f &&
            maxRegions > 0 &&
            afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO)
    }

    private fun refreshVideoCapabilities(characteristics: CameraCharacteristics? = null): Size {
        val openGeneration = cameraOpenGeneration
        val openCameraId = getCurrentOpenCameraId()
        if (openCameraId.isEmpty()) return _state.value.currentPreviewSize
        val resolvedCharacteristics = characteristics
            ?: getCameraCharacteristicsOrNull(openCameraId, "video capabilities")
        if (resolvedCharacteristics == null) {
            PLog.e(TAG, "Failed to load video capabilities")
            return _state.value.currentPreviewSize
        }

        // Capability resolution may overlap a camera-thread pipeline change. All decisions
        // must refer to this request, never to a newer stabilization mode in _state.
        val requestedConfig = _state.value.videoConfig
        val cameraSupported = realtimeStabilizationCoordinator.isCameraSupported(resolvedCharacteristics)
        val runtimeUnavailable = isEnhancedStabilizationUnavailableForCurrentCamera()
        val snapshot = VideoCapabilitiesResolver.resolve(
            characteristics = resolvedCharacteristics,
            requestedConfig = requestedConfig,
            algorithmicStabilizationSupported = cameraSupported && !runtimeUnavailable,
        )
        val enhancedFallbackMode = if (
            requestedConfig.stabilizationMode == VideoStabilizationMode.ENHANCED &&
            snapshot.config.stabilizationMode != VideoStabilizationMode.ENHANCED
        ) {
            resolvePreviousVideoStabilizationMode(snapshot.capabilities.availableStabilizationModes)
        } else null
        val resolvedConfig = enhancedFallbackMode?.let { snapshot.config.copy(stabilizationMode = it) }
            ?: snapshot.config

        // Commit only while the input configuration and camera still match. An old OFF/OES
        // calculation must not overwrite a newer EIS+/YUV selection or publish a fallback.
        while (true) {
            val current = _state.value
            if (current.videoConfig != requestedConfig || cameraOpenGeneration != openGeneration ||
                getCurrentOpenCameraId() != openCameraId ||
                isEnhancedStabilizationUnavailableForCurrentCamera() != runtimeUnavailable
            ) {
                PLog.d(TAG, "Discarding stale video capabilities: requested=${requestedConfig.stabilizationMode}/" +
                    "${requestedConfig.effectiveInputMode}, current=${current.videoConfig.stabilizationMode}/" +
                    "${current.videoConfig.effectiveInputMode}")
                return current.currentPreviewSize
            }
            val updated = current.copy(
                videoConfig = resolvedConfig,
                videoCapabilities = snapshot.capabilities,
                currentPreviewSize = if (current.captureMode == CaptureMode.VIDEO) snapshot.previewSize
                    else current.currentPreviewSize,
            )
            if (_state.compareAndSet(current, updated)) break
        }

        if (snapshot.config.logProfile != requestedConfig.logProfile) {
            PLog.w(TAG, "Video Log capability resolved: camera=$openCameraId, " +
                "requested=${requestedConfig.logProfile.name}, resolved=${snapshot.config.logProfile.name}, " +
                "available=${snapshot.capabilities.availableLogProfiles.map { it.name }}, " +
                "lifecycle=$cameraDeviceLifecycle")
        }
        if (requestedConfig.stabilizationMode == VideoStabilizationMode.ENHANCED) {
            val enhancedInput = snapshot.capabilities.enhancedStabilizationInputSizesByResolution[
                snapshot.config.resolution
            ]
            if (enhancedFallbackMode == null) {
                PLog.i(TAG, "EIS+ capability accepted: resolution=${resolvedConfig.resolution.displayName}, " +
                    "fps=${resolvedConfig.fps.fps}, yuvInput=$enhancedInput")
            } else {
                val reason = when {
                    runtimeUnavailable -> "previous runtime stabilization failure for this camera"
                    !cameraSupported -> "camera calibration, timestamp source or gyroscope unsupported"
                    enhancedInput == null -> "missing YUV output for the selected resolution"
                    else -> "requested stabilization mode unavailable"
                }
                PLog.e(TAG, "EIS+ capability rejected: resolution=${resolvedConfig.resolution.displayName}, " +
                    "fps=${resolvedConfig.fps.fps}, yuvInput=$enhancedInput, reason=$reason")
            }
        }
        if (enhancedFallbackMode != null) {
            previousVideoStabilizationMode = enhancedFallbackMode
            notifyEnhancedStabilizationUnavailable(EnhancedStabilizationFallback.Video(enhancedFallbackMode))
        }
        return snapshot.previewSize
    }

    private fun startVideoRecordingTicker() {
        stopVideoRecordingTicker()
        videoRecordingStartElapsedMs = SystemClock.elapsedRealtime()
        cameraHandler?.post(videoRecordingTicker)
    }

    private fun stopVideoRecordingTicker() {
        cameraHandler?.removeCallbacks(videoRecordingTicker)
    }

    // ==================== 相机控制 ====================

    /**
     * 打开相机并开始预览
     *
     * @param surfaceTexture SurfaceTexture 用于预览
     */
    @SuppressLint("MissingPermission")
    fun openCamera(surfaceTexture: SurfaceTexture, preserveVideoRecording: Boolean = false) {
        requestCameraOpen(CameraOpenRequest(surfaceTexture, preserveVideoRecording))
    }

    private fun requestCameraOpen(request: CameraOpenRequest) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { requestCameraOpen(request) }
            return
        }
        pendingCameraOpenRequest = request
        when (cameraDeviceLifecycle) {
            CameraDeviceLifecycle.CLOSED -> openPendingCameraRequest()
            CameraDeviceLifecycle.OPENING,
            CameraDeviceLifecycle.OPEN -> closeCameraInternal(
                preserveVideoRecording = request.preserveVideoRecording,
                clearPendingOpen = false,
            )
            CameraDeviceLifecycle.CLOSING -> {
                PLog.d(TAG, "Camera open queued while previous device is closing")
            }
        }
    }

    private fun openPendingCameraRequest() {
        if (cameraDeviceLifecycle != CameraDeviceLifecycle.CLOSED) return
        val request = pendingCameraOpenRequest ?: return
        pendingCameraOpenRequest = null
        cameraDeviceLifecycle = CameraDeviceLifecycle.OPENING
        openCameraNow(request)
    }

    @SuppressLint("MissingPermission")
    private fun openCameraNow(request: CameraOpenRequest) {
        val surfaceTexture = request.surfaceTexture
        val preserveVideoRecording = request.preserveVideoRecording
        autoYuvRecoveryLensId = request.autoYuvLensId
        clearPointFocusState()
        val openGeneration = ++cameraOpenGeneration

        // 确保在权限已授予后才发现相机（延迟初始化）
        if (_state.value.availableCameras.isEmpty()) {
            PLog.i(TAG, "首次打开相机，开始发现可用摄像头")
            try {
                discoverCameras()
            } catch (error: Exception) {
                handleCameraOpenFailure(
                    cameraId = "",
                    errorCode = ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE,
                    message = "摄像头列表加载失败",
                    error = error
                )
                return
            }
        }

        val cameraId = _state.value.currentCameraId
        val selectedCamera = _state.value.getCurrentCameraInfo()
        val openCameraId = selectedCamera?.getOpenCameraId() ?: cameraId
        val targetZoomRatioByMain = getTargetZoomRatioByMain(_state.value, selectedCamera)
        val captureMode = _state.value.captureMode
        if (cameraId.isEmpty()) {
            handleCameraOpenFailure(
                cameraId = cameraId,
                errorCode = ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE,
                message = "未发现可用摄像头",
                error = IllegalStateException("Camera discovery returned no available camera")
            )
            return
        }

        activeOpenCameraId = openCameraId
        val requestedPhysicalCameraId = resolveRequestedPhysicalCameraId(_state.value, selectedCamera)
        var outputPhysicalCameraId = requestedPhysicalCameraId
        activeOutputPhysicalCameraId = outputPhysicalCameraId

        PLog.i(
            TAG,
            "打开相机: selected=$cameraId, open=$openCameraId, targetZoom=$targetZoomRatioByMain, " +
                    "physicalOutput=$outputPhysicalCameraId, " +
                    "模式: ${captureMode.name}"
        )

        var previewSize = _state.value.currentPreviewSize
        val targetPhotoCaptureCapabilities: PhotoCaptureCapabilities
        availableCaptureRequestKeyNames = null

        try {
            try {
                val openCharacteristics = getCameraCharacteristicsCached(openCameraId)
                cacheActiveCameraCharacteristics(openCameraId, openCharacteristics)
                availableCaptureRequestKeyNames = loadAvailableCaptureRequestKeyNames(openCharacteristics)

                // 缓存固定属性（传感器方向、镜头朝向、硬件级别）
                // 这些值在相机生命周期内不会改变，避免在每帧预览中重复获取
                cachedSensorOrientation = openCharacteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                cachedLensFacing = openCharacteristics.get(CameraCharacteristics.LENS_FACING)
                    ?: CameraCharacteristics.LENS_FACING_BACK
                cachedHardwareLevel = openCharacteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                    ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED

                val hardwareLevelName = when (cachedHardwareLevel) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                    else -> "UNKNOWN($cachedHardwareLevel)"
                }

                // 更新硬件能力缓存
                val capabilities =
                    openCharacteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
                targetPhotoCaptureCapabilities = PhotoCaptureCapabilities.fromCamera(cachedHardwareLevel, capabilities)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    isStreamUseCaseSupported = capabilities.contains(
                        CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_STREAM_USE_CASE
                    )
                    availableStreamUseCases = openCharacteristics.get(
                        CameraCharacteristics.SCALER_AVAILABLE_STREAM_USE_CASES
                    ) ?: longArrayOf()
                } else {
                    isStreamUseCaseSupported = false
                    availableStreamUseCases = longArrayOf()
                }
                var capabilityCameraId = outputPhysicalCameraId ?: openCameraId
                val capabilityCharacteristics = if (capabilityCameraId == openCameraId) {
                    openCharacteristics
                } else {
                    getCameraCharacteristicsOrNull(
                        capabilityCameraId,
                        "physical output capability preload"
                    ) ?: run {
                        PLog.w(
                            TAG,
                            "Physical output camera $capabilityCameraId characteristics unavailable; " +
                                    "falling back to open camera $openCameraId"
                        )
                        outputPhysicalCameraId = null
                        activeOutputPhysicalCameraId = null
                        capabilityCameraId = openCameraId
                        openCharacteristics
                    }
                }
                realtimeStabilizationCoordinator.configureCamera(
                    cameraId = capabilityCameraId,
                    characteristics = capabilityCharacteristics,
                    timingCharacteristics = openCharacteristics,
                )
                if (_state.value.captureMode.isPhoto &&
                    _state.value.isPhotoPreviewStabilizationEnabled &&
                    !realtimeStabilizationCoordinator.isCurrentCameraSupported
                ) {
                    PLog.e(
                        TAG,
                        "Disabling photo preview stabilization: current camera is unsupported"
                    )
                    _state.value = _state.value.copy(
                        photoPreviewStabilizationEnabled = false
                    )
                    notifyEnhancedStabilizationUnavailable(
                        EnhancedStabilizationFallback.PhotoPreview
                    )
                }
                isManualSensorSupported =
                    capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
                        openCharacteristics.readMetadataOrNull(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) != null &&
                        openCharacteristics.readMetadataOrNull(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) != null
                isManualPostProcessingSupported =
                    capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)
                isFlashSupported = openCharacteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) ?: false
                maxAfRegions = openCharacteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                maxAeRegions = openCharacteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
                val maxAwbRegions = openCharacteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AWB) ?: 0
                availableAfModes =
                    openCharacteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
                availableEdgeModes =
                    openCharacteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
                availableNoiseReductionModes =
                    openCharacteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                        ?: intArrayOf()
                availableTonemapModes =
                    openCharacteristics.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: intArrayOf()
                availableColorCorrectionAberrationModes =
                    openCharacteristics.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES)
                        ?: intArrayOf()
                availableHotPixelModes =
                    openCharacteristics.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES)
                        ?: intArrayOf()
                availableShadingModes =
                    openCharacteristics.get(CameraCharacteristics.SHADING_AVAILABLE_MODES) ?: intArrayOf()
                availableDistortionCorrectionModes =
                    openCharacteristics.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
                        ?: intArrayOf()
                availableVideoStabilizationModes =
                    openCharacteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                        ?: intArrayOf()
                availableOpticalStabilizationModes =
                    openCharacteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                        ?: intArrayOf()
                availableLensShadingMapModes =
                    openCharacteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)
                        ?: intArrayOf()
                availableFaceDetectModes =
                    openCharacteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
                        ?: intArrayOf()
                maxFaceCount =
                    openCharacteristics.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
                faceDetectMode = resolveFaceDetectMode(availableFaceDetectModes, maxFaceCount)
                availableColorCorrectionModes = loadAvailableColorCorrectionModes(openCharacteristics)
                isRawSupported = resolveRawCaptureOutput(capabilityCharacteristics, outputPhysicalCameraId) != null

                availableAeModes =
                    openCharacteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES) ?: intArrayOf()
                availableAwbModes =
                    openCharacteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf()
                cctWhiteBalanceRange = loadCctWhiteBalanceRange(openCharacteristics)
                configureWhiteBalanceOutput(capabilityCameraId, capabilityCharacteristics)

                PLog.i(
                    TAG,
                    "Flash capabilities: available=$isFlashSupported, " +
                            "aeModes=${availableAeModes.joinToString()}, " +
                            "alwaysFlash=${availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)}, " +
                            "externalFlash=${isExternalFlashAeModeSupported()}, " +
                            "aeOn=${availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON)}, " +
                            "aeOff=${availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF)}"
                )
                PLog.i(
                    TAG,
                    "Face detection: available=${availableFaceDetectModes.joinToString()}, " +
                            "maxFaces=$maxFaceCount, selected=${faceDetectModeName(faceDetectMode)}"
                )

                isP010Supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        isOutputFormatAdvertised(capabilityCharacteristics, ImageFormat.YCBCR_P010) &&
                        (outputPhysicalCameraId?.let {
                            !isPhysicalOutputProfileFailed(it, ImageFormat.YCBCR_P010)
                        } ?: true)
                val resolvedVideoPreviewSize = refreshVideoCapabilities(openCharacteristics)
                previewSize = when (captureMode) {
                    CaptureMode.VIDEO -> resolvedVideoPreviewSize
                    CaptureMode.PHOTO, CaptureMode.PORTRAIT -> CameraUtils.getFixedPreviewSize(
                        openCharacteristics,
                        _state.value.aspectRatio,
                        preferredSize = _state.value.photoPreviewResolutions[cameraId],
                    )
                }
                surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)

                val profile = if (cameraId == openCameraId && outputPhysicalCameraId == null &&
                    selectedCamera?.isVirtualIszLens != true
                ) UltraHighResolutionProfiles.find(openCameraId, openCharacteristics) else null
                val variant = profile?.variants?.firstOrNull {
                    failedUltraHighResolutionVariants[openCameraId]?.contains(it) != true
                }
                ultraHighResolutionAttempt = if (captureMode == CaptureMode.PHOTO &&
                    _state.value.ultraHighResolutionEnabled && profile != null && variant != null
                ) {
                    UltraHighResolutionAttempt(openCameraId, profile, variant)
                } else null

                PLog.i(
                    TAG, "Camera characteristics cached - selected=$cameraId, open=$openCameraId, " +
                            "capability=$capabilityCameraId, Level: $hardwareLevelName, " +
                            "ManualSensor: $isManualSensorSupported, ManualPost: $isManualPostProcessingSupported, " +
                            "RAW: $isRawSupported, P010: $isP010Supported, " +
                            "StreamUseCase: $isStreamUseCaseSupported " +
                            "[${availableStreamUseCases.joinToString()}], " +
                            "MaxRegions(AF/AE/AWB): $maxAfRegions/$maxAeRegions/$maxAwbRegions, " +
                            "AF modes: ${availableAfModes.joinToString()}, " +
                            "AWB modes: ${availableAwbModes.joinToString()}, " +
                            "ColorCorrection modes: ${availableColorCorrectionModes.joinToString()}, " +
                            "DistortionCorrection modes: ${availableDistortionCorrectionModes.joinToString()}, " +
                            "CCT range: $cctWhiteBalanceRange"
                )

                val selectableNrModes = buildSelectableNoiseReductionModes(availableNoiseReductionModes)

                val focusCharacteristics = resolveActiveFocusCharacteristics(openCharacteristics)?.second
                    ?: openCharacteristics
                val minimumFocusDistance =
                    focusCharacteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                maxAfRegions =
                    focusCharacteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                availableAfModes =
                    focusCharacteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
                val supportsPointAutoFocus = supportsPointAutoFocus(
                    minimumFocusDistance = minimumFocusDistance,
                    maxRegions = maxAfRegions,
                    afModes = availableAfModes,
                )

                _state.update { currentState ->
                    val normalizedFlashMode =
                        if (cachedLensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
                            !isFlashSupported &&
                            currentState.flashMode == CameraMetadata.FLASH_MODE_TORCH
                        ) {
                            CameraMetadata.FLASH_MODE_OFF
                        } else {
                            currentState.flashMode
                        }
                    currentState.copy(
                        isRawSupported = isRawSupported,
                        ultraHighResolutionSupported = variant != null,
                        ultraHighResolutionEnabled = ultraHighResolutionAttempt != null,
                        isP010Supported = isP010Supported,
                        availableNrModes = selectableNrModes,
                        currentPreviewSize = previewSize,
                        currentCaptureSize = if (captureMode == CaptureMode.VIDEO) {
                            previewSize
                        } else {
                            currentState.currentCaptureSize
                        },
                        minimumFocusDistance = minimumFocusDistance,
                        supportsPointAutoFocus = supportsPointAutoFocus,
                        supportsPointMetering = maxAeRegions > 0,
                        supportsManualSensorExposure = supportsManualSensorExposure,
                        isHardwareFlashSupported = isFlashSupported,
                        flashMode = normalizedFlashMode,
                    )
                }
                if (_state.value.isLivePhotoEnabled) livePhotoRecorder.startRecording()
                refreshHyperfocalFocusDistanceIfEnabled(updatePreview = false)
                applyRetainedCaptureSettings()
            } catch (e: Exception) {
                handleCameraOpenFailure(
                    cameraId = openCameraId,
                    errorCode = ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE,
                    message = "相机特性不可用",
                    error = e
                )
                surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
                return
            }

            // Photo preview is attached after the RAW or YUV reader is created.
            previewSurfaceTexture = surfaceTexture
            if (captureMode == CaptureMode.VIDEO) {
                previewSurface = if (_state.value.videoConfig.effectiveInputMode == VideoInputMode.YUV) {
                    createPreviewYuvReader(previewSize).surface
                } else Surface(surfaceTexture)
                videoPreviewSurfaceSize = previewSize
            }

            if (captureMode.isPhoto) {
                val aspectRatio = state.value.aspectRatio
                val ultraProfile = ultraHighResolutionAttempt?.profile
                val effectivelyUseRaw = requestedRawCaptureEnabled && isRawSupported
                val openCharacteristics = getCameraCharacteristicsCached(openCameraId)
                var outputCameraIdForStreams = outputPhysicalCameraId ?: openCameraId
                var outputCharacteristicsForStreams = if (outputCameraIdForStreams == openCameraId) {
                    openCharacteristics
                } else {
                    getCameraCharacteristicsCached(outputCameraIdForStreams)
                }
                var rawOutput = if (effectivelyUseRaw && ultraProfile == null) {
                    resolveRawCaptureOutput(outputCharacteristicsForStreams, outputPhysicalCameraId)
                } else {
                    null
                }
                val wantsP010 = !effectivelyUseRaw &&
                        isP010Supported &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        state.value.useP010
                var captureFormat = if (ultraProfile != null) {
                    ultraProfile.rawFormat
                } else if (rawOutput != null) {
                    rawOutput.format
                } else if (wantsP010 && isOutputFormatAdvertised(outputCharacteristicsForStreams, ImageFormat.YCBCR_P010)) {
                    ImageFormat.YCBCR_P010
                } else {
                    ImageFormat.YUV_420_888
                }
                if (outputPhysicalCameraId != null && isPhysicalOutputProfileFailed(outputPhysicalCameraId, captureFormat)) {
                    val failedPhysicalCameraId = outputPhysicalCameraId
                    PLog.w(
                        TAG,
                        "Skipping previously failed physical output profile: " +
                                "physicalCameraId=$failedPhysicalCameraId, format=${imageFormatToString(captureFormat)}. " +
                                "Falling back to logical output for this profile."
                    )
                    outputPhysicalCameraId = null
                    activeOutputPhysicalCameraId = null
                    outputCameraIdForStreams = openCameraId
                    outputCharacteristicsForStreams = openCharacteristics
                    rawOutput = null
                    captureFormat = ImageFormat.YUV_420_888
                }
                val preferredPreviewSize = state.value.photoPreviewResolutions[cameraId]
                val preferredCaptureSize = state.value.photoCaptureResolutions[cameraId]
                previewSize = ultraProfile?.previewSize
                    ?: CameraUtils.getFixedPreviewSize(
                        outputCharacteristicsForStreams,
                        aspectRatio,
                        preferredSize = preferredPreviewSize,
                    )
                surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
                if (ultraProfile == null) previewSurface = createPreviewYuvReader(previewSize).surface
                val highResolutionProfile = "$outputCameraIdForStreams:$captureFormat"
                val captureSizeSelection = if (rawOutput != null || ultraProfile != null) {
                    null
                } else {
                    CameraUtils.selectCaptureSize(
                        outputCharacteristicsForStreams,
                        aspectRatio,
                        captureFormat,
                        includeHighResolution = highResolutionProfile !in failedHighResolutionCaptureProfiles,
                        preferredSize = preferredCaptureSize,
                    )
                }
                val captureSize = ultraProfile?.captureSize ?: rawOutput?.size ?: captureSizeSelection!!.size
                activeHighResolutionCaptureProfile =
                    highResolutionProfile.takeIf { captureSizeSelection?.isHighResolution == true }
                captureSizeSelection?.let { selection ->
                    PLog.i(
                        TAG,
                        "Capture size candidates: selected=${selection.size.width}x${selection.size.height}, " +
                                "highResolution=${selection.isHighResolution}, " +
                                "maxStandard=${selection.maxStandardSize?.let { "${it.width}x${it.height}" }}, " +
                                "maxHighResolution=${selection.maxHighResolutionSize?.let { "${it.width}x${it.height}" }}, " +
                                "highResolutionDisabled=${highResolutionProfile in failedHighResolutionCaptureProfiles}"
                    )
                }

                val isP3Supported = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    outputCharacteristicsForStreams.get(CameraCharacteristics.REQUEST_AVAILABLE_COLOR_SPACE_PROFILES)
                        ?.getSupportedColorSpaces(captureFormat)
                        ?.contains(ColorSpace.Named.DISPLAY_P3) == true
                } else false

                _state.value = _state.value.copy(
                    isP3Supported = isP3Supported,
                    currentPreviewSize = previewSize,
                    currentCaptureSize = captureSize
                )

                val readerMaxImages = resolveImageReaderMaxImages()
                imageReaderMaxImages = readerMaxImages

                PLog.d(
                    TAG,
                    "拍照尺寸: ${captureSize.width}x${captureSize.height}, 预览尺寸: ${previewSize.width}x${previewSize.height}, " +
                        "格式: ${imageFormatToString(captureFormat)}, stream=$outputCameraIdForStreams, " +
                        "previewOverride=${preferredPreviewSize?.let { "${it.width}x${it.height}" } ?: "auto"}, " +
                        "captureOverride=${preferredCaptureSize?.let { "${it.width}x${it.height}" } ?: "auto"}, " +
                        "isP3Supported: $isP3Supported, imageReaderMaxImages: $readerMaxImages"
                )
                try {
                    val captureReader = if (ultraProfile != null) {
                        ImageReader.newInstance(
                            captureSize.width, captureSize.height, captureFormat,
                            MultiFrameConfig.MAX_ULTRA_HIGH_RESOLUTION_FRAME_COUNT, ultraProfile.rawUsage,
                        )
                    } else {
                        ImageReader.newInstance(captureSize.width, captureSize.height, captureFormat, readerMaxImages)
                    }
                    imageReader = captureReader
                    if (ultraProfile != null) {
                        val rawReader = ImageReader.newInstance(
                            previewSize.width, previewSize.height, ultraProfile.rawFormat,
                            ULTRA_HIGH_RESOLUTION_PREVIEW_MAX_IMAGES, ultraProfile.previewRawUsage,
                        )
                        ultraHighResolutionPreviewReader = rawReader
                        previewSurface = rawReader.surface
                        attachPhotoImageListener(rawReader)
                        ultraProfile.companionSize?.let { size ->
                            val companion = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
                            ultraHighResolutionCompanionReader = companion
                            companion.setOnImageAvailableListener({ source ->
                                if (source === ultraHighResolutionCompanionReader) source.acquireLatestImage()?.close()
                            }, cameraHandler)
                        }
                    }
                    attachPhotoImageListener(captureReader, ultraHighResolutionStill = ultraProfile != null)
                } catch (error: RuntimeException) {
                    val attempt = ultraHighResolutionAttempt ?: throw error
                    // The readers are prepared before CameraManager.openCamera is called.
                    // This failure precedes any device callback that could finish a close.
                    PLog.w(TAG, "Unable to allocate Ultra HD readers", error)
                    cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSED
                    if (retryUltraHighResolution(attempt, "reader allocation", openGeneration)) {
                        clearCameraSessionState("Ultra HD reader allocation")
                        return
                    }
                    throw error
                }

            } else {
                safeCloseImageReader(imageReader)
                imageReader = null
                activeHighResolutionCaptureProfile = null
                _state.value = _state.value.copy(isP3Supported = false)
            }

            PLog.d(TAG, "Opening camera: open=$openCameraId, selected=$cameraId")

            cameraManager.openCamera(openCameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (
                        openGeneration != cameraOpenGeneration ||
                        cameraDeviceLifecycle != CameraDeviceLifecycle.OPENING
                    ) {
                        PLog.w(TAG, "Ignoring stale camera open callback: camera=${camera.id}")
                        closeCameraDeviceAndAwait(camera, "stale camera open")
                        return
                    }
                    PLog.d(TAG, "Camera opened: ${camera.id}")
                    cameraDeviceLifecycle = CameraDeviceLifecycle.OPEN
                    cameraDevice = camera
                    _photoCaptureCapabilities.value = targetPhotoCaptureCapabilities
                    if (restartCameraForRawCaptureOutputMismatch("camera opened")) {
                        return
                    }
                    createPreviewSession(openGeneration = openGeneration)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    if (openGeneration != cameraOpenGeneration) {
                        closeCameraDeviceAndAwait(camera, "stale camera disconnect")
                        return
                    }
                    PLog.w(TAG, "Camera disconnected: ${camera.id} - 相机被其他应用或系统接管")
                    handleCameraDeviceUnavailable(
                        camera = camera,
                        reason = "camera disconnected: ${camera.id}"
                    )

                    // 通知上层：相机断开连接，可以在 onResume 时重试
                    onCameraError?.invoke(
                        ERROR_CAMERA_DISCONNECTED,
                        "相机已被其他应用或系统接管",
                        true  // canRetry = true
                    )
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    if (openGeneration != cameraOpenGeneration) {
                        closeCameraDeviceAndAwait(camera, "stale camera error")
                        return
                    }
                    if (error == ERROR_CAMERA_DEVICE && camera === cameraDevice) {
                        ultraHighResolutionAttempt?.let { attempt ->
                            if (retryUltraHighResolution(
                                    attempt, "camera device error", openGeneration,
                                    notifyCaptureFailure = _state.value.isCapturing,
                                    useYuvWhenExhausted = true,
                                )
                            ) return
                        }
                        if (restartWithYuvPreview("camera device error")) return
                    }
                    val errorMessage = when (error) {
                        ERROR_CAMERA_IN_USE ->
                            "相机正在被其他应用使用"

                        ERROR_MAX_CAMERAS_IN_USE ->
                            "已达到相机最大打开数量"

                        ERROR_CAMERA_DISABLED ->
                            "相机被系统策略禁用"

                        ERROR_CAMERA_DEVICE ->
                            "相机设备遇到严重错误"

                        ERROR_CAMERA_SERVICE ->
                            "相机服务遇到严重错误"

                        else -> "未知相机错误 ($error)"
                    }

                    PLog.e(TAG, "Camera error: ${camera.id}, error=$error - $errorMessage")
                    handleCameraDeviceUnavailable(
                        camera = camera,
                        reason = "camera error ${camera.id}: $error"
                    )

                    // 判断是否可以重试
                    val canRetry = when (error) {
                        ERROR_CAMERA_IN_USE,
                        ERROR_MAX_CAMERAS_IN_USE -> true

                        ERROR_CAMERA_DISABLED,
                        ERROR_CAMERA_DEVICE,
                        ERROR_CAMERA_SERVICE -> false

                        else -> false
                    }

                    // 通知上层
                    onCameraError?.invoke(error, errorMessage, canRetry)
                    _state.value = _state.value.copy(isCapturing = false)
                }

                override fun onClosed(camera: CameraDevice) {
                    handleCameraDeviceClosed(camera)
                }
            }, cameraHandler)

        } catch (e: Exception) {
            handleCameraOpenFailure(
                cameraId = openCameraId,
                errorCode = ERROR_CAMERA_OPEN_FAILED,
                message = "相机打开失败",
                error = e
            )
        }
    }

    fun updateHistogram(histogram: IntArray) {
        _state.update { it.copy(histogram = histogram) }
        val currentState = _state.value
        val cameraId = activeOutputPhysicalCameraId
            ?: getActiveOpenCameraId().takeIf { it.isNotEmpty() }
            ?: currentState.currentCameraId
        if (cameraId.isNotEmpty() && !currentState.isCapturing) {
            latestHistogramBracketSceneStats = MultiFrameBracketExposureEstimator.analyzePreviewHistogram(
                histogram = histogram,
                cameraId = cameraId,
                capturedElapsedNs = SystemClock.elapsedRealtimeNanos(),
                exposureTimeNs = currentState.shutterSpeed,
                sensitivityIso = currentState.iso,
            )
        }
    }

    private fun attachPhotoImageListener(reader: ImageReader, ultraHighResolutionStill: Boolean = false) {
        reader.setOnImageAvailableListener({ source ->
            if (source !== imageReader && source !== ultraHighResolutionPreviewReader) return@setOnImageAvailableListener
            try {
                val sharedRaw = isRawCaptureReader(source) && !ultraHighResolutionStill
                while ((!ultraHighResolutionStill || acquiredUltraHighResolutionStills.get() < source.maxImages) &&
                    canAcquireImage("Too many open images")
                ) {
                    val image = trackImage(source.acquireNextImage(), ultraHighResolutionStill) ?: break
                    if (sharedRaw) processSharedRawImage(source, image) else processOrBufferImageForCaptureResult(image)
                }
            } catch (error: Exception) {
                PLog.e(TAG, "Error in onImageAvailable", error)
                photoCaptures.values.filter { it.reader === source }.toList().forEach {
                    failPhotoCapture(it, "image acquisition failed", retryUltra = true)
                }
            }
        }, cameraHandler)
    }

    fun calculateAutoMetering(totalWeight: Double, weightedSumLuminance: Double) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { calculateAutoMetering(totalWeight, weightedSumLuminance) }
            return
        }
        if (captureSession == null ||
            stillFlashCaptureState != null ||
            isScreenFlashCaptureActive ||
            screenFlashPrecapture != null ||
            activeMultiFrameTorchWarmupGeneration != 0L
        ) {
            return
        }
        val currentState = _state.value
        if (!usesCameraAutoExposure(currentState) && (currentState.isIsoAuto || currentState.isShutterSpeedAuto)) {

            // --- 1. 计算亮度 ---
            val rawAvgLuminance = if (totalWeight > 0) weightedSumLuminance / totalWeight else 0.0

            // 保护：如果画面全黑，避免除以0或Log错误
            if (rawAvgLuminance < 1.0) return

            // --- 2. 按自动调整的参数选择测光域 ---
            val currentShutter = currentState.shutterSpeed
            val clampedPreviewTime = currentShutter.coerceAtMost(getMaxPreviewExposureTime(currentState))
            val aperturePriority = currentState.isIsoAuto && currentState.isShutterSpeedAuto
            // 手动快门、自动 ISO：以实际预览亮度为目标。超过预览快门上限后，
            // 不能用拍摄快门放大测光亮度，否则会持续降低 ISO，反而压暗取景器。
            // 手动 ISO、自动快门：仍需换算拍摄亮度，才能在预览曝光不再变化时
            // 求出正确的长曝光快门，而不是一直增加到传感器上限。
            val exposureRatio = if (currentState.isShutterSpeedAuto && !aperturePriority) {
                currentShutter.toDouble() / clampedPreviewTime.toDouble()
            } else {
                1.0
            }
            val meteredLuminance = rawAvgLuminance * exposureRatio

            val targetLuminance = 128.0 // Target (Gamma Corrected 18% Gray)

            // --- 3. 计算 EV 误差 ---
            // 使用 Log2 计算差了多少档光圈 (Stops)
            // 这是一个更符合人眼和相机光学的度量方式
            val evErrorStops = ln(targetLuminance / meteredLuminance) / ln(2.0)

            // --- 4. 稳定性控制 (Deadband) ---
            // 如果误差在 +/- 0.3 EV (约 1/3 档) 以内，认为曝光准确，不调整
            // 这能极大减少画面“呼吸感”
            if (abs(evErrorStops) < 0.3) {
                return
            }

            // --- 5. 计算修正系数 (P控制 + 阻尼) ---
            // 阻尼系数 0.2 ~ 0.5 比较合适，太小收敛慢，太大容易震荡
            val damping = 0.3
            // 限制单次最大调整幅度，防止突变 (例如限制在 +/- 1 EV 内)
            val limitedEvError = evErrorStops.coerceIn(-1.0, 1.0)
            val correctionFactor = 2.0.pow(limitedEvError * damping)

            // --- 6. 应用调整 ---
            var newIso = currentState.iso
            var newShutter = currentState.shutterSpeed
            var needsUpdate = false

            if (aperturePriority) {
                val (iso, shutter) = meterAperturePriority(currentState, clampedPreviewTime, correctionFactor)
                newIso = iso
                newShutter = shutter
                needsUpdate = newIso != currentState.iso || newShutter != currentShutter
            } else if (currentState.isIsoAuto) {
                // 快门优先模式：快门固定，调 ISO
                val calculatedIso = (currentState.iso * correctionFactor).toInt()
                val range = currentState.getIsoRange()
                val clampedIso = calculatedIso.coerceIn(range.lower, range.upper)

                // 只有变化量超过一定阈值才应用（防止 ISO 在 100 和 101 之间跳动）
                if (abs(clampedIso - currentState.iso) > currentState.iso * 0.05) {
                    newIso = clampedIso
                    needsUpdate = true
                }
            } else {
                // ISO 优先模式：ISO 固定，调快门
                val calculatedShutter = (currentState.shutterSpeed * correctionFactor).toLong()
                val range = currentState.getManualShutterSpeedRange()
                val clampedShutter = calculatedShutter.coerceIn(range.lower, range.upper)

                if (abs(clampedShutter - currentState.shutterSpeed) > currentState.shutterSpeed * 0.05) {
                    newShutter = clampedShutter
                    needsUpdate = true
                }
            }

            // --- 7. 下发指令 ---
            if (needsUpdate) {
                PLog.d(
                    TAG,
                    "SEMI_AUTO_METERING aperture=${currentState.requestedPhysicalAperture} " +
                        "isoAuto=${currentState.isIsoAuto} shutterAuto=${currentState.isShutterSpeedAuto} " +
                        "previewLuma=$rawAvgLuminance meteredLuma=$meteredLuminance " +
                        "exposureRatio=$exposureRatio evError=$evErrorStops " +
                        "previewShutterNs=$clampedPreviewTime " +
                        "captureShutterNs=$currentShutter->$newShutter " +
                        "iso=${currentState.iso}->$newIso",
                )
                // 更新状态
                _state.value = currentState.copy(iso = newIso, shutterSpeed = newShutter)

                previewRequestBuilder?.let { builder ->
                    applyExposureSettings(builder, _state.value, isCapture = false)
                    updatePreview()
                }
            }
        }
    }

    private fun meterAperturePriority(
        state: CameraState,
        previewShutter: Long,
        correctionFactor: Double,
    ): Pair<Int, Long> {
        val isoRange = state.getIsoRange()
        val shutterRange = getAperturePriorityShutterRange(state)
        val targetExposure = state.iso.toDouble() * previewShutter * correctionFactor

        // Split the EV change between the automatic axes, then let the other axis
        // absorb the remainder when a sensor or frame-rate limit is reached.
        val balancedShutter = (previewShutter * correctionFactor.pow(0.5)).roundToLong()
            .coerceIn(shutterRange.lower, shutterRange.upper)
        val iso = (targetExposure / balancedShutter).roundToInt().coerceIn(isoRange.lower, isoRange.upper)
        val shutter = (targetExposure / iso).roundToLong().coerceIn(shutterRange.lower, shutterRange.upper)
        return iso to shutter
    }

    private fun getAperturePriorityShutterRange(state: CameraState): Range<Long> {
        val range = state.getManualShutterSpeedRange()
        val limit = if (state.captureMode == CaptureMode.VIDEO) {
            1_000_000_000L / state.videoConfig.fps.fps
        } else {
            getMaxPreviewExposureTime(state)
        }
        return Range(range.lower, limit.coerceIn(range.lower, range.upper))
    }

    private fun CameraState.withAperturePriorityShutterLimit(): CameraState {
        if (isApertureAuto || !isIsoAuto || !isShutterSpeedAuto || !supportsManualSensorExposure) return this
        val shutter = getAperturePriorityShutterRange(this).clamp(shutterSpeed)
        return if (shutter != shutterSpeed) copy(shutterSpeed = shutter) else this
    }

    /** Recreate the consumer when its format or size changes, including EIS+ transitions. */
    private fun configureVideoPreviewSurface() {
        if (_state.value.captureMode != CaptureMode.VIDEO) return
        val texture = previewSurfaceTexture ?: return
        val size = _state.value.currentPreviewSize
        val usesYuv = _state.value.videoConfig.effectiveInputMode == VideoInputMode.YUV
        if (previewSurface != null && (previewYuvReader != null) == usesYuv &&
            videoPreviewSurfaceSize == size
        ) return
        val oldSession = captureSession
        invalidateCaptureSession(oldSession, "video input changed")
        safeCloseCaptureSession(oldSession, "video input changed")
        clearStabilizationInput()
        safeReleasePreviewSurface("video input changed")
        previewSurfaceTexture = texture
        texture.setDefaultBufferSize(size.width, size.height)
        previewSurface = if (usesYuv) createPreviewYuvReader(size).surface else Surface(texture)
        videoPreviewSurfaceSize = size
        PLog.i(TAG, "Video preview input configured: ${_state.value.videoConfig.effectiveInputMode}, size=$size")
    }

    private fun createPreviewSession(
        forceWithoutVendorSessionParameters: Boolean = false,
        forceRegularOperatingMode: Boolean = false,
        openGeneration: Long = cameraOpenGeneration
    ) {
        val handler = cameraHandler ?: return
        if (Looper.myLooper() != handler.looper) {
            handler.post {
                createPreviewSession(
                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters,
                    forceRegularOperatingMode = forceRegularOperatingMode,
                    openGeneration = openGeneration
                )
            }
            return
        }
        if (openGeneration != cameraOpenGeneration) {
            PLog.w(TAG, "Skipping stale preview session creation")
            return
        }
        val device = cameraDevice ?: return
        try {
            configureVideoPreviewSurface()
        } catch (error: Exception) {
            handlePreviewSessionFailure("configure video input", openGeneration, error)
            return
        }
        val surface = previewSurface ?: return
        // createCaptureSession closes the previous session before onConfigured runs.
        // Stop exposing it while the replacement is being configured.
        invalidateCaptureSession(captureSession, "preview session replacement")
        val sessionState = _state.value
        val captureMode = sessionState.captureMode
        val reader = imageReader
        val ultraAttempt = ultraHighResolutionAttempt
        val companionSurface = ultraHighResolutionCompanionReader?.surface
        sessionRawPreviewStream = requestedRawPreviewStream
        val autoRawPreview = sessionRawPreviewStream == RawPreviewStream.AUTO &&
            sessionState.currentCameraId != autoYuvRecoveryLensId
        rawPreviewReader = ultraHighResolutionPreviewReader ?: reader?.takeIf {
            sessionState.isProfessionalMode && isRawCaptureReader(it) &&
                (autoRawPreview || sessionRawPreviewStream == RawPreviewStream.RAW)
        }
            ?.takeIf {
                val characteristics = activeOutputPhysicalCameraId
                    ?.let { id -> getCameraCharacteristicsOrNull(id, "RAW preview capabilities") }
                    ?: getActiveOpenCameraCharacteristics()
                val supported = characteristics != null && supportsRawPreviewCfa(characteristics, sessionState)
                if (!supported) PLog.w(TAG, "RAW preview unavailable for the configured CFA; using preview YUV")
                supported
            }
        rawPreviewLensId = rawPreviewReader?.let { sessionState.currentCameraId }
        rawPreviewBlackBorderCrop = rawPreviewReader?.let {
            sessionState.getCurrentCameraInfo()
                ?.takeIf { it.isVirtualIszLens && it.rawBlackBorderCrop.hasCrop }
                ?.rawBlackBorderCrop
        }
        val useP3ColorSpace = shouldUseP3ColorSpace()
        val stabilizationInput = if (shouldUseAlgorithmicStabilization()) {
            previewYuvReader
        } else {
            null
        }
        val useEnhancedStabilization = shouldUseVideoEnhancedStabilization()
        // Keep the recorder surface configured while paused; only repeating targets change.
        val videoSurface = videoRecorder.cameraInputSurface.takeIf {
            captureMode == CaptureMode.VIDEO && _state.value.videoRecordingState.isRecording &&
                _state.value.videoConfig.effectiveInputMode == VideoInputMode.OES
        }
        val sessionGeneration = ++previewSessionGeneration
        if (autoRawPreview && sessionState.isProfessionalMode && ultraAttempt == null && rawPreviewReader == null) {
            logAutoRawPreviewDecision(reader, null, RawPreviewStream.YUV, "RAW preview input unavailable")
        }
        pendingVendorSessionParameterRestart = false
        val templateType = if (
            captureMode == CaptureMode.VIDEO &&
            !useEnhancedStabilization
        ) {
            CameraDevice.TEMPLATE_RECORD
        } else {
            CameraDevice.TEMPLATE_PREVIEW
        }
        PLog.i(
            TAG,
            "Creating repeating request: " +
                "outputs=${1 + listOfNotNull(reader?.surface, videoSurface, companionSurface).size}, " +
                "input=${rawPreviewReader?.imageFormat?.let(::imageFormatToString) ?: if (previewYuvReader != null) "YUV_420_888" else "OES"}, " +
                "template=${if (templateType == CameraDevice.TEMPLATE_PREVIEW) "PREVIEW" else "RECORD"}, " +
                "captureMode=$captureMode, enhancedStabilization=$useEnhancedStabilization"
        )
        var vendorSessionParametersApplied = false
        var resolvedOperatingMode = ResolvedSessionOperatingMode(
            mode = SessionConfiguration.SESSION_REGULAR,
            source = SessionOperatingModeSource.REGULAR
        )
        var resolvedOperatingTarget = CustomSessionModeTarget.PHOTO
        val useHlg10Video = shouldUseHlg10Video()

        try {
            previewRequestBuilder = device.createCaptureRequest(templateType).apply {
                val selectedCameraId = _state.value.currentCameraId
                val previousLensId = apertureCameraId.takeIf { apertureSelectedCameraId == selectedCameraId }
                apertureSelectedCameraId = selectedCameraId
                refreshLensApertureCapabilities(
                    activeOutputPhysicalCameraId ?: previousLensId ?: activeOpenCameraId,
                    this,
                )
                defaultPreviewAperture = get(CaptureRequest.LENS_APERTURE)
                addPreviewTargets(this, surface, stabilizationInput != null)
                videoSurface?.takeIf { _state.value.videoRecordingState.shouldAttachCameraInput() }
                    ?.let(::addTarget)

                // 应用所有相机参数（曝光、白平衡、闪光灯、变焦）
                applyBaseCameraSettings(this, isCapture = false)
            }
            PLog.i(
                TAG,
                "Preview stabilization request: generation=$sessionGeneration, mode=$captureMode, " +
                    "algorithmic=${stabilizationInput != null}, " +
                    "videoRequested=${previewRequestBuilder?.get(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)}, " +
                    "opticalRequested=${previewRequestBuilder?.get(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)}, " +
                    "advertisedOpticalModes=${availableOpticalStabilizationModes.contentToString()}"
            )

            val surfaces = mutableListOf(surface)
            videoSurface?.let(surfaces::add)
            if (captureMode.isPhoto) {
                val captureReader = reader ?: return
                surfaces += captureReader.surface
            }

            if (captureMode == CaptureMode.VIDEO) {
                resolvedOperatingTarget = CustomSessionModeTarget.VIDEO
                resolvedOperatingMode = resolveVideoSessionOperatingMode(
                    state = sessionState,
                    forceRegularOperatingMode = forceRegularOperatingMode
                )
                val sessionOperatingMode = resolvedOperatingMode.mode
                activeSessionOperatingMode = sessionOperatingMode
                PLog.i(
                    TAG,
                    "Creating video session: operatingMode=$sessionOperatingMode (0x${sessionOperatingMode.toString(16)}), " +
                        "source=${resolvedOperatingMode.source}, " +
                        "oppoSuperStabilization=${isOppoSuperStabilizationActive()}, " +
                        "lensFacing=${if (isCurrentCameraFrontFacing()) "front" else "rear"}, " +
                        "dynamicRange=${if (useHlg10Video) "HLG10" else "STANDARD"}"
                )
                val sessionConfig = SessionConfiguration(
                    sessionOperatingMode,
                    buildList {
                        // HLG10 outputs cannot share a request with standard ones: tag every output.
                        add(createOutputConfiguration(surface, useHlg10Video))
                        videoSurface?.let { add(createOutputConfiguration(it, useHlg10Video)) }
                    },
                    Executor { handler.post(it) },
                    object : CameraCaptureSession.StateCallback() {
                        override fun onClosed(session: CameraCaptureSession) {
                            invalidateCaptureSession(session, "video session closed")
                        }

                        override fun onConfigured(session: CameraCaptureSession) {
                            if (openGeneration != cameraOpenGeneration || sessionGeneration != previewSessionGeneration) {
                                PLog.w(TAG, "Closing stale video preview session")
                                safeCloseCaptureSession(session, "stale video preview session")
                                return
                            }
                            onSessionConfigured(session, openGeneration, sessionGeneration, stabilizationInput)
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            if (openGeneration != cameraOpenGeneration || sessionGeneration != previewSessionGeneration) {
                                safeCloseCaptureSession(session, "stale video configure failure")
                                return
                            }
                            PLog.e(TAG, "Video session configuration failed")
                            safeCloseCaptureSession(session, "video configure failure")
                            if (useHlg10Video &&
                                retryVideoSessionWithoutHlg10(
                                    reason = "video configure failed",
                                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters,
                                    openGeneration = openGeneration,
                                )
                            ) {
                                return
                            }
                            if (!forceRegularOperatingMode &&
                                retryPreviewSessionWithRegularOperatingMode(
                                    resolvedMode = resolvedOperatingMode,
                                    target = CustomSessionModeTarget.VIDEO,
                                    reason = "video configure failed",
                                    openGeneration = openGeneration,
                                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters
                                )
                            ) {
                                return
                            }
                            if (vendorSessionParametersApplied &&
                                retryPreviewSessionWithoutVendorSessionParameters(
                                    reason = "video configure failed",
                                    openGeneration = openGeneration,
                                    forceRegularOperatingMode = forceRegularOperatingMode
                                )
                            ) {
                                return
                            }
                            if (retryPreviewSessionWithoutPhysicalOutput("video configure failed", openGeneration)) {
                                return
                            }
                            handlePreviewSessionFailure("video configure failed", openGeneration)
                        }
                    }
                )
                vendorSessionParametersApplied = applyInitialSessionParameters(
                    sessionConfig = sessionConfig,
                    device = device,
                    templateType = templateType,
                    includeVendorSessionParameters = !forceWithoutVendorSessionParameters
                ).usedVendorParameters
                device.createCaptureSession(sessionConfig)
                return
            }

            // Android 9+ 使用 SessionConfiguration
            val readerFormat = reader?.imageFormat ?: ImageFormat.YUV_420_888
            resolvedOperatingTarget = resolvePhotoSessionTarget(sessionState)
            resolvedOperatingMode = resolvePhotoSessionOperatingMode(
                state = sessionState,
                ultraAttempt = ultraAttempt,
                forceRegularOperatingMode = forceRegularOperatingMode
            )
            activeSessionOperatingMode = resolvedOperatingMode.mode
            PLog.i(
                TAG,
                "Creating preview session: readerFormat=${imageFormatToString(readerFormat)}, " +
                        "target=$resolvedOperatingTarget, " +
                        "operatingMode=${resolvedOperatingMode.mode} (0x${resolvedOperatingMode.mode.toString(16)}), " +
                        "source=${resolvedOperatingMode.source}, " +
                        "isP010Supported=$isP010Supported"
            )
            val outputConfigs = buildList {
                add(createOutputConfiguration(surface))
                companionSurface?.let { add(createOutputConfiguration(it)) }
                reader?.surface?.let { captureSurface ->
                    add(createOutputConfiguration(captureSurface).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            ultraAttempt?.profile?.captureStreamUseCase?.let(::setStreamUseCase)
                        }
                    })
                }
            }
            val sessionConfig = SessionConfiguration(
                resolvedOperatingMode.mode,
                outputConfigs,
                Executor { handler.post(it) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onClosed(session: CameraCaptureSession) {
                        invalidateCaptureSession(session, "photo session closed")
                    }

                    override fun onConfigured(session: CameraCaptureSession) {
                        if (openGeneration != cameraOpenGeneration || sessionGeneration != previewSessionGeneration) {
                            PLog.w(TAG, "Closing stale preview session")
                            safeCloseCaptureSession(session, "stale preview session")
                            return
                        }
                        onSessionConfigured(session, openGeneration, sessionGeneration, stabilizationInput)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (openGeneration != cameraOpenGeneration || sessionGeneration != previewSessionGeneration) {
                            safeCloseCaptureSession(session, "stale configure failure")
                            return
                        }
                        PLog.e(
                            TAG,
                            "Session configuration failed: readerFormat=${imageFormatToString(readerFormat)}, " +
                                    "operatingMode=${resolvedOperatingMode.mode} (0x${resolvedOperatingMode.mode.toString(16)}), " +
                                    "sessionColorSpace=${if (useP3ColorSpace) "DISPLAY_P3" else "DEFAULT"}"
                        )
                        safeCloseCaptureSession(session, "photo configure failure")
                        if (ultraAttempt != null && retryUltraHighResolution(ultraAttempt, "configure failed", openGeneration)) return
                        if (!forceRegularOperatingMode &&
                            retryPreviewSessionWithRegularOperatingMode(
                                resolvedMode = resolvedOperatingMode,
                                target = resolvedOperatingTarget,
                                reason = "photo configure failed",
                                openGeneration = openGeneration,
                                forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters
                            )
                        ) {
                            return
                        }
                        if (vendorSessionParametersApplied &&
                            retryPreviewSessionWithoutVendorSessionParameters(
                                reason = "photo configure failed",
                                openGeneration = openGeneration,
                                forceRegularOperatingMode = forceRegularOperatingMode
                            )
                        ) {
                            return
                        }
                        if (retryPhotoSessionWithoutHighResolutionCapture("photo configure failed", openGeneration)) {
                            return
                        }
                        if (retryPreviewSessionWithoutPhysicalOutput("photo configure failed", openGeneration)) {
                            return
                        }
                        if (activeOutputPhysicalCameraId == null &&
                            retryPhotoSessionAfterRawFailure("photo configure failed", openGeneration)
                        ) {
                            return
                        }
                        handlePreviewSessionFailure("photo configure failed", openGeneration)
                    }
                }
            )
            if (ultraAttempt == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                if (useP3ColorSpace) {
                    sessionConfig.setColorSpace(ColorSpace.Named.DISPLAY_P3)
                }
            }
            if (ultraAttempt != null) {
                val builder = device.createCaptureRequest(ultraAttempt.profile.sessionTemplate)
                ultraAttempt.profile.applySessionParameters(builder)
                sessionConfig.setSessionParameters(builder.build())
                PLog.i(TAG, "Ultra HD session: camera=${ultraAttempt.cameraId}, variant=${ultraAttempt.variant}")
            } else {
                vendorSessionParametersApplied = applyInitialSessionParameters(
                    sessionConfig = sessionConfig,
                    device = device,
                    templateType = templateType,
                    includeVendorSessionParameters = !forceWithoutVendorSessionParameters
                ).usedVendorParameters
            }
            device.createCaptureSession(sessionConfig)
        } catch (e: IllegalStateException) {
            PLog.w(TAG, "Failed to create preview session", e)
            if (ultraAttempt != null && retryUltraHighResolution(ultraAttempt, "create session illegal state", openGeneration)) return
            if (useHlg10Video &&
                retryVideoSessionWithoutHlg10(
                    reason = "create session illegal state: ${e.message}",
                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters,
                    openGeneration = openGeneration,
                )
            ) {
                return
            }
            if (!forceRegularOperatingMode &&
                retryPreviewSessionWithRegularOperatingMode(
                    resolvedMode = resolvedOperatingMode,
                    target = resolvedOperatingTarget,
                    reason = "create session illegal state: ${e.message}",
                    openGeneration = openGeneration,
                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters
                )
            ) {
                return
            }
            if (vendorSessionParametersApplied &&
                retryPreviewSessionWithoutVendorSessionParameters(
                    reason = "create session illegal state: ${e.message}",
                    openGeneration = openGeneration,
                    forceRegularOperatingMode = forceRegularOperatingMode
                )
            ) {
                return
            }
            if (retryPreviewSessionWithoutPhysicalOutput(
                    "create session illegal state: ${e.message}",
                    openGeneration
                )
            ) {
                return
            }
            handlePreviewSessionFailure("create session illegal state", openGeneration, e)
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to create preview session", e)
            if (ultraAttempt != null && retryUltraHighResolution(ultraAttempt, "create session exception", openGeneration)) return
            if (useHlg10Video &&
                retryVideoSessionWithoutHlg10(
                    reason = "create session exception: ${e.message}",
                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters,
                    openGeneration = openGeneration,
                )
            ) {
                return
            }
            if (!forceRegularOperatingMode &&
                retryPreviewSessionWithRegularOperatingMode(
                    resolvedMode = resolvedOperatingMode,
                    target = resolvedOperatingTarget,
                    reason = "create session exception: ${e.message}",
                    openGeneration = openGeneration,
                    forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters
                )
            ) {
                return
            }
            if (vendorSessionParametersApplied &&
                retryPreviewSessionWithoutVendorSessionParameters(
                    reason = "create session exception: ${e.message}",
                    openGeneration = openGeneration,
                    forceRegularOperatingMode = forceRegularOperatingMode
                )
            ) {
                return
            }
            if (retryPreviewSessionWithoutPhysicalOutput(
                    "create session exception: ${e.message}",
                    openGeneration
                )
            ) {
                return
            }
            if (e is IllegalArgumentException && activeOutputPhysicalCameraId == null &&
                retryPhotoSessionAfterRawFailure("create session: ${e.message}", openGeneration)
            ) {
                return
            }
            handlePreviewSessionFailure("create session exception", openGeneration, e)
        }
    }

    private fun submitCurrentStabilizationResult(
        request: CaptureRequest,
        result: TotalCaptureResult,
        cameraId: String,
        physicalResult: CaptureResult?,
        externalLens: ExternalLensStabilizationConfig,
    ) {
        // Check the configured input as well as mutable UI state: selecting EIS can precede
        // camera-thread reconfiguration, while the current session still runs OIS requests.
        if (activeStabilizationInput == null || !shouldUseAlgorithmicStabilization()) {
            return
        }
        val timestampNs = physicalResult?.get(CaptureResult.SENSOR_TIMESTAMP)
            ?: result.get(CaptureResult.SENSOR_TIMESTAMP)
            ?: return
        if (timestampNs <= 0L) return
        if (stabilizationInputFirstTimestampNs == 0L) {
            stabilizationInputFirstTimestampNs = timestampNs
            PLog.i(
                TAG,
                "EIS+ current request confirmed: generation=$previewSessionGeneration, " +
                    "firstTimestamp=$timestampNs, frame=${result.frameNumber}, " +
                    "videoRequested=${request.get(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)}, " +
                    "opticalRequested=${request.get(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE)}",
            )
        }
        if (timestampNs < stabilizationInputFirstTimestampNs) return
        realtimeStabilizationCoordinator.submitCaptureResult(
            result = result,
            request = request,
            cameraId = cameraId,
            physicalResult = physicalResult,
            externalLens = externalLens,
            captureRequestGeneration = previewSessionGeneration,
        )
    }

    private fun submitCurrentStabilizationImage(image: StabilizationImageReader.AcquiredImage) {
        val firstTimestampNs = stabilizationInputFirstTimestampNs
        if (!shouldUseAlgorithmicStabilization() || image.owner !== activeStabilizationInput ||
            firstTimestampNs == 0L || image.timestampNs < firstTimestampNs
        ) {
            // The photo reader is shared across sessions and can still contain old OIS frames.
            image.close()
            return
        }
        logStabilizationInputStats(image)
        realtimeStabilizationCoordinator.submitStabilizationImage(image)
    }

    private fun clearStabilizationInput() {
        val input = activeStabilizationInput
        activeStabilizationInput = null
        stabilizationInputFirstTimestampNs = 0L
        input?.let(realtimeStabilizationCoordinator::discardStabilizationImages)
    }

    private fun logStabilizationInputStats(image: StabilizationImageReader.AcquiredImage) {
        val timestampNs = image.timestampNs
        if (timestampNs <= 0L) return
        stabilizationInputFrameCount += 1L
        if (stabilizationInputStatsFirstTimestampNs == 0L) {
            stabilizationInputStatsFirstTimestampNs = timestampNs
            stabilizationInputStatsFrames = 1
            return
        }

        stabilizationInputStatsFrames += 1
        val elapsedNs = timestampNs - stabilizationInputStatsFirstTimestampNs
        if (elapsedNs < 1_000_000_000L) return
        val actualFps = if (stabilizationInputStatsFrames > 1 && elapsedNs > 0L) {
            (stabilizationInputStatsFrames - 1) * 1_000_000_000f / elapsedNs.toFloat()
        } else {
            0f
        }
        PLog.i(
            TAG,
            "EIS+ YUV input stats: requested=${_state.value.videoConfig.fps.fps}, " +
                "actual=${"%.1f".format(actualFps)}, " +
                "frames=$stabilizationInputStatsFrames, size=${image.width}x${image.height}"
        )
        stabilizationInputStatsFirstTimestampNs = timestampNs
        stabilizationInputStatsFrames = 1
    }

    private fun scheduleEnhancedStabilizationInputWatchdog(
        sessionGeneration: Long,
        baselineFrameCount: Long = stabilizationInputFrameCount,
    ) {
        val handler = cameraHandler ?: return
        handler.postDelayed({
            if (sessionGeneration != previewSessionGeneration ||
                !shouldUseAlgorithmicStabilization()
            ) {
                return@postDelayed
            }
            if (stabilizationInputFrameCount == baselineFrameCount) {
                disableAlgorithmicStabilizationForMissingInput(sessionGeneration)
                return@postDelayed
            }
            scheduleEnhancedStabilizationInputWatchdog(
                sessionGeneration = sessionGeneration,
                baselineFrameCount = stabilizationInputFrameCount,
            )
        }, EIS_PLUS_INPUT_WATCHDOG_MS)
    }

    private fun disableAlgorithmicStabilizationForMissingInput(sessionGeneration: Long) {
        if (sessionGeneration != previewSessionGeneration ||
            !shouldUseAlgorithmicStabilization()
        ) {
            return
        }
        handleEnhancedStabilizationUnavailable(
            reason = "YUV input produced no frames for ${EIS_PLUS_INPUT_WATCHDOG_MS}ms"
        )
    }

    private fun handleEnhancedStabilizationUnavailable(reason: String) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { handleEnhancedStabilizationUnavailable(reason) }
            return
        }

        val state = _state.value
        currentStabilizationCameraId()
            .takeIf { it.isNotEmpty() }
            ?.let(enhancedStabilizationUnavailableCameraIds::add)
        when {
            state.captureMode == CaptureMode.VIDEO &&
                state.videoConfig.stabilizationMode == VideoStabilizationMode.ENHANCED -> {
                val fallbackMode = resolvePreviousVideoStabilizationMode(
                    state.videoCapabilities.availableStabilizationModes
                )
                PLog.e(
                    TAG,
                    "Disabling EIS+: $reason at " +
                        "${state.videoConfig.resolution.displayName}@" +
                        "${state.videoConfig.fps.fps}; fallback=$fallbackMode"
                )
                previousVideoStabilizationMode = fallbackMode
                _state.value = state.copy(
                    videoConfig = state.videoConfig.copy(stabilizationMode = fallbackMode)
                )
                refreshVideoCapabilities()
                previousVideoStabilizationMode =
                    _state.value.videoConfig.stabilizationMode
                notifyEnhancedStabilizationUnavailable(
                    EnhancedStabilizationFallback.Video(
                        _state.value.videoConfig.stabilizationMode
                    )
                )
                if (_state.value.videoRecordingState.isRecording) {
                    videoRecorder.forceStop()
                } else if (cameraDevice != null && previewSurface != null) {
                    createPreviewSession(openGeneration = cameraOpenGeneration)
                }
            }

            state.captureMode.isPhoto &&
                state.photoPreviewStabilizationEnabled -> {
                PLog.e(TAG, "Disabling photo preview stabilization: $reason")
                _state.value = state.copy(photoPreviewStabilizationEnabled = false)
                refreshVideoCapabilities()
                notifyEnhancedStabilizationUnavailable(
                    EnhancedStabilizationFallback.PhotoPreview
                )
                if (cameraDevice != null && previewSurface != null) {
                    createPreviewSession(openGeneration = cameraOpenGeneration)
                }
            }

            else -> PLog.w(TAG, "Ignoring stale stabilization unavailable callback: $reason")
        }
    }

    private fun notifyEnhancedStabilizationUnavailable(
        fallback: EnhancedStabilizationFallback
    ) {
        try {
            onEnhancedStabilizationUnavailable?.invoke(fallback)
        } catch (error: RuntimeException) {
            PLog.w(TAG, "Stabilization unavailable callback failed: ${error.message}")
        }
    }

    private fun retryPreviewSessionWithRegularOperatingMode(
        resolvedMode: ResolvedSessionOperatingMode,
        target: CustomSessionModeTarget,
        reason: String,
        openGeneration: Long,
        forceWithoutVendorSessionParameters: Boolean = false
    ): Boolean {
        if (openGeneration != cameraOpenGeneration) return false
        if (resolvedMode.mode == SessionConfiguration.SESSION_REGULAR ||
            resolvedMode.source == SessionOperatingModeSource.ULTRA_HIGH_RESOLUTION
        ) {
            return false
        }
        val cameraId = _state.value.currentCameraId
        PLog.w(
            TAG,
            "Retrying preview session with regular operating mode: " +
                "failedMode=${resolvedMode.mode} (0x${resolvedMode.mode.toString(16)}), " +
                "source=${resolvedMode.source}, target=$target, camera=$cameraId, reason=$reason"
        )
        if (resolvedMode.source == SessionOperatingModeSource.CUSTOM) {
            try {
                onCustomSessionModeFallback?.invoke(
                    CustomSessionModeFallback(
                        target = target,
                        sessionMode = resolvedMode.mode,
                        cameraId = cameraId
                    )
                )
            } catch (error: RuntimeException) {
                PLog.w(TAG, "Custom session mode fallback callback failed: ${error.message}")
            }
        }
        createPreviewSession(
            forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters,
            forceRegularOperatingMode = true,
            openGeneration = openGeneration
        )
        return true
    }

    private fun retryPreviewSessionWithoutVendorSessionParameters(
        reason: String,
        openGeneration: Long,
        forceRegularOperatingMode: Boolean = false
    ): Boolean {
        if (openGeneration != cameraOpenGeneration) return false
        PLog.w(TAG, "Retrying preview session without vendor session parameters: $reason")
        createPreviewSession(
            forceWithoutVendorSessionParameters = true,
            forceRegularOperatingMode = forceRegularOperatingMode,
            openGeneration = openGeneration
        )
        return true
    }

    private fun retryVideoSessionWithoutHlg10(
        reason: String,
        forceWithoutVendorSessionParameters: Boolean,
        openGeneration: Long,
    ): Boolean {
        if (openGeneration != cameraOpenGeneration) return false
        if (!failedHlg10VideoCameraIds.add(currentStabilizationCameraId())) return false
        PLog.w(TAG, "Retrying video session without HLG10 output: camera=${currentStabilizationCameraId()}, reason=$reason")
        createPreviewSession(
            forceWithoutVendorSessionParameters = forceWithoutVendorSessionParameters,
            openGeneration = openGeneration,
        )
        return true
    }

    /**
     * Opt-in true 10-bit Log reads the camera as HLG10: more than 8 bits of precision and highlight
     * range that the SDR rendering has already compressed. The YUV input path is 8-bit and stays
     * standard. HLG10 is vendor-sensitive (abnormal/green streams with stabilization on some
     * Qualcomm/MTK devices), so it stays off unless the user enables it; electronic stabilization is
     * limited while it is active (see VideoCapabilitiesResolver).
     */
    private fun shouldUseHlg10Video(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val state = _state.value
        if (state.captureMode != CaptureMode.VIDEO || !state.videoConfig.true10BitLog ||
            !state.videoConfig.logProfile.isEnabled ||
            state.videoConfig.effectiveInputMode != VideoInputMode.OES ||
            resolveVideoSessionOperatingMode().mode != SessionConfiguration.SESSION_REGULAR ||
            currentStabilizationCameraId() in failedHlg10VideoCameraIds
        ) {
            return false
        }
        val streamCharacteristics = listOfNotNull(
            getActiveOpenCameraCharacteristics() ?: return false,
            activeOutputPhysicalCameraId?.let {
                getCameraCharacteristicsOrNull(it, "HLG10 video capabilities") ?: return false
            },
        )
        return streamCharacteristics.all { characteristics ->
            characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                ?.supportedProfiles
                ?.contains(DynamicRangeProfiles.HLG10) == true
        }
    }

    private fun retryPhotoSessionWithoutHighResolutionCapture(
        reason: String,
        openGeneration: Long
    ): Boolean {
        val profile = activeHighResolutionCaptureProfile ?: return false
        val surfaceTexture = previewSurfaceTexture ?: return false
        val handler = cameraHandler ?: return false
        if (!failedHighResolutionCaptureProfiles.add(profile)) return false
        activeHighResolutionCaptureProfile = null
        PLog.w(TAG, "Retrying photo session without high-resolution capture size: profile=$profile, reason=$reason")
        // The standard-size capture needs a new ImageReader.
        return handler.post {
            if (openGeneration == cameraOpenGeneration) {
                openCamera(surfaceTexture)
            }
        }
    }

    private fun retryUltraHighResolution(
        attempt: UltraHighResolutionAttempt,
        reason: String,
        openGeneration: Long,
        notifyCaptureFailure: Boolean = false,
        useYuvWhenExhausted: Boolean = false,
    ): Boolean {
        val current = _state.value
        if (openGeneration != cameraOpenGeneration || ultraHighResolutionAttempt !== attempt ||
            current.currentCameraId != attempt.cameraId || current.captureMode != CaptureMode.PHOTO
        ) return false
        val texture = previewSurfaceTexture ?: return false
        val handler = cameraHandler ?: return false
        val failed = failedUltraHighResolutionVariants.getOrPut(attempt.cameraId) { mutableSetOf() }
        if (attempt.variant in failed) return true
        if (!current.ultraHighResolutionEnabled) return false
        failed.add(attempt.variant)
        val exhausted = attempt.profile.variants.all { it in failed }
        PLog.w(TAG, "Ultra HD variant failed: camera=${attempt.cameraId}, ${attempt.variant}, reason=$reason, exhausted=$exhausted")
        _state.update {
            if (it.currentCameraId != attempt.cameraId || it.captureMode != CaptureMode.PHOTO ||
                !it.ultraHighResolutionEnabled
            ) it else it.copy(
                ultraHighResolutionSupported = !exhausted,
                ultraHighResolutionEnabled = !exhausted,
                isPreviewActive = false,
                previewFirstFrameTimestampNs = null,
            )
        }
        return handler.post {
            val state = _state.value
            if (openGeneration == cameraOpenGeneration && state.currentCameraId == attempt.cameraId &&
                state.captureMode == CaptureMode.PHOTO
            ) {
                if (exhausted || notifyCaptureFailure) onUltraHighResolutionFailure?.invoke(exhausted)
                if (exhausted && useYuvWhenExhausted) {
                    reopenWithoutRawPreview(texture)
                } else {
                    openCamera(texture)
                }
            }
        }
    }

    private fun retryPreviewSessionWithoutPhysicalOutput(
        reason: String,
        openGeneration: Long
    ): Boolean {
        val failedPhysicalCameraId = activeOutputPhysicalCameraId ?: return false
        rememberPhysicalOutputProfileFailure(failedPhysicalCameraId, reason = reason)
        if (isRawCaptureReader(imageReader)) {
            val remainingRawOutput = getCameraCharacteristicsOrNull(failedPhysicalCameraId, "RAW output retry")
                ?.let { resolveRawCaptureOutput(it, failedPhysicalCameraId) }
            val surfaceTexture = previewSurfaceTexture
            val handler = cameraHandler
            if (remainingRawOutput != null && surfaceTexture != null && handler != null) {
                PLog.w(
                    TAG,
                    "Retrying physical RAW output: physicalCameraId=$failedPhysicalCameraId, " +
                            "format=${imageFormatToString(remainingRawOutput.format)}, reason=$reason"
                )
                // The other format needs its own ImageReader and advertised dimensions.
                return handler.post {
                    if (openGeneration == cameraOpenGeneration) {
                        openCamera(surfaceTexture)
                    }
                }
            }
        }
        PLog.w(
            TAG,
            "Retrying preview session without physical output binding: " +
                    "physicalCameraId=$failedPhysicalCameraId, " +
                    "format=${imageFormatToString(imageReader?.imageFormat ?: NO_IMAGE_READER_FORMAT)}, " +
                    "reason=$reason"
        )
        activeOutputPhysicalCameraId = null
        switchWhiteBalanceOutput(getActiveOpenCameraId())
        createPreviewSession(openGeneration = openGeneration)
        return true
    }

    private fun retryPhotoSessionAfterRawFailure(
        reason: String,
        openGeneration: Long,
    ): Boolean {
        val reader = imageReader?.takeIf(::isRawCaptureReader) ?: return false
        val currentFormat = reader.imageFormat
        val physicalId = activeOutputPhysicalCameraId
        val cameraId = (physicalId ?: activeOpenCameraId).takeIf(String::isNotEmpty) ?: return false
        val surfaceTexture = previewSurfaceTexture ?: return false
        val handler = cameraHandler ?: return false
        if (physicalId != null) {
            rememberPhysicalOutputProfileFailure(physicalId, currentFormat, reason)
        } else if (!failedLogicalRawOutputProfiles.add(cameraId to currentFormat)) {
            return false
        }
        PLog.w(TAG, "Trying another RAW output: camera=$cameraId, format=${imageFormatToString(currentFormat)}, reason=$reason")
        return handler.post {
            if (openGeneration == cameraOpenGeneration) openCamera(surfaceTexture)
        }
    }

    private fun createOutputConfiguration(surface: Surface, hlg10: Boolean = false): OutputConfiguration {
        return OutputConfiguration(surface).apply {
            if (hlg10 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setDynamicRangeProfile(DynamicRangeProfiles.HLG10)
            }
            activeOutputPhysicalCameraId?.let { physicalCameraId ->
                setPhysicalCameraId(physicalCameraId)
                PLog.i(
                    TAG,
                    "OutputConfiguration bound to physicalCameraId=$physicalCameraId " +
                            "(openCameraId=$activeOpenCameraId)"
                )
            }
        }
    }

    private fun applyInitialSessionParameters(
        sessionConfig: SessionConfiguration,
        device: CameraDevice,
        templateType: Int,
        includeVendorSessionParameters: Boolean
    ): InitialSessionParametersResult {
        val state = _state.value
        val sessionKeys = try {
            getActiveOpenCameraCharacteristics()?.availableSessionKeys
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to query available session keys", e)
            null
        }

        val shouldApplyQualitySessionParameters =
            sessionKeys?.contains(CaptureRequest.NOISE_REDUCTION_MODE) == true
        val shouldApplyStandardSessionParameters = shouldApplyQualitySessionParameters ||
            sessionKeys?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE) == true ||
                sessionKeys?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE) == true
        val vendorSessionValues = if (includeVendorSessionParameters) {
            forcedVendorSessionParameterValues(state)
        } else {
            emptyMap()
        }
        val customVendorSessionKeys = if (includeVendorSessionParameters) {
            customVendorSessionParameterKeys(state)
        } else {
            emptyList()
        }

        if (
            !shouldApplyStandardSessionParameters &&
            vendorSessionValues.isEmpty() &&
            customVendorSessionKeys.isEmpty()
        ) {
            return InitialSessionParametersResult(applied = false, usedVendorParameters = false)
        }

        try {
            val builder = device.createCaptureRequest(templateType)
            if (shouldApplyStandardSessionParameters) {
                applyStabilizationSettings(builder, state)
            }
            if (shouldApplyQualitySessionParameters && state.captureMode == CaptureMode.VIDEO) {
                applyEdgeSettings(builder, state)
            }
            if (vendorSessionValues.isNotEmpty()) {
                applyVendorCaptureSettings(
                    builder = builder,
                    lensId = state.currentCameraId,
                    values = vendorSessionValues,
                    target = "session"
                )
            }
            applyCustomVendorKeys(
                builder = builder,
                lensId = state.currentCameraId,
                keys = customVendorSessionKeys,
                target = "session"
            )
            if (shouldApplyQualitySessionParameters) {
                applyNoiseReductionSettings(builder, state, isCapture = false)
            }
            sessionConfig.setSessionParameters(builder.build())
            PLog.d(
                TAG,
                "Initial session parameters applied: standard=$shouldApplyStandardSessionParameters, " +
                        "vendorKeys=${vendorSessionValues.keys.map { it.requestKeyName }}, " +
                        "customVendorKeys=${customVendorSessionKeys.map { it.keyName }}"
            )
            return InitialSessionParametersResult(
                applied = true,
                usedVendorParameters =
                    vendorSessionValues.isNotEmpty() || customVendorSessionKeys.isNotEmpty()
            )
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to set initial session parameters", e)
            return InitialSessionParametersResult(applied = false, usedVendorParameters = false)
        }
    }

    private fun getTargetZoomRatioByMain(
        state: CameraState,
        camera: CameraInfo?
    ): Float {
        return camera?.let { it.intrinsicZoomRatio * state.zoomRatio } ?: state.zoomRatio
    }

    private fun resolveRequestedPhysicalCameraId(
        state: CameraState = _state.value,
        camera: CameraInfo? = state.getCurrentCameraInfo()
    ): String? {
        return camera
            ?.getBoundPhysicalCameraId(getTargetZoomRatioByMain(state, camera))
    }

    private fun resolveOutputPhysicalCameraId(
        state: CameraState = _state.value,
        camera: CameraInfo? = state.getCurrentCameraInfo()
    ): String? {
        if (state.videoConfig.shouldLockLens(
                captureMode = state.captureMode,
                isRecording = state.videoRecordingState.isRecording
            )
        ) {
            return activeOutputPhysicalCameraId
        }
        return resolveRequestedPhysicalCameraId(state, camera)
            ?.takeUnless { isPhysicalOutputProfileFailed(it) }
    }

    private fun physicalOutputFailureKey(
        physicalCameraId: String,
        readerFormat: Int = imageReader?.imageFormat ?: NO_IMAGE_READER_FORMAT
    ): PhysicalOutputFailureKey? {
        val openCameraId = activeOpenCameraId.takeIf { it.isNotEmpty() } ?: return null
        val captureMode = _state.value.captureMode
        return PhysicalOutputFailureKey(
            openCameraId = openCameraId,
            physicalCameraId = physicalCameraId,
            captureMode = if (captureMode.isPhoto) CaptureMode.PHOTO else captureMode,
            readerFormat = readerFormat
        )
    }

    private fun isPhysicalOutputProfileFailed(
        physicalCameraId: String,
        readerFormat: Int = imageReader?.imageFormat ?: NO_IMAGE_READER_FORMAT
    ): Boolean {
        return physicalOutputFailureKey(physicalCameraId, readerFormat)?.let { key ->
            failedPhysicalOutputProfiles.contains(key)
        } ?: false
    }

    private fun rememberPhysicalOutputProfileFailure(
        physicalCameraId: String,
        readerFormat: Int = imageReader?.imageFormat ?: NO_IMAGE_READER_FORMAT,
        reason: String
    ) {
        val key = physicalOutputFailureKey(physicalCameraId, readerFormat) ?: return
        if (failedPhysicalOutputProfiles.add(key)) {
            PLog.w(
                TAG,
                "Physical output profile disabled: open=${key.openCameraId}, " +
                        "physical=${key.physicalCameraId}, mode=${key.captureMode}, " +
                        "format=${imageFormatToString(key.readerFormat)}, reason=$reason"
            )
            updateCurrentOutputSupportAfterPhysicalFailure(key)
        }
    }

    private fun updateCurrentOutputSupportAfterPhysicalFailure(key: PhysicalOutputFailureKey) {
        val selectedPhysicalCameraId = resolveRequestedPhysicalCameraId()
        if (selectedPhysicalCameraId != key.physicalCameraId) return

        when (key.readerFormat) {
            ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12 -> {
                isRawSupported = getCameraCharacteristicsOrNull(key.physicalCameraId, "RAW output support")
                    ?.let { resolveRawCaptureOutput(it, key.physicalCameraId) } != null
                _state.value = _state.value.copy(isRawSupported = isRawSupported)
            }

            ImageFormat.YCBCR_P010 -> {
                isP010Supported = false
                _state.value = _state.value.copy(isP010Supported = false)
            }
        }
    }

    private fun isOutputFormatAdvertised(
        characteristics: CameraCharacteristics,
        format: Int
    ): Boolean {
        val outputFormats = characteristics
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.outputFormats
            ?: return false
        return outputFormats.contains(format)
    }

    private fun resolveRawCaptureOutput(
        characteristics: CameraCharacteristics,
        physicalCameraId: String?,
    ): CameraUtils.RawCaptureOutput? = CameraUtils.getRawCaptureOutput(characteristics, requestedRawCaptureFormat) { format ->
        if (physicalCameraId != null) {
            !isPhysicalOutputProfileFailed(physicalCameraId, format)
        } else {
            (activeOpenCameraId to format) !in failedLogicalRawOutputProfiles
        }
    }

    private fun onSessionConfigured(
        session: CameraCaptureSession,
        openGeneration: Long,
        sessionGeneration: Long,
        stabilizationInput: StabilizationImageReader?,
    ) {
        if (openGeneration != cameraOpenGeneration || sessionGeneration != previewSessionGeneration) {
            PLog.w(TAG, "Ignoring stale configured session")
            safeCloseCaptureSession(session, "stale configured session")
            return
        }
        captureSession = session
        if (reconfigureRawPreviewStreamIfNeeded()) return
        activeStabilizationInput = stabilizationInput
        stabilizationInputFirstTimestampNs = 0L
        _state.update { it.copy(previewFirstFrameTimestampNs = null) }

        try {
            // 根据测光模式设置默认 AE 区域
            applyMeteringRegions()

            // 开始预览
            // 关键修复: 不再动态添加 surface，因为已经在创建 builder 时添加了
            previewRequestBuilder?.let { builder ->
                applyPhysicalApertureSettings(builder, _state.value)
                startPreviewRepeatingRequest(session, builder)
                if (!previewRawChannel.isActive) startYuvEnginePreviewSession()
            }
            if (rawPreviewReader != null) watchRawPreview(session, sessionGeneration)
            if (shouldUseAlgorithmicStabilization()) {
                scheduleEnhancedStabilizationInputWatchdog(sessionGeneration)
            }
            if (_state.value.captureMode == CaptureMode.VIDEO &&
                _state.value.videoRecordingState.shouldAttachCameraInput()
            ) {
                if (videoRecorder.onCameraInputStarted()) {
                    startVideoRecordingTicker()
                }
            }

            if (previewRawChannel.renderProgress?.isBenchmarkPending != true) {
                _state.update { it.copy(isPreviewActive = true) }
                PLog.d(TAG, "Preview started")
            }

        } catch (e: CameraAccessException) {
            if (recoverRawPreview("start RAW repeating: ${e.message}")) return
            PLog.e(TAG, "Failed to start preview")
            handlePreviewSessionFailure("start preview camera access", openGeneration, e)
        } catch (e: IllegalStateException) {
            if (recoverRawPreview("start RAW repeating: ${e.message}")) return
            PLog.e(TAG, "Failed to start preview - illegal state")
            handlePreviewSessionFailure("start preview illegal state", openGeneration, e)
        } catch (e: IllegalArgumentException) {
            if (recoverRawPreview("start RAW repeating: ${e.message}")) return
            PLog.e(TAG, "Failed to start preview - unconfigured surface")
            handlePreviewSessionFailure("start preview unconfigured surface", openGeneration, e)
        }
    }

    private fun startPreviewRepeatingRequest(
        session: CameraCaptureSession,
        builder: CaptureRequest.Builder,
    ) {
        val rawActive = rawPreviewReader != null
        if (rawActive) {
            previewRawChannel.startMonitoring(
                previewSessionGeneration,
                benchmarkRequired = sessionRawPreviewStream == RawPreviewStream.AUTO && ultraHighResolutionAttempt == null,
            )
        }
        submitRegularPreviewRequest(session, builder)
        previewRawChannel.isActive = rawActive
    }

    private fun startYuvEnginePreviewSession() {
        val state = _state.value
        if (state.isRawCaptureEnabled && previewSurface != null && previewSurface === previewYuvReader?.surface) {
            _yuvEnginePreviewSession.value = YuvEnginePreviewSession(state.currentCameraId)
        }
    }

    private fun finishAutoRawPreviewBenchmark(generation: Long) {
        val progress = previewRawChannel.renderProgress ?: return
        val result = progress.benchmarkResult ?: return
        if (generation != previewSessionGeneration || progress.sessionGeneration != generation ||
            !progress.isBenchmarkPending || requestedRawPreviewStream != RawPreviewStream.AUTO ||
            rawPreviewLensId != _state.value.currentCameraId
        ) return
        val reader = rawPreviewReader ?: return
        val session = captureSession ?: return
        val gpuDurationNs = result.gpuDurationNs
        if (gpuDurationNs != null && gpuDurationNs in 1L..AUTO_RAW_PREVIEW_GPU_BUDGET_NS) {
            logAutoRawPreviewDecision(reader, result, RawPreviewStream.RAW, "within budget")
            previewRawChannel.approveBenchmark(generation)
            _state.update { it.copy(isPreviewActive = true) }
        } else {
            if (isRawPreviewInterruptedByCapture()) {
                cameraHandler?.postDelayed({ finishAutoRawPreviewBenchmark(generation) }, RAW_PREVIEW_FALLBACK_RETRY_MS)
                return
            }
            val builder = previewRequestBuilder ?: return
            val yuvSurface = previewSurface ?: return
            val reason = if (gpuDurationNs != null && gpuDurationNs > AUTO_RAW_PREVIEW_GPU_BUDGET_NS) {
                "over budget"
            } else {
                result.status
            }
            logAutoRawPreviewDecision(reader, result, RawPreviewStream.YUV, reason)
            // Both outputs are already configured. Leave the RAW surface available for still capture.
            val cutover = AutoYuvPreviewCutover()
            try {
                builder.removeTarget(reader.surface)
                builder.addTarget(yuvSurface)
                submitRegularPreviewRequest(session, builder, cutover)
            } catch (error: Exception) {
                PLog.w(TAG, "Failed to switch Auto preview repeating request to YUV", error)
                reopenWithoutRawPreview(previewSurfaceTexture ?: return)
                return
            }
            clearRawPreview()
            autoYuvPreviewCutover = cutover
            startYuvEnginePreviewSession()
            cameraHandler?.postDelayed({
                if (captureSession === session && autoYuvPreviewCutover === cutover && cutover.rawTimestampCutoffNs == null &&
                    requestedRawPreviewStream == RawPreviewStream.AUTO
                ) {
                    PLog.w(TAG, "Auto preview received no YUV request result after switching targets; reopening in YUV")
                    previewSurfaceTexture?.let(::reopenWithoutRawPreview)
                }
            }, RAW_PREVIEW_FIRST_IMAGE_TIMEOUT_MS)
        }
    }

    private fun logAutoRawPreviewDecision(
        reader: ImageReader?,
        result: PreviewRawGpuBenchmarkResult?,
        stream: RawPreviewStream,
        reason: String,
    ) {
        val gpuMs = result?.gpuDurationNs?.let { "%.3f".format(Locale.US, it / 1_000_000.0) } ?: "NA"
        val budgetMs = "%.3f".format(Locale.US, AUTO_RAW_PREVIEW_GPU_BUDGET_NS / 1_000_000.0)
        val rawSize = reader?.let { "${it.width}x${it.height}" } ?: "NA"
        val format = reader?.imageFormat?.let(::imageFormatToString) ?: "NA"
        PLog.i(TAG, "RAW preview auto: lens=${_state.value.currentCameraId}, session=$previewSessionGeneration, " +
            "rawSize=$rawSize, format=$format, gpuMs=$gpuMs, budgetMs=$budgetMs, " +
            "gpuTimer=${result?.method ?: "none"}, gpuPasses=${result?.passCount ?: 0}, selected=$stream, reason=$reason")
    }

    private fun submitRegularPreviewRequest(
        session: CameraCaptureSession,
        builder: CaptureRequest.Builder,
        yuvCutover: AutoYuvPreviewCutover? = autoYuvPreviewCutover,
    ) {
        clearUnavailableMeteringPoint()
        refreshUnavailableEyeMetering()
        val request = buildRawMeteredRequest(builder, yuvCutover)
        session.setRepeatingRequest(request, previewCallback, cameraHandler)
        if (rawPreviewReader != null) {
            rawZslRepeatingRequest = request
            rawZslCameraId = null
            pendingRawPreviewFailures.clear()
            clearRawZslFrames()
        }
    }

    private fun buildRawMeteredRequest(
        builder: CaptureRequest.Builder,
        operation: Any? = null,
        metering: RawMeteringRequest? = currentRawMeteringRequest(),
    ): CaptureRequest {
        builder.setTag(metering?.let { RawMeteredRequestTag(it, operation) } ?: operation)
        return builder.build()
    }

    private fun currentRawMeteringRequest(): RawMeteringRequest? {
        val metering = previewRawMeteringRequest ?: return null
        val eyeMapping = currentEyeMeteringRequest()?.mapping ?: return metering
        val active = eyeMapping.activeArray
        val eyeCenter = (eyeMapping.centerX - active.left).toFloat() / active.width to
            (eyeMapping.centerY - active.top).toFloat() / active.height
        return metering.copy(eyeFocusActive = true, eyeCenter = eyeCenter)
    }

    private fun currentEyeMeteringRequest(): PreviewEyeMeteringRequest? {
        val request = previewEyeMeteringRequest ?: return null
        if (!isEyeTargetRecentlySeen() && !isCaptureFocusFrozen) return null
        return request.takeIf {
            request.builder === previewRequestBuilder &&
                request.scalerCrop == request.builder.get(CaptureRequest.SCALER_CROP_REGION) &&
                request.zoomRatio == request.builder.get(CaptureRequest.CONTROL_ZOOM_RATIO)
        }
    }

    private fun refreshUnavailableEyeMetering() {
        if (previewRawMeteringRequest?.target == RawMeteringTarget.EYE && currentEyeMeteringRequest() == null) {
            applyMeteringRegions()
        }
    }

    private fun isRawPreviewInterruptedByCapture(): Boolean =
        _state.value.isCapturing || photoCaptures.isNotEmpty() || previewModifiedForCapture

    private fun isAutoPreviewStarting(): Boolean =
        previewRawChannel.renderProgress?.isBenchmarkPending == true ||
            autoYuvPreviewCutover?.let { it.rawTimestampCutoffNs == null } == true

    private fun watchRawPreview(session: CameraCaptureSession, generation: Long) {
        val handler = cameraHandler ?: return
        var checkSinceMs = SystemClock.uptimeMillis()
        var firstInputAtMs = -1L
        val watchdog = object : Runnable {
            override fun run() {
                if (session !== captureSession || generation != previewSessionGeneration ||
                    rawPreviewReader == null || rawPreviewLensId != _state.value.currentCameraId
                ) return

                val now = SystemClock.uptimeMillis()
                if (isRawPreviewInterruptedByCapture()) {
                    checkSinceMs = now
                    firstInputAtMs = -1L
                } else if (pendingRawPreviewFallback == null) {
                    val inputAtMs = lastPublishedRawPreviewAtMs
                    val progress = previewRawChannel.renderProgress
                    if (progress == null && inputAtMs >= 0) {
                        // A hidden RAW ZSL stream has passed the startup check. It has no viewfinder output to monitor.
                        rawPreviewWatchdog = null
                        return
                    }
                    val renderedAtMs = progress?.lastRenderedAtMs ?: -1L
                    val reconfiguredAtMs = progress?.reconfiguredAtMs ?: -1L
                    val renderFailure = progress?.failure
                    if (inputAtMs >= 0 && firstInputAtMs < 0) firstInputAtMs = maxOf(inputAtMs, checkSinceMs)
                    // A new adaptive mode or an EGL context rebuild may compile its programs on the next draw.
                    val renderWarmingUp = renderedAtMs < 0 || reconfiguredAtMs >= 0
                    val renderTimeoutMs =
                        if (renderWarmingUp) RAW_PREVIEW_FIRST_RENDER_TIMEOUT_MS else RAW_PREVIEW_STALL_TIMEOUT_MS
                    val renderWaitSinceMs = maxOf(maxOf(renderedAtMs, reconfiguredAtMs, firstInputAtMs), checkSinceMs)
                    val reason = when {
                        renderFailure != null -> "render failed: $renderFailure"
                        inputAtMs < 0 && now - checkSinceMs >= RAW_PREVIEW_FIRST_IMAGE_TIMEOUT_MS ->
                            "no matching RAW buffer"
                        progress == null -> null
                        renderedAtMs >= 0 && now - maxOf(inputAtMs, checkSinceMs) >= RAW_PREVIEW_STALL_TIMEOUT_MS ->
                            "RAW buffer delivery stalled"
                        firstInputAtMs >= 0 && now - renderWaitSinceMs >= renderTimeoutMs ->
                            if (renderWarmingUp) "no rendered RAW frame after renderer startup" else "RAW rendering stalled"
                        else -> null
                    }
                    if (reason != null) fallbackFromRawPreview(reason)
                }
                if (rawPreviewWatchdog === this) handler.postDelayed(this, RAW_PREVIEW_WATCHDOG_INTERVAL_MS)
            }
        }
        rawPreviewWatchdog = watchdog
        handler.postDelayed(watchdog, RAW_PREVIEW_WATCHDOG_INTERVAL_MS)
    }

    private fun fallbackFromRawPreview(reason: String, shouldFallback: () -> Boolean = { true }) {
        val handler = cameraHandler ?: return
        val session = captureSession ?: return
        if (rawPreviewReader == null || pendingRawPreviewFallback != null) return
        val generation = previewSessionGeneration
        val attempt = object : Runnable {
            override fun run() {
                if (session !== captureSession || generation != previewSessionGeneration ||
                    rawPreviewLensId != _state.value.currentCameraId || !shouldFallback()
                ) {
                    pendingRawPreviewFallback = null
                    return
                }
                if (isRawPreviewInterruptedByCapture()) {
                    handler.postDelayed(this, RAW_PREVIEW_FALLBACK_RETRY_MS)
                    return
                }
                pendingRawPreviewFallback = null
                recoverRawPreview(reason)
            }
        }
        pendingRawPreviewFallback = attempt
        attempt.run()
    }

    private fun recoverRawPreview(reason: String): Boolean {
        val attempt = ultraHighResolutionAttempt
        return if (attempt != null) {
            retryUltraHighResolution(attempt, reason, cameraOpenGeneration, useYuvWhenExhausted = true)
        } else {
            restartWithYuvPreview(reason)
        }
    }

    private fun restartWithYuvPreview(reason: String): Boolean {
        val reader = rawPreviewReader ?: return false
        val texture = previewSurfaceTexture ?: return false
        val state = _state.value
        if (!state.isProfessionalMode || !state.captureMode.isPhoto ||
            rawPreviewLensId != state.currentCameraId || ultraHighResolutionAttempt != null ||
            isRawPreviewInterruptedByCapture()
        ) return false
        PLog.w(TAG, "RAW preview unavailable ($reason); reopening in YUV: lens=${state.currentCameraId}, " +
            "format=${imageFormatToString(reader.imageFormat)}, session=$previewSessionGeneration")
        if (sessionRawPreviewStream == RawPreviewStream.AUTO) {
            logAutoRawPreviewDecision(reader, previewRawChannel.renderProgress?.benchmarkResult, RawPreviewStream.YUV, reason)
        }
        reopenWithoutRawPreview(texture)
        return true
    }

    private fun reopenWithoutRawPreview(texture: SurfaceTexture) {
        val requestedStream = requestedRawPreviewStream
        val downgradeManualRaw = sessionRawPreviewStream == RawPreviewStream.RAW && requestedStream == RawPreviewStream.RAW
        if (downgradeManualRaw) requestedRawPreviewStream = RawPreviewStream.YUV
        // A session-only replacement can reuse a stalled HAL stream. Reopen the device
        // with no RAW target in the repeating request and keep the still output configured.
        requestCameraOpen(
            CameraOpenRequest(
                texture,
                preserveVideoRecording = false,
                autoYuvLensId = _state.value.currentCameraId.takeIf { requestedStream == RawPreviewStream.AUTO },
            )
        )
        if (downgradeManualRaw) onRawPreviewFallback?.invoke()
    }

    private fun imageFormatToString(format: Int): String {
        return when (format) {
            NO_IMAGE_READER_FORMAT -> "NO_IMAGE_READER"
            ImageFormat.RAW_SENSOR -> "RAW_SENSOR"
            ImageFormat.RAW10 -> "RAW10"
            ImageFormat.RAW12 -> "RAW12"
            ImageFormat.PRIVATE -> "PRIVATE"
            ImageFormat.YCBCR_P010 -> "YCBCR_P010"
            ImageFormat.YUV_420_888 -> "YUV_420_888"
            ImageFormat.JPEG -> "JPEG"
            else -> format.toString()
        }
    }

    private fun isRawCaptureReader(reader: ImageReader?): Boolean {
        return when (reader?.imageFormat) {
            ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12 -> true
            else -> false
        }
    }

    /**
     * The RAW format is fixed when the ImageReader is created. Reopen with the resolved
     * output after any capture in progress has finished.
     *
     * This check also runs from CameraDevice.onOpened so a preference restored while the
     * initial camera open is in flight is applied before the first preview session starts.
     */
    private fun restartCameraForRawCaptureOutputMismatch(reason: String): Boolean {
        val currentState = _state.value
        if (!currentState.captureMode.isPhoto || cameraDevice == null) return false

        val currentReader = imageReader ?: return false
        val currentFormat = currentReader.takeIf(::isRawCaptureReader)?.imageFormat
        val expectedFormat = ultraHighResolutionAttempt?.profile?.rawFormat ?: if (requestedRawCaptureEnabled && isRawSupported) {
            val physicalId = activeOutputPhysicalCameraId
            val characteristics = if (physicalId == null) getActiveOpenCameraCharacteristics()
                else getCameraCharacteristicsOrNull(physicalId, "RAW capture output update")
            if (characteristics == null) return false
            resolveRawCaptureOutput(characteristics, physicalId)?.format
        } else null
        if (expectedFormat == currentFormat) return false

        val surfaceTexture = previewSurfaceTexture ?: return false
        if (currentState.isCapturing || photoCaptures.isNotEmpty()) {
            cameraHandler?.let { handler ->
                handler.removeCallbacks(applyRawCaptureOutput)
                handler.postDelayed(applyRawCaptureOutput, RAW_CAPTURE_OUTPUT_RETRY_MS)
            }
            return false
        }

        PLog.i(
            TAG,
            "Restarting camera for RAW capture output update: " +
                    "reason=$reason, current=${imageFormatToString(currentReader.imageFormat)}, " +
                    "requested=$requestedRawCaptureFormat, expectedRaw=${expectedFormat?.let(::imageFormatToString)}"
        )
        openCamera(surfaceTexture)
        return true
    }

    data class PhotoResolutionOptions(
        val previewSizes: List<Size>,
        val captureSizes: List<CameraUtils.CaptureSizeOption>,
        val autoPreviewSize: Size,
        val autoCaptureSize: Size,
    )

    fun getPhotoResolutionOptions(camera: CameraInfo): PhotoResolutionOptions {
        val currentState = _state.value
        val openCameraId = camera.getOpenCameraId()
        val requestedPhysicalId = resolveRequestedPhysicalCameraId(currentState, camera)
        val characteristics = requestedPhysicalId
            ?.let { getCameraCharacteristicsOrNull(it, "photo resolution options") }
            ?: getCameraCharacteristicsOrNull(openCameraId, "photo resolution options")
            ?: return PhotoResolutionOptions(
                previewSizes = emptyList(),
                captureSizes = emptyList(),
                autoPreviewSize = Size(1440, 1080),
                autoCaptureSize = Size(1920, 1080),
            )
        val captureFormat = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            currentState.useP010 &&
            isOutputFormatAdvertised(characteristics, ImageFormat.YCBCR_P010)
        ) {
            ImageFormat.YCBCR_P010
        } else {
            ImageFormat.YUV_420_888
        }
        val streamCameraId = requestedPhysicalId ?: openCameraId
        val includeHighResolution = "$streamCameraId:$captureFormat" !in failedHighResolutionCaptureProfiles
        return PhotoResolutionOptions(
            previewSizes = CameraUtils.getSupportedPreviewSizes(characteristics),
            captureSizes = CameraUtils.getSupportedCaptureSizes(
                characteristics = characteristics,
                format = captureFormat,
                includeHighResolution = includeHighResolution,
            ),
            autoPreviewSize = CameraUtils.getFixedPreviewSize(characteristics, currentState.aspectRatio),
            autoCaptureSize = CameraUtils.selectCaptureSize(
                characteristics = characteristics,
                aspectRatio = currentState.aspectRatio,
                format = captureFormat,
                includeHighResolution = includeHighResolution,
            ).size,
        )
    }

    fun setPhotoPreviewResolutions(resolutions: Map<String, Size>) {
        val previous = _state.value.photoPreviewResolutions
        if (previous == resolutions) return
        _state.update { it.copy(photoPreviewResolutions = resolutions) }
        cameraHandler?.let { handler ->
            handler.removeCallbacks(applyPhotoResolutionChange)
            handler.post(applyPhotoResolutionChange)
        }
    }

    fun setPhotoCaptureResolutions(resolutions: Map<String, Size>) {
        val previous = _state.value.photoCaptureResolutions
        if (previous == resolutions) return
        _state.update { it.copy(photoCaptureResolutions = resolutions) }
        cameraHandler?.let { handler ->
            handler.removeCallbacks(applyPhotoResolutionChange)
            handler.post(applyPhotoResolutionChange)
        }
    }

    private fun restartCameraForPhotoResolutionChange(reason: String): Boolean {
        val currentState = _state.value
        if (!currentState.captureMode.isPhoto || cameraDevice == null || ultraHighResolutionAttempt != null) {
            return false
        }
        val streamCameraId = activeOutputPhysicalCameraId ?: activeOpenCameraId
        val characteristics = if (streamCameraId.isEmpty()) {
            getActiveOpenCameraCharacteristics()
        } else {
            getCameraCharacteristicsOrNull(streamCameraId, "photo resolution update")
        } ?: return false

        val cameraId = currentState.currentCameraId
        val expectedPreviewSize = CameraUtils.getFixedPreviewSize(
            characteristics,
            currentState.aspectRatio,
            preferredSize = currentState.photoPreviewResolutions[cameraId],
        )
        val previewChanged = expectedPreviewSize != currentState.currentPreviewSize

        val currentReader = imageReader
        val captureChanged = if (currentReader != null && !isRawCaptureReader(currentReader)) {
            val captureFormat = currentReader.imageFormat
            val highResProfile = "$streamCameraId:$captureFormat"
            val expectedCaptureSize = CameraUtils.selectCaptureSize(
                characteristics = characteristics,
                aspectRatio = currentState.aspectRatio,
                format = captureFormat,
                includeHighResolution = highResProfile !in failedHighResolutionCaptureProfiles,
                preferredSize = currentState.photoCaptureResolutions[cameraId],
            ).size
            expectedCaptureSize != currentState.currentCaptureSize
        } else {
            false
        }

        if (!previewChanged && !captureChanged) return false

        val surfaceTexture = previewSurfaceTexture ?: return false
        if (currentState.isCapturing || photoCaptures.isNotEmpty()) {
            cameraHandler?.let { handler ->
                handler.removeCallbacks(applyPhotoResolutionChange)
                handler.postDelayed(applyPhotoResolutionChange, RAW_CAPTURE_OUTPUT_RETRY_MS)
            }
            return false
        }

        PLog.i(
            TAG,
            "Restarting camera for photo resolution update: reason=$reason, camera=$cameraId, " +
                "previewChanged=$previewChanged, captureChanged=$captureChanged"
        )
        openCamera(surfaceTexture)
        return true
    }

// ==================== 统一参数配置 ====================

    private fun resolveFaceDetectMode(availableModes: IntArray, maximumFaceCount: Int): Int {
        if (maximumFaceCount <= 0) {
            return CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
        }
        return when {
            availableModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL) ->
                CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL

            availableModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE) ->
                CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE

            else -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
        }
    }

    private fun faceDetectModeName(mode: Int): String {
        return when (mode) {
            CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL -> "FULL"
            CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE -> "SIMPLE"
            else -> "OFF"
        }
    }

    /**
     * 将当前状态中的相机参数应用到 CaptureRequest.Builder
     *
     * 统一应用共享参数，并显式处理预览与拍摄阶段的必要差异
     *
     * @param builder 需要配置的 Builder
     * @param isCapture 是否为拍摄请求（预览时某些参数有限制）
     * @param isRawCapture 是否为 RAW 拍摄请求（跳过 RAW 不需要的 ISP 后处理参数）
     * @param useStillFlashAeMode 是否强制进入静态拍摄的闪光 AE 流程；全自动曝光下的强制闪光预览在设备支持
     * ON_ALWAYS_FLASH 时也会使用同一 AE 模式，预闪和主闪由同一闪光 AE 流程控制
     * @param useStillFlashTrigger 是否允许当前请求本身触发 SINGLE 闪光；会话更新和预览请求必须关闭
     * @param currentState 本次请求使用的设置；单帧闪光从预闪到主闪使用快门按下时的快照
     */
    private fun applyBaseCameraSettings(
        builder: CaptureRequest.Builder,
        isCapture: Boolean = false,
        isRawCapture: Boolean = false,
        disableZslForHdrCapture: Boolean = false,
        useStillFlashAeMode: Boolean = isCapture,
        useStillFlashTrigger: Boolean = isCapture,
        currentState: CameraState = _state.value,
    ) {
        // 1. 曝光设置
        applyExposureSettings(
            builder = builder,
            state = currentState,
            isCapture = isCapture,
            useStillFlashAeMode = useStillFlashAeMode
        )

        // 2. 白平衡设置
        applyWhiteBalanceSettings(builder, currentState, isCapture)

        // 3. 闪光灯设置（触发权限与 AE 模式分开控制）
        applyFlashSettings(builder, currentState, isCapture, useStillFlashTrigger)

        // 4. 变焦设置
        applyZoomSettings(builder, currentState)

        // 5. 对焦设置
        applyFocusSettings(builder, currentState)

        if (!isRawCapture) {
            // 6. 图像质量设置（锐化、降噪）
            applyEdgeSettings(builder, currentState)
            if (isCapture) {
                applyNoiseReductionSettings(builder, currentState, isCapture = true)
            }

        }

        // 8. 防抖设置
        applyStabilizationSettings(builder, currentState, isCapture)

        if (!isRawCapture) {
            // 9. 静态拍照后处理质量设置
            applyStillPostProcessingSettings(builder, currentState, isCapture)
        }

        // 10. 统计信息设置
        if (availableLensShadingMapModes.contains(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)) {
            builder.set(
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
            )
        }
        if (faceDetectMode != CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF) {
            builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceDetectMode)
        }

        if (disableZslForHdrCapture) {
            setZslDisabledIfSupported(builder)
        }
        val ultraProfile = ultraHighResolutionAttempt?.profile
        if (ultraProfile == null) {
            applyVendorCaptureSettings(builder, isCapture)
            applyCustomVendorCaptureRequestKeys(builder, isCapture)
        } else if (!isCapture) {
            ultraProfile.applyPreviewParameters(builder)
        }
        applyPhysicalApertureSettings(builder, currentState)
        if (!isCapture) {
            // Preview NR is a pipeline constraint, including custom request keys and RAW preview.
            applyNoiseReductionSettings(builder, currentState, isCapture = false)
        }
        if (isCapture) {
            PLog.i(
                TAG,
                "RAW_CROP_TRACE stage=CAMERA2_REQUEST isRaw=$isRawCapture " +
                    "selectedCamera=${currentState.currentCameraId} openCamera=${getActiveOpenCameraId()} " +
                    "physicalOutput=$activeOutputPhysicalCameraId stateZoom=${currentState.zoomRatio} " +
                    "requestZoom=${builder.get(CaptureRequest.CONTROL_ZOOM_RATIO)} " +
                    "requestScalerCrop=${builder.get(CaptureRequest.SCALER_CROP_REGION)} " +
                    "requestDistortion=${builder.get(CaptureRequest.DISTORTION_CORRECTION_MODE)}"
            )
        }
    }

    private fun refreshLensApertureCapabilities(cameraId: String, builder: CaptureRequest.Builder) {
        val characteristics = getCameraCharacteristicsOrNull(cameraId, "lens aperture")
        val logicalCharacteristics = getActiveOpenCameraCharacteristics()
            ?.takeIf { cameraId != activeOpenCameraId && cameraId in it.physicalCameraIds }
        val supportsStandardControl = supportsManualSensorExposure &&
            isCaptureRequestKeyAvailable(CaptureRequest.LENS_APERTURE.name)
        val capabilities = LensApertureControl.readCapabilities(
            activeOpenCameraId, characteristics, logicalCharacteristics, builder, supportsStandardControl,
        )
        val sameLens = apertureCameraId == cameraId
        lensAperture = capabilities
        apertureCameraId = cameraId
        val control = capabilities.control
        val apertures = control?.apertures.orEmpty()
        _state.update {
            if (it.currentCameraId != apertureSelectedCameraId) return@update it
            it.copy(
                physicalAperture = it.physicalAperture.takeIf { sameLens } ?: capabilities.fixedAperture,
                availableApertures = apertures,
                requestedPhysicalAperture = requestedAperturesByCamera[cameraId]?.takeIf { it in apertures },
            ).withAperturePriorityShutterLimit()
        }
        if (!sameLens) {
            PLog.d(TAG, "Aperture capabilities: camera=$cameraId, fixed=${capabilities.fixedAperture}, " +
                "available=$apertures, requiresManualExposure=${control?.requiresManualExposure}")
        }
    }

    private fun updatePhysicalApertureFromResult(result: TotalCaptureResult) {
        val outputPhysicalId = activeOutputPhysicalCameraId
        val logicalPhysicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val physicalId = outputPhysicalId ?: logicalPhysicalId
        val cameraId = physicalId ?: apertureCameraId ?: activeOpenCameraId
        val builder = previewRequestBuilder ?: return
        val lensChanged = cameraId != apertureCameraId
        val previousControl = lensAperture.control?.takeIf {
            lensChanged && (!it.requiresManualExposure || !_state.value.isApertureAuto)
        }
        if (lensChanged) {
            refreshLensApertureCapabilities(cameraId, builder)
        }

        val logicalAperture = result.readPhysicalAperture(cameraId)
        val actualAperture = if (outputPhysicalId == null && logicalAperture != null) {
            logicalAperture
        } else {
            physicalId?.let { result.physicalCameraResults[it]?.readPhysicalAperture(it) }
                ?: logicalAperture.takeIf {
                    logicalPhysicalId == outputPhysicalId ||
                        (logicalPhysicalId == null && lensAperture.fixedAperture == null)
                }
        }
        val state = _state.value
        if (actualAperture != null && actualAperture != state.physicalAperture) {
            _state.update {
                if (it.currentCameraId == apertureSelectedCameraId) {
                    it.copy(physicalAperture = actualAperture)
                } else it
            }
        }

        val hasApertureRequest = !state.isApertureAuto || lensAperture.control?.requiresManualExposure == false
        if (lensChanged && (previousControl != null || hasApertureRequest)) {
            previousControl?.clearFrom(builder, defaultPreviewAperture)
            if (previousControl != null) applyCustomVendorCaptureRequestKeys(builder, isCapture = false)
            updatePreviewExposureAndFlash()
        }
    }

    private fun applyPhysicalApertureSettings(builder: CaptureRequest.Builder, state: CameraState) {
        if (state.currentCameraId != apertureSelectedCameraId) return
        val control = lensAperture.control ?: return
        val aperture = state.requestedPhysicalAperture?.takeIf { it in control.apertures }
        if (control.requiresManualExposure &&
            builder.get(CaptureRequest.CONTROL_AE_MODE) != CaptureRequest.CONTROL_AE_MODE_OFF
        ) return
        control.applyTo(builder, aperture)
    }

    private fun forcedVendorSessionParameterValues(state: CameraState): Map<VendorCaptureKey, Int> {
        val lensId = state.currentCameraId
        val settings = state.vendorCaptureSettingsByLens.settingsFor(lensId)
        if (!settings.isEnabled) return emptyMap()

        return settings.values.filterKeys { key ->
            FORCED_VENDOR_SESSION_PARAMETER_KEYS.contains(key)
        }
    }

    private fun customVendorSessionParameterKeys(state: CameraState): List<CustomVendorKey> {
        return customVendorKeysFor(state, CustomVendorKeyTarget.SESSION_PARAMETER)
    }

    private fun customVendorKeysFor(state: CameraState, target: CustomVendorKeyTarget): List<CustomVendorKey> {
        val keys = state.customVendorKeySettings.keysFor(cameraId = state.currentCameraId, target = target)
        val modeKeys = if (state.captureMode == CaptureMode.PORTRAIT) {
            keys.filterNot { key ->
                key.keyName == CaptureRequest.EDGE_MODE.name || key.keyName == CaptureRequest.NOISE_REDUCTION_MODE.name
            }
        } else keys
        return if (Xiaomi17UltraOpticalZoom.supports(state.getCurrentCameraInfo())) {
            modeKeys.filterNot { Xiaomi17UltraOpticalZoom.ownsTag(it.keyName) }
        } else modeKeys
    }

    private fun applyVendorCaptureSettings(builder: CaptureRequest.Builder, isCapture: Boolean) {
        val state = _state.value
        val lensId = state.currentCameraId
        val settings = state.vendorCaptureSettingsByLens.settingsFor(lensId)
        if (!settings.isEnabled) return

        applyVendorCaptureSettings(
            builder = builder,
            lensId = lensId,
            values = settings.values,
            target = if (isCapture) "capture" else "preview"
        )
    }

    private fun applyVendorCaptureSettings(
        builder: CaptureRequest.Builder,
        lensId: String,
        values: Map<VendorCaptureKey, Int>,
        target: String
    ) {
        values.forEach { (key, value) ->
            val normalizedValue = key.normalizeValue(value)
            try {
                when (key.valueType) {
                    VendorCaptureValueType.INT -> {
                        builder.set(
                            CaptureRequest.Key(key.requestKeyName, Int::class.java),
                            normalizedValue
                        )
                    }

                    VendorCaptureValueType.BYTE -> {
                        builder.set(
                            CaptureRequest.Key(key.requestKeyName, Byte::class.java),
                            normalizedValue.toByte()
                        )
                    }
                }
                PLog.d(TAG, "Applied vendor $target key for lens $lensId: ${key.requestKeyName}=$normalizedValue")
            } catch (e: Exception) {
                PLog.w(TAG, "Failed to apply vendor $target key for lens $lensId: ${key.requestKeyName}", e)
            }
        }
    }

    private fun applyCustomVendorCaptureRequestKeys(
        builder: CaptureRequest.Builder,
        isCapture: Boolean
    ) {
        val state = _state.value
        val lensId = state.currentCameraId
        val keys = customVendorKeysFor(state, CustomVendorKeyTarget.CAPTURE_REQUEST)
        applyCustomVendorKeys(
            builder = builder,
            lensId = lensId,
            keys = keys,
            target = if (isCapture) "capture" else "preview"
        )
    }

    private fun applyCustomVendorKeys(
        builder: CaptureRequest.Builder,
        lensId: String,
        keys: List<CustomVendorKey>,
        target: String
    ) {
        keys.forEach { key ->
            try {
                when (key.valueType) {
                    CustomVendorKeyValueType.INT32 -> {
                        builder.set(
                            CaptureRequest.Key(key.keyName, Int::class.java),
                            key.normalizedValue
                        )
                    }

                    CustomVendorKeyValueType.U8 -> {
                        // Camera2 exposes byte vendor tags as Java Byte. Values 128..255
                        // keep their unsigned bit pattern when converted to Byte.
                        builder.set(
                            CaptureRequest.Key(key.keyName, Byte::class.java),
                            key.normalizedValue.toByte()
                        )
                    }
                }
                PLog.d(
                    TAG,
                    "Applied custom vendor $target key for lens $lensId: " +
                        "${key.keyName}=${key.normalizedValue} (${key.valueType})"
                )
            } catch (e: Exception) {
                PLog.w(
                    TAG,
                    "Failed to apply custom vendor $target key for lens $lensId: ${key.keyName}",
                    e
                )
            }
        }
    }

    private fun isCaptureRequestKeyAvailable(requestKeyName: String): Boolean {
        val keyNames = availableCaptureRequestKeyNames
            ?: loadAvailableCaptureRequestKeyNames(getActiveOpenCameraCharacteristics()).also {
                availableCaptureRequestKeyNames = it
            }
        return keyNames.contains(requestKeyName)
    }

    private fun loadAvailableCaptureRequestKeyNames(characteristics: CameraCharacteristics?): Set<String> {
        if (characteristics == null) return emptySet()
        return try {
            characteristics.availableCaptureRequestKeys
                .map { it.name }
                .toSet()
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to query available capture request keys", e)
            emptySet()
        }
    }

    private fun loadAvailableColorCorrectionModes(characteristics: CameraCharacteristics): IntArray {
        return if (Build.VERSION.SDK_INT >= 36) {
            characteristics.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_MODES)
                ?: intArrayOf(
                    CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX,
                    CameraMetadata.COLOR_CORRECTION_MODE_FAST,
                    CameraMetadata.COLOR_CORRECTION_MODE_HIGH_QUALITY
                )
        } else {
            intArrayOf(
                CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX,
                CameraMetadata.COLOR_CORRECTION_MODE_FAST,
                CameraMetadata.COLOR_CORRECTION_MODE_HIGH_QUALITY
            )
        }
    }

    private fun loadCctWhiteBalanceRange(characteristics: CameraCharacteristics): Range<Int>? {
        if (Build.VERSION.SDK_INT < 36 ||
            CameraMetadata.COLOR_CORRECTION_MODE_CCT !in availableColorCorrectionModes ||
            CameraMetadata.CONTROL_AWB_MODE_OFF !in availableAwbModes ||
            !isCaptureRequestKeyAvailable(CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE.name) ||
            !isCaptureRequestKeyAvailable(CaptureRequest.COLOR_CORRECTION_COLOR_TINT.name)
        ) return null

        val advertised = characteristics.readMetadataOrNull(
            CameraCharacteristics.COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE
        ) ?: return null
        val lower = maxOf(advertised.lower, calibratedWhiteBalanceRange.lower)
        val upper = minOf(advertised.upper, calibratedWhiteBalanceRange.upper)
        return if (lower < upper) Range(lower, upper) else null
    }

    private fun usesSensorCalibratedWhiteBalance(): Boolean {
        return whiteBalanceCalibration != null &&
            isManualPostProcessingSupported &&
            CameraMetadata.CONTROL_AWB_MODE_OFF in availableAwbModes &&
            CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX in availableColorCorrectionModes &&
            isCaptureRequestKeyAvailable(CaptureRequest.COLOR_CORRECTION_MODE.name) &&
            isCaptureRequestKeyAvailable(CaptureRequest.COLOR_CORRECTION_GAINS.name) &&
            isCaptureRequestKeyAvailable(CaptureRequest.COLOR_CORRECTION_TRANSFORM.name)
    }

    private fun canAdjustManualWhiteBalance(): Boolean =
        latestAutoWhiteBalanceReference != null || cctWhiteBalanceRange != null

    private fun whiteBalanceTemperatureRange(useMatrix: Boolean): Range<Int> =
        if (useMatrix) calibratedWhiteBalanceRange else cctWhiteBalanceRange ?: calibratedWhiteBalanceRange

    private fun configureWhiteBalanceOutput(
        cameraId: String,
        characteristics: CameraCharacteristics?,
        preserveManualTemperature: Boolean = false,
    ) {
        val state = _state.value
        pendingRetainedAwbTemperature = if (preserveManualTemperature) {
            pendingRetainedAwbTemperature ?: state.awbTemperature.takeIf {
                state.awbMode == CameraMetadata.CONTROL_AWB_MODE_OFF
            }
        } else null
        whiteBalanceCameraId = cameraId
        whiteBalanceCalibration = characteristics?.let(CameraWhiteBalanceCalibration::fromCharacteristics)
        latestAutoWhiteBalanceReference = null
        val range = whiteBalanceTemperatureRange(useMatrix = false)
        _state.update {
            it.copy(
                awbMode = it.awbMode.takeIf {
                    it != CameraMetadata.CONTROL_AWB_MODE_OFF && it in availableAwbModes
                } ?: CameraMetadata.CONTROL_AWB_MODE_AUTO,
                manualWhiteBalanceMatrix = null,
                actualAwbTemperature = null,
                actualAwbTint = null,
                actualAwbGains = null,
                supportsCctWhiteBalance = cctWhiteBalanceRange != null,
                canAdjustWhiteBalance = canAdjustManualWhiteBalance(),
                awbTemperatureMin = range.lower,
                awbTemperatureMax = range.upper,
            )
        }
        PLog.d(
            TAG,
            "White balance output: camera=$cameraId, calibrated=${usesSensorCalibratedWhiteBalance()}, " +
                "CCT=$cctWhiteBalanceRange"
        )
    }

    private fun switchWhiteBalanceOutput(cameraId: String): Boolean {
        if (cameraId == whiteBalanceCameraId) return false
        configureWhiteBalanceOutput(
            cameraId,
            getCameraCharacteristicsOrNull(cameraId, "white balance"),
            preserveManualTemperature = true,
        )
        return true
    }

    private fun updateWhiteBalanceFromPreview(result: TotalCaptureResult) {
        val logicalPhysicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val physicalId = activeOutputPhysicalCameraId ?: logicalPhysicalId
        val manualMode = CameraMetadata.CONTROL_AWB_MODE_OFF
        val wasManual = _state.value.awbMode == manualMode
        val outputChanged = physicalId?.let(::switchWhiteBalanceOutput) == true
        val state = _state.value
        val frame = physicalId?.let { result.physicalCameraResults[it] }
            ?: result.takeIf { logicalPhysicalId == null || logicalPhysicalId == physicalId }
        val resultMode = frame?.get(CaptureResult.CONTROL_AWB_MODE)
            ?: result.get(CaptureResult.CONTROL_AWB_MODE)
        val awbState = frame?.get(CaptureResult.CONTROL_AWB_STATE)
            ?: result.get(CaptureResult.CONTROL_AWB_STATE)
        if (frame != null && resultMode == state.awbMode) {
            val gains = frame.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_GAINS, whiteBalanceCameraId)
            // The CCT result fields describe the manual CCT mode. Auto uses the applied gains.
            val isNativeCct = Build.VERSION.SDK_INT >= 36 && resultMode == manualMode &&
                frame.get(CaptureResult.COLOR_CORRECTION_MODE) == CaptureResult.COLOR_CORRECTION_MODE_CCT
            val temperature = if (isNativeCct) {
                frame.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_COLOR_TEMPERATURE, whiteBalanceCameraId)
                    ?.takeIf { it > 0 }
            } else if (resultMode != manualMode && gains != null) {
                whiteBalanceCalibration?.estimateTemperature(gains)
            } else null
            val tint = if (isNativeCct) {
                frame.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_COLOR_TINT, whiteBalanceCameraId)
            } else null
            val awbReady = resultMode != CameraMetadata.CONTROL_AWB_MODE_AUTO ||
                awbState != CaptureResult.CONTROL_AWB_STATE_INACTIVE
            if (resultMode != manualMode && awbReady && temperature != null && gains != null &&
                gains.hasValidWhiteBalanceGains() && usesSensorCalibratedWhiteBalance()
            ) {
                val transform = frame.readMetadataOrNull(CaptureResult.COLOR_CORRECTION_TRANSFORM, whiteBalanceCameraId)
                if (transform != null && transform.hasValidColorCorrectionTransform()) {
                    latestAutoWhiteBalanceReference = AutoWhiteBalanceReference(
                        temperature, ManualWhiteBalanceMatrix(gains, transform),
                    )
                }
            }
            val useMatrix = if (state.awbMode == manualMode) {
                state.manualWhiteBalanceMatrix != null
            } else {
                latestAutoWhiteBalanceReference != null
            }
            val range = whiteBalanceTemperatureRange(useMatrix)
            _state.update {
                it.copy(
                    actualAwbTemperature = temperature,
                    actualAwbTint = tint,
                    actualAwbGains = gains?.toStateGains(),
                    canAdjustWhiteBalance = canAdjustManualWhiteBalance(),
                    awbTemperatureMin = range.lower,
                    awbTemperatureMax = range.upper,
                )
            }
        }
        val pendingTemperature = pendingRetainedAwbTemperature
        val canRestorePendingTemperature = if (usesSensorCalibratedWhiteBalance()) {
            latestAutoWhiteBalanceReference != null && resultMode != manualMode
        } else {
            cctWhiteBalanceRange != null
        }
        if (pendingTemperature != null && canRestorePendingTemperature) {
            setAwbTemperature(pendingTemperature)
        } else if (outputChanged && wasManual) {
            updatePreviewWhiteBalance()
        }
    }

    private fun RggbChannelVector.hasValidWhiteBalanceGains(): Boolean =
        minOf(red, greenEven, greenOdd, blue) > 0f && maxOf(red, greenEven, greenOdd, blue).isFinite()

    private fun ColorSpaceTransform.hasValidColorCorrectionTransform(): Boolean {
        val m = extractMatrix3x3(this)
        if (!m.all(Float::isFinite)) return false
        val row0Sum = m[0] + m[1] + m[2]
        val row1Sum = m[3] + m[4] + m[5]
        val row2Sum = m[6] + m[7] + m[8]
        if (minOf(row0Sum, row1Sum, row2Sum) <= 0f) return false
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])
        return det.isFinite() && det > 1e-4f
    }

    private fun RggbChannelVector.toStateGains(): WhiteBalanceGains {
        return WhiteBalanceGains(
            red = red,
            greenEven = greenEven,
            greenOdd = greenOdd,
            blue = blue
        )
    }

    private fun setZslDisabledIfSupported(builder: CaptureRequest.Builder) {
        if (!isZslControlAvailable()) return
        builder.set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
    }

    private fun isZslControlAvailable(): Boolean {
        isZslControlSupported?.let { return it }
        val supported = try {
            getActiveOpenCameraCharacteristics()
                ?.availableCaptureRequestKeys
                ?.contains(CaptureRequest.CONTROL_ENABLE_ZSL)
                ?: true
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to query available capture request keys for ZSL control", e)
            true
        }
        isZslControlSupported = supported
        if (!supported) {
            PLog.i(TAG, "CONTROL_ENABLE_ZSL is not listed in available capture request keys")
        }
        return supported
    }

    /**
     * 应用连续自动对焦设置。
     *
     * 一些设备不会很好地处理未声明支持的 AF 模式，或者在单次 AF 触发后保持旧触发状态。
     * 这里统一按能力选择默认 AF 模式，并显式复位触发器，避免预览请求停在不稳定状态。
     */
    private fun applyAutoFocusSettings(builder: CaptureRequest.Builder, state: CameraState) {
        val afMode = resolveAutoFocusMode(state.captureMode)

        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)

        if (_state.value.currentAfMode != afMode) {
            _state.value = _state.value.copy(currentAfMode = afMode)
        }
    }

    private fun applyFocusSettings(builder: CaptureRequest.Builder, state: CameraState) {
        if (applyFrozenCaptureFocus(builder)) return
        if (state.isAutoFocus) {
            applyAutoFocusSettings(builder, state)
            return
        }

        val clampedDistance = if (state.minimumFocusDistance > 0f) {
            state.focusDistance.coerceIn(0f, state.minimumFocusDistance)
        } else {
            0f
        }

        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, clampedDistance)

        if (_state.value.currentAfMode != CaptureRequest.CONTROL_AF_MODE_OFF) {
            _state.value = _state.value.copy(currentAfMode = CaptureRequest.CONTROL_AF_MODE_OFF)
        }
    }

    /** Keep preview updates from resetting the single-flash AF sweep/lock. */
    private fun applyFrozenCaptureFocus(builder: CaptureRequest.Builder): Boolean {
        if (!isCaptureFocusFrozen) return false
        val afMode = stillFlashAfMode ?: return false
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
        if (afMode == CaptureRequest.CONTROL_AF_MODE_OFF) {
            stillFlashFocusDistance?.let { builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, it) }
        }
        return true
    }

    private fun resolveAutoFocusMode(captureMode: CaptureMode): Int {
        if (availableAfModes.isEmpty()) {
            return CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        }

        val preferredModes = if (captureMode == CaptureMode.VIDEO) {
            intArrayOf(
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                CaptureRequest.CONTROL_AF_MODE_AUTO,
                CaptureRequest.CONTROL_AF_MODE_OFF
            )
        } else {
            intArrayOf(
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO,
                CaptureRequest.CONTROL_AF_MODE_AUTO,
                CaptureRequest.CONTROL_AF_MODE_OFF
            )
        }

        return preferredModes.firstOrNull { availableAfModes.contains(it) }
            ?: availableAfModes.first()
    }

    private fun getMaxPreviewExposureTime(state: CameraState): Long {
        return state.getPreviewExposureTimeLimitNs()
    }

    private fun coerceManualShutterSpeed(state: CameraState, value: Long): Long {
        val range = state.getManualShutterSpeedRange()
        return value.coerceIn(range.lower, range.upper)
    }

    private fun coercePreviewExposureTime(state: CameraState): Long {
        return state.shutterSpeed.coerceAtMost(getMaxPreviewExposureTime(state))
    }

    /**
     * 应用曝光设置
     *
     * 统一管理 CONTROL_AE_MODE，确保与闪光灯模式正确配合
     */
    private fun resolveSupportedAeMode(preferredMode: Int): Int {
        if (availableAeModes.contains(preferredMode)) return preferredMode
        if (availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON)) {
            return CaptureRequest.CONTROL_AE_MODE_ON
        }
        if (availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF)) {
            return CaptureRequest.CONTROL_AE_MODE_OFF
        }
        // CameraX deliberately falls back to OFF instead of selecting an arbitrary AE mode.
        // This is also required for FLASH_MODE_TORCH, whose AE mode may only be ON or OFF.
        return CaptureRequest.CONTROL_AE_MODE_OFF
    }

    private fun isAePrecaptureSupported(): Boolean {
        return cachedHardwareLevel != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY &&
            isCaptureRequestKeyAvailable(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER.name)
    }

    private fun setAePrecaptureTriggerIfSupported(
        builder: CaptureRequest.Builder,
        trigger: Int,
    ) {
        if (isAePrecaptureSupported()) {
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, trigger)
        }
    }

    private fun resolveStillFlashAeMode(): Int {
        return if (availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)) {
            resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
        } else {
            resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
        }
    }

    private fun shouldUsePreviewStillFlashAeMode(state: CameraState): Boolean {
        return isFlashSupported &&
            state.captureMode.isPhoto &&
            state.flashMode == CameraMetadata.FLASH_MODE_SINGLE &&
            usesCameraAutoExposure(state) &&
            availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
    }

    private fun usesCameraAutoExposure(state: CameraState): Boolean =
        state.isAutoExposure || !supportsManualSensorExposure

    private fun applyExposureSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
        isCapture: Boolean,
        useStillFlashAeMode: Boolean = isCapture
    ) {
        if (state.captureMode == CaptureMode.VIDEO) {
            applyVideoFpsRange(builder, state.videoConfig.fps.fps)
        }

        val effectiveUseStillFlashAeMode = useStillFlashAeMode ||
            (!isCapture && shouldUsePreviewStillFlashAeMode(state))

        val useCameraAe = usesCameraAutoExposure(state)
        val aeMode = when {
            !useCameraAe -> CaptureRequest.CONTROL_AE_MODE_OFF
            isScreenFlashCaptureActive && isExternalFlashAeModeSupported() ->
                CaptureRequest.CONTROL_AE_MODE_ON_EXTERNAL_FLASH
            isFlashSupported && state.captureMode.isPhoto &&
                state.flashMode == CameraMetadata.FLASH_MODE_SINGLE &&
                effectiveUseStillFlashAeMode -> resolveStillFlashAeMode()
            else -> resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
        }

        builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)

        if (useCameraAe) {
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, state.exposureCompensation)
        } else {
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, state.iso)
            val exposureTime = if (isCapture) state.shutterSpeed else coercePreviewExposureTime(state)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureTime)

            // 仅在实际长曝光超出预览帧周期时降低帧率范围，避免常规手动快门触发 sensor 模式切换
            if (isCapture &&
                state.captureMode.isPhoto &&
                state.shutterSpeed > getMaxPreviewExposureTime(state)
            ) {
                try {
                    val characteristics = getActiveOpenCameraCharacteristics() ?: return
                    val availableFpsRanges =
                        characteristics.readMetadataOrNull(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    val lowestFpsRange = availableFpsRanges?.minByOrNull { it.upper }
                    lowestFpsRange?.let {
                        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
                    }
                } catch (e: Exception) {
                    PLog.e(TAG, "Failed to set FPS range", e)
                }
            }
        }
    }

    private fun calculateRawMinShutterAdjustedExposure(
        state: CameraState,
        baseIso: Int,
        baseShutter: Long
    ): Pair<Int, Long> {
        if (!shouldApplyRawMinShutterLimit(state)) {
            return Pair(baseIso, baseShutter)
        }
        if (baseIso <= 0 || baseShutter <= 0L) return Pair(baseIso, baseShutter)

        val isoRange = state.getIsoRange()
        val shutterRange = state.getShutterSpeedRange()
        val targetShutterLimit = state.rawMinShutterSpeedNs.coerceIn(shutterRange.lower, shutterRange.upper)
        if (baseShutter == targetShutterLimit) return Pair(baseIso, baseShutter)

        val exposureProduct = baseIso.toDouble() * baseShutter.toDouble()
        val adjusted = if (baseShutter < targetShutterLimit) {
            if (baseIso <= isoRange.lower) {
                Pair(baseIso, baseShutter)
            } else {
                val isoAtLimit = (exposureProduct / targetShutterLimit).roundToInt()
                if (isoAtLimit >= isoRange.lower) {
                    Pair(isoAtLimit.coerceIn(isoRange.lower, isoRange.upper), targetShutterLimit)
                } else {
                    val shutterAtMinIso = (exposureProduct / isoRange.lower).roundToLong()
                        .coerceIn(baseShutter, targetShutterLimit)
                        .coerceIn(shutterRange.lower, shutterRange.upper)
                    Pair(isoRange.lower, shutterAtMinIso)
                }
            }
        } else {
            val isoAtLimit = (exposureProduct / targetShutterLimit).roundToInt()
            if (isoAtLimit <= isoRange.upper) {
                Pair(isoAtLimit.coerceIn(isoRange.lower, isoRange.upper), targetShutterLimit)
            } else {
                val shutterAtMaxIso = (exposureProduct / isoRange.upper).roundToLong()
                    .coerceIn(targetShutterLimit, baseShutter)
                    .coerceIn(shutterRange.lower, shutterRange.upper)
                Pair(isoRange.upper, shutterAtMaxIso)
            }
        }

        if (adjusted.first != baseIso || adjusted.second != baseShutter) {
            PLog.d(
                TAG,
                "RAW min shutter override: ISO=$baseIso->${adjusted.first}, shutter=$baseShutter->${adjusted.second}, min=$targetShutterLimit"
            )
        }
        return adjusted
    }

    private fun shouldApplyRawMinShutterLimit(state: CameraState): Boolean {
        return supportsManualSensorExposure &&
                state.captureMode.isPhoto &&
                state.rawMinShutterSpeedNs > 0L &&
                state.isIsoAuto &&
                state.isShutterSpeedAuto &&
                state.flashMode != CameraMetadata.FLASH_MODE_SINGLE
    }

    private fun applyVideoFpsRange(builder: CaptureRequest.Builder, targetFps: Int) {
        val characteristics = getActiveOpenCameraCharacteristics() ?: return
        val availableRanges =
            characteristics.readMetadataOrNull(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return

        // 寻找完全匹配的固定帧率区间，例如 [60, 60]
        val exactRange = availableRanges.firstOrNull { it.lower == targetFps && it.upper == targetFps }

        val resolvedRange = if (exactRange != null) {
            exactRange
        } else {
            // 如果设备未宣传 [60, 60]，但为了稳定吐出 60fps，我们强行构造并锁定固定区间 [targetFps, targetFps]
            val forced = android.util.Range(targetFps, targetFps)
            PLog.w(
                TAG,
                "Camera characteristics do not advertise exact $targetFps fps range, forcing $forced. " +
                    "Advertised ranges=${availableRanges.joinToString()}"
            )
            forced
        }
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, resolvedRange)
    }

    /**
     * 应用白平衡设置
     */
    private fun applyWhiteBalanceSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
        isCapture: Boolean,
    ) {
        if (state.awbMode != CameraMetadata.CONTROL_AWB_MODE_OFF) {
            applyAutoWhiteBalanceSettings(builder, state, isCapture)
            return
        }

        val matrix = state.manualWhiteBalanceMatrix
        if (matrix != null) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, matrix.gains)
            builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, matrix.transform)
        } else if (Build.VERSION.SDK_INT >= 36) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_CCT)
            builder.set(CaptureRequest.COLOR_CORRECTION_COLOR_TEMPERATURE, state.awbTemperature)
            builder.set(CaptureRequest.COLOR_CORRECTION_COLOR_TINT, 0)
        }
    }

    private fun applyAutoWhiteBalanceSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
        isCapture: Boolean
    ) {
        val requestedMode = state.awbMode
        val awbMode = if (availableAwbModes.isEmpty() || requestedMode in availableAwbModes) {
            requestedMode
        } else {
            CameraMetadata.CONTROL_AWB_MODE_AUTO
        }
        builder.set(CaptureRequest.CONTROL_AWB_MODE, awbMode)
        val shouldLockAwb = state.videoConfig.shouldLockWhiteBalance(
            captureMode = state.captureMode,
            isRecording = state.videoRecordingState.isRecording
        ) &&
            getActiveOpenCameraCharacteristics()
                ?.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
        builder.set(CaptureRequest.CONTROL_AWB_LOCK, shouldLockAwb)

        // 自动白平衡：拍照优先高质量色彩校正，预览维持快速路径
        if (isManualPostProcessingSupported || cctWhiteBalanceRange != null) {
            val colorCorrectionMode = if (
                isCapture && state.captureMode.isPhoto && isManualPostProcessingSupported
            ) {
                CaptureRequest.COLOR_CORRECTION_MODE_HIGH_QUALITY
            } else {
                CaptureRequest.COLOR_CORRECTION_MODE_FAST
            }
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, colorCorrectionMode)
        }
    }

    private fun extractMatrix3x3(transform: ColorSpaceTransform): FloatArray {
        return FloatArray(9) { index ->
            val row = index / 3
            val col = index % 3
            transform.getElement(col, row).toFloat()
        }
    }

    /**
     * 应用闪光灯设置
     *
     * 注意：只设置 FLASH_MODE，AE_MODE 由 applyExposureSettings 统一管理
     *
     * @param isCapture 是否为拍摄请求（预览时某些闪光模式需要特殊处理）
     */
    private fun applyFlashSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
        isCapture: Boolean,
        useStillFlashTrigger: Boolean = isCapture,
    ) {
        if (!isFlashSupported) {
            builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            return
        }

        if (state.captureMode == CaptureMode.VIDEO) {
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (state.videoConfig.torchEnabled) {
                    CameraMetadata.FLASH_MODE_TORCH
                } else {
                    CameraMetadata.FLASH_MODE_OFF
                }
            )
            return
        }

        when (state.flashMode) {
            CameraMetadata.FLASH_MODE_SINGLE -> {
                if (!usesCameraAutoExposure(state)) {
                    // Manual/semi-manual exposure has no AE precapture convergence.
                    // Fire a single flash only for the still request.
                    builder.set(
                        CaptureRequest.FLASH_MODE,
                        if (isCapture) {
                            CameraMetadata.FLASH_MODE_SINGLE
                        } else {
                            CameraMetadata.FLASH_MODE_OFF
                        }
                    )
                } else {
                    val alwaysFlashAeSupported = availableAeModes.contains(
                        CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                    )
                    if (alwaysFlashAeSupported) {
                        // AE_MODE_ON_ALWAYS_FLASH owns precapture and main-flash control.
                        builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                    } else {
                        // Some devices advertise AE_MODE_ON but not ON_ALWAYS_FLASH. Keep the
                        // repeating session at FLASH_OFF; only the one-shot precapture request
                        // and the final still request use FLASH_SINGLE.
                        builder.set(
                            CaptureRequest.FLASH_MODE,
                            if (isCapture || useStillFlashTrigger) {
                                CameraMetadata.FLASH_MODE_SINGLE
                            } else {
                                CameraMetadata.FLASH_MODE_OFF
                            }
                        )
                    }
                }
            }

            CameraMetadata.FLASH_MODE_TORCH -> {
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
            }

            else -> {
                builder.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
            }
        }
    }

    /**
     * 应用变焦设置
     */
    private fun applyZoomSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
    ) {
        val openCameraId = getActiveOpenCameraId()
        if (openCameraId.isEmpty()) return

        try {
            val characteristics = resolveZoomRequestCharacteristics(openCameraId)
            val camera = state.getCurrentCameraInfo()
            val zoomRatioRange = characteristics.readMetadataOrNull(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            val activeRect = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

            applyZoomRequestSettings(
                builder = builder,
                camera = camera,
                zoomRatio = clampZoomRatio(state.zoomRatio, camera, characteristics, zoomRatioRange),
                activeRect = activeRect,
                zoomRatioRange = zoomRatioRange,
                resetCropAtUnitZoom = false
            )
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to apply zoom settings", e)
        }
    }

    private fun resolveZoomRequestCharacteristics(openCameraId: String): CameraCharacteristics {
        val physicalCameraId = activeOutputPhysicalCameraId
        if (physicalCameraId != null) {
            getCameraCharacteristicsOrNull(physicalCameraId, "physical zoom request")?.let {
                return it
            }
        }
        return getCameraCharacteristicsCached(openCameraId)
    }

    private fun hasActiveXiaomiOpticalZoom(camera: CameraInfo?): Boolean =
        camera?.cameraId == activeOpenCameraId && activeOutputPhysicalCameraId == null &&
            Xiaomi17UltraOpticalZoom.supports(camera)

    private fun clampZoomRatio(
        ratio: Float,
        camera: CameraInfo?,
        characteristics: CameraCharacteristics,
        zoomRatioRange: Range<Float>?,
    ): Float {
        val maxDigitalZoom = zoomRatioRange?.upper
            ?: characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)
            ?: 1f
        val maxZoom = if (hasActiveXiaomiOpticalZoom(camera)) {
            maxOf(maxDigitalZoom, Xiaomi17UltraOpticalZoom.MAX_ZOOM_RATIO)
        } else maxDigitalZoom
        return ratio.coerceIn(zoomRatioRange?.lower ?: 1f, maxZoom)
    }

    private fun applyZoomRequestSettings(
        builder: CaptureRequest.Builder,
        camera: CameraInfo?,
        zoomRatio: Float,
        activeRect: Rect?,
        zoomRatioRange: android.util.Range<Float>?,
        resetCropAtUnitZoom: Boolean
    ) {
        if (hasActiveXiaomiOpticalZoom(camera)) {
            val focalLength = Xiaomi17UltraOpticalZoom.requestedFocalLengthMm(camera, zoomRatio)
            Xiaomi17UltraOpticalZoom.applyFocalLength(builder, focalLength)
            if (focalLength != null) {
                zoomRatioRange?.let { builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f) }
                // Let Camera2 use the full active array in the request's distortion coordinate space.
                builder.set(CaptureRequest.SCALER_CROP_REGION, null)
                return
            }
        }

        if (shouldUseControlZoomRatio(zoomRatioRange)) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio)
            return
        }

        activeRect ?: return
        if (zoomRatio <= 1f && !resetCropAtUnitZoom) return

        zoomRatioRange?.let {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
        }
        builder.set(CaptureRequest.SCALER_CROP_REGION, buildCenteredCropRegion(activeRect, zoomRatio))
    }

    private fun shouldUseControlZoomRatio(zoomRatioRange: android.util.Range<Float>?): Boolean {
        zoomRatioRange ?: return false
        return _state.value.availableCameras.size <= 1 || zoomRatioRange.lower < 1f
    }

    private fun buildCenteredCropRegion(activeRect: Rect, zoomRatio: Float): Rect {
        val safeZoomRatio = zoomRatio.coerceAtLeast(1f)
        if (safeZoomRatio == 1f) return Rect(activeRect)

        val cropWidth = (activeRect.width() / safeZoomRatio).roundToInt().coerceAtLeast(1)
        val cropHeight = (activeRect.height() / safeZoomRatio).roundToInt().coerceAtLeast(1)
        val cropLeft = activeRect.left + (activeRect.width() - cropWidth) / 2
        val cropTop = activeRect.top + (activeRect.height() - cropHeight) / 2
        return Rect(
            cropLeft,
            cropTop,
            cropLeft + cropWidth,
            cropTop + cropHeight
        )
    }

    private fun Rect.toCameraCoordinateRect(): CameraCoordinateRect {
        return CameraCoordinateRect(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
        )
    }

    private fun CameraCoordinateRect.toAndroidRect(): Rect {
        return Rect(left, top, right, bottom)
    }

    /**
     * 应用防抖设置
     *
     * 视频模式按用户选项启用 EIS/OIS。EIS+始终请求关闭 Camera2 EIS 和 HAL OIS；
     * 仅当 HAL 忽略 OIS OFF 时，才用逐时刻镜头内参或 OIS 位移修正滚快门网格。
     */
    private fun applyStabilizationSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
        isCapture: Boolean = false,
    ) {
        try {
            val enhancedSelected = when (state.captureMode) {
                CaptureMode.VIDEO -> state.videoConfig.stabilizationMode == VideoStabilizationMode.ENHANCED
                CaptureMode.PHOTO, CaptureMode.PORTRAIT -> state.isPhotoPreviewStabilizationEnabled && !isCapture
            }
            if (enhancedSelected) {
                // Some HALs advertise only OIS OFF while their preview template defaults to ON.
                // Both photo and video EIS+ must explicitly disable HAL stabilization, based on
                // request-key support rather than whether OIS ON is advertised.
                if (isCaptureRequestKeyAvailable(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE.name)) {
                    builder.set(
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
                    )
                }
                if (isCaptureRequestKeyAvailable(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE.name)) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF,
                    )
                }
                applyOisDataMode(builder, realtimeStabilizationCoordinator.shouldRequestOisSamples)
                return
            }
            if (state.captureMode == CaptureMode.VIDEO) {
                val mode = state.videoConfig.stabilizationMode
                val requestedVideoMode = resolveVideoStabilizationRequestMode(mode)
                requestedVideoMode?.let { videoStabilizationMode ->
                    builder.set(
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        videoStabilizationMode
                    )
                }
                if (availableOpticalStabilizationModes.contains(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                    )
                ) {
                    builder.set(
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        if (mode == VideoStabilizationMode.OIS) {
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                        } else {
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                        }
                    )
                }
                applyOisDataMode(builder, false)
                return
            }

            if (availableOpticalStabilizationModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
                builder.set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }
            applyOisDataMode(builder, false)
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to apply stabilization settings", e)
        }
    }

    private fun applyOisDataMode(builder: CaptureRequest.Builder, enabled: Boolean) {
        if (!isCaptureRequestKeyAvailable(CaptureRequest.STATISTICS_OIS_DATA_MODE.name)) return
        builder.set(
            CaptureRequest.STATISTICS_OIS_DATA_MODE,
            if (enabled) {
                CaptureRequest.STATISTICS_OIS_DATA_MODE_ON
            } else {
                CaptureRequest.STATISTICS_OIS_DATA_MODE_OFF
            },
        )
    }

    private fun resolveVideoStabilizationRequestMode(mode: VideoStabilizationMode): Int? {
        return when (mode) {
            VideoStabilizationMode.EIS -> when {
                isPreviewVideoStabilizationAvailable() ->
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION

                availableVideoStabilizationModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) ->
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON

                else -> null
            }

            VideoStabilizationMode.ENHANCED,
            VideoStabilizationMode.OIS,
            VideoStabilizationMode.OFF -> {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                    .takeIf { availableVideoStabilizationModes.contains(it) }
            }
        }
    }

    private fun isPreviewVideoStabilizationAvailable(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                availableVideoStabilizationModes.contains(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                )
    }

    /**
     * 应用锐化设置。
     *
     * 照片与视频使用各自的参数，视频预览和录制保持一致。
     *
     * @param builder 需要配置的 Builder
     * @param currentState 当前拍摄模式及多帧配置
     */
    private fun applyEdgeSettings(builder: CaptureRequest.Builder, currentState: CameraState) {
        try {
            val selectedEdgeLevel = when (currentState.captureMode) {
                CaptureMode.VIDEO -> videoEdgeLevel
                CaptureMode.PORTRAIT -> 0
                CaptureMode.PHOTO -> edgeLevel
            }
            val useFastMultiFrameEdge = currentState.captureMode == CaptureMode.PHOTO &&
                currentState.requiresMultiFrameCaptureSequence
            val effectiveEdgeLevel = if (useFastMultiFrameEdge && selectedEdgeLevel == 2) 1 else selectedEdgeLevel
            val edgeMode = when (effectiveEdgeLevel) {
                0 -> CaptureRequest.EDGE_MODE_OFF
                1 -> CaptureRequest.EDGE_MODE_FAST
                2 -> CaptureRequest.EDGE_MODE_HIGH_QUALITY
                3 -> if (availableEdgeModes.contains(CaptureRequest.EDGE_MODE_ZERO_SHUTTER_LAG)) {
                    CaptureRequest.EDGE_MODE_ZERO_SHUTTER_LAG
                } else {
                    CaptureRequest.EDGE_MODE_FAST
                }

                else -> CaptureRequest.EDGE_MODE_FAST
            }
            if (availableEdgeModes.contains(edgeMode)) {
                builder.set(CaptureRequest.EDGE_MODE, edgeMode)
            } else if (availableEdgeModes.contains(CaptureRequest.EDGE_MODE_FAST)) {
                builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to apply edge settings", e)
        }
    }

    /**
     * 预览（含视频录制的重复请求）将高质量降噪限制为快速。人像成片请求保留高质量降噪。
     * OFF、MINIMAL 和 ZERO_SHUTTER_LAG 保留各自语义，不能按枚举数值比较质量等级。
     */
    private fun applyNoiseReductionSettings(
        builder: CaptureRequest.Builder,
        currentState: CameraState,
        isCapture: Boolean
    ) {
        try {
            val isVideo = currentState.captureMode == CaptureMode.VIDEO
            val selectedNrLevel = if (isVideo) {
                currentState.videoConfig.effectiveInputMode.resolveNoiseReduction(videoNrLevel)
            } else currentState.photoNoiseReductionLevel
            val useFastMultiFrameNr = currentState.captureMode == CaptureMode.PHOTO &&
                currentState.requiresMultiFrameCaptureSequence
            val effectiveNrLevel = if (selectedNrLevel == NoiseReductionLevel.HIGH_QUALITY &&
                (!isCapture || useFastMultiFrameNr)
            ) {
                NoiseReductionLevel.FAST
            } else {
                selectedNrLevel
            }
            val noiseReductionMode = when (effectiveNrLevel) {
                NoiseReductionLevel.OFF -> CaptureRequest.NOISE_REDUCTION_MODE_OFF
                NoiseReductionLevel.MINIMAL -> if (availableNoiseReductionModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)) {
                    CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
                } else {
                    CaptureRequest.NOISE_REDUCTION_MODE_FAST
                }

                NoiseReductionLevel.FAST -> CaptureRequest.NOISE_REDUCTION_MODE_FAST
                NoiseReductionLevel.HIGH_QUALITY -> CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                NoiseReductionLevel.ZERO_SHUTTER_LAG -> if (availableNoiseReductionModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG)) {
                    CaptureRequest.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG
                } else {
                    CaptureRequest.NOISE_REDUCTION_MODE_FAST
                }

                else -> CaptureRequest.NOISE_REDUCTION_MODE_FAST
            }

            if (availableNoiseReductionModes.contains(noiseReductionMode)) {
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, noiseReductionMode)
            } else if (availableNoiseReductionModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST)) {
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
            } else if (!isCapture || (isVideo && currentState.videoConfig.effectiveInputMode == VideoInputMode.YUV)) {
                builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to apply noise reduction settings", e)
        }
    }

    private fun applyStillPostProcessingSettings(
        builder: CaptureRequest.Builder,
        state: CameraState,
        isCapture: Boolean
    ) {
        if (!isCapture || !state.captureMode.isPhoto) {
            applyFastStillPostProcessingSettings(builder)
            return
        }

        applyHighQualityStillPostProcessingSettings(builder)
    }

    private fun applyFastStillPostProcessingSettings(builder: CaptureRequest.Builder) {
        selectBestMode(
            availableColorCorrectionAberrationModes,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF
        )?.let { builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, it) }

        selectBestMode(
            availableHotPixelModes,
            CaptureRequest.HOT_PIXEL_MODE_FAST,
            CaptureRequest.HOT_PIXEL_MODE_OFF
        )?.let { builder.set(CaptureRequest.HOT_PIXEL_MODE, it) }

        selectBestMode(
            availableShadingModes,
            CaptureRequest.SHADING_MODE_FAST,
            CaptureRequest.SHADING_MODE_OFF
        )?.let { builder.set(CaptureRequest.SHADING_MODE, it) }

        selectBestMode(
            availableDistortionCorrectionModes,
            CaptureRequest.DISTORTION_CORRECTION_MODE_FAST,
            CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
        )?.let { builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, it) }
    }

    private fun applyHighQualityStillPostProcessingSettings(builder: CaptureRequest.Builder) {
        selectBestMode(
            availableColorCorrectionAberrationModes,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST,
            CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_OFF
        )?.let { builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, it) }

        selectBestMode(
            availableHotPixelModes,
            CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY,
            CaptureRequest.HOT_PIXEL_MODE_FAST,
            CaptureRequest.HOT_PIXEL_MODE_OFF
        )?.let { builder.set(CaptureRequest.HOT_PIXEL_MODE, it) }

        selectBestMode(
            availableShadingModes,
            CaptureRequest.SHADING_MODE_HIGH_QUALITY,
            CaptureRequest.SHADING_MODE_FAST,
            CaptureRequest.SHADING_MODE_OFF
        )?.let { builder.set(CaptureRequest.SHADING_MODE, it) }

        selectBestMode(
            availableDistortionCorrectionModes,
            CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY,
            CaptureRequest.DISTORTION_CORRECTION_MODE_FAST,
            CaptureRequest.DISTORTION_CORRECTION_MODE_OFF
        )?.let { builder.set(CaptureRequest.DISTORTION_CORRECTION_MODE, it) }
    }

    private fun selectBestMode(availableModes: IntArray, vararg preferredModes: Int): Int? {
        return preferredModes.firstOrNull { availableModes.contains(it) }
    }

    private fun buildSelectableNoiseReductionModes(hardwareModes: IntArray): IntArray {
        val orderedModes = mutableListOf<Int>()
        val preferredOrder = listOf(
            CaptureRequest.NOISE_REDUCTION_MODE_OFF,
            CaptureRequest.NOISE_REDUCTION_MODE_FAST,
            CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY,
            CaptureRequest.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG,
            CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
        )
        preferredOrder.forEach { mode ->
            if (hardwareModes.contains(mode)) {
                orderedModes += mode
            }
        }
        return orderedModes.toIntArray()
    }

    /**
     * 设置锐化等级
     */
    fun setEdgeLevel(level: Int) {
        edgeLevel = level
    }

    /**
     * 设置降噪等级
     */
    fun setNRLevel(level: Int) {
        val normalizedLevel = NoiseReductionLevel.normalize(level)
        _state.update { it.copy(nrLevel = normalizedLevel) }
    }

    fun setVendorCaptureSettingsByLens(settingsByLens: VendorCaptureSettingsByLens) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                setVendorCaptureSettingsByLens(settingsByLens)
            }
            return
        }

        val previousState = _state.value
        if (previousState.vendorCaptureSettingsByLens == settingsByLens) return

        val previousVendorSessionValues = forcedVendorSessionParameterValues(previousState)
        val updatedState = previousState.copy(vendorCaptureSettingsByLens = settingsByLens)
        val updatedVendorSessionValues = forcedVendorSessionParameterValues(updatedState)

        _state.value = updatedState
        PLog.d(TAG, "Vendor capture lens settings count: ${settingsByLens.settingsByLensId.size}")

        val shouldRecreateSession =
            previousVendorSessionValues != updatedVendorSessionValues &&
                    cameraDevice != null &&
                    previewSurface != null
        if (shouldRecreateSession) {
            if (_state.value.videoRecordingState.isRecording) {
                pendingVendorSessionParameterRestart = true
                PLog.w(
                    TAG,
                    "Vendor session parameter changed during recording; keeping active request until session restart"
                )
                return
            }
            PLog.d(
                TAG,
                "Recreating preview session for vendor session parameter change: " +
                        "old=$previousVendorSessionValues, new=$updatedVendorSessionValues"
            )
            createPreviewSession(openGeneration = cameraOpenGeneration)
            return
        }

        previewRequestBuilder?.apply {
            applyBaseCameraSettings(this, isCapture = false)
            updatePreview()
        }
    }

    fun setCustomVendorKeySettings(settings: CustomVendorKeySettings) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                setCustomVendorKeySettings(settings)
            }
            return
        }

        val previousState = _state.value
        if (previousState.customVendorKeySettings == settings) return

        val previousSessionKeys = customVendorSessionParameterKeys(previousState)
        val updatedState = previousState.copy(customVendorKeySettings = settings)
        val updatedSessionKeys = customVendorSessionParameterKeys(updatedState)

        _state.value = updatedState
        PLog.d(TAG, "Custom vendor key count: ${settings.keys.size}")

        val shouldRecreateSession =
            previousSessionKeys != updatedSessionKeys &&
                cameraDevice != null &&
                previewSurface != null
        if (shouldRecreateSession) {
            if (_state.value.videoRecordingState.isRecording) {
                pendingVendorSessionParameterRestart = true
                PLog.w(
                    TAG,
                    "Custom vendor session parameter changed during recording; " +
                        "keeping active request until session restart"
                )
                return
            }
            PLog.d(
                TAG,
                "Recreating preview session for custom vendor session parameter change: " +
                    "old=${previousSessionKeys.map { it.keyName }}, " +
                    "new=${updatedSessionKeys.map { it.keyName }}"
            )
            createPreviewSession(openGeneration = cameraOpenGeneration)
            return
        }

        previewRequestBuilder?.apply {
            applyBaseCameraSettings(this, isCapture = false)
            updatePreview()
        }
    }

    fun setCustomSessionModeSettings(settings: CustomSessionModeSettings) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                setCustomSessionModeSettings(settings)
            }
            return
        }

        val previousState = _state.value
        if (previousState.customSessionModeSettings == settings) return

        val updatedState = previousState.copy(customSessionModeSettings = settings)
        val previousOperatingMode = if (previousState.captureMode == CaptureMode.VIDEO) {
            resolveVideoSessionOperatingMode(previousState)
        } else {
            resolvePhotoSessionOperatingMode(previousState, ultraHighResolutionAttempt)
        }
        val updatedOperatingMode = if (updatedState.captureMode == CaptureMode.VIDEO) {
            resolveVideoSessionOperatingMode(updatedState)
        } else {
            resolvePhotoSessionOperatingMode(updatedState, ultraHighResolutionAttempt)
        }

        _state.value = updatedState
        PLog.d(TAG, "Custom session mode rule count: ${settings.rules.size}")

        val shouldRecreateSession =
            previousOperatingMode != updatedOperatingMode &&
                cameraDevice != null &&
                previewSurface != null
        if (shouldRecreateSession) {
            if (_state.value.videoRecordingState.isRecording) {
                pendingVendorSessionParameterRestart = true
                PLog.w(
                    TAG,
                    "Custom session mode changed during recording; keeping active session until recording finishes"
                )
                return
            }
            PLog.i(
                TAG,
                "Recreating preview session for custom session mode change: " +
                    "old=${previousOperatingMode.mode} (0x${previousOperatingMode.mode.toString(16)}), " +
                    "new=${updatedOperatingMode.mode} (0x${updatedOperatingMode.mode.toString(16)})"
            )
            createPreviewSession(openGeneration = cameraOpenGeneration)
        }
    }

    /**
     * 设置是否使用 RAW 格式拍照
     */
    fun setUseRaw(
        enabled: Boolean,
        reconfigureCaptureOutputIfNeeded: Boolean = true
    ) {
        _state.update { it.copy(useRaw = enabled) }
        PLog.d(TAG, "RAW 格式拍照: $enabled")

        if (!reconfigureCaptureOutputIfNeeded) return

        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                reconfigureAfterRawModeChange()
            }
            return
        }
        reconfigureAfterRawModeChange()
    }

    fun setMonochromeMode(
        enabled: Boolean,
        frameCount: Int? = null,
        opticalFilter: MonochromeOpticalFilter? = null,
        toneStyle: MonochromeToneStyle? = null,
        clarity: Float? = null,
        grain: Float? = null,
        reconfigureCaptureOutputIfNeeded: Boolean = true,
    ) {
        _state.update { current ->
            current.copy(
                monochromeModeEnabled = enabled,
                monochromeFrameCount = frameCount?.let(MonochromeConfig::normalizeFrameCount)
                    ?: current.monochromeFrameCount,
                monochromeOpticalFilter = opticalFilter ?: current.monochromeOpticalFilter,
                monochromeToneStyle = toneStyle ?: current.monochromeToneStyle,
                monochromeClarity = clarity?.let(MonochromeConfig::normalizeClarity)
                    ?: current.monochromeClarity,
                monochromeGrain = grain?.let(MonochromeConfig::normalizeGrain)
                    ?: current.monochromeGrain,
            )
        }
        PLog.d(
            TAG,
            "黑白模式: enabled=$enabled frames=${_state.value.monochromeFrameCount} " +
                "filter=${_state.value.monochromeOpticalFilter} curve=${_state.value.monochromeToneStyle}",
        )

        if (!reconfigureCaptureOutputIfNeeded) return

        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                reconfigureAfterRawModeChange()
            }
            return
        }
        reconfigureAfterRawModeChange()
    }

    fun setMonochromeFrameCount(frameCount: Int) {
        val normalized = MonochromeConfig.normalizeFrameCount(frameCount)
        _state.update { it.copy(monochromeFrameCount = normalized) }
    }

    fun setMonochromeOpticalFilter(filter: MonochromeOpticalFilter) {
        _state.update { it.copy(monochromeOpticalFilter = filter) }
    }

    fun setMonochromeToneStyle(style: MonochromeToneStyle) {
        _state.update { it.copy(monochromeToneStyle = style) }
    }

    fun setMonochromeClarity(clarity: Float) {
        _state.update { it.copy(monochromeClarity = MonochromeConfig.normalizeClarity(clarity)) }
    }

    fun setMonochromeGrain(grain: Float) {
        _state.update { it.copy(monochromeGrain = MonochromeConfig.normalizeGrain(grain)) }
    }

    private fun reconfigureAfterRawModeChange() {
        if (restartCameraForRawCaptureOutputMismatch("RAW setting changed")) return
        val currentState = _state.value
        if (!currentState.captureMode.isPhoto || cameraDevice == null || previewSurface == null) return
        val expectedMode = resolvePhotoSessionOperatingMode(currentState, ultraHighResolutionAttempt).mode
        if (expectedMode != activeSessionOperatingMode) {
            PLog.i(
                TAG,
                "Recreating preview session for photo/professional session mode change: " +
                    "old=$activeSessionOperatingMode (0x${activeSessionOperatingMode.toString(16)}), " +
                    "new=$expectedMode (0x${expectedMode.toString(16)})"
            )
            createPreviewSession(openGeneration = cameraOpenGeneration)
        }
    }

    fun setRawPreviewStream(stream: RawPreviewStream) {
        if (requestedRawPreviewStream == stream) return
        requestedRawPreviewStream = stream
        cameraHandler?.let { handler ->
            handler.removeCallbacks(applyRawPreviewStream)
            handler.post(applyRawPreviewStream)
        }
    }

    fun setRawCaptureFormat(format: RawCaptureFormat) {
        if (requestedRawCaptureFormat == format) return
        requestedRawCaptureFormat = format
        cameraHandler?.let { handler ->
            handler.removeCallbacks(applyRawCaptureOutput)
            handler.post(applyRawCaptureOutput)
        }
    }

    internal fun setRawPreviewLensShadingCorrectionEnabled(enabled: Boolean) {
        rawPreviewLensShadingCorrectionEnabled = enabled
    }

    private fun reconfigureRawPreviewStreamIfNeeded(): Boolean {
        val state = _state.value
        if (sessionRawPreviewStream == requestedRawPreviewStream || captureSession == null ||
            !state.isProfessionalMode || ultraHighResolutionAttempt != null || !isRawCaptureReader(imageReader)
        ) return false
        if (isRawPreviewInterruptedByCapture()) {
            cameraHandler?.let { handler ->
                handler.removeCallbacks(applyRawPreviewStream)
                handler.postDelayed(applyRawPreviewStream, RAW_PREVIEW_FALLBACK_RETRY_MS)
            }
            return false
        }
        PLog.i(TAG, "Changing professional preview stream: $sessionRawPreviewStream -> $requestedRawPreviewStream")
        autoYuvRecoveryLensId = null
        createPreviewSession(openGeneration = cameraOpenGeneration)
        return true
    }

    fun setRawMinShutterSpeedNs(value: Long) {
        val resolvedValue = value.coerceAtLeast(0L)
        _state.value = _state.value.copy(rawMinShutterSpeedNs = resolvedValue)
        PLog.d(TAG, "RAW 最低快门速度: $resolvedValue ns")
    }

    /**
     * 设置虚化模拟光圈大小
     */
    fun setAperture(value: Float) {
        _state.value = _state.value.copy(virtualAperture = value)
        PLog.d(TAG, "设置虚拟光圈: $value")
    }

    /**
     * 启用/禁用虚拟光圈控制
     */
    fun setVirtualApertureEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(isVirtualApertureEnabled = enabled)
        PLog.d(TAG, "虚拟光圈开关: $enabled")
    }

    /**
     * 获取当前摄像头 ID
     */
    fun getCurrentCameraId(): String {
        return _state.value.currentCameraId
    }

    /** 获取传感器方向（供外部 YUV 处理使用） */
    fun getSensorOrientation(): Int {
        return cachedSensorOrientation
    }

    /**
     * 获取镜头朝向
     */
    fun getLensFacing(): Int {
        return cachedLensFacing
    }

    /**
     * 获取最后一次拍摄结果（用于异步获取 EXIF 信息）
     */
    fun getLastCaptureResult(): CaptureResult? {
        return lastCaptureResult
    }

// ==================== 镜头切换 ====================

    /**
     * 获取所有后置摄像头
     */
    fun getBackCameras(): List<CameraInfo> {
        return _state.value.availableCameras.filter {
            it.lensFacing == CameraCharacteristics.LENS_FACING_BACK
        }
    }

    /**
     * 切换摄像头（前后置切换）
     */
    fun switchCamera() {
        val state = _state.value
        val currentLensType = state.currentLensType
        if (state.captureMode == CaptureMode.PORTRAIT) {
            val targetFacing = if (currentLensType == LensType.FRONT) {
                CameraCharacteristics.LENS_FACING_BACK
            } else {
                CameraCharacteristics.LENS_FACING_FRONT
            }
            _state.update { it.withPortraitDefaultLens(targetFacing) }
            return
        }

        val nextLensType = if (currentLensType == LensType.FRONT) {
            LensType.BACK_MAIN
        } else {
            LensType.FRONT
        }

        switchToLens(nextLensType)
    }

    /**
     * 切换到指定的镜头类型
     */
    fun switchToLens(lensType: LensType) {
        val cameras = _state.value.availableCameras
        val currentLensType = _state.value.currentLensType

        if (currentLensType == lensType) return

        val targetCamera = cameras.find { it.lensType == lensType }

        targetCamera?.let { cam ->
            PLog.d(TAG, "Switching to lens: $lensType, cameraId: ${cam.cameraId}")
            selectCamera(cam)
        } ?: PLog.w(TAG, "Camera with lens type $lensType not found")
    }

    /**
     * 切换到指定的相机 ID
     */
    fun switchToCameraId(cameraId: String) {
        val cameras = _state.value.availableCameras
        val targetCamera = cameras.find { it.cameraId == cameraId }

        targetCamera?.let { cam ->
            PLog.d(TAG, "Switching to camera ID: $cameraId")
            selectCamera(cam)
        } ?: PLog.w(TAG, "Camera with ID $cameraId not found")
    }

    private fun selectCamera(camera: CameraInfo) {
        _state.update { it.withSelectedCamera(camera, zoomRatio = 1f) }
    }

    private fun CameraState.withSelectedCamera(camera: CameraInfo, zoomRatio: Float): CameraState {
        val selected = if (currentCameraId == camera.cameraId) this else withoutPhysicalAperture()
        val normalizedFlashMode = if (
            camera.lensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
            !camera.hasFlashUnit &&
            selected.flashMode == CameraMetadata.FLASH_MODE_TORCH
        ) {
            CameraMetadata.FLASH_MODE_OFF
        } else {
            selected.flashMode
        }
        return selected.copy(
            currentCameraId = camera.cameraId,
            currentLensType = camera.lensType,
            zoomRatio = zoomRatio,
            isHardwareFlashSupported = camera.hasFlashUnit,
            flashMode = normalizedFlashMode,
        )
    }

    private fun CameraState.withPortraitDefaultLens(lensFacing: Int): CameraState {
        val cameras = availableCameras.filter { it.lensFacing == lensFacing && !it.isVirtualIszLens }
        if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            val camera = cameras.firstOrNull() ?: return this
            val focalLength = camera.focalLength35mmEquivalent
            val zoom = if (focalLength.isFinite() && focalLength > 0f) {
                (FRONT_PORTRAIT_FOCAL_LENGTH_MM / focalLength).coerceIn(camera.minZoom, camera.maxZoom)
            } else 1f
            return withSelectedCamera(camera, zoom)
        }

        val camera = cameras
            .filter { it.focalLength35mmEquivalent.isFinite() && it.focalLength35mmEquivalent > 0f }
            .minByOrNull { abs(it.focalLength35mmEquivalent - REAR_PORTRAIT_FOCAL_LENGTH_MM) }
            ?: cameras.firstOrNull { it.lensType == LensType.BACK_MAIN }
            ?: cameras.firstOrNull()
            ?: return this
        return withSelectedCamera(camera, zoomRatio = 1f)
    }

    private fun CameraState.withoutPhysicalAperture(): CameraState = copy(
        physicalAperture = null,
        availableApertures = emptyList(),
        requestedPhysicalAperture = null,
    )

// ==================== 曝光控制 ====================

    fun setPhysicalAperture(aperture: Float) = changePhysicalAperture { aperture }

    fun setPhysicalApertureAuto(enabled: Boolean) = changePhysicalAperture { state ->
        if (enabled) {
            null
        } else {
            state.requestedPhysicalAperture ?: state.availableApertures.minByOrNull { aperture ->
                abs(aperture - (state.physicalAperture ?: aperture))
            }
        }
    }

    private fun changePhysicalAperture(select: (CameraState) -> Float?) {
        val handler = cameraHandler ?: return
        if (Looper.myLooper() != handler.looper) {
            handler.post { changePhysicalAperture(select) }
            return
        }
        val state = _state.value
        if (apertureSelectedCameraId != state.currentCameraId || !state.isApertureAdjustable) return
        val aperture = select(state)
        if (aperture == state.requestedPhysicalAperture ||
            (aperture != null && aperture !in state.availableApertures)
        ) return

        val previousAperture = state.requestedPhysicalAperture ?: state.physicalAperture
        val exposureBias = if (!state.isIsoAuto && !state.isShutterSpeedAuto &&
            aperture != null && previousAperture != null
        ) {
            state.exposureBias + (2.0 * ln(previousAperture.toDouble() / aperture) / ln(2.0)).toFloat()
        } else {
            state.exposureCompensation * state.getExposureCompensationStep()
        }
        rememberPhysicalAperture(aperture)
        _state.update {
            if (it.currentCameraId != state.currentCameraId) return@update it
            it.copy(
                requestedPhysicalAperture = aperture,
                exposureBias = exposureBias,
            ).withAperturePriorityShutterLimit()
        }
        PLog.d(TAG, "Aperture selected: camera=$apertureCameraId, requested=$aperture, actual=${state.physicalAperture}")
        updatePreviewExposureAndFlash()
    }

    private fun rememberPhysicalAperture(aperture: Float?) {
        val cameraId = apertureCameraId ?: return
        if (aperture != null) {
            requestedAperturesByCamera[cameraId] = aperture
        } else {
            requestedAperturesByCamera.remove(cameraId)
            previewRequestBuilder?.let { builder ->
                lensAperture.control?.clearFrom(builder, defaultPreviewAperture)
                applyCustomVendorCaptureRequestKeys(builder, isCapture = false)
            }
        }
    }

    private fun updatePreviewExposureAndFlash() {
        val builder = previewRequestBuilder ?: return
        val state = _state.value
        applyExposureSettings(builder, state, isCapture = false)
        applyFlashSettings(builder, state, isCapture = false, useStillFlashTrigger = false)
        updatePreview()
    }

    /** Serialize user changes and their snapshots with the asynchronous focus controls. */
    fun updateUserCaptureSettings(
        update: Camera2Controller.() -> Unit,
        onUpdated: (CustomCaptureSettings) -> Unit,
    ) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { updateUserCaptureSettings(update, onUpdated) }
            return
        }
        update(this)
        val settings = snapshotCustomCaptureSettings()
        if (retainCaptureSettingsEnabled) {
            retainedCaptureSettings = settings
            onUpdated(settings)
        }
    }

    fun setCaptureSettingsRetention(
        enabled: Boolean,
        savedSettings: CustomCaptureSettings? = null,
        onConfigured: ((CustomCaptureSettings?) -> Unit)? = null,
    ) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setCaptureSettingsRetention(enabled, savedSettings, onConfigured) }
            return
        }
        retainCaptureSettingsEnabled = enabled
        retainedCaptureSettings = if (enabled) savedSettings ?: snapshotCustomCaptureSettings() else null
        if (!enabled) pendingRetainedAwbTemperature = null
        onConfigured?.invoke(retainedCaptureSettings)
    }

    private fun snapshotCustomCaptureSettings(): CustomCaptureSettings {
        val current = _state.value
        return CustomCaptureSettings.fromState(current).copy(
            // Preserve the mode to return to when hyperfocal focus is turned off.
            isAutoFocus = focusModeBeforeHyperfocal ?: current.isAutoFocus,
            focusDistance = focusDistanceBeforeHyperfocal ?: current.focusDistance,
            awbMode = if (pendingRetainedAwbTemperature != null) {
                CameraMetadata.CONTROL_AWB_MODE_OFF
            } else current.awbMode,
            awbTemperature = pendingRetainedAwbTemperature ?: current.awbTemperature,
        )
    }

    /** Apply after lens capabilities are loaded, before constructing the first preview request. */
    private fun applyRetainedCaptureSettings() {
        val settings = retainedCaptureSettings ?: return
        val current = _state.value
        val evStep = current.getExposureCompensationStep()
        val evRange = current.getExposureCompensationRange()
        val compensation = if (evStep > 0f) {
            (settings.exposureCompensationEv / evStep).roundToInt()
                .coerceIn(evRange.lower, evRange.upper)
        } else 0
        val isoAuto = settings.isIsoAuto || !supportsManualSensorExposure
        val shutterAuto = settings.isShutterSpeedAuto || !supportsManualSensorExposure
        val isoRange = current.getIsoRange()
        val restoredIso = settings.iso.coerceIn(isoRange.lower, isoRange.upper)
        val restoredShutter = coerceManualShutterSpeed(current, settings.shutterSpeedNs)
        val manualExposureAdjustment = if (!isoAuto && !shutterAuto) {
            (ln(restoredIso.toDouble() / settings.iso) +
                ln(restoredShutter.toDouble() / settings.shutterSpeedNs)) / ln(2.0)
        } else 0.0
        _state.value = current.copy(
            exposureCompensation = compensation,
            exposureBias = if (isoAuto || shutterAuto) {
                compensation * evStep
            } else settings.exposureBiasEv + manualExposureAdjustment.toFloat(),
            isIsoAuto = isoAuto,
            iso = restoredIso,
            isShutterSpeedAuto = shutterAuto,
            shutterSpeed = restoredShutter,
        )
        setAutoFocus(settings.isAutoFocus || current.minimumFocusDistance <= 0f)
        if (!settings.isAutoFocus) setFocusDistance(settings.focusDistance)
        if (settings.isHyperfocalFocusEnabled) setHyperfocalFocusEnabled(true)

        if (settings.awbMode == CameraMetadata.CONTROL_AWB_MODE_OFF) {
            setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
            if (!usesSensorCalibratedWhiteBalance() && cctWhiteBalanceRange != null) {
                setAwbTemperature(settings.awbTemperature)
            } else {
                pendingRetainedAwbTemperature = settings.awbTemperature
            }
        } else {
            setAwbMode(settings.awbMode)
        }
        PLog.d(TAG, "Restored custom capture settings for camera=${current.currentCameraId}: $settings")
    }

    /**
     * 设置曝光补偿
     */
    fun setExposureCompensation(value: Int) {
        val range = _state.value.getExposureCompensationRange()
        val evStep = _state.value.getExposureCompensationStep()
        val clampedValue = value.coerceIn(range.lower, range.upper)
        val exposureBias = clampedValue * evStep
        _state.value = _state.value.copy(exposureCompensation = clampedValue, exposureBias = exposureBias)

        previewRequestBuilder?.apply {
            // 使用统一的曝光设置方法，确保与闪光灯模式正确配合
            applyExposureSettings(this, _state.value, false)
            updatePreview()
        }
    }

    /**
     * 设置 ISO
     */
    fun setIso(value: Int) {
        val currentState = _state.value
        val range = currentState.getIsoRange()
        val clampedValue = value.coerceIn(range.lower, range.upper)

        val evStep = currentState.getExposureCompensationStep()
        val sliderBias = currentState.exposureCompensation * evStep
        // 只有当两者都是手动时，才需要计算并叠加曝光偏移
        val isFullManual = !currentState.isShutterSpeedAuto

        val newBias = if (isFullManual) {
            val deltaEv = if (currentState.iso > 0) {
                ln(clampedValue.toDouble() / currentState.iso.toDouble()) / ln(2.0)
            } else 0.0
            currentState.exposureBias + deltaEv.toFloat()
        } else {
            sliderBias
        }

        _state.value = currentState.copy(
            iso = clampedValue,
            isIsoAuto = false,
            exposureBias = newBias
        )

        previewRequestBuilder?.apply {
            applyExposureSettings(this, _state.value, false)
            updatePreview()
        }
    }

    /**
     * 设置快门速度
     *
     * 注意：照片预览会限制最大曝光时间为 1/15 秒，视频模式限制为 1/6 秒
     * 照片拍摄请求会使用完整的用户设置
     */
    fun setShutterSpeed(value: Long) {
        val currentState = _state.value
        val clampedValue = coerceManualShutterSpeed(currentState, value)

        val evStep = currentState.getExposureCompensationStep()
        val sliderBias = currentState.exposureCompensation * evStep
        // 只有当两者都是手动时，才需要计算并叠加曝光偏移
        val isFullManual = !currentState.isIsoAuto

        val newBias = if (isFullManual) {
            val deltaEv = if (currentState.shutterSpeed > 0) {
                ln(clampedValue.toDouble() / currentState.shutterSpeed.toDouble()) / ln(2.0)
            } else 0.0
            currentState.exposureBias + deltaEv.toFloat()
        } else {
            sliderBias
        }

        _state.value = currentState.copy(
            shutterSpeed = clampedValue,
            isShutterSpeedAuto = false,
            exposureBias = newBias
        )

        previewRequestBuilder?.apply {
            applyExposureSettings(this, _state.value, false)
            updatePreview()
        }
    }

    /* ... flash mode ... */

    fun setFlashMode(value: Int) {
        val normalized = if (_state.value.isScreenFlashSupported && value == CameraMetadata.FLASH_MODE_TORCH) {
            CameraMetadata.FLASH_MODE_OFF
        } else {
            value
        }
        _state.value = _state.value.copy(flashMode = normalized)

        previewRequestBuilder?.apply {
            // 预览不发送预闪触发器；支持 ON_ALWAYS_FLASH 时由 AE 模式保留闪光会话配置，
            // 实际闪光仍只由静态拍摄/预闪序列触发。
            applyBaseCameraSettings(this, isCapture = false)
            setAePrecaptureTriggerIfSupported(
                this,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
            )
            updatePreview()
        }
    }

    /**
     * 设置自动曝光模式 (Legacy / Global)
     */
    fun setAutoExposure(enabled: Boolean) {
        val currentState = _state.value
        val evStep = currentState.getExposureCompensationStep()
        val sliderBias = currentState.exposureCompensation * evStep

        if (enabled && !currentState.isApertureAuto && apertureSelectedCameraId == currentState.currentCameraId) {
            rememberPhysicalAperture(null)
        }
        _state.value = currentState.copy(
            isIsoAuto = enabled,
            isShutterSpeedAuto = enabled,
            requestedPhysicalAperture = currentState.requestedPhysicalAperture.takeUnless { enabled },
            exposureBias = if (enabled) sliderBias else currentState.exposureBias
        )
        updatePreviewExposureAndFlash()
    }

    /**
     * 设置 ISO 自动模式
     */
    fun setIsoAuto(enabled: Boolean) {
        val currentState = _state.value
        val evStep = currentState.getExposureCompensationStep()
        val sliderBias = currentState.exposureCompensation * evStep

        // 只要 ISO 变成自动，或者快门已经是自动，都属于自动/半自动模式，重置偏移量
        val isAutoOrSemi = enabled || currentState.isShutterSpeedAuto
        val exposureBias = if (isAutoOrSemi) sliderBias else currentState.exposureBias

        _state.value = currentState.copy(
            isIsoAuto = enabled,
            exposureBias = exposureBias
        ).withAperturePriorityShutterLimit()
        previewRequestBuilder?.apply {
            applyExposureSettings(this, _state.value, false)
            updatePreview()
        }
    }

    /**
     * 设置快门自动模式
     */
    fun setShutterSpeedAuto(enabled: Boolean) {
        val currentState = _state.value
        val evStep = currentState.getExposureCompensationStep()
        val sliderBias = currentState.exposureCompensation * evStep

        // 只要快门变成自动，或者 ISO 已经是自动，都属于自动/半自动模式，重置偏移量
        val isAutoOrSemi = enabled || currentState.isIsoAuto
        val exposureBias = if (isAutoOrSemi) sliderBias else currentState.exposureBias

        _state.value = currentState.copy(
            isShutterSpeedAuto = enabled,
            exposureBias = exposureBias
        ).withAperturePriorityShutterLimit()
        previewRequestBuilder?.apply {
            applyExposureSettings(this, _state.value, false)
            updatePreview()
        }
    }

    fun setAwbMode(mode: Int) {
        pendingRetainedAwbTemperature = null
        if (mode == CameraMetadata.CONTROL_AWB_MODE_OFF) {
            val state = _state.value
            if (state.awbMode != CameraMetadata.CONTROL_AWB_MODE_OFF) {
                setAwbTemperature(state.actualAwbTemperature ?: state.awbTemperature)
            }
            return
        }

        val normalizedMode = mode.takeIf { availableAwbModes.isEmpty() || it in availableAwbModes }
            ?: CameraMetadata.CONTROL_AWB_MODE_AUTO
        if (_state.value.awbMode == normalizedMode) return
        latestAutoWhiteBalanceReference = null
        val range = whiteBalanceTemperatureRange(useMatrix = false)
        _state.update {
            it.copy(
                awbMode = normalizedMode,
                manualWhiteBalanceMatrix = null,
                actualAwbTemperature = null,
                actualAwbTint = null,
                actualAwbGains = null,
                canAdjustWhiteBalance = canAdjustManualWhiteBalance(),
                awbTemperatureMin = range.lower,
                awbTemperatureMax = range.upper,
            )
        }
        updatePreviewWhiteBalance()
    }

    fun setAwbTemperature(kelvin: Int) {
        val state = _state.value
        val reference = latestAutoWhiteBalanceReference
        if (reference == null && cctWhiteBalanceRange == null) return
        val range = whiteBalanceTemperatureRange(useMatrix = reference != null)
        val temperature = kelvin.coerceIn(range.lower, range.upper)
        val matrix = if (reference != null) {
            val gains = whiteBalanceCalibration?.changeTemperature(
                reference.correction.gains, reference.kelvin, temperature,
            ) ?: return
            reference.correction.copy(gains = gains)
        } else null
        pendingRetainedAwbTemperature = null
        if (state.awbMode == CameraMetadata.CONTROL_AWB_MODE_OFF &&
            state.awbTemperature == temperature && state.manualWhiteBalanceMatrix == matrix
        ) return

        _state.update {
            it.copy(
                awbMode = CameraMetadata.CONTROL_AWB_MODE_OFF,
                awbTemperature = temperature,
                manualWhiteBalanceMatrix = matrix,
                actualAwbTemperature = null,
                actualAwbTint = null,
                actualAwbGains = null,
                canAdjustWhiteBalance = true,
                awbTemperatureMin = range.lower,
                awbTemperatureMax = range.upper,
            )
        }
        if (state.awbMode != CameraMetadata.CONTROL_AWB_MODE_OFF && reference != null) {
            PLog.d(
                TAG,
                "Manual white balance reference: camera=$whiteBalanceCameraId, ${reference.kelvin}K, " +
                    "gains=${reference.correction.gains}, transform=${reference.correction.transform}",
            )
        }
        val path = if (matrix != null) "gains=${matrix.gains}" else "Camera2 CCT"
        PLog.d(TAG, "White balance: ${temperature}K ($path)")
        updatePreviewWhiteBalance()
    }

    private fun updatePreviewWhiteBalance() {
        val builder = previewRequestBuilder ?: return
        applyWhiteBalanceSettings(builder, _state.value, isCapture = false)
        updatePreview()
    }

    /**
     * 设置测光模式
     */
    fun setMeteringMode(mode: MeteringMode) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setMeteringMode(mode) }
            return
        }
        _state.value = _state.value.copy(meteringMode = mode, meteringPoint = null)
        if (mode == MeteringMode.HIGHLIGHT_PRIORITY) {
            highlightPointInitialized = false
            lastSentHighlightPointX = -1f
            lastSentHighlightPointY = -1f
        }
        applyMeteringRegions()
        updatePreview()
        PLog.d(TAG, "测光模式: $mode")
    }

    fun setRawAdaptiveMeteringEnabled(enabled: Boolean) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setRawAdaptiveMeteringEnabled(enabled) }
            return
        }
        _state.update { it.copy(rawAdaptiveMeteringEnabled = enabled) }
        if (clearUnavailableMeteringPoint()) updatePreview()
    }

    private fun clearUnavailableMeteringPoint(): Boolean {
        val state = _state.value
        if (state.meteringPoint == null || state.canSetMeteringPoint) return false
        _state.update { it.copy(meteringPoint = null) }
        applyMeteringRegions()
        return true
    }

    /**
     * 更新高光区域坐标（由 GL 测光回调调用）
     * 使用 EMA 平滑防止 AE 频繁跳动
     */
    fun updateHighlightPoint(x: Float, y: Float) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { updateHighlightPoint(x, y) }
            return
        }
        highlightPointX = x
        highlightPointY = y
        if (!highlightPointInitialized) {
            highlightPointSmoothedX = x
            highlightPointSmoothedY = y
            highlightPointInitialized = true
        } else {
            val alpha = 0.1 // 降低平滑系数，增加稳定性
            highlightPointSmoothedX = (alpha * x + (1 - alpha) * highlightPointSmoothedX).toFloat()
            highlightPointSmoothedY = (alpha * y + (1 - alpha) * highlightPointSmoothedY).toFloat()
        }
        val state = _state.value
        if (state.effectiveMeteringMode == MeteringMode.HIGHLIGHT_PRIORITY &&
            state.meteringReferencePoint == null && currentEyeMeteringRequest() == null
        ) {
            // 计算当前平滑点与上次发送点的位移距离
            val dist = hypot(
                highlightPointSmoothedX.toDouble() - lastSentHighlightPointX,
                highlightPointSmoothedY.toDouble() - lastSentHighlightPointY
            )

            // 只有位移超过 8% (0.08) 或者这是初始化后的第一帧，才更新测光区域并触发预览
            // 这样可以避免微小的坐标抖动导致 AE 系统频繁重算测光
            if (dist > 0.08 || lastSentHighlightPointX < 0) {
                applyMeteringRegions()
                updatePreview()
            }
        }
    }

    /** 使用已确认的眼部位置更新当前模式的 AE 区域。 */
    private fun applyMeteringRegions(updateHardware: Boolean = true) {
        val builder = previewRequestBuilder ?: return
        val currentState = _state.value
        val eyeRequest = currentEyeMeteringRequest()
        val eyeMapping = eyeRequest?.mapping
        val eyePoint = eyeRequest?.viewPoint
        if (currentState.eyeMeteringPoint != eyePoint) {
            _state.update { it.copy(eyeMeteringPoint = eyePoint) }
        }
        val mode = if (eyeMapping != null) currentState.meteringMode else currentState.effectiveMeteringMode
        val explicitPoint = currentState.meteringReferencePoint
        val target = when {
            eyeMapping != null -> RawMeteringTarget.EYE
            currentState.meteringPoint != null -> RawMeteringTarget.INDEPENDENT
            mode == MeteringMode.AVERAGE -> RawMeteringTarget.CENTER
            explicitPoint != null -> RawMeteringTarget.TOUCH
            mode == MeteringMode.SYSTEM_DEFAULT -> RawMeteringTarget.DEFAULT
            mode == MeteringMode.HIGHLIGHT_PRIORITY && highlightPointInitialized -> RawMeteringTarget.HIGHLIGHT
            else -> RawMeteringTarget.CENTER
        }
        previewRawMeteringRequest = RawMeteringRequest(mode, target)
        if (mode == MeteringMode.SYSTEM_DEFAULT && target != RawMeteringTarget.EYE && updateHardware) {
            clearCustomAeRegions(builder)
        }
        if (target == RawMeteringTarget.DEFAULT) return
        try {
            val point = when (target) {
                RawMeteringTarget.HIGHLIGHT -> highlightPointSmoothedX to highlightPointSmoothedY
                RawMeteringTarget.TOUCH, RawMeteringTarget.INDEPENDENT -> explicitPoint
                else -> null
            } ?: (0.5f to 0.5f)
            val mapping = eyeMapping
                ?: mapPreviewMeteringPoint(point.first, point.second, pointMeteringViewAspectRatio)
                ?: return
            val rect = when (mode) {
                MeteringMode.AVERAGE -> if (target == RawMeteringTarget.EYE) {
                    val visible = mapping.visibleRegion
                    val left = mapping.centerX - visible.width / 2
                    val top = mapping.centerY - visible.height / 2
                    CameraCoordinateRect(left, top, left + visible.width, top + visible.height).intersect(visible)
                } else mapping.visibleRegion
                MeteringMode.SPOT -> PreviewMeteringMapper.buildCenteredRegion(mapping, SPOT_AE_REGION_FRACTION)
                MeteringMode.CENTER_WEIGHTED -> PreviewMeteringMapper.buildCenteredRegion(mapping, CENTER_WEIGHTED_AE_REGION_FRACTION)
                MeteringMode.HIGHLIGHT_PRIORITY -> PreviewMeteringMapper.buildCenteredRegion(mapping, HIGHLIGHT_AE_REGION_FRACTION)
                MeteringMode.SYSTEM_DEFAULT -> if (target == RawMeteringTarget.EYE) {
                    PreviewMeteringMapper.buildCenteredRegion(mapping, CENTER_WEIGHTED_AE_REGION_FRACTION)
                } else null
            }
            val active = mapping.activeArray
            previewRawMeteringRequest = RawMeteringRequest(
                mode = mode,
                target = target,
                area = rect?.let {
                    CameraCoordinateRect(it.left - active.left, it.top - active.top,
                        it.right - active.left, it.bottom - active.top)
                },
                centerX = mapping.centerX - active.left,
                centerY = mapping.centerY - active.top,
                coordinateWidth = active.width,
                coordinateHeight = active.height,
            )
            if (updateHardware && rect != null && maxAeRegions > 0) {
                builder.set(
                    CaptureRequest.CONTROL_AE_REGIONS,
                    arrayOf(MeteringRectangle(rect.toAndroidRect(), MeteringRectangle.METERING_WEIGHT_MAX)),
                )
            }
            if (target == RawMeteringTarget.HIGHLIGHT) {
                lastSentHighlightPointX = highlightPointSmoothedX
                lastSentHighlightPointY = highlightPointSmoothedY
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to apply metering regions", e)
        }
    }

    // AF 和 AE 共享预览裁切、前摄镜像和变焦坐标映射。
    private fun mapPreviewMeteringPoint(
        normX: Float,
        normY: Float,
        previewViewAspectRatio: Float?,
    ): PreviewMeteringMapping? {
        val builder = previewRequestBuilder ?: return null
        val openCameraId = getActiveOpenCameraId().takeIf { it.isNotEmpty() } ?: return null
        val characteristics = resolveZoomRequestCharacteristics(openCameraId)
        val activeRect = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val zoomRatioRange = characteristics.readMetadataOrNull(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val zoomMode = if (shouldUseControlZoomRatio(zoomRatioRange)) {
            PreviewMeteringZoomMode.POST_ZOOM_ACTIVE_ARRAY
        } else {
            PreviewMeteringZoomMode.SCALER_CROP_REGION
        }
        val requestedScalerCrop = if (zoomMode == PreviewMeteringZoomMode.SCALER_CROP_REGION) {
            builder.get(CaptureRequest.SCALER_CROP_REGION) ?: if (
                Xiaomi17UltraOpticalZoom.matches(openCameraId) &&
                Xiaomi17UltraOpticalZoom.hasFocalLengthRequest(builder)
            ) activeRect else buildCenteredCropRegion(activeRect, _state.value.zoomRatio)
        } else {
            null
        }
        val opticallyInverted = isFrameOpticallyInverted(0L)
        return PreviewMeteringMapper.mapPoint(
            normalizedX = if (opticallyInverted) 1f - normX else normX,
            normalizedY = if (opticallyInverted) 1f - normY else normY,
            activeArray = activeRect.toCameraCoordinateRect(),
            scalerCropRegion = requestedScalerCrop?.toCameraCoordinateRect(),
            zoomMode = zoomMode,
            previewViewAspectRatio = previewViewAspectRatio?.takeIf { it.isFinite() && it > 0f }
                ?: _state.value.getPreviewAspectRatio(),
            sensorOrientationDegrees = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION)
                ?: getSensorOrientation(),
            isFrontFacing = (characteristics.get(CameraCharacteristics.LENS_FACING) ?: getLensFacing()) ==
                CameraCharacteristics.LENS_FACING_FRONT,
        )
    }

    /** 拖动测光圈仅更新 AE，保留原有 AF 区域与镜头位置。 */
    fun moveMeteringPoint(normX: Float, normY: Float, viewAspectRatio: Float) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { moveMeteringPoint(normX, normY, viewAspectRatio) }
            return
        }
        val currentState = _state.value
        if (!normX.isFinite() || !normY.isFinite() || !viewAspectRatio.isFinite() || viewAspectRatio <= 0f) return
        if (isCaptureFocusFrozen || currentState.isCapturing || !currentState.canSetMeteringPoint) return
        if (previewRequestBuilder == null) return
        if (currentState.isAutoFocus && (currentState.focusPoint == null ||
                currentState.focusPointSource != FocusPointSource.MANUAL)) return
        val point = normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f)
        pointMeteringViewAspectRatio = viewAspectRatio
        _state.value = currentState.copy(meteringPoint = point)
        if (currentState.meteringPoint == null) {
            PLog.d(TAG, "Separate metering point: focus=${currentState.focusPoint} metering=$point")
        }
        applyMeteringRegions()
        updatePreview()
    }

    fun mergeMeteringPoint() {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { mergeMeteringPoint() }
            return
        }
        val currentState = _state.value
        if (isCaptureFocusFrozen || currentState.isCapturing || currentState.meteringPoint == null) return
        _state.value = currentState.copy(meteringPoint = null)
        applyMeteringRegions()
        updatePreview()
        PLog.d(TAG, "Merge metering point into focus=${currentState.focusPoint}")
    }

    private fun clearCustomAeRegions(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_AE_REGIONS, null)
    }

    private fun clearCustomAfRegions(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_AF_REGIONS, null)
    }

    /**
     * 更新预览
     */
    private fun updatePreview() {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            if (!previewUpdateScheduled.compareAndSet(false, true)) return
            handler.post {
                previewUpdateScheduled.set(false)
                updatePreview()
            }
            return
        }

        // Flash preparation owns repeating requests until the sequence is finished.
        // Parameter setters may update the preview builder; apply them when restoring preview.
        if (stillFlashCaptureState != null ||
            isScreenFlashCaptureActive ||
            screenFlashPrecapture != null ||
            activeMultiFrameTorchWarmupGeneration != 0L
        ) return

        // 检查相机和会话是否仍然有效，避免在相机关闭后的回调中调用 setRepeatingRequest。
        val device = cameraDevice
        val session = captureSession
        val builder = previewRequestBuilder

        if (device == null || session == null || builder == null) {
            PLog.v(TAG, "updatePreview: camera not ready (device=$device, session=$session, builder=$builder)")
            return
        }

        try {
            applyPhysicalApertureSettings(builder, _state.value)
            applyFrozenCaptureFocus(builder)
            submitRegularPreviewRequest(session, builder)
        } catch (e: CameraAccessException) {
            PLog.e(TAG, "Failed to update preview", e)
        } catch (e: IllegalStateException) {
            // 相机已关闭或处于错误状态
            PLog.w(TAG, "Failed to update preview - camera closed or in error state", e)
        } catch (e: IllegalArgumentException) {
            PLog.w(TAG, "Failed to update preview - request settings error", e)
        }
    }

// ==================== 变焦控制 ====================

    /**
     * 设置变焦倍数
     * 注意：优先使用 Camera2 CONTROL_ZOOM_RATIO；设备不支持时才回退到 SCALER_CROP_REGION。
     */
    fun setZoomRatio(ratio: Float) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                setZoomRatio(ratio)
            }
            return
        }
        val requestedRatio = sanitizeZoomRatio(ratio)
        val requestedState = _state.value.copy(zoomRatio = requestedRatio)
        _state.value = requestedState
        val builder = previewRequestBuilder ?: return
        val openCameraId = activeOpenCameraId.takeIf { it.isNotEmpty() } ?: return
        val camera = requestedState.getCurrentCameraInfo()
        if ((Xiaomi17UltraOpticalZoom.supports(camera) || Xiaomi17UltraOpticalZoom.matches(openCameraId)) &&
            camera != null && camera.getOpenCameraId() != openCameraId
        ) return

        try {
            val characteristics = resolveZoomRequestCharacteristics(openCameraId)
            val zoomRatioRange = characteristics.readMetadataOrNull(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            val clampedRatio = clampZoomRatio(requestedRatio, camera, characteristics, zoomRatioRange)

            _state.value = _state.value.copy(zoomRatio = clampedRatio)
            if (recreateSessionForPhysicalZoomIfNeeded(_state.value)) {
                PLog.d(TAG, "setZoomRatio: $ratio -> $clampedRatio (physical output session recreated)")
                return
            }

            val activeRect = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            applyZoomRequestSettings(
                builder = builder,
                camera = camera,
                zoomRatio = clampedRatio,
                activeRect = activeRect,
                zoomRatioRange = zoomRatioRange,
                resetCropAtUnitZoom = true
            )
            val updateMeteringRegion = _state.value.meteringPoint != null ||
                previewRawMeteringRequest?.target == RawMeteringTarget.EYE
            applyMeteringRegions(updateHardware = updateMeteringRegion)
            if (cameraDevice != null && captureSession != null) {
                updatePreview()
            }

            val zoomMode = if (shouldUseControlZoomRatio(zoomRatioRange)) {
                "CONTROL_ZOOM_RATIO"
            } else {
                "SCALER_CROP_REGION"
            }
            val applyTiming = if (captureSession == null) "builder-only" else "preview"
            PLog.d(TAG, "setZoomRatio: $ratio -> $clampedRatio ($zoomMode, $applyTiming)")

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to set zoom", e)
        }
    }

    private fun sanitizeZoomRatio(ratio: Float): Float {
        return if (ratio.isFinite()) ratio.coerceAtLeast(0.01f) else 1f
    }

    private fun recreateSessionForPhysicalZoomIfNeeded(state: CameraState): Boolean {
        if (ultraHighResolutionAttempt != null) return false
        val desiredPhysicalCameraId = resolveOutputPhysicalCameraId(state)
        if (desiredPhysicalCameraId == activeOutputPhysicalCameraId) return false
        if (cameraDevice == null || previewSurface == null) return false

        PLog.i(
            TAG,
            "Recreating session for zoom physical output: " +
                    "old=$activeOutputPhysicalCameraId, new=$desiredPhysicalCameraId, " +
                    "targetZoom=${getTargetZoomRatioByMain(state, state.getCurrentCameraInfo())}"
        )

        activeOutputPhysicalCameraId = desiredPhysicalCameraId
        switchWhiteBalanceOutput(desiredPhysicalCameraId ?: getActiveOpenCameraId())
        refreshActiveFocusLimit()
        refreshHyperfocalFocusDistanceIfEnabled(updatePreview = false)
        safeCloseCaptureSession(captureSession, "physical zoom output changed")
        captureSession = null
        clearEnginePreviewSession()
        createPreviewSession(openGeneration = cameraOpenGeneration)
        return true
    }

    /**
     * 设置自动对焦开关
     */
    fun setAutoFocus(auto: Boolean) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setAutoFocus(auto) }
            return
        }
        clearHyperfocalFocusMemory()
        clearPointFocusState()
        _state.value = _state.value.copy(
            isAutoFocus = auto,
            isHyperfocalFocusEnabled = false,
            hyperfocalDistanceMeters = 0f,
            isFocusLocked = false
        )
        if (!isCaptureFocusFrozen) {
            previewRequestBuilder?.apply {
                clearCustomAfRegions(this)
                applyFocusSettings(this, _state.value)
                applyMeteringRegions()
                updatePreview()
            }
        } else {
            PLog.d(TAG, "Auto-focus mode update deferred until multi-frame capture completes")
        }
    }

    /**
     * 设置对焦距离 (0.0 ~ minimumFocusDistance)
     */
    fun setFocusDistance(distance: Float) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setFocusDistance(distance) }
            return
        }
        val minFocusDistance = _state.value.minimumFocusDistance
        if (minFocusDistance <= 0) return

        val clampedDistance = distance.coerceIn(0f, minFocusDistance)
        clearHyperfocalFocusMemory()
        _state.value = _state.value.copy(
            focusDistance = clampedDistance,
            isHyperfocalFocusEnabled = false,
            hyperfocalDistanceMeters = 0f,
            isFocusLocked = false
        )

        if (!_state.value.isAutoFocus && !isCaptureFocusFrozen) {
            previewRequestBuilder?.apply {
                applyFocusSettings(this, _state.value)
                updatePreview()
            }
        } else if (isCaptureFocusFrozen) {
            PLog.d(TAG, "Manual focus-distance update deferred until multi-frame capture completes")
        }
    }

    fun setHyperfocalFocusEnabled(enabled: Boolean) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setHyperfocalFocusEnabled(enabled) }
            return
        }
        if (enabled) {
            applyHyperfocalFocus(storePreviousFocus = true, updatePreview = true)
        } else {
            restoreFocusBeforeHyperfocal(updatePreview = true)
        }
    }

    private fun refreshHyperfocalFocusDistanceIfEnabled(updatePreview: Boolean) {
        if (!_state.value.isHyperfocalFocusEnabled) return
        applyHyperfocalFocus(storePreviousFocus = false, updatePreview = updatePreview)
    }

    private fun applyHyperfocalFocus(
        storePreviousFocus: Boolean,
        updatePreview: Boolean
    ): Boolean {
        refreshActiveFocusLimit()

        val minFocusDistance = _state.value.minimumFocusDistance
        if (minFocusDistance <= 0f) {
            PLog.w(TAG, "Hyperfocal focus unavailable: manual focus is not supported")
            if (_state.value.isHyperfocalFocusEnabled) {
                restoreFocusBeforeHyperfocal(updatePreview = updatePreview)
            }
            return false
        }

        val result = calculateHyperfocalFocusResult()
        if (result == null) {
            PLog.w(TAG, "Hyperfocal focus unavailable: unable to resolve physical camera optics")
            if (_state.value.isHyperfocalFocusEnabled) {
                restoreFocusBeforeHyperfocal(updatePreview = updatePreview)
            }
            return false
        }

        if (storePreviousFocus && !_state.value.isHyperfocalFocusEnabled) {
            focusModeBeforeHyperfocal = _state.value.isAutoFocus
            focusDistanceBeforeHyperfocal = _state.value.focusDistance
        }

        val clampedFocusDistance = result.focusDistanceDiopters.coerceIn(0f, minFocusDistance)
        clearPointFocusState()
        _state.value = _state.value.copy(
            isAutoFocus = false,
            focusDistance = clampedFocusDistance,
            isHyperfocalFocusEnabled = true,
            hyperfocalDistanceMeters = result.distanceMeters,
            isFocusLocked = false
        )

        if (updatePreview && !isCaptureFocusFrozen) {
            previewRequestBuilder?.apply {
                clearCustomAfRegions(this)
                applyFocusSettings(this, _state.value)
                applyMeteringRegions()
                updatePreview()
            }
        }

        PLog.i(
            TAG,
            "Hyperfocal focus enabled: camera=${result.cameraId}, " +
                    "f=${result.focalLengthMm}mm, N=${result.aperture}, " +
                    "c=${result.circleOfConfusionMm}mm, H=${result.distanceMeters}m, " +
                    "focus=${clampedFocusDistance}D"
        )
        return true
    }

    private fun restoreFocusBeforeHyperfocal(updatePreview: Boolean) {
        val restoreAutoFocus = focusModeBeforeHyperfocal ?: true
        val restoreFocusDistance = focusDistanceBeforeHyperfocal
            ?.coerceIn(0f, _state.value.minimumFocusDistance.takeIf { it > 0f } ?: Float.MAX_VALUE)
            ?: _state.value.focusDistance

        clearHyperfocalFocusMemory()
        clearPointFocusState()
        _state.value = _state.value.copy(
            isAutoFocus = restoreAutoFocus,
            focusDistance = restoreFocusDistance,
            isHyperfocalFocusEnabled = false,
            hyperfocalDistanceMeters = 0f,
            isFocusLocked = false
        )

        if (updatePreview && !isCaptureFocusFrozen) {
            previewRequestBuilder?.apply {
                clearCustomAfRegions(this)
                applyFocusSettings(this, _state.value)
                applyMeteringRegions()
                updatePreview()
            }
        }

        PLog.i(TAG, "Hyperfocal focus disabled: restoreAutoFocus=$restoreAutoFocus")
    }

    private fun clearHyperfocalFocusMemory() {
        focusModeBeforeHyperfocal = null
        focusDistanceBeforeHyperfocal = null
    }

    private fun calculateHyperfocalFocusResult(): HyperfocalFocusResult? {
        val (cameraId, characteristics) = resolveActiveFocusCharacteristics() ?: return null

        val focalLengthMm = characteristics
            .get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_HYPERFOCAL_FOCAL_LENGTH_MM

        val aperture = characteristics
            .get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.firstOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_HYPERFOCAL_APERTURE

        val physicalSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?: return null
        val diagonal = hypot(
            physicalSize.width.toDouble(),
            physicalSize.height.toDouble()
        )
        if (!diagonal.isFinite() || diagonal <= 0.0) return null

        val circleOfConfusionMm = (diagonal / HYPERFOCAL_COC_DIAGONAL_DIVISOR).toFloat()
        if (!circleOfConfusionMm.isFinite() || circleOfConfusionMm <= 0f) return null

        val hyperfocalDistanceMm =
            (focalLengthMm * focalLengthMm) / (aperture * circleOfConfusionMm) + focalLengthMm
        val hyperfocalDistanceMeters = hyperfocalDistanceMm / 1000f
        if (!hyperfocalDistanceMeters.isFinite() || hyperfocalDistanceMeters <= 0f) return null

        return HyperfocalFocusResult(
            cameraId = cameraId,
            focalLengthMm = focalLengthMm,
            aperture = aperture,
            circleOfConfusionMm = circleOfConfusionMm,
            distanceMeters = hyperfocalDistanceMeters,
            focusDistanceDiopters = 1f / hyperfocalDistanceMeters
        )
    }

// ==================== 对焦控制 ====================

    private fun logFocusTerminalResult(result: CaptureResult, afState: Int) {
        PLog.d(
            TAG,
            "Focus terminal: afState=$afState " +
                "source=${_state.value.focusPointSource} " +
                "afRegions=${result.get(CaptureResult.CONTROL_AF_REGIONS)?.contentToString()} " +
                "zoom=${result.get(CaptureResult.CONTROL_ZOOM_RATIO)} " +
                "crop=${result.get(CaptureResult.SCALER_CROP_REGION)} " +
                "lensDistance=${result.get(CaptureResult.LENS_FOCUS_DISTANCE)}"
        )
    }

    private fun recordFocusLockExposure(result: CaptureResult) {
        updateFocusLockSceneReference(result)
        isFocusLockedWaitingForSceneChange = true
        focusLockSettleFrames = FOCUS_LOCK_SETTLE_FRAMES
        sceneChangeFrameCount = 0
    }

    private fun updateFocusLockSceneReference(result: CaptureResult) {
        focusLockedReferenceIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
        focusLockedReferenceExposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
        focusLockedReferenceDistance = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
    }

    private fun restoreContinuousAf(preserveMeteringPoint: Boolean = false) {
        if (isCaptureFocusFrozen) {
            PLog.d(TAG, "Continuous AF restore deferred while multi-frame focus is frozen")
            return
        }
        clearPointFocusState(preserveMeteringPoint)
        previewRequestBuilder?.apply {
            // 解锁触屏 AF 不能改变用户选择的手动对焦模式。
            applyFocusSettings(this, _state.value)
            clearCustomAfRegions(this)
            applyMeteringRegions()
            updatePreview()
        }
    }

    fun unlockFocus() {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { unlockFocus() }
            return
        }
        PLog.d(TAG, "Unlock focus")
        restoreContinuousAf()
    }

    private fun clearPointFocusState(preserveMeteringPoint: Boolean = false) {
        if (!preserveMeteringPoint) pointMeteringViewAspectRatio = null
        isFocusLockedWaitingForSceneChange = false
        sceneChangeFrameCount = 0
        focusLockedReferenceIso = 0
        focusLockedReferenceExposureNs = 0L
        focusLockedReferenceDistance = 0f
        focusLockSettleFrames = 0
        eyeTargetLastSeenElapsedMs = 0L
        previewEyeMeteringRequest = null
        _state.value = _state.value.copy(
            focusPoint = null,
            meteringPoint = _state.value.meteringPoint.takeIf { preserveMeteringPoint },
            eyeMeteringPoint = null,
            focusPointSource = FocusPointSource.MANUAL,
            isFocusLocked = false,
            isFocusing = false,
            focusSuccess = null
        )
        refreshUnavailableEyeMetering()
    }

    /**
     * 点击对焦
     */
    fun focusOnPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        focusOnNormalizedPoint(
            normX = x / viewWidth,
            normY = y / viewHeight,
            source = FocusPointSource.MANUAL,
            previewViewAspectRatio = viewWidth.toFloat() / viewHeight,
        )
    }

    fun lockFocusOnPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        PLog.d(TAG, "Lock focus on point: x=$x y=$y w=$viewWidth h=$viewHeight")
        focusOnNormalizedPoint(
            normX = x / viewWidth,
            normY = y / viewHeight,
            source = FocusPointSource.MANUAL,
            lockFocus = true,
            previewViewAspectRatio = viewWidth.toFloat() / viewHeight,
        )
    }

    /** 拖动中更新 AF 区域，松手后扫描一次；整个过程保持独立 AE 区域。 */
    fun moveFocusPoint(normX: Float, normY: Float, viewAspectRatio: Float, finished: Boolean) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { moveFocusPoint(normX, normY, viewAspectRatio, finished) }
            return
        }
        val currentState = _state.value
        if (currentState.meteringPoint == null || currentState.focusPointSource != FocusPointSource.MANUAL) return
        if (!normX.isFinite() || !normY.isFinite() || !viewAspectRatio.isFinite() || viewAspectRatio <= 0f) return
        focusOnNormalizedPoint(
            normX = normX,
            normY = normY,
            source = FocusPointSource.MANUAL,
            lockFocus = currentState.isFocusLocked,
            previewViewAspectRatio = viewAspectRatio,
            preserveMeteringPoint = true,
            triggerFocus = finished,
        )
    }

    fun focusOnNormalizedPoint(
        normX: Float,
        normY: Float,
        source: FocusPointSource,
        lockFocus: Boolean = false,
        previewViewAspectRatio: Float? = null,
        preserveMeteringPoint: Boolean = false,
        triggerFocus: Boolean = true,
    ) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                focusOnNormalizedPoint(
                    normX = normX,
                    normY = normY,
                    source = source,
                    lockFocus = lockFocus,
                    previewViewAspectRatio = previewViewAspectRatio,
                    preserveMeteringPoint = preserveMeteringPoint,
                    triggerFocus = triggerFocus,
                )
            }
            return
        }
        if (isCaptureFocusFrozen || _state.value.isCapturing) {
            PLog.d(TAG, "Ignoring focus update while capture focus is frozen")
            return
        }
        if (!_state.value.isAutoFocus) {
            if (source == FocusPointSource.MANUAL && !lockFocus && !preserveMeteringPoint && triggerFocus) {
                moveMeteringPoint(normX, normY, previewViewAspectRatio ?: _state.value.getPreviewAspectRatio())
            }
            return
        }
        if (
            source == FocusPointSource.EYE &&
            !_state.value.supportsPointAutoFocus
        ) {
            PLog.d(TAG, "Ignoring eye-focus AF trigger on a fixed-focus camera")
            return
        }
        if (
            source == FocusPointSource.EYE &&
            _state.value.focusPoint != null &&
            _state.value.focusPointSource == FocusPointSource.MANUAL
        ) {
            PLog.d(TAG, "Ignoring stale eye-focus update while manual point focus is active")
            return
        }
        val openCameraId = getActiveOpenCameraId()
        if (openCameraId.isEmpty()) return

        // 重置场景变化检测状态（新的对焦覆盖旧的）
        isFocusLockedWaitingForSceneChange = false
        sceneChangeFrameCount = 0

        try {
            val builder = previewRequestBuilder ?: return
            val previousEyeAfRegions = if (source == FocusPointSource.EYE && maxAfRegions > 0) {
                builder.get(CaptureRequest.CONTROL_AF_REGIONS)
            } else null
            val normalizedX = normX.coerceIn(0f, 1f)
            val normalizedY = normY.coerceIn(0f, 1f)
            val mapping = mapPreviewMeteringPoint(normalizedX, normalizedY, previewViewAspectRatio) ?: return
            if (source == FocusPointSource.MANUAL) {
                eyeTargetLastSeenElapsedMs = 0L
                previewEyeMeteringRequest = null
                if (!preserveMeteringPoint) pointMeteringViewAspectRatio = previewViewAspectRatio
            }

            // 存储UI坐标用于显示对焦框
            _state.value = _state.value.copy(
                focusPoint = Pair(normalizedX, normalizedY),
                meteringPoint = if (preserveMeteringPoint || source == FocusPointSource.EYE) {
                    _state.value.meteringPoint
                } else null,
                eyeMeteringPoint = _state.value.eyeMeteringPoint.takeIf { source == FocusPointSource.EYE },
                focusPointSource = source,
                isFocusLocked = lockFocus,
                isFocusing = triggerFocus,
                focusSuccess = null
            )
            // AF 区域保持为可见画面的 10%，避免 SCALER_CROP_REGION 变焦后区域相对画面膨胀。
            val afRect = PreviewMeteringMapper.buildCenteredRegion(
                mapping = mapping,
                widthFraction = AF_REGION_WIDTH_FRACTION,
                heightFraction = AF_REGION_HEIGHT_FRACTION,
            ).toAndroidRect()
            val afRegion = MeteringRectangle(afRect, MeteringRectangle.METERING_WEIGHT_MAX)

            if (triggerFocus) {
                PLog.d(
                    TAG,
                    "Focus mapping: ui=($normalizedX,$normalizedY) " +
                        "source=$source preserveMetering=$preserveMeteringPoint " +
                        "coordinateCamera=${activeOutputPhysicalCameraId ?: openCameraId} " +
                        "requestZoom=${builder.get(CaptureRequest.CONTROL_ZOOM_RATIO)} " +
                        "requestCrop=${builder.get(CaptureRequest.SCALER_CROP_REGION)} " +
                        "visible=${mapping.visibleRegion} center=(${mapping.centerX},${mapping.centerY}) " +
                        "af=$afRect metering=${_state.value.effectiveMeteringMode}"
                )
            }

            if (maxAfRegions > 0) {
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(afRegion))
            }
            if (source == FocusPointSource.MANUAL &&
                (!preserveMeteringPoint || previewRawMeteringRequest?.target == RawMeteringTarget.EYE)
            ) {
                applyMeteringRegions()
            }
            val afMode = CaptureRequest.CONTROL_AF_MODE_AUTO
            _state.value = _state.value.copy(currentAfMode = afMode)
            if (!triggerFocus) {
                updatePreview()
            } else if (!submitOneShotAfTrigger(afMode, "point focus")) {
                PLog.w(TAG, "Unable to submit point-focus AF trigger")
                if (source == FocusPointSource.EYE) {
                    if (maxAfRegions > 0) builder.set(CaptureRequest.CONTROL_AF_REGIONS, previousEyeAfRegions)
                }
                _state.value = _state.value.copy(isFocusing = false, focusSuccess = false)
            }

            // 对焦后通过场景变化检测自动恢复连续对焦（不再使用固定延迟）

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to focus", e)
            _state.value = _state.value.copy(isFocusing = false, focusSuccess = false)
        }
    }

    /** 更新已确认的人眼测光位置，AF 扫描仍由调用方节流。 */
    fun updateEyeFocusTarget(normX: Float, normY: Float, previewViewAspectRatio: Float? = null) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { updateEyeFocusTarget(normX, normY, previewViewAspectRatio) }
            return
        }
        if (!normX.isFinite() || !normY.isFinite()) return
        val currentState = _state.value
        if (!currentState.isAutoFocus || currentState.isCapturing || isCaptureFocusFrozen) return
        if (currentState.focusPoint != null && currentState.focusPointSource == FocusPointSource.MANUAL) {
            return
        }
        eyeTargetLastSeenElapsedMs = SystemClock.elapsedRealtime()
        val point = normX.coerceIn(0f, 1f) to normY.coerceIn(0f, 1f)
        _state.value = currentState.copy(
            focusPoint = point,
            focusPointSource = FocusPointSource.EYE,
            isFocusLocked = false,
        )
        val builder = previewRequestBuilder ?: return
        val aspect = previewViewAspectRatio?.takeIf { it.isFinite() && it > 0f } ?: currentState.getPreviewAspectRatio()
        val previous = currentEyeMeteringRequest()
        if (previous != null && currentState.eyeMeteringPoint == previous.viewPoint &&
            previous.viewAspectRatio == aspect &&
            hypot(point.first - previous.viewPoint.first, point.second - previous.viewPoint.second) < EYE_METERING_MOVE_THRESHOLD
        ) {
            return
        }
        val mapping = mapPreviewMeteringPoint(point.first, point.second, aspect) ?: return
        previewEyeMeteringRequest = PreviewEyeMeteringRequest(
            builder = builder,
            scalerCrop = builder.get(CaptureRequest.SCALER_CROP_REGION)?.let(::Rect),
            zoomRatio = builder.get(CaptureRequest.CONTROL_ZOOM_RATIO),
            viewPoint = point,
            viewAspectRatio = aspect,
            mapping = mapping,
        )
        applyMeteringRegions()
        updatePreview()
    }

    fun cancelEyeFocus(reason: String) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { cancelEyeFocus(reason) }
            return
        }
        if (_state.value.focusPointSource != FocusPointSource.EYE) return
        PLog.d(TAG, "Cancel eye focus: $reason")
        if (isCaptureFocusFrozen || !_state.value.supportsPointAutoFocus) {
            val wasEyeMetering = previewRawMeteringRequest?.target == RawMeteringTarget.EYE
            clearPointFocusState(preserveMeteringPoint = true)
            if (wasEyeMetering && !isCaptureFocusFrozen) updatePreview()
            return
        }
        if (_state.value.isAutoFocus) {
            restoreContinuousAf(preserveMeteringPoint = true)
        } else {
            clearPointFocusState(preserveMeteringPoint = true)
            previewRequestBuilder?.apply {
                clearCustomAfRegions(this)
                applyFocusSettings(this, _state.value)
                applyMeteringRegions()
                updatePreview()
            }
        }
    }

    private fun isEyeTargetRecentlySeen(): Boolean {
        return _state.value.focusPointSource == FocusPointSource.EYE &&
            eyeTargetLastSeenElapsedMs > 0L &&
            SystemClock.elapsedRealtime() - eyeTargetLastSeenElapsedMs <= EYE_TARGET_RECENT_MS
    }

// ==================== 其他设置 ====================

    /**
     * 设置画面比例
     */
    fun setAspectRatio(ratio: AspectRatio) {
        _state.value = _state.value.copy(aspectRatio = ratio)
    }

    /**
     * 设置 LUT 启用状态
     */
    fun setLutEnabled(enabled: Boolean) {
        if (_state.value.lutEnabled == enabled) return
        _state.value = _state.value.copy(lutEnabled = enabled)
    }

    fun setLogLutActive(isLogLut: Boolean) {
        if (_state.value.isLogLutActive == isLogLut) return
        _state.value = _state.value.copy(isLogLutActive = isLogLut)
    }

    fun setCaptureMode(
        mode: CaptureMode,
        ultraHighResolution: Boolean? = null,
        virtualAperture: Float? = null,
    ) {
        val state = _state.value
        // Preference updates only select the base Camera2 mode. They leave an active Ultra HD mode intact.
        val enableUltraHighResolution = mode == CaptureMode.PHOTO &&
            (ultraHighResolution ?: state.ultraHighResolutionEnabled)
        val baseModeChanged = state.captureMode != mode
        val ultraModeChanged = state.ultraHighResolutionEnabled != enableUltraHighResolution
        val apertureEnabled = virtualAperture?.let { it > 0f }
        val apertureValue = virtualAperture?.takeIf { it > 0f }
        val apertureChanged = (apertureEnabled != null && apertureEnabled != state.isVirtualApertureEnabled) ||
            (apertureValue != null && apertureValue != state.virtualAperture)
        if ((!baseModeChanged && !ultraModeChanged && !apertureChanged) ||
            state.videoRecordingState.isRecording || state.videoRecordingState.isProcessing
        ) {
            return
        }
        _state.update { current ->
            val withAperture = current.copy(
                isVirtualApertureEnabled = apertureEnabled ?: current.isVirtualApertureEnabled,
                virtualAperture = apertureValue ?: current.virtualAperture,
            )
            if (!baseModeChanged && !ultraModeChanged) return@update withAperture

            withAperture.copy(
                captureMode = mode,
                ultraHighResolutionEnabled = enableUltraHighResolution,
                monochromeModeEnabled = if (mode == CaptureMode.PHOTO && !enableUltraHighResolution) {
                    current.monochromeModeEnabled
                } else {
                    false
                },
                videoConfig = if (mode == CaptureMode.VIDEO) current.videoConfig
                    else current.videoConfig.copy(logProfile = VideoLogProfile.OFF),
                countdownValue = 0,
                isCapturingLivePhoto = false,
                isPreviewActive = if (ultraModeChanged) false else current.isPreviewActive,
                previewFirstFrameTimestampNs = if (ultraModeChanged) null else current.previewFirstFrameTimestampNs,
            ).let { next ->
                when {
                    mode == CaptureMode.VIDEO ->
                        next.copy(shutterSpeed = coerceManualShutterSpeed(next, next.shutterSpeed))
                    baseModeChanged && mode == CaptureMode.PORTRAIT ->
                        next.withPortraitDefaultLens(
                            current.getCurrentCameraInfo()?.lensFacing ?: CameraCharacteristics.LENS_FACING_BACK
                        )
                    else -> next
                }
            }
        }
        if (!baseModeChanged) return
        if (mode == CaptureMode.VIDEO) {
            livePhotoRecorder.stopRecording()
            refreshVideoCapabilities()
        } else {
            stopVideoRecordingTicker()
            _state.update { it.copy(videoRecordingState = VideoRecordingState()) }
            if (_state.value.isLivePhotoEnabled) {
                livePhotoRecorder.startRecording()
            }
        }
    }

    private var resolutionBeforeOpenGate: VideoResolutionPreset? = null

    fun setVideoResolution(resolution: VideoResolutionPreset) {
        _state.update { it.copy(videoConfig = it.videoConfig.copy(resolution = resolution)) }
        refreshVideoCapabilities()
    }

    fun setVideoFps(fps: VideoFpsPreset) {
        _state.update { it.copy(videoConfig = it.videoConfig.copy(fps = fps)).withAperturePriorityShutterLimit() }
        refreshVideoCapabilities()
        previewRequestBuilder?.apply {
            applyBaseCameraSettings(this, isCapture = false)
            updatePreview()
        }
    }

    fun setVideoAspectRatio(aspectRatio: VideoAspectRatio) {
        val currentConfig = _state.value.videoConfig
        val enteringOpenGate = aspectRatio == VideoAspectRatio.OPEN_GATE &&
            currentConfig.aspectRatio != VideoAspectRatio.OPEN_GATE
        val leavingOpenGate = aspectRatio != VideoAspectRatio.OPEN_GATE &&
            currentConfig.aspectRatio == VideoAspectRatio.OPEN_GATE
        if (enteringOpenGate) {
            resolutionBeforeOpenGate = currentConfig.resolution
        }
        val resolution = when {
            enteringOpenGate -> VideoResolutionPreset.MAX
            leavingOpenGate && currentConfig.resolution == VideoResolutionPreset.MAX ->
                resolutionBeforeOpenGate ?: currentConfig.resolution
            else -> currentConfig.resolution
        }
        _state.update { it.copy(videoConfig = it.videoConfig.copy(aspectRatio = aspectRatio, resolution = resolution)) }
        refreshVideoCapabilities()
    }

    fun setVideoLogLutMode(mode: VideoLogLutMode) {
        if (_state.value.videoRecordingState.isRecording || _state.value.videoRecordingState.isProcessing) return
        _state.update { it.copy(videoConfig = it.videoConfig.copy(logLutMode = mode)) }
    }

    fun setVideoLogProfile(logProfile: VideoLogProfile) {
        val previousProfile = _state.value.videoConfig.logProfile
        val resolvedProfile = if (_state.value.captureMode == CaptureMode.VIDEO) {
            logProfile
        } else {
            VideoLogProfile.OFF
        }
        _state.update { it.copy(videoConfig = it.videoConfig.copy(logProfile = resolvedProfile)) }
        refreshVideoCapabilities()
        val appliedProfile = _state.value.videoConfig.logProfile
        if (previousProfile != appliedProfile || logProfile != appliedProfile) {
            PLog.d(
                TAG,
                "Video Log selection: requested=${logProfile.name}, previous=${previousProfile.name}, " +
                    "applied=${appliedProfile.name}, mode=${_state.value.captureMode}, " +
                    "lifecycle=$cameraDeviceLifecycle"
            )
        }
        previewRequestBuilder?.apply {
            applyBaseCameraSettings(this, isCapture = false)
            updatePreview()
        }
    }

    fun setVideoPipelineSettings(settings: VideoPipelineSettings) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setVideoPipelineSettings(settings) }
            return
        }
        val state = _state.value
        if (state.videoRecordingState.isRecording || state.videoRecordingState.isProcessing) return
        val previousConfig = state.videoConfig
        val mode = if (settings.stabilizationMode == VideoStabilizationMode.ENHANCED &&
            isEnhancedStabilizationUnavailableForCurrentCamera()
        ) previousConfig.stabilizationMode else settings.stabilizationMode
        val nextConfig = previousConfig.copy(inputMode = settings.inputMode, stabilizationMode = mode)
        val qualityChanged = videoNrLevel != settings.noiseReduction || videoEdgeLevel != settings.edge
        val vendorChanged = oppoSuperStabilizationEnabled != (settings.oppoSuperStabilization && DeviceUtil.isOppo)
        if (mode != settings.stabilizationMode) {
            notifyEnhancedStabilizationUnavailable(EnhancedStabilizationFallback.Video(mode))
        }
        if (nextConfig == previousConfig && !qualityChanged && !vendorChanged) return
        if (mode == VideoStabilizationMode.ENHANCED && previousConfig.stabilizationMode != mode) {
            previousVideoStabilizationMode = previousConfig.stabilizationMode
        } else if (mode != VideoStabilizationMode.ENHANCED) {
            previousVideoStabilizationMode = mode
        }
        videoNrLevel = NoiseReductionLevel.normalize(settings.noiseReduction)
        videoEdgeLevel = settings.edge
        oppoSuperStabilizationEnabled = settings.oppoSuperStabilization && DeviceUtil.isOppo
        _state.update {
            it.copy(videoConfig = it.videoConfig.copy(inputMode = settings.inputMode, stabilizationMode = mode))
        }
        refreshVideoCapabilities()
        val resolvedConfig = _state.value.videoConfig
        PLog.i(TAG, "Video pipeline: selected=${settings.inputMode}, input=${resolvedConfig.effectiveInputMode}, " +
            "stabilization=${resolvedConfig.stabilizationMode}, nr=${resolvedConfig.effectiveInputMode.resolveNoiseReduction(videoNrLevel)}, " +
            "oppoSuperStabilization=${isOppoSuperStabilizationActive()}")
        if (state.captureMode != CaptureMode.VIDEO) return
        val sessionChanged = previousConfig.effectiveInputMode != resolvedConfig.effectiveInputMode ||
            previousConfig.stabilizationMode != resolvedConfig.stabilizationMode || vendorChanged
        if (sessionChanged && cameraDevice != null && previewSurface != null) {
            createPreviewSession()
        } else {
            previewRequestBuilder?.let {
                applyBaseCameraSettings(it, isCapture = false)
                updatePreview()
            }
        }
    }

    fun setVideoBitrate(bitrate: VideoBitratePreset) {
        _state.update { it.copy(videoConfig = it.videoConfig.copy(bitrate = bitrate)) }
        refreshVideoCapabilities()
    }

    fun setVideoCodec(codec: com.hinnka.mycamera.video.VideoCodec) {
        _state.update { it.copy(videoConfig = it.videoConfig.copy(codec = codec)) }
        refreshVideoCapabilities()
    }

    fun setVideoTrue10BitLog(enabled: Boolean) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { setVideoTrue10BitLog(enabled) }
            return
        }
        val state = _state.value
        if (state.videoRecordingState.isRecording || state.videoRecordingState.isProcessing) return
        if (state.videoConfig.true10BitLog == enabled) return
        _state.update { it.copy(videoConfig = it.videoConfig.copy(true10BitLog = enabled)) }
        // Capability resolution drops electronic stabilization when HLG10 becomes active.
        refreshVideoCapabilities()
        val resolvedConfig = _state.value.videoConfig
        PLog.i(
            TAG,
            "True 10-bit Log: enabled=$enabled, log=${resolvedConfig.logProfile.name}, " +
                "stabilization=${resolvedConfig.stabilizationMode}, input=${resolvedConfig.effectiveInputMode}"
        )
        if (state.captureMode != CaptureMode.VIDEO) return
        if (cameraDevice != null && previewSurface != null) {
            createPreviewSession()
        } else {
            previewRequestBuilder?.let {
                applyBaseCameraSettings(it, isCapture = false)
                updatePreview()
            }
        }
    }

    fun setVideoAudioInputId(audioInputId: String) {
        val normalizedAudioInputId = audioInputId.ifBlank { VIDEO_AUDIO_INPUT_AUTO }
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(audioInputId = normalizedAudioInputId))
        }
        videoRecorder.setPreferredAudioInputId(normalizedAudioInputId)
    }

    fun setVideoEnhancedStabilizationStrength(strength: Float) {
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(
                enhancedStabilizationStrength = normalizeStabilizationStrength(strength)
            ))
        }
    }

    fun setVideoEnhancedStabilizationLookahead(lookahead: Int) {
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(
                enhancedStabilizationLookahead = normalizeStabilizationLookahead(lookahead)
            ))
        }
    }

    fun setExternalLensStabilizationConfig(config: ExternalLensStabilizationConfig) {
        realtimeStabilizationCoordinator.setExternalLensStabilizationConfig(config)
    }

    private fun recordOpticalFrameInversion(
        result: CaptureResult,
        physicalResult: CaptureResult?,
        inverted: Boolean,
    ) {
        if (!inverted && !hasOpticalInversionHistory) return
        val logicalTimestamp = result.get(CaptureResult.SENSOR_TIMESTAMP)
            ?.takeIf { it > 0L }
        val physicalTimestamp = physicalResult?.get(CaptureResult.SENSOR_TIMESTAMP)
            ?.takeIf { it > 0L }
        synchronized(opticalFrameInversions) {
            // ImageReader can carry the physical timestamp. Logical output uses the logical one.
            logicalTimestamp?.let { opticalFrameInversions[it] = inverted }
            physicalTimestamp?.let { opticalFrameInversions[it] = inverted }
            while (opticalFrameInversions.size > OPTICAL_FRAME_HISTORY) {
                opticalFrameInversions.pollFirstEntry()
            }
            hasOpticalInversionHistory = opticalFrameInversions.isNotEmpty()
        }
    }

    fun isFrameOpticallyInverted(timestampNs: Long): Boolean {
        if (timestampNs > 0L && hasOpticalInversionHistory) {
            // OES and ordinary YUV can be delivered before their CaptureResult. The nearest
            // previous result preserves orientation until the HAL reports a different source.
            return synchronized(opticalFrameInversions) {
                opticalFrameInversions.floorEntry(timestampNs)?.value ?: false
            }
        }
        return realtimeStabilizationCoordinator.externalLensStabilizationConfig
            .isInvertedFor(activeOpticalCameraId)
    }

    fun setPhotoPreviewStabilizationEnabled(enabled: Boolean) {
        if (_state.value.ultraHighResolutionEnabled) {
            _state.update { it.copy(photoPreviewStabilizationEnabled = enabled) }
            return
        }
        if (enabled && cameraDevice != null &&
            !realtimeStabilizationCoordinator.isCurrentCameraSupported
        ) {
            if (_state.value.photoPreviewStabilizationEnabled) {
                _state.value = _state.value.copy(
                    photoPreviewStabilizationEnabled = false
                )
            }
            PLog.e(TAG, "Photo preview stabilization rejected: current camera is unsupported")
            notifyEnhancedStabilizationUnavailable(
                EnhancedStabilizationFallback.PhotoPreview
            )
            return
        }
        if (_state.value.photoPreviewStabilizationEnabled == enabled) return
        _state.value = _state.value.copy(photoPreviewStabilizationEnabled = enabled)
        if (_state.value.captureMode.isPhoto &&
            cameraDevice != null && previewSurface != null
        ) {
            createPreviewSession(openGeneration = cameraOpenGeneration)
            return
        }
        previewRequestBuilder?.apply {
            applyBaseCameraSettings(this, isCapture = false)
            updatePreview()
        }
    }

    fun setVideoRecordingPath(recordingPath: VideoRecordingPath, recordingTreeUri: String? = null) {
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(
                recordingPath = recordingPath,
                recordingTreeUri = recordingTreeUri?.takeIf { it.isNotBlank() }
            ))
        }
    }

    fun setVideoTorchEnabled(enabled: Boolean) {
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(
                torchEnabled = enabled && current.videoCapabilities.supportsTorch
            ))
        }
        previewRequestBuilder?.apply {
            applyBaseCameraSettings(this, isCapture = false)
            updatePreview()
        }
    }

    fun setVideoLensLockEnabled(enabled: Boolean) {
        if (_state.value.videoConfig.lensLockEnabled == enabled) return
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(lensLockEnabled = enabled))
        }
    }

    fun setVideoWhiteBalanceLockEnabled(enabled: Boolean) {
        if (_state.value.videoConfig.whiteBalanceLockEnabled == enabled) return
        _state.update { current ->
            current.copy(videoConfig = current.videoConfig.copy(whiteBalanceLockEnabled = enabled))
        }
        previewRequestBuilder?.apply {
            applyWhiteBalanceSettings(this, _state.value, isCapture = false)
            updatePreview()
        }
    }

    fun setMirrorFrontCameraEnabled(enabled: Boolean) {
        mirrorFrontCameraEnabled = enabled
    }

    fun startVideoRecording(
        creativeLutConfig: LutConfig? = null,
        creativeRecipeParams: ColorRecipeParams? = null,
        orientationOffsetDegrees: Int = 0
    ) {
        if (_state.value.captureMode != CaptureMode.VIDEO ||
            _state.value.videoRecordingState.isRecording ||
            _state.value.videoRecordingState.isProcessing
        ) {
            return
        }

        if (_state.value.videoCapabilities.availableFps.isEmpty()) {
            onCameraError?.invoke(
                -1,
                context.getString(com.hinnka.mycamera.R.string.camera_video_fps_unavailable),
                false,
            )
            return
        }

        videoCaptureStatsWindowStartMs = 0L
        videoCaptureStatsFrames = 0
        videoCaptureStatsFirstTimestampNs = 0L
        val isFrontCamera = isCurrentCameraFrontFacing()
        val useEnhancedStabilization = shouldUseVideoEnhancedStabilization()
        val cameraInputSize = if (useEnhancedStabilization) {
            _state.value.videoCapabilities.enhancedStabilizationInputSizesByResolution[
                _state.value.videoConfig.resolution
            ]
        } else {
            _state.value.videoCapabilities.cameraInputSizesByResolution[
                _state.value.videoConfig.resolution
            ]
        } ?: _state.value.currentPreviewSize
        if (_state.value.videoConfig.effectiveInputMode == VideoInputMode.YUV) {
            check(cameraInputSize == _state.value.currentPreviewSize) { "Recording must use the configured shared YUV input" }
        }
        val outputSize = _state.value.videoConfig.resolveOutputSize(
            _state.value.videoCapabilities.openGatePortraitAspectRatio,
            cameraInputSize
        )
        val shouldFlipEncodedFrame = isFrontCamera && mirrorFrontCameraEnabled
        val logProfile = _state.value.videoConfig.logProfile
        val monitorOnly = logProfile.isEnabled &&
            _state.value.videoConfig.logLutMode == VideoLogLutMode.MONITOR_ONLY
        val recordingLut = creativeLutConfig?.takeIf {
            !monitorOnly && logProfile.matchesLut(it.curve, it.colorSpace)
        }
        val recordingRecipe = creativeRecipeParams.takeUnless { monitorOnly }
        val colorLayers = buildList {
            if (recordingLut != null || recordingRecipe?.isDefault() == false) {
                add(VideoColorEffectLayer(recordingLut, recordingRecipe))
            }
        }
        PLog.d(
            TAG,
            "Video color output: log=${logProfile.name}, mode=${_state.value.videoConfig.logLutMode}, " +
                "monitorLut=${creativeLutConfig?.title}, recordingLut=${recordingLut?.title}"
        )
        livePhotoRecorder.stopRecordingAndAwaitRelease()
        val started = videoRecorder.startRecording(
            size = outputSize,
            cameraInputSize = cameraInputSize,
            fps = _state.value.videoConfig.fps.fps,
            bitrateMbps = _state.value.videoConfig.bitrate.bitrateMbps,
            codecMime = _state.value.videoConfig.codec.mimeType,
            colorConfig = VideoEncoderColorRequest(
                logProfile = logProfile,
                hasActiveLut = recordingLut != null && (recordingRecipe?.lutIntensity ?: 1f) > 0f
            ),
            colorLayers = colorLayers,
            cameraTimestampSource = getActiveOpenCameraCharacteristics()
                ?.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
                ?: CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN,
            sensorOrientationDegrees = _state.value.getCurrentCameraInfo()?.sensorOrientation
                ?: cachedSensorOrientation,
            orientationHintDegrees = resolveDedicatedVideoOrientationHintDegrees(orientationOffsetDegrees),
            isFrameOpticallyInverted = ::isFrameOpticallyInverted,
            flipEncodedFrame = shouldFlipEncodedFrame,
            inputMode = _state.value.videoConfig.effectiveInputMode,
            enhancedStabilization = useEnhancedStabilization,
            enhancedStabilizationStrength =
                _state.value.videoConfig.enhancedStabilizationStrength,
            enhancedStabilizationLookahead =
                _state.value.videoConfig.enhancedStabilizationLookahead,
            recordingPath = _state.value.videoConfig.recordingPath,
            recordingTreeUri = _state.value.videoConfig.recordingTreeUri,
            onError = { message ->
                PLog.e(TAG, "Video recording error: $message")
                onCameraError?.invoke(-1, message, false)
            }
        ) { uri ->
            PLog.i(TAG, "Video saved: $uri")
            val completeRecording = Runnable {
                _state.value = _state.value.copy(videoRecordingState = VideoRecordingState())
                if (cameraDevice != null && previewSurface != null) {
                    createPreviewSession(openGeneration = cameraOpenGeneration)
                }
                onVideoSaved?.invoke(uri)
            }
            cameraHandler?.post(completeRecording) ?: completeRecording.run()
        }
        if (!started) {
            return
        }
        _state.value = _state.value.copy(
            videoRecordingState = VideoRecordingState(isRecording = true, elapsedMs = 0L)
        )
        videoRecordingPausedMs = 0L
        createPreviewSession(openGeneration = cameraOpenGeneration)
    }

    private fun isCurrentCameraFrontFacing(): Boolean {
        return cachedLensFacing == CameraCharacteristics.LENS_FACING_FRONT ||
            _state.value.getCurrentCameraInfo()?.lensType == LensType.FRONT
    }

    private fun isOppoSuperStabilizationActive(): Boolean =
        oppoSuperStabilizationEnabled && DeviceUtil.isOppo &&
            _state.value.videoConfig.effectiveInputMode.allowsOppoSuperStabilization()

    private fun resolvePhotoSessionTarget(state: CameraState): CustomSessionModeTarget =
        if (state.isProfessionalMode) CustomSessionModeTarget.PROFESSIONAL else CustomSessionModeTarget.PHOTO

    private fun resolvePhotoSessionOperatingMode(
        state: CameraState = _state.value,
        ultraAttempt: UltraHighResolutionAttempt? = null,
        forceRegularOperatingMode: Boolean = false
    ): ResolvedSessionOperatingMode {
        if (ultraAttempt != null) {
            return ResolvedSessionOperatingMode(
                mode = ultraAttempt.variant.operationMode,
                source = SessionOperatingModeSource.ULTRA_HIGH_RESOLUTION
            )
        }
        if (forceRegularOperatingMode) {
            return ResolvedSessionOperatingMode(
                mode = SessionConfiguration.SESSION_REGULAR,
                source = SessionOperatingModeSource.REGULAR
            )
        }
        val customMode = state.customSessionModeSettings.resolveSessionMode(
            target = resolvePhotoSessionTarget(state),
            cameraId = state.currentCameraId,
            fallbackCameraId = activeOpenCameraId.takeIf { it.isNotEmpty() }
        )
        if (customMode != null) {
            return ResolvedSessionOperatingMode(
                mode = customMode,
                source = if (customMode == SessionConfiguration.SESSION_REGULAR) {
                    SessionOperatingModeSource.REGULAR
                } else {
                    SessionOperatingModeSource.CUSTOM
                }
            )
        }
        return ResolvedSessionOperatingMode(
            mode = SessionConfiguration.SESSION_REGULAR,
            source = SessionOperatingModeSource.REGULAR
        )
    }

    private fun resolveVideoSessionOperatingMode(
        state: CameraState = _state.value,
        forceRegularOperatingMode: Boolean = false
    ): ResolvedSessionOperatingMode {
        if (forceRegularOperatingMode) {
            return ResolvedSessionOperatingMode(
                mode = SessionConfiguration.SESSION_REGULAR,
                source = SessionOperatingModeSource.REGULAR
            )
        }
        val customMode = state.customSessionModeSettings.resolveSessionMode(
            target = CustomSessionModeTarget.VIDEO,
            cameraId = state.currentCameraId,
            fallbackCameraId = activeOpenCameraId.takeIf { it.isNotEmpty() }
        )
        if (customMode != null) {
            return ResolvedSessionOperatingMode(
                mode = customMode,
                source = if (customMode == SessionConfiguration.SESSION_REGULAR) {
                    SessionOperatingModeSource.REGULAR
                } else {
                    SessionOperatingModeSource.CUSTOM
                }
            )
        }
        if (!isOppoSuperStabilizationActive()) {
            return ResolvedSessionOperatingMode(
                mode = SessionConfiguration.SESSION_REGULAR,
                source = SessionOperatingModeSource.REGULAR
            )
        }
        val oppoMode = if (isCurrentCameraFrontFacing()) {
            OPPO_SUPER_STABILIZATION_FRONT_SESSION_MODE
        } else {
            OPPO_SUPER_STABILIZATION_REAR_SESSION_MODE
        }
        return ResolvedSessionOperatingMode(
            mode = oppoMode,
            source = SessionOperatingModeSource.OPPO_SUPER_STABILIZATION
        )
    }

    private fun shouldUseVideoEnhancedStabilization(): Boolean {
        val state = _state.value
        return state.videoConfig.stabilizationMode == VideoStabilizationMode.ENHANCED &&
            state.captureMode == CaptureMode.VIDEO &&
            VideoStabilizationMode.ENHANCED in
                state.videoCapabilities.availableStabilizationModes &&
            !isCurrentCameraFrontFacing() &&
            realtimeStabilizationCoordinator.isCurrentCameraSupported
    }

    private fun shouldUseAlgorithmicStabilization(): Boolean {
        val state = _state.value
        return when (state.captureMode) {
            CaptureMode.PHOTO, CaptureMode.PORTRAIT -> state.isPhotoPreviewStabilizationEnabled &&
                realtimeStabilizationCoordinator.isCurrentCameraSupported
            CaptureMode.VIDEO -> shouldUseVideoEnhancedStabilization()
        }
    }

    private fun currentStabilizationCameraId(): String {
        return activeOutputPhysicalCameraId
            ?.takeIf { it.isNotEmpty() }
            ?: getActiveOpenCameraId()
    }

    private fun isEnhancedStabilizationUnavailableForCurrentCamera(): Boolean {
        return currentStabilizationCameraId() in enhancedStabilizationUnavailableCameraIds
    }

    private fun resolvePreviousVideoStabilizationMode(
        availableModes: List<VideoStabilizationMode>
    ): VideoStabilizationMode {
        return previousVideoStabilizationMode.takeIf { mode ->
            mode != VideoStabilizationMode.ENHANCED && mode in availableModes
        } ?: when {
            VideoStabilizationMode.OIS in availableModes -> VideoStabilizationMode.OIS
            VideoStabilizationMode.EIS in availableModes -> VideoStabilizationMode.EIS
            else -> VideoStabilizationMode.OFF
        }
    }

    private fun preferredHardwareVideoStabilizationMode(): VideoStabilizationMode {
        val availableModes = _state.value.videoCapabilities.availableStabilizationModes
        return when {
            VideoStabilizationMode.OIS in availableModes -> VideoStabilizationMode.OIS
            VideoStabilizationMode.EIS in availableModes -> VideoStabilizationMode.EIS
            else -> VideoStabilizationMode.OFF
        }
    }

    internal fun captureVideoFrame(onCaptured: (VideoFrameSnapshot) -> Unit): Boolean =
        videoRecorder.requestFrameSnapshot(onCaptured)

    fun pauseVideoRecording() {
        if (!_state.value.videoRecordingState.isRecording || _state.value.videoRecordingState.isPaused) return
        if (_state.value.videoConfig.effectiveInputMode == VideoInputMode.OES &&
            !updateOesVideoRepeatingTarget(false)
        ) return
        videoRecorder.pauseRecording()
        videoRecordingPauseStartElapsedMs = SystemClock.elapsedRealtime()
        _state.value = _state.value.copy(
            videoRecordingState = _state.value.videoRecordingState.copy(isPaused = true)
        )
    }

    fun resumeVideoRecording() {
        if (!_state.value.videoRecordingState.isRecording || !_state.value.videoRecordingState.isPaused) return
        if (_state.value.videoConfig.effectiveInputMode == VideoInputMode.OES &&
            !updateOesVideoRepeatingTarget(true)
        ) return
        videoRecorder.resumeRecording()
        videoRecordingPausedMs += SystemClock.elapsedRealtime() - videoRecordingPauseStartElapsedMs
        _state.value = _state.value.copy(
            videoRecordingState = _state.value.videoRecordingState.copy(isPaused = false)
        )
    }

    fun stopVideoRecording() {
        if (!_state.value.videoRecordingState.isRecording) return
        videoCaptureStatsWindowStartMs = 0L
        videoCaptureStatsFrames = 0
        videoCaptureStatsFirstTimestampNs = 0L
        stopVideoRecordingTicker()
        _state.value = _state.value.copy(
            videoRecordingState = _state.value.videoRecordingState.copy(
                isRecording = false,
                isPaused = false,
                isProcessing = videoRecorder.isRecording()
            )
        )
        previewRequestBuilder?.apply {
            applyWhiteBalanceSettings(this, _state.value, isCapture = false)
            updatePreview()
        }
        if (_state.value.videoConfig.effectiveInputMode == VideoInputMode.OES) {
            updateOesVideoRepeatingTarget(false)
        }
        videoRecorder.stopRecording()
        if (pendingVendorSessionParameterRestart && cameraDevice != null && previewSurface != null) {
            PLog.d(TAG, "Restarting preview session after recording for pending vendor session parameter change")
            createPreviewSession(openGeneration = cameraOpenGeneration)
        }
    }

    private fun updateOesVideoRepeatingTarget(includeVideoSurface: Boolean): Boolean {
        val device = cameraDevice ?: return false
        val session = captureSession ?: return false
        val previewTarget = previewSurface ?: return false
        val videoTarget = videoRecorder.cameraInputSurface
        if (includeVideoSurface && videoTarget == null) return false
        return try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            val defaultAperture = builder.get(CaptureRequest.LENS_APERTURE)
            builder.apply {
                addTarget(previewTarget)
                if (includeVideoSurface) videoTarget?.let(::addTarget)
                applyBaseCameraSettings(this, isCapture = false)
            }
            session.setRepeatingRequest(builder.build(), previewCallback, cameraHandler)
            previewRequestBuilder = builder
            defaultPreviewAperture = defaultAperture
            true
        } catch (error: Exception) {
            PLog.e(TAG, "Failed to update OES recording target", error)
            false
        }
    }

    private fun resolveDedicatedVideoOrientationHintDegrees(orientationOffsetDegrees: Int): Int {
        // UI 在反向竖屏时保持 0°，录像必须使用包含 180° 的拍摄方向。
        val captureRotationDegrees = OrientationObserver.captureRotationDegrees.toInt()
        val orientationHintDegrees = resolveSurfaceTextureVideoOrientationDegrees(
            deviceRotationDegrees = captureRotationDegrees,
            calibrationOffsetDegrees = orientationOffsetDegrees,
        )
        PLog.d(
            TAG,
            "Video orientation: capture=$captureRotationDegrees, " +
                "calibrationOffset=$orientationOffsetDegrees, orientationHint=$orientationHintDegrees"
        )
        return orientationHintDegrees
    }

// ==================== 延时拍摄和网格线 ====================

    /**
     * 设置延时拍摄秒数
     */
    fun setTimerSeconds(seconds: Int) {
        _state.value = _state.value.copy(timerSeconds = seconds)
    }

    /**
     * 设置倒计时值（用于UI显示）
     */
    fun setCountdownValue(value: Int) {
        _state.value = _state.value.copy(countdownValue = value)
    }

    fun setGridOverlay(visible: Boolean, style: GridStyle) {
        _state.update { it.copy(showGrid = visible, gridStyle = style) }
    }

    internal fun setRawPreviewLevelOverrides(overrides: Map<String, RawPreviewLevelOverrides>) {
        rawPreviewLevelOverrides = overrides
    }

    fun setRawCfaCorrectionModes(modes: Map<String, String>) {
        val previous = _state.value
        val state = previous.copy(rawCfaCorrectionModes = modes.toMap())
        _state.value = state
        val wasQuadBayer = rawPreviewCfaOverride(previous)?.let(RawMetadata::isQuadBayer) == true
        val isQuadBayer = rawPreviewCfaOverride(state)?.let(RawMetadata::isQuadBayer) == true
        if (!state.isProfessionalMode || requestedRawPreviewStream == RawPreviewStream.YUV ||
            !wasQuadBayer || isQuadBayer
        ) return
        val handler = cameraHandler ?: return
        handler.post(object : Runnable {
            override fun run() {
                val current = _state.value
                if (current.currentCameraId != state.currentCameraId || !current.isProfessionalMode ||
                    requestedRawPreviewStream == RawPreviewStream.YUV ||
                    rawPreviewReader != null || cameraDevice == null || previewSurface == null ||
                    rawPreviewCfaOverride(current)?.let(RawMetadata::isQuadBayer) == true
                ) return
                if (current.isCapturing || photoCaptures.isNotEmpty()) {
                    handler.postDelayed(this, RAW_PREVIEW_FALLBACK_RETRY_MS)
                } else {
                    autoYuvRecoveryLensId = null
                    createPreviewSession(openGeneration = cameraOpenGeneration)
                }
            }
        })
    }

    fun setMultiFrameOutputScale(outputScale: Float?) {
        val currentState = _state.value
        val normalizedScale = outputScale?.let(MultiFrameConfig::normalizeOutputScale)
        _state.value = currentState.copy(
            multiFrameOutputScale = normalizedScale,
        )
    }

    fun setUseMultipleExposure(useMultipleExposure: Boolean) {
        _state.update { it.copy(useMultipleExposure = useMultipleExposure) }
    }

    fun onHdrBracketFramesCollected() {
        _state.value = _state.value.copy(
            hdrBracketCapturing = false,
            hdrBracketFrameCount = 0
        )
    }

    fun setJpgMultiFrameDenoiseFrameCount(frameCount: Int) {
        _state.value = _state.value.copy(
            jpgMultiFrameDenoiseFrameCount = MultiFrameConfig.normalizeDenoiseFrameCount(frameCount),
        )
    }

    internal fun setRawTuningFrameCounts(configuration: RawTuningConfiguration) {
        _state.update { it.withRawTuningFrameCounts(configuration) }
    }

    private fun CameraState.withRawTuningFrameCounts(configuration: RawTuningConfiguration): CameraState {
        val common = configuration.settingsForLens(null)
        val bundledLenses = RawTuningConfiguration.bundled.lenses
        val scopeKeys = bundledLenses.keys + configuration.lenses.keys
        fun effectiveFrameCount(key: String, field: (RawTuningOverride) -> Int?): Int? =
            configuration.lenses[key]?.let(field) ?: bundledLenses[key]?.let(field)
        return copy(
            hdrPlusFrameCount = common.hdrPlusFrameCount,
            ultraHighResolutionFrameCount = common.ultraHighResolutionFrameCount,
            hdrPlusFrameCountsByCameraId = scopeKeys.mapNotNull { key ->
                effectiveFrameCount(key, RawTuningOverride::hdrPlusFrameCount)?.let { key to it }
            }.toMap(),
            ultraHighResolutionFrameCountsByCameraId = scopeKeys.mapNotNull { key ->
                effectiveFrameCount(key, RawTuningOverride::ultraHighResolutionFrameCount)?.let { key to it }
            }.toMap(),
        )
    }

    fun setUseJpgMaxHdrComposition(enabled: Boolean) {
        _state.value = _state.value.copy(useJpgMaxHdrComposition = enabled)
    }

    fun setHdrPlusBracketExposureEnabled(enabled: Boolean) {
        _state.update { it.copy(hdrPlusBracketExposureEnabled = enabled) }
    }

    fun setRawProcessingMode(mode: RawProcessingMode) {
        _state.update { it.copy(rawProcessingMode = mode) }
    }


    fun setCapturingLivePhoto(enabled: Boolean) {
        _state.value = _state.value.copy(isCapturingLivePhoto = enabled)
    }

    fun setApplyUltraHDR(enabled: Boolean) {
        _state.value = _state.value.copy(applyUltraHDR = enabled)
    }

// ==================== 拍照 ====================

    private fun supportsAfTrigger(afMode: Int): Boolean {
        return afMode == CaptureRequest.CONTROL_AF_MODE_AUTO ||
            afMode == CaptureRequest.CONTROL_AF_MODE_MACRO ||
            afMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE ||
            afMode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
    }

    private fun resolveValidFocusDistance(result: CaptureResult?, state: CameraState): Float? {
        val resultDistance = result?.get(CaptureResult.LENS_FOCUS_DISTANCE)
            ?.takeIf { it.isFinite() && it >= 0f }
        if (resultDistance != null) return resultDistance
        return if (!state.isAutoFocus) {
            state.focusDistance.takeIf { it.isFinite() && it >= 0f }
        } else {
            null
        }
    }

    private fun submitOneShotAfTrigger(
        afMode: Int,
        reason: String,
    ): Boolean {
        val session = captureSession ?: return false
        val builder = previewRequestBuilder ?: return false
        var submitted = false
        try {
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            session.capture(buildRawMeteredRequest(builder), previewCallback, cameraHandler)
            submitted = true
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to submit one-shot AF trigger for $reason", e)
        } finally {
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        }

        if (submitted) {
            try {
                submitRegularPreviewRequest(session, builder)
            } catch (e: Exception) {
                // The one-shot request is already queued and its callback can still complete the lock.
                PLog.w(TAG, "Unable to resume IDLE repeating request after $reason AF trigger", e)
            }
        }
        return submitted
    }

    private fun prepareCaptureLighting(
        device: CameraDevice,
        reader: ImageReader,
        baseExposureResult: CaptureResult?,
        currentState: CameraState,
    ) {
        val useScreenFlash = shouldUseScreenFlash(currentState)
        val useMultiFrameTorch = shouldUseMultiFrameTorch(currentState)
        val needsPrecapture =
            isFlashSupported &&
            isAePrecaptureSupported() &&
            currentState.flashMode == CameraMetadata.FLASH_MODE_SINGLE &&
            usesCameraAutoExposure(currentState) &&
            resolveStillFlashAeMode() != CaptureRequest.CONTROL_AE_MODE_OFF

        if (useScreenFlash) {
            pendingCaptureDevice = device
            pendingCaptureReader = reader
            pendingCaptureBaseExposureResult = baseExposureResult
            PLog.d(TAG, "Starting front screen flash capture sequence")
            runScreenFlashSequence(currentState) { screenFlashResult ->
                pendingCaptureBaseExposureResult = screenFlashResult ?: pendingCaptureBaseExposureResult
                runCaptureSequence()
            }
        } else if (useMultiFrameTorch) {
            pendingCaptureDevice = device
            pendingCaptureReader = reader
            pendingCaptureBaseExposureResult = baseExposureResult
            isMultiFrameTorchCaptureActive = true
            PLog.d(TAG, "Starting multi-frame torch warm-up")
            runMultiFrameTorchWarmupSequence { torchResult ->
                pendingCaptureBaseExposureResult = torchResult ?: pendingCaptureBaseExposureResult
                runCaptureSequence()
            }
        } else if (needsPrecapture) {
            pendingCaptureDevice = device
            pendingCaptureReader = reader
            pendingCaptureBaseExposureResult = baseExposureResult
            PLog.d(TAG, "启动状态机拍照流程")
            runPrecaptureSequence()
        } else {
            PLog.d(TAG, "直接拍照")
            performCapture(device, reader, baseExposureResult)
        }
    }

    private fun canUseRawZsl(state: CameraState): Boolean =
        ultraHighResolutionAttempt == null && state.isProfessionalMode &&
            state.flashMode == CameraMetadata.FLASH_MODE_OFF &&
            !state.isHdrPlusBracketExposureEnabled &&
            !shouldApplyRawMinShutterLimit(state) &&
            (usesCameraAutoExposure(state) || coercePreviewExposureTime(state) == state.shutterSpeed)

    private fun takeRawZslFrames(
        state: CameraState,
        reader: ImageReader,
        shutterElapsedNs: Long,
    ): List<RawZslFrameCache.Frame> {
        if (reader !== rawPreviewReader || !canUseRawZsl(state) ||
            state.isFocusing || previewUpdateScheduled.get()
        ) return emptyList()
        val repeatingRequest = rawZslRepeatingRequest ?: return emptyList()
        val frameCount = state.activeMultiFrameCount
        // Auto-exposure Live Photo keeps its existing AE mode throughout capture.
        val canTopUp = supportsManualSensorExposure && (!state.isLivePhotoEnabled || !usesCameraAutoExposure(state))
        val eligible = { frame: RawZslFrameCache.Frame ->
            frame.result.request === repeatingRequest && frame.cameraId == rawZslCameraId &&
                matchesRawZslCapture(frame, state)
        }
        return rawZslCache.takeLatest(
            nowElapsedNs = SystemClock.elapsedRealtimeNanos(),
            frameLimit = frameCount,
            minimumCount = if (canTopUp) 1 else frameCount,
            isAnchor = { isRawZslFrameFresh(it, shutterElapsedNs) && eligible(it) },
            isCompatible = { anchor, prior -> eligible(prior) && matchesRawZslStack(anchor, prior) },
        )
    }

    private fun matchesRawZslStack(anchor: RawZslFrameCache.Frame, frame: RawZslFrameCache.Frame): Boolean {
        val reference = anchor.sourceResult
        val candidate = frame.sourceResult
        return candidate.get(CaptureResult.SENSOR_EXPOSURE_TIME) == reference.get(CaptureResult.SENSOR_EXPOSURE_TIME) &&
            candidate.get(CaptureResult.SENSOR_SENSITIVITY) == reference.get(CaptureResult.SENSOR_SENSITIVITY) &&
            candidate.get(CaptureResult.LENS_APERTURE) == reference.get(CaptureResult.LENS_APERTURE) &&
            candidate.get(CaptureResult.LENS_FOCUS_DISTANCE) == reference.get(CaptureResult.LENS_FOCUS_DISTANCE) &&
            candidate.get(CaptureResult.SCALER_CROP_REGION) == reference.get(CaptureResult.SCALER_CROP_REGION) &&
            candidate.get(CaptureResult.CONTROL_ZOOM_RATIO) == reference.get(CaptureResult.CONTROL_ZOOM_RATIO)
    }

    private fun isRawZslFrameFresh(frame: RawZslFrameCache.Frame, shutterElapsedNs: Long): Boolean {
        // The result's sensor clock can be compared with the shutter only on REALTIME devices.
        val frameElapsedNs = if (
            frame.sensorTimestampSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        ) frame.timestampNs else frame.arrivedElapsedNs
        return shutterElapsedNs - frameElapsedNs in 0L until rawZslCache.maxAgeNs
    }

    private fun matchesRawZslCapture(frame: RawZslFrameCache.Frame, state: CameraState): Boolean {
        val request = frame.result.request
        val result = frame.sourceResult
        val exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return false
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return false
        if (exposureNs !in 1L until rawZslCache.maxAgeNs || iso <= 0 ||
            request.get(CaptureRequest.FLASH_MODE) != CaptureRequest.FLASH_MODE_OFF ||
            result.get(CaptureResult.LENS_STATE) == CaptureResult.LENS_STATE_MOVING
        ) return false
        when (result.get(CaptureResult.FLASH_STATE) ?: frame.result.get(CaptureResult.FLASH_STATE)) {
            CaptureResult.FLASH_STATE_FIRED, CaptureResult.FLASH_STATE_PARTIAL -> return false
        }
        when (result.get(CaptureResult.CONTROL_AF_STATE) ?: frame.result.get(CaptureResult.CONTROL_AF_STATE)) {
            CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN,
            CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN,
            CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED,
            CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> return false
        }
        if (!usesCameraAutoExposure(state)) {
            return request.get(CaptureRequest.CONTROL_AE_MODE) == CaptureRequest.CONTROL_AE_MODE_OFF &&
                request.get(CaptureRequest.SENSOR_SENSITIVITY) == state.iso &&
                request.get(CaptureRequest.SENSOR_EXPOSURE_TIME) == state.shutterSpeed
        }
        when (result.get(CaptureResult.CONTROL_AE_STATE) ?: frame.result.get(CaptureResult.CONTROL_AE_STATE)) {
            CaptureResult.CONTROL_AE_STATE_SEARCHING,
            CaptureResult.CONTROL_AE_STATE_PRECAPTURE,
            CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED -> return false
        }
        val compensation = request.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION) ?: 0
        return request.get(CaptureRequest.CONTROL_AE_MODE) == resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON) &&
            compensation == state.exposureCompensation
    }

    /**
     * 拍照
     */
    internal fun capture(
        cameraId: String,
        rawTuningConfiguration: RawTuningConfiguration,
        photoCaptureOptions: PhotoCaptureOptions,
        onAccepted: ((Long) -> Unit)? = null,
    ) {
        val shutterElapsedNs = SystemClock.elapsedRealtimeNanos()
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                captureAt(shutterElapsedNs, cameraId, rawTuningConfiguration, photoCaptureOptions, onAccepted)
            }
            return
        }
        captureAt(shutterElapsedNs, cameraId, rawTuningConfiguration, photoCaptureOptions, onAccepted)
    }

    private fun captureAt(
        shutterElapsedNs: Long,
        cameraId: String,
        rawTuningConfiguration: RawTuningConfiguration,
        photoCaptureOptions: PhotoCaptureOptions,
        onAccepted: ((Long) -> Unit)?,
    ) {
        val currentState = _state.value
        if (currentState.currentCameraId != cameraId) return
        if (isAutoPreviewStarting()) return
        val state = currentState.withRawTuningFrameCounts(rawTuningConfiguration)
        if (!state.captureMode.isPhoto) return
        if (state.ultraHighResolutionEnabled != (ultraHighResolutionAttempt != null)) return
        ultraHighResolutionAttempt?.let { attempt ->
            if (state.currentCameraId != attempt.cameraId) return
            if (!state.ultraHighResolutionEnabled || !state.isPreviewActive || photoCaptures.isNotEmpty()) return
            if (acquiredUltraHighResolutionStills.get() + state.activeMultiFrameCount >
                MultiFrameConfig.MAX_ULTRA_HIGH_RESOLUTION_FRAME_COUNT
            ) return
        }
        if (state.isCapturing) {
            PLog.d(TAG, "Ignoring capture request while a capture is already active")
            return
        }
        val device = cameraDevice ?: return
        val reader = imageReader ?: return
        if (captureSession == null) return
        val cachedFrames = ArrayDeque(takeRawZslFrames(state, reader, shutterElapsedNs))
        val cachedLivePhotoCapture = if (state.isLivePhotoEnabled) {
            cachedFrames.peekLast()?.let { livePhotoRecorder.snapshotAt(it.timestampNs / 1_000L) }
        } else null
        if (state.isLivePhotoEnabled && cachedLivePhotoCapture == null) {
            cachedFrames.forEach(RawZslFrameCache.Frame::close)
            cachedFrames.clear()
        }
        if (cachedFrames.isEmpty()) clearRawZslFrames()
        val shot = reservePhotoCapture(state, reader, photoCaptureOptions, cachedFrames = cachedFrames)
        if (shot == null) {
            cachedFrames.forEach(RawZslFrameCache.Frame::close)
            cachedLivePhotoCapture?.let(livePhotoRecorder::cancelCapture)
            return
        }
        activePhotoCapture = shot
        shot.livePhotoCapture = cachedLivePhotoCapture
        _state.update { it.copy(isCapturing = true, photoCaptureProgress = null) }
        try {
            onAccepted?.invoke(shot.id)
        } catch (e: Exception) {
            cachedFrames.forEach(RawZslFrameCache.Frame::close)
            failPhotoCapture(shot, "capture acceptance callback failed")
            finishPhotoCaptureSequence(shot, successful = false)
            PLog.e(TAG, "Capture acceptance callback failed", e)
            return
        }

        try {
            if (state.isLivePhotoEnabled && cachedLivePhotoCapture == null) {
                shot.livePhotoCapture = livePhotoRecorder.snapshot()
            }

            if (!state.isLivePhotoEnabled) {
                // 播放快门音效
                onPlayShutterSound?.invoke()
            }

            val anchor = cachedFrames.peekLast()
            if (anchor != null) {
                getCameraCharacteristicsOrNull(anchor.cameraId, "ZSL bracket scene stats")
                    ?.let { anchorCharacteristics ->
                        MultiFrameBracketExposureEstimator.analyzeRawImage(
                            image = anchor.image,
                            result = anchor.sourceResult,
                            characteristics = anchorCharacteristics,
                            cameraId = anchor.cameraId,
                            source = BracketSceneStats.Source.RAW_ZSL_CACHE,
                            capturedElapsedNs = SystemClock.elapsedRealtimeNanos(),
                            blackBorderCrop = rawPreviewBlackBorderCrop,
                        )?.let { stats ->
                            latestRawBracketSceneStats = stats
                            lastRawBracketSceneSampleElapsedNs = stats.capturedElapsedNs
                        }
                    }
                rawZslCache.discardThrough(anchor.timestampNs)
                shot.rawZslAnchorTimestampNs = anchor.timestampNs
                while (!shot.failed) {
                    val frame = cachedFrames.pollFirst() ?: break
                    // The regular capture path now owns this frame's lease.
                    processAndTriggerCapture(frame.image, frame.result, shot, fromRawZsl = true)
                }
                shot.cachedAnchorInfo = shot.frames[anchor.timestampNs]?.captureInfo
                if (shot.cachedAnchorInfo == null) {
                    finishPhotoCaptureSequence(shot, successful = false)
                    return
                }
                PLog.i(
                    TAG,
                    "RAW ZSL capture: id=${shot.id} cached=${shot.cachedFrameCount} " +
                        "fresh=${shot.freshFrameCount} anchor=${anchor.result.frameNumber}",
                )
                if (shot.freshFrameCount == 0) {
                    finishPhotoCaptureSequence(shot, successful = true)
                } else {
                    lastCaptureResult = null
                    burstGyroRecorder.start(cameraHandler)
                    performCapture(device, reader, baseExposureResult = anchor.sourceResult)
                }
                return
            }

            val baseExposureResult = lastCaptureResult
            // 关键修复：每次拍照前重置拍摄结果
            lastCaptureResult = null
            PLog.i(
                TAG,
                "开始拍照 - 闪光模式: ${_state.value.flashMode}, ISO模式: ${if (_state.value.isIsoAuto) "自动" else "手动(${_state.value.iso})"}"
            )
            // 只有在【自动曝光 + 单次闪光】时才使用预闪流程
            // 手动曝光模式下，AE_PRECAPTURE_TRIGGER 不生效（因为 AE_MODE=OFF），直接拍照
            val currentState = if (isRawCaptureReader(reader)) shot.state else _state.value
            if (currentState.requiresMultiFrameCaptureSequence) {
                burstGyroRecorder.start(cameraHandler)
            }
            prepareCaptureLighting(device, reader, baseExposureResult, currentState)

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to capture", e)
            PLog.e(TAG, "拍照失败", e)
            _state.value = _state.value.copy(isCapturing = false)
            burstGyroRecorder.stop()
            resetPreviewAfterCapture()
        } finally {
            cachedFrames.forEach(RawZslFrameCache.Frame::close)
        }
    }

    private fun performHdrBracketCapture(
        device: CameraDevice,
        reader: ImageReader,
        session: CameraCaptureSession,
        zeroEvFrameCount: Int,
        playShutterSound: Boolean,
        baseExposureResult: CaptureResult?
    ) {
        val currentState = _state.value
        val normalizedZeroEvFrameCount = zeroEvFrameCount.coerceIn(
            0,
            MultiFrameConfig.MAX_FRAME_COUNT
        )
        val evOffsets = buildHdrBracketEvOffsets(normalizedZeroEvFrameCount)
        val hdrFrameCount = evOffsets.size
        _state.value = _state.value.copy(
            isCapturing = true,
            hdrBracketCapturing = true,
            hdrBracketFrameCount = hdrFrameCount
        )

        try {
            if (playShutterSound && !_state.value.isLivePhotoEnabled) {
                onPlayShutterSound?.invoke()
            }
            val shot = activePhotoCapture ?: error("Missing HDR capture reservation")
            val captureOptions = shot.photoCaptureOptions
            val manualBaseExposure = resolveHdrBracketManualBaseExposure(currentState, baseExposureResult)
            logHdrBracketBaseExposure(currentState, baseExposureResult, manualBaseExposure)
            val requests = evOffsets.mapIndexed { index, evOffset ->
                device.createCaptureRequest(captureOptions.template.camera2Value).apply {
                    setTag(index)
                    addTarget(reader.surface)
                    applyBaseCameraSettings(
                        builder = this,
                        isCapture = true,
                        isRawCapture = false,
                        disableZslForHdrCapture = true,
                        currentState = currentState,
                    )
                    applyHdrBracketExposure(this, currentState, evOffset, manualBaseExposure)
                    setAePrecaptureTriggerIfSupported(
                        this,
                        CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
                    )
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                    if (currentState.awbMode != CameraMetadata.CONTROL_AWB_MODE_OFF) {
                        set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    }
                    copyStillFocusSettingsFromPreview(this)
                    applyMultiFrameCaptureConsistency(
                        builder = this,
                        state = currentState,
                        baseResult = baseExposureResult,
                        lockExposure = false,
                        isRawCapture = false,
                    )
                    captureOptions.intent.camera2Value?.let { set(CaptureRequest.CONTROL_CAPTURE_INTENT, it) }
                    PLog.d(TAG, "HDR bracket request[$index]: ev=$evOffset, manual=${manualBaseExposure != null}")
                }.build()
            }

            shot.state = shot.state.copy(hdrBracketCapturing = true, hdrBracketFrameCount = hdrFrameCount)
            submitPhotoCapture(shot, session, requests, baseExposureResult)
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to capture HDR bracket", e)
            _state.value = _state.value.copy(
                isCapturing = false,
                hdrBracketCapturing = false,
                hdrBracketFrameCount = 0
            )
            burstGyroRecorder.stop()
            onHdrBracketCaptureFailed?.invoke()
            resetPreviewAfterCapture()
        }
    }

    private fun buildHdrBracketEvOffsets(zeroEvFrameCount: Int): List<Float> {
        val zeroCount = zeroEvFrameCount.coerceAtLeast(1)
        return buildList {
            add(0f)
            add(HdrBracketConfig.YUV_LONG_EV)
            add(HdrBracketConfig.YUV_SHORT_EV)
            repeat((zeroCount - 1).coerceAtLeast(0)) {
                add(0f)
            }
        }
    }

    /**
     * 执行实际的拍照操作
     */
    private fun resolveHdrBracketManualBaseExposure(
        state: CameraState,
        baseExposureResult: CaptureResult?
    ): Pair<Int, Long>? {
        if (!isManualSensorSupported || !availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF)) {
            return null
        }
        val baseIso = if (usesCameraAutoExposure(state)) {
            baseExposureResult?.get(CaptureResult.SENSOR_SENSITIVITY)
        } else {
            state.iso
        } ?: return null
        val baseShutter = if (usesCameraAutoExposure(state)) {
            baseExposureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        } else {
            state.shutterSpeed
        } ?: return null
        if (baseIso <= 0 || baseShutter <= 0L) return null
        return Pair(baseIso, baseShutter)
    }

    private fun logHdrBracketBaseExposure(
        state: CameraState,
        baseExposureResult: CaptureResult?,
        manualBaseExposure: Pair<Int, Long>?
    ) {
        val resultIso = baseExposureResult?.get(CaptureResult.SENSOR_SENSITIVITY)
        val resultShutter = baseExposureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val resultCompensation = baseExposureResult?.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)
        PLog.d(
            TAG,
            "HDR bracket base exposure: auto=${state.isAutoExposure}, " +
                    "userComp=${state.exposureCompensation}, userBias=${state.exposureBias}, " +
                    "resultIso=$resultIso, resultShutter=$resultShutter, resultComp=$resultCompensation, " +
                    "manualBase=${manualBaseExposure?.first}/${manualBaseExposure?.second}"
        )
    }

    private fun logHdrBracketActualExposure(request: CaptureRequest, result: CaptureResult) {
        val requestIndex = request.tag as? Int
        val actualIso = result.get(CaptureResult.SENSOR_SENSITIVITY)
        val actualShutter = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val actualCompensation = result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)
        val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
        val afMode = result.get(CaptureResult.CONTROL_AF_MODE)
        val afState = result.get(CaptureResult.CONTROL_AF_STATE)
        val focusDistance = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
        val lensState = result.get(CaptureResult.LENS_STATE)
        PLog.d(
            TAG,
            "HDR bracket result[$requestIndex]: ISO=$actualIso, shutter=$actualShutter, " +
                    "aeComp=$actualCompensation, aeMode=$aeMode, afMode=$afMode, " +
                    "afState=$afState, focus=$focusDistance, lensState=$lensState"
        )
    }

    private fun applyHdrBracketExposure(
        builder: CaptureRequest.Builder,
        state: CameraState,
        evOffset: Float,
        manualBaseExposure: Pair<Int, Long>?
    ) {
        if (manualBaseExposure != null) {
            val (iso, shutter) = calculateHdrBracketManualExposure(
                baseIso = manualBaseExposure.first,
                baseShutter = manualBaseExposure.second,
                evOffset = evOffset,
                state = state
            )
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutter)
            PLog.d(TAG, "HDR bracket manual exposure: ev=$evOffset, ISO=$iso, shutter=$shutter")
            return
        }

        val compensation = calculateHdrBracketExposureCompensation(state, evOffset)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, compensation)
        PLog.d(TAG, "HDR bracket AE compensation: ev=$evOffset, compensation=$compensation")
    }

    private fun calculateHdrBracketManualExposure(
        baseIso: Int,
        baseShutter: Long,
        evOffset: Float,
        state: CameraState
    ): Pair<Int, Long> {
        val isoRange = state.getIsoRange()
        val shutterRange = state.getShutterSpeedRange()
        return HdrBracketConfig.planManualExposure(
            baseIso = baseIso,
            baseShutterNs = baseShutter,
            evOffset = evOffset,
            isoLower = isoRange.lower,
            isoUpper = isoRange.upper,
            shutterLowerNs = shutterRange.lower,
            shutterUpperNs = shutterRange.upper,
        )
    }

    private fun calculateHdrBracketExposureCompensation(state: CameraState, evOffset: Float): Int {
        val evStep = state.getExposureCompensationStep().takeIf { it > 0f } ?: return state.exposureCompensation
        val range = state.getExposureCompensationRange()
        val steps = roundHdrBracketCompensationSteps(evOffset, evStep)
        return (state.exposureCompensation + steps).coerceIn(range.lower, range.upper)
    }

    private fun roundHdrBracketCompensationSteps(evOffset: Float, evStep: Float): Int {
        if (evOffset == 0f) return 0
        val magnitude = (abs(evOffset / evStep) + 0.0001f).roundToInt()
        return if (evOffset < 0f) -magnitude else magnitude
    }

    private fun copyStillFocusSettingsFromPreview(builder: CaptureRequest.Builder) {
        // Single and multi-frame stills inherit preview focus without starting a new AF sweep.
        builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
        previewRequestBuilder?.let { preview ->
            preview.get(CaptureRequest.CONTROL_AF_MODE)?.let {
                builder.set(CaptureRequest.CONTROL_AF_MODE, it)
            }
            preview.get(CaptureRequest.LENS_FOCUS_DISTANCE)?.let {
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
            }
            preview.get(CaptureRequest.CONTROL_AF_REGIONS)?.let {
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, it)
            }
            preview.get(CaptureRequest.CONTROL_AE_REGIONS)?.let {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, it)
            }
        }
        applyFrozenCaptureFocus(builder)
    }

    private fun applyMultiFrameCaptureConsistency(
        builder: CaptureRequest.Builder,
        state: CameraState,
        baseResult: CaptureResult?,
        lockExposure: Boolean,
        isRawCapture: Boolean,
        preferManualExposureLock: Boolean = false,
    ) {
        if (!state.requiresMultiFrameCaptureSequence) return

        if (lockExposure) {
            val useMultiFrameTorch = isMultiFrameTorchCaptureActive
            if (!useMultiFrameTorch) {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            val requestUsesManualExposure =
                builder.get(CaptureRequest.CONTROL_AE_MODE) == CaptureRequest.CONTROL_AE_MODE_OFF
            val aeLockAvailable = getActiveOpenCameraCharacteristics()
                ?.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
            val shouldSwitchToManualExposure =
                isRawCapture &&
                !requestUsesManualExposure &&
                !useMultiFrameTorch &&
                !isScreenFlashCaptureActive &&
                !state.isLivePhotoEnabled &&
                (preferManualExposureLock || !aeLockAvailable)
            if (shouldSwitchToManualExposure) {
                val lockedIso = baseResult?.get(CaptureResult.SENSOR_SENSITIVITY)
                val lockedExposure = baseResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                val canUseManualExposure = isManualSensorSupported &&
                        availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF) &&
                        lockedIso != null && lockedIso > 0 &&
                        lockedExposure != null && lockedExposure > 0L
                if (canUseManualExposure) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    builder.set(CaptureRequest.SENSOR_SENSITIVITY, lockedIso)
                    builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, lockedExposure)
                    applyPreservedPostRawBoostIfSupported(builder, baseResult)
                }
            }

            if (builder.get(CaptureRequest.CONTROL_AE_MODE) != CaptureRequest.CONTROL_AE_MODE_OFF) {
                if (aeLockAvailable) {
                    builder.set(CaptureRequest.CONTROL_AE_LOCK, true)
                }
            }
        }

        val awbLockAvailable = getActiveOpenCameraCharacteristics()
            ?.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
        if (state.awbMode != CameraMetadata.CONTROL_AWB_MODE_OFF && awbLockAvailable) {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
        }

        PLog.d(
            TAG,
            "Multi-frame capture locked exposure=$lockExposure " +
                    "preferManual=$preferManualExposureLock " +
                    "ae=${builder.get(CaptureRequest.CONTROL_AE_MODE)} " +
                    "aeLock=${builder.get(CaptureRequest.CONTROL_AE_LOCK)} " +
                    "flash=${builder.get(CaptureRequest.FLASH_MODE)} " +
                    "iso=${builder.get(CaptureRequest.SENSOR_SENSITIVITY)} " +
                    "shutter=${builder.get(CaptureRequest.SENSOR_EXPOSURE_TIME)} " +
                    "boost=${builder.get(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST)} " +
                    "af=${builder.get(CaptureRequest.CONTROL_AF_MODE)} " +
                    "focus=${builder.get(CaptureRequest.LENS_FOCUS_DISTANCE)}"
        )
    }

    private fun applyPreservedPostRawBoostIfSupported(
        builder: CaptureRequest.Builder,
        baseResult: CaptureResult?,
    ) {
        if (!isCaptureRequestKeyAvailable(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST.name)) return
        val boost = baseResult?.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: return
        val range = getActiveOpenCameraCharacteristics()
            ?.readMetadataOrNull(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)
        val clampedBoost = range?.clamp(boost) ?: boost
        if (clampedBoost > 0) {
            builder.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, clampedBoost)
        }
    }

    private fun resolveDynamicBracketExposurePlan(
        state: CameraState,
        baseResult: CaptureResult?,
        baseRequest: CaptureRequest,
    ): DynamicBracketExposurePlan {
        val nowElapsedNs = SystemClock.elapsedRealtimeNanos()
        val activeCameraId = activeOutputPhysicalCameraId
            ?: getActiveOpenCameraId().takeIf { it.isNotEmpty() }
            ?: state.currentCameraId
        val rawStats = latestRawBracketSceneStats?.takeIf { stats ->
            stats.cameraId == activeCameraId &&
                nowElapsedNs - stats.capturedElapsedNs in 0L..MultiFrameBracketExposureEstimator.MAX_STATS_AGE_NS
        }
        val histogramStats = latestHistogramBracketSceneStats?.takeIf { stats ->
            (stats.cameraId == activeCameraId || stats.cameraId == state.currentCameraId) &&
                nowElapsedNs - stats.capturedElapsedNs in 0L..MultiFrameBracketExposureEstimator.MAX_STATS_AGE_NS
        }
        val selectedStats = rawStats ?: histogramStats
        val baseIso = baseRequest.get(CaptureRequest.SENSOR_SENSITIVITY)
            ?: baseResult?.get(CaptureResult.SENSOR_SENSITIVITY)
            ?: state.iso.takeIf { it > 0 }
        val baseShutter = baseRequest.get(CaptureRequest.SENSOR_EXPOSURE_TIME)
            ?: baseResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            ?: state.shutterSpeed.takeIf { it > 0L }
        val aperture = baseResult?.get(CaptureResult.LENS_APERTURE)
            ?.takeIf { it.isFinite() && it > 0f }
            ?: state.physicalAperture?.takeIf { it.isFinite() && it > 0f }
            ?: state.availableApertures.firstOrNull()?.takeIf { it.isFinite() && it > 0f }
            ?: getActiveOpenCameraCharacteristics()
                ?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                ?.firstOrNull()
                ?.takeIf { it.isFinite() && it > 0f }
        return MultiFrameBracketExposureEstimator.estimate(
            stats = selectedStats,
            baseIso = baseIso,
            baseExposureTimeNs = baseShutter,
            aperture = aperture,
            meteringMode = state.effectiveMeteringMode,
        )
    }

    private fun buildMultiFrameShortCaptureRequest(
        device: CameraDevice,
        reader: ImageReader,
        state: CameraState,
        baseResult: CaptureResult?,
        baseRequest: CaptureRequest,
        isRawCapture: Boolean,
        targetExposureEv: Float,
    ): CaptureRequest? {
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            applyBaseCameraSettings(this, isCapture = true, isRawCapture = isRawCapture, currentState = state)
            setAePrecaptureTriggerIfSupported(
                this,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
            )
            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            copyStillFocusSettingsFromPreview(this)
            applyMultiFrameCaptureConsistency(
                builder = this,
                state = state,
                baseResult = baseResult,
                lockExposure = true,
                isRawCapture = isRawCapture,
                preferManualExposureLock = true,
            )
        }
        if (!applyMultiFrameShortExposure(builder, state, baseResult, baseRequest, targetExposureEv)) {
            return null
        }
        return buildRawMeteredRequest(builder, MultiFrameCaptureRole.SHORT, baseRequest.rawMeteringRequest)
    }

    private fun applyMultiFrameShortExposure(
        builder: CaptureRequest.Builder,
        state: CameraState,
        baseResult: CaptureResult?,
        baseRequest: CaptureRequest,
        targetExposureEv: Float,
    ): Boolean {
        val normalizedTargetEv = MultiFrameConfig.normalizeShortFrameExposureEv(targetExposureEv)
        if (normalizedTargetEv > -DynamicBracketExposurePlan.MIN_EFFECTIVE_SHORT_EV) {
            return false
        }
        val baseIso = baseRequest.get(CaptureRequest.SENSOR_SENSITIVITY)
            ?: baseResult?.get(CaptureResult.SENSOR_SENSITIVITY)
        val baseShutter = baseRequest.get(CaptureRequest.SENSOR_EXPOSURE_TIME)
            ?: baseResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val canUseManualExposure = isManualSensorSupported &&
            availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF) &&
            baseIso != null && baseIso > 0 &&
            baseShutter != null && baseShutter > 0L
        if (canUseManualExposure) {
            val manualBaseIso = checkNotNull(baseIso)
            val manualBaseShutter = checkNotNull(baseShutter)
            val (shortIso, shortShutter) = calculateMultiFrameShortExposure(
                baseIso = manualBaseIso,
                baseShutter = manualBaseShutter,
                state = state,
                targetExposureEv = normalizedTargetEv,
            )
            val baseProduct = manualBaseIso.toDouble() * manualBaseShutter.toDouble()
            val shortProduct = shortIso.toDouble() * shortShutter.toDouble()
            val reductionFactor = if (shortProduct > 0.0) baseProduct / shortProduct else 1.0
            if (reductionFactor < MIN_EFFECTIVE_SHORT_REDUCTION_FACTOR) {
                PLog.i(
                    TAG,
                    "Multi-frame short request skipped: sensor lower limit reached " +
                        "(base=ISO$manualBaseIso/${manualBaseShutter}ns " +
                        "short=ISO$shortIso/${shortShutter}ns factor=$reductionFactor)",
                )
                return false
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, shortIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shortShutter)
            val achievedRatio = shortProduct / baseProduct
            PLog.i(
                TAG,
                "Multi-frame short request: base=ISO$manualBaseIso/${manualBaseShutter}ns " +
                    "short=ISO$shortIso/${shortShutter}ns " +
                    "targetEv=$normalizedTargetEv exposureRatio=$achievedRatio",
            )
            return true
        }

        val compensation = calculateHdrBracketExposureCompensation(state, normalizedTargetEv)
        if (compensation >= state.exposureCompensation) {
            PLog.i(
                TAG,
                "Multi-frame short request skipped: AE compensation floor reached " +
                    "(targetEv=$normalizedTargetEv comp=$compensation)",
            )
            return false
        }
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, compensation)
        PLog.w(
            TAG,
            "Manual sensor exposure unavailable for multi-frame short request; " +
                "using AE compensation=$compensation for ${normalizedTargetEv}EV",
        )
        return true
    }

    private fun calculateMultiFrameShortExposure(
        baseIso: Int,
        baseShutter: Long,
        state: CameraState,
        targetExposureEv: Float,
    ): Pair<Int, Long> {
        val isoRange = state.getIsoRange()
        val shutterRange = state.getShutterSpeedRange()
        val exposureMultiplier = 2.0.pow(targetExposureEv.toDouble())
        val targetProduct = baseIso.toDouble() * baseShutter.toDouble() * exposureMultiplier
        val initialShutter = (baseShutter.toDouble() * exposureMultiplier)
            .roundToLong()
            .coerceIn(shutterRange.lower, shutterRange.upper)
        val shortIso = (targetProduct / initialShutter.toDouble())
            .roundToInt()
            .coerceIn(isoRange.lower, isoRange.upper)
        val shortShutter = (targetProduct / shortIso.toDouble())
            .roundToLong()
            .coerceIn(shutterRange.lower, shutterRange.upper)
        return shortIso to shortShutter
    }

    private fun buildMultiFrameLongCaptureRequest(
        device: CameraDevice,
        reader: ImageReader,
        state: CameraState,
        baseResult: CaptureResult?,
        baseRequest: CaptureRequest,
        isRawCapture: Boolean,
        targetExposureEv: Float,
    ): CaptureRequest? {
        val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(reader.surface)
            applyBaseCameraSettings(this, isCapture = true, isRawCapture = isRawCapture, currentState = state)
            setAePrecaptureTriggerIfSupported(
                this,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
            )
            set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            copyStillFocusSettingsFromPreview(this)
            applyMultiFrameCaptureConsistency(
                builder = this,
                state = state,
                baseResult = baseResult,
                lockExposure = true,
                isRawCapture = isRawCapture,
                preferManualExposureLock = true,
            )
        }
        if (!applyMultiFrameLongExposure(builder, state, baseResult, baseRequest, targetExposureEv)) return null
        return buildRawMeteredRequest(builder, MultiFrameCaptureRole.LONG, baseRequest.rawMeteringRequest)
    }

    private fun applyMultiFrameLongExposure(
        builder: CaptureRequest.Builder,
        state: CameraState,
        baseResult: CaptureResult?,
        baseRequest: CaptureRequest,
        targetExposureEv: Float,
    ): Boolean {
        val normalizedTargetEv = MultiFrameConfig.normalizeLongFrameExposureEv(targetExposureEv)
        if (normalizedTargetEv < DynamicBracketExposurePlan.MIN_EFFECTIVE_LONG_EV) {
            return false
        }
        val baseIso = baseRequest.get(CaptureRequest.SENSOR_SENSITIVITY)
            ?: baseResult?.get(CaptureResult.SENSOR_SENSITIVITY)
        val baseShutter = baseRequest.get(CaptureRequest.SENSOR_EXPOSURE_TIME)
            ?: baseResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val canUseManualExposure = isManualSensorSupported &&
            availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_OFF) &&
            baseIso != null && baseIso > 0 &&
            baseShutter != null && baseShutter > 0L
        if (canUseManualExposure) {
            val manualBaseIso = checkNotNull(baseIso)
            val manualBaseShutter = checkNotNull(baseShutter)
            val isoRange = state.getIsoRange()
            val shutterRange = state.getShutterSpeedRange()
            val sensorCharacteristics = activeOutputPhysicalCameraId?.let { cameraId ->
                getCameraCharacteristicsOrNull(cameraId, "multi-frame long exposure")
            } ?: getActiveOpenCameraCharacteristics()
            val reportedMaxAnalogIso = sensorCharacteristics
                ?.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY)
                ?.takeIf { it > 0 }
            val longFrameIsoUpper = minOf(
                isoRange.upper,
                reportedMaxAnalogIso
                    ?: MultiFrameConfig.LONG_FRAME_FALLBACK_MAX_ANALOG_SENSITIVITY,
            )
            if (longFrameIsoUpper < isoRange.lower) {
                PLog.w(
                    TAG,
                    "Multi-frame long ISO limit ISO$longFrameIsoUpper is below the sensor " +
                        "minimum ISO${isoRange.lower}; long slots will remain normal",
                )
                return false
            }
            val plan = runCatching {
                MultiFrameExposurePlanner.planLongExposure(
                    baseIso = manualBaseIso,
                    baseExposureTimeNs = manualBaseShutter,
                    isoLower = isoRange.lower,
                    isoUpper = longFrameIsoUpper,
                    exposureTimeLowerNs = shutterRange.lower,
                    exposureTimeUpperNs = shutterRange.upper,
                    targetExposureEv = normalizedTargetEv,
                )
            }.onFailure { error ->
                PLog.e(TAG, "Unable to plan bounded multi-frame long exposure", error)
            }.getOrNull()
            if (plan != null) {
                if (plan.upperLimitsProduceLowerExposureThanBase ||
                    plan.plannedDeltaEv < DynamicBracketExposurePlan.MIN_EFFECTIVE_LONG_EV
                ) {
                    PLog.i(
                        TAG,
                        "Multi-frame long exposure skipped under hardware limits: " +
                            "base=ISO$manualBaseIso/${manualBaseShutter}ns " +
                            "bounded=ISO${plan.sensitivityIso}/${plan.exposureTimeNs}ns " +
                            "plannedEv=${plan.plannedDeltaEv} maxAnalogIso=$longFrameIsoUpper; " +
                            "long slots will remain normal",
                    )
                    return false
                }
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, plan.sensitivityIso)
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.exposureTimeNs)
                PLog.i(
                    TAG,
                    "Multi-frame long request: base=ISO$manualBaseIso/${manualBaseShutter}ns " +
                        "long=ISO${plan.sensitivityIso}/${plan.exposureTimeNs}ns " +
                        "targetEv=$normalizedTargetEv " +
                        "plannedEv=${plan.plannedDeltaEv} isoUpperLimited=${plan.isoUpperLimited} " +
                        "shutterUpperLimited=${plan.shutterUpperLimited} " +
                        "maxAnalogIso=$longFrameIsoUpper " +
                        "shutterUpperLimitNs=${plan.exposureTimeUpperLimitNs}",
                )
                return true
            }
        }
        PLog.w(
            TAG,
            "Manual sensor exposure unavailable for bounded multi-frame long request; " +
                "long slots will remain normal",
        )
        return false
    }

    private fun shouldUseJpgMaxHdrCapture(state: CameraState, isRawCapture: Boolean): Boolean {
        return state.captureMode.isPhoto &&
                state.isJpgMaxHdrEnabled &&
                !isMultiFrameTorchCaptureActive &&
                !isScreenFlashCaptureActive &&
                !isRawCapture &&
                !state.burstCapturing &&
                !state.hdrBracketCapturing &&
                !state.useMultipleExposure &&
                !state.isLivePhotoEnabled
    }

    private fun shouldUseMultiFrameTorch(state: CameraState): Boolean {
        return state.requiresMultiFrameCaptureSequence &&
                isFlashSupported &&
                state.flashMode == CameraMetadata.FLASH_MODE_SINGLE
    }

    private fun shouldUseContinuousBurstTorch(state: CameraState): Boolean {
        return state.burstCapturing &&
                isFlashSupported &&
                state.flashMode == CameraMetadata.FLASH_MODE_SINGLE
    }

    private fun resolveHdrBracketZeroEvFrameCount(state: CameraState): Int {
        return if (state.isMultiFrameEnabled) {
            state.activeMultiFrameCount
        } else {
            0
        }
    }

    private fun performCapture(
        device: CameraDevice,
        reader: ImageReader,
        baseExposureResult: CaptureResult? = lastCaptureResult
    ) {
        try {
            val isRawCapture = isRawCaptureReader(reader)
            val shot = activePhotoCapture ?: error("Missing photo capture reservation")
            val isRawZslTopUp = shot.cachedFrameCount > 0
            val currentState = if (isRawCapture) {
                shot.state
            } else {
                screenFlashCaptureState ?: stillFlashCaptureState ?: _state.value
            }
            val useMultiFrameTorch = isMultiFrameTorchCaptureActive
            if (shouldUseJpgMaxHdrCapture(currentState, isRawCapture)) {
                val session = captureSession ?: run {
                    PLog.e(TAG, "Failed to capture JPGmax bracket: capture session unavailable")
                    _state.value = _state.value.copy(isCapturing = false)
                    onHdrBracketCaptureFailed?.invoke()
                    resetPreviewAfterCapture()
                    return
                }
                PLog.d(TAG, "JPGmax YUV bracket capture: options=${shot.photoCaptureOptions}")
                performHdrBracketCapture(
                    device = device,
                    reader = reader,
                    session = session,
                    zeroEvFrameCount = resolveHdrBracketZeroEvFrameCount(currentState),
                    playShutterSound = false,
                    baseExposureResult = baseExposureResult
                )
                return
            }
            val session = captureSession
                ?: throw IllegalStateException("Capture session unavailable")
            refreshUnavailableEyeMetering()

            val useHdrPlusBracketExposurePlan =
                currentState.isHdrPlusBracketExposureEnabled &&
                    !useMultiFrameTorch &&
                    !isScreenFlashCaptureActive &&
                    !(currentState.isLivePhotoEnabled && usesCameraAutoExposure(currentState))
            val captureOptions = shot.photoCaptureOptions
            val captureBuilder = device.createCaptureRequest(captureOptions.template.camera2Value).apply {
                addTarget(reader.surface)
                // Xiaomi requires the YUV companion on stills. The binned RAW remains preview-only.
                ultraHighResolutionCompanionReader?.surface?.let(::addTarget)

                // Do not mirror still capture frames to the GL preview SurfaceTexture.
                // Some camera HALs occasionally deliver a still-capture buffer that
                // SurfaceTexture.updateTexImage cannot bind as an external OES image.
                // if (!isRawCapture && shouldMirrorStillCaptureToPreview()) {
                //     previewSurface?.let { addTarget(it) }
                // }

                // 应用所有相机参数（曝光、白平衡、闪光灯、变焦）
                // isCapture = true 确保使用完整的曝光时间（不限制长曝光）
                applyBaseCameraSettings(
                    this,
                    isCapture = true,
                    isRawCapture = isRawCapture,
                    currentState = currentState,
                )
                captureOptions.intent.camera2Value?.let { set(CaptureRequest.CONTROL_CAPTURE_INTENT, it) }
                shot.ultraHighResolutionAttempt?.let { attempt ->
                    setZslDisabledIfSupported(this)
                    attempt.profile.applyStillParameters(this, attempt.variant.sensorModeRow)
                }
                // A previous multi-frame/torch sequence may have used AE_LOCK. Standard
                // single-frame flash capture must let the flash AE routine choose exposure.
                if (!currentState.requiresMultiFrameCaptureSequence) {
                    set(CaptureRequest.CONTROL_AE_LOCK, false)
                }

                if (useMultiFrameTorch) {
                    if (usesCameraAutoExposure(currentState)) {
                        set(
                            CaptureRequest.CONTROL_AE_MODE,
                            resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
                        )
                    }
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                }

                if (isRawCapture && shouldApplyRawMinShutterLimit(currentState)) {
                    if (isManualSensorSupported) {
                        val (adjustedIso, adjustedShutter) = calculateRawMinShutterAdjustedExposure(
                            currentState,
                            currentState.iso,
                            currentState.shutterSpeed
                        )
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_SENSITIVITY, adjustedIso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, adjustedShutter)
                        PLog.d(
                            TAG,
                            "Capture RAW min shutter override: minShutter=${currentState.rawMinShutterSpeedNs}, ISO=$adjustedIso, shutter=$adjustedShutter"
                        )
                    } else {
                        PLog.w(TAG, "RAW min shutter requires MANUAL_SENSOR support")
                    }
                }

                // 强制将此请求的触发器设为 IDLE，防止携带预览中的触发状态
                setAePrecaptureTriggerIfSupported(
                    this,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
                )

                copyStillFocusSettingsFromPreview(this)

                applyMultiFrameCaptureConsistency(
                    builder = this,
                    state = currentState,
                    baseResult = baseExposureResult,
                    lockExposure = true,
                    isRawCapture = isRawCapture,
                    preferManualExposureLock = isRawCapture &&
                        (useHdrPlusBracketExposurePlan || shot.ultraHighResolutionAttempt != null),
                )
                if (isRawZslTopUp) {
                    val anchor = checkNotNull(baseExposureResult)
                    setZslDisabledIfSupported(this)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    set(CaptureRequest.CONTROL_AE_LOCK, false)
                    set(CaptureRequest.SENSOR_SENSITIVITY, checkNotNull(anchor.get(CaptureResult.SENSOR_SENSITIVITY)))
                    set(CaptureRequest.SENSOR_EXPOSURE_TIME, checkNotNull(anchor.get(CaptureResult.SENSOR_EXPOSURE_TIME)))
                    applyPreservedPostRawBoostIfSupported(this, anchor)
                    val aperture = anchor.readPhysicalAperture(apertureCameraId)
                    if (aperture != null && aperture in currentState.availableApertures) {
                        applyPhysicalApertureSettings(this, currentState.copy(requestedPhysicalAperture = aperture))
                    }
                    val focus = resolveValidFocusDistance(anchor, currentState)
                    if (focus != null && CaptureRequest.CONTROL_AF_MODE_OFF in availableAfModes) {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, focus)
                    }
                }

                PLog.d(
                    TAG,
                    "Capture request built and ready to send: " +
                        "template=${captureOptions.template}, " +
                        "intent=${get(CaptureRequest.CONTROL_CAPTURE_INTENT)}, " +
                        "aeMode=${get(CaptureRequest.CONTROL_AE_MODE)}, " +
                        "aeTrigger=${get(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER)}, " +
                        "aeLock=${get(CaptureRequest.CONTROL_AE_LOCK)}, " +
                        "flashMode=${get(CaptureRequest.FLASH_MODE)}, " +
                        "iso=${get(CaptureRequest.SENSOR_SENSITIVITY)}, " +
                        "shutter=${get(CaptureRequest.SENSOR_EXPOSURE_TIME)}"
                )
            }

            if (currentState.requiresMultiFrameCaptureSequence) {
                // Burst Mode
                val frameCount = currentState.activeMultiFrameCount
                val metering = if (isRawZslTopUp) baseExposureResult?.request?.rawMeteringRequest else null
                val baseRequest = buildRawMeteredRequest(
                    captureBuilder, MultiFrameCaptureRole.BASE, metering ?: currentRawMeteringRequest(),
                )
                val requests = if (!useHdrPlusBracketExposurePlan) {
                    List(shot.freshFrameCount) { baseRequest }
                } else {
                    val dynamicPlan = resolveDynamicBracketExposurePlan(
                        state = currentState,
                        baseResult = baseExposureResult,
                        baseRequest = baseRequest,
                    )
                    val requestedShortFrameCount = if (dynamicPlan.needsShortFrame) {
                        MultiFrameConfig.hdrPlusShortFrameCount(frameCount)
                    } else {
                        0
                    }
                    val requestedLongFrameCount = if (dynamicPlan.needsLongFrame) {
                        MultiFrameConfig.hdrPlusLongFrameCount(frameCount)
                    } else {
                        0
                    }
                    val shortRequest = if (requestedShortFrameCount > 0) {
                        buildMultiFrameShortCaptureRequest(
                            device = device,
                            reader = reader,
                            state = currentState,
                            baseResult = baseExposureResult,
                            baseRequest = baseRequest,
                            isRawCapture = isRawCapture,
                            targetExposureEv = dynamicPlan.shortTargetEv,
                        )
                    } else {
                        null
                    }
                    val longRequest = if (requestedLongFrameCount > 0) {
                        buildMultiFrameLongCaptureRequest(
                            device = device,
                            reader = reader,
                            state = currentState,
                            baseResult = baseExposureResult,
                            baseRequest = baseRequest,
                            isRawCapture = isRawCapture,
                            targetExposureEv = dynamicPlan.longTargetEv,
                        )
                    } else {
                        null
                    }
                    val totalTargetFrames = MultiFrameConfig.hdrPlusCaptureFrameCount(frameCount)
                    val scheduledShortFrameCount = if (shortRequest != null) requestedShortFrameCount else 0
                    val scheduledLongFrameCount = if (longRequest != null) requestedLongFrameCount else 0
                    val scheduledNormalFrameCount = (totalTargetFrames - scheduledShortFrameCount - scheduledLongFrameCount)
                        .coerceAtLeast(0)
                    // 仅在存在长曝光帧且至少有 2 帧普通帧时，末尾保留 1 帧 0EV 普通帧用于让传感器曝光管线平稳切回预览；
                    // 其余核心普通帧与超短帧紧凑连续排布在最前面，避免长曝光帧插在超短帧与基准帧之间造成几百毫秒位移错位。
                    val trailingSettlementNormalCount = if (scheduledLongFrameCount > 0 && scheduledNormalFrameCount >= 2) {
                        1
                    } else {
                        0
                    }
                    val coreNormalCount = (scheduledNormalFrameCount - trailingSettlementNormalCount).coerceAtLeast(0)
                    val preShortNormalCount = if (scheduledShortFrameCount > 0 && coreNormalCount > 0) {
                        if (coreNormalCount == 1) 1 else (coreNormalCount / 3).coerceIn(1, 3)
                    } else {
                        coreNormalCount
                    }
                    val postShortNormalCount = (coreNormalCount - preShortNormalCount).coerceAtLeast(0)
                    val radianceRequests = buildList(totalTargetFrames) {
                        repeat(preShortNormalCount) {
                            add(baseRequest)
                        }
                        shortRequest?.let(::add)
                        repeat(postShortNormalCount) {
                            add(baseRequest)
                        }
                        repeat(scheduledLongFrameCount) {
                            add(checkNotNull(longRequest))
                        }
                        repeat(trailingSettlementNormalCount) {
                            add(baseRequest)
                        }
                    }
                    PLog.i(
                        TAG,
                        "HDR+ dynamic burst plan: source=${dynamicPlan.source} " +
                            "reason=${dynamicPlan.reason} baseEv100=${dynamicPlan.baseEv100} " +
                            "clipped=${dynamicPlan.clippedFraction} shadow=${dynamicPlan.shadowFraction} " +
                            "p10=${dynamicPlan.p10Linear} p50=${dynamicPlan.p50Linear} p99=${dynamicPlan.p99Linear} " +
                            "normalFrames=$scheduledNormalFrameCount " +
                            "(preShort=$preShortNormalCount, postShort=$postShortNormalCount, " +
                            "trailing=$trailingSettlementNormalCount) " +
                            "shortFrames=$scheduledShortFrameCount " +
                            "longFrames=$scheduledLongFrameCount " +
                            "shortTargetEv=${dynamicPlan.shortTargetEv} " +
                            "longTargetEv=${dynamicPlan.longTargetEv} " +
                            "longNominalMaxShutterNs=" +
                            "${MultiFrameConfig.LONG_FRAME_MAX_EXPOSURE_TIME_NS} " +
                            "total=${radianceRequests.size}",
                    )
                    radianceRequests
                }
                if (useMultiFrameTorch) {
                    PLog.i(
                        TAG,
                        "Multi-frame torch denoise burst plan: frames=${requests.size} " +
                            "hdr=false aeMode=${baseRequest.get(CaptureRequest.CONTROL_AE_MODE)} " +
                            "aeLock=${baseRequest.get(CaptureRequest.CONTROL_AE_LOCK)} " +
                            "flashMode=${baseRequest.get(CaptureRequest.FLASH_MODE)}",
                    )
                } else if (currentState.isJpgMaxEnabled) {
                    PLog.i(
                        TAG,
                        "JPGmax denoise burst plan: zeroEvFrames=${requests.size} hdr=false",
                    )
                } else if (!useHdrPlusBracketExposurePlan) {
                    PLog.i(
                        TAG,
                        "RAWmax same-exposure burst plan: baseFrames=${requests.size} " +
                            "hdr=false shortFrames=0 longFrames=0",
                    )
                }

                submitPhotoCapture(shot, session, requests, baseExposureResult)
            } else {
                submitPhotoCapture(shot, session, listOf(buildRawMeteredRequest(captureBuilder)), baseExposureResult)
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to perform capture", e)
            activePhotoCapture?.takeIf { it.ultraHighResolutionAttempt != null }?.let { shot ->
                failPhotoCapture(shot, "Ultra HD capture request rejected", retryUltra = true)
                finishPhotoCaptureSequence(shot, successful = false)
                return
            }
            _state.value = _state.value.copy(isCapturing = false)
            burstGyroRecorder.stop()
            resetPreviewAfterCapture()
        }
    }

    private fun resetPreviewAfterCapture() {
        pendingContinuousBurstCapture?.let {
            failPhotoCapture(it, "continuous burst preparation cancelled")
        }
        pendingContinuousBurstCapture = null
        activePhotoCapture?.takeIf { !it.submitted }?.let { shot ->
            failPhotoCapture(shot, "capture preparation cancelled")
            activePhotoCapture = null
            _state.update { it.copy(isCapturing = false, hdrBracketCapturing = false, hdrBracketFrameCount = 0) }
        }
        val hadScreenFlash =
            isScreenFlashCaptureActive ||
            screenFlashPrecapture != null ||
            screenFlashCaptureState != null ||
            _state.value.isScreenFlashActive
        val needsPreviewRestore =
            previewModifiedForCapture ||
            stillFlashPrecapture != null ||
            stillFlashCaptureState != null ||
            stillFlashAfMode != null ||
            isCaptureFocusFrozen ||
            isMultiFrameTorchCaptureActive ||
            isContinuousBurstTorchActive ||
            hadScreenFlash ||
            activeMultiFrameTorchWarmupGeneration != 0L
        val afTriggerModeToCancel = stillFlashAfMode?.takeIf {
            supportsAfTrigger(it) && isCaptureRequestKeyAvailable(CaptureRequest.CONTROL_AF_TRIGGER.name)
        }
        val shouldCancelAePrecapture =
            previewModifiedForCapture ||
            stillFlashPrecapture != null ||
            stillFlashCaptureState != null ||
            isMultiFrameTorchCaptureActive ||
            isContinuousBurstTorchActive ||
            screenFlashUsedAePrecapture ||
            activeMultiFrameTorchWarmupGeneration != 0L

        // 重置拍照状态机
        clearPrecaptureTracking()
        clearScreenFlashTracking()
        clearMultiFrameTorchWarmupTracking()
        isMultiFrameTorchCaptureActive = false
        isContinuousBurstTorchActive = false
        isScreenFlashCaptureActive = false
        screenFlashCaptureState = null
        screenFlashUsedAePrecapture = false
        previewModifiedForCapture = false
        pendingCaptureDevice = null
        pendingCaptureReader = null
        pendingCaptureBaseExposureResult = null

        if (!needsPreviewRestore) {
            clearCaptureFocusState("capture sequence finished without preview override")
            clearScreenFlashUiState()
            return
        }

        // 关键修复：检查相机和会话是否仍然有效
        val device = cameraDevice
        val session = captureSession
        val builder = previewRequestBuilder

        if (device == null || session == null || builder == null) {
            PLog.v(TAG, "resetPreviewAfterCapture: camera not ready, skipping")
            clearCaptureFocusState("preview unavailable after capture")
            clearScreenFlashUiState()
            return
        }

        try {
            if (afTriggerModeToCancel != null || shouldCancelAePrecapture) {
                if (afTriggerModeToCancel != null) {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, afTriggerModeToCancel)
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                } else {
                    builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                }
                if (shouldCancelAePrecapture) {
                    setAePrecaptureTriggerIfSupported(
                        builder,
                        CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL,
                    )
                } else {
                    setAePrecaptureTriggerIfSupported(
                        builder,
                        CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
                    )
                }
                // The preview builder also targets the stabilization ImageReader. Keep this one-shot
                // AF/AE reset request on the normal preview callback so its YUV image has matching
                // CaptureResult metadata; otherwise the stabilizer must emit an identity-pose frame.
                session.capture(buildRawMeteredRequest(builder), previewCallback, cameraHandler)
            }

            clearCaptureFocusState("capture sequence finished")
            applyBaseCameraSettings(builder, isCapture = false)
            builder.set(CaptureRequest.CONTROL_AE_LOCK, false)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            setAePrecaptureTriggerIfSupported(
                builder,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
            )
            submitRegularPreviewRequest(session, builder)
            PLog.i(TAG, "Capture preview restored: cancelledAfMode=$afTriggerModeToCancel " +
                "cancelledAePrecapture=$shouldCancelAePrecapture " +
                "screenFlashCleared=$hadScreenFlash " +
                "previewAfMode=${builder.get(CaptureRequest.CONTROL_AF_MODE)}")
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to reset preview", e)
            clearCaptureFocusState("preview reset failure")
        } finally {
            clearScreenFlashUiState()
        }
    }

    private fun clearCaptureFocusState(reason: String) {
        val hadFocusState = isCaptureFocusFrozen
        stillFlashAfMode = null
        stillFlashFocusDistance = null
        stillFlashCaptureState = null
        isCaptureFocusFrozen = false
        if (hadFocusState) {
            PLog.i(TAG, "Capture focus state released: reason=$reason")
        }
    }


    /**
     * 构建 CaptureInfo
     *
     * 从 CaptureResult 和 CameraCharacteristics 提取拍摄信息
     */
    fun rebuildCaptureInfo(
        result: CaptureResult?,
        imageWidth: Int,
        imageHeight: Int,
        latitude: Double? = null,
        longitude: Double? = null,
        effectiveCharacteristics: CameraCharacteristics? = null,
        captureState: CameraState = _state.value,
        captureTime: Long = System.currentTimeMillis(),
        exposureCompensationStep: Float = captureState.getExposureCompensationStep(),
    ): CaptureInfo {
        val openCameraId = getCurrentOpenCameraId()
        val zoomRatio = captureState.zoomRatio

        var fixedAperture: Float? = null
        var characteristicsForMetadata: CameraCharacteristics? = null

        try {
            val characteristics = effectiveCharacteristics ?: getCameraCharacteristicsCached(openCameraId)
            characteristicsForMetadata = characteristics

            fixedAperture = characteristics
                .readMetadataOrNull(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
                ?.singleOrNull()
                ?.takeIf { it.isFinite() && it > 0f }

        } catch (e: Exception) {
            PLog.e(TAG, "Failed to get camera characteristics for EXIF", e)
        }

        // 从 CaptureResult 获取曝光信息
        val exposureTime = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: captureState.shutterSpeed
        val iso = result?.get(CaptureResult.SENSOR_SENSITIVITY) ?: captureState.iso
        val awbModeForExif = result?.get(CaptureResult.CONTROL_AWB_MODE) ?: captureState.awbMode
        val whiteBalance = if (awbModeForExif == CameraMetadata.CONTROL_AWB_MODE_AUTO) 0 else 1
        val flashState = result?.get(CaptureResult.FLASH_STATE) ?: captureState.flashMode

        val aperture = result?.readPhysicalAperture() ?: when {
            effectiveCharacteristics == null -> captureState.physicalAperture ?: fixedAperture
            captureState.isApertureAdjustable -> null
            else -> fixedAperture
        }
        val resolvedFocalLength = resolveCaptureFocalLength(
            characteristics = characteristicsForMetadata,
            result = result,
            zoomRatio = zoomRatio,
            captureState = captureState,
        )

        return CaptureInfo(
            exposureTime = exposureTime,
            iso = iso,
            aperture = aperture,
            focalLength = resolvedFocalLength.focalLength,
            focalLength35mm = resolvedFocalLength.focalLength35mm,
            exposureBias = captureState.exposureBias,
            exposureCompensation = captureState.run {
                exposureCompensation * exposureCompensationStep
            },
            whiteBalance = whiteBalance,
            flashState = flashState,
            // 传给下游的方向永远是 NORMAL (1)
            orientation = ExifInterface.ORIENTATION_NORMAL,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            captureTime = captureTime,
            latitude = latitude,
            longitude = longitude,
            colorSpace = when {
                captureState.isP3Supported && captureState.useP3ColorSpace -> ColorSpace.Named.DISPLAY_P3
                else -> ColorSpace.Named.SRGB
            }
        )
    }

    private data class ResolvedCaptureFocalLength(
        val focalLength: Float?,
        val focalLength35mm: Int?
    )

    private fun resolveCaptureFocalLength(
        characteristics: CameraCharacteristics?,
        result: CaptureResult?,
        zoomRatio: Float,
        captureState: CameraState = _state.value,
    ): ResolvedCaptureFocalLength {
        val selectedCamera = captureState.getCurrentCameraInfo()
        val captureResultFocalLength = result?.get(CaptureResult.LENS_FOCAL_LENGTH)
        val selectedCameraFocalLength = selectedCamera?.focalLength?.takeIf { it > 0f }
        val selectedCameraFocalLength35mm = selectedCamera?.focalLength35mmEquivalent?.takeIf { it > 0f }
        val characteristicsFocalLength = characteristics
            ?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()
            ?.takeIf { it > 0f }

        val requestedOpticalFocalLength = if (result == null) {
            Xiaomi17UltraOpticalZoom.requestedFocalLengthMm(selectedCamera, zoomRatio)?.toFloat()
        } else if (Xiaomi17UltraOpticalZoom.supports(selectedCamera)) {
            Xiaomi17UltraOpticalZoom.requestFocalLengthMm(result.request)
        } else null
        if (requestedOpticalFocalLength != null) {
            val shortEndEquivalent = Xiaomi17UltraOpticalZoom.MIN_FOCAL_LENGTH_MM.toFloat()
            val shortEndFocalLength = selectedCameraFocalLength ?: characteristicsFocalLength
            val reportedFocalLength = captureResultFocalLength?.takeIf { it.isFinite() && it > 0f }
            // The HAL can report the short-end focal length for every position of the optics.
            val movedFocalLength = reportedFocalLength?.takeIf { focalLength ->
                shortEndFocalLength?.let { abs(focalLength - it) > 0.01f } ?: (focalLength >= 21f)
            }
            val opticalFocalLength = Xiaomi17UltraOpticalZoom.resultFocalLengthMm(result)
                ?: movedFocalLength?.let { focalLength ->
                    shortEndFocalLength?.let { focalLength / it * shortEndEquivalent }
                }
                ?: requestedOpticalFocalLength
            return ResolvedCaptureFocalLength(
                focalLength = movedFocalLength
                    ?: (reportedFocalLength ?: shortEndFocalLength)?.times(opticalFocalLength / shortEndEquivalent),
                focalLength35mm = opticalFocalLength.roundToInt(),
            )
        }

        val baseFocalLength = selectedCameraFocalLength
            ?: captureResultFocalLength?.takeIf { it > 0f }
            ?: characteristicsFocalLength
        val baseFocalLength35mm = selectedCameraFocalLength35mm
            ?: characteristics?.let(::calculate35mmEquivalent)?.toFloat()

        return ResolvedCaptureFocalLength(
            focalLength = baseFocalLength?.times(zoomRatio),
            focalLength35mm = baseFocalLength35mm?.times(zoomRatio)?.roundToInt()
        )
    }

    private fun shouldUseP3ColorSpace(): Boolean {
        return _state.value.isP3Supported && _state.value.useP3ColorSpace
    }

    /**
     * 计算等效35mm焦距
     *
     * 基于传感器尺寸计算裁切系数
     */
    private fun calculate35mmEquivalent(characteristics: CameraCharacteristics): Int? {
        try {
            val focalLengths = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val sensorSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)

            if (focalLengths == null || focalLengths.isEmpty() || sensorSize == null) {
                return null
            }

            val focalLength = focalLengths[0]

            // 计算传感器对角线
            val sensorDiagonal = kotlin.math.sqrt(
                (sensorSize.width * sensorSize.width + sensorSize.height * sensorSize.height).toDouble()
            ).toFloat()

            // 35mm 全画幅对角线 (36mm x 24mm)
            val filmDiagonal = 43.2666f

            if (sensorDiagonal <= 0) return null

            return (focalLength * filmDiagonal / sensorDiagonal).roundToInt()
        } catch (e: Exception) {
            return null
        }
    }

// ==================== 生命周期 ====================

    /**
     * 关闭相机
     */
    fun closeCamera(
        preserveVideoRecording: Boolean = false,
        expectedSurfaceTexture: SurfaceTexture? = null
    ) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                closeCamera(preserveVideoRecording, expectedSurfaceTexture)
            }
            return
        }
        val expectedSurfaceIsCurrent = previewSurfaceTexture === expectedSurfaceTexture
        val expectedSurfaceIsPending = pendingCameraOpenRequest?.surfaceTexture === expectedSurfaceTexture
        if (
            expectedSurfaceTexture != null &&
            !expectedSurfaceIsCurrent &&
            !expectedSurfaceIsPending
        ) {
            PLog.d(
                TAG,
                "closeCamera skipped for stale SurfaceTexture: expected=" +
                        "${System.identityHashCode(expectedSurfaceTexture)}, current=" +
                        "${previewSurfaceTexture?.let { System.identityHashCode(it) }}"
            )
            return
        }
        closeCameraInternal(
            preserveVideoRecording = preserveVideoRecording,
            clearPendingOpen = true,
        )
    }

    private fun closeCameraInternal(
        preserveVideoRecording: Boolean,
        clearPendingOpen: Boolean,
    ) {
        if (clearPendingOpen) {
            pendingCameraOpenRequest = null
        }
        try {
            burstGyroRecorder.stop()
            pendingFrameMetadata.clear()
            cameraOpenGeneration++
            val lifecycleBeforeClose = cameraDeviceLifecycle
            val keepVideoRecording = preserveVideoRecording && _state.value.videoRecordingState.isRecording
            if (keepVideoRecording) {
                PLog.d(TAG, "Closing camera while keeping active video recording")
            }
            if (_state.value.videoRecordingState.isRecording && !keepVideoRecording) {
                stopVideoRecording()
            } else if (!keepVideoRecording && !_state.value.videoRecordingState.isProcessing) {
                videoRecorder.forceStop()
                stopVideoRecordingTicker()
                _state.value = _state.value.copy(videoRecordingState = VideoRecordingState())
            }
            val videoStateAfterStopRequest = _state.value.videoRecordingState
            if (videoStateAfterStopRequest.isProcessing) {
                PLog.d(TAG, "Closing camera while video recording is finalizing")
            }

            clearCameraSessionState("closeCamera")
            val deviceToClose = cameraDevice
            cameraDevice = null
            clearCameraCapabilityCache()

            _state.value = if (keepVideoRecording) {
                _state.value.copy(isPreviewActive = false)
            } else {
                _state.value.copy(
                    isPreviewActive = false,
                    videoRecordingState = if (videoStateAfterStopRequest.isProcessing) {
                        videoStateAfterStopRequest
                    } else {
                        VideoRecordingState()
                    }
                )
            }

            // 停止 Live Photo 录制，释放旧环境下的 EGL 资源
            livePhotoRecorder.stopRecording()

            when {
                deviceToClose != null -> {
                    closeCameraDeviceAndAwait(deviceToClose, "closeCamera")
                }
                lifecycleBeforeClose == CameraDeviceLifecycle.OPENING -> {
                    // CameraManager 没有取消打开的 API；等待其回调后立即关闭。
                    cameraDeviceLifecycle = CameraDeviceLifecycle.OPENING
                }
                lifecycleBeforeClose == CameraDeviceLifecycle.CLOSING -> {
                    cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSING
                }
                else -> {
                    cameraDeviceLifecycle = CameraDeviceLifecycle.CLOSED
                    openPendingCameraRequest()
                }
            }
            PLog.d(TAG, "Camera close requested: lifecycle=$cameraDeviceLifecycle")
        } catch (e: Exception) {
            PLog.e(TAG, "Error closing camera", e)
        }
    }

    private fun invalidateCaptureSession(session: CameraCaptureSession?, reason: String) {
        // A delayed close callback from the old session must not clear its replacement.
        if (session == null || captureSession !== session) return
        clearStabilizationInput()
        clearRawPreview()
        captureSession = null
        clearEnginePreviewSession()
        previewRequestBuilder = null
        previewRawMeteringRequest = null
        previewEyeMeteringRequest = null
        val wasBurstCapturing = _state.value.burstCapturing
        burstCapturing = false
        _state.update {
            it.copy(
                isPreviewActive = false,
                previewFirstFrameTimestampNs = null,
                eyeMeteringPoint = null,
                burstCapturing = false,
                isCapturing = if (wasBurstCapturing) false else it.isCapturing,
            )
        }
        if (wasBurstCapturing) {
            // Release burst preparation without submitting requests to the retired session.
            resetPreviewAfterCapture()
        }
        PLog.d(TAG, "Capture session invalidated: $reason")
    }

    private fun safeCloseCaptureSession(session: CameraCaptureSession?, reason: String) {
        invalidateCaptureSession(session, reason)
        try {
            session?.close()
        } catch (e: SecurityException) {
            PLog.w(TAG, "Ignoring SecurityException while closing capture session ($reason): ${e.message}")
        } catch (e: Exception) {
            PLog.e(TAG, "Error closing capture session ($reason)", e)
        }
    }

    private fun safeCloseImageReader(reader: ImageReader?) {
        reader?.let {
            if (openImagesCount.get() == 0) {
                it.close()
                PLog.d(TAG, "ImageReader closed immediately")
            } else {
                synchronized(pendingCloseReaders) {
                    pendingCloseReaders.add(it)
                }
                PLog.d(TAG, "ImageReader added to pending close list, open images: ${openImagesCount.get()}")
            }
        }
    }

    private fun checkAndClosePendingReaders() {
        synchronized(pendingCloseReaders) {
            val iterator = pendingCloseReaders.iterator()
            while (iterator.hasNext()) {
                val reader = iterator.next()
                try {
                    reader.close()
                    PLog.d(TAG, "Closed pending ImageReader")
                } catch (e: Exception) {
                    PLog.e(TAG, "Error closing pending ImageReader", e)
                }
                iterator.remove()
            }
        }
    }

    private fun processAndTriggerCapture(
        image: SafeImage,
        result: TotalCaptureResult?,
        shot: PhotoCaptureContext,
        fromRawZsl: Boolean = false,
    ) {
        try {
            // Reject malformed HAL buffers while this capture still owns its failure/cleanup path.
            image.validateBufferLayout()
            val width = image.width
            val height = image.height
            val ultraAttempt = shot.ultraHighResolutionAttempt
            if (ultraAttempt != null) {
                require(width == ultraAttempt.profile.captureSize.width && height == ultraAttempt.profile.captureSize.height &&
                    image.sourceFormat == ultraAttempt.profile.rawFormat
                ) { "Unexpected Ultra HD RAW: ${width}x$height, format=${image.sourceFormat}" }
                if (image.sourceFormat == ImageFormat.RAW10) {
                    val blackLevel = result?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                        ?.maxOrNull()?.takeIf { it.isFinite() && it in 0f..1023f }?.roundToInt()
                        ?: shot.characteristics?.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
                            ?.getOffsetForIndex(0, 0)?.takeIf { it in 0..1023 } ?: 0
                    image.requireUltraHighResolutionRawReadout(blackLevel)
                }
                PLog.i(TAG, "Ultra HD RAW accepted: camera=${ultraAttempt.cameraId}, ${width}x$height, ${ultraAttempt.variant}")
            }
            val reportedPhysicalCameraId = result
                ?.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            var effectivePhysicalCameraId = if (ultraAttempt == null) {
                shot.physicalCameraId ?: reportedPhysicalCameraId
            } else null
            var effectiveCharacteristics = effectivePhysicalCameraId
                ?.let { cameraId ->
                    getCameraCharacteristicsOrNull(cameraId, "captured RAW physical camera")
                }
                ?: shot.characteristics
            var effectiveResult: CaptureResult? = effectivePhysicalCameraId
                ?.let { physicalId -> result?.physicalCameraResults?.get(physicalId) }
                ?: result

            // For RAW images, ensure characteristics match image dimensions to avoid DngCreator crash.
            // This is especially important for logical multi-camera devices where the RAW might come from a physical sub-camera.
            if (ultraAttempt == null && image.format == ImageFormat.RAW_SENSOR && result != null) {
                val checkMatch = { chars: CameraCharacteristics? ->
                    val pixelArray = chars?.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                    val preCorrectionArray = chars?.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
                    val matchesPixelArray = pixelArray != null &&
                            pixelArray.width == width &&
                            pixelArray.height == height
                    val matchesPreCorrectionArray = preCorrectionArray != null &&
                            preCorrectionArray.width() == width &&
                            preCorrectionArray.height() == height
                    matchesPixelArray || matchesPreCorrectionArray
                }

                if (!checkMatch(effectiveCharacteristics)) {
                    PLog.d(TAG, "RAW dimensions $width x $height mismatch logical characteristics. Searching physical cameras...")
                    for ((physicalId, physicalResult) in result.physicalCameraResults) {
                        try {
                            val physicalChars = getCameraCharacteristicsCached(physicalId)
                            if (checkMatch(physicalChars)) {
                                PLog.i(TAG, "Found matching physical camera $physicalId for RAW image")
                                effectiveCharacteristics = physicalChars
                                effectiveResult = physicalResult
                                effectivePhysicalCameraId = physicalId
                                break
                            }
                        } catch (e: Exception) {
                            PLog.w(TAG, "Failed to check physical camera $physicalId", e)
                        }
                    }
                }
            }

            // 构建 CaptureInfo
            val captureInfo = rebuildCaptureInfo(
                result = effectiveResult ?: result,
                imageWidth = width,
                imageHeight = height,
                latitude = shot.state.latitude,
                longitude = shot.state.longitude,
                effectiveCharacteristics = effectiveCharacteristics,
                captureState = shot.state,
                captureTime = shot.captureTime,
                exposureCompensationStep = shot.exposureCompensationStep,
            ).copy(
                opticalCameraId = effectivePhysicalCameraId ?: shot.opticalCameraId,
                isUltraHighResolutionRaw = ultraAttempt != null,
                ultraHighResolutionCfaMode = ultraAttempt?.profile?.cfaMode,
            )
            val frameResult = effectiveResult ?: result
            val sensorTimestampNs = frameResult?.get(CaptureResult.SENSOR_TIMESTAMP) ?: image.timestamp
            val exposureTimeNs = frameResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            val sensitivityIso = frameResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            val frozenMetadata = pendingFrameMetadata.remove(image.timestamp)
            val sensitivityLimits = sensorSensitivityLimits(effectiveCharacteristics)
            val frameMetadata = if (image.format == ImageFormat.RAW_SENSOR && frameResult != null) {
                CapturedFrameMetadata(
                    sensorTimestampNs = sensorTimestampNs,
                    frameNumber = frozenMetadata?.frameNumber ?: result?.frameNumber ?: -1L,
                    exposureTimeNs = exposureTimeNs,
                    sensitivityIso = sensitivityIso,
                    minimumSensitivityIso = sensitivityLimits.minimumIso
                        .takeIf { it > 0 }
                        ?: frozenMetadata?.minimumSensitivityIso
                        ?: 0,
                    maximumAnalogSensitivityIso = sensitivityLimits.maximumAnalogIso
                        .takeIf { it > 0 }
                        ?: frozenMetadata?.maximumAnalogSensitivityIso
                        ?: 0,
                    exposureProduct = RawExposureMath.productOrNull(
                        exposureTimeNs,
                        sensitivityIso,
                    ) ?: frozenMetadata?.exposureProduct ?: 0.0,
                    desiredExposureProduct = RawExposureMath.requestedProductOrNull(
                        request = frameResult.request,
                        fallback = frozenMetadata?.desiredExposureProduct,
                    ),
                    focusDistanceDiopters = frameResult
                        .get(CaptureResult.LENS_FOCUS_DISTANCE)
                        ?: Float.NaN,
                    lensState = frameResult.get(CaptureResult.LENS_STATE),
                    rollingShutterSkewNs = frameResult.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),
                    gyroWindow = if (fromRawZsl) null else frozenMetadata?.gyroWindow
                        ?: burstGyroRecorder.exposureWindow(sensorTimestampNs, exposureTimeNs),
                    // Resolve noise from the same result as this RAW's ISO/CFA. The early
                    // snapshot belongs to the logical result, while dimension matching above
                    // may select a different physical sensor. If its profile is absent, let
                    // the noise resolver use its declared fallback, not another sensor's model.
                    channelNoiseProfile = captureChannelNoiseProfile(frameResult),
                    multiFrameCaptureRole = if (fromRawZsl && shot.expectedFrames > 1) MultiFrameCaptureRole.BASE
                        else frozenMetadata?.multiFrameCaptureRole ?: (frameResult.request.operationTag as? MultiFrameCaptureRole),
                    dynamicBlackLevelByCfaPosition = frameResult
                        .get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                        ?.takeIf { it.size >= 4 }
                        ?.copyOf(4)
                        ?: frozenMetadata?.dynamicBlackLevelByCfaPosition?.copyOf(),
                    fromRawZsl = fromRawZsl,
                )
            } else {
                null
            }
            if (shot.inspectRawIspCcm && frameResult != null) {
                val role = frameMetadata?.multiFrameCaptureRole ?: (frameResult.request.operationTag as? MultiFrameCaptureRole)
                if (role == null || role == MultiFrameCaptureRole.BASE) {
                    try {
                        logRawIspCcmComparison(
                            shot, frameResult, effectiveCharacteristics?.associatedMetadataCameraId(), reportedPhysicalCameraId,
                        )
                    } catch (error: RuntimeException) {
                        PLog.w(TAG, "Unable to compare RAW and preview CCM for capture ${shot.id}", error)
                    }
                }
            }

            if (shot.continuousBurst) {
                val callback = onImageCaptured
                if (callback != null) {
                    callback(image, captureInfo, effectiveCharacteristics, frameResult, frameMetadata)
                } else {
                    image.close()
                }
            } else {
                shot.frames.put(
                    image.timestamp,
                    CapturedPhotoFrame(image, captureInfo, effectiveCharacteristics, frameResult, frameMetadata),
                )?.image?.close()
            }
            deliverPhotoCaptureIfReady(shot)
        } catch (e: Exception) {
            PLog.e(TAG, "Error processing joined capture data", e)
            image.close()
            failPhotoCapture(shot, "failed to construct captured frame: ${e.message}", retryUltra = true)
        }
    }

    /**
     * 释放资源
     */
    fun release() {
        val handler = cameraHandler
        if (handler != null) {
            val latch = java.util.concurrent.CountDownLatch(1)
            releaseCloseLatch = latch
            handler.post {
                closeCamera()
                if (cameraDeviceLifecycle == CameraDeviceLifecycle.CLOSED) {
                    latch.countDown()
                }
            }
            try {
                latch.await(2000, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                PLog.e(TAG, "Interrupted while waiting for camera close during release", e)
            } finally {
                releaseCloseLatch = null
            }
        } else {
            closeCamera()
        }
        burstGyroRecorder.release()
        videoRecorder.release()
        stopBackgroundThread()
        cameraDiscovery.clearCache()
    }

    /**
     * 设置是否启用 Live Photo
     */
    fun setUseLivePhoto(enabled: Boolean) {
        _state.value = _state.value.copy(useLivePhoto = enabled)
        if (_state.value.isLivePhotoEnabled) {
            livePhotoRecorder.startRecording()
        } else {
            livePhotoRecorder.stopRecording()
        }
    }

    fun setUseP010(enabled: Boolean) {
        _state.value = _state.value.copy(useP010 = enabled)
    }

    fun setUseP3ColorSpace(enabled: Boolean) {
        _state.value = _state.value.copy(useP3ColorSpace = enabled)
    }

    fun setLocation(latitude: Double?, longitude: Double?) {
        PLog.d(TAG, "setLocation: $latitude, $longitude")
        _state.value = _state.value.copy(latitude = latitude, longitude = longitude)
    }

    /**
     * 启动连拍
     */
    fun startBurstCapture(photoCaptureOptions: PhotoCaptureOptions, onAccepted: (() -> Unit)? = null) {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post { startBurstCapture(photoCaptureOptions, onAccepted) }
            return
        }
        if (isAutoPreviewStarting()) return
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        val reader = imageReader ?: return
        if (_state.value.ultraHighResolutionEnabled || ultraHighResolutionAttempt != null) return
        val isStartingNewBurst = !_state.value.burstCapturing
        if (isStartingNewBurst && (_state.value.isCapturing || photoCaptures.values.any { it.continuousBurst })) return
        if (!isStartingNewBurst && onAccepted != null) return
        if (isStartingNewBurst) clearRawZslFrames()
        val shot = pendingContinuousBurstCapture ?: reservePhotoCapture(
            _state.value.copy(burstCapturing = true, isCapturing = true),
            reader,
            photoCaptureOptions,
            continuousBurst = true,
        )
        pendingContinuousBurstCapture = null
        if (shot == null) {
            if (!isStartingNewBurst) {
                burstCapturing = false
                _state.update { it.copy(burstCapturing = false, isCapturing = false) }
                resetPreviewAfterCapture()
            }
            return
        }
        if (isStartingNewBurst) {
            PLog.d(TAG, "Start Burst Capture: options=${shot.photoCaptureOptions}")
            _state.update { it.copy(burstCapturing = true, isCapturing = true) }
            burstCapturing = true
            try {
                onAccepted?.invoke()
            } catch (e: Exception) {
                failPhotoCapture(shot, "continuous burst acceptance callback failed")
                burstCapturing = false
                _state.update { it.copy(burstCapturing = false, isCapturing = false) }
                resetPreviewAfterCapture()
                PLog.e(TAG, "Continuous burst acceptance callback failed", e)
                return
            }
        }
        if (isStartingNewBurst && shouldUseScreenFlash(_state.value)) {
            pendingContinuousBurstCapture = shot
            PLog.d(TAG, "Starting continuous burst screen flash preparation")
            runScreenFlashSequence(_state.value) {
                if (!_state.value.burstCapturing) return@runScreenFlashSequence
                startBurstCapture(shot.photoCaptureOptions)
            }
            return
        }
        if (isStartingNewBurst && shouldUseContinuousBurstTorch(_state.value)) {
            pendingContinuousBurstCapture = shot
            PLog.d(TAG, "Starting continuous burst torch warm-up")
            runMultiFrameTorchWarmupSequence {
                if (!_state.value.burstCapturing) return@runMultiFrameTorchWarmupSequence
                isContinuousBurstTorchActive = true
                startBurstCapture(shot.photoCaptureOptions)
            }
            return
        }

        try {
            val isRawCapture = isRawCaptureReader(imageReader)
            val captureOptions = shot.photoCaptureOptions
            val captureBuilder = device.createCaptureRequest(captureOptions.template.camera2Value).apply {
                imageReader?.surface?.let { addTarget(it) }
                if (!isRawCapture && shouldMirrorStillCaptureToPreview()) {
                    previewSurface?.let { addTarget(it) }
                } else if (isRawCapture) {
                    PLog.d(TAG, "RAW burst capture uses RAW target only to avoid unstable RAW+preview still requests")
                }

                applyBaseCameraSettings(this, isCapture = true, isRawCapture = isRawCapture)
                captureOptions.intent.camera2Value?.let { set(CaptureRequest.CONTROL_CAPTURE_INTENT, it) }

                if (isContinuousBurstTorchActive) {
                    if (usesCameraAutoExposure(_state.value)) {
                        set(
                            CaptureRequest.CONTROL_AE_MODE,
                            resolveSupportedAeMode(CaptureRequest.CONTROL_AE_MODE_ON)
                        )
                        val aeLockAvailable = getActiveOpenCameraCharacteristics()
                            ?.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
                        if (aeLockAvailable) {
                            set(CaptureRequest.CONTROL_AE_LOCK, true)
                        }
                    }
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                }

                setAePrecaptureTriggerIfSupported(
                    this,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
                )

                builder.get(CaptureRequest.CONTROL_AF_MODE)?.let { set(CaptureRequest.CONTROL_AF_MODE, it) }
                builder.get(CaptureRequest.LENS_FOCUS_DISTANCE)?.let { set(CaptureRequest.LENS_FOCUS_DISTANCE, it) }
                builder.get(CaptureRequest.CONTROL_AF_REGIONS)?.let { set(CaptureRequest.CONTROL_AF_REGIONS, it) }
                builder.get(CaptureRequest.CONTROL_AE_REGIONS)?.let { set(CaptureRequest.CONTROL_AE_REGIONS, it) }
            }

            val request = buildRawMeteredRequest(captureBuilder)
            val requests = mutableListOf<CaptureRequest>()
            for (i in 0 until BURST_CAPTURE_BATCH_SIZE) {
                requests.add(request)
            }
            submitPhotoCapture(shot, session, requests)
        } catch (e: Exception) {
            failPhotoCapture(shot, "continuous burst submission failed")
            PLog.e(TAG, "Failed to start hardware burst capture", e)
            burstCapturing = false
            _state.value = _state.value.copy(burstCapturing = false, isCapturing = false)
            resetPreviewAfterCapture()
        }
    }

    private fun shouldMirrorStillCaptureToPreview(): Boolean {
        val isLivePhotoCapture = _state.value.isLivePhotoEnabled || _state.value.isCapturingLivePhoto
        if (isLivePhotoCapture) {
            PLog.i(
                TAG,
                "Skipping preview target on still capture to avoid Live Photo flash frame and preview flicker"
            )
            return false
        }
        return true
    }

    private fun checkBurstCaptureContinue(photoCaptureOptions: PhotoCaptureOptions) {
        if (!state.value.burstCapturing) return
        if (CAPTURE_READER_MAX_IMAGES - openImagesCount.get() - reservedImageCount() < BURST_CAPTURE_BATCH_SIZE) {
            burstCapturing = false
            _state.update { it.copy(burstCapturing = false, isCapturing = false) }
            resetPreviewAfterCapture()
            return
        }
        startBurstCapture(photoCaptureOptions)
    }

    /**
     * 停止连拍
     */
    fun stopBurstCapture() {
        val handler = cameraHandler
        if (handler != null && Looper.myLooper() != handler.looper) {
            handler.post {
                stopBurstCapture()
            }
            return
        }
        if (!_state.value.burstCapturing) return
        PLog.d(TAG, "Stop Burst Capture")
        val session = captureSession
        // Disable continuation before aborting; completion callbacks must not queue another batch.
        burstCapturing = false
        _state.update { it.copy(burstCapturing = false, isCapturing = false) }
        try {
            session?.abortCaptures()
        } catch (e: CameraAccessException) {
            PLog.w(TAG, "Camera inaccessible during burst stop", e)
            invalidateCaptureSession(session, "camera inaccessible during burst stop")
        } catch (e: IllegalStateException) {
            // The framework can close the session before its onClosed callback reaches us.
            PLog.w(TAG, "Capture session closed during burst stop", e)
            invalidateCaptureSession(session, "session closed during burst stop")
        } finally {
            resetPreviewAfterCapture()
        }
    }
}
