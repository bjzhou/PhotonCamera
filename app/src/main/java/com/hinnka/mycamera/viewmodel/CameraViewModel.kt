package com.hinnka.mycamera.viewmodel

import com.hinnka.mycamera.mgc.PhotonLookContract
import android.app.Application
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureResult
import android.net.Uri
import android.util.Size
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hinnka.mycamera.camera.*
import com.hinnka.mycamera.data.ContentRepository
import com.hinnka.mycamera.data.CaptureButtonStyle
import com.hinnka.mycamera.data.CaptureSoundRepository
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.DevelopAnimationStyle
import com.hinnka.mycamera.frame.FrameRenderer
import com.hinnka.mycamera.data.PresetPackageManager
import com.hinnka.mycamera.data.RawTuningConfiguration
import com.hinnka.mycamera.data.RawTuningProfileInfo
import com.hinnka.mycamera.data.RawTuningProfileManager
import com.hinnka.mycamera.data.RawTuningSettings
import com.hinnka.mycamera.processor.PhotonSensorSizeGroup
import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.data.VolumeKeyAction
import com.hinnka.mycamera.data.builtInPresetRevision
import com.hinnka.mycamera.data.isBuiltInRecord
import com.hinnka.mycamera.data.resolveCameraPresets
import com.hinnka.mycamera.frame.FrameEditorDraft
import com.hinnka.mycamera.frame.FrameInfo
import com.hinnka.mycamera.frame.FramePreviewFactory
import com.hinnka.mycamera.frame.FramePreviewSelection
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.gallery.MediaMetadata
import com.hinnka.mycamera.gallery.PhotoColorRecipeEdits
import com.hinnka.mycamera.gallery.PhotoSavePath
import com.hinnka.mycamera.lut.BaselineColorCorrectionTarget
import com.hinnka.mycamera.lut.BakedLutExporter
import com.hinnka.mycamera.lut.LutConfig
import com.hinnka.mycamera.lut.LutConverter
import com.hinnka.mycamera.lut.RawAdaptivePreviewSettings
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.sortLutsByUserOrder
import com.hinnka.mycamera.lut.LutInfo
import com.hinnka.mycamera.lut.creator.LutGenerator
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.model.RecipeParam
import com.hinnka.mycamera.model.SafeImage
import com.hinnka.mycamera.model.toEffectParams
import com.hinnka.mycamera.model.withoutIndependentEffects
import com.hinnka.mycamera.ml.DepthModel
import com.hinnka.mycamera.ml.DepthModelManager
import com.hinnka.mycamera.ml.SharedDepthEstimator
import com.hinnka.mycamera.phantom.PhantomWidgetProvider
import com.hinnka.mycamera.preview.EyeFocusPreviewFrame
import com.hinnka.mycamera.preview.PreviewEyeFocusProcessor
import com.hinnka.mycamera.processor.CaptureProcessingQueue
import com.hinnka.mycamera.processor.RawBurstFrameRole
import com.hinnka.mycamera.processor.RawmaxExposurePlanner
import com.hinnka.mycamera.processor.RawStackFrame
import com.hinnka.mycamera.raw.ColorSpace
import com.hinnka.mycamera.raw.DcpProfileParser
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawEnginePreviewAdjustments
import com.hinnka.mycamera.raw.RawEnginePreviewPlan
import com.hinnka.mycamera.raw.RawEnginePreviewResolver
import com.hinnka.mycamera.raw.RawEnginePreviewSettings
import com.hinnka.mycamera.raw.RawEnginePreviewSource
import com.hinnka.mycamera.raw.RawGoogleLtmDehazeOptions
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.HncsRenderIntent
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import com.hinnka.mycamera.raw.MonochromeToneStyle
import com.hinnka.mycamera.raw.RawColorCalibrationMode
import com.hinnka.mycamera.raw.RawOutputUpscaleMode
import com.hinnka.mycamera.raw.HncsProfileManager
import com.hinnka.mycamera.color.TransferCurve
import com.hinnka.mycamera.model.EffectParams
import com.hinnka.mycamera.raw.RawProcessingPreferences
import com.hinnka.mycamera.raw.RawSceneExposureMath
import com.hinnka.mycamera.raw.RawProfile
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawCaptureExposureCompensationMetadata
import com.hinnka.mycamera.raw.RawCaptureMeteringModeMetadata
import com.hinnka.mycamera.raw.RawDemosaicProcessor
import com.hinnka.mycamera.raw.RawDemosaicAlgorithm
import com.hinnka.mycamera.raw.RawDigitalZoomResampling
import com.hinnka.mycamera.raw.RawProcessingMode
import com.hinnka.mycamera.raw.DcpManager
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.RawProfileToneMapMode
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawNoiseProfileInfo
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import com.hinnka.mycamera.raw.SpectralFilmProfile
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.SpectralFilmTuning
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocumentStorage
import com.hinnka.mycamera.screencapture.PhantomPipCrop
import com.hinnka.mycamera.stabilization.ExternalLensStabilizationConfig
import com.hinnka.mycamera.ui.camera.CameraGLSurfaceView
import com.hinnka.mycamera.ui.camera.ZoomDisplayMode
import com.hinnka.mycamera.utils.*
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VideoAudioInputManager
import com.hinnka.mycamera.video.VideoAudioInputOption
import com.hinnka.mycamera.video.VideoAspectRatio
import com.hinnka.mycamera.video.VideoBitratePreset
import com.hinnka.mycamera.video.VideoFpsPreset
import com.hinnka.mycamera.video.VideoPipelineDebugStats
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.video.VideoLogLutMode
import com.hinnka.mycamera.video.VideoRecordingPath
import com.hinnka.mycamera.video.VideoResolutionPreset
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot

const val MULTIPLE_EXPOSURE_MIN_OPACITY = 0.1f
const val MULTIPLE_EXPOSURE_MAX_OPACITY = 1.0f

data class MultipleExposureFrame(
    val index: Int,
    val file: File,
    val opacity: Float = MULTIPLE_EXPOSURE_MAX_OPACITY
)

private data class PendingRawStackFrame(
    val frame: RawStackFrame,
    val captureInfo: CaptureInfo,
    val characteristics: CameraCharacteristics?,
    val captureResult: CaptureResult?,
)

private data class CaptureSettingsSnapshot(
    @Volatile var state: CameraState,
    val preferences: UserPreferences,
    val lutId: String,
    val frameId: String?,
    val recipe: ColorRecipeParams,
    val photoColorRecipeEdits: String?,
    val cameraId: String,
    val sensorSizeGroup: PhotonSensorSizeGroup?,
    val sensorOrientation: Int,
    val lensFacing: Int,
    val deviceRotation: Int,
    val blackBorderCrop: RawBlackBorderCrop,
    val multipleExposure: Boolean,
    val computationalDepthModel: Deferred<String>?,
    val photoId: String = UUID.randomUUID().toString(),
    val galleryRegistration: CompletableDeferred<Unit> = CompletableDeferred(),
    // Exposure matching needs the unfiltered source; UI placeholders need the displayed look.
    @Volatile var originalThumbnail: Bitmap? = null,
    @Volatile var displayThumbnail: Bitmap? = null,
    var livePhotoVideo: CompletableDeferred<Pair<File, Long>?>? = null,
    var captureId: Long = 0L,
    @Volatile var captureCompleted: Boolean = false,
    @Volatile var processingFinished: Boolean = false,
    @Volatile var savedPhotoId: String? = null,
) {
    val computationalAperture = state.virtualAperture.takeIf { state.isVirtualApertureEnabled }

    val rawTuningSettings = preferences.rawTuningConfiguration.settingsForLens(cameraId, sensorSizeGroup)
    val rawTuningImaging by lazy { preferences.rawTuningConfiguration.imagingForLens(cameraId, sensorSizeGroup) }

    fun photoOrientationOffset(captureInfo: CaptureInfo): Int {
        val manualOffset = preferences.cameraOrientationOffsets[cameraId] ?: 0
        val opticallyInverted = preferences.externalLensStabilizationConfig
            .isInvertedFor(captureInfo.opticalCameraId)
        return (manualOffset + if (opticallyInverted) 180 else 0) % 360
    }
}

/** The shutter preview remains visible until the matching final thumbnail has loaded. */
data class CapturedThumbnail(
    val captureId: Long,
    val photoId: String,
    val bitmap: Bitmap?,
    val savedPhotoId: String?,
    val processingFinished: Boolean,
    val finalThumbnailLoaded: Boolean = false,
)

data class MultipleExposureSessionState(
    val enabled: Boolean = false,
    val sessionId: String? = null,
    val targetCount: Int = 2,
    val capturedCount: Int = 0,
    val frames: List<MultipleExposureFrame> = emptyList(),
    val nextFrameOpacity: Float = MULTIPLE_EXPOSURE_MAX_OPACITY,
    val isProcessing: Boolean = false,
    val previewBitmap: Bitmap? = null
) {
    val isSessionActive: Boolean
        get() = sessionId != null

    val canFinish: Boolean
        get() = capturedCount >= 2 && !isProcessing

    val hasCustomOpacity: Boolean
        get() = abs(nextFrameOpacity - MULTIPLE_EXPOSURE_MAX_OPACITY) > 0.005f ||
            frames.any { abs(it.opacity - MULTIPLE_EXPOSURE_MAX_OPACITY) > 0.005f }

    val previewOverlayAlpha: Float
        get() {
            val capturedWeight = frames.sumOf {
                it.opacity.coerceIn(MULTIPLE_EXPOSURE_MIN_OPACITY, MULTIPLE_EXPOSURE_MAX_OPACITY).toDouble()
            }
            if (capturedWeight <= 0.0) return 0f
            val nextWeight = nextFrameOpacity
                .coerceIn(MULTIPLE_EXPOSURE_MIN_OPACITY, MULTIPLE_EXPOSURE_MAX_OPACITY)
                .toDouble()
            return (capturedWeight / (capturedWeight + nextWeight)).toFloat().coerceIn(0.05f, 0.95f)
        }
}

private fun resolvePreviewBaselineTarget(prefs: UserPreferences, rawCaptureEnabled: Boolean): BaselineColorCorrectionTarget? {
    return BaselineColorCorrectionTarget.RAW.takeIf {
        rawCaptureEnabled && !prefs.phantomMode
    }
}

private fun UserPreferences.resolveRawAdaptivePreviewSettings(
    cameraId: String,
    sensorSizeGroup: PhotonSensorSizeGroup?,
    monochromeMode: Boolean = false,
): RawAdaptivePreviewSettings {
    val mode = if (monochromeMode) {
        RawAdaptiveExposureMode.OFF
    } else {
        rawAdaptiveExposureModeForLens(cameraId, sensorSizeGroup)
    }
    val autoExposure = if (monochromeMode) true else rawAutoExposureEnabled
    return RawAdaptivePreviewSettings(
        mode = mode,
        autoExposureEnabled = autoExposure,
        maxHdrRatio = mlAeMaxHdrRatio,
        meteringTuning = rawTuningConfiguration.imagingForLens(cameraId, sensorSizeGroup).profile.exposureMetering,
        dehazeOptions = if (mode.usesGoogleLtm) googleLtmDehazeOptions else RawGoogleLtmDehazeOptions.DEFAULT,
    )
}

private fun CameraState.canSwitchShootingMode(): Boolean =
    !videoRecordingState.isRecording && !videoRecordingState.isProcessing &&
        !isCapturing && !isCapturingLivePhoto && countdownValue == 0

private data class RawSpectralFilmSettings(
    val stock: String?,
    val print: String?,
    val tuning: SpectralFilmTuning
)

private fun resolveEffectiveRawAutoExposure(
    userPrefs: UserPreferences? = null,
    adaptiveExposureMode: RawAdaptiveExposureMode = RawAdaptiveExposureMode.DEFAULT,
    monochromeMode: Boolean = false,
): Boolean = if (monochromeMode) {
    true
} else {
    adaptiveExposureMode == RawAdaptiveExposureMode.OFF &&
        (userPrefs?.rawAutoExposureEnabled ?: true)
}

private fun rawProcessingMetadataProperties(
    userPrefs: UserPreferences?,
    includeDemosaicAlgorithm: Boolean = false,
): Map<String, String> {
    val base = RawCaptureMeteringModeMetadata.write(
        RawDigitalZoomResampling.captureProperties(userPrefs?.rawDigitalZoomResamplingEnabled == true),
        userPrefs?.meteringMode ?: MeteringMode.SYSTEM_DEFAULT,
    )
    return if (includeDemosaicAlgorithm) {
        RawDemosaicAlgorithm.writeCaptureProperty(
            base,
            userPrefs?.rawDemosaicAlgorithm ?: RawDemosaicAlgorithm.DEFAULT,
        )
    } else {
        base
    }
}

private fun resolveCaptureSharpening(
    isRawCapture: Boolean,
    tuning: RawTuningSettings,
    isUltraHighResolution: Boolean = false,
): Float = when {
    !isRawCapture -> 0f
    isUltraHighResolution -> tuning.ultraHighResolutionSharpening
    else -> tuning.rawMaxSharpening
}.let(RawSharpeningDefaults::normalize)

internal data class CaptureDenoiseStrengths(
    val editableLuma: Float,
    val editableChroma: Float,
    val bakedLuma: Float?,
    val bakedChroma: Float?,
)

/**
 * Both single-frame and multi-frame RAW apply their configured denoise strengths at develop time
 * and remain editable in the gallery without baking denoise into the DNG.
 */
internal fun resolveCaptureDenoiseStrengths(
    isRawCapture: Boolean,
    isMergedCapture: Boolean,
    tuning: RawTuningSettings,
    isUltraHighResolution: Boolean = false,
): CaptureDenoiseStrengths {
    if (!isRawCapture) return CaptureDenoiseStrengths(0f, 0f, null, null)
    val configuredLuma = if (isUltraHighResolution) {
        tuning.ultraHighResolutionNoiseReduction
    } else {
        tuning.rawMaxNoiseReduction
    }
    val configuredChroma = if (isUltraHighResolution) {
        tuning.ultraHighResolutionChromaNoiseReduction
    } else {
        tuning.rawMaxChromaNoiseReduction
    }
    return CaptureDenoiseStrengths(
        editableLuma = RawDenoiseDefaults.normalize(configuredLuma),
        editableChroma = RawDenoiseDefaults.normalize(configuredChroma),
        bakedLuma = null,
        bakedChroma = null,
    )
}

private data class PresetMatchSnapshot(
    val lutId: String?,
    val colorRecipe: ColorRecipeParams,
    val effects: EffectParams,
    val isProfessionalMode: Boolean,
    val frameId: String?,
    val ultraHdrGainMapEnabled: Boolean,
    val rawAdaptiveExposureMode: RawAdaptiveExposureMode,
    val rawAutoExposureEnabled: Boolean,
    val rawMeteringMode: MeteringMode,
    val rawDcpId: String?,
    val rawDcpIdsByLens: Map<String, String?>,
    val rawCalibrationDcpId: String?,
    val rawCalibrationDcpIdsByLens: Map<String, String?>,
    val rawHncsProfileId: String?,
    val rawHncsRenderIntent: HncsRenderIntent,
    val rawHncsFilmCurveMode: HncsFilmCurveMode,
    val rawRenderingEngine: RawRenderingEngine,
    val rawMaxSharpening: Float,
    val rawMaxNoiseReduction: Float,
    val rawMaxChromaNoiseReduction: Float,
    val rawExposureCompensation: Float,
    val rawHighlightsAdjustment: Float,
    val rawShadowsAdjustment: Float,
    val rawBlackPointCorrection: Float,
    val rawWhitePointCorrection: Float,
    val rawFilmToneMap: Boolean,
    val rawLumixPhotoStyle: LumixPhotoStyle,
    val rawCanonPictureStyle: CanonPictureStyle,
    val rawCanonExposureCompensationEv: Float,
    val rawLumixColorMatchingEnabled: Boolean,
    val rawHncsColorMatchingEnabled: Boolean,
    val rawCanonUseR5ColorMatrix: Boolean,
    val rawLeicaUseM9ColorMatrix: Boolean,
    val rawOppoMasterVignetteEnabled: Boolean,
    /** 仅含 AgX / Filmic 曲线参数，见 [RawToneMappingParameters.engineToneCurve]。 */
    val rawEngineToneCurve: RawToneMappingParameters,
    val rawSpectralFilmStock: String?,
    val rawSpectralFilmPrint: String?,
    val rawFotufilmDocument: FotufilmDocument?,
    val rawBaselineLutId: String?
) {
    fun matches(preset: com.hinnka.mycamera.model.CameraPreset): Boolean {
        val colorRecipeMatches = colorRecipe.withoutIndependentEffects()
            .isSameAs(preset.colorRecipe.withoutIndependentEffects())
        val presetLutId = CameraPreset.normalizeLutId(preset.lutId)
//        PLog.d("PresetMatchSnapshot", "colorRecipe=$colorRecipe ${preset.colorRecipe} colorRecipe match: $colorRecipeMatches")
        val sharedSettingsMatch = lutId == presetLutId &&
            colorRecipeMatches &&
            effects == preset.effects &&
            frameId == preset.frameId &&
            ultraHdrGainMapEnabled == preset.ultraHdrGainMapEnabled
        if (!sharedSettingsMatch) return false

        if (!isProfessionalMode) return true

        val presetAdaptiveExposureMode = preset.resolvedRawAdaptiveExposureMode()
        val rawAutoExposureMatches = rawAdaptiveExposureMode != RawAdaptiveExposureMode.OFF ||
            rawAutoExposureEnabled == preset.rawAutoExposureEnabled

        return rawAdaptiveExposureMode == presetAdaptiveExposureMode &&
            rawAutoExposureMatches &&
            rawMeteringMode == preset.resolvedRawMeteringMode() &&
            rawDcpId == preset.rawDcpId &&
            rawDcpIdsByLens == preset.rawDcpIdsByLens &&
            rawCalibrationDcpId == preset.rawCalibrationDcpId &&
            rawCalibrationDcpIdsByLens == preset.rawCalibrationDcpIdsByLens &&
            rawHncsFilmCurveMode == HncsFilmCurveMode.fromPersistedValue(
                preset.rawHncsFilmCurveMode
            ) &&
            rawRenderingEngine == RawRenderingEngine.fromPersistedName(preset.rawRenderingEngine) &&
            rawMaxSharpening == preset.rawMaxSharpening &&
            rawMaxNoiseReduction == preset.rawMaxNoiseReduction &&
            rawMaxChromaNoiseReduction == preset.rawMaxChromaNoiseReduction &&
            rawExposureCompensation == preset.rawExposureCompensation &&
            rawHighlightsAdjustment == preset.rawHighlightsAdjustment &&
            rawShadowsAdjustment == preset.rawShadowsAdjustment &&
            rawBlackPointCorrection == preset.rawBlackPointCorrection &&
            rawWhitePointCorrection == preset.rawWhitePointCorrection &&
            rawLumixPhotoStyle == LumixPhotoStyle.fromPersistedValue(preset.rawLumixPhotoStyle) &&
            rawCanonPictureStyle == CanonPictureStyle.fromPersistedValue(preset.rawCanonPictureStyle) &&
            rawCanonExposureCompensationEv == preset.rawCanonExposureCompensationEv &&
            rawLumixColorMatchingEnabled == preset.rawLumixColorMatchingEnabled &&
            rawHncsColorMatchingEnabled == preset.rawHncsColorMatchingEnabled &&
            rawCanonUseR5ColorMatrix == preset.rawCanonUseR5ColorMatrix &&
            rawLeicaUseM9ColorMatrix == preset.rawLeicaUseM9ColorMatrix &&
            rawOppoMasterVignetteEnabled == preset.rawOppoMasterVignetteEnabled &&
            rawFilmToneMap == preset.rawFilmToneMap &&
            rawEngineToneCurve == preset.rawEngineToneCurve() &&
            rawSpectralFilmStock == preset.rawSpectralFilmStock &&
            rawSpectralFilmPrint == preset.rawSpectralFilmPrint &&
            rawFotufilmDocument == FotufilmDocumentStorage.decode(preset.rawFotufilmDocument, "preset ${preset.id}") &&
            rawBaselineLutId == preset.rawBaselineLutId
    }

    fun mismatchSummary(preset: com.hinnka.mycamera.model.CameraPreset): String {
        val presetLutId = CameraPreset.normalizeLutId(preset.lutId)
        val presetRawRenderingEngine = RawRenderingEngine.fromPersistedName(preset.rawRenderingEngine)
        val differences = buildList {
            if (lutId != presetLutId) add("lutId current=$lutId preset=$presetLutId")
            if (
                !colorRecipe.withoutIndependentEffects()
                    .isSameAs(preset.colorRecipe.withoutIndependentEffects())
            ) {
                add("colorRecipe differs")
            }
            if (effects != preset.effects) add("effects current=$effects preset=${preset.effects}")
            if (frameId != preset.frameId) add("frameId current=$frameId preset=${preset.frameId}")
            if (ultraHdrGainMapEnabled != preset.ultraHdrGainMapEnabled) {
                add("ultraHdrGainMapEnabled current=$ultraHdrGainMapEnabled preset=${preset.ultraHdrGainMapEnabled}")
            }
            if (isProfessionalMode) {
                val presetAdaptiveExposureMode = preset.resolvedRawAdaptiveExposureMode()
                if (rawAdaptiveExposureMode != presetAdaptiveExposureMode) {
                    add(
                        "rawAdaptiveExposureMode current=$rawAdaptiveExposureMode " +
                            "preset=$presetAdaptiveExposureMode"
                    )
                }
                if (rawAdaptiveExposureMode == RawAdaptiveExposureMode.OFF &&
                    rawAutoExposureEnabled != preset.rawAutoExposureEnabled
                ) {
                    add(
                        "rawAutoExposureEnabled current=$rawAutoExposureEnabled " +
                            "preset=${preset.rawAutoExposureEnabled}"
                    )
                }
                val presetMeteringMode = preset.resolvedRawMeteringMode()
                if (rawMeteringMode != presetMeteringMode) {
                    add("rawMeteringMode current=$rawMeteringMode preset=$presetMeteringMode")
                }
                if (rawDcpId != preset.rawDcpId) add("rawDcpId current=$rawDcpId preset=${preset.rawDcpId}")
                if (rawDcpIdsByLens != preset.rawDcpIdsByLens) {
                    add("rawDcpIdsByLens current=$rawDcpIdsByLens preset=${preset.rawDcpIdsByLens}")
                }
                if (rawCalibrationDcpId != preset.rawCalibrationDcpId) {
                    add("rawCalibrationDcpId current=$rawCalibrationDcpId preset=${preset.rawCalibrationDcpId}")
                }
                if (rawCalibrationDcpIdsByLens != preset.rawCalibrationDcpIdsByLens) {
                    add("rawCalibrationDcpIdsByLens current=$rawCalibrationDcpIdsByLens preset=${preset.rawCalibrationDcpIdsByLens}")
                }
                val presetHncsFilmCurveMode = HncsFilmCurveMode.fromPersistedValue(
                    preset.rawHncsFilmCurveMode
                )
                if (rawHncsFilmCurveMode != presetHncsFilmCurveMode) {
                    add(
                        "rawHncsFilmCurveMode current=$rawHncsFilmCurveMode " +
                            "preset=$presetHncsFilmCurveMode"
                    )
                }
                if (rawRenderingEngine != presetRawRenderingEngine) {
                    add("rawRenderingEngine current=$rawRenderingEngine preset=$presetRawRenderingEngine")
                }
                if (rawMaxSharpening != preset.rawMaxSharpening) {
                    add("rawMaxSharpening current=$rawMaxSharpening preset=${preset.rawMaxSharpening}")
                }
                if (rawMaxNoiseReduction != preset.rawMaxNoiseReduction) {
                    add(
                        "rawMaxNoiseReduction current=$rawMaxNoiseReduction " +
                            "preset=${preset.rawMaxNoiseReduction}"
                    )
                }
                if (rawMaxChromaNoiseReduction != preset.rawMaxChromaNoiseReduction) {
                    add(
                        "rawMaxChromaNoiseReduction current=$rawMaxChromaNoiseReduction " +
                            "preset=${preset.rawMaxChromaNoiseReduction}"
                    )
                }
                if (rawExposureCompensation != preset.rawExposureCompensation) {
                    add(
                        "rawExposureCompensation current=$rawExposureCompensation " +
                            "preset=${preset.rawExposureCompensation}"
                    )
                }
                if (rawHighlightsAdjustment != preset.rawHighlightsAdjustment) {
                    add(
                        "rawHighlightsAdjustment current=$rawHighlightsAdjustment " +
                            "preset=${preset.rawHighlightsAdjustment}"
                    )
                }
                if (rawShadowsAdjustment != preset.rawShadowsAdjustment) {
                    add(
                        "rawShadowsAdjustment current=$rawShadowsAdjustment " +
                            "preset=${preset.rawShadowsAdjustment}"
                    )
                }
                if (rawBlackPointCorrection != preset.rawBlackPointCorrection) {
                    add(
                        "rawBlackPointCorrection current=$rawBlackPointCorrection " +
                            "preset=${preset.rawBlackPointCorrection}"
                    )
                }
                if (rawWhitePointCorrection != preset.rawWhitePointCorrection) {
                    add(
                        "rawWhitePointCorrection current=$rawWhitePointCorrection " +
                            "preset=${preset.rawWhitePointCorrection}"
                    )
                }
                if (rawLumixPhotoStyle != LumixPhotoStyle.fromPersistedValue(preset.rawLumixPhotoStyle)) {
                    add("rawLumixPhotoStyle current=$rawLumixPhotoStyle preset=${preset.rawLumixPhotoStyle}")
                }
                if (rawCanonPictureStyle != CanonPictureStyle.fromPersistedValue(preset.rawCanonPictureStyle)) {
                    add("rawCanonPictureStyle current=$rawCanonPictureStyle preset=${preset.rawCanonPictureStyle}")
                }
                if (rawCanonExposureCompensationEv != preset.rawCanonExposureCompensationEv) {
                    add("rawCanonExposureCompensationEv current=$rawCanonExposureCompensationEv preset=${preset.rawCanonExposureCompensationEv}")
                }
                if (rawLumixColorMatchingEnabled != preset.rawLumixColorMatchingEnabled ||
                    rawHncsColorMatchingEnabled != preset.rawHncsColorMatchingEnabled
                ) {
                    add(
                        "rawColorMatching current=$rawLumixColorMatchingEnabled/$rawHncsColorMatchingEnabled " +
                            "preset=${preset.rawLumixColorMatchingEnabled}/${preset.rawHncsColorMatchingEnabled}"
                    )
                }
                if (rawCanonUseR5ColorMatrix != preset.rawCanonUseR5ColorMatrix) {
                    add(
                        "rawCanonUseR5ColorMatrix current=$rawCanonUseR5ColorMatrix " +
                            "preset=${preset.rawCanonUseR5ColorMatrix}"
                    )
                }
                if (rawLeicaUseM9ColorMatrix != preset.rawLeicaUseM9ColorMatrix) {
                    add(
                        "rawLeicaUseM9ColorMatrix current=$rawLeicaUseM9ColorMatrix " +
                            "preset=${preset.rawLeicaUseM9ColorMatrix}"
                    )
                }
                if (rawOppoMasterVignetteEnabled != preset.rawOppoMasterVignetteEnabled) {
                    add(
                        "rawOppoMasterVignetteEnabled current=$rawOppoMasterVignetteEnabled " +
                            "preset=${preset.rawOppoMasterVignetteEnabled}"
                    )
                }
                if (rawFilmToneMap != preset.rawFilmToneMap) {
                    add(
                        "rawFilmToneMap current=$rawFilmToneMap " +
                            "preset=${preset.rawFilmToneMap}"
                    )
                }
                if (rawEngineToneCurve != preset.rawEngineToneCurve()) {
                    add("rawEngineToneCurve current=$rawEngineToneCurve preset=${preset.rawEngineToneCurve()}")
                }
                if (rawSpectralFilmStock != preset.rawSpectralFilmStock) {
                    add("rawSpectralFilmStock current=$rawSpectralFilmStock preset=${preset.rawSpectralFilmStock}")
                }
                if (rawSpectralFilmPrint != preset.rawSpectralFilmPrint) {
                    add("rawSpectralFilmPrint current=$rawSpectralFilmPrint preset=${preset.rawSpectralFilmPrint}")
                }
                val presetFotufilmDocument =
                    FotufilmDocumentStorage.decode(preset.rawFotufilmDocument, "preset ${preset.id}")
                if (rawFotufilmDocument != presetFotufilmDocument) {
                    add("rawFotufilmDocument current=$rawFotufilmDocument preset=$presetFotufilmDocument")
                }
                if (rawBaselineLutId != preset.rawBaselineLutId) {
                    add("rawBaselineLutId current=$rawBaselineLutId preset=${preset.rawBaselineLutId}")
                }
            }
        }
        return differences.joinToString("; ").ifEmpty { "unknown" }
    }
}

private data class ActivePresetMatchState(
    val prefs: UserPreferences,
    val presets: List<com.hinnka.mycamera.model.CameraPreset>,
    val isProfessionalMode: Boolean,
    val currentCameraId: String?,
    val sensorSizeGroup: PhotonSensorSizeGroup?,
    val lutId: String,
    val recipe: ColorRecipeParams,
    val effects: EffectParams
)

private data class SettingValue<T>(val value: T)

internal fun resolveMultiFrameOutputScale(
    useJpgMax: Boolean,
    useRawMax: Boolean,
    rawMaxOutputScale: Float,
    jpgMultiFrameDenoiseOutputScale: Float = MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
): Float? = when {
    useRawMax -> MultiFrameConfig.normalizeOutputScale(
        outputScale = rawMaxOutputScale,
        fallback = MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
    )
    useJpgMax -> MultiFrameConfig.normalizeOutputScale(jpgMultiFrameDenoiseOutputScale)
    else -> null
}

internal fun resolveLutIdForCaptureMode(
    photoLutId: String?,
    videoLutId: String?,
    separateVideoLutEnabled: Boolean,
    captureMode: CaptureMode,
    defaultLutId: String?,
): String? {
    val persistedLutId = if (captureMode == CaptureMode.VIDEO && separateVideoLutEnabled) {
        videoLutId ?: photoLutId
    } else {
        photoLutId
    }
    return persistedLutId ?: defaultLutId
}

private data class CameraFeatureUpdate(
    val captureMode: SettingValue<CaptureMode>? = null,
    val ultraHighResolution: Boolean? = null,
    val monochromeMode: SettingValue<Boolean>? = null,
    val preset: SettingValue<CameraPreset?>? = null,
    val aspectRatio: SettingValue<AspectRatio>? = null,
    val useRaw: SettingValue<Boolean>? = null,
    val useJpgMax: SettingValue<Boolean>? = null,
    val useRawMax: SettingValue<Boolean>? = null,
    val ultraHdrGainMapEnabled: SettingValue<Boolean>? = null,
    val frameId: SettingValue<String?>? = null,
    val rawAdaptiveExposureModeOverride: SettingValue<RawAdaptiveExposureMode?>? = null,
    val rawAutoExposureEnabled: SettingValue<Boolean>? = null,
    val meteringMode: SettingValue<MeteringMode>? = null,
    val rawDcpId: SettingValue<String?>? = null,
    val rawDcpIdsByLens: SettingValue<Map<String, String?>>? = null,
    val rawCalibrationDcpId: SettingValue<String?>? = null,
    val rawCalibrationDcpIdsByLens: SettingValue<Map<String, String?>>? = null,
    val rawHncsProfileId: SettingValue<String?>? = null,
    val rawHncsRenderIntent: SettingValue<HncsRenderIntent>? = null,
    val rawHncsFilmCurveMode: SettingValue<HncsFilmCurveMode>? = null,
    val rawRenderingEngine: SettingValue<RawRenderingEngine>? = null,
    val rawMaxSharpening: SettingValue<Float>? = null,
    val rawMaxNoiseReduction: SettingValue<Float>? = null,
    val rawMaxChromaNoiseReduction: SettingValue<Float>? = null,
    val rawExposureCompensation: SettingValue<Float>? = null,
    val rawHighlightsAdjustment: SettingValue<Float>? = null,
    val rawShadowsAdjustment: SettingValue<Float>? = null,
    val rawBlackPointCorrection: SettingValue<Float>? = null,
    val rawWhitePointCorrection: SettingValue<Float>? = null,
    val rawProfileToneMapMode: SettingValue<RawProfileToneMapMode>? = null,
    val rawFilmToneMap: SettingValue<Boolean>? = null,
    val rawLumixPhotoStyle: SettingValue<LumixPhotoStyle>? = null,
    val rawCanonPictureStyle: SettingValue<CanonPictureStyle>? = null,
    val rawCanonExposureCompensationEv: SettingValue<Float>? = null,
    val rawLumixColorMatchingEnabled: SettingValue<Boolean>? = null,
    val rawHncsColorMatchingEnabled: SettingValue<Boolean>? = null,
    val rawCanonUseR5ColorMatrix: SettingValue<Boolean>? = null,
    val rawLeicaUseM9ColorMatrix: SettingValue<Boolean>? = null,
    val rawOppoMasterVignetteEnabled: SettingValue<Boolean>? = null,
    /** 仅消费 AgX / Filmic 曲线参数。 */
    val rawEngineToneCurve: SettingValue<RawToneMappingParameters>? = null,
    val rawSpectralFilmStock: SettingValue<String?>? = null,
    val rawSpectralFilmTuning: SpectralFilmSelection? = null,
    val rawSpectralFilmPrint: SettingValue<String?>? = null,
    val rawFotufilmDocument: SettingValue<FotufilmDocument?>? = null,
    val droMode: SettingValue<String>? = null,
    val rawBaselineLutId: SettingValue<String?>? = null,
    val useMultipleExposure: SettingValue<Boolean>? = null,
)

internal data class CameraLookSelection(
    val lutId: String,
    val presetRecipe: ColorRecipeParams? = null,
) {
    companion object {
        val None = CameraLookSelection("none")
    }
}

data class CameraLutLook(
    val id: String,
    val config: LutConfig?,
    val recipe: ColorRecipeParams,
    val fromPreset: Boolean = false,
) {
    companion object {
        val None = CameraLutLook("none", null, ColorRecipeParams.DEFAULT)
    }
}

private fun CameraLutLook.photoColorRecipeEdits(): String? =
    if (id == "none" && (fromPreset || !recipe.isSameAs(ColorRecipeParams.DEFAULT))) {
        PhotoColorRecipeEdits(base = recipe).toJson()
    } else {
        null
    }

/**
 * 相机 ViewModel
 * 使用 Camera2Controller 支持隐藏摄像头
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "CameraViewModel"
        private const val HDR_BRACKET_FRAME_COUNT = 3
        private const val HDR_BRACKET_ZERO_INDEX = 0
        private const val HDR_BRACKET_LOW_INDEX = 2
        private const val FIRST_PREVIEW_PREWARM_GRACE_MS = 1_000L
        private const val MIN_PREWARM_MEMORY_CLASS_MB = 384
        private const val DEFAULT_PORTRAIT_APERTURE = 2f
        private const val EYE_FOCUS_MOVE_THRESHOLD = 0.035f
        private const val EYE_FOCUS_MAX_AF_TRIGGER_FPS = 15L
        private const val EYE_FOCUS_MIN_TRIGGER_INTERVAL_MS =
            (1_000L + EYE_FOCUS_MAX_AF_TRIGGER_FPS - 1L) / EYE_FOCUS_MAX_AF_TRIGGER_FPS
        private const val EYE_FOCUS_REFRESH_INTERVAL_MS = 1_800L
        private const val EYE_FOCUS_RETRY_INTERVAL_MS = 1_200L
    }

    private data class HdrBracketFrame(
        val image: SafeImage,
        val captureResult: CaptureResult?,
        val originalIndex: Int,
        val timestamp: Long
    )

    private data class HdrBracketFrameOrder(
        val images: List<SafeImage>,
        val captureResults: List<CaptureResult?>
    )

    private val cameraController = Camera2Controller(application)

    // 内容仓库（单例，与 GalleryViewModel 共享）
    private val contentRepository = ContentRepository.getInstance(application)
    private val presetPackageManager = PresetPackageManager(application, contentRepository)

    private val userPreferencesRepository = contentRepository.userPreferencesRepository
    private val previewEyeFocusProcessor = PreviewEyeFocusProcessor(application)

    // 计费管理器
    private val billingManager = com.hinnka.mycamera.billing.BillingManagerImpl(application)
    val isPurchased = billingManager.isPurchased

    // 快门音效播放器
    private val shutterSoundPlayer = ShutterSoundPlayer(application)
    private val captureSoundRepository = CaptureSoundRepository(application, userPreferencesRepository)
    private val _captureSoundImporting = MutableStateFlow(false)
    val captureSoundImporting = _captureSoundImporting.asStateFlow()
    private val _captureSoundErrors = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val captureSoundErrors = _captureSoundErrors.asSharedFlow()

    // 震动辅助类
    private val vibrationHelper = VibrationHelper(application)
    private val videoAudioInputManager = VideoAudioInputManager(application)

    private val locationManager = LocationManager(application)
    private var locationTrackingForeground = false

    val state: StateFlow<CameraState> = cameraController.state
    val videoPipelineDebugStats: StateFlow<VideoPipelineDebugStats?> = cameraController.videoPipelineDebugStats
    val photoCaptureCapabilities = cameraController.photoCaptureCapabilities
    val livePhotoRecorder get() = cameraController.livePhotoRecorder
    val realtimeStabilizationCoordinator get() = cameraController.realtimeStabilizationCoordinator
    val previewYuvChannel get() = cameraController.previewYuvChannel
    val sharedEisRgbFrames get() = cameraController.sharedEisRgbFrames
    val isAlgorithmicStabilizationSupported: Boolean
        get() = cameraController.realtimeStabilizationCoordinator.isGyroscopeAvailable

    // 照片保存完成事件
    private val _imageSavedEvent = MutableSharedFlow<String?>()
    val imageSavedEvent: SharedFlow<String?> = _imageSavedEvent.asSharedFlow()
    private val _ultraHighResolutionFailureEvent = MutableSharedFlow<Boolean>()
    val ultraHighResolutionFailureEvent: SharedFlow<Boolean> = _ultraHighResolutionFailureEvent.asSharedFlow()

    private val _customSessionModeFallbackEvent = MutableSharedFlow<CustomSessionModeFallback>(extraBufferCapacity = 1)
    val customSessionModeFallbackEvent: SharedFlow<CustomSessionModeFallback> =
        _customSessionModeFallbackEvent.asSharedFlow()

    // Shutter completion is independent of image delivery and the render/save queue.
    private val _captureCompletedEvent = MutableSharedFlow<MediaMetadata>()
    val captureCompletedEvent = _captureCompletedEvent.asSharedFlow()

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized = _isInitialized.asStateFlow()

    private val _canStartShutterAnimation = MutableStateFlow(false)
    val canStartShutterAnimation = _canStartShutterAnimation.asStateFlow()

    // 预览和拍摄使用同一个已加载快照，直到新 LUT 和配方都已就绪。
    private val _currentLutLook = MutableStateFlow(CameraLutLook.None)
    val currentLutLook = _currentLutLook.asStateFlow()

    var currentBaselineLutConfig: LutConfig? by mutableStateOf(null)
        private set

    private val _currentEnginePreviewSettings = MutableStateFlow<RawEnginePreviewSettings?>(null)
    val currentEnginePreviewSettings = _currentEnginePreviewSettings.asStateFlow()
    private var yuvEnginePreviewPlan: RawEnginePreviewPlan? = null

    private val _lutLookSelection = MutableStateFlow(CameraLookSelection("standard"))
    internal val lutLookSelection = _lutLookSelection.asStateFlow()

    val allPresets: StateFlow<List<CameraPreset>> = userPreferencesRepository.userPreferences
        .map(UserPreferences::resolveCameraPresets)
        .stateIn(viewModelScope, SharingStarted.Eagerly, CameraPreset.BUILT_IN_PRESETS)

    private val activePresetMatchState: StateFlow<ActivePresetMatchState?> = combine(
        combine(
            userPreferencesRepository.userPreferences,
            allPresets,
            isInitialized
        ) { prefs, presets, initialized ->
            if (initialized) prefs to presets else null
        },
        state.map {
            Triple(
                it.isProfessionalMode,
                it.currentCameraId,
                it.getCurrentCameraInfo()?.sensorSizeGroup,
            )
        }.distinctUntilChanged(),
        currentLutLook
    ) { inputs, modeAndLens, look ->
        inputs?.let { (prefs, presets) ->
            ActivePresetMatchState(
                prefs = prefs,
                presets = presets,
                isProfessionalMode = modeAndLens.first,
                currentCameraId = modeAndLens.second,
                sensorSizeGroup = modeAndLens.third,
                lutId = look.id,
                recipe = look.recipe,
                effects = look.recipe.toEffectParams()
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val presetApplyInProgress = MutableStateFlow(false)

    /**
     * 当前生效参数完全匹配的预设 ID；任意参数不匹配时立即返回 null（非选中状态）。
     * 当存在多个参数完全相同的预设时，优先保留最近一次应用的 [UserPreferences.activePresetId]。
     */
    val matchedPresetId: StateFlow<String?> = combine(
        activePresetMatchState,
        presetApplyInProgress
    ) { matchState, applyingPreset ->
        val state = matchState ?: return@combine null
        val available = state.presets.filter { it.isAvailableInMode(state.isProfessionalMode) }
        if (applyingPreset) {
            return@combine state.prefs.activePresetId?.takeIf { id -> available.any { it.id == id } }
        }
        val snapshot = state.toPresetMatchSnapshot()
        val preferred = state.prefs.activePresetId?.let { id -> available.firstOrNull { it.id == id } }
        if (preferred != null && snapshot.matches(preferred)) {
            preferred.id
        } else {
            available.firstOrNull { snapshot.matches(it) }?.id
        }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var draftPreset: com.hinnka.mycamera.model.CameraPreset? = null

    private val cameraLookMutex = Mutex()
    private val presetMutationMutex = Mutex()
    private var presetApplyGeneration = 0L
    private var lutLoadJob: Job? = null
    private var shootingModeSwitchJob: Job? = null

    fun prepareCurrentSettingsPresetDraft(name: String): com.hinnka.mycamera.model.CameraPreset {
        return createPresetFromCurrentSettings(
            id = UUID.randomUUID().toString(),
            name = name,
            isBuiltIn = false
        ).also {
            draftPreset = it
        }
    }

    private fun createPresetFromCurrentSettings(
        id: String,
        name: String,
        isBuiltIn: Boolean
    ): com.hinnka.mycamera.model.CameraPreset {
        val look = currentLutLook.value
        val currentState = state.value
        val currentPrefs = userPreferencesRepository.current
        return com.hinnka.mycamera.model.CameraPreset(
            id = id,
            name = name,
            lutId = CameraPreset.normalizeLutId(look.id),
            colorRecipe = look.recipe.withoutIndependentEffects(),
            effects = look.recipe.toEffectParams(),
            frameId = currentFrameId,
            ultraHdrGainMapEnabled = currentPrefs.ultraHdrGainMapEnabled,
            rawAdaptiveExposureMode = currentPrefs.rawAdaptiveExposureModeForLens(
                currentState.currentCameraId,
                currentState.getCurrentCameraInfo()?.sensorSizeGroup,
            ).persistedValue,
            rawAutoExposureEnabled = currentPrefs.rawAutoExposureEnabled,
            rawMeteringMode = currentPrefs.meteringMode.name,
            rawDcpId = currentPrefs.rawDcpId,
            rawDcpIdsByLens = userPreferences.value.rawDcpIdsByLens,
            rawCalibrationDcpId = userPreferencesRepository.current.rawCalibrationDcpId,
            rawCalibrationDcpIdsByLens = userPreferences.value.rawCalibrationDcpIdsByLens,
            rawHncsProfileId = userPreferencesRepository.current.rawHncsProfileId,
            rawHncsRenderIntent = userPreferencesRepository.current.rawHncsRenderIntent.assetValue,
            rawHncsFilmCurveMode = userPreferencesRepository.current.rawHncsFilmCurveMode.persistedValue,
            rawRenderingEngine = userPreferencesRepository.current.rawRenderingEngine.name,
            rawMaxSharpening = userPreferences.value.rawMaxSharpening,
            rawMaxNoiseReduction = userPreferences.value.rawMaxNoiseReduction,
            rawMaxChromaNoiseReduction = userPreferences.value.rawMaxChromaNoiseReduction,
            rawExposureCompensation = userPreferences.value.rawExposureCompensation,
            rawHighlightsAdjustment = userPreferences.value.rawHighlightsAdjustment,
            rawShadowsAdjustment = userPreferences.value.rawShadowsAdjustment,
            rawBlackPointCorrection = userPreferences.value.rawBlackPointCorrection,
            rawWhitePointCorrection = userPreferences.value.rawWhitePointCorrection,
            rawFilmToneMap = userPreferencesRepository.current.rawToneMappingParameters.useFilmToneMap,
            rawLumixPhotoStyle = userPreferencesRepository.current.rawToneMappingParameters.lumixPhotoStyle.assetName,
            rawCanonPictureStyle = userPreferencesRepository.current.rawToneMappingParameters.canonPictureStyle.persistedValue,
            rawCanonExposureCompensationEv = userPreferencesRepository.current.rawToneMappingParameters.canonExposureCompensationEv,
            rawLumixColorMatchingEnabled = userPreferencesRepository.current.rawToneMappingParameters.lumixColorMatchingEnabled,
            rawHncsColorMatchingEnabled = userPreferencesRepository.current.rawToneMappingParameters.hncsColorMatchingEnabled,
            rawCanonUseR5ColorMatrix = userPreferencesRepository.current.rawToneMappingParameters.canonUseR5ColorMatrix,
            rawLeicaUseM9ColorMatrix = userPreferencesRepository.current.rawToneMappingParameters.leicaUseM9ColorMatrix,
            rawOppoMasterVignetteEnabled = userPreferencesRepository.current.rawToneMappingParameters.oppoMasterVignetteEnabled,
            rawAgxBlackRelativeExposure = userPreferencesRepository.current.rawToneMappingParameters.agxBlackRelativeExposure,
            rawAgxWhiteRelativeExposure = userPreferencesRepository.current.rawToneMappingParameters.agxWhiteRelativeExposure,
            rawAgxToe = userPreferencesRepository.current.rawToneMappingParameters.agxToe,
            rawAgxShoulder = userPreferencesRepository.current.rawToneMappingParameters.agxShoulder,
            rawFilmicBlackRelativeExposure = userPreferencesRepository.current.rawToneMappingParameters.filmicBlackRelativeExposure,
            rawFilmicWhiteRelativeExposure = userPreferencesRepository.current.rawToneMappingParameters.filmicWhiteRelativeExposure,
            rawSpectralFilmStock = userPreferencesRepository.current.rawSpectralFilmStock,
            rawSpectralFilmPrint = userPreferencesRepository.current.rawSpectralFilmPrint,
            rawFotufilmDocument = FotufilmDocumentStorage.encode(rawFotufilmDocument.value),
            rawBaselineLutId = userPreferencesRepository.current.rawBaselineLutId,
            isBuiltIn = isBuiltIn
        )
    }

    fun applyPreset(preset: com.hinnka.mycamera.model.CameraPreset?) {
        val applyGeneration = ++presetApplyGeneration
        presetApplyInProgress.value = true
        viewModelScope.launch {
            try {
                cameraLookMutex.withLock {
                    if (presetApplyGeneration != applyGeneration) {
                        return@withLock
                    }
                    val currentState = state.value
                    val includeProfessionalSettings = currentState.isProfessionalMode
                    if (preset != null && !preset.isAvailableInMode(includeProfessionalSettings)) return@withLock
                    PLog.d(
                        TAG,
                        "Applying preset id=${preset?.id}, captureMode=${currentState.captureMode}, " +
                            "professional=$includeProfessionalSettings, frameId=${preset?.frameId}"
                    )
                    applyCameraFeatureUpdate(
                        preset.toCameraFeatureUpdate(
                            includeProfessionalSettings = includeProfessionalSettings
                        )
                    )
                }
            } finally {
                if (presetApplyGeneration == applyGeneration) {
                    presetApplyInProgress.value = false
                }
            }
        }
    }

    private fun com.hinnka.mycamera.model.CameraPreset?.toCameraFeatureUpdate(
        includeProfessionalSettings: Boolean
    ): CameraFeatureUpdate {
        val sharedUpdate = CameraFeatureUpdate(
            preset = SettingValue(this),
            frameId = SettingValue(this?.frameId),
            ultraHdrGainMapEnabled = SettingValue(this?.ultraHdrGainMapEnabled ?: false),
        )
        if (!includeProfessionalSettings) return sharedUpdate

        return sharedUpdate.copy(
            rawAdaptiveExposureModeOverride = SettingValue(this?.resolvedRawAdaptiveExposureMode()),
            rawAutoExposureEnabled = SettingValue(this?.rawAutoExposureEnabled ?: true),
            meteringMode = SettingValue(this?.resolvedRawMeteringMode() ?: MeteringMode.SYSTEM_DEFAULT),
            rawDcpId = SettingValue(this?.rawDcpId),
            rawDcpIdsByLens = SettingValue(this?.rawDcpIdsByLens ?: emptyMap()),
            rawCalibrationDcpId = SettingValue(this?.rawCalibrationDcpId),
            rawCalibrationDcpIdsByLens = SettingValue(this?.rawCalibrationDcpIdsByLens ?: emptyMap()),
            rawHncsProfileId = SettingValue(HncsProfileManager.DEFAULT_PROFILE_ID),
            rawHncsRenderIntent = SettingValue(HncsRenderIntent.Standard),
            rawHncsFilmCurveMode = SettingValue(
                HncsFilmCurveMode.fromPersistedValue(this?.rawHncsFilmCurveMode)
            ),
            rawRenderingEngine = SettingValue(
                RawRenderingEngine.fromPersistedName(this?.rawRenderingEngine)
            ),
            rawMaxSharpening = SettingValue(
                this?.rawMaxSharpening ?: RawSharpeningDefaults.DEFAULT_STRENGTH
            ),
            rawMaxNoiseReduction = SettingValue(
                this?.rawMaxNoiseReduction ?: RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH
            ),
            rawMaxChromaNoiseReduction = SettingValue(
                this?.rawMaxChromaNoiseReduction
                    ?: RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH
            ),
            rawExposureCompensation = SettingValue(this?.rawExposureCompensation ?: 0f),
            rawHighlightsAdjustment = SettingValue(this?.rawHighlightsAdjustment ?: 0f),
            rawShadowsAdjustment = SettingValue(this?.rawShadowsAdjustment ?: 0f),
            rawBlackPointCorrection = SettingValue(this?.rawBlackPointCorrection ?: 0f),
            rawWhitePointCorrection = SettingValue(this?.rawWhitePointCorrection ?: 0f),
            rawFilmToneMap = SettingValue(this?.rawFilmToneMap ?: false),
            rawLumixPhotoStyle = SettingValue(LumixPhotoStyle.fromPersistedValue(this?.rawLumixPhotoStyle)),
            rawCanonPictureStyle = SettingValue(CanonPictureStyle.fromPersistedValue(this?.rawCanonPictureStyle)),
            rawCanonExposureCompensationEv = SettingValue(this?.rawCanonExposureCompensationEv
                ?: RawToneMappingParameters.CANON_EXPOSURE_COMPENSATION_DEFAULT),
            rawLumixColorMatchingEnabled = SettingValue(this?.rawLumixColorMatchingEnabled ?: true),
            rawHncsColorMatchingEnabled = SettingValue(this?.rawHncsColorMatchingEnabled ?: true),
            rawCanonUseR5ColorMatrix = SettingValue(this?.rawCanonUseR5ColorMatrix ?: false),
            rawLeicaUseM9ColorMatrix = SettingValue(this?.rawLeicaUseM9ColorMatrix ?: false),
            rawOppoMasterVignetteEnabled = SettingValue(this?.rawOppoMasterVignetteEnabled ?: true),
            rawEngineToneCurve = SettingValue(
                this?.rawEngineToneCurve() ?: RawToneMappingParameters.DEFAULT
            ),
            rawSpectralFilmStock = SettingValue(this?.rawSpectralFilmStock),
            rawSpectralFilmPrint = SettingValue(this?.rawSpectralFilmPrint),
            rawFotufilmDocument = SettingValue(
                FotufilmDocumentStorage.decode(this?.rawFotufilmDocument, "preset ${this?.id}")
            ),
            rawBaselineLutId = SettingValue(this?.rawBaselineLutId)
        )
    }

    private suspend fun applyCameraFeatureUpdate(
        update: CameraFeatureUpdate,
        reconfigureCameraIfNeeded: Boolean = true,
    ) {
        val prefs = userPreferencesRepository.userPreferences.first()
        // This preference read can suspend after the user has requested a mode switch.
        if (update.ultraHighResolution != null) {
            val current = state.value
            if (!current.canSwitchShootingMode() ||
                (update.ultraHighResolution && !current.ultraHighResolutionSupported)
            ) return
        }
        var desiredUseRaw = prefs.useRaw
        var desiredMonochromeMode = prefs.monochromeModeEnabled
        var desiredUseJpgMax = prefs.useJpgMax
        var desiredUseRawMax = prefs.useRawMax
        var desiredUseMultipleExposure = prefs.useMultipleExposure
        var desiredRawRenderingEngine = prefs.rawRenderingEngine

        update.useRaw?.let { desiredUseRaw = it.value }
        update.monochromeMode?.let { desiredMonochromeMode = it.value }
        update.useJpgMax?.let { desiredUseJpgMax = it.value }
        update.useRawMax?.let { desiredUseRawMax = it.value }
        update.useMultipleExposure?.let { desiredUseMultipleExposure = it.value }
        update.rawRenderingEngine?.let { desiredRawRenderingEngine = it.value }

        if (update.monochromeMode?.value == true) {
            desiredUseRaw = false
            desiredUseRawMax = false
            desiredUseJpgMax = false
            desiredUseMultipleExposure = false
        }
        if (update.useRaw?.value == true) {
            desiredMonochromeMode = false
            desiredUseMultipleExposure = false
            desiredUseRawMax = true
        } else if (update.useRaw?.value == false) {
            desiredUseRawMax = false
        }
        if (update.useJpgMax?.value == true) {
            desiredUseRaw = false
            desiredMonochromeMode = false
            desiredUseMultipleExposure = false
            desiredUseRawMax = false
        }
        if (update.useRawMax?.value == true) {
            desiredUseRaw = true
            desiredMonochromeMode = false
            desiredUseMultipleExposure = false
        }
        if (update.useMultipleExposure?.value == true) {
            desiredUseRaw = false
            desiredMonochromeMode = false
            desiredUseJpgMax = false
            desiredUseRawMax = false
        }
        if (update.ultraHighResolution == true) {
            desiredMonochromeMode = false
        }
        // 专业模式与 HDR+ 是同一个拍摄能力，不再保留可独立关闭的状态。
        desiredUseRawMax = desiredUseRaw
        val activeUseJpgMax = desiredUseJpgMax && !desiredUseRaw && !desiredMonochromeMode
        if (activeUseJpgMax && prefs.useLivePhoto) {
            cameraController.setUseLivePhoto(false)
            userPreferencesRepository.update { useLivePhoto = false }
        }
        val desiredMultiFrameOutputScale = resolveMultiFrameOutputScale(
            useJpgMax = activeUseJpgMax,
            useRawMax = desiredUseRawMax,
            rawMaxOutputScale = prefs.rawMaxOutputScale,
            jpgMultiFrameDenoiseOutputScale = prefs.jpgMultiFrameDenoiseOutputScale,
        )
        val currentState = state.value
        val targetCaptureMode = update.captureMode?.value ?: currentState.captureMode
        val captureModeWillChange = targetCaptureMode != currentState.captureMode
        val targetUltraHighResolution = targetCaptureMode == CaptureMode.PHOTO &&
            (update.ultraHighResolution ?: currentState.ultraHighResolutionEnabled)
        val ultraModeWillChange = targetUltraHighResolution != currentState.ultraHighResolutionEnabled
        val targetMonochromeMode = targetCaptureMode == CaptureMode.PHOTO &&
            !targetUltraHighResolution &&
            desiredMonochromeMode
        val monochromeModeWillChange = targetMonochromeMode != currentState.monochromeModeEnabled
        val persistLutInVideoSlot = currentState.captureMode == CaptureMode.VIDEO && prefs.separateVideoLutEnabled
        val targetAspectRatio = update.aspectRatio?.value
        val needsCameraReopen =
            targetAspectRatio != null && targetAspectRatio != currentState.aspectRatio ||
                desiredUseRaw != prefs.useRaw ||
                monochromeModeWillChange ||
                desiredMultiFrameOutputScale != currentState.multiFrameOutputScale || ultraModeWillChange

        val preset = update.preset?.value
        val presetLook = update.preset?.let {
            CameraLookSelection(
                lutId = CameraPreset.normalizeLutId(preset?.lutId) ?: "none",
                presetRecipe = preset?.let { it.effects.applyTo(it.colorRecipe) },
            )
        }
        val presetLoadJob = presetLook?.let(::applyLut)

        update.aspectRatio?.let {
            cameraController.setAspectRatio(it.value)
        }

        if (desiredUseMultipleExposure != prefs.useMultipleExposure) {
            if (!desiredUseMultipleExposure) {
                cancelMultipleExposureSession()
            }
            multipleExposureState = multipleExposureState.copy(enabled = desiredUseMultipleExposure)
        }
        if (update.useMultipleExposure != null || desiredUseMultipleExposure != prefs.useMultipleExposure) {
            cameraController.setUseMultipleExposure(desiredUseMultipleExposure)
        }

        if (update.useRaw != null || desiredUseRaw != prefs.useRaw) {
            cameraController.setUseRaw(
                enabled = desiredUseRaw,
                // This transaction already performs the required reopen below. Avoid a
                // duplicate restart, but still let same-value calls repair a stale output.
                reconfigureCaptureOutputIfNeeded =
                    reconfigureCameraIfNeeded &&
                        !needsCameraReopen &&
                        !captureModeWillChange
            )
        }
        if (update.monochromeMode != null || monochromeModeWillChange ||
            targetMonochromeMode != prefs.monochromeModeEnabled
        ) {
            cameraController.setMonochromeMode(
                enabled = targetMonochromeMode,
                frameCount = prefs.monochromeFrameCount,
                opticalFilter = prefs.monochromeOpticalFilter,
                toneStyle = prefs.monochromeToneStyle,
                clarity = prefs.monochromeClarity,
                grain = prefs.monochromeGrain,
                reconfigureCaptureOutputIfNeeded =
                    reconfigureCameraIfNeeded &&
                        !needsCameraReopen &&
                        !captureModeWillChange,
            )
        }
        if (update.useJpgMax != null || update.useRawMax != null ||
            desiredMultiFrameOutputScale != currentState.multiFrameOutputScale
        ) {
            cameraController.setMultiFrameOutputScale(desiredMultiFrameOutputScale)
        }

        if (captureModeWillChange || ultraModeWillChange) {
            cameraController.setCaptureMode(
                targetCaptureMode,
                targetUltraHighResolution,
                virtualAperture = if (captureModeWillChange) {
                    resolveDefaultVirtualAperture(targetCaptureMode, prefs.defaultVirtualAperture)
                } else null,
            )
        }
        if (captureModeWillChange) {
            if (targetCaptureMode == CaptureMode.PORTRAIT) syncVisibleZoomRatio()
            if (targetCaptureMode == CaptureMode.VIDEO) {
                // Photo mode disables the active Log profile without clearing the saved selection.
                cameraController.setVideoLogProfile(prefs.videoLogProfile)
            }
            resolveLookForMode(prefs, targetCaptureMode)?.let(::applyLut)
            currentSurfaceTexture = null
            cameraController.closeCamera()
        }

        update.frameId?.let {
            currentFrameId = it.value
        }
        update.meteringMode?.let {
            cameraController.setMeteringMode(it.value)
        }

        if (update.rawDcpId != null || update.rawDcpIdsByLens != null) {
            prewarmRawDcp(update.rawDcpId?.value ?: prefs.rawDcpId)
        }
        if (update.rawCalibrationDcpId != null || update.rawCalibrationDcpIdsByLens != null) {
            prewarmRawDcp(
                UserPreferences.resolveRawDcpIdForLens(
                    rawDcpId = update.rawCalibrationDcpId?.value ?: prefs.rawCalibrationDcpId,
                    rawDcpIdsByLens = update.rawCalibrationDcpIdsByLens?.value ?: prefs.rawCalibrationDcpIdsByLens,
                    lensId = currentState.currentCameraId,
                )
            )
        }

        val rawToneMappingUpdate = if (
            update.rawProfileToneMapMode != null ||
            update.rawFilmToneMap != null ||
            update.rawLumixPhotoStyle != null ||
            update.rawCanonPictureStyle != null || update.rawCanonExposureCompensationEv != null ||
            update.rawLumixColorMatchingEnabled != null || update.rawHncsColorMatchingEnabled != null ||
            update.rawCanonUseR5ColorMatrix != null ||
            update.rawLeicaUseM9ColorMatrix != null || update.rawOppoMasterVignetteEnabled != null ||
            update.rawEngineToneCurve != null
        ) {
            var toneMappingParameters = prefs.rawToneMappingParameters
            update.rawProfileToneMapMode?.let {
                toneMappingParameters = toneMappingParameters.withProfileToneMapMode(it.value)
            }
            update.rawFilmToneMap?.let {
                toneMappingParameters = toneMappingParameters.withFilmToneMap(it.value)
            }
            update.rawLumixPhotoStyle?.let {
                toneMappingParameters = toneMappingParameters.copy(lumixPhotoStyle = it.value)
            }
            update.rawCanonPictureStyle?.let {
                toneMappingParameters = toneMappingParameters.copy(canonPictureStyle = it.value)
            }
            update.rawCanonExposureCompensationEv?.let {
                toneMappingParameters = toneMappingParameters.copy(canonExposureCompensationEv = it.value)
            }
            update.rawLumixColorMatchingEnabled?.let {
                toneMappingParameters = toneMappingParameters.copy(lumixColorMatchingEnabled = it.value)
            }
            update.rawHncsColorMatchingEnabled?.let {
                toneMappingParameters = toneMappingParameters.copy(hncsColorMatchingEnabled = it.value)
            }
            update.rawCanonUseR5ColorMatrix?.let {
                toneMappingParameters = toneMappingParameters.copy(canonUseR5ColorMatrix = it.value)
            }
            update.rawLeicaUseM9ColorMatrix?.let {
                toneMappingParameters = toneMappingParameters.copy(leicaUseM9ColorMatrix = it.value)
            }
            update.rawOppoMasterVignetteEnabled?.let {
                toneMappingParameters = toneMappingParameters.copy(oppoMasterVignetteEnabled = it.value)
            }
            update.rawEngineToneCurve?.let {
                toneMappingParameters = toneMappingParameters.withEngineToneCurveFrom(it.value)
            }
            toneMappingParameters
        } else {
            null
        }

        userPreferencesRepository.update {
            update.captureMode?.let { captureMode = it.value }
            presetLook?.let { look ->
                photoPresetRecipe = null
                videoPresetRecipe = null
                if (persistLutInVideoSlot) {
                    videoLutId = look.lutId
                    videoPresetRecipe = look.presetRecipe
                } else {
                    lutId = look.lutId
                    photoPresetRecipe = look.presetRecipe
                }
                activePresetId = preset?.id
            }
            update.aspectRatio?.let { aspectRatio = it.value.name }
            if (update.useRaw != null || desiredUseRaw != prefs.useRaw) useRaw = desiredUseRaw
            if (update.monochromeMode != null || targetMonochromeMode != prefs.monochromeModeEnabled) {
                monochromeModeEnabled = targetMonochromeMode
            }
            if (update.useJpgMax != null || desiredUseJpgMax != prefs.useJpgMax) useJpgMax = desiredUseJpgMax
            if (update.useRawMax != null || desiredUseRawMax != prefs.useRawMax) useRawMax = desiredUseRawMax
            update.ultraHdrGainMapEnabled?.let { ultraHdrGainMapEnabled = it.value }
            if (update.useMultipleExposure != null || desiredUseMultipleExposure != prefs.useMultipleExposure) {
                useMultipleExposure = desiredUseMultipleExposure
            }
            update.frameId?.let { frameId = it.value }
            update.rawAdaptiveExposureModeOverride?.let { rawAdaptiveExposureModeOverride = it.value }
            update.rawAutoExposureEnabled?.let { rawAutoExposureEnabled = it.value }
            update.meteringMode?.let { meteringMode = it.value }
            update.rawDcpId?.let { rawDcpId = it.value }
            update.rawDcpIdsByLens?.let { rawDcpIdsByLens = it.value }
            update.rawCalibrationDcpId?.let { rawCalibrationDcpId = it.value }
            update.rawCalibrationDcpIdsByLens?.let { rawCalibrationDcpIdsByLens = it.value }
            update.rawHncsFilmCurveMode?.let { rawHncsFilmCurveMode = it.value }
            if (update.rawRenderingEngine != null || desiredRawRenderingEngine != prefs.rawRenderingEngine) {
                rawRenderingEngine = desiredRawRenderingEngine
            }
            rawToneMappingUpdate?.let { rawToneMappingParameters = it }
            val bundledCommon = RawTuningConfiguration.bundled.settingsForLens(null)
            update.rawMaxSharpening?.let {
                val normalized = RawSharpeningDefaults.normalize(it.value)
                rawTuningConfiguration = rawTuningConfiguration.edit(null) { scope ->
                    scope.copy(rawMaxSharpening = normalized.takeUnless { it == bundledCommon.rawMaxSharpening })
                }
            }
            update.rawMaxNoiseReduction?.let {
                val normalized = RawDenoiseDefaults.normalize(it.value)
                rawTuningConfiguration = rawTuningConfiguration.edit(null) { scope ->
                    scope.copy(rawMaxNoiseReduction = normalized.takeUnless { it == bundledCommon.rawMaxNoiseReduction })
                }
            }
            update.rawMaxChromaNoiseReduction?.let {
                val normalized = RawDenoiseDefaults.normalize(it.value)
                rawTuningConfiguration = rawTuningConfiguration.edit(null) { scope ->
                    scope.copy(rawMaxChromaNoiseReduction = normalized.takeUnless { it == bundledCommon.rawMaxChromaNoiseReduction })
                }
            }
            update.rawExposureCompensation?.let { rawExposureCompensation = it.value }
            update.rawHighlightsAdjustment?.let { rawHighlightsAdjustment = it.value }
            update.rawShadowsAdjustment?.let { rawShadowsAdjustment = it.value }
            update.rawBlackPointCorrection?.let { rawBlackPointCorrection = it.value }
            update.rawWhitePointCorrection?.let { rawWhitePointCorrection = it.value }
            update.rawSpectralFilmTuning?.let { selection ->
                val previousStock = rawSpectralFilmStock ?: "kodak_portra_400"
                if (selection.id == previousStock || selection.tuning != SpectralFilmTuning.DEFAULT) {
                    rawSpectralFilmTuningsByStock = rawSpectralFilmTuningsByStock + (selection.id to selection.tuning)
                }
            }
            update.rawSpectralFilmStock?.let { rawSpectralFilmStock = it.value }
            update.rawSpectralFilmPrint?.let { rawSpectralFilmPrint = it.value }
            update.rawFotufilmDocument?.let { rawFotufilmDocument = FotufilmDocumentStorage.encode(it.value) }
            update.droMode?.let { droMode = it.value }
            update.rawBaselineLutId?.let {
                rawBaselineLutId = it.value
                rawBaselineLutConfigured = true
            }
        }
        if (presetLook != null) {
            PhotonLookContract.notifyLookChanged(getApplication<Application>())
        }

        if (reconfigureCameraIfNeeded && needsCameraReopen && !captureModeWillChange) {
            reopenCamera()
        }
        presetLoadJob?.join()
    }

    private fun resolveCaptureRawRenderingEngine(userPrefs: UserPreferences?): RawRenderingEngine {
        return userPrefs?.rawRenderingEngine ?: RawRenderingEngine.Standard
    }

    private fun resolveCaptureRawToneMappingParameters(
        userPrefs: UserPreferences?,
        cameraId: String?,
        sensorSizeGroup: PhotonSensorSizeGroup?,
        monochromeMode: Boolean = false,
        monochromeFilter: MonochromeOpticalFilter = userPrefs?.monochromeOpticalFilter ?: MonochromeOpticalFilter.DEFAULT,
        monochromeToneStyle: MonochromeToneStyle = userPrefs?.monochromeToneStyle ?: MonochromeToneStyle.DEFAULT,
    ): RawToneMappingParameters {
        val prefs = userPrefs ?: return RawToneMappingParameters.DEFAULT.withMonochrome(
            enabled = monochromeMode,
            filter = monochromeFilter,
            toneStyle = monochromeToneStyle,
        )
        val adaptiveMode = if (monochromeMode) {
            RawAdaptiveExposureMode.OFF
        } else {
            prefs.rawAdaptiveExposureModeForLens(cameraId, sensorSizeGroup)
        }
        return prefs.rawToneMappingParameters
            .withAdaptiveExposureMode(adaptiveMode)
            .withMonochrome(monochromeMode, monochromeFilter, monochromeToneStyle)
    }

    fun savePreset(
        preset: com.hinnka.mycamera.model.CameraPreset,
        applyToCamera: Boolean = true,
    ) {
        viewModelScope.launch {
            val resolvedPreset = presetMutationMutex.withLock {
                val normalizedPreset = preset.normalizedForPersistence()
                val currentList = userPreferencesRepository.userPreferences
                    .first()
                    .customPresets
                    .toMutableList()
                val index = currentList.indexOfFirst { it.id == normalizedPreset.id }
                if (index >= 0) {
                    currentList[index] = normalizedPreset
                } else {
                    currentList.add(normalizedPreset)
                }
                userPreferencesRepository.update {
                    customPresets = currentList
                    builtInPresetRevision(normalizedPreset.id)?.let { revision ->
                        builtInPresetEditRevisions = builtInPresetEditRevisions.orEmpty() + (normalizedPreset.id to revision)
                    }
                }
                normalizedPreset
            }
            if (applyToCamera || userPreferencesRepository.latest().activePresetId == resolvedPreset.id) {
                applyPreset(resolvedPreset)
            }
        }
    }

    /**
     * 以 [base] 为底，用当前拍摄页实际生效的参数生成更新后的预设。
     * 非专业模式下仅更新通用参数（LUT、色彩配方、特效、边框、Ultra HDR），保留原有专业模式参数。
     */
    fun mergeCurrentSettingsIntoPreset(base: CameraPreset): CameraPreset {
        val currentState = state.value
        val currentPrefs = userPreferencesRepository.current
        if (currentState.isProfessionalMode) {
            return createPresetFromCurrentSettings(base.id, base.name, base.isBuiltIn)
                .copy(professionalModeOnly = base.professionalModeOnly)
        }
        val look = currentLutLook.value
        return base.copy(
            lutId = CameraPreset.normalizeLutId(look.id),
            colorRecipe = look.recipe.withoutIndependentEffects(),
            effects = look.recipe.toEffectParams(),
            frameId = currentFrameId,
            ultraHdrGainMapEnabled = currentPrefs.ultraHdrGainMapEnabled,
        )
    }

    fun updatePresetWithCurrentSettings(preset: CameraPreset) {
        val updated = mergeCurrentSettingsIntoPreset(preset)
        savePreset(updated, applyToCamera = true)
    }

    suspend fun exportPresetPackage(
        preset: com.hinnka.mycamera.model.CameraPreset,
        displayName: String,
    ): ByteArray? = withContext(Dispatchers.IO) {
        presetPackageManager.exportPreset(preset, displayName)
    }

    suspend fun importPresetPackage(uri: Uri): Boolean = presetMutationMutex.withLock {
        withContext(NonCancellable) transaction@{
            val imported = withContext(Dispatchers.IO) {
                presetPackageManager.importPreset(uri)
            } ?: return@transaction false

            try {
                val currentPresets = userPreferencesRepository.userPreferences.first().customPresets
                userPreferencesRepository.update { customPresets = currentPresets + imported.preset }
            } catch (e: Exception) {
                withContext(Dispatchers.IO) {
                    presetPackageManager.rollbackImport(imported)
                    runCatching { contentRepository.refreshCustomContent() }
                }
                PLog.e(TAG, "Failed to persist imported preset: $uri", e)
                return@transaction false
            }

            withContext(Dispatchers.IO) {
                runCatching { contentRepository.refreshCustomContent() }
                    .onFailure { PLog.e(TAG, "Failed to refresh imported preset resources", it) }
            }
            true
        }
    }

    fun deletePreset(presetId: String) {
        viewModelScope.launch {
            presetMutationMutex.withLock {
                userPreferencesRepository.update {
                    customPresets = customPresets.filterNot { it.id == presetId }
                    presetOrder = presetOrder.orEmpty() - presetId
                    builtInPresetEditRevisions = builtInPresetEditRevisions?.minus(presetId)?.takeIf { it.isNotEmpty() }
                    if (CameraPreset.BUILT_IN_PRESETS.any { it.id == presetId }) {
                        val deletedIds = deletedBuiltInIds.split(',').filter { it.isNotEmpty() }.toSet()
                        deletedBuiltInIds = (deletedIds + presetId).joinToString(",")
                    }
                }

                cameraLookMutex.withLock {
                    if (userPreferencesRepository.latest().activePresetId == presetId) {
                        userPreferencesRepository.update {
                            activePresetId = null
                            photoPresetRecipe = null
                            videoPresetRecipe = null
                        }
                        resolveLookForMode(userPreferencesRepository.latest(), state.value.captureMode)?.let(::applyLut)
                        PhotonLookContract.notifyLookChanged(getApplication<Application>())
                    }
                }
            }
        }
    }

    fun resetToDefaultPresets() {
        viewModelScope.launch {
            presetMutationMutex.withLock {
                userPreferencesRepository.update {
                    customPresets = resolveCameraPresets().filterNot { it.isBuiltInRecord }
                    deletedBuiltInIds = ""
                    builtInPresetEditRevisions = null
                    presetOrder = emptyList()
                }
            }
        }
    }

    fun savePresetOrder(presetIds: List<String>) {
        viewModelScope.launch {
            presetMutationMutex.withLock {
                userPreferencesRepository.update {
                    val currentIds = resolveCameraPresets().map { it.id }
                    val currentIdSet = currentIds.toSet()
                    val newOrder = (presetIds.filter { it in currentIdSet } + currentIds).distinct()
                    if (newOrder != currentIds) presetOrder = newOrder
                }
            }
        }
    }

    private fun ActivePresetMatchState.toPresetMatchSnapshot(): PresetMatchSnapshot {
        return PresetMatchSnapshot(
            lutId = CameraPreset.normalizeLutId(lutId),
            colorRecipe = recipe,
            effects = effects,
            isProfessionalMode = isProfessionalMode,
            frameId = prefs.frameId,
            ultraHdrGainMapEnabled = prefs.ultraHdrGainMapEnabled,
            rawAdaptiveExposureMode = prefs.rawAdaptiveExposureModeForLens(currentCameraId, sensorSizeGroup),
            rawAutoExposureEnabled = prefs.rawAutoExposureEnabled,
            rawMeteringMode = prefs.meteringMode,
            rawDcpId = prefs.rawDcpId,
            rawDcpIdsByLens = prefs.rawDcpIdsByLens,
            rawCalibrationDcpId = prefs.rawCalibrationDcpId,
            rawCalibrationDcpIdsByLens = prefs.rawCalibrationDcpIdsByLens,
            rawHncsProfileId = prefs.rawHncsProfileId,
            rawHncsRenderIntent = prefs.rawHncsRenderIntent,
            rawHncsFilmCurveMode = prefs.rawHncsFilmCurveMode,
            rawRenderingEngine = prefs.rawRenderingEngine,
            rawMaxSharpening = prefs.rawMaxSharpening,
            rawMaxNoiseReduction = prefs.rawMaxNoiseReduction,
            rawMaxChromaNoiseReduction = prefs.rawMaxChromaNoiseReduction,
            rawExposureCompensation = prefs.rawExposureCompensation,
            rawHighlightsAdjustment = prefs.rawHighlightsAdjustment,
            rawShadowsAdjustment = prefs.rawShadowsAdjustment,
            rawBlackPointCorrection = prefs.rawBlackPointCorrection,
            rawWhitePointCorrection = prefs.rawWhitePointCorrection,
            rawFilmToneMap = prefs.rawToneMappingParameters.useFilmToneMap,
            rawLumixPhotoStyle = prefs.rawToneMappingParameters.lumixPhotoStyle,
            rawCanonPictureStyle = prefs.rawToneMappingParameters.canonPictureStyle,
            rawCanonExposureCompensationEv = prefs.rawToneMappingParameters.canonExposureCompensationEv,
            rawLumixColorMatchingEnabled = prefs.rawToneMappingParameters.lumixColorMatchingEnabled,
            rawHncsColorMatchingEnabled = prefs.rawToneMappingParameters.hncsColorMatchingEnabled,
            rawCanonUseR5ColorMatrix = prefs.rawToneMappingParameters.canonUseR5ColorMatrix,
            rawLeicaUseM9ColorMatrix = prefs.rawToneMappingParameters.leicaUseM9ColorMatrix,
            rawOppoMasterVignetteEnabled = prefs.rawToneMappingParameters.oppoMasterVignetteEnabled,
            rawEngineToneCurve = prefs.rawToneMappingParameters.engineToneCurve(),
            rawSpectralFilmStock = prefs.rawSpectralFilmStock,
            rawSpectralFilmPrint = prefs.rawSpectralFilmPrint,
            rawFotufilmDocument = FotufilmDocumentStorage.decode(prefs.rawFotufilmDocument, "preferences"),
            rawBaselineLutId = prefs.rawBaselineLutId
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val currentBaselineRecipeParams: StateFlow<ColorRecipeParams> =
        combine(
            userPreferencesRepository.userPreferences,
            state.map { it.isRawCaptureEnabled }.distinctUntilChanged(),
        ) { prefs, rawCaptureEnabled -> prefs to rawCaptureEnabled }.flatMapLatest { (prefs, rawCaptureEnabled) ->
            val target = resolvePreviewBaselineTarget(prefs, rawCaptureEnabled)
            val lutId = prefs.rawBaselineLutId.takeIf { target != null }
            if (target == null || lutId == null) {
                flowOf(ColorRecipeParams.DEFAULT)
            } else {
                contentRepository.lutManager.getColorRecipeParams(lutId, target)
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = ColorRecipeParams.DEFAULT
        )

    var availableLutList: List<LutInfo> by mutableStateOf(emptyList())
        private set

    val selectableLutList: List<LutInfo>
        get() {
            val profile = state.value.videoConfig.logProfile
            return if (state.value.captureMode == CaptureMode.VIDEO && profile.isEnabled) {
                availableLutList.filter {
                    it.id == "none" || profile.matchesLut(it.inputCurve, it.inputColorSpace)
                }
            } else availableLutList
        }

    // 未套引擎和滤镜的 ISP 预览帧，供滤镜与预设缩略图共用。
    var previewThumbnail by mutableStateOf<Bitmap?>(null)

    // 新请求使先前相机/拍摄模式的异步回调失效。
    private var thumbnailGeneration = 0L
    var presetThumbnailInput by mutableStateOf<com.hinnka.mycamera.lut.PresetThumbnailInput?>(null)
        private set

    // 边框相关状态
    var currentFrameId: String? by mutableStateOf(null)
        private set

    var availableFrameList: List<FrameInfo> by mutableStateOf(emptyList())
        private set

    var zoomRatioByMain by mutableFloatStateOf(1f)
    var isZooming by mutableStateOf(false)
    val globalMinZoom: Float
        get() = state.value.availableCameras.filter { it.lensType != LensType.FRONT }.minOfOrNull { it.minZoom * it.displayIntrinsicZoomRatio } ?: 1f
    val globalMaxZoom: Float
        get() = state.value.availableCameras.filter { it.lensType != LensType.FRONT }.maxOfOrNull { it.maxZoom * it.displayIntrinsicZoomRatio } ?: 20f

    // 付费弹窗状态
    var showPaymentDialog by mutableStateOf(false)

    var isExpanded by mutableStateOf(false)

    private var startupPrewarmJob: Job? = null
    private var startupPrewarmAttempted = false

    val availablePhotoAspectRatios: StateFlow<List<AspectRatio>> = userPreferencesRepository.userPreferences
        .map { AspectRatio.entries + it.customAspectRatios }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AspectRatio.entries)
    val rawFotufilmDocument: StateFlow<FotufilmDocument?> = userPreferencesRepository.userPreferences
        .map { it.rawFotufilmDocument }
        .distinctUntilChanged()
        .map { FotufilmDocumentStorage.decode(it, "preferences") }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val rawSpectralFilmSelection: StateFlow<SpectralFilmSelection?> = userPreferencesRepository.userPreferences
        .map { prefs ->
            prefs.rawSpectralFilmStock?.let { stock ->
                SpectralFilmSelection(
                    id = stock,
                    tuning = prefs.rawSpectralFilmTuningsByStock[stock] ?: SpectralFilmTuning.DEFAULT
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val zoomDisplayMode: StateFlow<ZoomDisplayMode> = userPreferencesRepository.userPreferences
        .map { ZoomDisplayMode.fromPersistedName(it.zoomDisplayMode) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ZoomDisplayMode.FOCAL_LENGTH)
    val userPreferences: StateFlow<UserPreferences> = userPreferencesRepository.userPreferences
        .stateIn(viewModelScope, SharingStarted.Eagerly, UserPreferences())
    val rawBlackLevelMode: StateFlow<String> = combine(
        state.map { it.currentCameraId }.distinctUntilChanged(),
        userPreferencesRepository.userPreferences
    ) { cameraId, prefs ->
        prefs.rawBlackLevelModes[cameraId] ?: "Default"
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "Default")
    val rawCustomBlackLevel: StateFlow<Float> = combine(
        state.map { it.currentCameraId }.distinctUntilChanged(),
        userPreferencesRepository.userPreferences
    ) { cameraId, prefs ->
        prefs.rawCustomBlackLevels[cameraId] ?: 0f
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0f)
    val rawWhiteLevelMode: StateFlow<String> = combine(
        state.map { it.currentCameraId }.distinctUntilChanged(),
        userPreferencesRepository.userPreferences
    ) { cameraId, prefs ->
        prefs.rawWhiteLevelModes[cameraId] ?: RawWhiteLevelCorrection.MODE_DEFAULT
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RawWhiteLevelCorrection.MODE_DEFAULT)
    val rawCustomWhiteLevel: StateFlow<Float> = combine(
        state.map { it.currentCameraId }.distinctUntilChanged(),
        userPreferencesRepository.userPreferences
    ) { cameraId, prefs ->
        prefs.rawCustomWhiteLevels[cameraId] ?: 0f
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0f)
    val rawCfaCorrectionMode: StateFlow<String> = combine(
        state.map { it.currentCameraId }.distinctUntilChanged(),
        userPreferencesRepository.userPreferences
    ) { cameraId, prefs ->
        prefs.rawCfaCorrectionModes[cameraId] ?: RawCfaCorrection.MODE_DEFAULT
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RawCfaCorrection.MODE_DEFAULT)
    var availableDcps: List<DcpInfo> by mutableStateOf(emptyList())
        private set
    var availableRawNoiseProfiles: List<RawNoiseProfileInfo> by mutableStateOf(emptyList())
        private set
    var availableRawTuningProfiles: List<RawTuningProfileInfo> by mutableStateOf(
        RawTuningProfileManager.BUILT_IN_PROFILES,
    )
        private set
    val rawTuningProfileModified: StateFlow<Boolean> = combine(
        userPreferencesRepository.flow { it.rawTuningProfileId },
        contentRepository.availableRawTuningProfiles,
    ) { selectedId, profiles ->
        val effectiveId = selectedId.takeIf { id -> profiles.any { it.id == id } }
            ?: RawTuningProfileManager.DEFAULT_PROFILE_ID
        selectedId to effectiveId
    }.distinctUntilChanged().mapLatest { (selectedId, effectiveId) ->
        val baseline = withContext(Dispatchers.IO) {
            contentRepository.rawTuningProfileManager.loadConfiguration(effectiveId)
        }
        selectedId to baseline
    }.combine(userPreferencesRepository.userPreferences) { (selectedId, baseline), prefs ->
        baseline != null && selectedId == prefs.rawTuningProfileId && prefs.isRawTuningModified(baseline)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), false)
    val jpgMultiFrameDenoiseOutputScale: StateFlow<Float> = userPreferencesRepository.userPreferences
        .map { MultiFrameConfig.normalizeOutputScale(it.jpgMultiFrameDenoiseOutputScale) }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
        )
    val rawMaxOutputScale: StateFlow<Float> = userPreferencesRepository.userPreferences
        .map {
            MultiFrameConfig.normalizeOutputScale(
                outputScale = it.rawMaxOutputScale,
                fallback = MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
        )

    val rawLut: StateFlow<String> = userPreferencesRepository.userPreferences
        .map { prefs ->
            prefs.rawLuts[prefs.logCurve.name] ?: RawProfile.defaultLutFor(prefs.colorSpace, prefs.logCurve)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RawProfile.default.rawLut)
    val rawProfile: StateFlow<RawProfile> = userPreferencesRepository.userPreferences
        .map { prefs ->
            RawProfile.fromComponents(
                colorSpace = prefs.colorSpace,
                logCurve = prefs.logCurve,
                rawLut = prefs.rawLuts[prefs.logCurve.name]
            )
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, RawProfile.default)

    val videoAudioInputOptions: StateFlow<List<VideoAudioInputOption>> = videoAudioInputManager.availableInputs

    val widgetTheme = userPreferencesRepository.userPreferences.map { it.widgetTheme }
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.hinnka.mycamera.data.WidgetTheme.FOLLOW_SYSTEM)

    // 动态获取可用的 AI 模型列表 (UI 层按需触发刷新)

    /** 在 ViewModel 生命周期内订阅设置中的一个字段（含当前值），用于把设置同步到副作用组件。 */
    private fun <T> syncPreference(select: (UserPreferences) -> T, apply: (T) -> Unit) {
        viewModelScope.launch { userPreferencesRepository.flow(select).collect { apply(it) } }
    }

    private fun resolveRawPreviewLevelOverrides(prefs: UserPreferences): Map<String, RawPreviewLevelOverrides> {
        val blackModes = prefs.rawBlackLevelModes
        val whiteModes = prefs.rawWhiteLevelModes
        val customBlackLevels = prefs.rawCustomBlackLevels
        val customWhiteLevels = prefs.rawCustomWhiteLevels
        return buildMap {
            for (lensId in blackModes.keys + whiteModes.keys) {
                val black = RawProcessor.resolveBlackLevelOverride(blackModes[lensId], customBlackLevels[lensId])
                val white = RawWhiteLevelCorrection.resolveWhiteLevelOverride(whiteModes[lensId], customWhiteLevels[lensId])
                if (black != null || white != null) put(lensId, RawPreviewLevelOverrides(black, white))
            }
        }
    }

    private val isShutterSoundEnabled: Boolean
        get() = userPreferencesRepository.current.shutterSoundEnabled
    private val isVibrationEnabled: Boolean
        get() = userPreferencesRepository.current.vibrationEnabled

    private var previewGlSurfaceView by mutableStateOf<CameraGLSurfaceView?>(null)
    var glSurfaceView: CameraGLSurfaceView?
        get() = previewGlSurfaceView
        set(value) {
            if (previewGlSurfaceView === value) return
            previewGlSurfaceView = value
            value?.let { view ->
                val prefs = userPreferencesRepository.current
                val camera = state.value
                val sensorSizeGroup = camera.getCurrentCameraInfo()?.sensorSizeGroup
                view.setPreviewRawChannel(cameraController.previewRawChannel)
                view.setYuvEnginePreview(yuvEnginePreviewPlan)
                view.setAdaptivePreviewSettings(
                    prefs.resolveRawAdaptivePreviewSettings(
                        cameraId = camera.currentCameraId,
                        sensorSizeGroup = sensorSizeGroup,
                        monochromeMode = camera.isMonochromeMode,
                    ),
                )
            }
        }
    var isEyeFocusBusy by mutableStateOf(false)
        private set
    var isEyeFocusRuntimeAvailable by mutableStateOf(true)
        private set
    private var lastEyeFocusTriggerPoint: Pair<Float, Float>? = null
    private var lastEyeFocusTriggerElapsedMs = 0L

    // 保存当前的 SurfaceTexture 以便切换摄像头时重用
    private var currentSurfaceTexture: SurfaceTexture? = null
    private var cameraScreenResumed = false
    private var cameraNeedsResume = false
    private var cameraOpenInFlight = false
    private var cameraReopenJob: Job? = null
    private var cameraErrorRecoveryJob: Job? = null

    // 用于处理音量键连续按下的时间戳，防止抖动和过快响应
    private var lastVolumeKeyEventTime = 0L
    private val VOLUME_KEY_DEBOUNCE_TIME = 200L // 毫秒

    private var hasAppliedDefaultFocalLength = false

    val captureProcessingState = CaptureProcessingQueue.state
    private val _capturedThumbnail = MutableStateFlow<CapturedThumbnail?>(null)
    val capturedThumbnail = _capturedThumbnail.asStateFlow()
    private val pendingCaptureSettings = java.util.concurrent.ConcurrentHashMap<Long, CaptureSettingsSnapshot>()
    private var multipleExposureMetadata: MediaMetadata? = null
    private var multipleExposurePreviewJob: Job? = null
    var multipleExposureState by mutableStateOf(MultipleExposureSessionState())
        private set

    private var burstSettings: CaptureSettingsSnapshot? = null
    private var livePhotoIndicatorJob: Job? = null
    private var burstPhotoId: String? = null
    var burstImageCount by mutableStateOf(0)
        private set

    var showGhostPermissions by mutableStateOf(false)

    var showEnhancedStabilizationUnavailableDialog by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            userPreferencesRepository.flow { it.saveLocation }.collect { applyLocationTracking(it) }
        }
        cameraController.onCustomSessionModeFallback = { fallback ->
            _customSessionModeFallbackEvent.tryEmit(fallback)
        }
        cameraController.onEnhancedStabilizationUnavailable = { fallback ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                showEnhancedStabilizationUnavailableDialog = true
                when (fallback) {
                    is EnhancedStabilizationFallback.Video -> {
                        val resolvedConfig = cameraController.state.value.videoConfig
                        userPreferencesRepository.update {
                            videoStabilizationMode = fallback.mode
                            videoResolution = resolvedConfig.resolution
                            videoFps = resolvedConfig.fps
                        }
                    }

                    EnhancedStabilizationFallback.PhotoPreview -> {
                        userPreferencesRepository.update { photoPreviewStabilizationEnabled = false }
                    }
                }
            }
        }
        previewEyeFocusProcessor.onBusyStateChanged = { busy ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                isEyeFocusBusy = busy
                glSurfaceView?.setEyeFocusBusy(busy)
            }
        }
        previewEyeFocusProcessor.onFrameProcessed = { timing ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                glSurfaceView?.updateEyeFocusTiming(timing)
            }
        }
        previewEyeFocusProcessor.onEyeTarget = { target ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                handleEyeFocusTarget(target)
            }
        }
        previewEyeFocusProcessor.onTargetLost = {
            viewModelScope.launch(Dispatchers.Main.immediate) {
                resetEyeFocusTracking(cancelCameraFocus = true, reason = "target_lost")
            }
        }
        previewEyeFocusProcessor.onInitializationError = { error ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                isEyeFocusRuntimeAvailable = false
                resetEyeFocusTracking(cancelCameraFocus = true, reason = "initialization_failed")
                userPreferencesRepository.update { eyeFocusEnabled = false }
                PLog.e(TAG, "Human eye autofocus is unavailable", error)
            }
        }
        previewEyeFocusProcessor.onError = { error ->
            PLog.e(TAG, "Human eye autofocus inference failed", error)
        }
        viewModelScope.launch {
            userPreferencesRepository.flow { it.eyeFocusEnabled }.collect { enabled ->
                if (enabled && isEyeFocusRuntimeAvailable) {
                    previewEyeFocusProcessor.prewarm()
                } else if (!enabled) {
                    previewEyeFocusProcessor.resetTracking()
                    resetEyeFocusTracking(cancelCameraFocus = true, reason = "disabled")
                }
            }
        }
        cameraController.initialize()
        viewModelScope.launch {
            cameraController.state.collect { cameraState ->
                if (cameraState.isPreviewActive) {
                    cameraOpenInFlight = false
                }
                if (
                    cameraState.focusPointSource == FocusPointSource.EYE &&
                    (
                        !cameraState.isPreviewActive ||
                            !cameraState.isAutoFocus ||
                            cameraState.isHyperfocalFocusEnabled
                    )
                ) {
                    previewEyeFocusProcessor.resetTracking()
                    resetEyeFocusTracking(cancelCameraFocus = true, reason = "camera_state_changed")
                }
            }
        }
        cameraController.onImageCaptured = { image, captureInfo, _, _, _ ->
            val photoId = burstPhotoId
            val settings = burstSettings
            if (photoId == null || settings == null) {
                image.close()
            } else {
                val frameIndex = ++burstImageCount
                contentRepository.recordLutCapture(settings.lutId)
                val retainInternalPhotos = settings.preferences.retainInternalPhotos
                CaptureProcessingQueue.enqueue(listOf(image)) {
                    val context = getApplication<Application>()
                    if (GalleryManager.loadMetadata(context, photoId) == null) {
                        prepareBurst(context, photoId, image, captureInfo, settings)
                    }
                    withContext(Dispatchers.IO) {
                        GalleryManager.saveBurstPhoto(
                            context, photoId, image, settings.preferences.effectiveAutoSaveAfterCapture,
                            contentRepository.photoProcessor, settings.preferences.photoQuality,
                            retainInternalPhoto = retainInternalPhotos,
                            frameSuffix = if (retainInternalPhotos) null else String.format(java.util.Locale.US, "B%03d", frameIndex),
                        )
                    }
                    _imageSavedEvent.emit(photoId)
                }
            }
        }
        cameraController.onPhotoCaptureCompleted = { id, captureInfo ->
            pendingCaptureSettings[id]?.let { settings ->
                viewModelScope.launch {
                    try {
                        val metadata = buildPhotoMetadata(
                            width = captureInfo.imageWidth,
                            height = captureInfo.imageHeight,
                            captureInfo = captureInfo,
                            settings = settings,
                        )
                        if (!settings.multipleExposure && !settings.processingFinished &&
                            settings.preferences.retainInternalPhotos
                        ) {
                            GalleryManager.registerProcessingPhoto(
                                getApplication(), settings.photoId, metadata, settings.displayThumbnail
                            )
                        }
                        settings.captureCompleted = true
                        publishCapturedThumbnail(settings)
                        settings.galleryRegistration.complete(Unit)
                        _captureCompletedEvent.emit(metadata)
                    } catch (e: Exception) {
                        settings.galleryRegistration.completeExceptionally(e)
                        PLog.e(TAG, "Failed to register captured photo ${settings.photoId}", e)
                    }
                }.invokeOnCompletion { error ->
                    // A queued capture must also finish if the camera owner is cleared before registration starts.
                    if (error != null) settings.galleryRegistration.completeExceptionally(error)
                }
            }
        }
        cameraController.onPhotoCaptureReady = { photo ->
            val settings = pendingCaptureSettings.remove(photo.id)
            if (settings == null) {
                photo.frames.forEach { it.image.close() }
            } else {
                // 每次完成的拍摄仅计一次，HDR / 多帧合成不按输入帧数累加。
                contentRepository.recordLutCapture(settings.lutId)
                val shotSettings = settings
                shotSettings.state = photo.state
                photo.livePhotoCapture?.let { capture ->
                    val primaryFrame = photo.frames.firstOrNull { frame ->
                        val role = frame.frameMetadata?.multiFrameCaptureRole
                            ?: (frame.captureResult?.request?.operationTag as? MultiFrameCaptureRole)
                        role == null || role == MultiFrameCaptureRole.BASE
                    } ?: photo.frames.first()
                    shotSettings.livePhotoVideo = CompletableDeferred<Pair<File, Long>?>().also { deferred ->
                        livePhotoRecorder.recordVideo(
                            capture,
                            (photo.rawZslAnchorTimestampNs ?: primaryFrame.image.timestamp) / 1_000L,
                        ) { file, timestamp ->
                            deferred.complete(if (file.name == "error") null else file to timestamp)
                        }
                    }
                }
                CaptureProcessingQueue.enqueue(photo.frames.map { it.image }) {
                    try {
                        shotSettings.galleryRegistration.await()
                        processCapturedPhoto(photo, shotSettings)
                    } finally {
                        GalleryManager.finishProcessingPhoto(
                            getApplication(),
                            shotSettings.photoId,
                            shotSettings.savedPhotoId != null,
                            retainInternalPhoto = shotSettings.preferences.retainInternalPhotos,
                        )
                        // A failed photo preparation must not orphan its already-recorded video.
                        withContext(Dispatchers.IO) {
                            shotSettings.livePhotoVideo?.await()?.first?.delete()
                        }
                        shotSettings.processingFinished = true
                        publishCapturedThumbnail(shotSettings)
                    }
                }
            }
        }
        cameraController.onPhotoCaptureFailed = { id ->
            pendingCaptureSettings.remove(id)?.let { settings ->
                settings.processingFinished = true
                publishCapturedThumbnail(settings)
                viewModelScope.launch {
                    GalleryManager.finishProcessingPhoto(
                        getApplication(),
                        settings.photoId,
                        false,
                        retainInternalPhoto = settings.preferences.retainInternalPhotos,
                    )
                }
            }
        }
        cameraController.onVideoSaved = { uri ->
            if (uri != null) {
                viewModelScope.launch {
                    if (userPreferencesRepository.latest().retainInternalPhotos) {
                        val mediaId = GalleryManager.recordVideoCapture(getApplication(), uri)
                        if (mediaId != null) {
                            _imageSavedEvent.emit(mediaId)
                        }
                    } else {
                        GalleryManager.notifySystemGalleryExported(uri)
                        _imageSavedEvent.emit(uri.lastPathSegment ?: uri.toString())
                    }
                }
            }
        }

        cameraController.onUltraHighResolutionFailure = { exhausted ->
            viewModelScope.launch { _ultraHighResolutionFailureEvent.emit(exhausted) }
        }
        cameraController.onRawPreviewFallback = {
            userPreferencesRepository.updateAsync {
                if (rawPreviewStream == RawPreviewStream.RAW) rawPreviewStream = RawPreviewStream.YUV
            }
        }
        cameraController.onCameraError = { code, message, canRetry ->
            // 只记录错误日志，不在这里重试打开相机
            // 相机恢复应该由 CameraScreen 的 ON_RESUME 生命周期事件处理
            // 这样可以避免在相机被其他应用占用时的无限重试循环
            PLog.d(TAG, "onCameraError: code=$code, message=$message, canRetry=$canRetry")
            cameraOpenInFlight = false
            scheduleCameraListRefreshAfterError(code)
            resetExposureCompensationForCameraRestart()
            burstImageCount = 0
        }

        // 关闭快门声音时立即停止正在播放的连拍声
        syncPreference({ it.shutterSoundEnabled }) { enabled -> if (!enabled) shutterSoundPlayer.stopBurst() }
        syncPreference({ it.multipleExposureCount }) { count ->
            multipleExposureState = multipleExposureState.copy(targetCount = count)
        }
        // 设置项 -> 相机控制器
        syncPreference({ it.mirrorFrontCamera }, cameraController::setMirrorFrontCameraEnabled)
        syncPreference({ it.showGrid to it.gridStyle }) { (visible, style) ->
            cameraController.setGridOverlay(visible, style)
        }
        syncPreference({ it.nrLevel }) { level ->
            if (cameraController.state.value.nrLevel != level) cameraController.setNRLevel(level)
        }
        syncPreference({ it.edgeLevel }, cameraController::setEdgeLevel)
        syncPreference({ it.rawMinShutterSpeedNs }) { value ->
            if (cameraController.state.value.rawMinShutterSpeedNs != value) {
                cameraController.setRawMinShutterSpeedNs(value)
            }
        }
        syncPreference({ it.applyUltraHDR }, cameraController::setApplyUltraHDR)
        syncPreference({ it.rawCaptureFormat }, cameraController::setRawCaptureFormat)
        syncPreference({ it.photoPreviewResolutions }, cameraController::setPhotoPreviewResolutions)
        syncPreference({ it.photoCaptureResolutions }, cameraController::setPhotoCaptureResolutions)
        syncPreference({ it.rawPreviewStream }, cameraController::setRawPreviewStream)
        syncPreference({ it.rawLensShadingCorrectionEnabled }, cameraController::setRawPreviewLensShadingCorrectionEnabled)
        syncPreference({ it.useP010 }, cameraController::setUseP010)
        syncPreference({ it.useP3ColorSpace }, cameraController::setUseP3ColorSpace)
        syncPreference({ it.videoAudioInputId }, cameraController::setVideoAudioInputId)
        syncPreference({ it.videoTorchEnabled }, cameraController::setVideoTorchEnabled)
        syncPreference({ it.videoLensLockEnabled }, cameraController::setVideoLensLockEnabled)
        syncPreference({ it.videoWhiteBalanceLockEnabled }, cameraController::setVideoWhiteBalanceLockEnabled)

        // 监听快门声音文件和软件处理设置
        viewModelScope.launch {
            var firstPreferencesLogged = false
            val preferenceCollectStart = SystemClock.elapsedRealtime()
            userPreferencesRepository.userPreferences.collect {
                if (!firstPreferencesLogged) {
                    firstPreferencesLogged = true

                    StartupTrace.mark(
                        "CameraViewModel.userPreferences first collect",
                        "costMs=${SystemClock.elapsedRealtime() - preferenceCollectStart}"
                    )
                }
                shutterSoundPlayer.configure(
                    it.shutterSoundFileName,
                    it.burstSoundFileName,
                )
                val currentCameraState = cameraController.state.value
                if (currentCameraState.vendorCaptureSettingsByLens != it.vendorCaptureSettingsByLens) {
                    cameraController.setVendorCaptureSettingsByLens(it.vendorCaptureSettingsByLens)
                }
                if (currentCameraState.customVendorKeySettings != it.customVendorKeySettings) {
                    cameraController.setCustomVendorKeySettings(it.customVendorKeySettings)
                }
                if (currentCameraState.customSessionModeSettings != it.customSessionModeSettings) {
                    cameraController.setCustomSessionModeSettings(it.customSessionModeSettings)
                }
                // 同步 RAW 设置到相机控制器
                if (currentCameraState.rawCfaCorrectionModes != it.rawCfaCorrectionModes) {
                    cameraController.setRawCfaCorrectionModes(it.rawCfaCorrectionModes)
                }
                val multipleExposureEnabled = it.useMultipleExposure
                val effectiveUseRaw = it.useRaw && !multipleExposureEnabled
                val effectiveUseJpgMax = it.effectiveUseJpgMax
                val effectiveUseRawMax =
                    it.useRawMax && effectiveUseRaw && !multipleExposureEnabled
                val effectiveMultiFrameOutputScale = resolveMultiFrameOutputScale(
                    useJpgMax = effectiveUseJpgMax,
                    useRawMax = effectiveUseRawMax,
                    rawMaxOutputScale = it.rawMaxOutputScale,
                    jpgMultiFrameDenoiseOutputScale = it.jpgMultiFrameDenoiseOutputScale,
                )
                val effectiveRawRenderingEngine = resolveCaptureRawRenderingEngine(it)
                if (effectiveRawRenderingEngine != it.rawRenderingEngine) {
                    viewModelScope.launch {
                        userPreferencesRepository.update { rawRenderingEngine = effectiveRawRenderingEngine }
                    }
                }
                if (currentCameraState.useMultipleExposure != multipleExposureEnabled) {
                    cameraController.setUseMultipleExposure(multipleExposureEnabled)
                }
                if (currentCameraState.useRaw != effectiveUseRaw) {
                    cameraController.setUseRaw(effectiveUseRaw)
                }
                if (currentCameraState.multiFrameOutputScale != effectiveMultiFrameOutputScale) {
                    cameraController.setMultiFrameOutputScale(effectiveMultiFrameOutputScale)
                }
                if (
                    currentCameraState.jpgMultiFrameDenoiseFrameCount !=
                    it.jpgMultiFrameDenoiseFrameCount
                ) {
                    cameraController.setJpgMultiFrameDenoiseFrameCount(
                        it.jpgMultiFrameDenoiseFrameCount
                    )
                }
                cameraController.setRawTuningFrameCounts(it.rawTuningConfiguration)
                if (currentCameraState.rawProcessingMode != it.rawProcessingMode) {
                    cameraController.setRawProcessingMode(it.rawProcessingMode)
                }
                if (currentCameraState.useJpgMaxHdrComposition != it.useJpgMaxHdrComposition) {
                    cameraController.setUseJpgMaxHdrComposition(it.useJpgMaxHdrComposition)
                }
                if (
                    currentCameraState.hdrPlusBracketExposureEnabled !=
                    it.hdrPlusBracketExposureEnabled
                ) {
                    cameraController.setHdrPlusBracketExposureEnabled(
                        it.hdrPlusBracketExposureEnabled
                    )
                }
                if (multipleExposureEnabled && (it.useRaw || it.useJpgMax || it.useRawMax)) {
                    viewModelScope.launch {
                        userPreferencesRepository.update {
                            useRaw = false
                            useJpgMax = false
                            useRawMax = false
                        }
                    }
                }
                if (it.useLivePhoto && effectiveUseJpgMax) {
                    viewModelScope.launch {
                        userPreferencesRepository.update { useLivePhoto = false }
                    }
                }
                if (cameraController.state.value.meteringMode != it.meteringMode) {
                    cameraController.setMeteringMode(it.meteringMode)
                }
                cameraController.setVideoPipelineSettings(it.videoPipelineSettings)
                if (cameraController.state.value.captureMode != it.captureMode) {
                    applyPreferredCaptureMode(it)
                }
                cameraController.setVideoResolution(it.videoResolution)
                cameraController.setVideoFps(it.videoFps)
                cameraController.setVideoAspectRatio(it.videoAspectRatio)
                cameraController.setVideoLogProfile(it.videoLogProfile)
                cameraController.setVideoLogLutMode(it.videoLogLutMode)
                cameraController.setVideoBitrate(it.videoBitrate)
                cameraController.setVideoRecordingPath(it.videoRecordingPath, it.videoRecordingTreeUri)
                cameraController.setVideoEnhancedStabilizationStrength(
                    it.videoEnhancedStabilizationStrength
                )
                cameraController.setVideoEnhancedStabilizationLookahead(
                    it.videoEnhancedStabilizationLookahead
                )
                cameraController.setExternalLensStabilizationConfig(
                    it.externalLensStabilizationConfig
                )
                cameraController.setPhotoPreviewStabilizationEnabled(
                    it.photoPreviewStabilizationEnabled
                )
                cameraController.setVideoCodec(it.videoCodec)
                cameraController.setVideoTrue10BitLog(it.videoTrue10BitLogEnabled)
                VideoRenderTiming.globalDiagnosticsEnabled = it.videoPipelineDebugEnabled
                multipleExposureState = multipleExposureState.copy(enabled = it.useMultipleExposure)
                // 同步 Live Photo 设置到相机控制器
                cameraController.setUseLivePhoto(shouldEnableLivePhoto(it))
            }
        }

        // 设置快门音效和震动回调
        cameraController.onPlayShutterSound = {
            if (isShutterSoundEnabled) {
                shutterSoundPlayer.play()
            }
            if (isVibrationEnabled) {
                vibrationHelper.vibrate()
            }
        }

        // 订阅 ContentRepository 的 StateFlow，结合用户自定义排序
        viewModelScope.launch {
            contentRepository.availableLuts.combine(
                userPreferencesRepository.userPreferences.map { it.filterOrder }
            ) { luts, order ->
                sortLutsByUserOrder(luts, order)
            }.collect { sortedLuts ->
                availableLutList = sortedLuts
            }
        }

        viewModelScope.launch {
            contentRepository.availableDcps.collect { dcps ->
                availableDcps = dcps.sortedBy { it.getName() }
            }
        }

        viewModelScope.launch {
            contentRepository.availableRawNoiseProfiles.collect { profiles ->
                availableRawNoiseProfiles = profiles
            }
        }

        viewModelScope.launch {
            contentRepository.availableRawTuningProfiles.collect { profiles ->
                availableRawTuningProfiles = profiles
            }
        }

        viewModelScope.launch {
            contentRepository.availableFrames.combine(
                userPreferencesRepository.userPreferences.map { it.frameOrder }
            ) { frames, order ->
                if (order.isEmpty()) {
                    frames
                } else {
                    val orderMap = order.withIndex().associate { it.value to it.index }
                    frames.sortedBy { orderMap[it.id] ?: Int.MAX_VALUE }
                }
            }.collect { sortedFrames ->
                availableFrameList = sortedFrames
            }
        }

        viewModelScope.launch {
            combine(
                userPreferencesRepository.userPreferences,
                state.map { it.isRawCaptureEnabled }.distinctUntilChanged(),
            ) { prefs, rawCaptureEnabled -> prefs to rawCaptureEnabled }.collectLatest { (prefs, rawCaptureEnabled) ->
                currentBaselineLutConfig = withContext(Dispatchers.IO) {
                    resolvePreviewBaselineLut(prefs, rawCaptureEnabled)
                }
            }
        }

        viewModelScope.launch {
            var lastAdaptiveMeteringEnabled: Boolean? = null
            combine(
                userPreferencesRepository.userPreferences,
                state.map { camera ->
                    Triple(
                        camera.currentCameraId,
                        camera.getCurrentCameraInfo()?.sensorSizeGroup,
                        camera.isMonochromeMode,
                    )
                }.distinctUntilChanged(),
            ) { prefs, (cameraId, sensorGroup, monochromeMode) ->
                prefs.resolveRawAdaptivePreviewSettings(cameraId, sensorGroup, monochromeMode)
            }
                .distinctUntilChanged()
                .collect { settings ->
                    val adaptiveMeteringEnabled = settings.usesMlExposure
                    if (lastAdaptiveMeteringEnabled != adaptiveMeteringEnabled) {
                        lastAdaptiveMeteringEnabled = adaptiveMeteringEnabled
                        cameraController.setRawAdaptiveMeteringEnabled(adaptiveMeteringEnabled)
                    }
                    glSurfaceView?.setAdaptivePreviewSettings(settings)
                }
        }

        viewModelScope.launch {
            combine(
                userPreferencesRepository.userPreferences,
                contentRepository.availableDcps,
                state.map { camera ->
                    Triple(
                        Triple(
                            camera.currentCameraId to camera.getCurrentCameraInfo()?.sensorSizeGroup,
                            camera.isRawMaxEnabled,
                            camera.isRawCaptureEnabled,
                        ),
                        camera.isMonochromeMode,
                        camera.monochromeOpticalFilter to camera.monochromeToneStyle,
                    )
                }.distinctUntilChanged(),
            ) { prefs, dcps, (cameraTriple, isMonochromeMode, monochromeLook) ->
                val (monochromeFilter, monochromeToneStyle) = monochromeLook
                val (lens, isLinearRawCapture, rawCaptureEnabled) = cameraTriple
                val (lensId, sensorSizeGroup) = lens
                val settings = if (!isMonochromeMode && resolvePreviewBaselineTarget(prefs, rawCaptureEnabled) == null) null else {
                    val film = resolveRawSpectralFilmSettings(prefs)
                    val engine = if (isMonochromeMode) RawRenderingEngine.Standard else resolveCaptureRawRenderingEngine(prefs)
                    val tone = resolveCaptureRawToneMappingParameters(
                        userPrefs = prefs,
                        cameraId = lensId,
                        sensorSizeGroup = sensorSizeGroup,
                        monochromeMode = isMonochromeMode,
                        monochromeFilter = monochromeFilter,
                        monochromeToneStyle = monochromeToneStyle,
                    )
                    val effectiveProfileId = if (isMonochromeMode) {
                        null
                    } else {
                        DcpManager.resolveEffectiveProfileId(
                            selectedProfileId = prefs.rawDcpId,
                            toneMappingParameters = tone,
                        )
                    }
                    val effectiveCalibrationId = if (isMonochromeMode) {
                        null
                    } else {
                        prefs.rawCalibrationDcpIdForLens(lensId)
                    }
                    RawEnginePreviewSettings(
                        engine = engine,
                        dcp = dcps.firstOrNull { it.id == effectiveProfileId }
                            ?.takeIf { !isMonochromeMode && engine == RawRenderingEngine.Standard },
                        calibrationDcp = dcps.firstOrNull { it.id == effectiveCalibrationId }
                            ?.takeIf { !isMonochromeMode && engine == RawRenderingEngine.Standard },
                        exposureEv = prefs.rawExposureCompensation,
                        tone = tone,
                        hncsFilmCurve = prefs.rawHncsFilmCurveMode,
                        filmStock = requireNotNull(film.stock), filmPrint = requireNotNull(film.print), filmTuning = film.tuning,
                        fotufilmDocument = resolveRawFotufilmDocument(prefs)
                            ?.takeIf { !isMonochromeMode && engine == RawRenderingEngine.Fotufilm },
                        adjustments = RawEnginePreviewAdjustments(
                            highlights = prefs.rawHighlightsAdjustment,
                            shadows = prefs.rawShadowsAdjustment,
                            blacks = prefs.rawBlackPointCorrection,
                            whites = prefs.rawWhitePointCorrection,
                        ),
                        isLinearRawCapture = isLinearRawCapture,
                    )
                }
                lensId to settings
            }.onEach { (_, settings) -> _currentEnginePreviewSettings.value = settings }
                .map { (lensId, settings) ->
                    lensId to settings?.copy(adjustments = RawEnginePreviewAdjustments.NEUTRAL, isLinearRawCapture = false)
                }
                .distinctUntilChanged()
                .collectLatest { (lensId, selection) ->
                    if (selection == null) {
                        updateYuvEnginePreviewPlan(null)
                        return@collectLatest
                    }
                    if (selection.tone.monochromeMode) {
                        updateYuvEnginePreviewPlan(RawEnginePreviewPlan.monochrome(selection))
                        return@collectLatest
                    }
                    updateYuvEnginePreviewPlan(null)
                    cameraController.yuvEnginePreviewSession.collectLatest { session ->
                        updateYuvEnginePreviewPlan(null)
                        if (session?.lensId == lensId) resolveYuvEnginePreviewPlan(selection, session)
                    }
                }
        }

        // 加载用户偏好设置
        viewModelScope.launch {
            val prefs = userPreferencesRepository.userPreferences.firstOrNull()
            if (prefs != null) {
                cameraController.setRawCaptureFormat(prefs.rawCaptureFormat)
                cameraController.setPhotoPreviewResolutions(prefs.photoPreviewResolutions)
                cameraController.setPhotoCaptureResolutions(prefs.photoCaptureResolutions)
                cameraController.setRawPreviewStream(prefs.rawPreviewStream)
                cameraController.setRawPreviewLensShadingCorrectionEnabled(prefs.rawLensShadingCorrectionEnabled)
                cameraController.setCaptureSettingsRetention(
                    prefs.retainCaptureSettings,
                    prefs.customCaptureSettings,
                )
                // 应用保存的画面比例
                try {
                    val savedAspectRatio = AspectRatio.valueOf(prefs.aspectRatio)
                    cameraController.setAspectRatio(savedAspectRatio)
                } catch (e: IllegalArgumentException) {
                    // 如果保存的值无效，使用默认值
                }
                cameraController.setVideoPipelineSettings(prefs.videoPipelineSettings)
                applyPreferredCaptureMode(prefs)
                cameraController.setVideoResolution(prefs.videoResolution)
                cameraController.setVideoFps(prefs.videoFps)
                cameraController.setVideoAspectRatio(prefs.videoAspectRatio)
                cameraController.setVideoLogProfile(prefs.videoLogProfile)
                cameraController.setVideoLogLutMode(prefs.videoLogLutMode)
                cameraController.setVideoBitrate(prefs.videoBitrate)
                cameraController.setVideoAudioInputId(userPreferencesRepository.latest().videoAudioInputId)
                cameraController.setVideoRecordingPath(prefs.videoRecordingPath, prefs.videoRecordingTreeUri)
                cameraController.setVideoEnhancedStabilizationStrength(
                    prefs.videoEnhancedStabilizationStrength
                )
                cameraController.setVideoEnhancedStabilizationLookahead(
                    prefs.videoEnhancedStabilizationLookahead
                )
                cameraController.setExternalLensStabilizationConfig(
                    prefs.externalLensStabilizationConfig
                )
                cameraController.setVideoTorchEnabled(userPreferencesRepository.latest().videoTorchEnabled)
                cameraController.setVideoLensLockEnabled(userPreferencesRepository.latest().videoLensLockEnabled)
                cameraController.setVideoWhiteBalanceLockEnabled(
                    userPreferencesRepository.latest().videoWhiteBalanceLockEnabled
                )
                cameraController.setVideoCodec(prefs.videoCodec)
                cameraController.setVideoTrue10BitLog(prefs.videoTrue10BitLogEnabled)
                VideoRenderTiming.globalDiagnosticsEnabled = prefs.videoPipelineDebugEnabled
                cameraController.setMeteringMode(prefs.meteringMode)

                // 根据启动时的拍摄模式应用照片 LUT 或独立的视频 LUT。
                resolveLookForMode(prefs, prefs.captureMode)?.let(::applyLut)

                // 应用保存的边框配置
                if (prefs.frameId != null) {
                    currentFrameId = prefs.frameId
                }

                cameraController.setUseMultipleExposure(prefs.useMultipleExposure)
                cameraController.setRawCfaCorrectionModes(prefs.rawCfaCorrectionModes)
                cameraController.setRawPreviewLevelOverrides(resolveRawPreviewLevelOverrides(prefs))
                cameraController.setMultiFrameOutputScale(
                    resolveMultiFrameOutputScale(
                        useJpgMax = prefs.effectiveUseJpgMax,
                        useRawMax = prefs.useRawMax && prefs.useRaw &&
                            !prefs.useMultipleExposure,
                        rawMaxOutputScale = prefs.rawMaxOutputScale,
                        jpgMultiFrameDenoiseOutputScale = prefs.jpgMultiFrameDenoiseOutputScale,
                    )
                )
                cameraController.setJpgMultiFrameDenoiseFrameCount(
                    prefs.jpgMultiFrameDenoiseFrameCount
                )
                cameraController.setRawTuningFrameCounts(prefs.rawTuningConfiguration)
                cameraController.setUseJpgMaxHdrComposition(prefs.useJpgMaxHdrComposition)
                cameraController.setHdrPlusBracketExposureEnabled(
                    prefs.hdrPlusBracketExposureEnabled
                )
                cameraController.setRawProcessingMode(prefs.rawProcessingMode)
                cameraController.setUseLivePhoto(shouldEnableLivePhoto(prefs))
            } else {
                // 如果没有任何偏好设置，使用配置文件中的默认 LUT（第一个）
                val defaultLut = availableLutList.firstOrNull { it.isDefault }
                defaultLut?.let { applyLut(CameraLookSelection(it.id)) }
            }

            syncPreference(::resolveRawPreviewLevelOverrides, cameraController::setRawPreviewLevelOverrides)
            _isInitialized.value = true
            StartupTrace.mark("CameraViewModel.isInitialized set to true")
        }

        // 监听相机状态，用于同步预览渲染参数
        viewModelScope.launch {
            state.collect { currentState ->
                if (currentState.captureMode == CaptureMode.VIDEO) {
                    validateAndCancelNonMatchingVideoLut(currentState.videoConfig.logProfile)
                }
                glSurfaceView?.let { view ->
                    view.setVideoLogProfile(currentState.videoConfig.logProfile)
                    view.setAutoFocus(currentState.isAutoFocus)
                }
            }
        }

        StartupTrace.mark("CameraViewModel.init end")
    }

    fun dismissEnhancedStabilizationUnavailableDialog() {
        showEnhancedStabilizationUnavailableDialog = false
    }

    fun getAvailableRawLutList(context: Context, logCurve: TransferCurve): List<String> {
        try {
            val files = logCurve.rawFolder?.let { context.assets.list(it) }
            return files?.filter { it.endsWith(".plut") }?.toList() ?: emptyList()
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to list raw luts", e)
        }
        return emptyList()
    }

    fun setRawDcpId(dcpId: String?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(
                    rawDcpId = SettingValue(dcpId),
                    rawProfileToneMapMode = dcpId?.let {
                        SettingValue(RawProfileToneMapMode.Profile)
                    },
                )
            )
        }
    }

    fun setRawDcpIdsByLens(rawDcpIdsByLens: Map<String, String?>) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(
                    rawDcpIdsByLens = SettingValue(rawDcpIdsByLens),
                    rawProfileToneMapMode = if (rawDcpIdsByLens.values.any { it != null }) {
                        SettingValue(RawProfileToneMapMode.Profile)
                    } else {
                        null
                    },
                )
            )
        }
    }

    fun setRawCalibrationDcpId(dcpId: String?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(
                    rawCalibrationDcpId = SettingValue(dcpId),
                )
            )
        }
    }

    fun setRawCalibrationDcpIdsByLens(rawCalibrationDcpIdsByLens: Map<String, String?>) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(
                    rawCalibrationDcpIdsByLens = SettingValue(rawCalibrationDcpIdsByLens),
                )
            )
        }
    }

    fun setRawHncsFilmCurveMode(mode: HncsFilmCurveMode) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(rawHncsFilmCurveMode = SettingValue(mode))
            )
        }
    }

    fun setRawBaselineLutId(lutId: String?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(rawBaselineLutId = SettingValue(lutId))
            )
        }
    }
    fun setRawColorEngine(engine: RawRenderingEngine) {
        viewModelScope.launch {
            val prefs = userPreferencesRepository.userPreferences.first()
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(
                    rawRenderingEngine = SettingValue(engine),
                    rawSpectralFilmStock = if (engine == RawRenderingEngine.Spektrafilm && prefs.rawSpectralFilmStock == null) {
                        SettingValue("kodak_portra_400")
                    } else {
                        null
                    },
                    rawSpectralFilmPrint = if (engine == RawRenderingEngine.Spektrafilm && prefs.rawSpectralFilmPrint == null) {
                        SettingValue("kodak_portra_endura")
                    } else {
                        null
                    },
                    rawFotufilmDocument = if (
                        engine == RawRenderingEngine.Fotufilm &&
                        FotufilmDocumentStorage.decode(prefs.rawFotufilmDocument, "preferences") == null
                    ) {
                        SettingValue(FotufilmDocumentStorage.defaultDocument())
                    } else {
                        null
                    }
                )
            )
        }
    }
    fun setRawSpectralFilmStock(stock: String?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(rawSpectralFilmStock = SettingValue(stock))
            )
        }
    }
    fun setRawSpectralFilmPrint(print: String?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(rawSpectralFilmPrint = SettingValue(print))
            )
        }
    }
    fun setRawFotufilmDocument(document: FotufilmDocument?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(rawFotufilmDocument = SettingValue(document))
            )
        }
    }
    fun setRawSpectralFilmSelection(selection: SpectralFilmSelection?) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(
                    rawSpectralFilmStock = SettingValue(selection?.id),
                    rawSpectralFilmTuning = selection?.normalized(),
                )
            )
        }
    }

    fun setRawDngMetadataCorrections(
        cameraId: String,
        corrections: IszRawDngMetadataCorrections
    ) {
        viewModelScope.launch {
            userPreferencesRepository.update { putRawDngMetadataCorrections(cameraId, corrections) }
        }
    }
    fun setRawBlackLevelMode(mode: String) {
        val cameraId = state.value.currentCameraId
        viewModelScope.launch {
            userPreferencesRepository.update { rawBlackLevelModes = rawBlackLevelModes + (cameraId to mode) }
        }
    }
    fun setRawCustomBlackLevel(value: Float) {
        val cameraId = state.value.currentCameraId
        viewModelScope.launch {
            userPreferencesRepository.update { rawCustomBlackLevels = rawCustomBlackLevels + (cameraId to value) }
        }
    }
    fun setRawWhiteLevelMode(mode: String) {
        val cameraId = state.value.currentCameraId
        viewModelScope.launch {
            userPreferencesRepository.update { rawWhiteLevelModes = rawWhiteLevelModes + (cameraId to mode) }
        }
    }
    fun setRawCustomWhiteLevel(value: Float) {
        val cameraId = state.value.currentCameraId
        viewModelScope.launch {
            userPreferencesRepository.update { rawCustomWhiteLevels = rawCustomWhiteLevels + (cameraId to value) }
        }
    }
    fun setRawCfaCorrectionMode(mode: String) {
        val cameraId = state.value.currentCameraId
        viewModelScope.launch {
            userPreferencesRepository.update { rawCfaCorrectionModes = rawCfaCorrectionModes + (cameraId to mode) }
        }
    }
    fun importRawDcp(uri: Uri, targetRole: DcpRole = DcpRole.PROFILE, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = contentRepository.getCustomImportManager().importDcp(uri, targetRole = targetRole) != null
            if (success) {
                contentRepository.refreshCustomContent()
            }
            onComplete(success)
        }
    }

    fun importRawDcps(
        uris: List<Uri>,
        targetRole: DcpRole = DcpRole.PROFILE,
        onComplete: (importedDcps: List<DcpInfo>, failedCount: Int) -> Unit,
    ) {
        viewModelScope.launch {
            val importedIds = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    contentRepository.getCustomImportManager().importDcp(uri, targetRole = targetRole)
                }
            }
            val importedDcps = if (importedIds.isNotEmpty()) {
                contentRepository.refreshCustomContent()
                val dcpById = contentRepository.getAvailableDcps().associateBy { it.id }
                importedIds.mapNotNull { dcpById[it] }
            } else {
                emptyList()
            }
            onComplete(importedDcps, uris.size - importedDcps.size)
        }
    }

    fun deleteRawDcp(dcpId: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                contentRepository.getCustomImportManager().deleteCustomDcp(dcpId)
            }
            if (success) {
                userPreferencesRepository.update {
                    if (rawDcpId == dcpId) rawDcpId = null
                    rawDcpIdsByLens = rawDcpIdsByLens.filterValues { it != dcpId }
                    if (rawCalibrationDcpId == dcpId) rawCalibrationDcpId = null
                    rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens.filterValues { it != dcpId }
                }
                contentRepository.refreshCustomContent()
            }
            onComplete(success)
        }
    }

    fun importRawNoiseProfiles(
        uris: List<Uri>,
        onComplete: (importedProfiles: List<RawNoiseProfileInfo>, failedCount: Int) -> Unit,
    ) {
        viewModelScope.launch {
            val importedIds = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    contentRepository.getCustomImportManager().importRawNoiseProfile(uri)
                }
            }
            val importedProfiles = if (importedIds.isNotEmpty()) {
                contentRepository.refreshCustomContent()
                val profilesById = contentRepository.getAvailableRawNoiseProfiles().associateBy { it.id }
                importedIds.mapNotNull(profilesById::get)
            } else {
                emptyList()
            }
            onComplete(importedProfiles, uris.size - importedProfiles.size)
        }
    }

    fun deleteRawNoiseProfile(profileId: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                contentRepository.getCustomImportManager().deleteCustomRawNoiseProfile(profileId)
            }
            if (success) {
                userPreferencesRepository.update {
                    if (rawNoiseProfileId == profileId) rawNoiseProfileId = RawNoiseProfileManager.DEFAULT_PROFILE_ID
                    rawNoiseProfileIdsByLens = rawNoiseProfileIdsByLens.filterValues { it != profileId }
                }
                contentRepository.refreshCustomContent()
            }
            onComplete(success)
        }
    }

    fun selectRawTuningProfile(profileId: String, onComplete: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val success = try {
                val configuration = withContext(Dispatchers.IO) {
                    if (RawTuningProfileManager.isBuiltInProfileId(profileId)) {
                        RawTuningConfiguration.reloadBundled(getApplication<Application>().applicationContext)
                    }
                    contentRepository.rawTuningProfileManager.loadConfiguration(profileId)
                }
                if (configuration != null) {
                    userPreferencesRepository.update { applyRawTuningProfile(profileId, configuration) }
                }
                configuration != null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                PLog.w(TAG, "Failed to apply RAW tuning profile $profileId", error)
                false
            }
            onComplete(success)
        }
    }

    fun importRawTuningProfiles(
        uris: List<Uri>,
        onComplete: (importedProfiles: List<RawTuningProfileInfo>, failedCount: Int, hasMissingNoiseProfiles: Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            val results = withContext(Dispatchers.IO) {
                val availableNoiseIds = contentRepository.rawNoiseProfileManager
                    .getAvailableProfiles()
                    .mapTo(mutableSetOf()) { it.id }
                uris.mapNotNull { uri ->
                    runCatching {
                        contentRepository.rawTuningProfileManager.importProfile(uri, availableNoiseIds)
                    }.onFailure { error ->
                        PLog.w(TAG, "RAW tuning import failed for $uri", error)
                    }.getOrNull()
                }
            }
            if (results.isNotEmpty()) {
                val latest = results.last()
                userPreferencesRepository.update {
                    applyRawTuningProfile(latest.profile.id, latest.configuration)
                }
                contentRepository.refreshRawTuningProfiles()
            }
            onComplete(
                results.map { it.profile },
                uris.size - results.size,
                results.any { it.hasMissingNoiseProfiles },
            )
        }
    }

    fun renameRawTuningProfile(profileId: String, newName: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                contentRepository.rawTuningProfileManager.renameProfile(profileId, newName)
            }
            if (success) {
                contentRepository.refreshRawTuningProfiles()
            }
            onComplete(success)
        }
    }

    fun deleteRawTuningProfile(profileId: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                contentRepository.rawTuningProfileManager.deleteProfile(profileId)
            }
            if (success) {
                userPreferencesRepository.update {
                    if (rawTuningProfileId == profileId) {
                        RawTuningConfiguration.reloadBundled(getApplication<Application>().applicationContext)
                        resetRawTuning()
                    }
                }
                contentRepository.refreshRawTuningProfiles()
            }
            onComplete(success)
        }
    }

    fun exportRawTuningProfile(profileId: String, outputUri: Uri, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    val prefs = userPreferencesRepository.latest()
                    val document = checkNotNull(
                        contentRepository.rawTuningProfileManager.buildExportJson(
                            profileId = profileId,
                            activeProfileId = prefs.rawTuningProfileId,
                            activeConfiguration = prefs.rawTuningConfiguration,
                        )
                    ) { "RAW tuning profile unavailable for export: $profileId" }
                    checkNotNull(
                        getApplication<Application>().contentResolver.openOutputStream(outputUri, "wt")
                    ).bufferedWriter(Charsets.UTF_8).use { writer ->
                        writer.write(document)
                    }
                    true
                }.onFailure { error ->
                    PLog.w(TAG, "RAW tuning export failed for $profileId", error)
                }.getOrDefault(false)
            }
            onComplete(success)
        }
    }

    /**
     * 打开相机（Camera2 接口）
     */
    fun openCamera(surfaceTexture: SurfaceTexture) {
        PLog.d(TAG, "openCamera")
        if (!cameraScreenResumed) {
            currentSurfaceTexture = surfaceTexture
            PLog.d(TAG, "Deferring camera open while camera screen is paused")
            return
        }
        if (currentSurfaceTexture === surfaceTexture && (state.value.isPreviewActive || cameraOpenInFlight)) {
            PLog.d(
                TAG,
                "openCamera skipped: same SurfaceTexture active=${state.value.isPreviewActive}, inFlight=$cameraOpenInFlight"
            )
            return
        }
        currentSurfaceTexture = surfaceTexture
        requestCameraOpen(surfaceTexture)
    }

    private fun requestCameraOpen(
        surfaceTexture: SurfaceTexture,
        preserveVideoRecording: Boolean = false,
    ) {
        if (!cameraScreenResumed) return
        cameraReopenJob?.cancel()
        cameraOpenInFlight = true
        cameraReopenJob = viewModelScope.launch {
            isInitialized.first { it }
            if (!cameraScreenResumed || currentSurfaceTexture !== surfaceTexture) return@launch
            syncVendorCaptureSettingsToController()
            cameraNeedsResume = false
            cameraController.openCamera(
                surfaceTexture = surfaceTexture,
                preserveVideoRecording = preserveVideoRecording,
            )
        }
    }

    suspend fun prepareCamera(): Boolean {
        if (!cameraController.prepareCameras()) return false
        if (!hasAppliedDefaultFocalLength) {
            if (cameraController.state.value.captureMode == CaptureMode.PORTRAIT) {
                syncVisibleZoomRatio()
            } else {
                val defaultFocalLength = userPreferencesRepository.latest().defaultFocalLength
                if (defaultFocalLength != 0f) {
                    applyStartupDefaultFocalLength(defaultFocalLength)
                }
            }
            hasAppliedDefaultFocalLength = true
        }
        return cameraController.preparePreviewSize()
    }

    /**
     * 关闭相机
     */
    fun closeCamera(surfaceTexture: SurfaceTexture? = null) {
        if (surfaceTexture != null && currentSurfaceTexture !== surfaceTexture) {
            PLog.d(
                TAG,
                "closeCamera skipped: stale SurfaceTexture destroyed=" +
                        "${System.identityHashCode(surfaceTexture)}, current=" +
                        "${currentSurfaceTexture?.let { System.identityHashCode(it) }}"
            )
            return
        }
        cameraReopenJob?.cancel()
        cameraOpenInFlight = false
        currentSurfaceTexture = null
        cameraController.closeCamera(expectedSurfaceTexture = surfaceTexture)
    }

    private fun scheduleCameraListRefreshAfterError(errorCode: Int) {
        val shouldRefreshCameraList = when (errorCode) {
            CameraDevice.StateCallback.ERROR_CAMERA_DEVICE,
            CameraDevice.StateCallback.ERROR_CAMERA_SERVICE,
            Camera2Controller.ERROR_CAMERA_OPEN_FAILED,
            Camera2Controller.ERROR_CAMERA_CHARACTERISTICS_UNAVAILABLE -> true

            else -> false
        }
        if (!shouldRefreshCameraList) return

        cameraErrorRecoveryJob?.cancel()
        cameraErrorRecoveryJob = viewModelScope.launch {
            delay(800)
            cameraController.refreshCameraList()
        }
    }

    private suspend fun prewarmCapturePipeline() {
        val prefs = userPreferencesRepository.userPreferences.firstOrNull()
            ?: return
        val currentState = state.value
        val captureSize = currentState.currentCaptureSize
        val rawCaptureEnabled = prefs.useRaw
        supervisorScope {
            val dcpPrewarmJob = if (rawCaptureEnabled) {
                async {
                    runCatching {
                        prewarmRawDcp(prefs.rawDcpId)
                        prewarmRawDcp(prefs.rawCalibrationDcpIdForLens(currentState.currentCameraId))
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        PLog.w(TAG, "RAW DCP prewarm failed", error)
                    }
                }
            } else {
                null
            }

            // Keep the two GL warmups sequential. They use independent contexts but still
            // share one GPU with preview, so running both at once only increases contention.
            if (rawCaptureEnabled) {
                runCatching {
                    RawDemosaicProcessor.getInstance().prewarmCapturePipeline(
                        getApplication<Application>().applicationContext,
                        prefs.rawRenderingEngine,
                        captureWidth = captureSize.width,
                        captureHeight = captureSize.height,
                    )
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    PLog.w(TAG, "RAW capture pipeline prewarm failed", error)
                }
            }
            currentCoroutineContext().ensureActive()
            runCatching {
                contentRepository.imageProcessor.prewarmCapturePipeline()
            }.onFailure { error ->
                if (error is CancellationException) throw error
                PLog.w(TAG, "LUT capture pipeline prewarm failed", error)
            }
            dcpPrewarmJob?.await()
        }
    }

    fun onFirstPreviewFrame() {
        if (startupPrewarmAttempted) return
        startupPrewarmAttempted = true
        startupPrewarmJob = viewModelScope.launch {
            delay(FIRST_PREVIEW_PREWARM_GRACE_MS)
            val appContext = getApplication<Application>().applicationContext
            val currentState = state.value
            if (
                !currentState.isPreviewActive ||
                !currentState.captureMode.isPhoto ||
                currentState.isCapturing
            ) {
                PLog.d(
                    TAG,
                    "Skip startup capture prewarm: preview=${currentState.isPreviewActive} " +
                        "mode=${currentState.captureMode} " +
                        "capturing=${currentState.isCapturing}",
                )
                return@launch
            }
            if (!isStartupCapturePrewarmAllowed(appContext)) return@launch
            prewarmCapturePipeline()
        }
    }

    private fun isStartupCapturePrewarmAllowed(context: Context): Boolean {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val powerManager = context.getSystemService(PowerManager::class.java)
        val constrainedMemory = activityManager?.let {
            it.isLowRamDevice || it.memoryClass < MIN_PREWARM_MEMORY_CLASS_MB
        } ?: true
        val powerSave = powerManager?.isPowerSaveMode ?: true
        val thermalStatus = powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        val thermallyConstrained = thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
        val allowed = !constrainedMemory && !powerSave && !thermallyConstrained
        if (!allowed) {
            PLog.d(
                TAG,
                "Skip startup capture prewarm: lowMemory=$constrainedMemory " +
                    "memoryClass=${activityManager?.memoryClass}MB powerSave=$powerSave " +
                    "thermalStatus=$thermalStatus",
            )
        }
        return allowed
    }

    private suspend fun prewarmRawDcp(dcpId: String?) = withContext(Dispatchers.IO) {
        val dcpInfo = dcpId?.let { id ->
            contentRepository.getAvailableDcps().firstOrNull { it.id == id }
        } ?: return@withContext
        DcpProfileParser.prewarm(getApplication<Application>(), dcpInfo)
    }

    /**
     * 检查相机状态并在必要时恢复
     */
    fun pauseCameraScreen() {
        cameraScreenResumed = false
        cameraNeedsResume = true
        cameraReopenJob?.cancel()
        cameraOpenInFlight = false
        // Keep the texture identity for a retained GL surface, but release the Camera2 device.
        // A texture replacement on resume will supersede it through openCamera().
        PLog.i(TAG, "Camera screen paused: releasing Camera2 device")
        cameraController.closeCamera()
    }

    fun checkAndRecoverCamera() {
        cameraScreenResumed = true
        if (!state.value.isPreviewActive) {
            resetExposureCompensationForCameraRestart()
        }

        // 如果有保存的 SurfaceTexture，重新打开相机
        currentSurfaceTexture?.let { texture ->
            if ((cameraNeedsResume || !state.value.isPreviewActive) && !cameraOpenInFlight) {
                PLog.i(TAG, "Camera screen resumed: reopening Camera2 device")
                requestCameraOpen(texture)
            } else {
                PLog.d(
                    TAG,
                    "checkAndRecoverCamera skipped: active=${state.value.isPreviewActive}, inFlight=$cameraOpenInFlight"
                )
            }
        }
        restorePreviewLutAfterResume()
    }

    private fun resetExposureCompensationForCameraRestart() {
        if (cameraController.retainCaptureSettingsEnabled) return
        if (state.value.exposureCompensation == 0) return
        PLog.d(TAG, "Reset exposure compensation for camera restart")
        cameraController.setExposureCompensation(0)
    }

    private fun updateYuvEnginePreviewPlan(plan: RawEnginePreviewPlan?) {
        if (yuvEnginePreviewPlan === plan) return
        yuvEnginePreviewPlan = plan
        glSurfaceView?.setYuvEnginePreview(plan)
    }

    private suspend fun resolveYuvEnginePreviewPlan(
        settings: RawEnginePreviewSettings,
        session: Camera2Controller.YuvEnginePreviewSession,
    ) {
        try {
            val resolver = withContext(Dispatchers.IO) { RawEnginePreviewResolver(getApplication(), settings) }
            var lastFailure: String? = null
            suspend fun resolve(source: RawEnginePreviewSource?) {
                val result = withContext(Dispatchers.Default) { runCatching { resolver.resolve(source) } }
                if (cameraController.yuvEnginePreviewSession.value !== session ||
                    state.value.currentCameraId != session.lensId ||
                    (resolver.needsCameraMetadata && source?.cameraId != session.source.value?.cameraId)
                ) return
                updateYuvEnginePreviewPlan(result.getOrNull())
                val error = result.exceptionOrNull()
                if (error != null && lastFailure != error.message) {
                    PLog.e(TAG, "YUV engine preview ${settings.engine} rejected", error)
                }
                lastFailure = error?.message
            }

            if (resolver.needsCameraMetadata) {
                // StateFlow conflates frame metadata while resolving so Auto WB changes cannot starve plan generation.
                session.source.map { if (settings.engine.isLumix) it else it?.copy(iso = 100) }
                    .distinctUntilChanged().collect { resolve(it) }
            } else {
                resolve(null)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PLog.e(TAG, "Unable to prepare ${settings.engine} YUV preview", error)
        }
    }

    private fun restorePreviewLutAfterResume() {
        updateLut(reload = true)
        val cameraState = state.value
        val look = currentLutLook.value
        val isMonochrome = cameraState.isMonochromeMode
        glSurfaceView?.let { view ->
            view.setEnginePreview(currentEnginePreviewSettings.value)
            view.setYuvEnginePreview(yuvEnginePreviewPlan)
            view.setCameraPreviewLooks(
                baselineLut = if (isMonochrome) null else currentBaselineLutConfig,
                baselineRecipe = if (isMonochrome) ColorRecipeParams() else currentBaselineRecipeParams.value,
                creativeLut = if (isMonochrome) null else look.config,
                creativeRecipe = if (isMonochrome) {
                    ColorRecipeParams(
                        clarity = cameraState.monochromeClarity,
                        filmGrain = cameraState.monochromeGrain,
                    )
                } else {
                    look.recipe
                },
            )
            view.setVideoLogProfile(cameraState.videoConfig.logProfile)
            view.restoreRenderStateAfterResume()
        }
    }

    private suspend fun buildPhotoMetadata(
        width: Int,
        height: Int,
        captureInfo: CaptureInfo,
        sharpeningValue: Float = 0f,
        noiseReductionValue: Float = 0f,
        chromaNoiseReductionValue: Float = 0f,
        captureMode: String? = null,
        multipleExposureFrameCount: Int? = null,
        baselineTarget: BaselineColorCorrectionTarget? = null,
        settings: CaptureSettingsSnapshot = snapshotCaptureSettings(),
    ): MediaMetadata {
        val lutIdToSave = settings.lutId
        val aspectRatio = settings.state.aspectRatio
        val frameIdToSave = settings.frameId
        val currentCameraId = settings.cameraId

        val sensorOrientation = settings.sensorOrientation
        val lensFacing = settings.lensFacing
        val deviceRotation = settings.deviceRotation
        val baseRotation = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation - deviceRotation + 360) % 360
        } else {
            (sensorOrientation + deviceRotation) % 360
        }

        val userPrefs: UserPreferences? = settings.preferences
        val orientationOffset = settings.photoOrientationOffset(captureInfo)
        val rotation = (baseRotation + orientationOffset) % 360
        val shouldMirror = lensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
            settings.preferences.mirrorFrontCamera

        val isMonochrome = settings.state.isMonochromeMode
        val monochromeFilter = settings.state.monochromeOpticalFilter
        val monochromeToneStyle = settings.state.monochromeToneStyle
        val rawToneMappingParameters = resolveCaptureRawToneMappingParameters(
            userPrefs = userPrefs,
            cameraId = currentCameraId,
            sensorSizeGroup = settings.sensorSizeGroup,
            monochromeMode = isMonochrome,
            monochromeFilter = monochromeFilter,
            monochromeToneStyle = monochromeToneStyle,
        )
        val defaultHdrEffectEnabled = defaultHdrEffectEnabled(
            hasEmbeddedGainmap = false,
            userPrefs = userPrefs,
        )
        val baselineMetadata = if (isMonochrome) null else resolveBaselineMetadata(
            target = baselineTarget,
            userPrefs = userPrefs,
        )
        val effectiveRawAutoExposure = resolveEffectiveRawAutoExposure(
            userPrefs = userPrefs,
            adaptiveExposureMode = rawToneMappingParameters.adaptiveExposureMode,
            monochromeMode = isMonochrome,
        )

        val spectralFilmSettings = resolveRawSpectralFilmSettings(userPrefs)
        val baseProperties = rawProcessingMetadataProperties(userPrefs)
        val mergedProperties = if (isMonochrome) {
            baseProperties + mapOf(
                MonochromeConfig.CUSTOM_PROPERTY_FILTER to monochromeFilter.id,
                MonochromeConfig.CUSTOM_PROPERTY_CURVE to monochromeToneStyle.id,
            )
        } else {
            baseProperties
        }

        return MediaMetadata(
            lutId = if (isMonochrome) null else lutIdToSave,
            frameId = frameIdToSave,
            colorRecipeParams = settings.recipe,
            photoColorRecipeEdits = settings.photoColorRecipeEdits,
            baselineTarget = baselineMetadata?.first,
            baselineLutId = baselineMetadata?.second,
            baselineColorRecipeParams = baselineMetadata?.third,
            sharpening = sharpeningValue,
            noiseReduction = if (isMonochrome) 0f else noiseReductionValue,
            chromaNoiseReduction = if (isMonochrome) 0f else chromaNoiseReductionValue,
            captureNoiseReductionLevel = settings.state.photoNoiseReductionLevel,
            rawDcpId = if (isMonochrome) null else userPrefs?.rawDcpId,
            rawCalibrationDcpId = if (isMonochrome) null else userPrefs?.rawCalibrationDcpIdForLens(currentCameraId),
            rawHncsProfileId = userPrefs?.rawHncsProfileId,
            rawHncsRenderIntent = userPrefs?.rawHncsRenderIntent
                ?: HncsRenderIntent.Standard,
            rawHncsFilmCurveMode = userPrefs?.rawHncsFilmCurveMode
                ?: HncsFilmCurveMode.Standard,
            rawExposureCompensation = userPrefs?.rawExposureCompensation ?: 0f,
            rawAutoExposure = effectiveRawAutoExposure,
            rawMeteringMode = userPrefs?.meteringMode ?: MeteringMode.SYSTEM_DEFAULT,
            customProperties = mergedProperties,
            rawHighlightsAdjustment = userPrefs?.rawHighlightsAdjustment ?: 0f,
            rawShadowsAdjustment = userPrefs?.rawShadowsAdjustment ?: 0f,
            rawBlackPointCorrection = userPrefs?.rawBlackPointCorrection ?: 0f,
            rawWhitePointCorrection = userPrefs?.rawWhitePointCorrection ?: 0f,
            rawLensShadingCorrectionEnabled = userPreferencesRepository.latest().rawLensShadingCorrectionEnabled,
            rawBlackLevelMode = userPrefs?.rawBlackLevelModes?.get(currentCameraId) ?: "Default",
            rawCustomBlackLevel = userPrefs?.rawCustomBlackLevels?.get(currentCameraId) ?: 0f,
            rawWhiteLevelMode = userPrefs?.rawWhiteLevelModes?.get(currentCameraId)
                ?: RawWhiteLevelCorrection.MODE_DEFAULT,
            rawCustomWhiteLevel = userPrefs?.rawCustomWhiteLevels?.get(currentCameraId) ?: 0f,
            rawCfaCorrectionMode = userPrefs?.rawCfaCorrectionModes?.get(currentCameraId) ?: RawCfaCorrection.MODE_DEFAULT,
            cameraId = currentCameraId,
            rawBlackBorderCrop = settings.blackBorderCrop,
            rawRenderingEngine = resolveCaptureRawRenderingEngine(userPrefs),
            rawToneMappingParameters = rawToneMappingParameters,
            rawOutputUpscaleMode = RawOutputUpscaleMode.LANCZOS3,
            spectralFilmStock = spectralFilmSettings.stock,
            spectralFilmPrint = spectralFilmSettings.print,
            spectralFilmParameters = spectralFilmSettings.tuning.encodeParameters(),
            fotufilmDocument = resolveRawFotufilmDocument(userPrefs)?.toJson(),
            width = width,
            height = height,
            ratio = aspectRatio,
            rotation = rotation,
            deviceModel = DeviceUtil.model,
            brand = captureInfo.make,
            dateTaken = captureInfo.captureTime,
            latitude = captureInfo.latitude,
            longitude = captureInfo.longitude,
            altitude = captureInfo.altitude,
            iso = captureInfo.iso,
            shutterSpeed = captureInfo.formatExposureTime(),
            focalLength = captureInfo.formatFocalLength(),
            focalLength35mm = captureInfo.formatFocalLength35mm(),
            aperture = captureInfo.formatAperture(),
            exposureBias = settings.state.exposureBias,
            droMode = settings.preferences.droMode,
            isMirrored = shouldMirror,
            colorSpace = captureInfo.colorSpace,
            computationalAperture = settings.computationalAperture,
            computationalBokehStyle = settings.preferences.defaultBokehStyle.persistedName,
            computationalDepthModel = settings.computationalDepthModel?.await(),
            focusPointX = settings.state.focusPoint?.first,
            focusPointY = settings.state.focusPoint?.second,
            manualHdrEffectEnabled = defaultHdrEffectEnabled,
            captureMode = if (isMonochrome) MonochromeConfig.CAPTURE_MODE_ID else captureMode,
            multipleExposureFrameCount = multipleExposureFrameCount
        )
    }

    private fun resolveRawSpectralFilmSettings(
        userPrefs: UserPreferences?
    ): RawSpectralFilmSettings {
        val stock = userPrefs?.rawSpectralFilmStock ?: "kodak_portra_400"
        return RawSpectralFilmSettings(
            stock = stock,
            print = userPrefs?.rawSpectralFilmPrint ?: "kodak_portra_endura",
            tuning = (userPrefs?.rawSpectralFilmTuningsByStock?.get(stock) ?: SpectralFilmTuning.DEFAULT).normalized()
        )
    }

    /**
     * The Fotufilm document a capture records: the stored one, else the default film when the
     * capture renders with Fotufilm (as [resolveRawSpectralFilmSettings] supplies a default stock).
     */
    private fun resolveRawFotufilmDocument(userPrefs: UserPreferences?): FotufilmDocument? {
        return FotufilmDocumentStorage.decode(userPrefs?.rawFotufilmDocument, "preferences")
            ?: if (resolveCaptureRawRenderingEngine(userPrefs) == RawRenderingEngine.Fotufilm) {
                FotufilmDocumentStorage.defaultDocument()
            } else {
                null
            }
    }

    private fun resolvePreviewBaselineLut(userPrefs: UserPreferences, rawCaptureEnabled: Boolean): LutConfig? {
        val baselineLutId = userPrefs.rawBaselineLutId
            .takeIf { resolvePreviewBaselineTarget(userPrefs, rawCaptureEnabled) != null }
        return baselineLutId?.let { contentRepository.lutManager.loadLut(it) }
    }

    private suspend fun resolveBaselineMetadata(
        target: BaselineColorCorrectionTarget?,
        userPrefs: UserPreferences? = null
    ): Triple<BaselineColorCorrectionTarget, String, ColorRecipeParams>? {
        if (target != BaselineColorCorrectionTarget.RAW) return null
        val preferences = userPrefs ?: userPreferencesRepository.userPreferences.firstOrNull() ?: return null
        val baselineLutId = preferences.rawBaselineLutId ?: return null
        val params = contentRepository.lutManager.loadColorRecipeParams(baselineLutId, target)
        return Triple(target, baselineLutId, params)
    }

    private fun isRawCaptureFormat(format: Int): Boolean {
        return when (format) {
            ImageFormat.RAW_SENSOR,
            ImageFormat.RAW10,
            ImageFormat.RAW12 -> true
            else -> false
        }
    }

    private fun currentRawBlackBorderCrop(): RawBlackBorderCrop {
        val cameraInfo = state.value.getCurrentCameraInfo() ?: return RawBlackBorderCrop()
        return cameraInfo.rawBlackBorderCrop.takeIf { cameraInfo.isVirtualIszLens }
            ?: RawBlackBorderCrop()
    }

    private fun defaultHdrEffectEnabled(
        hasEmbeddedGainmap: Boolean,
        userPrefs: UserPreferences?,
    ): Boolean {
        if (hasEmbeddedGainmap) return true
        return userPrefs?.ultraHdrGainMapEnabled ?: false
    }

    fun setUseMultipleExposure(enabled: Boolean) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(useMultipleExposure = SettingValue(enabled))
            )
            if (enabled) {
                userPreferencesRepository.update { useLivePhoto = false }
                cameraController.setUseLivePhoto(false)
            }
        }
    }

    private fun normalizeMultipleExposureOpacity(opacity: Float): Float {
        val clamped = opacity.coerceIn(MULTIPLE_EXPOSURE_MIN_OPACITY, MULTIPLE_EXPOSURE_MAX_OPACITY)
        return (clamped * 100f).roundToInt() / 100f
    }

    fun setMultipleExposureFrameOpacity(frameIndex: Int, opacity: Float) {
        val currentState = multipleExposureState
        if (currentState.isProcessing) return
        val normalized = normalizeMultipleExposureOpacity(opacity)
        var changed = false
        val updatedFrames = currentState.frames.map { frame ->
            if (frame.index == frameIndex) {
                if (abs(frame.opacity - normalized) > 0.001f) {
                    changed = true
                    frame.copy(opacity = normalized)
                } else {
                    frame
                }
            } else {
                frame
            }
        }
        if (!changed) return
        multipleExposureState = currentState.copy(frames = updatedFrames)
        val sessionId = currentState.sessionId ?: return
        if (updatedFrames.size >= 2) {
            scheduleMultipleExposurePreviewRefresh(
                sessionId = sessionId,
                frames = updatedFrames,
                debounceMs = 32L
            )
        }
    }

    fun setMultipleExposureNextFrameOpacity(opacity: Float) {
        val currentState = multipleExposureState
        if (currentState.isProcessing) return
        val normalized = normalizeMultipleExposureOpacity(opacity)
        if (abs(currentState.nextFrameOpacity - normalized) <= 0.001f) return
        multipleExposureState = currentState.copy(nextFrameOpacity = normalized)
    }

    fun resetMultipleExposureOpacities() {
        val currentState = multipleExposureState
        if (currentState.isProcessing || !currentState.hasCustomOpacity) return
        val resetFrames = currentState.frames.map { it.copy(opacity = MULTIPLE_EXPOSURE_MAX_OPACITY) }
        multipleExposureState = currentState.copy(
            frames = resetFrames,
            nextFrameOpacity = MULTIPLE_EXPOSURE_MAX_OPACITY
        )
        val sessionId = currentState.sessionId ?: return
        if (resetFrames.size >= 2) {
            scheduleMultipleExposurePreviewRefresh(
                sessionId = sessionId,
                frames = resetFrames,
                debounceMs = 0L
            )
        }
    }

    fun cancelMultipleExposureSession() {
        multipleExposurePreviewJob?.cancel()
        multipleExposurePreviewJob = null
        multipleExposureState.sessionId?.let { sessionId ->
            GalleryManager.clearMultipleExposureSession(getApplication(), sessionId)
        }
        multipleExposureMetadata = null
        multipleExposureState = multipleExposureState.copy(
            sessionId = null,
            capturedCount = 0,
            frames = emptyList(),
            nextFrameOpacity = MULTIPLE_EXPOSURE_MAX_OPACITY,
            isProcessing = false,
            previewBitmap = null
        )
    }

    fun undoLastMultipleExposureFrame() {
        val sessionId = multipleExposureState.sessionId ?: return
        if (multipleExposureState.isProcessing || multipleExposureState.capturedCount <= 0) return
        multipleExposureState = multipleExposureState.copy(isProcessing = true)
        CaptureProcessingQueue.enqueue(emptyList()) {
            val context = getApplication<Application>()
            if (multipleExposureState.sessionId != sessionId) {
                return@enqueue
            }
            if (!GalleryManager.removeLastMultipleExposureFrame(context, sessionId)) {
                multipleExposureState = multipleExposureState.copy(isProcessing = false)
                return@enqueue
            }
            refreshMultipleExposurePreview(sessionId).join()
        }
    }

    fun finishMultipleExposureSession() {
        if (!multipleExposureState.canFinish) return
        val captureId = _capturedThumbnail.value?.captureId
        multipleExposureState = multipleExposureState.copy(isProcessing = true)
        CaptureProcessingQueue.enqueue(emptyList()) {
            finishMultipleExposureSessionNow { photoId ->
                _capturedThumbnail.update { current ->
                    if (current?.captureId == captureId) {
                        current?.copy(savedPhotoId = photoId, processingFinished = true)
                    } else current
                }
            }
        }
    }

    private suspend fun finishMultipleExposureSessionNow(onSaved: (String) -> Unit) {
        val sessionId = multipleExposureState.sessionId ?: return
        val baseMetadata = multipleExposureMetadata ?: return
        withContext(Dispatchers.IO) {
            multipleExposureState = multipleExposureState.copy(isProcessing = true)
            try {
                val context = getApplication<Application>()
                val frameFiles = GalleryManager.getMultipleExposureFrameFiles(context, sessionId)
                val opacityByPath = multipleExposureState.frames.associate { it.file.absolutePath to it.opacity }
                val frameOpacities = frameFiles.map { file ->
                    opacityByPath[file.absolutePath] ?: MULTIPLE_EXPOSURE_MAX_OPACITY
                }
                val composedBitmap = GalleryManager.composeMultipleExposurePhoto(
                    context = context,
                    sessionId = sessionId,
                    frameOpacities = frameOpacities
                ) ?: run {
                    multipleExposureState = multipleExposureState.copy(isProcessing = false)
                    return@withContext
                }
                val actualFrameCount = frameFiles.size.coerceAtLeast(multipleExposureState.capturedCount)
                val latestPrefs = userPreferencesRepository.latest()
                val retainInternalPhotos = latestPrefs.retainInternalPhotos
                val shouldAutoSave = latestPrefs.effectiveAutoSaveAfterCapture
                val photoQualityValue = latestPrefs.photoQuality
                val sharpeningValue = 0f
                val noiseReductionValue = 0f
                val chromaNoiseReductionValue = 0f

                val photoId = GalleryManager.preparePhoto(
                    context,
                    // The composed bitmap has already been rotated, mirrored per frame, and aligned
                    // to the final output dimensions across any switched lenses.
                    baseMetadata.copy(
                        width = composedBitmap.width,
                        height = composedBitmap.height,
                        rotation = 0,
                        isMirrored = false,
                        captureMode = "multiple_exposure",
                        multipleExposureFrameCount = actualFrameCount
                    ),
                    null,
                    composedBitmap,
                    false,
                    1.0f,
                    outputDimensionsFinal = true
                ) ?: run {
                    composedBitmap.recycle()
                    multipleExposureState = multipleExposureState.copy(isProcessing = false)
                    return@withContext
                }

                GalleryManager.saveBitmapPhoto(
                    context,
                    photoId,
                    composedBitmap,
                    shouldAutoSave,
                    contentRepository.photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQualityValue,
                    retainInternalPhoto = retainInternalPhotos,
                )
                composedBitmap.recycle()
                cancelMultipleExposureSession()
                onSaved(photoId)
                _imageSavedEvent.emit(photoId)
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to finish multiple exposure session", e)
                multipleExposureState = multipleExposureState.copy(isProcessing = false)
            }
        }
    }

    fun pauseVideoRecording() {
        cameraController.pauseVideoRecording()
    }

    fun resumeVideoRecording() {
        cameraController.resumeVideoRecording()
    }

    private fun scheduleMultipleExposurePreviewRefresh(
        sessionId: String,
        frames: List<MultipleExposureFrame>,
        debounceMs: Long
    ) {
        multipleExposurePreviewJob?.cancel()
        val opacities = frames.map { it.opacity }
        multipleExposurePreviewJob = viewModelScope.launch(Dispatchers.IO) {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val context = getApplication<Application>()
            val preview = GalleryManager.composeMultipleExposurePreview(
                context = context,
                sessionId = sessionId,
                frameOpacities = opacities
            )
            if (multipleExposureState.sessionId != sessionId) {
                preview?.recycle()
                return@launch
            }
            multipleExposureState = multipleExposureState.copy(previewBitmap = preview)
        }
    }

    private fun refreshMultipleExposurePreview(sessionId: String): Job {
        multipleExposurePreviewJob?.cancel()
        val existingOpacityByPath = multipleExposureState.frames.associate { it.file.absolutePath to it.opacity }
        return viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val frameFiles = GalleryManager.getMultipleExposureFrameFiles(context, sessionId)
            val updatedFrames = frameFiles.mapIndexed { index, file ->
                MultipleExposureFrame(
                    index = index + 1,
                    file = file,
                    opacity = existingOpacityByPath[file.absolutePath] ?: MULTIPLE_EXPOSURE_MAX_OPACITY
                )
            }
            val preview = if (frameFiles.isNotEmpty()) {
                GalleryManager.composeMultipleExposurePreview(
                    context = context,
                    sessionId = sessionId,
                    frameOpacities = updatedFrames.map { it.opacity }
                )
            } else {
                null
            }
            if (multipleExposureState.sessionId != sessionId) {
                preview?.recycle()
                return@launch
            }
            multipleExposureState = multipleExposureState.copy(
                capturedCount = updatedFrames.size,
                frames = updatedFrames,
                previewBitmap = preview,
                sessionId = if (updatedFrames.isEmpty()) null else sessionId,
                isProcessing = false
            )
            if (updatedFrames.isEmpty()) {
                multipleExposureMetadata = null
            }
        }.also { multipleExposurePreviewJob = it }
    }

    private fun resolveMultipleExposureFrameTransform(
        captureInfo: CaptureInfo,
        characteristics: CameraCharacteristics?,
        settings: CaptureSettingsSnapshot
    ): Pair<Int, Boolean> {
        val sensorOrientation = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION)
            ?: settings.sensorOrientation
        val lensFacing = characteristics?.get(CameraCharacteristics.LENS_FACING)
            ?: settings.lensFacing
        val deviceRotation = settings.deviceRotation
        val baseRotation = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation - deviceRotation + 360) % 360
        } else {
            (sensorOrientation + deviceRotation) % 360
        }
        val orientationOffset = settings.photoOrientationOffset(captureInfo)
        val rotation = (baseRotation + orientationOffset) % 360
        val shouldMirror = lensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
            settings.preferences.mirrorFrontCamera
        return rotation to shouldMirror
    }

    private suspend fun handleMultipleExposureFrameCaptured(
        image: SafeImage,
        captureInfo: CaptureInfo,
        characteristics: CameraCharacteristics?,
        settings: CaptureSettingsSnapshot
    ) {
        try {
            if (isRawCaptureFormat(image.format)) {
                image.close()
                PLog.w(TAG, "Multiple exposure currently supports processed YUV captures only")
                return
            }

            val context = getApplication<Application>()
            val sessionId = multipleExposureState.sessionId ?: UUID.randomUUID().toString()
            val existingFrameFiles = GalleryManager.getMultipleExposureFrameFiles(context, sessionId)
            val frameIndex = existingFrameFiles.size + 1
            val (frameRotation, frameShouldMirror) = resolveMultipleExposureFrameTransform(
                captureInfo = captureInfo,
                characteristics = characteristics,
                settings = settings
            )
            if (multipleExposureMetadata == null) {
                multipleExposureMetadata = buildPhotoMetadata(
                    width = image.width,
                    height = image.height,
                    captureInfo = captureInfo,
                    captureMode = "multiple_exposure",
                    multipleExposureFrameCount = multipleExposureState.targetCount,
                    settings = settings
                )
            }

            val capturedOpacity = multipleExposureState.nextFrameOpacity
            val existingOpacityByPath = multipleExposureState.frames.associate { it.file.absolutePath to it.opacity }
            val savedFrame = GalleryManager.saveMultipleExposureFrame(
                context,
                sessionId,
                frameIndex,
                image,
                frameRotation,
                settings.state.aspectRatio,
                frameShouldMirror,
                settings.preferences.photoQuality
            ) ?: return

            val updatedFrameFiles = GalleryManager.getMultipleExposureFrameFiles(context, sessionId)
                .ifEmpty { listOf(savedFrame) }
            val updatedFrames = updatedFrameFiles.mapIndexed { index, file ->
                val opacity = if (file.absolutePath == savedFrame.absolutePath) {
                    capturedOpacity
                } else {
                    existingOpacityByPath[file.absolutePath] ?: MULTIPLE_EXPOSURE_MAX_OPACITY
                }
                MultipleExposureFrame(index + 1, file, opacity)
            }
            val updatedCount = updatedFrames.size.coerceAtLeast(frameIndex)
            multipleExposureState = multipleExposureState.copy(
                sessionId = sessionId,
                frames = updatedFrames,
                capturedCount = updatedCount
            )
            if (updatedCount >= multipleExposureState.targetCount) {
                finishMultipleExposureSessionNow { markCapturedThumbnailSaved(settings, it) }
            } else {
                refreshMultipleExposurePreview(sessionId).join()
            }
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to handle multiple exposure frame", e)
        }
    }

    fun capture() {
        if (state.value.captureMode == CaptureMode.VIDEO) {
            if (state.value.videoRecordingState.isProcessing) {
                return
            }
            if (state.value.videoRecordingState.isRecording) {
                cameraController.stopVideoRecording()
            } else {
                val currentState = state.value
                val look = currentLutLook.value
                val orientationOffset = userPreferences.value.cameraOrientationOffsets[
                    currentState.currentCameraId
                ] ?: 0
                cameraController.startVideoRecording(
                    creativeLutConfig = look.config.takeIf { currentState.lutEnabled },
                    creativeRecipeParams = look.recipe,
                    orientationOffsetDegrees = orientationOffset
                )
            }
            return
        }

        startupPrewarmJob?.takeIf { it.isActive }?.let { job ->
            PLog.d(TAG, "Canceling idle capture prewarm for shutter priority")
            job.cancel()
        }

        if (userPreferencesRepository.current.saveLocation) {
            val location = locationManager.getCurrentLocation()
            cameraController.setLocation(location?.latitude, location?.longitude)
        } else {
            cameraController.setLocation(null, null)
        }

        val timerSeconds = state.value.timerSeconds

        // 检查 VIP 权限
        val currentLut = getLutInfo(currentLutLook.value.id)
        if (currentLut?.isVip == true && !isPurchased.value) {
            showPaymentDialog = true
            return
        }

        if (timerSeconds > 0) {
            // 延时拍摄：开始倒计时
            viewModelScope.launch {
                for (i in timerSeconds downTo 1) {
                    cameraController.setCountdownValue(i)
                    delay(1000)
                }
                // 倒计时结束，拍照
                cameraController.setCountdownValue(0)
                submitPhotoCapture()
            }
        } else {
            submitPhotoCapture()
        }
    }

    private fun snapshotCaptureSettings(): CaptureSettingsSnapshot {
        val look = currentLutLook.value
        val captureState = state.value
        val computationalDepthModel = if (captureState.captureMode == CaptureMode.PORTRAIT &&
            captureState.isVirtualApertureEnabled
        ) {
            // Retain one model selection for every metadata/render stage without blocking the shutter.
            val preferredModel = SharedDepthEstimator.loadedModel
            viewModelScope.async {
                val model = DepthModelManager.findVerifiedInstalledEstimator(getApplication(), preferredModel)
                (model ?: DepthModel.PORTRAIT_MATTE).persistedName
            }
        } else null
        val isMonochrome = captureState.isMonochromeMode
        val effectiveRecipe = if (isMonochrome) {
            ColorRecipeParams(
                clarity = captureState.monochromeClarity,
                filmGrain = captureState.monochromeGrain,
            )
        } else {
            look.recipe
        }
        return CaptureSettingsSnapshot(
            state = captureState,
            preferences = userPreferencesRepository.current,
            lutId = if (isMonochrome) "none" else look.id,
            frameId = currentFrameId,
            recipe = effectiveRecipe,
            photoColorRecipeEdits = if (isMonochrome) null else look.photoColorRecipeEdits(),
            cameraId = captureState.currentCameraId,
            sensorSizeGroup = captureState.getCurrentCameraInfo()?.sensorSizeGroup,
            sensorOrientation = cameraController.getSensorOrientation(),
            lensFacing = cameraController.getLensFacing(),
            deviceRotation = OrientationObserver.captureRotationDegrees.toInt(),
            blackBorderCrop = currentRawBlackBorderCrop(),
            multipleExposure = multipleExposureState.enabled && !captureState.ultraHighResolutionEnabled,
            computationalDepthModel = computationalDepthModel,
        )
    }

    private fun submitPhotoCapture() {
        val settings = snapshotCaptureSettings()
        cameraController.capture(
            cameraId = settings.cameraId,
            rawTuningConfiguration = settings.preferences.rawTuningConfiguration,
            photoCaptureOptions = settings.preferences.photoCaptureOptions,
        ) { id ->
            settings.captureId = id
            pendingCaptureSettings[id] = settings
            capturePhotoThumbnails(settings)
            if (settings.state.isLivePhotoEnabled) {
                cameraController.setCapturingLivePhoto(true)
                livePhotoIndicatorJob?.cancel()
                livePhotoIndicatorJob = viewModelScope.launch {
                    delay(1500)
                    cameraController.setCapturingLivePhoto(false)
                }
            }
        }
    }

    private fun publishCapturedThumbnail(settings: CaptureSettingsSnapshot) {
        if (!settings.captureCompleted) return
        _capturedThumbnail.update { current ->
            if (current != null && (current.captureId > settings.captureId ||
                    (current.captureId == settings.captureId && current.finalThumbnailLoaded))
            ) {
                current
            } else {
                CapturedThumbnail(
                    captureId = settings.captureId,
                    photoId = settings.photoId,
                    bitmap = settings.displayThumbnail.takeUnless {
                        settings.processingFinished && settings.savedPhotoId == null && !settings.multipleExposure
                    },
                    savedPhotoId = settings.savedPhotoId,
                    processingFinished = settings.processingFinished,
                )
            }
        }
    }

    private fun markCapturedThumbnailSaved(settings: CaptureSettingsSnapshot, photoId: String) {
        settings.savedPhotoId = if (settings.preferences.retainInternalPhotos) {
            photoId
        } else {
            GalleryManager.consumeExportedSystemPhotoId(photoId) ?: photoId
        }
        publishCapturedThumbnail(settings)
    }

    fun acknowledgeCapturedThumbnail(captureId: Long) {
        _capturedThumbnail.update { current ->
            if (current?.captureId == captureId) {
                current.copy(bitmap = null, finalThumbnailLoaded = true)
            } else current
        }
    }

    private suspend fun processCapturedPhoto(photo: CapturedPhoto, settings: CaptureSettingsSnapshot) {
        val first = photo.frames.first()
        val captureInfo = first.captureInfo
        val characteristics = first.characteristics
        val captureResult = first.captureResult
        if (settings.multipleExposure) {
            handleMultipleExposureFrameCaptured(first.image, captureInfo, characteristics, settings)
        } else if (photo.state.hdrBracketCapturing) {
            processHdrBracket(
                images = photo.frames.map { it.image },
                captureResults = photo.frames.map { it.captureResult },
                zeroEvFrameCount = photo.frames.size - 2,
                expectedFrameCount = photo.frames.size,
                captureInfo = captureInfo,
                characteristics = characteristics,
                captureResult = captureResult,
                settings = settings,
            )
        } else if (photo.state.isMultiFrameEnabled) {
            val burstPlanningStartedAtMs = SystemClock.elapsedRealtime()
            val chronologicalFrames = photo.frames.map {
                PendingRawStackFrame(
                    frame = rawStackFrame(it.image, it.captureResult, it.frameMetadata, it.characteristics),
                    captureInfo = it.captureInfo,
                    characteristics = it.characteristics,
                    captureResult = it.captureResult,
                )
            }.sortedBy { it.frame.sensorTimestampNs }
            val rawMaxHdrFusionEnabled = photo.state.isHdrPlusBracketExposureEnabled
            val exposurePlan = RawmaxExposurePlanner.plan(
                exposureProducts = chronologicalFrames.map { it.frame.exposureProduct },
                frameRoles = chronologicalFrames.map { it.frame.role },
                enableHdrFusion = rawMaxHdrFusionEnabled,
            )
            val normalFrames = exposurePlan.normalIndices.map(chronologicalFrames::get)
            val auxiliaryIndices = buildList {
                exposurePlan.shortIndex?.let(::add)
                addAll(exposurePlan.longIndices.toList())
            }
            val auxiliaryFrames = auxiliaryIndices.map(chronologicalFrames::get)
            exposurePlan.excludedIndices.forEach { excludedIndex ->
                chronologicalFrames[excludedIndex].frame.image.close()
            }
            val isRawStack = normalFrames.firstOrNull()?.frame?.image?.format
                ?.let(::isRawCaptureFormat) == true
            // Geometry is planned by the Radiance stacker's coarse temporal-flow graph.
            // Running a second exhaustive RAW proxy registration here blocks the
            // post-capture path on CPU and duplicates the GLES registration work.
            val orderedNormalFrames = normalFrames
            val orderedFrames = orderedNormalFrames + auxiliaryFrames
            val referencePlanLog = if (isRawStack) {
                "deferred_mgc_gles, reference=pending, "
            } else {
                "chronological, reference=0, "
            }
            PLog.i(
                TAG,
                "RAW burst plan: referenceSource=$referencePlanLog" +
                    "accepted=${orderedFrames.size}, " +
                    "normal=${orderedNormalFrames.size}, " +
                    "short=${if (exposurePlan.shortIndex != null) 1 else 0}, " +
                    "long=${exposurePlan.longIndices.size}, " +
                    "exposureRejected=${exposurePlan.excludedIndices.joinToString()}, " +
                    "geometry=GLES_TEMPORAL_GRAPH, " +
                    "costMs=${SystemClock.elapsedRealtime() - burstPlanningStartedAtMs}",
            )
            val processingFrames = if (isRawStack) {
                orderedFrames
            } else {
                auxiliaryFrames.forEach { it.frame.image.close() }
                if (auxiliaryFrames.isNotEmpty()) {
                    PLog.i(
                        TAG,
                        "Excluded ${auxiliaryFrames.size} short/auxiliary frames from " +
                            "non-RAW multi-frame accumulation",
                    )
                }
                orderedNormalFrames
            }
            val framesToProcess = processingFrames.map { it.frame }
            val rawZslAnchor = photo.rawZslAnchorTimestampNs?.takeIf { isRawStack }?.let { timestampNs ->
                orderedNormalFrames.firstOrNull { it.frame.image.timestamp == timestampNs }
            }
            val firstNormalFrame = orderedNormalFrames.firstOrNull()
            val referenceCaptureInfo = rawZslAnchor?.captureInfo ?: firstNormalFrame?.captureInfo
                ?: captureInfo
            val referenceMetadataFrame = rawZslAnchor?.takeIf { it.captureResult != null }
                ?: firstNormalFrame?.takeIf { it.captureResult != null }
            processStacking(
                frames = framesToProcess,
                captureInfo = referenceCaptureInfo,
                characteristics = if (isRawStack) {
                    referenceMetadataFrame?.characteristics ?: characteristics
                } else {
                    characteristics
                },
                captureResult = referenceMetadataFrame?.captureResult ?: captureResult,
                rawMaxHdrFusionEnabled = rawMaxHdrFusionEnabled,
                settings = settings,
            )
        } else {
            saveImage(first.image, captureInfo, characteristics, captureResult, settings)
        }
    }

    fun captureVideoFrame() {
        val currentState = state.value
        if (currentState.captureMode != CaptureMode.VIDEO || !currentState.videoRecordingState.isRecording) {
            return
        }

        if (userPreferencesRepository.current.saveLocation) {
            val location = locationManager.getCurrentLocation()
            cameraController.setLocation(location?.latitude, location?.longitude)
        } else {
            cameraController.setLocation(null, null)
        }

        val look = currentLutLook.value
        val captureState = state.value
        if (currentState.videoRecordingState.isPaused) {
            val glView = glSurfaceView ?: return
            val frameId = currentFrameId
            val mirror = cameraController.getLensFacing() == CameraCharacteristics.LENS_FACING_FRONT &&
                userPreferencesRepository.current.mirrorFrontCamera
            glView.captureRenderedPreviewFrame { bitmap ->
                contentRepository.recordLutCapture(look.id)
                viewModelScope.launch {
                    saveVideoSnapshot(bitmap, look, frameId, mirror, captureState)
                }.invokeOnCompletion { bitmap.recycle() }
            }
        } else {
            val accepted = cameraController.captureVideoFrame { snapshot ->
                viewModelScope.launch(Dispatchers.IO) {
                    val transform = Matrix().apply {
                        setScale(1f, -1f)
                        postRotate(snapshot.orientationDegrees.toFloat())
                    }
                    val source = snapshot.bitmap
                    val bitmap = Bitmap.createBitmap(source, 0, 0, source.width, source.height, transform, false)
                    if (bitmap !== source) source.recycle()
                    try {
                        saveVideoSnapshot(bitmap, CameraLutLook.None, null, snapshot.isMirrored, captureState)
                    } finally {
                        if (bitmap !== source) bitmap.recycle()
                    }
                }.invokeOnCompletion {
                    if (!snapshot.bitmap.isRecycled) snapshot.bitmap.recycle()
                }
            }
            if (!accepted) return
        }

        if (isShutterSoundEnabled) {
            shutterSoundPlayer.play()
        }
        if (isVibrationEnabled) {
            vibrationHelper.vibrate()
        }
    }

    /**
     * 开始连拍
     */
    fun startContinuousCapture() {
        if (state.value.isRawCaptureEnabled) return
        val settings = snapshotCaptureSettings()
        cameraController.startBurstCapture(settings.preferences.photoCaptureOptions) {
            burstImageCount = 0
            burstPhotoId = UUID.randomUUID().toString()
            burstSettings = settings
            capturePhotoThumbnails(settings)
            if (isShutterSoundEnabled) {
                shutterSoundPlayer.playBurst()
            }
        }
    }

    /**
     * 停止连拍
     */
    fun stopContinuousCapture() {
        if (state.value.isRawCaptureEnabled) return
        cameraController.stopBurstCapture()
        shutterSoundPlayer.stopBurst()
        val finishingBurstId = burstPhotoId
        val finishingBurstSettings = burstSettings
        if (finishingBurstId != null && finishingBurstSettings?.preferences?.retainInternalPhotos == false) {
            CaptureProcessingQueue.enqueue(emptyList()) {
                GalleryManager.deletePhotoOnly(getApplication(), finishingBurstId)
            }
        }
        viewModelScope.launch {
            _imageSavedEvent.emit(finishingBurstId)
        }
    }

    /**
     * 切换摄像头（前后置切换）
     */
    fun switchCamera() {
        cameraController.switchCamera()
        reopenCamera(
            preserveVideoRecording = true
        )
        if (cameraController.state.value.captureMode == CaptureMode.PORTRAIT) {
            syncVisibleZoomRatio()
        } else {
            zoomRatioByMain = 1f
        }
    }

    /**
     * 切换到指定的镜头类型
     */
    fun switchToLens(cameraId: String) {
        if (isVideoLensLocked()) return
        val targetCamera = state.value.availableCameras.find { it.cameraId == cameraId }
        syncVendorCaptureSettingsToController()
        cameraController.switchToCameraId(cameraId)
        targetCamera?.let { camera ->
            setZoomRatioForCamera(camera.defaultVisibleZoomRatio(), camera.cameraId)
        }
        reopenCamera(
            preserveVideoRecording = true
        )
    }

    fun switchToLensAndSetZoomRatio(cameraId: String, ratio: Float) {
        if (isVideoLensLocked()) {
            setZoomRatio(ratio)
            return
        }
        syncVendorCaptureSettingsToController()
        cameraController.switchToCameraId(cameraId)
        setZoomRatioForCamera(ratio, cameraId)
        reopenCamera(
            preserveVideoRecording = true
        )
    }

    /**
     * 重新打开相机（切换摄像头后使用）
     */
    private fun reopenCamera(
        preserveVideoRecording: Boolean = false
    ) {
        val texture = currentSurfaceTexture
        if (texture == null) {
            cameraOpenInFlight = false
            return
        }
        requestCameraOpen(texture, preserveVideoRecording)
    }

    /**
     * 获取所有后置摄像头
     */
    fun getBackCameras(): List<CameraInfo> {
        return cameraController.getBackCameras()
    }

    /**
     * 设置曝光补偿
     */
    fun setExposureCompensation(value: Int) {
        updateUserCaptureSettings { setExposureCompensation(value) }
    }

    /**
     * 设置 ISO
     */
    fun setIso(value: Int) {
        updateUserCaptureSettings { setIso(value) }
    }

    /**
     * 设置快门速度
     */
    fun setShutterSpeed(value: Long) {
        updateUserCaptureSettings { setShutterSpeed(value) }
    }

    fun setPhysicalAperture(value: Float) {
        cameraController.setPhysicalAperture(value)
    }

    fun setPhysicalApertureAuto(enabled: Boolean) {
        cameraController.setPhysicalApertureAuto(enabled)
    }

    /**
     * 设置计算光圈 (等效虚化)
     */
    fun setAperture(value: Float) {
        cameraController.setAperture(value)
    }

    /**
     * 设置是否开启虚拟光圈 (等效虚化控制)
     */
    fun setVirtualApertureAuto(enabled: Boolean) {
        cameraController.setVirtualApertureEnabled(enabled)
    }

    fun setAutoFocus(auto: Boolean) {
        updateUserCaptureSettings { setAutoFocus(auto) }
    }

    fun setFocusDistance(distance: Float) {
        updateUserCaptureSettings {
            if (state.value.isAutoFocus) setAutoFocus(false)
            setFocusDistance(distance)
        }
    }

    fun setHyperfocalFocusEnabled(enabled: Boolean) {
        updateUserCaptureSettings { setHyperfocalFocusEnabled(enabled) }
    }

    private fun updateUserCaptureSettings(update: Camera2Controller.() -> Unit) {
        cameraController.updateUserCaptureSettings(update) { settings ->
            viewModelScope.launch {
                userPreferencesRepository.update {
                    if (retainCaptureSettings) customCaptureSettings = settings
                }
            }
        }
    }

    fun setRetainCaptureSettings(enabled: Boolean) {
        cameraController.setCaptureSettingsRetention(enabled) { settings ->
            // 开关与快照同一次写入；关闭时一并清除已保存的参数
            viewModelScope.launch {
                userPreferencesRepository.update {
                    retainCaptureSettings = enabled
                    customCaptureSettings = settings.takeIf { enabled }
                }
            }
        }
    }

    /**
     * 设置变焦倍数
     */
    fun setZoomRatio(ratio: Float) {
        zoomRatioByMain = ratio
        val cameraInfo = state.value.getCurrentCameraInfo()
        setCameraControllerZoomRatio(ratio, cameraInfo)
    }

    private fun setZoomRatioForCamera(ratio: Float, cameraId: String) {
        zoomRatioByMain = ratio
        val cameraInfo = state.value.availableCameras.find { it.cameraId == cameraId }
        setCameraControllerZoomRatio(ratio, cameraInfo)
    }

    private fun setCameraControllerZoomRatio(ratio: Float, cameraInfo: CameraInfo?) {
        val displayIntrinsicZoomRatio = cameraInfo?.displayIntrinsicZoomRatio?.takeIf { it > 0f } ?: 1.0f
        cameraController.setZoomRatio(ratio / displayIntrinsicZoomRatio)
    }

    private fun CameraInfo.defaultVisibleZoomRatio(): Float {
        return displayIntrinsicZoomRatio.takeIf { it > 0f }
            ?: intrinsicZoomRatio.takeIf { it > 0f }
            ?: 1f
    }

    private fun syncVisibleZoomRatio() {
        val cameraState = cameraController.state.value
        val lensRatio = cameraState.getCurrentCameraInfo()?.defaultVisibleZoomRatio() ?: 1f
        zoomRatioByMain = lensRatio * cameraState.zoomRatio
    }

    private fun syncVendorCaptureSettingsToController() {
        val settings = userPreferencesRepository.current.vendorCaptureSettingsByLens
        if (cameraController.state.value.vendorCaptureSettingsByLens != settings) {
            cameraController.setVendorCaptureSettingsByLens(settings)
        }
        val customSettings = userPreferencesRepository.current.customVendorKeySettings
        if (cameraController.state.value.customVendorKeySettings != customSettings) {
            cameraController.setCustomVendorKeySettings(customSettings)
        }
        val customSessionModes = userPreferencesRepository.current.customSessionModeSettings
        if (cameraController.state.value.customSessionModeSettings != customSessionModes) {
            cameraController.setCustomSessionModeSettings(customSessionModes)
        }
        val previewResolutions = userPreferencesRepository.current.photoPreviewResolutions
        if (cameraController.state.value.photoPreviewResolutions != previewResolutions) {
            cameraController.setPhotoPreviewResolutions(previewResolutions)
        }
        val captureResolutions = userPreferencesRepository.current.photoCaptureResolutions
        if (cameraController.state.value.photoCaptureResolutions != captureResolutions) {
            cameraController.setPhotoCaptureResolutions(captureResolutions)
        }
    }

    /**
     * 设置画面比例
     */
    fun setAspectRatio(ratio: AspectRatio) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(aspectRatio = SettingValue(ratio))
            )
        }
    }

    fun setTopSheetAspectRatios(ratios: List<AspectRatio>) {
        val sanitizedRatios = AspectRatio.sanitizeTopSheetRatios(ratios)
        if (state.value.aspectRatio !in sanitizedRatios) {
            setAspectRatio(sanitizedRatios.first())
        }
        viewModelScope.launch {
            userPreferencesRepository.update { topSheetAspectRatios = sanitizedRatios }
        }
    }

    fun addCustomAspectRatio(widthRatio: Int, heightRatio: Int) {
        val ratio = AspectRatio.custom(widthRatio, heightRatio)
        val customRatios = AspectRatio.sanitizeCustomRatios(userPreferencesRepository.current.customAspectRatios + ratio)
        viewModelScope.launch {
            userPreferencesRepository.update { customAspectRatios = customRatios }
            val selectedRatios = AspectRatio.sanitizeTopSheetRatios(userPreferencesRepository.current.topSheetAspectRatios + ratio)
            userPreferencesRepository.update { topSheetAspectRatios = selectedRatios }
        }
    }

    fun deleteCustomAspectRatio(ratio: AspectRatio) {
        val customRatios = userPreferencesRepository.current.customAspectRatios.filterNot { it.name == ratio.name }
        val selectedRatios = userPreferencesRepository.current.topSheetAspectRatios.filterNot { it.name == ratio.name }
        if (state.value.aspectRatio.name == ratio.name) {
            setAspectRatio(AspectRatio.RATIO_4_3)
        }
        viewModelScope.launch {
            userPreferencesRepository.update { customAspectRatios = customRatios }
            userPreferencesRepository.update { topSheetAspectRatios = selectedRatios }
        }
    }

    fun setCaptureMode(mode: CaptureMode) {
        setShootingMode(mode, useRaw = null)
    }

    /**
     * Applies the base capture mode and its RAW output together before reopening the camera.
     */
    fun setShootingMode(
        mode: CaptureMode,
        useRaw: Boolean?,
        ultraHighResolution: Boolean = false,
        monochrome: Boolean = false,
    ) {
        val current = state.value
        if (!mode.isAvailable || !current.canSwitchShootingMode()) return
        if (ultraHighResolution && (mode != CaptureMode.PHOTO || !current.ultraHighResolutionSupported)) return
        if (monochrome && (mode != CaptureMode.PHOTO || !current.isRawSupported)) return
        shootingModeSwitchJob?.cancel()
        val targetMonochrome = mode == CaptureMode.PHOTO && !ultraHighResolution && monochrome
        val standardRaw = when {
            ultraHighResolution -> null
            targetMonochrome -> false
            else -> useRaw
        }
        val rawNeedsUpdate = standardRaw != null &&
            (current.useRaw != standardRaw || userPreferencesRepository.current.useRaw != standardRaw)
        val monochromeNeedsUpdate = current.monochromeModeEnabled != targetMonochrome ||
            userPreferencesRepository.current.monochromeModeEnabled != targetMonochrome
        if (current.captureMode == mode &&
            current.ultraHighResolutionEnabled == ultraHighResolution &&
            !rawNeedsUpdate &&
            !monochromeNeedsUpdate
        ) return

        shootingModeSwitchJob = viewModelScope.launch {
            cameraLookMutex.withLock {
                applyCameraFeatureUpdate(
                    CameraFeatureUpdate(
                        captureMode = SettingValue(mode),
                        ultraHighResolution = ultraHighResolution,
                        monochromeMode = SettingValue(targetMonochrome),
                        useRaw = standardRaw?.let(::SettingValue),
                    )
                )
            }
        }
    }

    fun setMonochromeFrameCount(frameCount: Int) {
        val normalized = MonochromeConfig.normalizeFrameCount(frameCount)
        cameraController.setMonochromeFrameCount(normalized)
        viewModelScope.launch {
            userPreferencesRepository.update {
                monochromeFrameCount = normalized
            }
        }
    }

    fun setMonochromeOpticalFilter(filter: MonochromeOpticalFilter) {
        cameraController.setMonochromeOpticalFilter(filter)
        viewModelScope.launch {
            userPreferencesRepository.update {
                monochromeOpticalFilter = filter
            }
        }
    }

    fun setMonochromeToneStyle(style: MonochromeToneStyle) {
        cameraController.setMonochromeToneStyle(style)
        viewModelScope.launch {
            userPreferencesRepository.update {
                monochromeToneStyle = style
            }
        }
    }

    fun setMonochromeClarity(clarity: Float) {
        val normalized = MonochromeConfig.normalizeClarity(clarity)
        cameraController.setMonochromeClarity(normalized)
        userPreferencesRepository.updateAsync {
            monochromeClarity = normalized
        }
    }

    fun setMonochromeGrain(grain: Float) {
        val normalized = MonochromeConfig.normalizeGrain(grain)
        cameraController.setMonochromeGrain(normalized)
        userPreferencesRepository.updateAsync {
            monochromeGrain = normalized
        }
    }

    fun setVideoResolution(resolution: VideoResolutionPreset) {
        cameraController.setVideoResolution(resolution)
        val resolvedConfig = state.value.videoConfig
        reopenCamera()
        viewModelScope.launch {
            userPreferencesRepository.update {
                videoStabilizationMode = resolvedConfig.stabilizationMode
                videoResolution = resolvedConfig.resolution
                videoFps = resolvedConfig.fps
            }
        }
    }

    fun setVideoFps(fps: VideoFpsPreset) {
        cameraController.setVideoFps(fps)
        val resolvedConfig = state.value.videoConfig
        reopenCamera()
        viewModelScope.launch {
            userPreferencesRepository.update {
                videoStabilizationMode = resolvedConfig.stabilizationMode
                videoResolution = resolvedConfig.resolution
                videoFps = resolvedConfig.fps
            }
        }
    }

    fun setVideoAspectRatio(aspectRatio: VideoAspectRatio) {
        cameraController.setVideoAspectRatio(aspectRatio)
        reopenCamera()
        viewModelScope.launch {
            userPreferencesRepository.update { videoAspectRatio = aspectRatio }
        }
    }

    fun setVideoStabilizationMode(mode: com.hinnka.mycamera.video.VideoStabilizationMode) {
        if (state.value.videoRecordingState.isRecording || state.value.videoRecordingState.isProcessing) return
        viewModelScope.launch {
            userPreferencesRepository.update { videoStabilizationMode = mode }
        }
    }

    fun setPhotoPreviewStabilizationEnabled(enabled: Boolean) {
        cameraController.setPhotoPreviewStabilizationEnabled(enabled)
        val resolvedEnabled = state.value.photoPreviewStabilizationEnabled
        viewModelScope.launch {
            userPreferencesRepository.update { photoPreviewStabilizationEnabled = resolvedEnabled }
        }
    }

    fun setOppoSuperStabilizationEnabled(enabled: Boolean) {
        if (state.value.videoRecordingState.isRecording || state.value.videoRecordingState.isProcessing) return
        viewModelScope.launch {
            userPreferencesRepository.update { oppoSuperStabilizationEnabled = enabled }
        }
    }

    fun setVideoEnhancedStabilizationStrength(strength: Float) {
        cameraController.setVideoEnhancedStabilizationStrength(strength)
        viewModelScope.launch {
            userPreferencesRepository.update { videoEnhancedStabilizationStrength = strength }
        }
    }

    fun setVideoEnhancedStabilizationLookahead(lookahead: Int) {
        cameraController.setVideoEnhancedStabilizationLookahead(lookahead)
        viewModelScope.launch {
            userPreferencesRepository.update { videoEnhancedStabilizationLookahead = lookahead }
        }
    }

    fun setExternalLensStabilizationConfig(config: ExternalLensStabilizationConfig) {
        val normalized = config.normalized()
        cameraController.setExternalLensStabilizationConfig(normalized)
        viewModelScope.launch {
            userPreferencesRepository.update { externalLensStabilizationConfig = normalized }
        }
    }

    fun setVideoLogProfile(logProfile: VideoLogProfile) {
        cameraController.setVideoLogProfile(logProfile)
        reopenCamera()
        viewModelScope.launch {
            userPreferencesRepository.update { videoLogProfile = logProfile }
        }
        validateAndCancelNonMatchingVideoLut(logProfile)
    }

    fun setVideoLogLutMode(mode: VideoLogLutMode) {
        if (state.value.videoRecordingState.isRecording || state.value.videoRecordingState.isProcessing) return
        cameraController.setVideoLogLutMode(mode)
        viewModelScope.launch { userPreferencesRepository.update { videoLogLutMode = mode } }
    }

    /**
     * 验证并取消选择非匹配的视频 LUT
     * 如果当前处于视频模式且启用了 Log，若当前选中的 LUT 与 Log 格式不匹配，则取消该 LUT
     */
    private fun validateAndCancelNonMatchingVideoLut(logProfile: VideoLogProfile) {
        val look = currentLutLook.value
        val lutConfig = look.config ?: return
        if (logProfile != VideoLogProfile.OFF && !logProfile.matchesLut(lutConfig.curve, lutConfig.colorSpace)) {
            PLog.d(TAG, "Cancelling active LUT [${lutConfig.title}] because it does not match video log profile [${logProfile.name}] colorSpace/curve")
            if (look.id == lutLookSelection.value.lutId) applyLut(CameraLookSelection.None)
            else publishLutLook(CameraLutLook.None)
        }
    }

    fun setVideoBitrate(bitrate: VideoBitratePreset) {
        cameraController.setVideoBitrate(bitrate)
        reopenCamera()
        viewModelScope.launch {
            userPreferencesRepository.update { videoBitrate = bitrate }
        }
    }

    fun setVideoRecordingPath(recordingPath: VideoRecordingPath, treeUri: String? = null) {
        cameraController.setVideoRecordingPath(recordingPath, treeUri)
        viewModelScope.launch {
            userPreferencesRepository.update {
                videoRecordingPath = recordingPath
                videoRecordingTreeUri = treeUri.takeIf { recordingPath == VideoRecordingPath.EXTERNAL_TREE }
            }
        }
    }

    fun setPhotoSavePath(savePath: PhotoSavePath, treeUri: String? = null) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                photoSavePath = savePath
                photoSaveTreeUri = treeUri.takeIf { savePath == PhotoSavePath.EXTERNAL_TREE }
            }
        }
    }

    /**
     * 点击对焦
     */
    fun focusOnPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        cameraController.focusOnPoint(x, y, viewWidth, viewHeight)
    }

    fun moveMeteringPoint(x: Float, y: Float, viewAspectRatio: Float) {
        cameraController.moveMeteringPoint(x, y, viewAspectRatio)
    }

    fun moveFocusPoint(x: Float, y: Float, viewAspectRatio: Float, finished: Boolean) {
        cameraController.moveFocusPoint(x, y, viewAspectRatio, finished)
    }

    fun mergeMeteringPoint() {
        cameraController.mergeMeteringPoint()
    }

    fun lockFocusOnPoint(x: Float, y: Float, viewWidth: Int, viewHeight: Int) {
        cameraController.lockFocusOnPoint(x, y, viewWidth, viewHeight)
    }

    fun unlockFocus() {
        cameraController.unlockFocus()
    }

    fun toggleFlash() {
        val currentState = state.value
        val nextMode = if (currentState.isScreenFlashSupported) {
            if (currentState.flashMode == 0) 1 else 0
        } else {
            when (currentState.flashMode) {
                0 -> 1
                1 -> 2
                2 -> 0
                else -> 0
            }
        }
        cameraController.setFlashMode(nextMode)
    }

    fun notifyScreenFlashUiApplied(requestId: Long) {
        cameraController.onScreenFlashUiApplied(requestId)
    }

    /**
     * 设置曝光自动模式
     */
    fun setAutoExposure(enabled: Boolean) {
        updateUserCaptureSettings { setAutoExposure(enabled) }
    }

    /**
     * 设置 ISO 自动模式
     */
    fun setIsoAuto(enabled: Boolean) {
        updateUserCaptureSettings { setIsoAuto(enabled) }
    }

    /**
     * 设置快门自动模式
     */
    fun setShutterSpeedAuto(enabled: Boolean) {
        updateUserCaptureSettings { setShutterSpeedAuto(enabled) }
    }

    /**
     * 设置白平衡模式
     */
    fun setAwbMode(mode: Int) {
        updateUserCaptureSettings { setAwbMode(mode) }
    }

    /**
     * 设置白平衡色温
     */
    fun setAwbTemperature(kelvin: Int) {
        updateUserCaptureSettings { setAwbTemperature(kelvin) }
    }

    fun setMeteringMode(mode: MeteringMode) {
        cameraController.setMeteringMode(mode)
        viewModelScope.launch {
            userPreferencesRepository.update { meteringMode = mode }
        }
    }

    // ==================== 计费相关方法 ====================

    /**
     * 发起购买
     */
    fun purchase(activity: android.app.Activity) {
        billingManager.purchase(activity)
    }

    // ==================== 自定义导入相关方法 ====================

    /**
     * 获取自定义导入管理器
     */
    fun getCustomImportManager() = contentRepository.getCustomImportManager()

    /**
     * 刷新自定义内容（在导入新的LUT或边框后调用）
     * StateFlow 会自动通知订阅者更新
     */
    fun refreshCustomContent() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // 重新初始化内容仓库
                // StateFlow 会自动更新 availableLutList 和 availableFrameList
                contentRepository.refreshCustomContent()
            }
            PLog.d(TAG, "Custom content refreshed via ContentRepository")
        }
    }

    /**
     * 复制 LUT
     */
    fun copyLut(lut: LutInfo, copyName: String) {
        viewModelScope.launch {
            val newLutId = withContext(Dispatchers.IO) {
                contentRepository.getCustomImportManager().copyLut(lut, copyName)
            }
            if (newLutId != null) {
                withContext(Dispatchers.IO) {
                    // 同时复制色彩配方
                    val params = contentRepository.lutManager.loadColorRecipeParams(lut.id)
                    contentRepository.lutManager.saveColorRecipeParams(newLutId, params)

                    // 更新排序顺序：放在原版下面
                    val currentOrder = userPreferencesRepository.userPreferences.first().filterOrder.toMutableList()
                    if (currentOrder.isEmpty()) {
                        // 如果当前没有排序，则从当前列表初始化并插入
                        val allIds = availableLutList.map { it.id }.toMutableList()
                        val index = allIds.indexOf(lut.id)
                        if (index != -1) {
                            allIds.add(index + 1, newLutId)
                        } else {
                            allIds.add(newLutId)
                        }
                        userPreferencesRepository.update { filterOrder = allIds }
                    } else {
                        val index = currentOrder.indexOf(lut.id)
                        if (index != -1) {
                            currentOrder.add(index + 1, newLutId)
                        } else {
                            currentOrder.add(newLutId)
                        }
                        userPreferencesRepository.update { filterOrder = currentOrder }
                    }

                    // 刷新列表
                    contentRepository.refreshCustomContent()
                }
            }
        }
    }

    /**
     * 获取滤镜排序顺序
     */

    /**
     * 获取边框排序顺序
     */

    /**
     * 获取分类排序顺序
     */

    private val _lutSelectorMode = MutableStateFlow(LutSelectorMode.Style)
    val lutSelectorMode: StateFlow<LutSelectorMode> = _lutSelectorMode.asStateFlow()
    private var lutSelectorModeSelectionGeneration = 0

    init {
        val initializationGeneration = lutSelectorModeSelectionGeneration
        viewModelScope.launch {
            val persistedMode = userPreferencesRepository.userPreferences.first().lutSelectorMode
            if (lutSelectorModeSelectionGeneration == initializationGeneration) {
                _lutSelectorMode.value = persistedMode
            }
        }
    }

    /**
     * 保存分类排序顺序
     */
    fun saveCategoryOrder(order: List<String>) =
        viewModelScope.launch {
            userPreferencesRepository.update { categoryOrder = order }
        }

    suspend fun retainLutCategories(categories: List<String>) {
        userPreferencesRepository.update {
            categoryOrder = (categoryOrder + categories).filter { it.isNotBlank() }.distinct()
        }
    }

    fun setLutSelectorMode(mode: LutSelectorMode) {
        if (_lutSelectorMode.value == mode) return
        lutSelectorModeSelectionGeneration++
        _lutSelectorMode.value = mode
        viewModelScope.launch {
            userPreferencesRepository.update { lutSelectorMode = mode }
        }
    }

    // ==================== LUT 相关方法 ====================

    /**
     * 设置当前 LUT
     */
    fun setLut(lutId: String?) {
        selectLut(lutId, videoSlot = null)
    }

    private fun canSelectLut(lutId: String): Boolean {
        val cameraState = state.value
        val profile = cameraState.videoConfig.logProfile
        if (cameraState.captureMode != CaptureMode.VIDEO || !profile.isEnabled || lutId == "none") return true
        val info = contentRepository.lutManager.getLutInfo(lutId) ?: return true
        return profile.matchesLut(info.inputCurve, info.inputColorSpace)
    }

    private var lutIntensitySaveJob: Job? = null

    fun updateLutIntensity(intensity: Float) {
        val look = currentLutLook.value
        val selection = lutLookSelection.value
        if (selection.presetRecipe != null || look.fromPreset || look.id == "none" || look.id != selection.lutId) return
        val updated = look.recipe.copy(lutIntensity = RecipeParam.LUT_INTENSITY.clamp(intensity))
        lutIntensitySaveJob?.cancel()
        lutIntensitySaveJob = viewModelScope.launch {
            delay(200)
            contentRepository.lutManager.saveColorRecipeParams(look.id, updated)
        }
    }

    fun setPhotoLut(lutId: String?) {
        selectLut(lutId, videoSlot = false)
    }

    fun setVideoLut(lutId: String?) {
        selectLut(lutId, videoSlot = true)
    }

    private fun selectLut(lutId: String?, videoSlot: Boolean?) {
        val selection = CameraLookSelection(CameraPreset.normalizeLutId(lutId) ?: "none")
        viewModelScope.launch {
            cameraLookMutex.withLock {
                val prefs = userPreferencesRepository.latest()
                val activeVideoSlot = state.value.captureMode == CaptureMode.VIDEO && prefs.separateVideoLutEnabled
                val useVideoSlot = videoSlot ?: activeVideoSlot
                if (useVideoSlot == activeVideoSlot) {
                    if (videoSlot == null && !canSelectLut(selection.lutId)) return@withLock
                    applyLut(selection)
                }
                userPreferencesRepository.update {
                    if (useVideoSlot) videoLutId = selection.lutId else this.lutId = selection.lutId
                }
                if (!useVideoSlot) PhotonLookContract.notifyLookChanged(getApplication<Application>())
            }
        }
    }

    fun setSeparateVideoLutEnabled(enabled: Boolean) {
        viewModelScope.launch {
            cameraLookMutex.withLock {
                val prefs = userPreferencesRepository.latest()
                if (prefs.separateVideoLutEnabled == enabled) return@withLock
                val initialVideoLutId = prefs.lutId ?: lutLookSelection.value.lutId
                userPreferencesRepository.update {
                    separateVideoLutEnabled = enabled
                    if (enabled && videoLutId == null) videoLutId = initialVideoLutId
                }
                if (state.value.captureMode == CaptureMode.VIDEO) {
                    resolveLookForMode(userPreferencesRepository.latest(), CaptureMode.VIDEO)?.let(::applyLut)
                }
            }
        }
    }

    private fun resolveLookForMode(preferences: UserPreferences, mode: CaptureMode): CameraLookSelection? {
        val lutManager = contentRepository.lutManager
        val photoLutId = preferences.lutId?.takeIf { it == "none" || lutManager.getLutInfo(it) != null }
        val videoLutId = preferences.videoLutId?.takeIf { it == "none" || lutManager.getLutInfo(it) != null }
        val lutId = resolveLutIdForCaptureMode(
            photoLutId = photoLutId,
            videoLutId = videoLutId,
            separateVideoLutEnabled = preferences.separateVideoLutEnabled,
            captureMode = mode,
            defaultLutId = lutManager.getAvailableLuts().firstOrNull { it.isDefault }?.id,
        ) ?: return null
        val presetRecipe = if (mode == CaptureMode.VIDEO && preferences.separateVideoLutEnabled && videoLutId != null) {
            preferences.videoPresetRecipe
        } else if (photoLutId != null) {
            preferences.photoPresetRecipe
        } else {
            null
        }
        return CameraLookSelection(lutId, presetRecipe)
    }

    private fun applyLut(request: CameraLookSelection): Job? {
        lutLoadJob?.cancel()
        val selection = request.takeIf { canSelectLut(it.lutId) } ?: CameraLookSelection.None
        val lutId = selection.lutId
        val presetRecipe = selection.presetRecipe
        _lutLookSelection.value = selection

        val currentState = state.value
        if (currentState.captureMode == CaptureMode.VIDEO && lutId != "none") {
            validateAndCancelNonMatchingVideoLut(currentState.videoConfig.logProfile)
            if (lutLookSelection.value.lutId != lutId) return null
        }
        val loadJob = viewModelScope.launch {
            val loadedLut = lutId.takeUnless { it == "none" }?.let { id ->
                withContext(Dispatchers.IO) { contentRepository.lutManager.loadLut(id) }
            }
            fun publishRecipe(recipe: ColorRecipeParams) {
                val activeState = state.value
                val profile = activeState.videoConfig.logProfile
                if (activeState.captureMode == CaptureMode.VIDEO && profile.isEnabled && loadedLut != null &&
                    !profile.matchesLut(loadedLut.curve, loadedLut.colorSpace)
                ) {
                    PLog.d(TAG, "Deselecting newly selected LUT [${loadedLut.title}] because it does not match video log profile [${profile.name}] colorSpace/curve")
                    applyLut(CameraLookSelection.None)
                    return
                }
                publishLutLook(CameraLutLook(lutId, loadedLut, recipe, presetRecipe != null))
            }
            if (presetRecipe != null) {
                publishRecipe(presetRecipe)
            } else {
                contentRepository.lutManager.getColorRecipeParams(lutId).collect(::publishRecipe)
            }
        }.also { lutLoadJob = it }
        // Only a preset load completes. The global recipe is observed until the selection changes.
        return loadJob.takeIf { presetRecipe != null }
    }

    private fun publishLutLook(look: CameraLutLook) {
        _currentLutLook.value = look
        cameraController.setLogLutActive(look.config?.curve?.isLog == true)
        cameraController.setLutEnabled(look.config != null)
    }

    /**
     * 预览下一个滤镜（不切换）
     */
    fun peekNextLut(): LutInfo? {
        val luts = selectableLutList
        if (luts.isEmpty()) return null
        val currentIndex = luts.indexOfFirst { it.id == lutLookSelection.value.lutId }
        val nextIndex = if (currentIndex == -1 || currentIndex == luts.size - 1) 0 else currentIndex + 1
        return luts[nextIndex]
    }

    /**
     * 预览上一个滤镜（不切换）
     */
    fun peekPreviousLut(): LutInfo? {
        val luts = selectableLutList
        if (luts.isEmpty()) return null
        val currentIndex = luts.indexOfFirst { it.id == lutLookSelection.value.lutId }
        val prevIndex = if (currentIndex <= 0) luts.size - 1 else currentIndex - 1
        return luts[prevIndex]
    }

    /**
     * 切换到下一个滤镜
     */
    fun switchToNextLut(): LutInfo? {
        val nextLut = peekNextLut() ?: return null
        setLut(nextLut.id)
        vibrationHelper.vibrate()
        return nextLut
    }

    /**
     * 切换到上一个滤镜
     */
    fun switchToPreviousLut(): LutInfo? {
        val previousLut = peekPreviousLut() ?: return null
        setLut(previousLut.id)
        vibrationHelper.vibrate()
        return previousLut
    }

    fun updateLut(reload: Boolean = false) {
        viewModelScope.launch {
            cameraLookMutex.withLock {
                val preferences = userPreferencesRepository.userPreferences.first()
                val look = resolveLookForMode(preferences, state.value.captureMode) ?: return@withLock
                if (reload || lutLookSelection.value != look) {
                    applyLut(look)
                }
            }
        }
    }

    fun setLocationTrackingForeground(foreground: Boolean) {
        locationTrackingForeground = foreground
        applyLocationTracking(userPreferencesRepository.current.saveLocation)
    }

    private fun applyLocationTracking(saveLocation: Boolean) {
        if (locationTrackingForeground && saveLocation) {
            locationManager.startUpdates()
        } else {
            locationManager.stopUpdates()
        }
    }

    fun setUseP3ColorSpace(enabled: Boolean) {
        cameraController.setUseP3ColorSpace(enabled)
        userPreferencesRepository.updateAsync { useP3ColorSpace = enabled }
        reopenCamera()
    }

    /**
     * 获取 LUT 信息
     */
    fun getLutInfo(id: String): LutInfo? {
        return contentRepository.lutManager.getLutInfo(id)
    }

    private fun capturePhotoThumbnails(settings: CaptureSettingsSnapshot) {
        val glView = glSurfaceView ?: run {
            previewThumbnail = null
            return
        }
        val rotation = capturePreviewThumbnailRotation()
        glView.capturePhotoPreviewFrames(
            onDisplayCaptured = { bitmap ->
                val thumbnail = rotatePreviewBitmapForCapture(bitmap, rotation)
                settings.displayThumbnail = thumbnail
                GalleryManager.updateProcessingThumbnail(settings.photoId, thumbnail)
                publishCapturedThumbnail(settings)
            },
            onOriginalCaptured = { bitmap ->
                val thumbnail = rotatePreviewBitmapForCapture(bitmap, rotation)
                settings.originalThumbnail = thumbnail
                previewThumbnail = thumbnail
            },
        )
    }

    /**
     * 从相机捕获预览帧并生成所有 LUT 的预览图
     */
    fun clearLookThumbnails() {
        ++thumbnailGeneration
        previewThumbnail = null
        presetThumbnailInput = null
    }

    fun generateThumbnail(onGenerated: ((Bitmap?) -> Unit)? = null) {
        clearLookThumbnails()
        val generation = thumbnailGeneration
        val glView = glSurfaceView
        if (glView == null) {
            onGenerated?.invoke(null)
            return
        }
        val cameraState = state.value
        val prefs = userPreferencesRepository.current
        val professional = cameraState.isRawCaptureEnabled && !prefs.phantomMode
        val lensId = cameraState.currentCameraId
        val thumbnailRotation = capturePreviewThumbnailRotation()
        cameraController.captureEnginePreviewSource { cameraSource ->
            glView.captureOriginalPreviewFrame { bitmap, raw ->
                viewModelScope.launch {
                    if (generation != thumbnailGeneration) {
                        bitmap.recycle()
                        onGenerated?.invoke(null)
                        return@launch
                    }
                    val thumbnail = rotatePreviewBitmapForCapture(bitmap, thumbnailRotation)
                    previewThumbnail = thumbnail
                    presetThumbnailInput = com.hinnka.mycamera.lut.PresetThumbnailInput(
                        bitmap = thumbnail,
                        professional = professional,
                        camera = cameraSource,
                        lensId = lensId,
                        filmTunings = prefs.rawSpectralFilmTuningsByStock.toMap(),
                        tone = resolveCaptureRawToneMappingParameters(
                            prefs, lensId, cameraState.getCurrentCameraInfo()?.sensorSizeGroup,
                        ),
                        raw = raw,
                        displayRotation = thumbnailRotation,
                    )
                    onGenerated?.invoke(thumbnail)
                }
            }
        }
    }

    private fun capturePreviewThumbnailRotation(): Float {
        val deviceRotation = OrientationObserver.captureRotationDegrees.toInt()
        val lensFacing = cameraController.getLensFacing()
        val baseRotation = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            (360 - deviceRotation) % 360
        } else {
            deviceRotation
        }
        val currentCameraId = cameraController.getCurrentCameraId()
        val orientationOffset = userPreferences.value.cameraOrientationOffsets[currentCameraId] ?: 0
        return ((baseRotation + orientationOffset) % 360).toFloat()
    }

    private fun rotatePreviewBitmapForCapture(bitmap: Bitmap, rotationDegrees: Float): Bitmap {
        if (rotationDegrees == 0f) {
            return bitmap
        }
        val sourceWidth = bitmap.width
        val sourceHeight = bitmap.height
        val rotated = BitmapUtils.rotate(bitmap, rotationDegrees)
        PLog.d(
            TAG,
            "Preview bitmap rotated for capture: ${sourceWidth}x${sourceHeight}, rotation=$rotationDegrees"
        )
        return rotated
    }

    suspend fun applyCaptureLook(bitmap: Bitmap, metadata: MediaMetadata): Bitmap = withContext(Dispatchers.IO) {
        val lut = metadata.lutId?.let(contentRepository.lutManager::loadLut) ?: return@withContext bitmap
        contentRepository.imageProcessor.applyLut(
            bitmap = bitmap,
            lutConfig = lut,
            colorRecipeParams = metadata.colorRecipeParams
        )
    }

    /** The display preview already includes its look; only composite the captured photo's frame. */
    suspend fun renderCaptureAnimationFrame(bitmap: Bitmap, metadata: MediaMetadata): Bitmap =
        withContext(Dispatchers.IO) {
            val context = getApplication<Application>()
            val frameId = metadata.frameId ?: return@withContext bitmap
            val manager = contentRepository.frameManager
            val template = manager.loadTemplate(frameId) ?: return@withContext bitmap
            val frameMetadata = manager.resolveFrameLocation(
                template,
                metadata.copy(
                    customProperties = metadata.customProperties.ifEmpty {
                        manager.loadCustomProperties(frameId)
                    }
                )
            )
            // FrameRenderer holds mutable Canvas/Paint state; do not share it with photo export.
            FrameRenderer(context, contentRepository.lutManager).render(bitmap, template, frameMetadata)
        }

    fun handleHistogramUpdate(histogram: IntArray) {
        cameraController.updateHistogram(histogram)
    }

    fun handleMeteringUpdate(totalWeight: Double, weightedSumLuminance: Double) {
        cameraController.calculateAutoMetering(totalWeight, weightedSumLuminance)
    }

    fun handleHighlightPointUpdate(x: Float, y: Float) {
        cameraController.updateHighlightPoint(x, y)
    }

    fun handleEyeFocusInputUpdate(frame: EyeFocusPreviewFrame) {
        val cameraState = state.value
        val acceptsEyeFocus = userPreferencesRepository.current.eyeFocusEnabled &&
            isEyeFocusRuntimeAvailable &&
            cameraState.isPreviewActive &&
            cameraState.isAutoFocus &&
            !cameraState.isHyperfocalFocusEnabled &&
            !cameraState.isCapturing &&
            (cameraState.focusPoint == null || cameraState.focusPointSource == FocusPointSource.EYE)
        if (!acceptsEyeFocus) {
            frame.bitmap.recycle()
            completeEyeFocusInput()
            return
        }

        if (
            !previewEyeFocusProcessor.processFrame(
                frame = frame,
                detectEyeTarget = acceptsEyeFocus,
                createFaceMask = false,
            )
        ) {
            frame.bitmap.recycle()
            completeEyeFocusInput()
        }
    }

    private fun handleEyeFocusTarget(target: PreviewEyeFocusProcessor.EyeTarget) {
        val cameraState = state.value
        if (
            !userPreferencesRepository.current.eyeFocusEnabled ||
            !isEyeFocusRuntimeAvailable ||
            !cameraState.isPreviewActive ||
            !cameraState.isAutoFocus ||
            cameraState.isHyperfocalFocusEnabled ||
            cameraState.isCapturing ||
            (cameraState.focusPoint != null && cameraState.focusPointSource == FocusPointSource.MANUAL)
        ) {
            return
        }

        cameraController.updateEyeFocusTarget(target.x, target.y, target.viewportAspectRatio)
        if (!cameraState.supportsPointAutoFocus) {
            return
        }

        val now = SystemClock.elapsedRealtime()
        val previousPoint = lastEyeFocusTriggerPoint
        val elapsed = now - lastEyeFocusTriggerElapsedMs
        val moved = previousPoint != null && hypot(
            target.x - previousPoint.first,
            target.y - previousPoint.second,
        ) >= EYE_FOCUS_MOVE_THRESHOLD
        val retryAfterFailure = cameraState.focusPointSource == FocusPointSource.EYE &&
            cameraState.focusSuccess == false && elapsed >= EYE_FOCUS_RETRY_INTERVAL_MS
        val periodicRefresh = previousPoint != null && elapsed >= EYE_FOCUS_REFRESH_INTERVAL_MS
        val shouldTrigger = previousPoint == null || moved || retryAfterFailure || periodicRefresh
        if (shouldTrigger && !cameraState.isFocusing && elapsed >= EYE_FOCUS_MIN_TRIGGER_INTERVAL_MS) {
            lastEyeFocusTriggerPoint = Pair(target.x, target.y)
            lastEyeFocusTriggerElapsedMs = now
            cameraController.focusOnNormalizedPoint(
                normX = target.x,
                normY = target.y,
                source = FocusPointSource.EYE,
                previewViewAspectRatio = target.viewportAspectRatio,
            )
        }
    }

    private fun completeEyeFocusInput() {
        isEyeFocusBusy = false
        glSurfaceView?.setEyeFocusBusy(false)
    }

    private fun resetEyeFocusTracking(cancelCameraFocus: Boolean, reason: String) {
        lastEyeFocusTriggerPoint = null
        lastEyeFocusTriggerElapsedMs = 0L
        if (cancelCameraFocus) {
            cameraController.cancelEyeFocus(reason)
        }
    }

    fun setFrame(frameId: String?) {
        if (currentFrameId == frameId) return
        currentFrameId = frameId
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(frameId = SettingValue(frameId))
            )
        }
    }

    /**
     * 获取边框的自定义属性
     */
    suspend fun getFrameCustomProperties(frameId: String): Map<String, String> {
        return contentRepository.frameManager.loadCustomProperties(frameId)
    }

    /**
     * 保存边框的自定义属性
     */
    suspend fun saveFrameCustomProperties(frameId: String, properties: Map<String, String>) {
        contentRepository.frameManager.saveCustomProperties(frameId, properties)
    }

    fun loadFrameEditorDraft(frameId: String?, imageFrame: Boolean = false): FrameEditorDraft {
        return contentRepository.frameManager.createEditorDraft(frameId, imageFrame)
    }

    suspend fun saveFrameEditorDraft(draft: FrameEditorDraft): String? = withContext(Dispatchers.IO) {
        val savedId = contentRepository.frameManager.saveEditorDraft(draft)
        if (savedId != null) {
            contentRepository.refreshCustomContent()
        }
        savedId
    }

    fun importFrameEditorImage(uri: Uri, frameIdHint: String? = null): String? {
        return contentRepository.frameManager.importEditorFrameImage(uri, frameIdHint)
    }

    fun readFrameEditorImageDesignSize(path: String) =
        contentRepository.frameRenderer.readImageFrameDesignSize(path)

    suspend fun renderFrameEditorPreview(draft: FrameEditorDraft, selectionColor: Int? = null): Bitmap =
        withContext(Dispatchers.Default) {
            val source = FramePreviewFactory.createPreviewBitmap(draft.layout.designSize)
            val template = draft.toTemplate(draft.editableFrameId ?: draft.sourceFrameId ?: "preview_frame")
            val metadata = FramePreviewFactory.createPreviewMetadata(source.width, source.height)
            val selectedId = draft.effectiveSelectedElementId
            val selectedElement = template.elements.getOrNull(draft.elements.indexOfFirst { it.draftId == selectedId })
                ?: template.elementsTop?.getOrNull(draft.elementsTop.orEmpty().indexOfFirst { it.draftId == selectedId })
            val selection = if (selectionColor != null && selectedElement != null) {
                FramePreviewSelection(selectedElement, selectionColor)
            } else null
            var rendered: Bitmap? = null
            try {
                contentRepository.frameRenderer.render(source, template, metadata, selection).also { rendered = it }
            } finally {
                if (rendered !== source) source.recycle()
            }
        }

    // ==================== 延时拍摄和网格线相关方法 ====================

    /** 拍照模式：YUV 多帧降噪。 */
    fun setUseJpgMax(enabled: Boolean) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(useJpgMax = SettingValue(enabled))
            )
        }
    }

    fun setJpgMultiFrameDenoiseFrameCount(count: Int) {
        val normalizedCount = MultiFrameConfig.normalizeDenoiseFrameCount(count)
        cameraController.setJpgMultiFrameDenoiseFrameCount(normalizedCount)
        viewModelScope.launch {
            userPreferencesRepository.update { jpgMultiFrameDenoiseFrameCount = normalizedCount }
        }
    }

    fun setJpgMultiFrameDenoiseOutputScale(scale: Float) {
        viewModelScope.launch {
            userPreferencesRepository.update { jpgMultiFrameDenoiseOutputScale = MultiFrameConfig.normalizeOutputScale(scale) }
        }
    }

    fun setHdrPlusFrameCount(count: Int) {
        val normalizedCount = MultiFrameConfig.normalizeHdrPlusFrameCount(
            count,
            bracketExposureEnabled = cameraController.state.value.hdrPlusBracketExposureEnabled,
        )
        viewModelScope.launch {
            userPreferencesRepository.update { hdrPlusFrameCount = normalizedCount }
        }
    }

    fun setHdrPlusBracketExposureEnabled(enabled: Boolean) {
        cameraController.setHdrPlusBracketExposureEnabled(enabled)
        viewModelScope.launch {
            userPreferencesRepository.update { hdrPlusBracketExposureEnabled = enabled }
        }
    }

    fun setRawProcessingMode(mode: RawProcessingMode) {
        cameraController.setRawProcessingMode(mode)
        viewModelScope.launch {
            userPreferencesRepository.update { rawProcessingMode = mode }
        }
    }

    fun setRawDemosaicAlgorithm(algorithm: RawDemosaicAlgorithm) {
        viewModelScope.launch {
            userPreferencesRepository.update { rawDemosaicAlgorithm = algorithm }
        }
    }

    fun setRawMaxOutputScale(scale: Float) {
        userPreferencesRepository.updateAsync { rawMaxOutputScale = scale }
    }

    fun setRawOutputUpscaleMode(mode: RawOutputUpscaleMode) {
        userPreferencesRepository.updateAsync { rawOutputUpscaleMode = mode }
    }

    private fun shouldEnableLivePhoto(prefs: UserPreferences): Boolean {
        // RAWmax supports Live Photo. A saved JPGmax preference is inactive in RAW mode.
        val activeUseJpgMax = prefs.useJpgMax && !prefs.useRaw
        return prefs.useLivePhoto && !activeUseJpgMax && !prefs.useMultipleExposure &&
            prefs.captureMode.isPhoto
    }

    /**
     * 设置是否启用 Live Photo
     */
    fun setUseLivePhoto(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                applyCameraFeatureUpdate(
                    CameraFeatureUpdate(
                        useJpgMax = SettingValue(false),
                        useMultipleExposure = SettingValue(false),
                    )
                )
            }
            cameraController.setUseLivePhoto(enabled)
            userPreferencesRepository.update { useLivePhoto = enabled }
        }
    }

    /**
     * 切换延时拍摄档位（0s → 3s → 5s → 10s → 0s）
     */
    fun toggleTimer() {
        val currentTimer = state.value.timerSeconds
        val nextTimer = when (currentTimer) {
            0 -> 3
            3 -> 5
            5 -> 10
            10 -> 0
            else -> 0
        }
        cameraController.setTimerSeconds(nextTimer)
    }

    /**
     * 切换网格线显示
     */
    fun toggleGrid() {
        userPreferencesRepository.updateAsync { showGrid = !state.value.showGrid }
    }

    fun setGridStyle(style: GridStyle) {
        userPreferencesRepository.updateAsync { gridStyle = style }
    }

    /**
     * 切换 RAW 格式拍摄
     */
    fun toggleRaw() {
        val nextValue = !userPreferencesRepository.current.useRaw
        setUseRaw(nextValue)
    }

    fun setUseRaw(useRaw: Boolean) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(useRaw = SettingValue(useRaw))
            )
        }
    }

    fun setRawPreviewStream(stream: RawPreviewStream) {
        userPreferencesRepository.updateAsync { rawPreviewStream = stream }
    }

    fun setRawCaptureFormat(format: RawCaptureFormat) {
        userPreferencesRepository.updateAsync { rawCaptureFormat = format }
    }

    // ==================== 新增设置项方法 ====================

    fun setEyeFocusEnabled(enabled: Boolean) {
        if (enabled && isEyeFocusRuntimeAvailable) {
            previewEyeFocusProcessor.prewarm()
        } else if (!enabled) {
            previewEyeFocusProcessor.resetTracking()
            resetEyeFocusTracking(cancelCameraFocus = true, reason = "disabled")
        }
        userPreferencesRepository.updateAsync { eyeFocusEnabled = enabled }
    }

    /**
     * 复制边框并把副本插入到原边框后面。
     */
    fun copyFrame(frame: FrameInfo, copyName: String) {
        viewModelScope.launch {
            val newFrameId = withContext(Dispatchers.IO) {
                contentRepository.getCustomImportManager().copyFrame(frame, copyName)
            }
            if (newFrameId != null) {
                withContext(Dispatchers.IO) {
                    val currentOrder = userPreferencesRepository.userPreferences.first().frameOrder.toMutableList()
                    if (currentOrder.isEmpty()) {
                        val allIds = availableFrameList.map { it.id }.toMutableList()
                        val index = allIds.indexOf(frame.id)
                        if (index != -1) {
                            allIds.add(index + 1, newFrameId)
                        } else {
                            allIds.add(newFrameId)
                        }
                        userPreferencesRepository.update { frameOrder = allIds }
                    } else {
                        val index = currentOrder.indexOf(frame.id)
                        if (index != -1) {
                            currentOrder.add(index + 1, newFrameId)
                        } else {
                            currentOrder.add(newFrameId)
                        }
                        userPreferencesRepository.update { frameOrder = currentOrder }
                    }
                    contentRepository.refreshCustomContent()
                }
            }
        }
    }

    fun importCaptureSound(isBurst: Boolean, uri: Uri) {
        updateCaptureSound(R.string.settings_shutter_sound_import_failed) {
            captureSoundRepository.import(isBurst, uri)
        }
    }

    fun resetCaptureSound(isBurst: Boolean) {
        updateCaptureSound(R.string.settings_shutter_sound_save_failed) {
            captureSoundRepository.reset(isBurst)
        }
    }

    private fun updateCaptureSound(errorMessage: Int, operation: suspend () -> Unit) {
        if (_captureSoundImporting.value) return
        _captureSoundImporting.value = true
        viewModelScope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Cannot update capture sound", e)
                _captureSoundErrors.emit(errorMessage)
            } finally {
                _captureSoundImporting.value = false
            }
        }
    }

    /**
     * 处理音量键按下
     * @return 是否消费了该事件
     */
    fun handleVolumeKey(isUp: Boolean): Boolean {
        val action = userPreferencesRepository.current.volumeKeyAction
        if (action == VolumeKeyAction.NONE) return false

        val currentTime = System.currentTimeMillis()
        if (currentTime - lastVolumeKeyEventTime < VOLUME_KEY_DEBOUNCE_TIME) {
            return true // 还在冷却时间内，消费事件但不做处理
        }
        lastVolumeKeyEventTime = currentTime

        return when (action) {
            VolumeKeyAction.CAPTURE -> {
                capture()
                true
            }

            VolumeKeyAction.EXPOSURE_COMPENSATION -> {
                val currentEV = state.value.exposureCompensation
                val range = state.value.getExposureCompensationRange()
                if (range.lower == 0 && range.upper == 0) return true // 不支持曝光补偿

                if (isUp) {
                    if (currentEV < range.upper) {
                        setExposureCompensation(currentEV + 1)
                    }
                } else {
                    if (currentEV > range.lower) {
                        setExposureCompensation(currentEV - 1)
                    }
                }
                true
            }

            VolumeKeyAction.ZOOM -> {
                handleVolumeZoom(isUp)
                true
            }
        }
    }

    /**
     * 处理音量键变焦切换
     * 逻辑：切换到下一个/上一个 ZoomStop
     */
    private fun handleVolumeZoom(isUp: Boolean) {
        val currentState = state.value
        val availableCameras = currentState.availableCameras
        val currentCamera = currentState.getCurrentCameraInfo() ?: return

        // 1. 获取主摄
        val mainCamera = availableCameras.find {
            it.lensType == if (currentCamera.lensType == LensType.FRONT) LensType.FRONT else LensType.BACK_MAIN
        } ?: return

        // 2. 计算变焦档位 (逻辑同步自 ZoomControlBar.kt)
        val lensZoomStops = calculateLensZoomStops(availableCameras, currentCamera)
        val zoomStops = allZoomStops(
            lensZoomStops,
            mainCamera,
            currentCamera,
            userPreferences.value.customFocalLengths,
            userPreferences.value.hiddenFocalLengths
        )

        if (zoomStops.isEmpty()) return

        // 3. 找到当前或者最近的档位索引
        val currentZoomRatio = zoomRatioByMain
        var currentIndex = zoomStops.indexOfFirst { abs(it - currentZoomRatio) < 0.05f }

        if (currentIndex == -1) {
            // 如果不在已知档位，找到最近的一个
            currentIndex = zoomStops.indices.minByOrNull { abs(zoomStops[it] - currentZoomRatio) } ?: 0
        }

        // 4. 计算下一个索引
        val nextIndex = if (isUp) {
            (currentIndex + 1).coerceAtMost(zoomStops.lastIndex)
        } else {
            (currentIndex - 1).coerceAtLeast(0)
        }

        if (nextIndex != currentIndex) {
            val targetZoom = zoomStops[nextIndex]

            if (isCurrentLensCustomZoomRatioStop(targetZoom)) {
                setZoomRatio(targetZoom)
                return
            }

            // 5. 检查是否需要切换镜头 (逻辑同步自 ZoomControlBar.kt)
            val optimalLens = findOptimalLens(targetZoom, availableCameras, currentCamera.cameraId)
            if (optimalLens != null && optimalLens.cameraId != currentCamera.cameraId) {
                switchToLensAndSetZoomRatio(optimalLens.cameraId, targetZoom)
            } else {
                setZoomRatio(targetZoom)
            }
        }
    }

    /**
     * 计算变焦档位
     */
    fun calculateLensZoomStops(
        cameras: List<CameraInfo>,
        currentCamera: CameraInfo?
    ): List<Float> {
        val stops = mutableListOf<Float>()

        val filter: (CameraInfo) -> Boolean = if (currentCamera?.lensType == LensType.FRONT) {
            { it.lensType == LensType.FRONT }
        } else {
            { it.lensType != LensType.FRONT && it.lensType != LensType.BACK_MACRO }
        }

        // 添加各个镜头的固有变焦比例
        cameras.filter(filter).forEach { camera ->
            val displayZoomRatio = camera.displayIntrinsicZoomRatio
            if (displayZoomRatio > 0) {
                // 避免添加极其接近的变焦倍率（例如 1.0 和 1.0006）
                if (stops.none { abs(it - displayZoomRatio) < 0.01f }) {
                    stops.add(displayZoomRatio)
                }
            }
        }
        return stops.sorted()
    }

    /**
     * 计算变焦档位
     */
    fun allZoomStops(
        lensZoomStops: List<Float>,
        mainCamera: CameraInfo?,
        currentCamera: CameraInfo?,
        customFocalLengths: List<Float> = emptyList(),
        hiddenFocalLengths: List<Float> = emptyList()
    ): List<Float> {
        val stops = mutableListOf<Float>()

        if (currentCamera?.lensType == LensType.FRONT) {
            stops.addAll(lensZoomStops)
            if (stops.none { abs(it - 2f) <= 0.1f }) {
                stops.add(2f)
            }
            customFocalLengths.forEach { value ->
                CustomFocalLengthValue.toZoomRatio(value, mainCamera, currentCamera)?.let { zoom ->
                    if (stops.none { abs(it - zoom) <= 0.01f }) {
                        stops.add(zoom)
                    }
                }
            }
            return stops.sorted()
        }

        mainCamera ?: return lensZoomStops.sorted()

        // 1. 添加并过滤原生镜头焦段
        if (mainCamera.focalLength35mmEquivalent > 0) {
            val filteredLensStops = lensZoomStops.filter { zoom ->
                val fl = zoom * mainCamera.focalLength35mmEquivalent
                hiddenFocalLengths.none { abs(it - fl) < 0.5f }
            }
            stops.addAll(filteredLensStops)
        } else {
            stops.addAll(lensZoomStops)
        }

        addDefaultMinimumZoomStop(stops, lensZoomStops, mainCamera, hiddenFocalLengths)

        // 2. 添加自定义焦段/倍率 (不参与隐藏过滤)
        customFocalLengths.forEach { value ->
            CustomFocalLengthValue.toZoomRatio(value, mainCamera, currentCamera)?.let { zoom ->
                if (stops.none { abs(it - zoom) <= 0.01f }) {
                    stops.add(zoom)
                }
            }
        }

        return stops.sorted()
    }

    private fun addDefaultMinimumZoomStop(
        stops: MutableList<Float>,
        lensZoomStops: List<Float>,
        mainCamera: CameraInfo,
        hiddenFocalLengths: List<Float> = emptyList()
    ) {
        val mainZoom = mainCamera.displayIntrinsicZoomRatio
        val hasSmallerLens = lensZoomStops.any { it < mainZoom - 0.01f }
        val minimumZoom = mainCamera.minZoom * mainZoom

        if (hasSmallerLens || minimumZoom >= mainZoom - 0.01f) return

        val isHidden = if (mainCamera.focalLength35mmEquivalent > 0) {
            val minimumFocalLength = minimumZoom * mainCamera.focalLength35mmEquivalent
            hiddenFocalLengths.any { abs(it - minimumFocalLength) < 0.5f }
        } else {
            false
        }

        if (!isHidden && stops.none { abs(it - minimumZoom) <= 0.01f }) {
            stops.add(minimumZoom)
        }
    }

    /**
     * 根据变焦倍率找到最佳镜头
     */
    fun findOptimalLens(
        targetZoom: Float,
        cameras: List<CameraInfo>,
        currentCameraId: String
    ): CameraInfo? {
        if (isVideoLensLocked()) {
            return cameras.firstOrNull { it.cameraId == currentCameraId }
        }
        val currentLensType = cameras.find { it.cameraId == currentCameraId }?.lensType
        val zoomableCameras =
            cameras.filter { if (currentLensType == LensType.FRONT) it.lensType == LensType.FRONT else (it.lensType != LensType.FRONT && it.lensType != LensType.BACK_MACRO) }
        if (zoomableCameras.isEmpty()) return null
        val candidates = zoomableCameras
            .filter { it.displayIntrinsicZoomRatio <= targetZoom + 0.01f }
        val bestZoom = candidates.maxOfOrNull { it.displayIntrinsicZoomRatio }
            ?: zoomableCameras.minOfOrNull { it.displayIntrinsicZoomRatio }
            ?: return null
        val tiedCandidates = candidates.filter { abs(it.displayIntrinsicZoomRatio - bestZoom) <= 0.01f }
            .ifEmpty { zoomableCameras.filter { abs(it.displayIntrinsicZoomRatio - bestZoom) <= 0.01f } }
        return tiedCandidates.firstOrNull { it.cameraId == currentCameraId }
            ?: tiedCandidates.firstOrNull()
    }

    fun isCurrentLensCustomZoomRatioStop(targetZoom: Float): Boolean {
        val currentState = state.value
        val currentCamera = currentState.getCurrentCameraInfo() ?: return false
        val mainCamera = currentState.availableCameras.find {
            it.lensType == if (currentCamera.lensType == LensType.FRONT) LensType.FRONT else LensType.BACK_MAIN
        } ?: return false
        return userPreferences.value.customFocalLengths.any { value ->
            CustomFocalLengthValue.isZoomRatio(value) &&
                    abs((CustomFocalLengthValue.toZoomRatio(value, mainCamera, currentCamera) ?: return@any false) - targetZoom) <= 0.01f
        }
    }

    fun isVideoLensLocked(): Boolean {
        val currentState = state.value
        return currentState.videoConfig.shouldLockLens(
            captureMode = currentState.captureMode,
            isRecording = currentState.videoRecordingState.isRecording
        )
    }

    fun addCustomFocalLength(focalLength: Float) {
        viewModelScope.launch {
            val prefs = userPreferencesRepository.userPreferences.first()
            val list = prefs.customFocalLengths.toMutableList()
            if (list.none { CustomFocalLengthValue.matches(it, focalLength) }) {
                list.add(focalLength)
                userPreferencesRepository.update { customFocalLengths = list.sortedBy { CustomFocalLengthValue.sortKey(it, state.value.getCurrentCameraInfo()) } }
            }
        }
    }

    fun removeCustomFocalLength(focalLength: Float) {
        viewModelScope.launch {
            val prefs = userPreferencesRepository.userPreferences.first()
            val list = prefs.customFocalLengths.toMutableList()
            list.removeAll { CustomFocalLengthValue.matches(it, focalLength) }
            userPreferencesRepository.update { customFocalLengths = list }

            // 如果删除了当前的默认焦段，重置为0
            if (CustomFocalLengthValue.matches(userPreferencesRepository.latest().defaultFocalLength, focalLength)) {
                userPreferencesRepository.update { defaultFocalLength = 0f }
            }
        }
    }

    fun toggleFocalLengthVisibility(focalLength: Float) {
        viewModelScope.launch {
            val prefs = userPreferencesRepository.userPreferences.first()
            val list = prefs.hiddenFocalLengths.toMutableList()
            val index = list.indexOfFirst { abs(it - focalLength) < 0.5f }
            if (index != -1) {
                list.removeAt(index)
            } else {
                list.add(focalLength)
                // 如果隐藏了当前的默认焦段，重置默认焦段为0
                if (abs(userPreferencesRepository.latest().defaultFocalLength - focalLength) < 0.5f) {
                    userPreferencesRepository.update { defaultFocalLength = 0f }
                }
            }
            userPreferencesRepository.update { hiddenFocalLengths = list }
        }
    }

    fun setRawProfile(rawProfile: RawProfile) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                colorSpace = rawProfile.colorSpace
                logCurve = rawProfile.logCurve
                rawLuts = rawLuts + (rawProfile.logCurve.name to rawProfile.rawLut)
            }
        }
    }

    /**
     * 为指定颜色推荐最合适的 LUT 列表
     */
    suspend fun recommendLutsForColor(color: Int): List<LutInfo> = withContext(Dispatchers.IO) {
        contentRepository.lutManager.recommendLutsForColor(color)
    }

    fun setVendorCaptureSettings(lensId: String, settings: VendorCaptureSettings) {
        viewModelScope.launch {
            if (lensId.isBlank()) return@launch
            userPreferencesRepository.update {
                vendorCaptureSettingsByLens = vendorCaptureSettingsByLens.withSettings(lensId, settings)
            }
        }
    }

    fun upsertCustomVendorKey(key: CustomVendorKey) {
        viewModelScope.launch {
            userPreferencesRepository.update { customVendorKeySettings = customVendorKeySettings.upsert(key) }
        }
    }

    fun removeCustomVendorKey(id: String) {
        viewModelScope.launch {
            userPreferencesRepository.update { customVendorKeySettings = customVendorKeySettings.remove(id) }
        }
    }

    fun upsertCustomSessionMode(
        rule: CustomSessionModeRule,
        replacing: CustomSessionModeRule? = null,
    ) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                customSessionModeSettings = customSessionModeSettings.upsert(rule, replacing)
            }
        }
    }

    fun removeCustomSessionMode(target: CustomSessionModeTarget, lensId: String?) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                customSessionModeSettings = customSessionModeSettings.remove(target, lensId)
            }
        }
    }

    /**
     * 设置摄像头方向偏移
     * @param cameraId 摄像头 ID
     * @param offset 旋转偏移角度 (0, 90, 180, 270)
     */
    fun setCameraOrientationOffset(cameraId: String, offset: Int) {
        require(offset in listOf(0, 90, 180, 270)) { "Offset must be 0, 90, 180, or 270" }
        viewModelScope.launch {
            userPreferencesRepository.update {
                cameraOrientationOffsets = cameraOrientationOffsets + (cameraId to offset)
            }
        }
    }

    fun getPhotoResolutionOptions(camera: CameraInfo): Camera2Controller.PhotoResolutionOptions {
        return cameraController.getPhotoResolutionOptions(camera)
    }

    fun setPhotoPreviewResolution(cameraId: String, size: Size?) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                photoPreviewResolutions = if (size == null) {
                    photoPreviewResolutions - cameraId
                } else {
                    photoPreviewResolutions + (cameraId to size)
                }
            }
        }
    }

    fun setPhotoCaptureResolution(cameraId: String, size: Size?) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                photoCaptureResolutions = if (size == null) {
                    photoCaptureResolutions - cameraId
                } else {
                    photoCaptureResolutions + (cameraId to size)
                }
            }
        }
    }

    fun saveZoomDisplayMode(mode: ZoomDisplayMode) {
        viewModelScope.launch {
            userPreferencesRepository.update { zoomDisplayMode = mode.name }
        }
    }

    fun setCustomLensIds(value: String) {
        viewModelScope.launch {
            val lensIds = value.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            userPreferencesRepository.update { customLensIds = lensIds }
            cameraController.refreshCameraList()
        }
    }

    fun setLensIdBlacklist(value: String) {
        viewModelScope.launch {
            val lensIds = value.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            userPreferencesRepository.update { lensIdBlacklist = lensIds }
            cameraController.refreshCameraList()
        }
    }

    fun addIszLensConfig(
        baseCameraId: String,
        iszZoomRatio: Float,
        isMacro: Boolean,
        portraitRawBlackBorderCrop: RawBlackBorderCrop,
        rawDngMetadataCorrections: IszRawDngMetadataCorrections,
        settings: VendorCaptureSettings
    ) {
        viewModelScope.launch {
            val normalizedBaseCameraId = baseCameraId.trim()
            if (normalizedBaseCameraId.isEmpty() || !iszZoomRatio.isFinite() || iszZoomRatio < 1f) return@launch

            val baseCamera = state.value.availableCameras.firstOrNull {
                it.cameraId == normalizedBaseCameraId && !it.isVirtualIszLens
            } ?: return@launch
            val config = IszLensConfig(
                baseCameraId = normalizedBaseCameraId,
                iszZoomRatio = iszZoomRatio,
                isMacro = isMacro,
                rawBlackBorderCrop = IszLensConfig.portraitCropToSensor(
                    portraitCrop = portraitRawBlackBorderCrop,
                    sensorRotation = baseCamera.sensorOrientation,
                ),
                vendorCaptureProfileId = settings.toVirtualLensProfileId()
            )
            userPreferencesRepository.update {
                val assigned = config.withAssignedCameraId(iszLensConfigs, iszLensIdAliases)
                iszLensConfigs = iszLensConfigs.filterNot { it.legacyCameraId == assigned.legacyCameraId } + assigned
                iszLensIdAliases = iszLensIdAliases + (assigned.legacyCameraId to assigned.virtualCameraId)
                vendorCaptureSettingsByLens = vendorCaptureSettingsByLens.withSettings(assigned.virtualCameraId, settings)
                putRawDngMetadataCorrections(assigned.virtualCameraId, rawDngMetadataCorrections)
            }
            cameraController.refreshCameraList()
        }
    }

    fun removeIszLensConfig(config: IszLensConfig) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                iszLensConfigs = iszLensConfigs.filterNot { it.virtualCameraId == config.virtualCameraId }
                vendorCaptureSettingsByLens = vendorCaptureSettingsByLens.withSettings(config.virtualCameraId, VendorCaptureSettings.Empty)
                removeRawDngMetadataCorrections(config.virtualCameraId)
            }
            cameraController.refreshCameraList()
        }
    }

    suspend fun discoverMainCameraIdOptions(): List<String> = withContext(Dispatchers.IO) {
        CameraDiscovery(getApplication()).discoverMainCameraIdOptions()
    }

    suspend fun discoverMacroCameraIdOptions(): List<String> = withContext(Dispatchers.IO) {
        CameraDiscovery(getApplication()).discoverMacroCameraIdOptions()
    }

    fun setPreferredMainCameraId(cameraId: String?) {
        viewModelScope.launch {
            userPreferencesRepository.update { preferredMainCameraId = cameraId }
            cameraController.refreshCameraList()
        }
    }

    fun setPreferredMacroCameraId(cameraId: String?) {
        viewModelScope.launch {
            userPreferencesRepository.update { preferredMacroCameraId = cameraId }
            cameraController.refreshCameraList()
        }
    }

    fun setLogicalCameraBindingWhitelist(value: String) {
        viewModelScope.launch {
            userPreferencesRepository.update { logicalCameraBindingWhitelist = value.split(",") }
            cameraController.refreshCameraList()
        }
    }

    /**
     * 首次打开 CameraDevice 前选择默认焦段，避免先打开主摄再切换。
     */
    private fun applyStartupDefaultFocalLength(focalLength: Float) {
        val currentState = state.value
        val availableCameras = currentState.availableCameras
        val currentCamera = currentState.getCurrentCameraInfo() ?: return

        // 找到主摄来计算变焦倍率
        val mainCamera = availableCameras.find {
            it.lensType == if (currentCamera.lensType == LensType.FRONT) LensType.FRONT else LensType.BACK_MAIN
        } ?: return

        val targetZoom = CustomFocalLengthValue.toZoomRatio(focalLength, mainCamera, currentCamera) ?: return

        if (CustomFocalLengthValue.isZoomRatio(focalLength)) {
            setZoomRatio(targetZoom)
            PLog.d(
                TAG,
                "Applied default focal length: ${CustomFocalLengthValue.displayText(focalLength)} " +
                        "on current lens ${currentCamera.cameraId} (zoom: $targetZoom)"
            )
            return
        }

        // 找到该变焦倍率下的最佳镜头
        val optimalLens = findOptimalLens(targetZoom, availableCameras, currentCamera.cameraId)
        if (optimalLens != null && optimalLens.cameraId != currentCamera.cameraId) {
            cameraController.switchToCameraId(optimalLens.cameraId)
            setZoomRatioForCamera(targetZoom, optimalLens.cameraId)
        } else {
            setZoomRatio(targetZoom)
        }
        PLog.d(TAG, "Applied default focal length: ${CustomFocalLengthValue.displayText(focalLength)} (zoom: $targetZoom)")
    }

    /**
     * 获取摄像头方向偏移
     * @param cameraId 摄像头 ID
     * @return 旋转偏移角度的 Flow
     */
    fun getCameraOrientationOffset(cameraId: String): Flow<Int> {
        return userPreferencesRepository.userPreferences.map { prefs ->
            prefs.cameraOrientationOffsets[cameraId] ?: 0
        }
    }

    fun isFrameOpticallyInverted(timestampNs: Long): Boolean =
        cameraController.isFrameOpticallyInverted(timestampNs)

    /**
     * 保存图片
     */
    private suspend fun saveImage(
        image: SafeImage,
        captureInfo: CaptureInfo,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        settings: CaptureSettingsSnapshot,
    ) {
        try {
            PLog.d(TAG, "saveImage started - dimensions: ${image.width}x${image.height}, format: ${image.format}")
            val context = getApplication<Application>()

            // 保存当前配置信息
            val lutIdToSave = settings.lutId
            val aspectRatio = settings.state.aspectRatio
            val frameIdToSave = settings.frameId
            val retainInternalPhotos = settings.preferences.retainInternalPhotos
            val shouldAutoSave = settings.preferences.effectiveAutoSaveAfterCapture
            val userPrefs: UserPreferences? = settings.preferences
            val isRawCapture = isRawCaptureFormat(image.format)
            val sharpeningValue = resolveCaptureSharpening(
                isRawCapture = isRawCapture,
                tuning = settings.rawTuningSettings,
                isUltraHighResolution = captureInfo.isUltraHighResolutionRaw,
            )
            val denoiseStrengths = resolveCaptureDenoiseStrengths(
                isRawCapture = isRawCapture,
                isMergedCapture = false,
                tuning = settings.rawTuningSettings,
                isUltraHighResolution = captureInfo.isUltraHighResolutionRaw,
            )
            val noiseReductionValue = denoiseStrengths.editableLuma
            val chromaNoiseReductionValue = denoiseStrengths.editableChroma
            val photoQualityValue = settings.preferences.photoQuality
            val droModeString = settings.preferences.droMode
            val droModeForProcessing =
                RawProcessingPreferences.DROMode.fromPersistedName(droModeString)
            val currentCameraId = settings.cameraId

            // 计算旋转角度
            val sensorOrientation = settings.sensorOrientation
            val lensFacing = settings.lensFacing
            val deviceRotation = settings.deviceRotation

            // 基础旋转角度计算
            val baseRotation = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
                (sensorOrientation - deviceRotation + 360) % 360
            } else {
                (sensorOrientation + deviceRotation) % 360
            }

            // 获取用户配置的摄像头方向偏移
            val orientationOffset = settings.photoOrientationOffset(captureInfo)

            // 应用方向偏移
            val rotation = (baseRotation + orientationOffset) % 360

            val shouldMirror = lensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
                    settings.preferences.mirrorFrontCamera

            val baselineTarget = if (isRawCapture) {
                BaselineColorCorrectionTarget.RAW
            } else {
                null
            }
            val isMonochromeCapture = isRawCapture && settings.state.isMonochromeMode
            val monochromeFilter = settings.state.monochromeOpticalFilter
            val monochromeToneStyle = settings.state.monochromeToneStyle
            val rawToneMappingParameters = resolveCaptureRawToneMappingParameters(
                userPrefs = userPrefs,
                cameraId = currentCameraId,
                sensorSizeGroup = settings.sensorSizeGroup,
                monochromeMode = isMonochromeCapture,
                monochromeFilter = monochromeFilter,
                monochromeToneStyle = monochromeToneStyle,
            )
            val defaultHdrEffectEnabled = defaultHdrEffectEnabled(
                hasEmbeddedGainmap = false,
                userPrefs = userPrefs,
            )
            val baselineMetadata = if (isMonochromeCapture) null else resolveBaselineMetadata(baselineTarget, userPrefs)
            val effectiveRawAutoExposure = resolveEffectiveRawAutoExposure(
                userPrefs = userPrefs,
                adaptiveExposureMode = rawToneMappingParameters.adaptiveExposureMode,
                monochromeMode = isMonochromeCapture,
            )
            val spectralFilmSettings = resolveRawSpectralFilmSettings(userPrefs)
            val captureExposureBias = settings.state.exposureBias
            val captureExposureCompensationEv = captureInfo.exposureCompensation ?: 0f
            val resolvedCharacteristics = characteristics ?: run {
                PLog.e(TAG, "Failed to save image: camera characteristics unavailable")
                return
            }
            val cfaCorrectionMode = captureInfo.ultraHighResolutionCfaMode
                ?: userPrefs?.rawCfaCorrectionModes?.get(currentCameraId)
                ?: RawCfaCorrection.MODE_DEFAULT
            val baseCustomProps = RawCaptureExposureCompensationMetadata.write(
                rawProcessingMetadataProperties(userPrefs, includeDemosaicAlgorithm = isRawCapture && !isMonochromeCapture),
                captureExposureCompensationEv,
            )
            val mergedCustomProps = if (isMonochromeCapture) {
                baseCustomProps + mapOf(
                    MonochromeConfig.CUSTOM_PROPERTY_FILTER to monochromeFilter.id,
                    MonochromeConfig.CUSTOM_PROPERTY_CURVE to monochromeToneStyle.id,
                )
            } else {
                baseCustomProps
            }

            // 创建统一的 PhotoMetadata，包含编辑配置和拍摄信息
            val metadata = MediaMetadata(
                lutId = if (isMonochromeCapture) null else lutIdToSave,
                frameId = frameIdToSave,
                colorRecipeParams = settings.recipe,
                photoColorRecipeEdits = settings.photoColorRecipeEdits,
                baselineTarget = baselineMetadata?.first,
                baselineLutId = baselineMetadata?.second,
                baselineColorRecipeParams = baselineMetadata?.third,
                sharpening = sharpeningValue,
                noiseReduction = if (isMonochromeCapture) 0f else noiseReductionValue,
                chromaNoiseReduction = if (isMonochromeCapture) 0f else chromaNoiseReductionValue,
                rawDenoiseValue = if (isMonochromeCapture) 0f else denoiseStrengths.bakedLuma,
                rawChromaDenoiseValue = if (isMonochromeCapture) 0f else denoiseStrengths.bakedChroma,
                captureNoiseReductionLevel = settings.state.photoNoiseReductionLevel,
                rawDcpId = if (isMonochromeCapture) null else userPrefs?.rawDcpId,
                rawCalibrationDcpId = if (isMonochromeCapture) null else userPrefs?.rawCalibrationDcpIdForLens(currentCameraId),
                rawHncsProfileId = userPrefs?.rawHncsProfileId,
                rawHncsRenderIntent = userPrefs?.rawHncsRenderIntent
                    ?: HncsRenderIntent.Standard,
                rawHncsFilmCurveMode = userPrefs?.rawHncsFilmCurveMode
                    ?: HncsFilmCurveMode.Standard,
                rawExposureCompensation = userPrefs?.rawExposureCompensation ?: 0f,
                rawAutoExposure = effectiveRawAutoExposure,
                rawMeteringMode = userPrefs?.meteringMode ?: MeteringMode.SYSTEM_DEFAULT,
                customProperties = mergedCustomProps,
                rawHighlightsAdjustment = userPrefs?.rawHighlightsAdjustment ?: 0f,
                rawShadowsAdjustment = userPrefs?.rawShadowsAdjustment ?: 0f,
                rawBlackPointCorrection = userPrefs?.rawBlackPointCorrection ?: 0f,
                rawWhitePointCorrection = userPrefs?.rawWhitePointCorrection ?: 0f,
                rawLensShadingCorrectionEnabled = userPreferencesRepository.latest().rawLensShadingCorrectionEnabled,
                rawBlackLevelMode = userPrefs?.rawBlackLevelModes?.get(currentCameraId) ?: "Default",
                rawCustomBlackLevel = userPrefs?.rawCustomBlackLevels?.get(currentCameraId) ?: 0f,
                rawWhiteLevelMode = userPrefs?.rawWhiteLevelModes?.get(currentCameraId)
                    ?: RawWhiteLevelCorrection.MODE_DEFAULT,
                rawCustomWhiteLevel = userPrefs?.rawCustomWhiteLevels?.get(currentCameraId) ?: 0f,
                rawCfaCorrectionMode = cfaCorrectionMode,
                cameraId = currentCameraId,
                rawBlackBorderCrop = settings.blackBorderCrop,
                rawRenderingEngine = if (isMonochromeCapture) RawRenderingEngine.Standard else resolveCaptureRawRenderingEngine(userPrefs),
                rawToneMappingParameters = rawToneMappingParameters,
                rawOutputUpscaleMode = RawOutputUpscaleMode.LANCZOS3,
                spectralFilmStock = spectralFilmSettings.stock,
                spectralFilmPrint = spectralFilmSettings.print,
                spectralFilmParameters = spectralFilmSettings.tuning.encodeParameters(),
                fotufilmDocument = resolveRawFotufilmDocument(userPrefs)?.toJson(),
                width = image.width,
                height = image.height,
                ratio = aspectRatio,
                rotation = rotation,
                deviceModel = DeviceUtil.model,
                brand = captureInfo.make,
                dateTaken = captureInfo.captureTime,
                latitude = captureInfo.latitude,
                longitude = captureInfo.longitude,
                altitude = captureInfo.altitude,
                iso = captureInfo.iso,
                shutterSpeed = captureInfo.formatExposureTime(),
                focalLength = captureInfo.formatFocalLength(),
                focalLength35mm = captureInfo.formatFocalLength35mm(),
                aperture = captureInfo.formatAperture(),
                exposureBias = captureExposureBias,
                droMode = droModeString,
                isMirrored = shouldMirror,
                colorSpace = captureInfo.colorSpace,
                computationalAperture = settings.computationalAperture,
                computationalBokehStyle = settings.preferences.defaultBokehStyle.persistedName,
                computationalDepthModel = settings.computationalDepthModel?.await(),
                focusPointX = settings.state.focusPoint?.first,
                focusPointY = settings.state.focusPoint?.second,
                manualHdrEffectEnabled = defaultHdrEffectEnabled,
                captureMode = if (isMonochromeCapture) MonochromeConfig.CAPTURE_MODE_ID else null,
            )

            val livePhotoVideoDeferred = settings.livePhotoVideo
            val photoId =
                GalleryManager.preparePhoto(
                    context,
                    metadata,
                    captureResult,
                    settings.displayThumbnail,
                    settings.state.isLivePhotoEnabled,
                    1.0f,
                    includeCropRegionInOutputSize = shouldIncludeCropRegionInOutputSize(image.format),
                    photoId = settings.photoId,
                )
            if (photoId == null) {
                PLog.e(TAG, "Failed to save image")
                return
            }

            val saved = withContext(Dispatchers.IO) {
                GalleryManager.saveVideo(context, photoId, livePhotoVideoDeferred)

                GalleryManager.savePhoto(
                    context,
                    photoId,
                    image,
                    settings.originalThumbnail,
                    rotation,
                    aspectRatio,
                    resolvedCharacteristics,
                    captureResult,
                    shouldAutoSave,
                    contentRepository.photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQualityValue,
                    exposureBias = captureExposureBias,
                    captureExposureCompensationEv = captureExposureCompensationEv,
                    exportDngWithRawExport = settings.preferences.exportDngWithRawExport,
                    retainInternalRaw = settings.preferences.effectiveRetainInternalRaw,
                    retainInternalPhoto = retainInternalPhotos,
                    rawNoiseProfileId = settings.rawTuningSettings.rawNoiseProfileId,
                    imagingTuningJson = if (isRawCapture) settings.rawTuningImaging.json else null,
                )
            }
            if (isRawCapture && !saved) return
            PLog.d(TAG, "Image saved: $photoId, LUT: $lutIdToSave, Frame: $frameIdToSave")
            markCapturedThumbnailSaved(settings, photoId)
            _imageSavedEvent.emit(photoId)
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save image", e)
        } finally {
            image.close()
        }
    }

    private suspend fun saveVideoSnapshot(
        bitmap: Bitmap,
        look: CameraLutLook,
        frameId: String?,
        shouldMirror: Boolean,
        captureState: CameraState,
    ) {
        try {
            val context = getApplication<Application>()
            val latestPrefs = userPreferencesRepository.latest()
            val retainInternalPhotos = latestPrefs.retainInternalPhotos
            val shouldAutoSave = latestPrefs.effectiveAutoSaveAfterCapture
            val sharpeningValue = 0f
            val noiseReductionValue = 0f
            val chromaNoiseReductionValue = 0f
            val photoQualityValue = latestPrefs.photoQuality
            val userPrefs = userPreferencesRepository.userPreferences.firstOrNull()
            val currentCameraId = captureState.currentCameraId
            val effectiveRawAutoExposure = false
            val spectralFilmSettings = resolveRawSpectralFilmSettings(userPrefs)
            val captureInfo = cameraController.rebuildCaptureInfo(
                result = null,
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                latitude = captureState.latitude,
                longitude = captureState.longitude,
                captureState = captureState,
            )
            val computationalAperture = if (captureState.isVirtualApertureEnabled) {
                captureState.virtualAperture
            } else {
                null
            }

            val metadata = MediaMetadata(
                lutId = look.id,
                frameId = frameId,
                colorRecipeParams = look.recipe,
                photoColorRecipeEdits = look.photoColorRecipeEdits(),
                sharpening = sharpeningValue,
                noiseReduction = noiseReductionValue,
                chromaNoiseReduction = chromaNoiseReductionValue,
                captureNoiseReductionLevel = captureState.nrLevel,
                rawDcpId = userPrefs?.rawDcpId,
            rawCalibrationDcpId = userPrefs?.rawCalibrationDcpIdForLens(currentCameraId),
                rawHncsProfileId = userPrefs?.rawHncsProfileId,
                rawHncsRenderIntent = userPrefs?.rawHncsRenderIntent
                    ?: HncsRenderIntent.Standard,
                rawHncsFilmCurveMode = userPrefs?.rawHncsFilmCurveMode
                    ?: HncsFilmCurveMode.Standard,
                rawExposureCompensation = userPrefs?.rawExposureCompensation ?: 0f,
                rawAutoExposure = effectiveRawAutoExposure,
                rawMeteringMode = userPrefs?.meteringMode ?: MeteringMode.SYSTEM_DEFAULT,
                customProperties = rawProcessingMetadataProperties(userPrefs),
                rawHighlightsAdjustment = userPrefs?.rawHighlightsAdjustment ?: 0f,
                rawShadowsAdjustment = userPrefs?.rawShadowsAdjustment ?: 0f,
                rawBlackPointCorrection = userPrefs?.rawBlackPointCorrection ?: 0f,
                rawWhitePointCorrection = userPrefs?.rawWhitePointCorrection ?: 0f,
                rawLensShadingCorrectionEnabled = userPreferencesRepository.latest().rawLensShadingCorrectionEnabled,
                rawBlackLevelMode = userPrefs?.rawBlackLevelModes?.get(currentCameraId) ?: "Default",
                rawCustomBlackLevel = userPrefs?.rawCustomBlackLevels?.get(currentCameraId) ?: 0f,
                rawWhiteLevelMode = userPrefs?.rawWhiteLevelModes?.get(currentCameraId)
                    ?: RawWhiteLevelCorrection.MODE_DEFAULT,
                rawCustomWhiteLevel = userPrefs?.rawCustomWhiteLevels?.get(currentCameraId) ?: 0f,
                rawCfaCorrectionMode = userPrefs?.rawCfaCorrectionModes?.get(currentCameraId) ?: RawCfaCorrection.MODE_DEFAULT,
                cameraId = currentCameraId,
                rawBlackBorderCrop = currentRawBlackBorderCrop(),
                rawRenderingEngine = resolveCaptureRawRenderingEngine(userPrefs),
                rawToneMappingParameters = resolveCaptureRawToneMappingParameters(
                    userPrefs, currentCameraId, captureState.getCurrentCameraInfo()?.sensorSizeGroup,
                ),
                spectralFilmStock = spectralFilmSettings.stock,
                spectralFilmPrint = spectralFilmSettings.print,
                spectralFilmParameters = spectralFilmSettings.tuning.encodeParameters(),
                fotufilmDocument = resolveRawFotufilmDocument(userPrefs)?.toJson(),
                width = bitmap.width,
                height = bitmap.height,
                rotation = 0,
                deviceModel = DeviceUtil.model,
                brand = captureInfo.make,
                dateTaken = captureInfo.captureTime,
                latitude = captureInfo.latitude,
                longitude = captureInfo.longitude,
                altitude = captureInfo.altitude,
                iso = captureInfo.iso,
                shutterSpeed = captureInfo.formatExposureTime(),
                focalLength = captureInfo.formatFocalLength(),
                focalLength35mm = captureInfo.formatFocalLength35mm(),
                aperture = captureInfo.formatAperture(),
                exposureBias = captureState.exposureBias,
                droMode = userPreferencesRepository.current.droMode,
                isMirrored = shouldMirror,
                colorSpace = captureInfo.colorSpace,
                computationalAperture = computationalAperture,
                computationalBokehStyle = (userPrefs ?: userPreferencesRepository.current).defaultBokehStyle.persistedName,
                focusPointX = captureState.focusPoint?.first,
                focusPointY = captureState.focusPoint?.second,
                captureMode = "video_snapshot"
            )

            val photoId = GalleryManager.preparePhoto(
                context,
                metadata,
                null,
                bitmap,
                false,
                1.0f,
                outputDimensionsFinal = true
            )
            if (photoId == null) {
                PLog.e(TAG, "Failed to prepare video snapshot")
                return
            }

            withContext(Dispatchers.IO) {
                GalleryManager.saveBitmapPhoto(
                    context,
                    photoId,
                    bitmap,
                    shouldAutoSave,
                    contentRepository.photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQualityValue,
                    retainInternalPhoto = retainInternalPhotos,
                )
            }
            PLog.d(TAG, "Video snapshot saved: $photoId, ${bitmap.width}x${bitmap.height}")
            _imageSavedEvent.emit(photoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save video snapshot", e)
        }
    }

    private fun rawStackFrame(
        image: SafeImage,
        captureResult: CaptureResult?,
        metadata: CapturedFrameMetadata?,
        characteristics: CameraCharacteristics?,
    ): RawStackFrame {
        val role = when (
            metadata?.multiFrameCaptureRole
                ?: (captureResult?.request?.operationTag as? MultiFrameCaptureRole)
        ) {
            MultiFrameCaptureRole.SHORT -> RawBurstFrameRole.HIGHLIGHT_SHORT
            MultiFrameCaptureRole.LONG -> RawBurstFrameRole.SHADOW_LONG
            else -> RawBurstFrameRole.NORMAL
        }
        return RawStackFrame(
            image = image,
            sensorTimestampNs = metadata?.sensorTimestampNs ?: image.timestamp,
            frameNumber = metadata?.frameNumber ?: -1L,
            exposureTimeNs = metadata?.exposureTimeNs
                ?: captureResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                ?: 0L,
            sensitivityIso = metadata?.sensitivityIso
                ?: captureResult?.get(CaptureResult.SENSOR_SENSITIVITY)
                ?: 0,
            minimumSensitivityIso = metadata?.minimumSensitivityIso ?: 0,
            maximumAnalogSensitivityIso = metadata?.maximumAnalogSensitivityIso ?: 0,
            exposureProduct = metadata?.exposureProduct
                ?: captureResult?.let(::captureExposureProduct)
                ?: if (role == RawBurstFrameRole.NORMAL) 1.0 else 0.0,
            desiredExposureProduct = if (metadata != null) {
                metadata.desiredExposureProduct
            } else {
                captureResult?.let { RawExposureMath.requestedProductOrNull(it.request) }
            },
            focusDistanceDiopters = metadata?.focusDistanceDiopters
                ?: captureResult?.get(CaptureResult.LENS_FOCUS_DISTANCE)
                ?: Float.NaN,
            lensState = metadata?.lensState ?: captureResult?.get(CaptureResult.LENS_STATE),
            rollingShutterSkewNs = metadata?.rollingShutterSkewNs
                ?: captureResult?.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW),
            gyroWindow = metadata?.gyroWindow,
            channelNoiseProfile = metadata?.channelNoiseProfile,
            dynamicBlackLevelByCfaPosition = metadata
                ?.dynamicBlackLevelByCfaPosition
                ?.copyOf()
                ?: captureResult
                    ?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
                    ?.takeIf { it.size >= 4 }
                    ?.copyOf(4),
            role = role,
            fromRawZsl = metadata?.fromRawZsl == true,
            captureResult = captureResult,
            captureCharacteristics = characteristics,
        )
    }

    private suspend fun processStacking(
        frames: List<RawStackFrame>,
        captureInfo: CaptureInfo,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        rawMaxHdrFusionEnabled: Boolean,
        settings: CaptureSettingsSnapshot,
    ) {
        try {
            val images = frames.map { it.image }
            PLog.d(TAG, "processStacking started - image size ${images.size}")
            val context = getApplication<Application>()

            // 保存当前配置信息
            val lutIdToSave = settings.lutId
            val aspectRatio = settings.state.aspectRatio
            val frameIdToSave = settings.frameId
            val retainInternalPhotos = settings.preferences.retainInternalPhotos
            val shouldAutoSave = settings.preferences.effectiveAutoSaveAfterCapture
            val isRawStack = images.firstOrNull()?.format?.let(::isRawCaptureFormat) == true
            val userPrefs: UserPreferences? = settings.preferences
            val sharpeningValue = resolveCaptureSharpening(
                isRawCapture = isRawStack,
                tuning = settings.rawTuningSettings,
                isUltraHighResolution = captureInfo.isUltraHighResolutionRaw,
            )
            val denoiseStrengths = resolveCaptureDenoiseStrengths(
                isRawCapture = isRawStack,
                isMergedCapture = true,
                tuning = settings.rawTuningSettings,
                isUltraHighResolution = captureInfo.isUltraHighResolutionRaw,
            )
            val noiseReductionValue = denoiseStrengths.editableLuma
            val chromaNoiseReductionValue = denoiseStrengths.editableChroma
            val photoQualityValue = settings.preferences.photoQuality
            val droModeString = settings.preferences.droMode
            val currentCameraId = settings.cameraId

            // 计算旋转角度
            val sensorOrientation = settings.sensorOrientation
            val lensFacing = settings.lensFacing
            val deviceRotation = settings.deviceRotation

            // 基础旋转角度计算
            val baseRotation = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
                (sensorOrientation - deviceRotation + 360) % 360
            } else {
                (sensorOrientation + deviceRotation) % 360
            }

            val shouldMirror = lensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
                    settings.preferences.mirrorFrontCamera

            // 获取用户配置的摄像头方向偏移
            val orientationOffset = settings.photoOrientationOffset(captureInfo)

            // 应用方向偏移
            val rotation = (baseRotation + orientationOffset) % 360

            val isMonochromeStack = isRawStack && settings.state.isMonochromeMode
            val monochromeFilter = settings.state.monochromeOpticalFilter
            val monochromeToneStyle = settings.state.monochromeToneStyle
            val rawUpscaleMode = if (isMonochromeStack) {
                RawOutputUpscaleMode.LANCZOS3
            } else {
                settings.rawTuningSettings.rawOutputUpscaleMode
            }
            val superResScale = when {
                captureInfo.isUltraHighResolutionRaw -> 1f
                isMonochromeStack -> 1f
                isRawStack && settings.preferences.useRawMax ->
                    settings.rawTuningSettings.rawMaxOutputScale
                isRawStack -> 1f
                else -> MultiFrameConfig.normalizeOutputScale(
                    userPrefs?.jpgMultiFrameDenoiseOutputScale
                        ?: MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE
                )
            }
            val useSuperRes = superResScale > MultiFrameConfig.MIN_OUTPUT_SCALE
            if (isRawStack) {
                PLog.i(
                    TAG,
                    "RAWmax Sabre " +
                        "upscaleMode=${rawUpscaleMode.name} outputScale=$superResScale " +
                        "superResolution=$useSuperRes monochrome=$isMonochromeStack",
                )
            }

            val baselineTarget = if (isRawStack && !isMonochromeStack) {
                BaselineColorCorrectionTarget.RAW
            } else {
                null
            }
            val rawToneMappingParameters = resolveCaptureRawToneMappingParameters(
                userPrefs = userPrefs,
                cameraId = currentCameraId,
                sensorSizeGroup = settings.sensorSizeGroup,
                monochromeMode = isMonochromeStack,
                monochromeFilter = monochromeFilter,
                monochromeToneStyle = monochromeToneStyle,
            )
            val defaultHdrEffectEnabled = defaultHdrEffectEnabled(
                hasEmbeddedGainmap = false,
                userPrefs = userPrefs,
            )
            val baselineMetadata = if (isMonochromeStack) null else resolveBaselineMetadata(baselineTarget, userPrefs)
            val effectiveRawAutoExposure = resolveEffectiveRawAutoExposure(
                userPrefs = userPrefs,
                adaptiveExposureMode = rawToneMappingParameters.adaptiveExposureMode,
                monochromeMode = isMonochromeStack,
            )
            val spectralFilmSettings = resolveRawSpectralFilmSettings(userPrefs)
            val captureExposureBias = settings.state.exposureBias
            val captureExposureCompensationEv = captureInfo.exposureCompensation ?: 0f
            val cfaCorrectionMode = captureInfo.ultraHighResolutionCfaMode
                ?: userPrefs?.rawCfaCorrectionModes?.get(currentCameraId)
                ?: RawCfaCorrection.MODE_DEFAULT
            val stackBaseCustomProps = RawCaptureExposureCompensationMetadata.write(
                rawProcessingMetadataProperties(userPrefs),
                captureExposureCompensationEv,
            )
            val stackCustomProps = if (isMonochromeStack) {
                stackBaseCustomProps + mapOf(
                    MonochromeConfig.CUSTOM_PROPERTY_FILTER to monochromeFilter.id,
                    MonochromeConfig.CUSTOM_PROPERTY_CURVE to monochromeToneStyle.id,
                )
            } else {
                stackBaseCustomProps
            }

            // 创建统一的 PhotoMetadata，包含编辑配置和拍摄信息
            val metadata = MediaMetadata(
                lutId = if (isMonochromeStack) null else lutIdToSave,
                frameId = frameIdToSave,
                colorRecipeParams = settings.recipe,
                photoColorRecipeEdits = settings.photoColorRecipeEdits,
                baselineTarget = baselineMetadata?.first,
                baselineLutId = baselineMetadata?.second,
                baselineColorRecipeParams = baselineMetadata?.third,
                sharpening = sharpeningValue,
                noiseReduction = if (isMonochromeStack) 0f else noiseReductionValue,
                chromaNoiseReduction = if (isMonochromeStack) 0f else chromaNoiseReductionValue,
                rawDenoiseValue = if (isMonochromeStack) 0f else denoiseStrengths.bakedLuma,
                rawChromaDenoiseValue = if (isMonochromeStack) 0f else denoiseStrengths.bakedChroma,
                captureNoiseReductionLevel = settings.state.photoNoiseReductionLevel,
                rawDcpId = if (isMonochromeStack) null else userPrefs?.rawDcpId,
                rawCalibrationDcpId = if (isMonochromeStack) null else userPrefs?.rawCalibrationDcpIdForLens(currentCameraId),
                rawHncsProfileId = userPrefs?.rawHncsProfileId,
                rawHncsRenderIntent = userPrefs?.rawHncsRenderIntent
                    ?: HncsRenderIntent.Standard,
                rawHncsFilmCurveMode = userPrefs?.rawHncsFilmCurveMode
                    ?: HncsFilmCurveMode.Standard,
                rawExposureCompensation = userPrefs?.rawExposureCompensation ?: 0f,
                rawAutoExposure = effectiveRawAutoExposure,
                rawMeteringMode = userPrefs?.meteringMode ?: MeteringMode.SYSTEM_DEFAULT,
                customProperties = stackCustomProps,
                rawHighlightsAdjustment = userPrefs?.rawHighlightsAdjustment ?: 0f,
                rawShadowsAdjustment = userPrefs?.rawShadowsAdjustment ?: 0f,
                rawBlackPointCorrection = userPrefs?.rawBlackPointCorrection ?: 0f,
                rawWhitePointCorrection = userPrefs?.rawWhitePointCorrection ?: 0f,
                rawLensShadingCorrectionEnabled = userPreferencesRepository.latest().rawLensShadingCorrectionEnabled,
                rawBlackLevelMode = userPrefs?.rawBlackLevelModes?.get(currentCameraId) ?: "Default",
                rawCustomBlackLevel = userPrefs?.rawCustomBlackLevels?.get(currentCameraId) ?: 0f,
                rawWhiteLevelMode = userPrefs?.rawWhiteLevelModes?.get(currentCameraId)
                    ?: RawWhiteLevelCorrection.MODE_DEFAULT,
                rawCustomWhiteLevel = userPrefs?.rawCustomWhiteLevels?.get(currentCameraId) ?: 0f,
                rawCfaCorrectionMode = cfaCorrectionMode,
                cameraId = currentCameraId,
                rawBlackBorderCrop = settings.blackBorderCrop,
                rawRenderingEngine = if (isMonochromeStack) RawRenderingEngine.Standard else resolveCaptureRawRenderingEngine(userPrefs),
                rawToneMappingParameters = rawToneMappingParameters,
                rawOutputUpscaleMode = rawUpscaleMode,
                spectralFilmStock = spectralFilmSettings.stock,
                spectralFilmPrint = spectralFilmSettings.print,
                spectralFilmParameters = spectralFilmSettings.tuning.encodeParameters(),
                fotufilmDocument = resolveRawFotufilmDocument(userPrefs)?.toJson(),
                width = MultiFrameConfig.scaledRawOutputDimension(images[0].width, superResScale),
                height = MultiFrameConfig.scaledRawOutputDimension(images[0].height, superResScale),
                ratio = aspectRatio,
                rotation = rotation,
                deviceModel = DeviceUtil.model,
                brand = captureInfo.make,
                dateTaken = captureInfo.captureTime,
                latitude = captureInfo.latitude,
                longitude = captureInfo.longitude,
                altitude = captureInfo.altitude,
                iso = captureInfo.iso,
                shutterSpeed = captureInfo.formatExposureTime(),
                focalLength = captureInfo.formatFocalLength(),
                focalLength35mm = captureInfo.formatFocalLength35mm(),
                aperture = captureInfo.formatAperture(),
                exposureBias = captureExposureBias,
                droMode = droModeString,
                isMirrored = shouldMirror,
                colorSpace = captureInfo.colorSpace,
                computationalAperture = settings.computationalAperture,
                computationalBokehStyle = settings.preferences.defaultBokehStyle.persistedName,
                computationalDepthModel = settings.computationalDepthModel?.await(),
                focusPointX = settings.state.focusPoint?.first,
                focusPointY = settings.state.focusPoint?.second,
                manualHdrEffectEnabled = defaultHdrEffectEnabled,
                captureMode = when {
                    isMonochromeStack -> MonochromeConfig.CAPTURE_MODE_ID
                    isRawStack -> null
                    else -> "jpg_max"
                },
            )

            val livePhotoVideoDeferred = settings.livePhotoVideo

            val photoId = GalleryManager.preparePhoto(
                context,
                metadata,
                captureResult,
                settings.displayThumbnail,
                settings.state.isLivePhotoEnabled,
                superResScale,
                includeCropRegionInOutputSize = images.firstOrNull()?.let {
                    shouldIncludeCropRegionInOutputSize(it.format)
                } ?: false,
                photoId = settings.photoId,
            )
            if (photoId == null) {
                PLog.e(TAG, "Failed to save burst image")
                return
            }

            val saved = withContext(Dispatchers.IO) {
                GalleryManager.saveVideo(context, photoId, livePhotoVideoDeferred)

                GalleryManager.saveStackedPhoto(
                    context,
                    photoId,
                    images,
                    rotation,
                    aspectRatio,
                    characteristics,
                    captureResult,
                    shouldAutoSave,
                    contentRepository.photoProcessor,
                    sharpeningValue,
                    noiseReductionValue,
                    chromaNoiseReductionValue,
                    photoQualityValue,
                    useSuperResolution = useSuperRes,
                    superResolutionScale = superResScale,
                    exposureBias = captureExposureBias,
                    captureExposureCompensationEv = captureExposureCompensationEv,
                    exportDngWithRawExport = settings.preferences.exportDngWithRawExport,
                    retainInternalRaw = settings.preferences.effectiveRetainInternalRaw,
                    retainInternalPhoto = retainInternalPhotos,
                    capturePreviewThumbnail = settings.originalThumbnail,
                    rawStackFrames = frames,
                    rawMaxHdrFusionEnabled = rawMaxHdrFusionEnabled,
                    rawNoiseProfileId = settings.rawTuningSettings.rawNoiseProfileId,
                    imagingTuning = settings.rawTuningImaging.profile,
                    imagingTuningJson = settings.rawTuningImaging.json,
                )
            }
            if (isRawStack && !saved) {
                if (captureInfo.isUltraHighResolutionRaw) {
                    PLog.e(TAG, "Ultra-high-resolution RAW burst did not publish a JPEG: $photoId")
                    GalleryManager.deletePhotoOnly(context, photoId)
                    _ultraHighResolutionFailureEvent.emit(false)
                }
                return
            }
            PLog.d(TAG, "Image saved: $photoId, LUT: $lutIdToSave, Frame: $frameIdToSave")
            markCapturedThumbnailSaved(settings, photoId)
            _imageSavedEvent.emit(photoId)
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to save image", e)
        }
    }

    private suspend fun processHdrBracket(
        images: List<SafeImage>,
        captureResults: List<CaptureResult?>,
        zeroEvFrameCount: Int,
        expectedFrameCount: Int,
        captureInfo: CaptureInfo,
        characteristics: CameraCharacteristics?,
        captureResult: CaptureResult?,
        settings: CaptureSettingsSnapshot,
    ) {
        val orderedFrames = orderHdrBracketFramesByTimestamp(images, captureResults)
        val orderedImages = orderedFrames.images
        val orderedCaptureResults = orderedFrames.captureResults
        var imagesHandedToGallery = false
        try {
            if (orderedImages.size != expectedFrameCount) return
            val context = getApplication<Application>()
            val retainInternalPhotos = settings.preferences.retainInternalPhotos
            val shouldAutoSave = settings.preferences.effectiveAutoSaveAfterCapture
            val sharpeningValue = 0f
            val noiseReductionValue = 0f
            val chromaNoiseReductionValue = 0f
            val photoQualityValue = settings.preferences.photoQuality
            val baseImage = orderedImages[HDR_BRACKET_ZERO_INDEX]
            val useSuperRes = false
            val superResScale = 1.0f
            val captureMode = "jpg_max"
            val metadataCaptureInfo = captureInfo
            val metadata = buildPhotoMetadata(
                width = (baseImage.width.toFloat() * superResScale).roundToInt(),
                height = (baseImage.height.toFloat() * superResScale).roundToInt(),
                captureInfo = metadataCaptureInfo,
                sharpeningValue = sharpeningValue,
                noiseReductionValue = noiseReductionValue,
                chromaNoiseReductionValue = chromaNoiseReductionValue,
                captureMode = captureMode,
                multipleExposureFrameCount = expectedFrameCount,
                settings = settings,
            )

            val photoId = GalleryManager.preparePhoto(
                context,
                metadata,
                null,
                settings.displayThumbnail,
                false,
                superResScale,
                includeCropRegionInOutputSize = false,
                photoId = settings.photoId,
            ) ?: return

            val aspectRatio = metadata.ratio ?: settings.state.aspectRatio
            val colorSpace = android.graphics.ColorSpace.get(metadataCaptureInfo.colorSpace)
            imagesHandedToGallery = true
            withContext(Dispatchers.IO) {
                var fusedBitmap: Bitmap? = null
                try {
                    fusedBitmap = GalleryManager.composeHdrBracketPhoto(
                        images = orderedImages,
                        captureResults = orderedCaptureResults,
                        zeroEvFrameCount = zeroEvFrameCount,
                        rotation = metadata.rotation,
                        aspectRatio = aspectRatio,
                        shouldMirror = metadata.isMirrored,
                        useSuperResolution = useSuperRes,
                        colorSpace = colorSpace
                    )
                    val outputBitmap = fusedBitmap ?: return@withContext

                    GalleryManager.saveBitmapPhoto(
                        context,
                        photoId,
                        outputBitmap,
                        shouldAutoSave,
                        contentRepository.photoProcessor,
                        sharpeningValue,
                        noiseReductionValue,
                        chromaNoiseReductionValue,
                        photoQualityValue,
                        retainInternalPhoto = retainInternalPhotos,
                    )
                    PLog.d(TAG, "HDR bracket image saved: $photoId, characteristics=${characteristics != null}, result=${captureResult != null}")
                } catch (e: Exception) {
                    PLog.e(TAG, "Failed to process HDR bracket", e)
                } finally {
                    fusedBitmap?.takeIf { !it.isRecycled }?.recycle()
                }
            }
            PLog.d(TAG, "Image saved: $photoId, HDR mode: $captureMode")
            markCapturedThumbnailSaved(settings, photoId)
            _imageSavedEvent.emit(photoId)
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to process HDR bracket", e)
        } finally {
            if (!imagesHandedToGallery) {
                orderedImages.forEach { it.close() }
            }
        }
    }

    private fun orderHdrBracketFramesByTimestamp(
        images: List<SafeImage>,
        captureResults: List<CaptureResult?>
    ): HdrBracketFrameOrder {
        val frames = images.mapIndexed { index, image ->
            val result = captureResults.getOrNull(index)
            HdrBracketFrame(
                image = image,
                captureResult = result,
                originalIndex = index,
                timestamp = result?.get(CaptureResult.SENSOR_TIMESTAMP) ?: image.timestamp
            )
        }
        val sortedFrames = frames.sortedWith(
            compareBy<HdrBracketFrame> { it.timestamp }
                .thenBy { it.originalIndex }
        )
        val sortedOrder = sortedFrames.map { it.originalIndex }
        val originalOrder = frames.map { it.originalIndex }
        if (sortedOrder != originalOrder) {
            PLog.d(
                TAG,
                "HDR bracket frames reordered by timestamp: " +
                        sortedFrames.joinToString { "${it.originalIndex}:${it.timestamp}" }
            )
        }
        return HdrBracketFrameOrder(
            images = sortedFrames.map { it.image },
            captureResults = sortedFrames.map { it.captureResult }
        )
    }

    private fun captureExposureProduct(result: CaptureResult): Double? {
        return RawExposureMath.productOrNull(
            exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            sensitivityIso = result.get(CaptureResult.SENSOR_SENSITIVITY),
        )
    }

    private suspend fun prepareBurst(context: Context, photoId: String, image: SafeImage, captureInfo: CaptureInfo, settings: CaptureSettingsSnapshot) {
        // 保存当前配置信息
        val lutIdToSave = settings.lutId
        val aspectRatio = settings.state.aspectRatio
        val frameIdToSave = settings.frameId
        val userPrefs: UserPreferences? = settings.preferences
        val isRawCapture = isRawCaptureFormat(image.format)
        val sharpeningValue = resolveCaptureSharpening(
            isRawCapture = isRawCapture,
            tuning = settings.rawTuningSettings,
        )
        val denoiseStrengths = resolveCaptureDenoiseStrengths(
            isRawCapture = isRawCapture,
            isMergedCapture = true,
            tuning = settings.rawTuningSettings,
        )
        val noiseReductionValue = denoiseStrengths.editableLuma
        val chromaNoiseReductionValue = denoiseStrengths.editableChroma
        val currentCameraId = settings.cameraId

        // 计算旋转角度
        val sensorOrientation = settings.sensorOrientation
        val lensFacing = settings.lensFacing
        val deviceRotation = settings.deviceRotation

        // 基础旋转角度计算
        val baseRotation = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation - deviceRotation + 360) % 360
        } else {
            (sensorOrientation + deviceRotation) % 360
        }

        // 获取用户配置的摄像头方向偏移
        val orientationOffset = settings.photoOrientationOffset(captureInfo)

        // 应用方向偏移
        val rotation = (baseRotation + orientationOffset) % 360

        val shouldMirror = lensFacing == CameraCharacteristics.LENS_FACING_FRONT &&
                settings.preferences.mirrorFrontCamera

        val baselineTarget = if (isRawCapture) {
            BaselineColorCorrectionTarget.RAW
        } else {
            null
        }
        val rawToneMappingParameters = resolveCaptureRawToneMappingParameters(
            userPrefs, currentCameraId, settings.sensorSizeGroup,
        )
        val defaultHdrEffectEnabled = defaultHdrEffectEnabled(
            hasEmbeddedGainmap = false,
            userPrefs = userPrefs,
        )
        val baselineMetadata = resolveBaselineMetadata(baselineTarget, userPrefs)
        val effectiveRawAutoExposure = resolveEffectiveRawAutoExposure(
            userPrefs,
            rawToneMappingParameters.adaptiveExposureMode,
        )
        val spectralFilmSettings = resolveRawSpectralFilmSettings(userPrefs)

        // 创建统一的 PhotoMetadata，包含编辑配置和拍摄信息
        val metadata = MediaMetadata(
            lutId = lutIdToSave,
            frameId = frameIdToSave,
            colorRecipeParams = settings.recipe,
            photoColorRecipeEdits = settings.photoColorRecipeEdits,
            baselineTarget = baselineMetadata?.first,
            baselineLutId = baselineMetadata?.second,
            baselineColorRecipeParams = baselineMetadata?.third,
            sharpening = sharpeningValue,
            noiseReduction = noiseReductionValue,
            chromaNoiseReduction = chromaNoiseReductionValue,
            rawDenoiseValue = denoiseStrengths.bakedLuma,
            rawChromaDenoiseValue = denoiseStrengths.bakedChroma,
            captureNoiseReductionLevel = settings.state.photoNoiseReductionLevel,
            rawDcpId = userPrefs?.rawDcpId,
            rawCalibrationDcpId = userPrefs?.rawCalibrationDcpIdForLens(currentCameraId),
            rawHncsProfileId = userPrefs?.rawHncsProfileId,
            rawHncsRenderIntent = userPrefs?.rawHncsRenderIntent
                ?: HncsRenderIntent.Standard,
            rawHncsFilmCurveMode = userPrefs?.rawHncsFilmCurveMode
                ?: HncsFilmCurveMode.Standard,
            rawExposureCompensation = userPrefs?.rawExposureCompensation ?: 0f,
            rawAutoExposure = effectiveRawAutoExposure,
            rawMeteringMode = userPrefs?.meteringMode ?: MeteringMode.SYSTEM_DEFAULT,
            customProperties = rawProcessingMetadataProperties(userPrefs, includeDemosaicAlgorithm = isRawCapture),
            rawHighlightsAdjustment = userPrefs?.rawHighlightsAdjustment ?: 0f,
            rawShadowsAdjustment = userPrefs?.rawShadowsAdjustment ?: 0f,
            rawBlackPointCorrection = userPrefs?.rawBlackPointCorrection ?: 0f,
            rawWhitePointCorrection = userPrefs?.rawWhitePointCorrection ?: 0f,
            rawLensShadingCorrectionEnabled = userPreferencesRepository.latest().rawLensShadingCorrectionEnabled,
            rawBlackLevelMode = userPrefs?.rawBlackLevelModes?.get(currentCameraId) ?: "Default",
            rawCustomBlackLevel = userPrefs?.rawCustomBlackLevels?.get(currentCameraId) ?: 0f,
            rawWhiteLevelMode = userPrefs?.rawWhiteLevelModes?.get(currentCameraId)
                ?: RawWhiteLevelCorrection.MODE_DEFAULT,
            rawCustomWhiteLevel = userPrefs?.rawCustomWhiteLevels?.get(currentCameraId) ?: 0f,
            rawCfaCorrectionMode = userPrefs?.rawCfaCorrectionModes?.get(currentCameraId) ?: RawCfaCorrection.MODE_DEFAULT,
            cameraId = currentCameraId,
            rawBlackBorderCrop = settings.blackBorderCrop,
            rawRenderingEngine = resolveCaptureRawRenderingEngine(userPrefs),
            rawToneMappingParameters = rawToneMappingParameters,
            rawOutputUpscaleMode = RawOutputUpscaleMode.LANCZOS3,
            spectralFilmStock = spectralFilmSettings.stock,
            spectralFilmPrint = spectralFilmSettings.print,
            spectralFilmParameters = spectralFilmSettings.tuning.encodeParameters(),
            fotufilmDocument = resolveRawFotufilmDocument(userPrefs)?.toJson(),
            width = image.width,
            height = image.height,
            ratio = aspectRatio,
            rotation = rotation,
            deviceModel = DeviceUtil.model,
            brand = captureInfo.make,
            dateTaken = captureInfo.captureTime,
            latitude = captureInfo.latitude,
            longitude = captureInfo.longitude,
            altitude = captureInfo.altitude,
            iso = captureInfo.iso,
            shutterSpeed = captureInfo.formatExposureTime(),
            focalLength = captureInfo.formatFocalLength(),
            focalLength35mm = captureInfo.formatFocalLength35mm(),
            aperture = captureInfo.formatAperture(),
            isMirrored = shouldMirror,
            colorSpace = captureInfo.colorSpace,
            computationalAperture = settings.computationalAperture,
            computationalBokehStyle = settings.preferences.defaultBokehStyle.persistedName,
            computationalDepthModel = settings.computationalDepthModel?.await(),
            focusPointX = settings.state.focusPoint?.first,
            focusPointY = settings.state.focusPoint?.second,
            manualHdrEffectEnabled = defaultHdrEffectEnabled
        )

        GalleryManager.preparePhoto(
            context,
            metadata,
            null,
            settings.displayThumbnail,
            false,
            1.0f,
            photoId = photoId
        )
    }

    fun getAvailableFocalLengths(): List<Float> {
        val currentState = state.value
        val availableCameras = currentState.availableCameras
        if (availableCameras.isEmpty()) return emptyList()

        val mainCamera = availableCameras.find {
            it.lensType == LensType.BACK_MAIN
        } ?: availableCameras.firstOrNull { it.lensFacing == CameraCharacteristics.LENS_FACING_BACK }
        ?: return emptyList()

        if (mainCamera.focalLength35mmEquivalent <= 0) return emptyList()

        val lensZoomStops = calculateLensZoomStops(availableCameras, mainCamera)
        val stops = lensZoomStops.toMutableList()
        addDefaultMinimumZoomStop(stops, lensZoomStops, mainCamera)

        return stops
            .map { it * mainCamera.focalLength35mmEquivalent }
            .distinctBy { it.roundToInt() }
            .sorted()
    }

    /**
     * 保存从外部选择的背景图
     */
    fun saveCustomBackgroundImage(uri: Uri) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val context = getApplication<Application>()
                    val inputStream = context.contentResolver.openInputStream(uri)
                    if (inputStream != null) {
                        val backgroundDir = File(context.filesDir, "backgrounds")
                        if (!backgroundDir.exists()) {
                            backgroundDir.mkdirs()
                        }
                        val fileName = "custom_bg_${System.currentTimeMillis()}.jpg"
                        val outputFile = File(backgroundDir, fileName)
                        inputStream.use { input ->
                            outputFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        userPreferencesRepository.update { backgroundImage = outputFile.absolutePath }
                    }
                } catch (e: Exception) {
                    PLog.e(TAG, "Failed to save custom background image", e)
                }
            }
        }
    }

    fun setCaptureButtonColor(color: Int) {
        viewModelScope.launch {
            userPreferencesRepository.update {
                captureButtonColor = color
                captureButtonStyle = CaptureButtonStyle.COLOR
            }
        }
    }

    fun saveCustomCaptureButtonImage(uri: Uri) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val context = getApplication<Application>()
                val imageDirectory = File(context.filesDir, "capture_buttons")
                val outputFile = File(
                    imageDirectory,
                    "capture_button_${UUID.randomUUID()}.image"
                )
                try {
                    if (!imageDirectory.exists() && !imageDirectory.mkdirs()) {
                        throw IllegalStateException(
                            "Unable to create capture button image directory"
                        )
                    }
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        outputFile.outputStream().use(input::copyTo)
                    } ?: throw IllegalArgumentException("Unable to open selected image")

                    val previousPath = userPreferencesRepository.userPreferences
                        .first()
                        .captureButtonImagePath
                    userPreferencesRepository.update {
                        captureButtonImagePath = outputFile.absolutePath
                        captureButtonStyle = CaptureButtonStyle.IMAGE
                    }

                    runCatching {
                        previousPath
                            ?.let(::File)
                            ?.takeIf {
                                it != outputFile &&
                                    it.parentFile?.canonicalFile == imageDirectory.canonicalFile
                            }
                            ?.delete()
                    }.onFailure {
                        PLog.w(TAG, "Failed to remove previous capture button image", it)
                    }
                } catch (e: Exception) {
                    outputFile.delete()
                    PLog.e(TAG, "Failed to save custom capture button image", e)
                }
            }
        }
    }

    fun onShutterAnimationTriggered() {
        _canStartShutterAnimation.value = true
    }

    override fun onCleared() {
        super.onCleared()
        cameraController.onEnhancedStabilizationUnavailable = null
        cameraController.onCustomSessionModeFallback = null
        cameraController.onRawPreviewFallback = null
        cameraReopenJob?.cancel()
        cameraErrorRecoveryJob?.cancel()
        previewEyeFocusProcessor.close()
        locationManager.stopUpdates()
        cameraController.release()
        contentRepository.lutManager.clearCache()
        contentRepository.frameManager.clearCache()
        shutterSoundPlayer.release()
        videoAudioInputManager.release()

        // Accepted photo jobs retain their own images until the process-wide queue finishes.
        burstImageCount = 0
        multipleExposureState.previewBitmap?.recycle()
        multipleExposureState.sessionId?.let { GalleryManager.clearMultipleExposureSession(getApplication(), it) }
    }

    /**
     * 设置当前 RAW 动态范围
     */
    fun setDroMode(mode: String) {
        viewModelScope.launch {
            applyCameraFeatureUpdate(
                CameraFeatureUpdate(droMode = SettingValue(mode))
            )
        }
    }

    fun togglePhantomMode() {
        val newMode = !userPreferencesRepository.current.phantomMode
        viewModelScope.launch {
            userPreferencesRepository.update { phantomMode = newMode }
        }
    }

    fun setDefaultVirtualAperture(aperture: Float) {
        val resolved = resolveDefaultVirtualAperture(cameraController.state.value.captureMode, aperture)
        if (resolved > 0f) setAperture(resolved)
        setVirtualApertureAuto(resolved > 0f)
        userPreferencesRepository.updateAsync { defaultVirtualAperture = aperture }
    }

    private fun applyPreferredCaptureMode(prefs: UserPreferences) {
        cameraController.setMonochromeMode(
            enabled = prefs.captureMode == CaptureMode.PHOTO && prefs.monochromeModeEnabled,
            frameCount = prefs.monochromeFrameCount,
            opticalFilter = prefs.monochromeOpticalFilter,
            toneStyle = prefs.monochromeToneStyle,
            clarity = prefs.monochromeClarity,
            grain = prefs.monochromeGrain,
            reconfigureCaptureOutputIfNeeded = false,
        )
        cameraController.setCaptureMode(
            prefs.captureMode,
            virtualAperture = resolveDefaultVirtualAperture(prefs.captureMode, prefs.defaultVirtualAperture),
        )
        if (prefs.captureMode == CaptureMode.PORTRAIT) syncVisibleZoomRatio()
    }

    private fun resolveDefaultVirtualAperture(mode: CaptureMode, aperture: Float): Float = when {
        mode == CaptureMode.PORTRAIT -> aperture.takeIf { it > 0f } ?: DEFAULT_PORTRAIT_APERTURE
        aperture > 0f && DepthModelManager.isInstalled(getApplication()) -> aperture
        else -> 0f
    }

    /**
     * 设置 Widget 主题
     */
    fun setWidgetTheme(theme: com.hinnka.mycamera.data.WidgetTheme) {
        viewModelScope.launch {
            userPreferencesRepository.update { widgetTheme = theme }
            // 通知 Widget 更新
            val intent = Intent(
                getApplication<Application>(),
                PhantomWidgetProvider::class.java
            ).apply {
                action = android.appwidget.AppWidgetManager.ACTION_APPWIDGET_UPDATE
                val ids = android.appwidget.AppWidgetManager.getInstance(getApplication())
                    .getAppWidgetIds(
                        android.content.ComponentName(
                            getApplication(),
                            PhantomWidgetProvider::class.java
                        )
                    )
                putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            getApplication<Application>().sendBroadcast(intent)
        }
    }

    /**
     * 获取 LUT 的 .cube 字符串内容
     */
    suspend fun getLutCubeString(lutId: String): String? = withContext(Dispatchers.IO) {
        val lutInfo = contentRepository.lutManager.getLutInfo(lutId) ?: return@withContext null
        val lutConfig = contentRepository.lutManager.loadLut(lutId) ?: return@withContext null

        val floatBuffer = lutConfig.toFloatBuffer()
        val floatArray = FloatArray(floatBuffer.capacity())
        floatBuffer.position(0)
        floatBuffer.get(floatArray)

        LutGenerator.exportToCubeString(floatArray, lutConfig.size, lutInfo.getName())
    }

    /**
     * 将 LUT（含色彩配方）导出为 .plut v4 字节数组
     * 若该 LUT 没有色彩配方则导出为标准 v3 格式
     */
    suspend fun exportLutToPlut(lutId: String): ByteArray? = withContext(Dispatchers.IO) {
        val lutConfig = contentRepository.lutManager.loadLut(lutId) ?: return@withContext null
        val recipe = contentRepository.lutManager.loadColorRecipeParams(lutId)
        val recipeJson = if (!recipe.isDefault()) recipe.toJson() else null

        val outputStream = java.io.ByteArrayOutputStream()
        LutConverter.exportToPlut(lutConfig, outputStream, recipeJson)
        outputStream.toByteArray()
    }

    /**
     * 导出原始无损 .cube 字节数组
     */
    suspend fun exportLutToCube(lutId: String): ByteArray? = withContext(Dispatchers.IO) {
        getLutCubeString(lutId)?.toByteArray(Charsets.UTF_8)
    }

    /**
     * 将 LUT 和色彩配方永久烘焙并导出为标准 .cube 字节数组
     */
    suspend fun exportBakedLutToCube(lutId: String): ByteArray? = withContext(Dispatchers.IO) {
        val lutConfig = contentRepository.lutManager.loadLut(lutId) ?: return@withContext null
        val recipe = contentRepository.lutManager.loadColorRecipeParams(lutId)

        try {
            val lutInfo = contentRepository.lutManager.getLutInfo(lutId)
            val name = lutInfo?.getName() ?: "BakedLUT"
            BakedLutExporter.exportBakedCube(getApplication(), lutConfig, recipe, name)
        } catch (e: Exception) {
            PLog.e("CameraViewModel", "Failed to bake LUT to cube", e)
            null
        }
    }

    /**
     * 将 LUT 和色彩配方永久烘焙并导出为 HALD CLUT .png 字节数组
     */
    suspend fun exportBakedLutToHaldPng(lutId: String): ByteArray? = withContext(Dispatchers.IO) {
        val lutConfig = contentRepository.lutManager.loadLut(lutId) ?: return@withContext null
        val recipe = contentRepository.lutManager.loadColorRecipeParams(lutId)

        try {
            BakedLutExporter.exportBakedHaldPng(getApplication(), lutConfig, recipe)
        } catch (e: Exception) {
            PLog.e("CameraViewModel", "Failed to bake LUT to HALD PNG", e)
            null
        }
    }

    suspend fun exportFrameToJson(frame: FrameInfo): ByteArray? = withContext(Dispatchers.IO) {
        contentRepository.getCustomImportManager().exportFrameJson(frame)
    }

    /**
     * 从导入的 .plut URI 中提取嵌入的色彩配方并保存到指定 LUT（仅 v4 文件含有配方）
     */
    suspend fun extractAndSaveColorRecipeFromPlut(lutId: String, uri: Uri) = withContext(Dispatchers.IO) {
        try {
            val recipeJson = getApplication<Application>().contentResolver
                .openInputStream(uri)?.use { LutConverter.extractRecipeJsonFromPlut(it) }
                ?: return@withContext
            val params = ColorRecipeParams.fromJson(recipeJson)
            contentRepository.lutManager.saveColorRecipeParams(lutId, params)
        } catch (e: Exception) {
            PLog.e("CameraViewModel", "Failed to extract recipe from plut", e)
        }
    }

}

private fun shouldIncludeCropRegionInOutputSize(imageFormat: Int): Boolean {
    return when (imageFormat) {
        ImageFormat.RAW_SENSOR,
        ImageFormat.RAW10,
        ImageFormat.RAW12 -> true

        else -> false
    }
}
