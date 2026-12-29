package com.hinnka.mycamera.ui.camera

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import kotlin.math.abs
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.offset
import com.hinnka.mycamera.ui.prefs.rememberUserPreferencesRepository
import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.ui.prefs.rememberPreference
import com.hinnka.mycamera.ui.prefs.preferenceValue
import android.app.Activity
import android.widget.Toast
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraMetadata
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.accentContentColor
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.camera.m3.M3CameraControlsSheet
import com.hinnka.mycamera.ui.camera.m3.M3CameraLayout
import com.hinnka.mycamera.ui.camera.m3.M3LivePhotoBadge
import com.hinnka.mycamera.ui.camera.m3.M3MultipleExposureOverlay
import com.hinnka.mycamera.ui.camera.m3.hasNonProManualAdjustments
import com.hinnka.mycamera.MyCameraApplication
import com.hinnka.mycamera.R
import com.hinnka.mycamera.lut.PresetThumbnailInput
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.FocusPointSource
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.PhotoCaptureProgress
import com.hinnka.mycamera.data.CaptureButtonStyle
import com.hinnka.mycamera.data.DevelopAnimationStyle
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.ui.components.*
import com.hinnka.mycamera.utils.OrientationObserver
import com.hinnka.mycamera.viewmodel.CameraViewModel
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VideoAspectRatio
import com.hinnka.mycamera.video.VideoFpsPreset
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.video.VideoResolutionPreset
import com.hinnka.mycamera.video.VideoStabilizationMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.*
import com.hinnka.mycamera.ui.icons.AppIcons

/**
 * 主相机界面
 */
enum class ActivePanel {
    NONE,
    SETTINGS,
    FILTERS,
    EDIT,
    PRESETS
}

internal enum class CameraShootingMode {
    PROFESSIONAL,
    VIDEO,
    PHOTO,
    PORTRAIT,
    MONOCHROME,
    ULTRA_HIGH_RESOLUTION
}

internal val CameraState.canChangeUltraHighResolutionMode: Boolean
    get() = isPreviewActive && !isCapturing && !isCapturingLivePhoto && countdownValue == 0

private const val InitialPreviewTransitionDelayMillis = 150L
private const val PreviewTransitionRevealDurationMillis = 800
private const val ZoomStopAnimationCompletionThreshold = 0.001f
private const val RawCaptureTapDebounceMillis = 1000L
private const val DefaultShutterSpeedNs = 1_000_000_000f / 60f
private const val DefaultIso = 100f
private const val DefaultFocusDistance = 0f
private val CameraTopBarBaseTopPadding = 32.dp
private val CameraTopBarBaseHeight = 80.dp
private val VideoTopBarBaseHeight = 80.dp
private val VideoTopBarLoweredOffset = 36.dp
private val XpanViewfinderInnerBorder = 4.dp
private val XpanSideControlReservedWidth = 56.dp

@Composable
private fun cameraTopSafePadding(): Dp {
    val density = LocalDensity.current
    val topInset = with(density) {
        maxOf(
            WindowInsets.statusBars.getTop(this).toDp(),
            WindowInsets.displayCutout.getTop(this).toDp()
        )
    }
    return (topInset - CameraTopBarBaseTopPadding).coerceAtLeast(0.dp)
}

private fun Bitmap.copyForCaptureAnimation(): Bitmap? {
    if (isRecycled) return null
    val copyConfig = if (config == Bitmap.Config.HARDWARE) {
        Bitmap.Config.ARGB_8888
    } else {
        config ?: Bitmap.Config.ARGB_8888
    }
    return copy(copyConfig, false) ?: copy(Bitmap.Config.ARGB_8888, false)
}

private fun Bitmap.recycleIfAlive() {
    if (!isRecycled) {
        recycle()
    }
}

@Composable
internal fun PanelDismissPreviewOverlay(
    bounds: Rect?,
    parentBounds: Rect?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bounds = bounds ?: return
    if (bounds.width <= 0f || bounds.height <= 0f) return

    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val density = LocalDensity.current
    val parentLeft = parentBounds?.left ?: 0f
    val parentTop = parentBounds?.top ?: 0f
    val width = with(density) { bounds.width.toDp() }
    val height = with(density) { bounds.height.toDp() }

    Box(
        modifier = modifier
            .offset {
                IntOffset(
                    x = (bounds.left - parentLeft).roundToInt(),
                    y = (bounds.top - parentTop).roundToInt()
                )
            }
            .size(width = width, height = height)
            .pointerInput(Unit) {
                detectTapGestures {
                    currentOnDismiss()
                }
            }
    )
}

internal fun CameraParameter.defaultResetValue(): Float? {
    return when (this) {
        CameraParameter.EXPOSURE_COMPENSATION -> 0f
        CameraParameter.SHUTTER_SPEED -> DefaultShutterSpeedNs
        CameraParameter.APERTURE -> null
        CameraParameter.ISO -> DefaultIso
        CameraParameter.FOCUS -> DefaultFocusDistance
        CameraParameter.WHITE_BALANCE -> null
    }
}

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    galleryViewModel: GalleryViewModel?,
    onGalleryClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onFilterManagementClick: (String?) -> Unit,
    onFrameManagementClick: () -> Unit,
    onToolboxClick: () -> Unit,
    onPresetEditClick: (String?) -> Unit,
    onPresetManagementClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val preferencesRepository = rememberUserPreferencesRepository()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsState()
    val isCameraInitialized by viewModel.isInitialized.collectAsState()
    // The lock-screen camera has no access to gallery history or profile management.
    val isSecureCamera = galleryViewModel == null
    val latestPhoto = galleryViewModel?.latestPhoto?.collectAsState()?.value
    var showLevelIndicator by rememberPreference(UserPreferences::showLevelIndicator)
    val focusPeakingEnabled by preferenceValue { it.focusPeakingEnabled }
    val focusMagnifierEnabled by preferenceValue { it.focusMagnifierEnabled }
    val eyeFocusEnabled by preferenceValue { it.eyeFocusEnabled }
    val keepScreenOn by preferenceValue { it.keepScreenOn }
    val lookSelection by viewModel.lutLookSelection.collectAsState()
    val currentLutId = lookSelection.lutId
    val presetLookSelected = lookSelection.presetRecipe != null
    val lutSwipeState = rememberLutSwipeState()
    val currentLutLook by viewModel.currentLutLook.collectAsState()
    val currentRecipeParams = currentLutLook.recipe
    val canEditCurrentLut = !presetLookSelected && !currentLutLook.fromPreset &&
        currentLutLook.id == currentLutId
    val lutSelectorMode by viewModel.lutSelectorMode.collectAsState()
    val allPresets by viewModel.allPresets.collectAsState()
    val selectablePresets = remember(allPresets, state.isProfessionalMode) {
        allPresets.filter { it.isAvailableInMode(state.isProfessionalMode) }
    }
    val defaultPresetName = stringResource(R.string.preset_new_preset_default)
    val activePresetId by viewModel.matchedPresetId.collectAsState()
    var presetActionSheetTarget by remember { mutableStateOf<com.hinnka.mycamera.model.CameraPreset?>(null) }
    var showSavePresetSheet by remember { mutableStateOf(false) }
    val currentBaselineRecipeParams by viewModel.currentBaselineRecipeParams.collectAsState()
    val categoryOrder by preferenceValue { it.categoryOrder }
    val useJpgMax by preferenceValue { it.useJpgMax }
    val multipleExposurePreferred by preferenceValue { it.useMultipleExposure }
    val useMultipleExposure = multipleExposurePreferred && !state.ultraHighResolutionEnabled
    val useRawMax by preferenceValue { it.useRawMax }
    val ultraHdrEnabled by preferenceValue { it.ultraHdrGainMapEnabled }
    val enableDevelopAnimation by preferenceValue { it.enableDevelopAnimation }
    var showHistogram by rememberPreference(UserPreferences::showHistogram)
    var videoTorchEnabled by rememberPreference(UserPreferences::videoTorchEnabled)
    var videoAudioInputId by rememberPreference(UserPreferences::videoAudioInputId)
    val developAnimationStyle by preferenceValue { it.developAnimationStyle }
    val phantomMode by preferenceValue { it.phantomMode }
    val topSheetAspectRatios by preferenceValue { it.topSheetAspectRatios }
    val videoCodec by preferenceValue { it.videoCodec }
    val videoAudioInputOptions by viewModel.videoAudioInputOptions.collectAsState()
    val phantomPipPreview by preferenceValue { it.phantomPipPreview }
    val rawDcpId by preferenceValue { it.rawDcpId }
    val rawCalibrationDcpId by preferenceValue { it.rawCalibrationDcpId }
    val rawCalibrationDcpIdsByLens by preferenceValue { it.rawCalibrationDcpIdsByLens }
    val rawHncsFilmCurveMode by preferenceValue { it.rawHncsFilmCurveMode }
    val rawColorEngine by preferenceValue { it.rawRenderingEngine }
    val rawExposureCompensation by preferenceValue { it.rawExposureCompensation }
    val rawToneMappingParameters by preferenceValue { it.rawToneMappingParameters }
    val rawSpectralFilmStock by preferenceValue { it.rawSpectralFilmStock }
    val rawSpectralFilmSelection by viewModel.rawSpectralFilmSelection.collectAsState()
    val rawSpectralFilmPrint by preferenceValue { it.rawSpectralFilmPrint }
    val rawFotufilmDocument by viewModel.rawFotufilmDocument.collectAsState()
    val multipleExposureState = viewModel.multipleExposureState
    val canStartShutterAnimation by viewModel.canStartShutterAnimation.collectAsState()
    val currentCaptureModeForEffects by rememberUpdatedState(state.captureMode)
    var previewRecipeParamsOverride by remember(currentLutId, activePresetId, presetLookSelected) {
        mutableStateOf<ColorRecipeParams?>(null)
    }
    val previewRecipeParams = previewRecipeParamsOverride
        ?.takeIf { canEditCurrentLut }
        ?: currentRecipeParams
    var pendingCaptureAnimationBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var captureAnimationJob by remember { mutableStateOf<Job?>(null) }
    var cameraScreenBounds by remember { mutableStateOf<Rect?>(null) }
    var lutBackdropBottomLeft by remember { mutableStateOf(Offset.Unspecified) }
    var previewBounds by remember { mutableStateOf<Rect?>(null) }
    var viewfinderAreaBounds by remember { mutableStateOf<Rect?>(null) }
    var zoomBarBounds by remember { mutableStateOf<Rect?>(null) }
    var parameterRulerBounds by remember { mutableStateOf<Rect?>(null) }
    var virtualApertureBadgeBounds by remember { mutableStateOf<Rect?>(null) }
    var virtualAperturePanelBounds by remember { mutableStateOf<Rect?>(null) }
    var galleryThumbnailBounds by remember { mutableStateOf<Rect?>(null) }
    var captureAnimationSnapshot by remember { mutableStateOf<CaptureAnimationSnapshot?>(null) }
    var previewTransitionActive by remember { mutableStateOf(true) }
    var previewTransitionRevealing by remember { mutableStateOf(false) }
    var previewTransitionToken by remember { mutableIntStateOf(0) }
    var previewTransitionAwaitingResume by remember { mutableStateOf(false) }
    var previewTransitionSawPause by remember { mutableStateOf(false) }
    var hasPlayedInitialPreviewTransition by remember { mutableStateOf(false) }
    var rawCaptureTapLocked by remember { mutableStateOf(false) }
    var zoomStopAnimationJob by remember { mutableStateOf<Job?>(null) }
    val lensSwitchTransition = remember(viewModel, scope) { LensSwitchTransitionState(scope, viewModel) }

    DisposableEffect(lensSwitchTransition) {
        onDispose { lensSwitchTransition.cancel() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        lensSwitchTransition.cancel()
        viewModel.pauseCameraScreen()
        viewModel.setLocationTrackingForeground(false)
    }
    LaunchedEffect(viewModel, context) {
        viewModel.ultraHighResolutionFailureEvent.collect { modeClosed ->
            android.widget.Toast.makeText(
                context,
                if (modeClosed) R.string.camera_ultra_high_resolution_unavailable
                else R.string.camera_ultra_high_resolution_retry,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }
    LaunchedEffect(viewModel, context) {
        viewModel.customSessionModeFallbackEvent.collect { fallback ->
            val modeDisplay = com.hinnka.mycamera.camera.CustomSessionModeRule.formatDisplay(fallback.sessionMode)
            android.widget.Toast.makeText(
                context,
                context.getString(
                    R.string.camera_custom_session_mode_fallback,
                    modeDisplay,
                    fallback.cameraId
                ),
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    fun discardTransientLookEdits() {
        previewRecipeParamsOverride = null
    }

    LaunchedEffect(currentRecipeParams) {
        if (previewRecipeParamsOverride?.isSameAs(currentRecipeParams) == true) {
            previewRecipeParamsOverride = null
        }
    }

    // Surface may become ready while persisted camera settings are still being restored.
    // Retain the exact instance and open only after initialization has completed.
    var previewSurfaceTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    var previewSurfaceView by remember { mutableStateOf<CameraGLSurfaceView?>(null) }
    var isCameraPrepared by remember { mutableStateOf(false) }

    LaunchedEffect(isCameraInitialized) {
        isCameraPrepared = isCameraInitialized && viewModel.prepareCamera()
    }

    LaunchedEffect(
        isCameraInitialized,
        isCameraPrepared,
        previewSurfaceTexture,
    ) {
        val surfaceTexture = previewSurfaceTexture ?: return@LaunchedEffect
        if (!isCameraInitialized || !isCameraPrepared) return@LaunchedEffect
        viewModel.openCamera(surfaceTexture)
    }

    // UI State
    var activePanel by remember { mutableStateOf(ActivePanel.NONE) }
    fun closeRecipeEditor() {
        discardTransientLookEdits()
        activePanel = ActivePanel.FILTERS
    }
    LaunchedEffect(activePanel, canEditCurrentLut) {
        if (activePanel == ActivePanel.EDIT && !canEditCurrentLut) closeRecipeEditor()
    }
    val filterPanelTransition = updateTransition(
        targetState = activePanel == ActivePanel.FILTERS,
        label = "cameraFilterPanel"
    )
    val filterPanelExpansion = filterPanelTransition.animateFloat(
        transitionSpec = { tween(220) }, label = "lookPanelPlacement"
    ) { if (it) 1f else 0f }
    val capturePlacement = remember(filterPanelExpansion) { CameraCapturePlacement(filterPanelExpansion) }
    val settingsPanelVisibility = remember { MutableTransitionState(false) }
    // The look browser changes the space below the viewfinder. Quick settings overlay it from above.
    val filterPanelVisible = filterPanelTransition.currentState ||
        filterPanelTransition.targetState || filterPanelTransition.isRunning
    val filterPanelExpanded = filterPanelTransition.currentState &&
        filterPanelTransition.targetState && !filterPanelTransition.isRunning
    val showShootingControls = (activePanel == ActivePanel.NONE || activePanel == ActivePanel.SETTINGS) &&
        !filterPanelVisible
    val glassPanelVisible = activePanel != ActivePanel.NONE || filterPanelVisible ||
        settingsPanelVisibility.currentState || !settingsPanelVisibility.isIdle
    val isM3Ui = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val classicViewfinderRoundedCorners by preferenceValue { it.classicViewfinderRoundedCorners }
    val panelBackdrop = rememberCameraPanelBackdrop(
        surfaceView = previewSurfaceView,
        enabled = !isM3Ui && state.isPreviewActive && glassPanelVisible,
    )
    val meteringModeFeedback = rememberMeteringModeFeedbackState()
    fun updateMeteringMode(mode: MeteringMode) {
        viewModel.setMeteringMode(mode)
        meteringModeFeedback.show(mode)
    }
    var selectedParameter by remember { mutableStateOf(CameraParameter.EXPOSURE_COMPENSATION) }
    var showParameterRuler by remember(
        state.captureMode,
        state.useRaw,
        state.ultraHighResolutionEnabled,
        state.monochromeModeEnabled,
    ) {
        mutableStateOf(false)
    }
    val isProShootingMode = state.captureMode != CaptureMode.VIDEO &&
        !(state.captureMode == CaptureMode.PORTRAIT && CaptureMode.PORTRAIT.isAvailable) &&
        !state.ultraHighResolutionEnabled &&
        !state.monochromeModeEnabled &&
        state.isProfessionalMode
    var showClassicControlsSheet by remember(
        state.captureMode,
        state.useRaw,
        state.ultraHighResolutionEnabled,
        state.monochromeModeEnabled,
    ) {
        mutableStateOf(false)
    }
    var classicControlsParameter by remember { mutableStateOf(CameraParameter.EXPOSURE_COMPENSATION) }
    LaunchedEffect(isProShootingMode, isM3Ui, activePanel, state.countdownValue) {
        if (isProShootingMode || isM3Ui || activePanel != ActivePanel.NONE || state.countdownValue > 0) {
            showClassicControlsSheet = false
        }
    }
    var isVirtualApertureExpanded by remember(state.captureMode) { mutableStateOf(false) }
    val showVirtualApertureIndicator =
        state.captureMode != CaptureMode.VIDEO &&
            state.isVirtualApertureEnabled
    LaunchedEffect(
        showVirtualApertureIndicator,
        activePanel,
        showParameterRuler,
        showClassicControlsSheet,
        state.countdownValue
    ) {
        if (
            !showVirtualApertureIndicator ||
            activePanel != ActivePanel.NONE ||
            showParameterRuler ||
            showClassicControlsSheet ||
            state.countdownValue > 0
        ) {
            isVirtualApertureExpanded = false
        }
    }
    BackHandler(
        enabled = activePanel == ActivePanel.FILTERS ||
            activePanel == ActivePanel.SETTINGS ||
            showClassicControlsSheet ||
            isVirtualApertureExpanded
    ) {
        if (showClassicControlsSheet) {
            showClassicControlsSheet = false
        } else if (activePanel != ActivePanel.NONE) {
            activePanel = ActivePanel.NONE
        } else {
            isVirtualApertureExpanded = false
        }
    }
    val isXpan = state.aspectRatio == AspectRatio.XPAN
    val burstCapturingCount = viewModel.burstImageCount

    var isGhostPermissionFlowActive by remember { mutableStateOf(false) }
    val activity = remember(context) { context.findActivity() }

    val ghostLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
        onResult = { _ ->
            // Results are handled via the ON_RESUME lifecycle effect to avoid self-reference issues
        }
    )

    var pendingImportDcpRole by remember { mutableStateOf(DcpRole.PROFILE) }
    val dcpImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = { uris ->
            if (!isSecureCamera && uris.isNotEmpty()) {
                viewModel.importRawDcps(uris, targetRole = pendingImportDcpRole) { _, _ -> }
            }
        }
    )

    val importRawDcp: ((DcpRole) -> Unit)? = if (isSecureCamera) null else {
        { targetRole ->
            pendingImportDcpRole = targetRole
            dcpImportLauncher.launch(arrayOf("*/*"))
        }
    }
    val deleteRawDcp: ((DcpInfo) -> Unit)? = if (isSecureCamera) null else {
        { dcp ->
            viewModel.deleteRawDcp(dcp.id) { success ->
                android.widget.Toast.makeText(
                    context,
                    if (success) R.string.raw_dcp_delete_success else R.string.raw_dcp_delete_failed,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    LaunchedEffect(activePanel) {
        if (activePanel == ActivePanel.FILTERS) viewModel.clearLookThumbnails()
    }
    // Read back the thumbnail source once the options can consume it.
    LaunchedEffect(filterPanelExpanded, state.currentCameraId, state.previewFirstFrameTimestampNs, state.captureMode, state.isRawCaptureEnabled) {
        if (filterPanelExpanded) {
            if (state.previewFirstFrameTimestampNs != null) viewModel.generateThumbnail()
            else viewModel.clearLookThumbnails()
        }
    }

    LaunchedEffect(state.isRawCaptureEnabled) {
        if (!state.isRawCaptureEnabled) {
            rawCaptureTapLocked = false
        }
    }

    // 从后台返回时检查并恢复相机，刷新最新照片
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.checkAndRecoverCamera()
        viewModel.setLocationTrackingForeground(true)
        galleryViewModel?.refreshLatestPhoto()

        // Handle automated ghost mode permission sequence
        if (isGhostPermissionFlowActive) {
            val hasOverlay = Settings.canDrawOverlays(context)
            val hasFiles = Environment.isExternalStorageManager()

            if (hasOverlay && !hasFiles) {
                // Overlay granted, now request files
                ghostLauncher.launch(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        ("package:${context.packageName}").toUri()
                    )
                )
            } else if (hasOverlay) {
                // All permissions granted
                isGhostPermissionFlowActive = false
                if (!phantomMode) {
                    viewModel.togglePhantomMode()
                }
            } else {
                // If overlay is still missing after returning, user might have cancelled
                // We stop the automatic flow to avoid getting stuck
                isGhostPermissionFlowActive = false
            }
        }

        viewModel.updateLut()
    }

    DisposableEffect(Unit) {
        onDispose {
            pendingCaptureAnimationBitmap?.recycleIfAlive()
            pendingCaptureAnimationBitmap = null
            captureAnimationJob?.cancel()
        }
    }

    LaunchedEffect(enableDevelopAnimation, state.captureMode) {
        if (!enableDevelopAnimation || !state.captureMode.isPhoto) {
            pendingCaptureAnimationBitmap?.recycleIfAlive()
            pendingCaptureAnimationBitmap = null
            captureAnimationJob?.cancel()
            captureAnimationSnapshot = null
        }
    }

    // 监听照片保存完成事件，立即刷新缩略图
    LaunchedEffect(Unit) {
        viewModel.imageSavedEvent.collect {
            galleryViewModel?.refreshLatestPhoto()
            MyCameraApplication.updateWidgets(context)
        }
    }

    // 显影在拍摄请求完成时开始，不等待图像处理或保存。
    LaunchedEffect(Unit) {
        viewModel.captureCompletedEvent.collect { metadata ->
            if (!enableDevelopAnimation || !currentCaptureModeForEffects.isPhoto) {
                pendingCaptureAnimationBitmap?.recycleIfAlive()
                pendingCaptureAnimationBitmap = null
                captureAnimationSnapshot = null
                return@collect
            }
            val rootOffset = cameraScreenBounds?.topLeft ?: androidx.compose.ui.geometry.Offset.Zero
            val sourceBounds = previewBounds?.translate(-rootOffset)
            val targetBounds = galleryThumbnailBounds?.translate(-rootOffset)
            val animationStyle = developAnimationStyle

            fun startCaptureAnimation(bitmap: Bitmap) {
                if (sourceBounds == null || targetBounds == null || !scope.isActive ||
                    !enableDevelopAnimation || !currentCaptureModeForEffects.isPhoto
                ) {
                    bitmap.recycleIfAlive()
                    return
                }
                captureAnimationJob?.cancel()
                captureAnimationJob = scope.launch {
                    var processedBitmap: Bitmap? = null
                    try {
                        processedBitmap = if (animationStyle == DevelopAnimationStyle.INSTANT_PRINT) {
                            viewModel.renderCaptureAnimationFrame(bitmap, metadata)
                        } else {
                            viewModel.applyCaptureLook(bitmap, metadata)
                        }
                        processedBitmap.copyForCaptureAnimation()?.let {
                            captureAnimationSnapshot = CaptureAnimationSnapshot(
                                bitmap = it.asImageBitmap(),
                                sourceBounds = sourceBounds,
                                targetBounds = targetBounds,
                                style = animationStyle
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        com.hinnka.mycamera.utils.PLog.e("CaptureAnimation", "Failed to prepare capture animation", e)
                    } finally {
                        processedBitmap?.recycleIfAlive()
                        if (processedBitmap !== bitmap) bitmap.recycleIfAlive()
                    }
                }
            }

            pendingCaptureAnimationBitmap?.let(::startCaptureAnimation)
                ?: viewModel.glSurfaceView?.capturePreviewFrame(::startCaptureAnimation)
            pendingCaptureAnimationBitmap = null
        }
    }

    val previewSize = state.currentPreviewSize
    val previewAspectRatio = state.getPreviewAspectRatio()
    val previewTransitionCoverFractionState = animateFloatAsState(
        targetValue = when {
            previewTransitionActive && !previewTransitionRevealing -> 1f
            previewTransitionActive -> 0f
            else -> 0f
        },
        animationSpec = if (previewTransitionActive && !previewTransitionRevealing) {
            snap()
        } else {
            tween(
                durationMillis = PreviewTransitionRevealDurationMillis,
                easing = FastOutSlowInEasing
            )
        },
        label = "previewTransitionCoverFraction"
    )
    val previewTransitionCoverFraction = previewTransitionCoverFractionState.value

    fun cancelZoomStopAnimation() {
        zoomStopAnimationJob?.cancel()
        zoomStopAnimationJob = null
    }

    fun animateCurrentLensToZoomStop(targetZoom: Float) {
        cancelZoomStopAnimation()
        val startZoom = viewModel.zoomRatioByMain
        if (abs(startZoom - targetZoom) <= ZoomStopAnimationCompletionThreshold) {
            viewModel.setZoomRatio(targetZoom)
            return
        }
        zoomStopAnimationJob = scope.launch {
            val progress = Animatable(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = resolveZoomStopAnimationDurationMillis(startZoom, targetZoom),
                    easing = FastOutSlowInEasing
                )
            ) {
                viewModel.setZoomRatio(
                    interpolateZoomRatio(
                        startZoom = startZoom,
                        targetZoom = targetZoom,
                        progress = value
                    )
                )
            }
            viewModel.setZoomRatio(targetZoom)
        }
    }

    fun runPreviewTransition(onSwitch: () -> Unit) {
        cancelZoomStopAnimation()
        lensSwitchTransition.cancel()
        previewTransitionActive = true
        previewTransitionRevealing = false
        previewTransitionToken += 1
        previewTransitionAwaitingResume = true
        previewTransitionSawPause = false
        scope.launch {
            withFrameNanos { }
            onSwitch()
        }
    }

    fun switchToLensWithPreviewTransition(cameraId: String) {
        lensSwitchTransition.cancelPendingSwitch()
        if (cameraId == state.getCurrentCameraInfo()?.cameraId) return
        val targetCamera = state.availableCameras.firstOrNull { it.cameraId == cameraId } ?: return
        val targetZoom = targetCamera.displayIntrinsicZoomRatio.takeIf { it > 0f }
            ?: targetCamera.intrinsicZoomRatio.takeIf { it > 0f }
            ?: 1f
        if (viewModel.isVideoLensLocked()) {
            animateCurrentLensToZoomStop(targetZoom)
            return
        }
        cancelZoomStopAnimation()
        lensSwitchTransition.switchLens(cameraId, targetZoom) { viewModel.switchToLens(cameraId) }
    }

    fun setZoomWithPreviewTransition(targetZoom: Float) {
        lensSwitchTransition.cancelPendingSwitch()
        cancelZoomStopAnimation()
        if (viewModel.isVideoLensLocked()) {
            viewModel.setZoomRatio(targetZoom)
            return
        }
        if (viewModel.isCurrentLensCustomZoomRatioStop(targetZoom)) {
            viewModel.setZoomRatio(targetZoom)
            return
        }
        val currentCamera = state.getCurrentCameraInfo()
        val currentCameraId = currentCamera?.cameraId ?: "0"
        val camera = viewModel.findOptimalLens(
            targetZoom,
            state.availableCameras,
            currentCameraId
        )
        if (camera != null && camera.cameraId != currentCamera?.cameraId) {
            lensSwitchTransition.switchLens(camera.cameraId, targetZoom) {
                viewModel.switchToLensAndSetZoomRatio(camera.cameraId, targetZoom)
            }
        } else {
            viewModel.setZoomRatio(targetZoom)
        }
    }

    fun animateZoomStopWithPreviewTransition(targetZoom: Float) {
        lensSwitchTransition.cancelPendingSwitch()
        cancelZoomStopAnimation()
        if (viewModel.isVideoLensLocked() ||
            viewModel.isCurrentLensCustomZoomRatioStop(targetZoom)
        ) {
            animateCurrentLensToZoomStop(targetZoom)
            return
        }
        val currentCamera = state.getCurrentCameraInfo()
        val currentCameraId = currentCamera?.cameraId ?: "0"
        val camera = viewModel.findOptimalLens(
            targetZoom,
            state.availableCameras,
            currentCameraId
        )
        if (camera != null && camera.cameraId != currentCamera?.cameraId) {
            lensSwitchTransition.switchLens(camera.cameraId, targetZoom) {
                viewModel.switchToLensAndSetZoomRatio(camera.cameraId, targetZoom)
            }
        } else {
            animateCurrentLensToZoomStop(targetZoom)
        }
    }

    fun switchCameraWithPreviewTransition() {
        runPreviewTransition { viewModel.switchCamera() }
    }

    fun setShootingModeWithPreviewTransition(mode: CameraShootingMode) {
        if ((mode == CameraShootingMode.PROFESSIONAL || mode == CameraShootingMode.MONOCHROME) &&
            !state.isRawSupported
        ) return
        val targetUltraHighResolution = mode == CameraShootingMode.ULTRA_HIGH_RESOLUTION
        val targetMonochrome = mode == CameraShootingMode.MONOCHROME
        if (targetUltraHighResolution && !state.ultraHighResolutionSupported) return
        if ((targetUltraHighResolution || state.ultraHighResolutionEnabled) && !state.canChangeUltraHighResolutionMode) {
            return
        }

        val targetCaptureMode = when (mode) {
            CameraShootingMode.PROFESSIONAL,
            CameraShootingMode.ULTRA_HIGH_RESOLUTION,
            CameraShootingMode.MONOCHROME,
            CameraShootingMode.PHOTO -> CaptureMode.PHOTO
            CameraShootingMode.PORTRAIT -> CaptureMode.PORTRAIT
            CameraShootingMode.VIDEO -> CaptureMode.VIDEO
        }
        val targetUseRaw = when (mode) {
            CameraShootingMode.PROFESSIONAL -> true
            CameraShootingMode.PHOTO,
            CameraShootingMode.MONOCHROME,
            CameraShootingMode.PORTRAIT -> false
            CameraShootingMode.ULTRA_HIGH_RESOLUTION,
            CameraShootingMode.VIDEO -> null
        }
        if (
            targetCaptureMode == state.captureMode &&
            targetUltraHighResolution == state.ultraHighResolutionEnabled &&
            targetMonochrome == state.monochromeModeEnabled &&
            (targetUseRaw == null || targetUseRaw == state.useRaw)
        ) {
            return
        }

        runPreviewTransition {
            if (targetCaptureMode == CaptureMode.VIDEO && state.aspectRatio == AspectRatio.XPAN) {
                viewModel.setAspectRatio(AspectRatio.RATIO_4_3)
            }
            viewModel.setShootingMode(
                targetCaptureMode,
                targetUseRaw,
                ultraHighResolution = targetUltraHighResolution,
                monochrome = targetMonochrome,
            )
        }
    }

    LaunchedEffect(previewTransitionToken, state.isPreviewActive, previewTransitionAwaitingResume) {
        if (!previewTransitionAwaitingResume) return@LaunchedEffect

        if (!state.isPreviewActive) {
            previewTransitionSawPause = true
            return@LaunchedEffect
        }

        if (previewTransitionSawPause) {
            delay(80)
            previewTransitionRevealing = true
            delay(220)
            previewTransitionActive = false
            previewTransitionAwaitingResume = false
            previewTransitionSawPause = false
        }
    }

    val shouldKeepScreenOn = keepScreenOn || state.videoRecordingState.isRecording

    DisposableEffect(activity, shouldKeepScreenOn) {
        if (shouldKeepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    LaunchedEffect(previewTransitionToken) {
        if (previewTransitionToken == 0) return@LaunchedEffect
        delay(700)
        if (previewTransitionAwaitingResume) {
            previewTransitionRevealing = true
            delay(220)
            previewTransitionActive = false
            previewTransitionAwaitingResume = false
            previewTransitionSawPause = false
        }
    }

    LaunchedEffect(
        state.isPreviewActive,
        state.captureMode,
        hasPlayedInitialPreviewTransition,
        canStartShutterAnimation
    ) {
        val canRevealInitialPreview =
            canStartShutterAnimation ||
                state.captureMode == CaptureMode.VIDEO
        if (hasPlayedInitialPreviewTransition || !state.isPreviewActive || !canRevealInitialPreview) return@LaunchedEffect
        previewTransitionActive = true
        delay(InitialPreviewTransitionDelayMillis)
        previewTransitionRevealing = true
        delay(PreviewTransitionRevealDurationMillis.toLong())
        previewTransitionActive = false
        hasPlayedInitialPreviewTransition = true
    }

    var showGhostPermissionDialog by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel.showGhostPermissions) {
        if (viewModel.showGhostPermissions) {
            showGhostPermissionDialog = true
            viewModel.showGhostPermissions = false
        }
    }

    if (viewModel.showPaymentDialog) {
        PaymentDialog(
            onDismiss = { viewModel.showPaymentDialog = false },
            onPurchase = {
                if (activity != null) {
                    viewModel.purchase(activity)
                }
                viewModel.showPaymentDialog = false
            }
        )
    }

    if (viewModel.showEnhancedStabilizationUnavailableDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissEnhancedStabilizationUnavailableDialog,
            title = {
                Text(
                    text = stringResource(R.string.eis_plus_unavailable_title),
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.eis_plus_unavailable_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::dismissEnhancedStabilizationUnavailableDialog) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }

    if (showGhostPermissionDialog) {
        AlertDialog(
            onDismissRequest = { showGhostPermissionDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.ghost_mode_dialog_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.ghost_mode_dialog_description),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(R.string.ghost_mode_permissions_required),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.ghost_mode_overlay_permission),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.ghost_mode_file_permission),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showGhostPermissionDialog = false
                        isGhostPermissionFlowActive = true
                        if (!Settings.canDrawOverlays(context)) {
                            ghostLauncher.launch(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    ("package:${context.packageName}").toUri()
                                )
                            )
                        } else if (!Environment.isExternalStorageManager()) {
                            ghostLauncher.launch(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    ("package:${context.packageName}").toUri()
                                )
                            )
                        } else {
                            isGhostPermissionFlowActive = false
                            viewModel.togglePhantomMode()
                        }
                    }
                ) {
                    Text(stringResource(R.string.ghost_mode_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showGhostPermissionDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                cameraScreenBounds = coordinates.boundsInRoot()
            }
    ) {

        val backgroundPainter = rememberBackgroundPainter(viewModel)

        val isVideoMode = state.captureMode == CaptureMode.VIDEO
        val isPhotoStyleMode = state.captureMode != CaptureMode.VIDEO
        val onParameterClick: (CameraParameter) -> Unit = { parameter ->
            val wasSelected = selectedParameter == parameter
            selectedParameter = parameter
            showParameterRuler = !wasSelected || !showParameterRuler
        }
        val onWhiteBalanceLongClick = {
            if (selectedParameter == CameraParameter.WHITE_BALANCE) {
                showParameterRuler = false
            }
            viewModel.setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }
        LaunchedEffect(showParameterRuler) {
            if (!showParameterRuler) {
                parameterRulerBounds = null
            }
        }
        LaunchedEffect(state.isApertureAdjustable) {
            if (selectedParameter == CameraParameter.APERTURE && !state.isApertureAdjustable) {
                showParameterRuler = false
            }
        }

        val density = LocalDensity.current
        val width = with(density) { constraints.maxWidth.toDp() }
        val height = with(density) { constraints.maxHeight.toDp() }
        val topSafePadding = cameraTopSafePadding()
        val topBarOffset = 0.dp
        val topBarBaseHeight = if (isVideoMode) {
            VideoTopBarBaseHeight
        } else {
            CameraTopBarBaseHeight
        }
        val topBarHeight = topBarBaseHeight + topSafePadding
        val topBarBottom = topBarHeight + topBarOffset - 4.dp
        val navigationBarHeight = with(density) {
            WindowInsets.navigationBars.getBottom(this).toDp()
        }
        val contentHeight = (height - navigationBarHeight).coerceAtLeast(0.dp)
        val viewfinderFramePadding = if (isXpan) XpanViewfinderInnerBorder * 2 else 0.dp
        val sideControlSpace = if (isXpan) XpanSideControlReservedWidth else 0.dp
        val maxCardWidth = (width - sideControlSpace * 2)
            .coerceAtLeast(viewfinderFramePadding)
        val maxCardHeight = if (isXpan) {
            (contentHeight - topBarBottom - CameraControlsLayoutDefaults.XpanViewfinderClearance)
                .coerceAtLeast(viewfinderFramePadding)
        } else {
            contentHeight
        }
        val maxViewfinderContentWidth = (maxCardWidth - viewfinderFramePadding)
            .coerceAtLeast(0.dp)
        val maxViewfinderContentHeight = (maxCardHeight - viewfinderFramePadding)
            .coerceAtLeast(0.dp)
        val viewfinderContentWidth = minOf(
            maxViewfinderContentWidth,
            maxViewfinderContentHeight * previewAspectRatio
        )
        val cardWidth = viewfinderContentWidth + viewfinderFramePadding
        val cardHeight = viewfinderContentWidth / previewAspectRatio + viewfinderFramePadding
        val xpanSideWidth = ((width - cardWidth) / 2).coerceAtLeast(0.dp)
        val placeViewfinderBelowTopBar = contentHeight - cardHeight >= topBarBottom
        // Balance small previews between the toolbar and collapsed controls. Reserving both
        // bars first prevents the downward shift from pushing parameters back into the image.
        val extraViewfinderTopSpacing = if (isXpan) {
            0.dp
        } else {
            ((contentHeight - topBarBottom - cardHeight -
                CameraControlsLayoutDefaults.CollapsedControlsHeight) / 2).coerceAtLeast(0.dp)
        }
        val viewfinderTop = if (placeViewfinderBelowTopBar) {
            topBarBottom + extraViewfinderTopSpacing
        } else {
            ((contentHeight - cardHeight) / 2).coerceAtLeast(0.dp)
        }
        val viewfinderTopOverlayPadding = (topBarBottom - viewfinderTop).coerceAtLeast(0.dp)

        val topBar = @Composable {
            val targetLensType = if (state.currentLensType == LensType.FRONT) LensType.BACK_MAIN else LensType.FRONT
            CameraTopBar(
                captureMode = state.captureMode,
                isRecording = state.videoRecordingState.isRecording,
                recordingElapsedMs = state.videoRecordingState.elapsedMs,
                flashMode = state.flashMode,
                onFlashToggle = {
                    viewModel.toggleFlash()
                },
                timerSeconds = state.timerSeconds,
                onTimerToggle = { viewModel.toggleTimer() },
                cameraSwitchEnabled = !state.videoRecordingState.isRecording &&
                    !state.videoRecordingState.isProcessing &&
                    !previewTransitionActive && !lensSwitchTransition.isActive &&
                    state.availableCameras.any { it.lensType == targetLensType },
                onSwitchCameraClick = ::switchCameraWithPreviewTransition,
                useLivePhoto = state.isLivePhotoEnabled,
                livePhotoToggleEnabled = !state.ultraHighResolutionEnabled,
                onLivePhotoToggle = { viewModel.setUseLivePhoto(!state.useLivePhoto) },
                videoConfig = state.videoConfig,
                videoCapabilities = state.videoCapabilities,
                onVideoTorchToggle = { videoTorchEnabled = !state.videoConfig.torchEnabled },
                onVideoStabilizationModeChange = viewModel::setVideoStabilizationMode,
                onVideoResolutionClick = {
                    cycleVideoResolution(state)?.let(viewModel::setVideoResolution)
                },
                onVideoFpsClick = {
                    cycleVideoFps(state)?.let(viewModel::setVideoFps)
                },
                onSettingsClick = {
                    activePanel = if (activePanel == ActivePanel.SETTINGS) ActivePanel.NONE else ActivePanel.SETTINGS
                },
                modifier = Modifier
                    .padding(top = topSafePadding)
                    .offset(y = topBarOffset)
            )
        }

        val onToggleClassicControlsSheet: () -> Unit = {
            if (showClassicControlsSheet) {
                showClassicControlsSheet = false
            } else {
                classicControlsParameter = CameraParameter.EXPOSURE_COMPENSATION
                showParameterRuler = false
                if (activePanel != ActivePanel.NONE) {
                    activePanel = ActivePanel.NONE
                }
                showClassicControlsSheet = true
            }
        }

        val zoomBar = @Composable {
            if (!showShootingControls || isXpan || showClassicControlsSheet) {
                SideEffect { zoomBarBounds = null }
            }
            AnimatedVisibility(
                visible = showShootingControls && !isXpan && !showClassicControlsSheet,
                enter = fadeIn(tween(120)),
                exit = ExitTransition.None
            ) {
                ZoomControlBar(
                    viewModel = viewModel,
                    zoomRatio = viewModel.zoomRatioByMain,
                    availableCameras = state.availableCameras,
                    currentCameraId = state.getCurrentCameraInfo()?.cameraId ?: "0",
                    onZoomChange = { setZoomWithPreviewTransition(it) },
                    onZoomStopClick = { animateZoomStopWithPreviewTransition(it) },
                    onLensSwitch = { lensId -> switchToLensWithPreviewTransition(lensId) },
                    onMeteringModeChange = ::updateMeteringMode,
                    trailingAction = if (!isProShootingMode) {
                        {
                            val isActive = showClassicControlsSheet || state.hasNonProManualAdjustments()
                            IconButton(
                                onClick = onToggleClassicControlsSheet,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Tune,
                                    contentDescription = stringResource(R.string.camera_parameter_exposure),
                                    tint = if (isActive) AccentColor else Color.White,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .autoRotate()
                                )
                            }
                        }
                    } else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coordinates ->
                            zoomBarBounds = coordinates.boundsInRoot()
                        }
                )
            }
        }

        val parameterRuler = @Composable { rulerModifier: Modifier ->
            val parameter = selectedParameter
            val cameraId = state.currentCameraId
            val whiteBalanceSelected = parameter == CameraParameter.WHITE_BALANCE
            val isWhiteBalanceAuto = state.awbMode == CameraMetadata.CONTROL_AWB_MODE_AUTO
            val whiteBalanceCurrentValue = if (isWhiteBalanceAuto) {
                state.actualAwbTemperature?.toFloat() ?: 0f
            } else {
                state.awbTemperature.toFloat()
            }
            val apertureValue = state.requestedPhysicalAperture
                ?: state.physicalAperture
                ?: state.availableApertures.firstOrNull() ?: 0f
            val apertureSelected = parameter == CameraParameter.APERTURE
            val evRange = state.getExposureCompensationRange()
            val evStep = state.getExposureCompensationStep()
            ParameterRuler(
                parameter = parameter,
                currentValue = when (parameter) {
                    CameraParameter.EXPOSURE_COMPENSATION -> state.exposureCompensation * evStep
                    CameraParameter.SHUTTER_SPEED -> state.shutterSpeed.toFloat()
                    CameraParameter.APERTURE -> apertureValue
                    CameraParameter.ISO -> state.iso.toFloat()
                    CameraParameter.FOCUS -> state.focusDistance
                    CameraParameter.WHITE_BALANCE -> whiteBalanceCurrentValue
                },
                minValue = when (parameter) {
                    CameraParameter.EXPOSURE_COMPENSATION -> evRange.lower * evStep
                    CameraParameter.SHUTTER_SPEED -> state.getManualShutterSpeedRange().lower.toFloat()
                    CameraParameter.APERTURE -> state.availableApertures.firstOrNull() ?: apertureValue
                    CameraParameter.ISO -> state.getIsoRange().lower.toFloat()
                    CameraParameter.FOCUS -> 0f
                    CameraParameter.WHITE_BALANCE -> state.awbTemperatureMin.toFloat()
                },
                maxValue = when (parameter) {
                    CameraParameter.EXPOSURE_COMPENSATION -> evRange.upper * evStep
                    CameraParameter.SHUTTER_SPEED -> state.getManualShutterSpeedRange().upper.toFloat()
                    CameraParameter.APERTURE -> state.availableApertures.lastOrNull() ?: apertureValue
                    CameraParameter.ISO -> state.getIsoRange().upper.toFloat()
                    CameraParameter.FOCUS -> state.minimumFocusDistance
                    CameraParameter.WHITE_BALANCE -> state.awbTemperatureMax.toFloat()
                },
                isAdjustable = showParameterRuler && when (parameter) {
                    CameraParameter.EXPOSURE_COMPENSATION -> state.isAutoExposure && evRange.lower < evRange.upper
                    CameraParameter.SHUTTER_SPEED, CameraParameter.ISO -> true
                    CameraParameter.APERTURE -> state.isApertureAdjustable
                    CameraParameter.FOCUS -> state.minimumFocusDistance > 0f
                    CameraParameter.WHITE_BALANCE -> state.canAdjustWhiteBalance
                },
                isAutoMode = when (parameter) {
                    CameraParameter.SHUTTER_SPEED -> state.isShutterSpeedAuto
                    CameraParameter.APERTURE -> state.isApertureAuto
                    CameraParameter.ISO -> state.isIsoAuto
                    CameraParameter.FOCUS -> state.isAutoFocus
                    CameraParameter.WHITE_BALANCE -> isWhiteBalanceAuto
                    CameraParameter.EXPOSURE_COMPENSATION -> false
                },
                showAutoButton = parameter != CameraParameter.EXPOSURE_COMPENSATION &&
                    (!whiteBalanceSelected || state.canAdjustWhiteBalance),
                showScale = !whiteBalanceSelected || state.canAdjustWhiteBalance,
                isAutoModeToggleEnabled = when (parameter) {
                    CameraParameter.FOCUS -> state.minimumFocusDistance > 0f
                    CameraParameter.APERTURE -> state.isApertureAdjustable
                    else -> true
                },
                valueStep = evStep,
                discreteValues = state.availableApertures.takeIf { apertureSelected },
                resetValue = parameter.defaultResetValue(),
                showHyperfocalButton = parameter == CameraParameter.FOCUS && state.minimumFocusDistance > 0f,
                hyperfocalEnabled = state.isHyperfocalFocusEnabled,
                hyperfocalDistanceMeters = state.hyperfocalDistanceMeters,
                onHyperfocalToggle = { enabled ->
                    viewModel.setHyperfocalFocusEnabled(enabled)
                },
                onValueChange = onValueChange@{ value ->
                    if (!showParameterRuler || parameter != selectedParameter || cameraId != state.currentCameraId) {
                        return@onValueChange
                    }
                    when (parameter) {
                        CameraParameter.EXPOSURE_COMPENSATION -> viewModel.setExposureCompensation((value / evStep).roundToInt())
                        CameraParameter.SHUTTER_SPEED -> viewModel.setShutterSpeed(value.toLong())
                        CameraParameter.APERTURE -> viewModel.setPhysicalAperture(value)
                        CameraParameter.ISO -> viewModel.setIso(value.toInt())
                        CameraParameter.FOCUS -> viewModel.setFocusDistance(value)
                        CameraParameter.WHITE_BALANCE -> viewModel.setAwbTemperature(value.toInt())
                    }
                },
                onAutoModeToggle = {
                    when (parameter) {
                        CameraParameter.SHUTTER_SPEED -> viewModel.setShutterSpeedAuto(!state.isShutterSpeedAuto)
                        CameraParameter.APERTURE -> viewModel.setPhysicalApertureAuto(!state.isApertureAuto)
                        CameraParameter.ISO -> viewModel.setIsoAuto(!state.isIsoAuto)
                        CameraParameter.WHITE_BALANCE -> {
                            if (showParameterRuler && selectedParameter == parameter && cameraId == state.currentCameraId) {
                                viewModel.setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
                            }
                        }

                        CameraParameter.FOCUS -> viewModel.setAutoFocus(!state.isAutoFocus)
                        else -> {}
                    }
                },
                modifier = rulerModifier,
            )
        }

        val parameterBar = @Composable {
                activeParameter: CameraParameter?,
                onParameterClick: (CameraParameter) -> Unit ->
            CameraParameterBar(
                state = state,
                selectedParameter = activeParameter,
                onParameterClick = onParameterClick,
                onWhiteBalanceLongClick = onWhiteBalanceLongClick
            )
        }

        val viewfinderInnerContent: @Composable BoxScope.(Dp) -> Unit = { overlayTopPadding ->
                Box(
                    modifier = Modifier
                        .padding(if (isXpan && !isM3Ui) XpanViewfinderInnerBorder else 0.dp)
                        .fillMaxSize()
                        .background(Color.Black)
                        .onGloballyPositioned { coordinates ->
                            previewBounds = coordinates.boundsInRoot()
                        }
                        .pointerInput(state.availableCameras) {
                            val switchThreshold = max(size.width * 0.25f, 96.dp.toPx())
                            val flingVelocity = 900.dp.toPx()
                            val minFlingDistance = 48.dp.toPx()
                            val touchSlop = viewConfiguration.touchSlop
                            val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                            awaitEachGesture {
                                var gestureStartedInPreviewControl: Boolean? = null
                                var childConsumedDrag = false
                                // 横向滑动切换 LUT：先越过 touch slop 并确认以横向为主才进入拖动，
                                // 竖向/斜向手势与点按不会触发。
                                var swipeStart: Offset? = null
                                var swipeDownTime = 0L
                                var swipeDecided = false
                                var swipeTracking = false
                                val velocityTracker = VelocityTracker()
                                fun cancelSwipe() {
                                    if (swipeTracking) lutSwipeState.cancel()
                                    swipeTracking = false
                                    swipeDecided = true
                                }
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (gestureStartedInPreviewControl == null) {
                                        val firstPressedChange =
                                            event.changes.firstOrNull { it.pressed }
                                        val currentPreviewBounds = previewBounds
                                        gestureStartedInPreviewControl =
                                            if (firstPressedChange != null && currentPreviewBounds != null) {
                                                val positionInRoot =
                                                    currentPreviewBounds.topLeft + firstPressedChange.position
                                                zoomBarBounds?.contains(positionInRoot) == true ||
                                                    parameterRulerBounds?.contains(positionInRoot) == true ||
                                                    virtualApertureBadgeBounds?.contains(positionInRoot) == true ||
                                                    virtualAperturePanelBounds?.contains(positionInRoot) == true
                                            } else {
                                                false
                                            }
                                    }
                                    if (gestureStartedInPreviewControl == true) {
                                        if (event.changes.all { !it.pressed }) {
                                            viewModel.isZooming = false
                                            break
                                        }
                                        continue
                                    }
                                    if (event.changes.size >= 2) {
                                        // Pinch to zoom
                                        childConsumedDrag = true
                                        cancelSwipe()
                                        viewModel.isZooming = true
                                        val zoom = event.calculateZoom()
                                        if (zoom != 1f) {
                                            val zoomRange = viewModel.state.value.getCurrentCameraInfo()
                                                ?.takeIf { it.lensType == LensType.FRONT }
                                                ?.frontDisplayZoomRange()
                                                ?: viewModel.globalMinZoom..viewModel.globalMaxZoom
                                            val nextZoom = (viewModel.zoomRatioByMain * zoom).coerceIn(zoomRange)
                                            setZoomWithPreviewTransition(nextZoom)
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (event.changes.size == 1) {
                                        // Single finger -> horizontal drag for LUT switch
                                        val change = event.changes[0]
                                        if (change.isConsumed && change.position != change.previousPosition) {
                                            childConsumedDrag = true
                                            cancelSwipe()
                                        }
                                        if (change.pressed && !childConsumedDrag) {
                                            val start = swipeStart ?: change.position.also {
                                                swipeStart = it
                                                swipeDownTime = change.uptimeMillis
                                                velocityTracker.resetTracking()
                                            }
                                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                                            val dx = change.position.x - start.x
                                            val dy = change.position.y - start.y
                                            if (!swipeDecided && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                                                swipeDecided = true
                                                val previousLut = viewModel.peekPreviousLut()
                                                val nextLut = viewModel.peekNextLut()
                                                val horizontal = abs(dx) > abs(dy) * 1.5f
                                                // 按住超过长按时长后才移动属于长按锁焦，不再作为滑动切换
                                                val afterLongPress =
                                                    change.uptimeMillis - swipeDownTime >= longPressTimeout
                                                if (
                                                    horizontal &&
                                                    !afterLongPress &&
                                                    nextLut != null &&
                                                    nextLut.id != currentLutId
                                                ) {
                                                    swipeTracking = true
                                                    lutSwipeState.begin(
                                                        width = size.width,
                                                        threshold = switchThreshold,
                                                        previousName = previousLut?.getName(),
                                                        nextName = nextLut.getName(),
                                                    )
                                                }
                                            }
                                            if (swipeTracking) {
                                                // 消费事件，使预览上的点按对焦 / 长按锁焦随之取消
                                                change.consume()
                                                lutSwipeState.drag(sign(dx) * max(abs(dx) - touchSlop, 0f))
                                            }
                                        } else if (!change.pressed && swipeTracking) {
                                            change.consume()
                                            val direction = lutSwipeState.release(
                                                velocityX = velocityTracker.calculateVelocity().x,
                                                flingVelocity = flingVelocity,
                                                minFlingDistance = minFlingDistance,
                                            )
                                            swipeTracking = false
                                            val selectedLut = when {
                                                direction > 0 -> viewModel.switchToPreviousLut()
                                                direction < 0 -> viewModel.switchToNextLut()
                                                else -> null
                                            }
                                            if (selectedLut != null) {
                                                lutSwipeState.commit(direction, selectedLut.getName())
                                            } else {
                                                lutSwipeState.cancel()
                                            }
                                        }
                                    }

                                    if (event.changes.all { !it.pressed }) {
                                        cancelSwipe()
                                        viewModel.isZooming = false
                                        break
                                    }
                                }
                            }
                        },
                ) {
                    val currentCameraId = state.currentCameraId
                    val calibrationOffset by viewModel.getCameraOrientationOffset(currentCameraId)
                        .collectAsState(initial = 0)
                    val eyeFocusActive = eyeFocusEnabled &&
                        viewModel.isEyeFocusRuntimeAvailable &&
                        state.isAutoFocus &&
                        !state.isHyperfocalFocusEnabled &&
                        (state.focusPoint == null || state.focusPointSource == FocusPointSource.EYE)
                    val showFocusMagnifier = focusMagnifierEnabled &&
                        state.isPreviewActive &&
                        !state.isAutoFocus &&
                        !state.isHyperfocalFocusEnabled &&
                        state.minimumFocusDistance > 0f &&
                        !glassPanelVisible &&
                        !previewTransitionActive &&
                        !lensSwitchTransition.isActive

                    // 相机准备完成后再创建 Surface，首次只打开最终选中的镜头。
                    if (isCameraPrepared) {
                        CameraPreviewGL(
                            aspectRatio = previewAspectRatio,
                            previewSize = previewSize,
                            captureSize = state.currentCaptureSize,
                            captureMode = state.captureMode,
                            sensorOrientation = state.getCurrentCameraInfo()?.sensorOrientation
                                ?: 0,
                            lensFacing = if (state.getCurrentCameraInfo()?.lensFacing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT) 0 else 1,
                            calibrationOffset = calibrationOffset,
                            frameOpticalInversionResolver = viewModel::isFrameOpticallyInverted,
                            baselineLut = if (state.isMonochromeMode) null else viewModel.currentBaselineLutConfig,
                            currentLut = if (state.isMonochromeMode) null else currentLutLook.config,
                            enginePreviewSettings = viewModel.currentEnginePreviewSettings,
                            baselineColorRecipeParams = if (state.isMonochromeMode) ColorRecipeParams() else currentBaselineRecipeParams,
                            colorRecipeParams = if (state.isMonochromeMode) {
                                ColorRecipeParams(
                                    clarity = state.monochromeClarity,
                                    filmGrain = state.monochromeGrain,
                                )
                            } else {
                                previewRecipeParams
                            },
                            focusPoint = state.focusPoint,
                            meteringPoint = state.meteringPoint,
                            canMoveMeteringPoint = state.canSetMeteringPoint &&
                                !state.isCapturing &&
                                activePanel == ActivePanel.NONE &&
                                !isVirtualApertureExpanded,
                            onMeteringPointMove = viewModel::moveMeteringPoint,
                            onFocusPointMove = viewModel::moveFocusPoint,
                            onMeteringPointMerge = viewModel::mergeMeteringPoint,
                            focusPointSource = state.focusPointSource,
                            isFocusLocked = state.isFocusLocked,
                            isFocusing = state.isFocusing,
                            focusSuccess = state.focusSuccess,
                            previewMeteringPoint = state.previewMeteringPoint,
                            previewMeteringMode = state.previewMeteringMode,
                            previewMeteringUsesEye = state.previewMeteringUsesEye,
                            onSurfaceTextureReady = { surfaceTexture ->
                                previewSurfaceTexture = surfaceTexture
                            },
                            onSurfaceDestroyed = { surfaceTexture ->
                                if (previewSurfaceTexture === surfaceTexture) {
                                    previewSurfaceTexture = null
                                }
                                viewModel.closeCamera(surfaceTexture)
                            },
                            onTap = { x, y, w, h ->
                                if (state.isFocusLocked) {
                                    viewModel.unlockFocus()
                                } else if (activePanel != ActivePanel.NONE) {
                                    activePanel = ActivePanel.NONE
                                } else if (isVirtualApertureExpanded) {
                                    isVirtualApertureExpanded = false
                                } else {
                                    viewModel.focusOnPoint(x, y, w, h)
                                }
                            },
                            onLongPress = { x, y, w, h ->
                                if (activePanel != ActivePanel.NONE) {
                                    activePanel = ActivePanel.NONE
                                } else if (isVirtualApertureExpanded) {
                                    isVirtualApertureExpanded = false
                                } else {
                                    viewModel.lockFocusOnPoint(x, y, w, h)
                                }
                            },
                            onHistogramUpdated = { viewModel.handleHistogramUpdate(it) },
                            onMeteringUpdated = { w, l -> viewModel.handleMeteringUpdate(w, l) },
                            onHighlightPointUpdated = { hx, hy ->
                                viewModel.handleHighlightPointUpdate(
                                    hx,
                                    hy
                                )
                            },
                            onEyeFocusInputAvailable = if (eyeFocusActive) {
                                viewModel::handleEyeFocusInputUpdate
                            } else {
                                null
                            },
                            onFirstPreviewFrame = viewModel::onFirstPreviewFrame,
                            onGLSurfaceViewReady = {
                                previewSurfaceView = it
                                viewModel.glSurfaceView = it
                            },
                            livePhotoRecorder = viewModel.livePhotoRecorder,
                            videoLogProfile = state.videoConfig.logProfile,
                            isEyeFocusBusy = viewModel.isEyeFocusBusy,
                            isAutoFocus = state.isAutoFocus,
                            focusPeakingEnabled = focusPeakingEnabled && !state.isHyperfocalFocusEnabled,
                            focusMagnifierTopInset = overlayTopPadding.takeIf { showFocusMagnifier },
                            stabilizationCoordinator = viewModel.realtimeStabilizationCoordinator,
                            previewYuvChannel = viewModel.previewYuvChannel,
                            sharedEisRgbFrames = viewModel.sharedEisRgbFrames,
                            stabilizationInputSize = if (
                                state.captureMode == CaptureMode.VIDEO &&
                                state.videoConfig.stabilizationMode ==
                                    VideoStabilizationMode.ENHANCED
                            ) {
                                state.videoCapabilities
                                    .enhancedStabilizationInputSizesByResolution[
                                        state.videoConfig.resolution
                                    ] ?: previewSize
                            } else {
                                previewSize
                            },
                            photoPreviewStabilizationEnabled =
                                state.isPhotoPreviewStabilizationEnabled,
                            videoPreviewStabilizationEnabled =
                                state.videoConfig.stabilizationMode ==
                                    VideoStabilizationMode.ENHANCED,
                            videoPreviewStabilizationStrength =
                                state.videoConfig.enhancedStabilizationStrength,
                            videoPreviewStabilizationLookahead =
                                state.videoConfig.enhancedStabilizationLookahead,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = if (previewTransitionActive || previewTransitionCoverFractionState.value > 0.001f) 1f else 0f
                            }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.5f)
                                .align(Alignment.TopCenter)
                                .graphicsLayer {
                                    translationY = -size.height * (1f - previewTransitionCoverFractionState.value)
                                }
                                .background(Color.Black)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.5f)
                                .align(Alignment.BottomCenter)
                                .graphicsLayer {
                                    translationY = size.height * (1f - previewTransitionCoverFractionState.value)
                                }
                                .background(Color.Black)
                        )
                    }

                    LensSwitchTransitionOverlay(lensSwitchTransition, Modifier.fillMaxSize())

                    val showLivePhotoIndicator = state.isLivePhotoEnabled

                    Box(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        multipleExposureState.previewBitmap?.takeIf { useMultipleExposure && state.captureMode.isPhoto }?.let { previewBitmap ->
                            Image(
                                bitmap = previewBitmap.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .autoRotate(matchParentSize = true),
                                alpha = multipleExposureState.previewOverlayAlpha,
                                contentScale = ContentScale.Crop
                            )
                        }

                        // 实时直方图 (Overlaid on preview if enabled)
                        if (isPhotoStyleMode && state.histogram != null && showHistogram) {
                            HistogramView(
                                histogram = state.histogram,
                                modifier = Modifier
                                    .padding(
                                        start = 8.dp,
                                        top = overlayTopPadding + 8.dp
                                    )
                                    .size(80.dp, 40.dp)
                                    .align(Alignment.TopStart)
                                    .autoRotate(dx = -20.dp, dy = 20.dp)
                            )
                        }

                        // 网格线覆盖
                        if (state.showGrid) {
                            GridOverlay(
                                aspectRatio = previewAspectRatio,
                                style = state.gridStyle,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        // 水平仪覆盖
                        if (showLevelIndicator) {
                            LevelIndicatorOverlay(
                                aspectRatio = previewAspectRatio,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        if (showLivePhotoIndicator || showVirtualApertureIndicator) {
                            Column(
                                modifier = Modifier
                                    .padding(
                                        top = overlayTopPadding + 8.dp,
                                        start = 12.dp,
                                        end = 12.dp
                                    )
                                    .align(Alignment.TopEnd),
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (showLivePhotoIndicator) {
                                    if (isM3Ui) {
                                        M3LivePhotoBadge()
                                    } else {
                                        Surface(
                                            color = Color.Black.copy(alpha = 0.8f),
                                            shape = CircleShape
                                        ) {
                                            Icon(
                                                painterResource(R.drawable.ic_live_photo),
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier
                                                    .padding(4.dp)
                                                    .size(18.dp)
                                            )
                                        }
                                    }
                                }
                                if (showVirtualApertureIndicator) {
                                    VirtualApertureControl(
                                        aperture = state.virtualAperture,
                                        expanded = isVirtualApertureExpanded,
                                        onToggleExpanded = {
                                            if (isVirtualApertureExpanded) {
                                                isVirtualApertureExpanded = false
                                            } else {
                                                showParameterRuler = false
                                                showClassicControlsSheet = false
                                                activePanel = ActivePanel.NONE
                                                isVirtualApertureExpanded = true
                                            }
                                        },
                                        onApertureChange = viewModel::setAperture,
                                        onBadgeBoundsChanged = { virtualApertureBadgeBounds = it },
                                        onPanelBoundsChanged = { virtualAperturePanelBounds = it }
                                    )
                                }
                            }
                        }

                        // 倒计时覆盖
                        if (state.countdownValue > 0) {
                            CountdownOverlay(
                                countdownValue = state.countdownValue,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        if (state.burstCapturing && burstCapturingCount > 0) {
                            BurstCaptureOverlay(
                                count = burstCapturingCount,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = overlayTopPadding)
                            )
                        }

                        if (useMultipleExposure && state.captureMode.isPhoto) {
                            if (isM3Ui) {
                                M3MultipleExposureOverlay(
                                    state = multipleExposureState,
                                    onFinish = { viewModel.finishMultipleExposureSession() },
                                    onUndo = { viewModel.undoLastMultipleExposureFrame() },
                                    onCancel = { viewModel.cancelMultipleExposureSession() },
                                    onFrameOpacityChange = { frameIndex, opacity ->
                                        viewModel.setMultipleExposureFrameOpacity(frameIndex, opacity)
                                    },
                                    onNextFrameOpacityChange = { opacity ->
                                        viewModel.setMultipleExposureNextFrameOpacity(opacity)
                                    },
                                    onResetOpacities = { viewModel.resetMultipleExposureOpacities() },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = overlayTopPadding)
                                )
                            } else {
                                MultipleExposureOverlay(
                                    state = multipleExposureState,
                                    onFinish = { viewModel.finishMultipleExposureSession() },
                                    onUndo = { viewModel.undoLastMultipleExposureFrame() },
                                    onCancel = { viewModel.cancelMultipleExposureSession() },
                                    onFrameOpacityChange = { frameIndex, opacity ->
                                        viewModel.setMultipleExposureFrameOpacity(frameIndex, opacity)
                                    },
                                    onNextFrameOpacityChange = { opacity ->
                                        viewModel.setMultipleExposureNextFrameOpacity(opacity)
                                    },
                                    onResetOpacities = { viewModel.resetMultipleExposureOpacities() },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = overlayTopPadding)
                                )
                            }
                        }

                    }

                    if (isXpan && !isM3Ui) {
                        CornerOverlay(
                            modifier = Modifier.fillMaxSize(),
                            radius = XpanViewfinderInnerBorder,
                            color = Color.Black
                        )
                    }

                    LutSwipeIndicator(state = lutSwipeState)
                }
        }

        val viewfinder = @Composable {
            val classicViewfinderShape = RoundedCornerShape(
                when {
                    isXpan -> XpanViewfinderInnerBorder
                    classicViewfinderRoundedCorners -> M3CameraShapeTokens.ViewfinderCornerRadius
                    else -> 0.dp
                }
            )
            Card(
                modifier = Modifier
                    .animateContentSize(alignment = Alignment.Center)
                    .width(cardWidth)
                    .height(cardHeight),
                shape = classicViewfinderShape,
                colors = CardDefaults.cardColors(containerColor = Color.Black)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(classicViewfinderShape)
                ) {
                    viewfinderInnerContent(viewfinderTopOverlayPadding)
                }
            }

            if (isXpan) {
                // Center both side bars in the space above the capture controls, which
                // overlap the lower part of the XPAN viewfinder.
                val sideControlsBottom = minOf(
                    viewfinderTop + cardHeight,
                    contentHeight - CameraControlsLayoutDefaults.CaptureAreaHeight -
                        CameraControlsLayoutDefaults.CaptureClearance
                )
                val sideControlsHeight = (sideControlsBottom - viewfinderTop)
                    .coerceIn(0.dp, cardHeight)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(cardHeight)
                        .padding(bottom = cardHeight - sideControlsHeight),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(xpanSideWidth),
                        contentAlignment = Alignment.Center
                    ) {
                        ZoomControlBarVerticel(
                            viewModel = viewModel,
                            zoomRatio = viewModel.zoomRatioByMain,
                            availableCameras = state.availableCameras,
                            currentCameraId = state.getCurrentCameraInfo()?.cameraId ?: "0",
                            onZoomChange = { setZoomWithPreviewTransition(it) },
                            onZoomStopClick = { animateZoomStopWithPreviewTransition(it) },
                            onLensSwitch = { lensId -> switchToLensWithPreviewTransition(lensId) },
                            onMeteringModeChange = ::updateMeteringMode,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(xpanSideWidth),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isProShootingMode) {
                            CameraParameterBarVerticel(
                                state = state,
                                selectedParameter = selectedParameter.takeIf {
                                    showParameterRuler
                                },
                                onParameterClick = onParameterClick,
                                onWhiteBalanceLongClick = onWhiteBalanceLongClick,
                            )
                        } else {
                            val isActive = showClassicControlsSheet || state.hasNonProManualAdjustments()
                            IconButton(
                                onClick = onToggleClassicControlsSheet,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.Tune,
                                    contentDescription = stringResource(R.string.camera_parameter_exposure),
                                    tint = if (isActive) AccentColor else Color.White,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .autoRotate()
                                )
                            }
                        }
                    }
                }
            }
        }

        val filterSelector: @Composable (Boolean) -> Unit = { showOptions ->
            val isVideoLog = isVideoMode && state.videoConfig.logProfile.isEnabled
            // Retain the previews already displayed by the panel. New captures from a closed
            // camera screen must not start thumbnail rendering for the retained cards.
            var displayedThumbnails by remember(state.currentCameraId, state.captureMode, state.isRawCaptureEnabled) {
                mutableStateOf<Pair<Bitmap?, PresetThumbnailInput?>>(null to null)
            }
            val thumbnails = if (filterPanelExpanded) {
                viewModel.previewThumbnail to viewModel.presetThumbnailInput
            } else displayedThumbnails
            if (filterPanelExpanded) SideEffect { displayedThumbnails = thumbnails }

            if (state.isMonochromeMode) {
                MonochromeLookPanel(
                    selectedFilter = state.monochromeOpticalFilter,
                    selectedToneStyle = state.monochromeToneStyle,
                    clarity = state.monochromeClarity,
                    grain = state.monochromeGrain,
                    onFilterSelected = viewModel::setMonochromeOpticalFilter,
                    onToneStyleSelected = viewModel::setMonochromeToneStyle,
                    onClarityChange = viewModel::setMonochromeClarity,
                    onGrainChange = viewModel::setMonochromeGrain,
                    enabled = !state.isCapturing,
                    cameraBackdrop = panelBackdrop,
                    cameraBackdropBottomLeft = lutBackdropBottomLeft,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) { detectTapGestures { } },
                )
            } else {
            LutSelector(
                availableLuts = viewModel.selectableLutList,
                currentLutId = currentLutId,
                thumbnail = thumbnails.first,
                presetThumbnailInput = thumbnails.second,
                onLutSelected = {
                    discardTransientLookEdits()
                    viewModel.setLut(it)
                },
                allPresets = selectablePresets,
                presetModeEnabled = !isVideoLog,
                activePresetId = activePresetId,
                presetLookActive = presetLookSelected,
                selectedMode = if (isVideoLog) LutSelectorMode.Style else lutSelectorMode,
                onModeSelected = { viewModel.setLutSelectorMode(it) },
                availableFrames = viewModel.availableFrameList,
                currentFrameId = viewModel.currentFrameId,
                onFrameSelected = if (isVideoLog) null else viewModel::setFrame,
                onFrameManagementClick = {
                    activePanel = ActivePanel.NONE
                    onFrameManagementClick()
                },
                onPresetSelected = { preset ->
                    discardTransientLookEdits()
                    viewModel.applyPreset(preset)
                },
                onPresetLongClick = { preset ->
                    presetActionSheetTarget = preset
                },
                onCreatePresetClick = {
                    if (selectablePresets.isNotEmpty()) {
                        showSavePresetSheet = true
                    } else {
                        activePanel = ActivePanel.NONE
                        viewModel.prepareCurrentSettingsPresetDraft(defaultPresetName)
                        onPresetEditClick(null)
                    }
                },
                onEditPreset = { presetId ->
                    activePanel = ActivePanel.NONE
                    onPresetEditClick(presetId)
                },
                onPresetManagementClick = {
                    activePanel = ActivePanel.NONE
                    onPresetManagementClick()
                },
                onEditClick = if (canEditCurrentLut) {
                    { activePanel = ActivePanel.EDIT }
                } else null,
                onManageClick = { lutId ->
                    activePanel = ActivePanel.NONE
                    onFilterManagementClick(lutId)
                },
                categoryOrder = categoryOrder,
                headerContent = if (isVideoLog) {
                    {
                        VideoLogLutModeSelector(
                            mode = state.videoConfig.logLutMode,
                            enabled = !state.videoRecordingState.isRecording &&
                                !state.videoRecordingState.isProcessing,
                            onModeSelected = viewModel::setVideoLogLutMode
                        )
                    }
                } else null,
                presentation = LutSelectorPresentation.Expanded,
                showExpandedOptions = showOptions,
                scrollCaption = filterPanelVisible,
                cameraBackdrop = panelBackdrop,
                cameraBackdropBottomLeft = lutBackdropBottomLeft,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } }
            )
            }
        }

        val onCaptureTapAction: () -> Unit = onCaptureTapAction@{
            if (state.ultraHighResolutionEnabled && !state.isPreviewActive) {
                return@onCaptureTapAction
            }
            if (state.isRawCaptureEnabled) {
                if (rawCaptureTapLocked) {
                    return@onCaptureTapAction
                }
                rawCaptureTapLocked = true
                scope.launch {
                    delay(RawCaptureTapDebounceMillis)
                    rawCaptureTapLocked = false
                }
            }

            if (enableDevelopAnimation && state.captureMode.isPhoto) {
                viewModel.glSurfaceView?.capturePreviewFrame(maxLongEdge = 1440) { bitmap ->
                    if (scope.isActive && enableDevelopAnimation &&
                        currentCaptureModeForEffects.isPhoto
                    ) {
                        pendingCaptureAnimationBitmap?.recycleIfAlive()
                        pendingCaptureAnimationBitmap = bitmap
                    } else {
                        bitmap.recycleIfAlive()
                    }
                }
            }
            viewModel.capture()
        }

        // Precompute a fixed shutter lift purely from screen geometry so the shutter never shifts
        // when switching shooting modes or aspect ratios.
        val classicShutterLift = computeFixedShutterLiftForScreen(
            screenWidth = width,
            screenHeight = contentHeight,
            referenceViewfinderTop = topBarBottom,
            referenceHorizontalMargin = 0.dp,
            collapsedDockHeight = CameraControlsLayoutDefaults.CaptureAreaHeight,
            referenceBelowBarHeight = CameraControlsLayoutDefaults.ParameterBarHeight,
            baseModeGap = CameraControlsLayoutDefaults.ModeSwitcherSpacing
        )
        val classicSpaceBelowPreview =
            (contentHeight - CameraControlsLayoutDefaults.CaptureAreaHeight - classicShutterLift -
                CameraControlsLayoutDefaults.CaptureClearance) - (viewfinderTop + cardHeight)
        val classicParamHeight = if (isProShootingMode) CameraControlsLayoutDefaults.ParameterBarHeight else 0.dp
        val classicZoomHeight = CameraControlsLayoutDefaults.ZoomBarHeight + if (isProShootingMode) 0.dp else 8.dp
        val classicZoomBelowPreview = !isXpan &&
            classicSpaceBelowPreview >= classicParamHeight + classicZoomHeight + CameraControlsLayoutDefaults.BarSpacing

        val controls = @Composable { modifier: Modifier ->
            Controls(
                state = state,
                viewModel = viewModel,
                galleryViewModel = galleryViewModel,
                latestPhoto = latestPhoto,
                useMultipleExposure = useMultipleExposure,
                multipleExposureState = multipleExposureState,
                onGalleryThumbnailBoundsChanged = { bounds ->
                    galleryThumbnailBounds = bounds
                },
                onFilterClick = {
                    if (activePanel == ActivePanel.FILTERS) {
                        activePanel = ActivePanel.NONE
                    } else {
                        showParameterRuler = false
                        activePanel = ActivePanel.FILTERS
                    }
                },
                isFilterPanelOpen = activePanel == ActivePanel.FILTERS,
                filterPanelTransition = filterPanelTransition,
                capturePlacement = capturePlacement,
                filterSelector = filterSelector,
                onCaptureModeSelected = ::setShootingModeWithPreviewTransition,
                modeSwitchEnabled = !previewTransitionActive && !lensSwitchTransition.isActive,
                onCaptureTap = onCaptureTapAction,
                onGalleryClick = {
                    onGalleryClick()
                },
                sideControlInset = if (isXpan) {
                    ((xpanSideWidth - CameraControlsLayoutDefaults.SideButtonSize) / 2).coerceAtLeast(0.dp)
                } else {
                    null
                },
                shutterLift = classicShutterLift,
                modifier = modifier
            )
        }

        if (isM3Ui) {
            val targetLensType = if (state.currentLensType == LensType.FRONT) LensType.BACK_MAIN else LensType.FRONT
            val canSwitchCamera = !state.videoRecordingState.isRecording &&
                !state.videoRecordingState.isProcessing &&
                !previewTransitionActive && !lensSwitchTransition.isActive &&
                state.availableCameras.any { it.lensType == targetLensType }

            M3CameraLayout(
                state = state,
                viewModel = viewModel,
                galleryViewModel = galleryViewModel,
                latestPhoto = latestPhoto,
                previewAspectRatio = previewAspectRatio,
                isXpan = isXpan,
                activePanel = activePanel,
                onActivePanelChange = { activePanel = it },
                filterPanelTransition = filterPanelTransition,
                filterPanelVisible = filterPanelVisible,
                filterPanelExpanded = filterPanelExpanded,
                capturePlacement = capturePlacement,
                showShootingControls = showShootingControls,
                selectedParameter = selectedParameter,
                showParameterRuler = showParameterRuler,
                onParameterClick = onParameterClick,
                onWhiteBalanceLongClick = onWhiteBalanceLongClick,
                onCloseParameterRuler = { showParameterRuler = false },
                cameraScreenBounds = cameraScreenBounds,
                previewBounds = previewBounds,
                onViewfinderAreaBoundsChanged = { viewfinderAreaBounds = it },
                onZoomBarBoundsChanged = { zoomBarBounds = it },
                onParameterRulerBoundsChanged = { parameterRulerBounds = it },
                onGalleryThumbnailBoundsChanged = { galleryThumbnailBounds = it },
                meteringModeFeedback = meteringModeFeedback,
                onMeteringModeChange = ::updateMeteringMode,
                canSwitchCamera = canSwitchCamera,
                onSwitchCamera = ::switchCameraWithPreviewTransition,
                onZoomChange = { setZoomWithPreviewTransition(it) },
                onZoomStopClick = { animateZoomStopWithPreviewTransition(it) },
                onLensSwitch = { switchToLensWithPreviewTransition(it) },
                onCaptureModeSelected = ::setShootingModeWithPreviewTransition,
                modeSwitchEnabled = !previewTransitionActive && !lensSwitchTransition.isActive,
                onCaptureTap = onCaptureTapAction,
                onGalleryClick = onGalleryClick,
                currentLutId = currentLutId,
                presetLookSelected = presetLookSelected,
                canEditCurrentLut = canEditCurrentLut,
                lutSelectorMode = lutSelectorMode,
                activePresetId = activePresetId,
                categoryOrder = categoryOrder,
                previewRecipeParams = previewRecipeParams,
                onPreviewRecipeParamsOverride = { previewRecipeParamsOverride = it },
                onDiscardTransientLookEdits = ::discardTransientLookEdits,
                onCloseRecipeEditor = ::closeRecipeEditor,
                onPresetSelected = { preset ->
                    discardTransientLookEdits()
                    viewModel.applyPreset(preset)
                },
                onPresetLongClick = { preset ->
                    presetActionSheetTarget = preset
                },
                onCreatePresetClick = {
                    if (selectablePresets.isNotEmpty()) {
                        showSavePresetSheet = true
                    } else {
                        activePanel = ActivePanel.NONE
                        viewModel.prepareCurrentSettingsPresetDraft(defaultPresetName)
                        onPresetEditClick(null)
                    }
                },
                onFilterManagementClick = onFilterManagementClick,
                onFrameManagementClick = onFrameManagementClick,
                onPresetEditClick = onPresetEditClick,
                onPresetManagementClick = onPresetManagementClick,
                onToolboxClick = onToolboxClick,
                onMoreSettingsClick = onSettingsClick,
                topSheetAspectRatios = topSheetAspectRatios,
                onAspectRatioChange = { runPreviewTransition { viewModel.setAspectRatio(it) } },
                onVideoAspectRatioChange = { runPreviewTransition { viewModel.setVideoAspectRatio(it) } },
                videoCodec = videoCodec,
                onVideoCodecChange = { preferencesRepository.updateAsync { this.videoCodec = it } },
                videoAudioInputOptions = videoAudioInputOptions,
                onVideoAudioInputChange = { videoAudioInputId = it },
                onVideoTorchToggle = { videoTorchEnabled = !state.videoConfig.torchEnabled },
                rawDcpId = rawDcpId,
                rawCalibrationDcpId = rawCalibrationDcpId,
                rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
                rawDcpLensOptions = rawDcpLensOptions(state.availableCameras),
                rawHncsFilmCurveMode = rawHncsFilmCurveMode,
                rawRenderingEngine = rawColorEngine,
                rawExposureCompensation = rawExposureCompensation,
                rawToneMappingParameters = rawToneMappingParameters,
                rawSpectralFilmSelection = rawSpectralFilmSelection ?: SpectralFilmSelection(rawSpectralFilmStock ?: "kodak_portra_400"),
                rawSpectralFilmPrint = rawSpectralFilmPrint ?: "kodak_portra_endura",
                rawFotufilmDocument = rawFotufilmDocument,
                ultraHdrEnabled = ultraHdrEnabled,
                onUltraHdrToggle = { preferencesRepository.updateAsync { this.ultraHdrGainMapEnabled = it } },
                onImportRawDcp = importRawDcp,
                onDeleteRawDcp = deleteRawDcp,
                onRawToneMappingParametersChange = { preferencesRepository.updateAsync { this.rawToneMappingParameters = it } },
                showHistogram = showHistogram,
                onHistogramChange = { showHistogram = it },
                onGridStyleChange = { style ->
                    preferencesRepository.updateAsync {
                        if (style != null) gridStyle = style
                        showGrid = style != null
                    }
                },
                showLevelIndicator = showLevelIndicator,
                onLevelIndicatorChange = { showLevelIndicator = it },
                useJpgMax = useJpgMax,
                useMultipleExposure = useMultipleExposure,
                multipleExposureState = multipleExposureState,
                viewfinderContent = viewfinderInnerContent,
                modifier = Modifier.fillMaxSize()
            )
        } else {
        Box(
            Modifier
                .matchParentSize()
                .liquidGlassBackdropSource(panelBackdrop)
                .paint(backgroundPainter, contentScale = ContentScale.Crop)
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            // The viewfinder is always the bottom layer. Its selected aspect ratio is fitted
            // to the full available area before camera controls are overlaid.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cardHeight)
                    .align(Alignment.TopCenter)
                    .offset(y = viewfinderTop)
                    .onGloballyPositioned { coordinates ->
                        viewfinderAreaBounds = coordinates.boundsInRoot()
                    },
                contentAlignment = Alignment.Center
            ) {
                viewfinder()
                MeteringModeFeedback(
                    state = meteringModeFeedback,
                    modifier = if (isXpan) {
                        Modifier.align(Alignment.Center)
                    } else {
                        Modifier.align(Alignment.TopCenter)
                            .padding(top = viewfinderTopOverlayPadding + 52.dp)
                    }
                )
            }

            // Keep dismissal below shooting controls, including the XPAN side bars for settings.
            if (activePanel == ActivePanel.FILTERS || activePanel == ActivePanel.SETTINGS ||
                activePanel == ActivePanel.PRESETS || showClassicControlsSheet
            ) {
                val dismissBounds = if (isXpan && activePanel != ActivePanel.SETTINGS) {
                    viewfinderAreaBounds ?: previewBounds
                } else {
                    previewBounds
                }
                PanelDismissPreviewOverlay(
                    bounds = dismissBounds,
                    parentBounds = cameraScreenBounds,
                    onDismiss = {
                        if (showClassicControlsSheet) showClassicControlsSheet = false
                        if (activePanel != ActivePanel.NONE) activePanel = ActivePanel.NONE
                    }
                )
            }

            topBar()

            CameraBottomControlsLayout(
                viewfinderBottom = viewfinderTop + cardHeight,
                capturePlacement = capturePlacement,
                modifier = Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
                    val bottomPadding = with(density) { CameraControlsLayoutDefaults.BottomPadding.roundToPx() }
                    // The expanded panel ends at the bottom of the controls, above their padding.
                    lutBackdropBottomLeft = coordinates.positionInRoot() +
                        Offset(0f, (coordinates.size.height - bottomPadding).toFloat())
                },
                zoomBar = {
                    // Panel visibility changes the zoom content, not the space used to
                    // position the parameter row beneath it. XPAN has no horizontal bar.
                    Box(
                        modifier = if (isXpan) Modifier else Modifier
                            .fillMaxWidth()
                            .padding(top = if (classicZoomBelowPreview && !isProShootingMode) 8.dp else 0.dp)
                            .height(CameraControlsLayoutDefaults.ZoomBarHeight)
                    ) {
                        zoomBar()
                    }
                },
                parameterRuler = {
                    AnimatedVisibility(
                        visible = isProShootingMode && showParameterRuler,
                        enter = expandVertically(
                            animationSpec = tween(220, easing = FastOutSlowInEasing),
                            expandFrom = Alignment.Bottom
                        ) + fadeIn(tween(160)),
                        exit = shrinkVertically(
                            animationSpec = tween(180, easing = FastOutSlowInEasing),
                            shrinkTowards = Alignment.Bottom
                        ) + fadeOut(tween(120))
                    ) {
                        key(state.currentCameraId) {
                            parameterRuler(
                                Modifier
                                    .then(if (isXpan) Modifier.width(viewfinderContentWidth) else Modifier)
                                    .onGloballyPositioned { coordinates ->
                                        parameterRulerBounds = coordinates.boundsInRoot()
                                    }
                            )
                        }
                    }
                },
                parameterBar = {
                    if (isProShootingMode) {
                        AnimatedVisibility(
                            visible = showShootingControls && !isXpan,
                            enter = fadeIn(tween(120)),
                            exit = ExitTransition.None
                        ) {
                            parameterBar(selectedParameter.takeIf { showParameterRuler }, onParameterClick)
                        }
                    }
                },
                captureControls = {
                    controls(Modifier.fillMaxWidth())
                }
            )

            M3CameraControlsSheet(
                visible = !isProShootingMode && showClassicControlsSheet,
                state = state,
                viewModel = viewModel,
                selectedParameter = classicControlsParameter,
                onSelectParameter = { classicControlsParameter = it },
                onMeteringModeChange = ::updateMeteringMode,
                onDismiss = { showClassicControlsSheet = false },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
        // TopSheet for settings
        CameraTopSheet(
            visible = activePanel == ActivePanel.SETTINGS,
            backdrop = panelBackdrop,
            visibilityState = settingsPanelVisibility,
            captureMode = state.captureMode,
            aspectRatio = state.aspectRatio,
            topSheetAspectRatios = topSheetAspectRatios,
            onAspectRatioChange = { runPreviewTransition { viewModel.setAspectRatio(it) } },
            videoAspectRatio = state.videoConfig.aspectRatio,
            onVideoAspectRatioChange = { runPreviewTransition { viewModel.setVideoAspectRatio(it) } },
            videoLogProfile = state.videoConfig.logProfile,
            availableVideoLogProfiles = state.videoCapabilities.availableLogProfiles,
            onVideoLogProfileChange = { viewModel.setVideoLogProfile(it) },
            videoBitrate = state.videoConfig.bitrate,
            onVideoBitrateChange = { viewModel.setVideoBitrate(it) },
            videoCodec = videoCodec,
            onVideoCodecChange = { preferencesRepository.updateAsync { this.videoCodec = it } },
            videoAudioInputId = state.videoConfig.audioInputId,
            videoAudioInputOptions = videoAudioInputOptions,
            onVideoAudioInputChange = { videoAudioInputId = it },
            useRaw = state.isRawCaptureEnabled,
            isRawSupported = state.isRawSupported || state.ultraHighResolutionEnabled,
            isMonochromeMode = state.isMonochromeMode,
            rawDcpId = rawDcpId,
            rawCalibrationDcpId = rawCalibrationDcpId,
            rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
            rawDcpLensOptions = rawDcpLensOptions(state.availableCameras),
            availableDcps = viewModel.availableDcps,
            rawHncsFilmCurveMode = rawHncsFilmCurveMode,
            rawRenderingEngine = rawColorEngine,
            rawExposureCompensation = rawExposureCompensation,
            rawToneMappingParameters = rawToneMappingParameters,
            rawSpectralFilmSelection = rawSpectralFilmSelection ?: SpectralFilmSelection(rawSpectralFilmStock ?: "kodak_portra_400"),
            rawSpectralFilmPrint = rawSpectralFilmPrint ?: "kodak_portra_endura",
            ultraHdrEnabled = ultraHdrEnabled,
            onUltraHdrToggle = { preferencesRepository.updateAsync { this.ultraHdrGainMapEnabled = it } },
            photoPreviewStabilizationEnabled =
                state.isPhotoPreviewStabilizationEnabled,
            photoPreviewStabilizationAvailable =
                !state.ultraHighResolutionEnabled && viewModel.realtimeStabilizationCoordinator.isCurrentCameraSupported,
            onPhotoPreviewStabilizationChange =
                viewModel::setPhotoPreviewStabilizationEnabled,
            onRawDcpChange = { viewModel.setRawDcpId(it) },
            onRawCalibrationDcpChange = { viewModel.setRawCalibrationDcpId(it) },
            onRawCalibrationDcpIdsByLensChange = { viewModel.setRawCalibrationDcpIdsByLens(it) },
            onRawHncsFilmCurveModeChange = { viewModel.setRawHncsFilmCurveMode(it) },
            onImportRawDcp = importRawDcp,
            onDeleteRawDcp = deleteRawDcp,
            onRawColorEngineChange = { viewModel.setRawColorEngine(it) },
            onRawToneMappingParametersChange = { preferencesRepository.updateAsync { this.rawToneMappingParameters = it } },
            onRawSpectralFilmSelectionChange = { viewModel.setRawSpectralFilmSelection(it) },
            onRawSpectralFilmPrintChange = { viewModel.setRawSpectralFilmPrint(it) },
            rawFotufilmDocument = rawFotufilmDocument,
            onRawFotufilmDocumentChange = { viewModel.setRawFotufilmDocument(it) },
            onFilterManageClick = {
                activePanel = ActivePanel.NONE
                onFilterManagementClick(null)
            },
            onFrameManageClick = {
                activePanel = ActivePanel.NONE
                onFrameManagementClick()
            },
            onPresetManageClick = {
                activePanel = ActivePanel.NONE
                onPresetManagementClick()
            },
            onToolboxClick = {
                activePanel = ActivePanel.NONE
                onToolboxClick()
            },
            showHistogram = showHistogram,
            onHistogramChange = { showHistogram = it },
            showGrid = state.showGrid,
            gridStyle = state.gridStyle,
            onGridStyleChange = { style ->
                preferencesRepository.updateAsync {
                    if (style != null) gridStyle = style
                    showGrid = style != null
                }
            },
            showLevelIndicator = showLevelIndicator,
            onLevelIndicatorChange = { showLevelIndicator = it },
            onMoreSettingsClick = {
                activePanel = ActivePanel.NONE
                onSettingsClick()
            },
            useJpgMax = useJpgMax,
            ultraHighResolutionEnabled = state.ultraHighResolutionEnabled,
            onJpgMaxToggle = {
                viewModel.setUseJpgMax(it)
            },
            useMultipleExposure = useMultipleExposure,
            onMultipleExposureToggle = { viewModel.setUseMultipleExposure(it) },
            contentTopPadding = CameraTopBarBaseTopPadding + topSafePadding
        )

        if (activePanel == ActivePanel.EDIT && canEditCurrentLut) {
            key(currentLutId) {
                LutEditBottomSheet(
                    lutId = currentLutId,
                    initialParams = previewRecipeParams,
                    onParamsPreviewChange = { previewRecipeParamsOverride = it },
                    showEffects = true,
                    backdrop = panelBackdrop,
                    onDismiss = ::closeRecipeEditor,
                )
            }
        }
        }

        captureAnimationSnapshot?.let { snapshot ->
            CaptureAnimationOverlay(
                snapshot = snapshot,
                modifier = Modifier.fillMaxSize(),
                onFinished = {
                    if (captureAnimationSnapshot?.id == snapshot.id) {
                        captureAnimationSnapshot = null
                    }
                }
            )
        }

        ScreenFlashOverlay(
            window = activity?.window,
            isActive = state.isScreenFlashActive,
            requestId = state.screenFlashRequestId,
            onUiApplied = viewModel::notifyScreenFlashUiApplied,
            modifier = Modifier.fillMaxSize(),
        )

        if (showSavePresetSheet) {
            SavePresetSheet(
                presets = selectablePresets,
                activePresetId = activePresetId,
                onDismiss = { showSavePresetSheet = false },
                onCreateNewPreset = {
                    activePanel = ActivePanel.NONE
                    viewModel.prepareCurrentSettingsPresetDraft(defaultPresetName)
                    onPresetEditClick(null)
                },
                onUpdatePreset = { preset ->
                    discardTransientLookEdits()
                    viewModel.updatePresetWithCurrentSettings(preset)
                    Toast.makeText(
                        context,
                        context.getString(R.string.preset_updated_toast, presetDisplayName(context, preset)),
                        Toast.LENGTH_SHORT
                    ).show()
                },
            )
        }

        presetActionSheetTarget?.let { targetPreset ->
            val targetName = presetDisplayName(targetPreset)
            PresetActionSheet(
                preset = targetPreset,
                onDismiss = { presetActionSheetTarget = null },
                onUpdateWithCurrent = { preset ->
                    discardTransientLookEdits()
                    viewModel.updatePresetWithCurrentSettings(preset)
                    Toast.makeText(
                        context,
                        context.getString(R.string.preset_updated_toast, targetName),
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onEditPreset = { presetId ->
                    activePanel = ActivePanel.NONE
                    onPresetEditClick(presetId)
                },
                onManagePresets = {
                    activePanel = ActivePanel.NONE
                    onPresetManagementClick()
                },
            )
        }

    }
}

@Composable
fun MultipleExposureOverlay(
    state: com.hinnka.mycamera.viewmodel.MultipleExposureSessionState,
    onFinish: () -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit,
    onFrameOpacityChange: (Int, Float) -> Unit,
    onNextFrameOpacityChange: (Float) -> Unit,
    onResetOpacities: () -> Unit,
    modifier: Modifier = Modifier
) {
    var opacityPanelExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(state.enabled) {
        if (!state.enabled) {
            opacityPanelExpanded = false
        }
    }

    Box(modifier = modifier.padding(8.dp)) {
        Column(
            modifier = Modifier.align(Alignment.TopEnd),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                modifier = Modifier.wrapContentWidth(),
                color = Color.Transparent,
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .background(
                            brush = Brush.horizontalGradient(
                                listOf(
                                    Color(0xD90D1117),
                                    Color(0xB8141B22)
                                )
                            ),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Layers,
                        contentDescription = null,
                        tint = AccentColor,
                        modifier = Modifier.size(16.dp)
                    )

                    Text(
                        text = "${state.capturedCount}/${state.targetCount}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.copy(
                            shadow = ViewfinderTextShadow
                        )
                    )

                    IconButton(
                        onClick = { opacityPanelExpanded = !opacityPanelExpanded },
                        enabled = !state.isProcessing,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = stringResource(R.string.multiple_exposure_frame_opacity),
                            modifier = Modifier.size(16.dp),
                            tint = if (opacityPanelExpanded || state.hasCustomOpacity) AccentColor else Color.White
                        )
                    }

                    if (state.isSessionActive) {
                        IconButton(
                            onClick = onUndo,
                            enabled = state.capturedCount > 0 && !state.isProcessing,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                AppIcons.AutoMirroredOutlinedUndo,
                                contentDescription = stringResource(R.string.multiple_exposure_undo),
                                modifier = Modifier.size(16.dp),
                                tint = Color.White
                            )
                        }

                        IconButton(
                            onClick = onFinish,
                            enabled = state.canFinish,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = stringResource(R.string.multiple_exposure_finish),
                                modifier = Modifier.size(16.dp),
                                tint = AccentColor
                            )
                        }

                        IconButton(
                            onClick = onCancel,
                            enabled = !state.isProcessing,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.multiple_exposure_cancel),
                                modifier = Modifier.size(16.dp),
                                tint = Color.Red
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = opacityPanelExpanded,
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
            ) {
                Column(
                    modifier = Modifier
                        .width(236.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color(0xE60D1117),
                                    Color(0xCC141B22)
                                )
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                        .pointerInput(Unit) { detectTapGestures {} }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.multiple_exposure_frame_opacity),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                        IconButton(
                            onClick = onResetOpacities,
                            enabled = state.hasCustomOpacity && !state.isProcessing,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.RestartAlt,
                                contentDescription = stringResource(R.string.multiple_exposure_reset_opacity),
                                modifier = Modifier.size(16.dp),
                                tint = if (state.hasCustomOpacity) AccentColor else Color.White.copy(alpha = 0.35f)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        state.frames.forEach { frame ->
                            MultipleExposureOpacitySliderRow(
                                label = stringResource(R.string.multiple_exposure_frame_label, frame.index),
                                opacity = frame.opacity,
                                enabled = !state.isProcessing,
                                accentColor = AccentColor,
                                labelColor = Color.White.copy(alpha = 0.88f),
                                valueColor = Color.White,
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                onOpacityChange = { onFrameOpacityChange(frame.index, it) }
                            )
                        }
                        if (state.capturedCount < state.targetCount) {
                            MultipleExposureOpacitySliderRow(
                                label = stringResource(
                                    R.string.multiple_exposure_next_frame_label,
                                    state.capturedCount + 1
                                ),
                                opacity = state.nextFrameOpacity,
                                enabled = !state.isProcessing,
                                accentColor = AccentColor,
                                labelColor = AccentColor.copy(alpha = 0.95f),
                                valueColor = AccentColor,
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                onOpacityChange = onNextFrameOpacityChange
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MultipleExposureOpacitySliderRow(
    label: String,
    opacity: Float,
    enabled: Boolean,
    accentColor: Color,
    labelColor: Color,
    valueColor: Color,
    inactiveTrackColor: Color,
    onOpacityChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            color = labelColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.width(64.dp)
        )
        Slider(
            value = opacity.coerceIn(
                com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MIN_OPACITY,
                com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MAX_OPACITY
            ),
            onValueChange = onOpacityChange,
            valueRange = com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MIN_OPACITY..com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MAX_OPACITY,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = inactiveTrackColor
            ),
            modifier = Modifier
                .weight(1f)
                .height(26.dp)
        )
        Text(
            text = "${kotlin.math.round(opacity * 100f).toInt()}%",
            color = valueColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.width(34.dp)
        )
    }
}

@Composable
private fun Controls(
    state: CameraState,
    viewModel: CameraViewModel,
    galleryViewModel: GalleryViewModel?,
    latestPhoto: com.hinnka.mycamera.gallery.MediaData?,
    useMultipleExposure: Boolean,
    multipleExposureState: com.hinnka.mycamera.viewmodel.MultipleExposureSessionState,
    onGalleryThumbnailBoundsChanged: (Rect) -> Unit,
    onFilterClick: () -> Unit,
    isFilterPanelOpen: Boolean,
    filterPanelTransition: Transition<Boolean>,
    capturePlacement: CameraCapturePlacement,
    filterSelector: @Composable (Boolean) -> Unit,
    onCaptureModeSelected: (CameraShootingMode) -> Unit,
    modeSwitchEnabled: Boolean,
    onCaptureTap: () -> Unit,
    onGalleryClick: () -> Unit,
    sideControlInset: Dp?,
    shutterLift: Dp = 0.dp,
    modifier: Modifier = Modifier.fillMaxSize()
) {
    val captureButtonStyle by preferenceValue { it.captureButtonStyle }
    val captureButtonColor by preferenceValue { it.captureButtonColor }
    val captureButtonImagePath by preferenceValue { it.captureButtonImagePath }
    val captureProcessingState by viewModel.captureProcessingState.collectAsState()
    val capturedThumbnail by viewModel.capturedThumbnail.collectAsState()
    val mountPanel = filterPanelTransition.targetState
    val showOptions = filterPanelTransition.currentState
    var panelMounted by remember { mutableStateOf(false) }
    var optionsLoaded by remember { mutableStateOf(false) }
    if ((mountPanel && !panelMounted) || (showOptions && !optionsLoaded)) {
        SideEffect {
            if (mountPanel) panelMounted = true
            if (showOptions) optionsLoaded = true
        }
    }
    val focusManager = LocalFocusManager.current
    var modeHasFocus by remember { mutableStateOf(false) }
    var panelHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(mountPanel, showOptions) {
        if (if (mountPanel) modeHasFocus else panelHasFocus) focusManager.clearFocus(force = true)
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        CameraCaptureControlsLayout(
            transition = filterPanelTransition,
            placement = capturePlacement,
            shutterLift = shutterLift,
            modifier = Modifier.fillMaxWidth(),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (sideControlInset == null) Modifier.widthIn(max = 460.dp) else Modifier),
                contentAlignment = Alignment.Center
            ) {
                val isRecording = state.videoRecordingState.isRecording
                val isProcessing = state.videoRecordingState.isProcessing
                val recordingActionSize = 32.dp
                val recordingActionSpacing = 8.dp
                val centerControlsHalfWidth = CameraControlsLayoutDefaults.CaptureButtonSize / 2 +
                    if (isRecording) recordingActionSize + recordingActionSpacing else 0.dp
                val availableFilterWidth = (maxWidth / 2 - centerControlsHalfWidth - 16.dp)
                    .coerceAtLeast(0.dp)
                val filterWidth = minOf(CameraControlsLayoutDefaults.SideButtonSize, availableFilterWidth)
                val filterEndInset = minOf(sideControlInset ?: 40.dp, availableFilterWidth - filterWidth)

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = sideControlInset ?: 32.dp)
                        .onGloballyPositioned { coordinates ->
                            onGalleryThumbnailBoundsChanged(coordinates.boundsInRoot())
                        }
                        .autoRotate()
                ) {
                    GalleryThumbnail(
                        latestPhoto = latestPhoto,
                        viewModel = galleryViewModel,
                        capturedThumbnail = capturedThumbnail,
                        onCapturedThumbnailLoaded = viewModel::acknowledgeCapturedThumbnail,
                        onClick = onGalleryClick
                    )
                    key(capturedThumbnail?.captureId) {
                        GalleryProcessingOverlay(
                            pendingCount = if (capturedThumbnail == null || capturedThumbnail?.bitmap != null ||
                                capturedThumbnail?.finalThumbnailLoaded == true
                            ) {
                                captureProcessingState.pendingCount
                            } else {
                                0
                            },
                            completedCount = captureProcessingState.completedCount,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }

                CaptureButton(
                    captureMode = state.captureMode,
                    isProfessionalMode = state.isRawCaptureEnabled,
                    isCapturing = state.isCapturing,
                    photoCaptureProgress = state.photoCaptureProgress,
                    isBurstCapturing = state.burstCapturing,
                    isVideoRecording = state.videoRecordingState.isRecording,
                    isVideoProcessing = state.videoRecordingState.isProcessing,
                    isPaused = state.videoRecordingState.isPaused,
                    allowLongPress = state.captureMode.isPhoto &&
                        !useMultipleExposure && !state.ultraHighResolutionEnabled,
                    multipleExposureEnabled = useMultipleExposure && state.captureMode.isPhoto,
                    multipleExposureProgress = multipleExposureState.capturedCount.toFloat() /
                            multipleExposureState.targetCount.coerceAtLeast(1).toFloat(),
                    customStyle = captureButtonStyle,
                    customColor = captureButtonColor,
                    customImagePath = captureButtonImagePath,
                    onTap = onCaptureTap,
                    onLongPressStart = { viewModel.startContinuousCapture() },
                    onLongPressEnd = { viewModel.stopContinuousCapture() },
                )

                if (isRecording) {
                    // Both recording actions share the shutter's center and spacing.
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(recordingActionSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                if (state.videoRecordingState.isPaused) {
                                    viewModel.resumeVideoRecording()
                                } else {
                                    viewModel.pauseVideoRecording()
                                }
                            },
                            modifier = Modifier
                                .size(recordingActionSize)
                                .autoRotate()
                        ) {
                            Icon(
                                imageVector = if (state.videoRecordingState.isPaused) Icons.Default.PlayArrow else AppIcons.Pause,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(CameraControlsLayoutDefaults.CaptureButtonSize))

                        IconButton(
                            onClick = { viewModel.captureVideoFrame() },
                            modifier = Modifier
                                .size(recordingActionSize)
                                .autoRotate()
                        ) {
                            Icon(
                                imageVector = AppIcons.CameraAlt,
                                contentDescription = stringResource(R.string.take_photo),
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                PhysicalButton(
                    onClick = onFilterClick,
                    enabled = !isProcessing,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = filterEndInset)
                        .size(width = filterWidth, height = CameraControlsLayoutDefaults.SideButtonSize)
                        .autoRotate()
                        .semantics { selected = isFilterPanelOpen },
                    shape = CircleShape
                ) {
                    Icon(
                        imageVector = AppIcons.ColorFilters,
                        contentDescription = stringResource(R.string.filters_panel),
                        tint = (if (isFilterPanelOpen) AccentColor else Color.White).copy(
                            alpha = if (isProcessing) 0.35f else 1f
                        ),
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth()
                    .onFocusChanged { modeHasFocus = it.hasFocus }.focusGroup(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(CameraControlsLayoutDefaults.ModeSwitcherSpacing))
                val showUltraHighResolution = state.ultraHighResolutionSupported || state.ultraHighResolutionEnabled
                key(showUltraHighResolution) {
                    CaptureModeSwitcher(
                        shootingMode = when {
                            state.captureMode == CaptureMode.VIDEO -> CameraShootingMode.VIDEO
                            state.captureMode == CaptureMode.PORTRAIT && CaptureMode.PORTRAIT.isAvailable ->
                                CameraShootingMode.PORTRAIT
                            state.ultraHighResolutionEnabled -> CameraShootingMode.ULTRA_HIGH_RESOLUTION
                            state.isMonochromeMode -> CameraShootingMode.MONOCHROME
                            state.isProfessionalMode -> CameraShootingMode.PROFESSIONAL
                            else -> CameraShootingMode.PHOTO
                        },
                        professionalModeEnabled = state.isRawSupported,
                        showUltraHighResolution = showUltraHighResolution,
                        ultraHighResolutionModeEnabled = state.ultraHighResolutionSupported &&
                            state.canChangeUltraHighResolutionMode,
                        enabled = modeSwitchEnabled &&
                            !state.videoRecordingState.isRecording &&
                            !state.videoRecordingState.isProcessing &&
                            (!state.ultraHighResolutionEnabled || state.canChangeUltraHighResolutionMode),
                        onModeSelected = onCaptureModeSelected
                    )
                }
            }

            Box(Modifier.fillMaxWidth().onFocusChanged { panelHasFocus = it.hasFocus }.focusGroup()) {
                if (panelMounted || mountPanel) {
                    Column(Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(6.dp))
                        filterSelector(optionsLoaded || showOptions)
                    }
                }
            }
        }
    }
}

/** Keeps render progress independent of the shutter and the optional photo fly-in animation. */
@Composable
private fun GalleryProcessingOverlay(
    pendingCount: Int,
    completedCount: Long,
    modifier: Modifier = Modifier
) {
    val completionAlpha = remember { Animatable(0f) }
    var lastAcknowledgedCompletion by remember { mutableLongStateOf(completedCount) }
    val thumbnailShape = RoundedCornerShape(10.dp)

    LaunchedEffect(pendingCount, completedCount) {
        if (pendingCount > 0) {
            completionAlpha.snapTo(0f)
        } else if (completedCount != lastAcknowledgedCompletion) {
            lastAcknowledgedCompletion = completedCount
            // A neutral highlight acknowledges completion without implying success on failure.
            completionAlpha.snapTo(0f)
            completionAlpha.animateTo(0.75f, tween(durationMillis = 120))
            completionAlpha.animateTo(0f, tween(durationMillis = 700))
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AnimatedVisibility(
            visible = pendingCount > 0,
            enter = fadeIn(tween(durationMillis = 180)),
            exit = fadeOut(tween(durationMillis = 220)),
            modifier = Modifier.matchParentSize()
        ) {
            // Keep the photo visible beneath a soft diagonal reflection. The transition is
            // disposed after fade-out, so an idle thumbnail does not keep requesting frames.
            val transition = rememberInfiniteTransition(label = "thumbnailProcessing")
            val sweep = transition.animateFloat(
                initialValue = -1f,
                targetValue = 2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800, delayMillis = 200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "thumbnailLightSweep"
            )
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(thumbnailShape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), thumbnailShape)
            ) {
                drawRect(Color.Black.copy(alpha = 0.08f))
                val centerX = size.width * sweep.value
                val bandWidth = size.width * 0.65f
                drawRect(
                    brush = Brush.linearGradient(
                        0f to Color.Transparent,
                        0.3f to Color.White.copy(alpha = 0.03f),
                        0.5f to Color.White.copy(alpha = 0.24f),
                        0.7f to Color.White.copy(alpha = 0.03f),
                        1f to Color.Transparent,
                        start = Offset(centerX - bandWidth, 0f),
                        end = Offset(centerX + bandWidth, size.height * 0.7f)
                    )
                )
            }
        }
        if (completionAlpha.value > 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(thumbnailShape)
                    .background(Color.White.copy(alpha = completionAlpha.value * 0.08f))
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = completionAlpha.value),
                        shape = thumbnailShape
                    )
            )
        }
    }
}

/**
 * 拍照按钮
 */
@Composable
fun CaptureButton(
    captureMode: CaptureMode,
    isProfessionalMode: Boolean,
    isCapturing: Boolean,
    photoCaptureProgress: PhotoCaptureProgress?,
    isBurstCapturing: Boolean,
    isVideoRecording: Boolean,
    isVideoProcessing: Boolean,
    isPaused: Boolean,
    allowLongPress: Boolean,
    multipleExposureEnabled: Boolean,
    multipleExposureProgress: Float,
    customStyle: CaptureButtonStyle,
    customColor: Int,
    customImagePath: String?,
    onTap: () -> Unit,
    onLongPressStart: () -> Unit,
    onLongPressEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progressColor = AccentColor
    val showMultipleExposureProgress = captureMode.isPhoto && multipleExposureEnabled
    val showCaptureProgress = captureMode.isPhoto && isCapturing
    val showVideoProcessingProgress = captureMode == CaptureMode.VIDEO && isVideoProcessing
    val showActivityProgress = showCaptureProgress || showVideoProcessingProgress
    val progressRingCount = (if (showMultipleExposureProgress) 1 else 0) +
        (if (showActivityProgress) 1 else 0)
    val infiniteTransition = rememberInfiniteTransition(label = "infinite transition")
    var isPressed by remember { mutableStateOf(false) }
    val customImage = remember(customImagePath) {
        customImagePath
            ?.let(::File)
            ?.takeIf(File::isFile)
    }

    val scale by animateFloatAsState(
        targetValue = if (isPressed || isCapturing || isVideoRecording || isVideoProcessing) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.5f),
        label = "captureScale"
    )

    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Reverse
        ),
        label = "videoPulse"
    )

    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "captureProgressRotation"
    )

    val captureProgress = rememberPhotoCaptureProgress(
        photoCaptureProgress.takeIf { isCapturing && captureMode.isPhoto }
    )

    val currentDisabled by rememberUpdatedState(
        isCapturing ||
            isVideoProcessing ||
            (captureMode == CaptureMode.VIDEO && isVideoRecording)
    )

    PhysicalButton(
        modifier = modifier
            .size(CameraControlsLayoutDefaults.CaptureButtonSize)
            .scale(scale)
            .pointerInput(allowLongPress) {
                var isLongPressStarted = false
                detectTapGestures(
                    onTap = {
                        if (!isCapturing && !isVideoProcessing) {
                            onTap()
                        }
                    },
                    onLongPress = if (allowLongPress) {
                        {
                            if (!currentDisabled) {
                                isLongPressStarted = true
                                onLongPressStart()
                            }
                        }
                    } else null,
                    onPress = {
                        isPressed = true
                        isLongPressStarted = false
                        try {
                            tryAwaitRelease()
                        } finally {
                            isPressed = false
                            if (isLongPressStarted) {
                                onLongPressEnd()
                            }
                        }
                    }
                )
            },
        shape = CircleShape,
        contentAlignment = Alignment.Center
    ) {
        val ringColor = when {
            captureMode == CaptureMode.VIDEO && isVideoProcessing ->
                Color.White.copy(alpha = 0.5f)
            captureMode == CaptureMode.VIDEO && isVideoRecording -> {
                if (isPaused) Color.White.copy(alpha = 0.8f)
                else Color.Red.copy(alpha = pulseAlpha)
            }
            else -> Color.White.copy(alpha = 0.32f)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 1.dp,
                    color = ringColor,
                    shape = CircleShape
                )
        )

        // Center shutter surface
        val centerPadding by animateDpAsState(
            targetValue = when {
                captureMode == CaptureMode.VIDEO && isVideoRecording -> 19.dp
                progressRingCount > 0 -> CaptureProgressRingDefaults.contentPadding(progressRingCount)
                else -> 2.dp
            },
            animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessLow),
            label = "centerPadding"
        )
        val centerCorner by animateDpAsState(
            targetValue = if (captureMode == CaptureMode.VIDEO && isVideoRecording) 8.dp else 36.dp,
            label = "centerCorner"
        )
        val defaultCenterBackground = when {
            captureMode == CaptureMode.VIDEO -> {
                Modifier.background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFFF6668),
                            Color(0xFFE4383C)
                        )
                    )
                )
            }
            isProfessionalMode -> Modifier.background(AccentColor)
            else -> {
                Modifier.background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White,
                            Color(0xFFD7D7D7)
                        )
                    )
                )
            }
        }
        val useCustomAppearance = captureMode != CaptureMode.VIDEO
        val centerBackgroundModifier = when {
            useCustomAppearance && customStyle == CaptureButtonStyle.COLOR ->
                Modifier.background(Color(customColor))
            else -> defaultCenterBackground
        }

        Box(
            modifier = Modifier
                .padding(centerPadding)
                .fillMaxSize()
                .clip(RoundedCornerShape(centerCorner))
                .then(centerBackgroundModifier)
        ) {
            if (
                useCustomAppearance &&
                customStyle == CaptureButtonStyle.IMAGE &&
                customImage != null
            ) {
                AsyncImage(
                    model = customImage,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .autoRotate(matchParentSize = true)
                )
            }
        }
        if (showMultipleExposureProgress) {
            CaptureProgressRing(
                color = progressColor,
                startAngle = -90f,
                sweepAngle = 360f * multipleExposureProgress.coerceIn(0f, 1f)
            )
        }
        if (showActivityProgress) {
            // The estimated capture duration can elapse before the capture actually finishes.
            val isWaitingForCapture = showCaptureProgress && !isBurstCapturing &&
                captureProgress.value >= 0.95f
            val isIndeterminate = isBurstCapturing || showVideoProcessingProgress ||
                isWaitingForCapture
            CaptureProgressRing(
                color = progressColor,
                startAngle = if (isIndeterminate) rotation - 90f else -90f,
                sweepAngle = when {
                    isWaitingForCapture -> 360f * 0.95f
                    isIndeterminate -> 90f
                    else -> 360f * captureProgress.value
                },
                inset = CaptureProgressRingDefaults.OuterInset +
                    if (showMultipleExposureProgress) CaptureProgressRingDefaults.RingSpacing else 0.dp,
                modifier = if (isIndeterminate) Modifier.progressSemantics()
                    else Modifier.progressSemantics(captureProgress.value)
            )
        }
    }
}

@Composable
internal fun rememberPhotoCaptureProgress(progress: PhotoCaptureProgress?): State<Float> {
    val fraction = remember(progress) {
        mutableFloatStateOf(progress?.fractionAt(SystemClock.elapsedRealtimeNanos()) ?: 0f)
    }
    LaunchedEffect(progress) {
        if (progress == null) return@LaunchedEffect
        while (isActive && fraction.floatValue < 1f) {
            withFrameNanos {
                fraction.floatValue = progress.fractionAt(SystemClock.elapsedRealtimeNanos())
            }
        }
    }
    return fraction
}

/**
 * Full-width scrolling mode switcher: the selected mode, drawn as a pill
 * in the accent color, is always scrolled to the horizontal centre. Tap a mode or drag the row;
 * a drag settles on the nearest selectable mode.
 */
@Composable
private fun CaptureModeSwitcher(
    shootingMode: CameraShootingMode,
    professionalModeEnabled: Boolean,
    showUltraHighResolution: Boolean,
    ultraHighResolutionModeEnabled: Boolean,
    enabled: Boolean,
    onModeSelected: (CameraShootingMode) -> Unit
) {
    val modes = remember(showUltraHighResolution) {
        CameraShootingMode.entries.filter { mode ->
            when (mode) {
                CameraShootingMode.PORTRAIT -> CaptureMode.PORTRAIT.isAvailable
                CameraShootingMode.ULTRA_HIGH_RESOLUTION -> showUltraHighResolution
                else -> true
            }
        }
    }
    val selectedIndex = modes.indexOf(shootingMode)
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnModeSelected by rememberUpdatedState(onModeSelected)
    val scope = rememberCoroutineScope()
    // Item centres in row coordinates, filled in by onPlaced.
    val itemCenters = remember { mutableStateListOf(*Array(modes.size) { Float.NaN }) }
    // Horizontal offset of the row inside the switcher, in px.
    val rowOffset = remember { Animatable(0f) }
    var positioned by remember { mutableStateOf(false) }

    fun isSelectable(mode: CameraShootingMode): Boolean = enabled && when (mode) {
        CameraShootingMode.PROFESSIONAL,
        CameraShootingMode.MONOCHROME -> professionalModeEnabled
        CameraShootingMode.ULTRA_HIGH_RESOLUTION -> ultraHighResolutionModeEnabled
        else -> true
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(CameraControlsLayoutDefaults.ModeSwitcherHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        val centerPx by rememberUpdatedState(constraints.maxWidth / 2f)
        fun offsetFor(index: Int): Float = centerPx - itemCenters[index]
        val measured = itemCenters.none { it.isNaN() }
        val selectedOffset = if (measured) offsetFor(selectedIndex) else null

        LaunchedEffect(selectedIndex, selectedOffset) {
            if (selectedOffset == null) return@LaunchedEffect
            if (positioned) {
                rowOffset.animateTo(selectedOffset, tween(durationMillis = 220))
            } else {
                rowOffset.snapTo(selectedOffset)
                positioned = true
            }
        }

        fun settleDrag() {
            if (!measured) return
            val targetIndex = modes.indices.filter { isSelectable(modes[it]) }
                .minByOrNull { abs(offsetFor(it) - rowOffset.value) }
            scope.launch {
                if (targetIndex == null || targetIndex == currentSelectedIndex) {
                    rowOffset.animateTo(offsetFor(currentSelectedIndex), tween(durationMillis = 220))
                    return@launch
                }
                currentOnModeSelected(modes[targetIndex])
                rowOffset.animateTo(offsetFor(targetIndex), tween(durationMillis = 220))
                // The selection can be refused (recording, unsupported RAW); fall back to the
                // mode actually in effect once the switch had time to apply.
                delay(ModeSwitcherSettleTimeoutMillis)
                if (currentSelectedIndex != targetIndex) {
                    rowOffset.animateTo(offsetFor(currentSelectedIndex), tween(durationMillis = 220))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(enabled, professionalModeEnabled, ultraHighResolutionModeEnabled, measured) {
                    if (!enabled || !measured) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = { settleDrag() },
                        onDragCancel = { settleDrag() },
                    ) { change, dragAmount ->
                        change.consume()
                        val minOffset = centerPx - itemCenters.max()
                        val maxOffset = centerPx - itemCenters.min()
                        scope.launch {
                            rowOffset.snapTo((rowOffset.value + dragAmount).coerceIn(minOffset, maxOffset))
                        }
                    }
                }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to Color.Transparent,
                            0.1f to Color.Black,
                            0.9f to Color.Black,
                            1f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
                // Item centers and drag deltas both use physical x coordinates.
                .wrapContentWidth(align = AbsoluteAlignment.Left, unbounded = true)
                .absoluteOffset { IntOffset(rowOffset.value.roundToInt(), 0) }
                .graphicsLayer { alpha = if (positioned) 1f else 0f },
            horizontalArrangement = Arrangement.spacedBy(ModeSwitcherItemSpacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            modes.forEachIndexed { index, mode ->
                ModeSwitcherItem(
                    label = stringResource(mode.labelRes),
                    selected = mode == shootingMode,
                    enabled = isSelectable(mode),
                    onClick = { currentOnModeSelected(mode) },
                    modifier = Modifier.onPlaced { coordinates ->
                        itemCenters[index] =
                            coordinates.positionInParent().x + coordinates.size.width / 2f
                    }
                )
            }
        }
    }
}

private val ModeSwitcherItemSpacing = 8.dp
private const val ModeSwitcherSettleTimeoutMillis = 1500L

internal val CameraShootingMode.labelRes: Int
    get() = when (this) {
        CameraShootingMode.PROFESSIONAL -> R.string.capture_mode_professional
        CameraShootingMode.PHOTO -> R.string.capture_mode_photo
        CameraShootingMode.MONOCHROME -> R.string.capture_mode_monochrome
        CameraShootingMode.PORTRAIT -> R.string.capture_mode_portrait
        CameraShootingMode.ULTRA_HIGH_RESOLUTION -> R.string.capture_mode_ultra_high_resolution
        CameraShootingMode.VIDEO -> R.string.capture_mode_video
    }

@Composable
private fun ModeSwitcherItem(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The selected mode carries the capsule that used to frame the whole switcher.
    val capsuleBackground by animateColorAsState(
        targetValue = if (selected) Color.Black.copy(alpha = 0.28f) else Color.Transparent,
        animationSpec = tween(durationMillis = 220),
        label = "modeSwitcherCapsule"
    )
    val capsuleBorder by animateColorAsState(
        targetValue = if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent,
        animationSpec = tween(durationMillis = 220),
        label = "modeSwitcherCapsuleBorder"
    )
    val textColor by animateColorAsState(
        targetValue = when {
            selected -> AccentColor
            enabled -> Color.White.copy(alpha = 0.82f)
            else -> Color.White.copy(alpha = 0.3f)
        },
        animationSpec = tween(durationMillis = 220),
        label = "modeSwitcherText"
    )
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(18.dp))
            .background(capsuleBackground)
            .border(width = 0.5.dp, color = capsuleBorder, shape = RoundedCornerShape(18.dp))
            .semantics { this.selected = selected }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

internal fun cycleVideoResolution(state: CameraState): VideoResolutionPreset? {
    return nextOption(state.videoConfig.resolution, state.videoCapabilities.availableResolutions)
}

internal fun cycleVideoFps(state: CameraState): VideoFpsPreset? {
    return nextOption(state.videoConfig.fps, state.videoCapabilities.availableFps)
}

private fun cycleVideoAspectRatio(state: CameraState): VideoAspectRatio? {
    return nextOption(state.videoConfig.aspectRatio, state.videoCapabilities.availableAspectRatios)
}

private fun cycleVideoLogProfile(state: CameraState): VideoLogProfile? {
    return nextOption(state.videoConfig.logProfile, state.videoCapabilities.availableLogProfiles)
}

private fun <T> nextOption(current: T, options: List<T>): T? {
    if (options.isEmpty()) return null
    val currentIndex = options.indexOf(current)
    return if (currentIndex == -1) {
        options.firstOrNull()
    } else {
        options[(currentIndex + 1) % options.size]
    }
}

fun Modifier.autoRotate(
    dx: Dp = 0.dp,
    dy: Dp = 0.dp,
    matchParentSize: Boolean = false
): Modifier = composed {
    val rotationDegrees = OrientationObserver.uiRotationDegrees
    val targetDegrees = if (rotationDegrees != 0f) rotationDegrees - 180 else 0f

    val animatedDegrees by animateFloatAsState(
        targetValue = targetDegrees,
        animationSpec = tween(durationMillis = 300),
        label = "rotationAnimation"
    )

    layout { measurable, constraints ->
        val rad = Math.toRadians(animatedDegrees.toDouble())
        val cos = abs(cos(rad))
        val sin = abs(sin(rad))

        // 核心优化：匹配父布局大小时，如果旋转接近 90 度，交换约束，
        // 从而让子组件（如 AsyncImage）按旋转后的方向进行测量，实现“铺满”效果。
        val modifiedConstraints = if (matchParentSize && sin > 0.5f) {
            Constraints(
                minWidth = constraints.minHeight,
                maxWidth = constraints.maxHeight,
                minHeight = constraints.minWidth,
                maxHeight = constraints.maxWidth
            )
        } else {
            constraints
        }

        val placeable = measurable.measure(modifiedConstraints)
        val width = placeable.width
        val height = placeable.height

        if (matchParentSize) {
            val visualWidth = width * cos + height * sin
            val visualHeight = width * sin + height * cos

            val containerWidth = constraints.maxWidth.toFloat()
            val containerHeight = constraints.maxHeight.toFloat()

            // 计算缩放：确保即使在动画中，内容也能刚好填满或不超出边界
            val scale = min(
                if (visualWidth > 0) containerWidth / visualWidth else 1.0,
                if (visualHeight > 0) containerHeight / visualHeight else 1.0
            ).toFloat().coerceAtMost(1.0f)

            layout(constraints.maxWidth, constraints.maxHeight) {
                placeable.placeRelativeWithLayer(
                    (constraints.maxWidth - width) / 2,
                    (constraints.maxHeight - height) / 2
                ) {
                    rotationZ = animatedDegrees
                    scaleX = scale
                    scaleY = scale
                }
            }
        } else {
            val newWidth = (placeable.width * cos + placeable.height * sin).toInt()
            val newHeight = (placeable.width * sin + placeable.height * cos).toInt()

            val nDx = dx.toPx() * sin
            val nDy = dy.toPx() * sin

            layout(newWidth, newHeight) {
                placeable.placeRelativeWithLayer(
                    x = (newWidth - placeable.width) / 2 + nDx.toInt(),
                    y = (newHeight - placeable.height) / 2 + nDy.toInt()
                ) {
                    rotationZ = animatedDegrees
                }
            }
        }
    }
}

@Composable
private fun CornerOverlay(
    modifier: Modifier = Modifier,
    radius: Dp,
    color: Color = Color.Black
) {
    Canvas(modifier = modifier) {
        val frame = Path().apply {
            addRect(Rect(0f, 0f, size.width, size.height))
        }
        val roundedContent = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = CornerRadius(radius.toPx(), radius.toPx())
                )
            )
        }
        frame.op(frame, roundedContent, PathOperation.Difference)
        drawPath(frame, color)
    }
}

private fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
