package com.hinnka.mycamera.ui.camera.m3

import android.graphics.Bitmap
import android.hardware.camera2.CameraMetadata
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.GridStyle
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.lut.PresetThumbnailInput
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.ui.camera.ActivePanel
import com.hinnka.mycamera.ui.camera.CameraBottomControlsLayout
import com.hinnka.mycamera.ui.camera.CameraCapturePlacement
import com.hinnka.mycamera.ui.camera.CameraControlsLayoutDefaults
import com.hinnka.mycamera.ui.camera.CameraParameter
import com.hinnka.mycamera.ui.camera.CameraShootingMode
import com.hinnka.mycamera.ui.camera.LutEditBottomSheet
import com.hinnka.mycamera.ui.camera.MeteringModeFeedback
import com.hinnka.mycamera.ui.camera.MeteringModeFeedbackState
import com.hinnka.mycamera.ui.camera.PanelDismissPreviewOverlay
import com.hinnka.mycamera.ui.camera.M3MonochromeLookPanel
import com.hinnka.mycamera.ui.camera.MultipleExposureOpacitySliderRow
import com.hinnka.mycamera.ui.camera.VideoLogLutModeSelector
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.camera.computeFixedShutterLiftForScreen
import com.hinnka.mycamera.ui.camera.cycleVideoFps
import com.hinnka.mycamera.ui.camera.cycleVideoResolution
import com.hinnka.mycamera.ui.camera.defaultResetValue
import com.hinnka.mycamera.ui.components.RawDcpLensOption
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.tabularNumerals
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VideoAspectRatio
import com.hinnka.mycamera.video.VideoAudioInputOption
import com.hinnka.mycamera.video.VideoBitratePreset
import com.hinnka.mycamera.video.VideoCodec
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.viewmodel.CameraViewModel
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import com.hinnka.mycamera.viewmodel.MultipleExposureSessionState
import kotlin.math.roundToInt

private val M3TopBarHeight = 52.dp
private val M3TopBarViewfinderGap = 8.dp
private val M3ViewfinderDockGap = 12.dp
private val M3TallViewfinderModeGap = 8.dp
private val M3UltraTallTopMargin = 12.dp
private val M3XpanSideReservedWidth = 58.dp

/**
 * Complete Material 3 Camera Layout.
 * Uses pure M3 tonal surface hierarchy (`surface` canvas, rounded framed viewfinder,
 * safe-area-aware top toolbar, unified-height zoom bar, sleek telemetry parameter strip,
 * balanced capture dock, M3 look panel, and top quick settings sheet).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun M3CameraLayout(
    state: CameraState,
    viewModel: CameraViewModel,
    galleryViewModel: GalleryViewModel?,
    latestPhoto: MediaData?,
    previewAspectRatio: Float,
    isXpan: Boolean,
    activePanel: ActivePanel,
    onActivePanelChange: (ActivePanel) -> Unit,
    filterPanelTransition: Transition<Boolean>,
    filterPanelVisible: Boolean,
    filterPanelExpanded: Boolean,
    capturePlacement: CameraCapturePlacement,
    showShootingControls: Boolean,
    selectedParameter: CameraParameter,
    showParameterRuler: Boolean,
    onParameterClick: (CameraParameter) -> Unit,
    onWhiteBalanceLongClick: () -> Unit,
    onCloseParameterRuler: () -> Unit,
    cameraScreenBounds: Rect?,
    previewBounds: Rect?,
    onViewfinderAreaBoundsChanged: (Rect) -> Unit,
    onZoomBarBoundsChanged: (Rect?) -> Unit,
    onParameterRulerBoundsChanged: (Rect?) -> Unit,
    onGalleryThumbnailBoundsChanged: (Rect) -> Unit,
    meteringModeFeedback: MeteringModeFeedbackState,
    onMeteringModeChange: (MeteringMode) -> Unit,
    canSwitchCamera: Boolean,
    onSwitchCamera: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onZoomStopClick: (Float) -> Unit,
    onLensSwitch: (String) -> Unit,
    onCaptureModeSelected: (CameraShootingMode) -> Unit,
    modeSwitchEnabled: Boolean,
    onCaptureTap: () -> Unit,
    onGalleryClick: () -> Unit,
    currentLutId: String?,
    presetLookSelected: Boolean,
    canEditCurrentLut: Boolean,
    lutSelectorMode: LutSelectorMode,
    activePresetId: String?,
    activePresetModified: Boolean,
    categoryOrder: List<String>,
    previewRecipeParams: ColorRecipeParams,
    onPreviewRecipeParamsOverride: (ColorRecipeParams?) -> Unit,
    onDiscardTransientLookEdits: () -> Unit,
    onCloseRecipeEditor: () -> Unit,
    onPresetSelected: (CameraPreset?) -> Unit,
    onFilterManagementClick: (String?) -> Unit,
    onFrameManagementClick: () -> Unit,
    onPresetEditClick: (String?) -> Unit,
    onPresetManagementClick: () -> Unit,
    onToolboxClick: () -> Unit,
    onMoreSettingsClick: () -> Unit,
    // Quick settings props
    topSheetAspectRatios: List<AspectRatio>,
    onAspectRatioChange: (AspectRatio) -> Unit,
    onVideoAspectRatioChange: (VideoAspectRatio) -> Unit,
    videoCodec: VideoCodec,
    onVideoCodecChange: (VideoCodec) -> Unit,
    videoAudioInputOptions: List<VideoAudioInputOption>,
    onVideoAudioInputChange: (String) -> Unit,
    onVideoTorchToggle: () -> Unit,
    rawDcpId: String?,
    rawCalibrationDcpId: String? = null,
    rawCalibrationDcpIdsByLens: Map<String, String?> = emptyMap(),
    rawDcpLensOptions: List<RawDcpLensOption>,
    rawHncsFilmCurveMode: HncsFilmCurveMode,
    rawRenderingEngine: RawRenderingEngine,
    rawExposureCompensation: Float,
    rawToneMappingParameters: RawToneMappingParameters,
    rawSpectralFilmSelection: SpectralFilmSelection?,
    rawSpectralFilmPrint: String?,
    rawFotufilmDocument: FotufilmDocument?,
    ultraHdrEnabled: Boolean,
    onUltraHdrToggle: (Boolean) -> Unit,
    onImportRawDcp: ((DcpRole) -> Unit)?,
    onDeleteRawDcp: ((DcpInfo) -> Unit)?,
    onRawToneMappingParametersChange: (RawToneMappingParameters) -> Unit,
    showHistogram: Boolean,
    onHistogramChange: (Boolean) -> Unit,
    onGridStyleChange: (GridStyle?) -> Unit,
    showLevelIndicator: Boolean,
    onLevelIndicatorChange: (Boolean) -> Unit,
    useJpgMax: Boolean,
    useMultipleExposure: Boolean,
    multipleExposureState: MultipleExposureSessionState,
    viewfinderContent: @Composable BoxScope.(viewfinderTopOverlayPadding: Dp) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val isVideoMode = state.captureMode == CaptureMode.VIDEO
    val isProShootingMode = state.captureMode != CaptureMode.VIDEO &&
        !(state.captureMode == CaptureMode.PORTRAIT && CaptureMode.PORTRAIT.isAvailable) &&
        !state.ultraHighResolutionEnabled &&
        !state.monochromeModeEnabled &&
        state.isProfessionalMode
    val density = LocalDensity.current

    var showControlsSheet by remember(
        state.captureMode,
        state.useRaw,
        state.ultraHighResolutionEnabled,
        state.monochromeModeEnabled,
    ) { mutableStateOf(false) }
    var controlsSheetParameter by remember { mutableStateOf(CameraParameter.EXPOSURE_COMPENSATION) }

    LaunchedEffect(isProShootingMode, activePanel, state.countdownValue) {
        if (isProShootingMode || activePanel != ActivePanel.NONE || state.countdownValue > 0) {
            showControlsSheet = false
        }
    }

    BackHandler(enabled = showControlsSheet) {
        showControlsSheet = false
    }

    val onToggleControlsSheet: () -> Unit = {
        if (showControlsSheet) {
            showControlsSheet = false
        } else {
            controlsSheetParameter = CameraParameter.EXPOSURE_COMPENSATION
            onCloseParameterRuler()
            if (activePanel != ActivePanel.NONE) {
                onActivePanelChange(ActivePanel.NONE)
            }
            showControlsSheet = true
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colorScheme.surface)
            .navigationBarsPadding()
    ) {
        // Use statusBarsIgnoringVisibility + displayCutout so top controls always clear notch/cutout
        // even when system bars are hidden in fullscreen camera mode.
        val topSafeInset = with(density) {
            maxOf(
                WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp(),
                WindowInsets.displayCutout.getTop(this).toDp(),
                12.dp
            )
        }
        val width = maxWidth
        val height = maxHeight
        val topBarBottom = topSafeInset + M3TopBarHeight
        val horizontalMargin = if (isXpan) M3XpanSideReservedWidth else 8.dp
        val maxCardWidth = (width - horizontalMargin * 2).coerceAtLeast(1.dp)
        val preferredTop = topBarBottom + M3TopBarViewfinderGap
        // Precompute a fixed shutter lift solely from screen geometry so the shutter never shifts
        // when switching shooting modes or aspect ratios.
        val fixedShutterLift = computeFixedShutterLiftForScreen(
            screenWidth = width,
            screenHeight = height,
            referenceViewfinderTop = preferredTop,
            referenceHorizontalMargin = 8.dp,
            collapsedDockHeight = M3CaptureDockCollapsedHeight,
            referenceBelowBarHeight = M3ParameterBarHeight + 12.dp,
            baseModeGap = M3ModeSwitcherTopSpacing
        )
        val effectiveDockCollapsedHeight = M3CaptureDockCollapsedHeight + fixedShutterLift
        val bottomDockReserve = effectiveDockCollapsedHeight + M3ViewfinderDockGap
        val availableAboveDock = (height - preferredTop - bottomDockReserve).coerceAtLeast(1.dp)
        val tallViewfinderBottom = (height - M3ModeAreaHeight - M3TallViewfinderModeGap).coerceAtLeast(1.dp)
        // Ultra-tall ratios (e.g. 21:9) extend up to a clean top margin without shrinking for top safe area.
        val maxTallHeight = (tallViewfinderBottom - M3UltraTallTopMargin).coerceAtLeast(1.dp)
        val fullWidthPreviewHeight = maxCardWidth / previewAspectRatio

        val isTallOverlayLayout = !isXpan && fullWidthPreviewHeight > availableAboveDock
        val maxCardHeight = when {
            isXpan -> (height - preferredTop - CameraControlsLayoutDefaults.XpanViewfinderClearance)
                .coerceAtLeast(1.dp)
            isTallOverlayLayout -> maxTallHeight
            else -> availableAboveDock
        }
        val viewfinderWidth = minOf(maxCardWidth, maxCardHeight * previewAspectRatio)
        val viewfinderHeight = viewfinderWidth / previewAspectRatio
        val xpanSideWidth = ((width - viewfinderWidth) / 2).coerceAtLeast(0.dp)
        val viewfinderSideInset = ((width - viewfinderWidth) / 2).coerceAtLeast(horizontalMargin)

        val viewfinderTop = when {
            isXpan -> preferredTop
            !isTallOverlayLayout -> preferredTop
            // Tall preview (e.g. 16:9): stays below top bar when it fits, bottom anchored cleanly above mode switcher.
            // Ultra-tall preview (e.g. 21:9): extends upward without avoiding top safe area, keeping a clean 12dp top margin.
            else -> (tallViewfinderBottom - viewfinderHeight).coerceAtLeast(M3UltraTallTopMargin)
        }
        val viewfinderBottom = viewfinderTop + viewfinderHeight
        val viewfinderTopOverlayPadding = (topBarBottom - viewfinderTop).coerceAtLeast(0.dp)
        val viewfinderShape = RoundedCornerShape(
            if (isXpan) M3CameraShapeTokens.XpanViewfinderCornerRadius
            else M3CameraShapeTokens.ViewfinderCornerRadius
        )
        // Determine whether parameter/zoom bars float inside the preview or sit on the M3 canvas below
        val spaceBelowPreview = (height - effectiveDockCollapsedHeight - CameraControlsLayoutDefaults.CaptureClearance - viewfinderBottom)
        val estimatedParameterBarHeight = if (isProShootingMode) M3ParameterBarHeight + 12.dp else 0.dp
        val estimatedZoomBarBelowHeight = M3ZoomBarHeight + if (isProShootingMode) 6.dp else 12.dp
        val parametersFloatOverPreview = isProShootingMode && !isXpan && (isTallOverlayLayout || spaceBelowPreview < estimatedParameterBarHeight)
        val zoomFloatsOverPreview = !isXpan && (isTallOverlayLayout || spaceBelowPreview < (estimatedParameterBarHeight + estimatedZoomBarBelowHeight + CameraControlsLayoutDefaults.BarSpacing))
        val floatingControlInset = (viewfinderSideInset + 8.dp).coerceAtLeast(16.dp)

        // Layer 1: Borderless Framed Material 3 Viewfinder Surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(viewfinderHeight)
                .align(Alignment.TopCenter)
                .offset(y = viewfinderTop)
                .onGloballyPositioned { coordinates ->
                    onViewfinderAreaBoundsChanged(coordinates.boundsInRoot())
                },
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .width(viewfinderWidth)
                    .height(viewfinderHeight),
                shape = viewfinderShape,
                color = Color.Black
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(viewfinderShape)
                ) {
                    viewfinderContent(viewfinderTopOverlayPadding)
                    if (viewfinderTopOverlayPadding > 0.dp) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(viewfinderTopOverlayPadding + 20.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Black.copy(alpha = 0.36f),
                                            Color.Transparent
                                        )
                                    )
                                )
                        )
                    }
                }
            }

            if (isXpan) {
                val sideControlsBottom = minOf(
                    viewfinderTop + viewfinderHeight,
                    height - CameraControlsLayoutDefaults.CaptureAreaHeight -
                        CameraControlsLayoutDefaults.CaptureClearance
                )
                val sideControlsHeight = (sideControlsBottom - viewfinderTop).coerceIn(0.dp, viewfinderHeight)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(viewfinderHeight)
                        .padding(bottom = viewfinderHeight - sideControlsHeight),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(xpanSideWidth),
                        contentAlignment = Alignment.Center
                    ) {
                        M3ZoomControlBarVertical(
                            viewModel = viewModel,
                            zoomRatio = viewModel.zoomRatioByMain,
                            availableCameras = state.availableCameras,
                            currentCameraId = state.getCurrentCameraInfo()?.cameraId ?: "0",
                            onZoomChange = onZoomChange,
                            onZoomStopClick = onZoomStopClick,
                            onLensSwitch = onLensSwitch,
                            onMeteringModeChange = onMeteringModeChange
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(xpanSideWidth),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isProShootingMode) {
                            M3ParameterBarVertical(
                                state = state,
                                selectedParameter = selectedParameter.takeIf { showParameterRuler },
                                onParameterClick = onParameterClick,
                                onWhiteBalanceLongClick = onWhiteBalanceLongClick
                            )
                        } else {
                            M3ControlsTriggerButton(
                                isExpanded = showControlsSheet,
                                hasManualAdjustments = state.hasNonProManualAdjustments(),
                                floatingOverPreview = false,
                                onClick = onToggleControlsSheet,
                                size = 40.dp
                            )
                        }
                    }
                }
            }

            MeteringModeFeedback(
                state = meteringModeFeedback,
                modifier = if (isXpan) {
                    Modifier.align(Alignment.Center)
                } else {
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = viewfinderTopOverlayPadding + 16.dp)
                }
            )
        }

        // Layer 2: Tap-to-dismiss preview scrim when Look panel or Controls sheet is open
        if (activePanel == ActivePanel.FILTERS || activePanel == ActivePanel.PRESETS || showControlsSheet) {
            PanelDismissPreviewOverlay(
                bounds = previewBounds,
                parentBounds = cameraScreenBounds,
                onDismiss = {
                    if (showControlsSheet) showControlsSheet = false
                    if (activePanel == ActivePanel.FILTERS || activePanel == ActivePanel.PRESETS) {
                        onActivePanelChange(ActivePanel.NONE)
                    }
                }
            )
        }

        // Layer 3: Top Floating M3 Toolbar
        M3CameraTopBar(
            captureMode = state.captureMode,
            isRecording = state.videoRecordingState.isRecording,
            recordingElapsedMs = state.videoRecordingState.elapsedMs,
            flashMode = state.flashMode,
            onFlashToggle = { viewModel.toggleFlash() },
            timerSeconds = state.timerSeconds,
            onTimerToggle = { viewModel.toggleTimer() },
            cameraSwitchEnabled = canSwitchCamera,
            onSwitchCameraClick = onSwitchCamera,
            useLivePhoto = state.isLivePhotoEnabled,
            livePhotoToggleEnabled = !state.ultraHighResolutionEnabled,
            onLivePhotoToggle = { viewModel.setUseLivePhoto(!state.useLivePhoto) },
            isSettingsOpen = activePanel == ActivePanel.SETTINGS,
            videoConfig = state.videoConfig,
            videoCapabilities = state.videoCapabilities,
            onVideoTorchToggle = onVideoTorchToggle,
            onVideoStabilizationModeChange = viewModel::setVideoStabilizationMode,
            onVideoResolutionClick = { cycleVideoResolution(state)?.let(viewModel::setVideoResolution) },
            onVideoFpsClick = { cycleVideoFps(state)?.let(viewModel::setVideoFps) },
            onSettingsClick = {
                onActivePanelChange(
                    if (activePanel == ActivePanel.SETTINGS) ActivePanel.NONE else ActivePanel.SETTINGS
                )
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topSafeInset)
        )

        // Layer 4: Coordinated Bottom M3 Control Deck
        val filterSelector: @Composable (Boolean) -> Unit = { showOptions ->
            val allPresets by viewModel.allPresets.collectAsState()
            val selectablePresets = remember(allPresets, state.isProfessionalMode) {
                allPresets.filter { it.isAvailableInMode(state.isProfessionalMode) }
            }
            val defaultPresetName = stringResource(R.string.preset_new_preset_default)
            val isVideoLog = isVideoMode && state.videoConfig.logProfile.isEnabled
            var displayedThumbnails by remember(state.currentCameraId, state.captureMode, state.isRawCaptureEnabled) {
                mutableStateOf<Pair<Bitmap?, PresetThumbnailInput?>>(null to null)
            }
            val thumbnails = if (filterPanelExpanded) {
                viewModel.previewThumbnail to viewModel.presetThumbnailInput
            } else displayedThumbnails
            if (filterPanelExpanded) SideEffect { displayedThumbnails = thumbnails }

            if (state.isMonochromeMode) {
                M3MonochromeLookPanel(
                    selectedFilter = state.monochromeOpticalFilter,
                    selectedToneStyle = state.monochromeToneStyle,
                    clarity = state.monochromeClarity,
                    grain = state.monochromeGrain,
                    onFilterSelected = viewModel::setMonochromeOpticalFilter,
                    onToneStyleSelected = viewModel::setMonochromeToneStyle,
                    onClarityChange = viewModel::setMonochromeClarity,
                    onGrainChange = viewModel::setMonochromeGrain,
                    enabled = !state.isCapturing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) { detectTapGestures { } },
                )
            } else {
            M3LookPanel(
                availableLuts = viewModel.selectableLutList,
                currentLutId = currentLutId,
                thumbnail = thumbnails.first,
                presetThumbnailInput = thumbnails.second,
                onLutSelected = {
                    onDiscardTransientLookEdits()
                    viewModel.setLut(it)
                },
                allPresets = selectablePresets,
                presetModeEnabled = !isVideoLog,
                activePresetId = activePresetId,
                activePresetModified = activePresetModified,
                presetLookActive = presetLookSelected,
                selectedMode = if (isVideoLog) LutSelectorMode.Style else lutSelectorMode,
                onModeSelected = { viewModel.setLutSelectorMode(it) },
                availableFrames = viewModel.availableFrameList,
                currentFrameId = viewModel.currentFrameId,
                onFrameSelected = if (isVideoLog) null else viewModel::setFrame,
                onFrameManagementClick = {
                    onActivePanelChange(ActivePanel.NONE)
                    onFrameManagementClick()
                },
                onPresetSelected = onPresetSelected,
                onCreatePresetClick = {
                    onActivePanelChange(ActivePanel.NONE)
                    viewModel.prepareCurrentSettingsPresetDraft(defaultPresetName)
                    onPresetEditClick(null)
                },
                onEditPreset = { presetId ->
                    onActivePanelChange(ActivePanel.NONE)
                    onPresetEditClick(presetId)
                },
                onPresetManagementClick = {
                    onActivePanelChange(ActivePanel.NONE)
                    onPresetManagementClick()
                },
                onEditClick = if (canEditCurrentLut) {
                    { onActivePanelChange(ActivePanel.EDIT) }
                } else null,
                onManageClick = { lutId ->
                    onActivePanelChange(ActivePanel.NONE)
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
                showExpandedOptions = showOptions,
                scrollCaption = filterPanelVisible,
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } }
            )
            }
        }

        CameraBottomControlsLayout(
            viewfinderBottom = viewfinderTop + viewfinderHeight,
            capturePlacement = capturePlacement,
            modifier = Modifier.fillMaxSize(),
            zoomBar = {
                if (!showShootingControls || isXpan || showControlsSheet) {
                    SideEffect { onZoomBarBoundsChanged(null) }
                }
                Box(
                    modifier = if (isXpan) Modifier else Modifier
                        .fillMaxWidth()
                        .padding(
                            top = when {
                                zoomFloatsOverPreview -> 0.dp
                                !isProShootingMode -> 10.dp
                                else -> 4.dp
                            },
                            bottom = if (zoomFloatsOverPreview) 0.dp else 2.dp
                        )
                        .height(M3ZoomBarHeight)
                ) {
                    AnimatedVisibility(
                        visible = showShootingControls && !isXpan && !showControlsSheet,
                        enter = fadeIn(M3Motion.fastEffects()),
                        exit = fadeOut(M3Motion.fastEffects())
                    ) {
                        M3ZoomControlBar(
                            viewModel = viewModel,
                            zoomRatio = viewModel.zoomRatioByMain,
                            availableCameras = state.availableCameras,
                            currentCameraId = state.getCurrentCameraInfo()?.cameraId ?: "0",
                            onZoomChange = onZoomChange,
                            onZoomStopClick = onZoomStopClick,
                            onLensSwitch = onLensSwitch,
                            onMeteringModeChange = onMeteringModeChange,
                            trailingAction = if (!isProShootingMode) {
                                {
                                    M3ControlsTriggerButton(
                                        isExpanded = showControlsSheet,
                                        hasManualAdjustments = state.hasNonProManualAdjustments(),
                                        floatingOverPreview = zoomFloatsOverPreview,
                                        onClick = onToggleControlsSheet
                                    )
                                }
                            } else null,
                            horizontalInset = if (zoomFloatsOverPreview) floatingControlInset else 16.dp,
                            floatingOverPreview = zoomFloatsOverPreview,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coordinates ->
                                    onZoomBarBoundsChanged(coordinates.boundsInRoot())
                                }
                        )
                    }
                }
            },
            parameterRuler = {
                AnimatedVisibility(
                    visible = isProShootingMode && showParameterRuler,
                    enter = expandVertically(
                        animationSpec = M3Motion.enterVertical(),
                        expandFrom = Alignment.Bottom
                    ) + fadeIn(M3Motion.fastEffects()),
                    exit = shrinkVertically(
                        animationSpec = M3Motion.exitVertical(),
                        shrinkTowards = Alignment.Bottom
                    ) + fadeOut(M3Motion.fastEffects())
                ) {
                    key(state.currentCameraId) {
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

                        M3ParameterRulerCard(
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
                            onHyperfocalToggle = { enabled -> viewModel.setHyperfocalFocusEnabled(enabled) },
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
                            horizontalInset = if (parametersFloatOverPreview) floatingControlInset else 16.dp,
                            modifier = Modifier
                                .then(if (isXpan) Modifier.width(viewfinderWidth) else Modifier)
                                .onGloballyPositioned { coordinates ->
                                    onParameterRulerBoundsChanged(coordinates.boundsInRoot())
                                }
                        )
                    }
                }
            },
            parameterBar = {
                if (isProShootingMode) {
                    AnimatedVisibility(
                        visible = showShootingControls && !isXpan,
                        enter = fadeIn(M3Motion.fastEffects()),
                        exit = fadeOut(M3Motion.fastEffects())
                    ) {
                        M3ParameterBar(
                            state = state,
                            selectedParameter = selectedParameter.takeIf { showParameterRuler },
                            onParameterClick = onParameterClick,
                            onWhiteBalanceLongClick = onWhiteBalanceLongClick,
                            horizontalInset = if (parametersFloatOverPreview) floatingControlInset else 16.dp,
                            floatingOverPreview = parametersFloatOverPreview
                        )
                    }
                }
            },
            captureControls = {
                M3CaptureDock(
                    state = state,
                    viewModel = viewModel,
                    galleryViewModel = galleryViewModel,
                    latestPhoto = latestPhoto,
                    useMultipleExposure = useMultipleExposure,
                    multipleExposureState = multipleExposureState,
                    onGalleryThumbnailBoundsChanged = onGalleryThumbnailBoundsChanged,
                    onFilterClick = {
                        if (activePanel == ActivePanel.FILTERS) {
                            onActivePanelChange(ActivePanel.NONE)
                        } else {
                            onCloseParameterRuler()
                            onActivePanelChange(ActivePanel.FILTERS)
                        }
                    },
                    isFilterPanelOpen = activePanel == ActivePanel.FILTERS,
                    filterPanelTransition = filterPanelTransition,
                    capturePlacement = capturePlacement,
                    filterSelector = filterSelector,
                    onCaptureModeSelected = onCaptureModeSelected,
                    modeSwitchEnabled = modeSwitchEnabled,
                    onCaptureTap = onCaptureTap,
                    onGalleryClick = onGalleryClick,
                    sideControlInset = if (isXpan) {
                        ((xpanSideWidth - 52.dp) / 2).coerceAtLeast(0.dp)
                    } else null,
                    shutterLift = fixedShutterLift,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        )

        // Layer 4b: Non-Pro Mode Material 3 Controls Sheet (defaults to EV, switches to Tv/Av/ISO/AF/AWB)
        M3CameraControlsSheet(
            visible = !isProShootingMode && showControlsSheet,
            state = state,
            viewModel = viewModel,
            selectedParameter = controlsSheetParameter,
            onSelectParameter = { controlsSheetParameter = it },
            onMeteringModeChange = onMeteringModeChange,
            onDismiss = { showControlsSheet = false },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    // Layer 5: Material 3 Quick Settings Top Sheet (recomposition-isolated via @Immutable state + @Stable actions)
    val quickSettingsUiState = M3QuickSettingsUiState(
        captureMode = state.captureMode,
        aspectRatio = state.aspectRatio,
        topSheetAspectRatios = topSheetAspectRatios,
        videoAspectRatio = state.videoConfig.aspectRatio,
        videoLogProfile = state.videoConfig.logProfile,
        availableVideoLogProfiles = state.videoCapabilities.availableLogProfiles,
        videoBitrate = state.videoConfig.bitrate,
        videoCodec = videoCodec,
        videoAudioInputId = state.videoConfig.audioInputId,
        videoAudioInputOptions = videoAudioInputOptions,
        useRaw = state.isRawCaptureEnabled,
        isRawSupported = state.isRawSupported || state.ultraHighResolutionEnabled,
        isMonochromeMode = state.isMonochromeMode,
        ultraHdrEnabled = ultraHdrEnabled,
        photoPreviewStabilizationEnabled = state.isPhotoPreviewStabilizationEnabled,
        photoPreviewStabilizationAvailable = !state.ultraHighResolutionEnabled &&
            viewModel.realtimeStabilizationCoordinator.isCurrentCameraSupported,
        showHistogram = showHistogram,
        showGrid = state.showGrid,
        gridStyle = state.gridStyle,
        showLevelIndicator = showLevelIndicator,
        useJpgMax = useJpgMax,
        ultraHighResolutionEnabled = state.ultraHighResolutionEnabled,
        useMultipleExposure = useMultipleExposure,
    )
    val quickSettingsRawState = M3QuickSettingsRawState(
        rawDcpId = rawDcpId,
        rawCalibrationDcpId = rawCalibrationDcpId,
        rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
        rawDcpLensOptions = rawDcpLensOptions,
        availableDcps = viewModel.availableDcps,
        rawHncsFilmCurveMode = rawHncsFilmCurveMode,
        rawRenderingEngine = rawRenderingEngine,
        rawExposureCompensation = rawExposureCompensation,
        rawToneMappingParameters = rawToneMappingParameters,
        rawSpectralFilmSelection = rawSpectralFilmSelection,
        rawSpectralFilmPrint = rawSpectralFilmPrint,
        rawFotufilmDocument = rawFotufilmDocument,
    )
    val quickSettingsActions = remember(viewModel) {
        M3QuickSettingsActions(
            onDismiss = { onActivePanelChange(ActivePanel.NONE) },
            onAspectRatioChange = onAspectRatioChange,
            onVideoAspectRatioChange = onVideoAspectRatioChange,
            onVideoLogProfileChange = { viewModel.setVideoLogProfile(it) },
            onVideoBitrateChange = { viewModel.setVideoBitrate(it) },
            onVideoCodecChange = onVideoCodecChange,
            onVideoAudioInputChange = onVideoAudioInputChange,
            onUltraHdrToggle = onUltraHdrToggle,
            onPhotoPreviewStabilizationChange = viewModel::setPhotoPreviewStabilizationEnabled,
            onRawDcpChange = { viewModel.setRawDcpId(it) },
            onRawCalibrationDcpChange = { viewModel.setRawCalibrationDcpId(it) },
            onRawCalibrationDcpIdsByLensChange = { viewModel.setRawCalibrationDcpIdsByLens(it) },
            onRawHncsFilmCurveModeChange = { viewModel.setRawHncsFilmCurveMode(it) },
            onImportRawDcp = onImportRawDcp,
            onDeleteRawDcp = onDeleteRawDcp,
            onRawColorEngineChange = { viewModel.setRawColorEngine(it) },
            onRawToneMappingParametersChange = onRawToneMappingParametersChange,
            onRawSpectralFilmSelectionChange = { viewModel.setRawSpectralFilmSelection(it) },
            onRawSpectralFilmPrintChange = { viewModel.setRawSpectralFilmPrint(it) },
            onRawFotufilmDocumentChange = { viewModel.setRawFotufilmDocument(it) },
            onFilterManageClick = {
                onActivePanelChange(ActivePanel.NONE)
                onFilterManagementClick(null)
            },
            onFrameManageClick = {
                onActivePanelChange(ActivePanel.NONE)
                onFrameManagementClick()
            },
            onPresetManageClick = {
                onActivePanelChange(ActivePanel.NONE)
                onPresetManagementClick()
            },
            onToolboxClick = {
                onActivePanelChange(ActivePanel.NONE)
                onToolboxClick()
            },
            onHistogramChange = onHistogramChange,
            onGridStyleChange = onGridStyleChange,
            onLevelIndicatorChange = onLevelIndicatorChange,
            onMoreSettingsClick = {
                onActivePanelChange(ActivePanel.NONE)
                onMoreSettingsClick()
            },
            onJpgMaxToggle = { viewModel.setUseJpgMax(it) },
            onMultipleExposureToggle = { viewModel.setUseMultipleExposure(it) },
        )
    }
    SideEffect {
        quickSettingsActions.onDismiss = { onActivePanelChange(ActivePanel.NONE) }
        quickSettingsActions.onAspectRatioChange = onAspectRatioChange
        quickSettingsActions.onVideoAspectRatioChange = onVideoAspectRatioChange
        quickSettingsActions.onVideoCodecChange = onVideoCodecChange
        quickSettingsActions.onVideoAudioInputChange = onVideoAudioInputChange
        quickSettingsActions.onUltraHdrToggle = onUltraHdrToggle
        quickSettingsActions.onImportRawDcp = onImportRawDcp
        quickSettingsActions.onDeleteRawDcp = onDeleteRawDcp
        quickSettingsActions.onRawToneMappingParametersChange = onRawToneMappingParametersChange
        quickSettingsActions.onFilterManageClick = {
            onActivePanelChange(ActivePanel.NONE)
            onFilterManagementClick(null)
        }
        quickSettingsActions.onFrameManageClick = {
            onActivePanelChange(ActivePanel.NONE)
            onFrameManagementClick()
        }
        quickSettingsActions.onPresetManageClick = {
            onActivePanelChange(ActivePanel.NONE)
            onPresetManagementClick()
        }
        quickSettingsActions.onToolboxClick = {
            onActivePanelChange(ActivePanel.NONE)
            onToolboxClick()
        }
        quickSettingsActions.onHistogramChange = onHistogramChange
        quickSettingsActions.onGridStyleChange = onGridStyleChange
        quickSettingsActions.onLevelIndicatorChange = onLevelIndicatorChange
        quickSettingsActions.onMoreSettingsClick = {
            onActivePanelChange(ActivePanel.NONE)
            onMoreSettingsClick()
        }
    }
    M3CameraQuickSettingsSheet(
        visible = activePanel == ActivePanel.SETTINGS,
        uiState = quickSettingsUiState,
        rawState = quickSettingsRawState,
        actions = quickSettingsActions
    )

    // Layer 6: Material 3 LUT Recipe Editor Sheet
    if (activePanel == ActivePanel.EDIT && canEditCurrentLut) {
        key(currentLutId) {
            LutEditBottomSheet(
                lutId = currentLutId!!,
                initialParams = previewRecipeParams,
                onParamsPreviewChange = { onPreviewRecipeParamsOverride(it) },
                showEffects = true,
                containerColor = colorScheme.surfaceContainerLow,
                backdrop = null,
                onDismiss = onCloseRecipeEditor
            )
        }
    }
    }
}

/** Single tonal parameter control trigger button for non-Pro modes. */
@Composable
private fun M3ControlsTriggerButton(
    isExpanded: Boolean,
    hasManualAdjustments: Boolean,
    floatingOverPreview: Boolean,
    onClick: () -> Unit,
    size: Dp = M3ZoomBarHeight
) {
    val colorScheme = MaterialTheme.colorScheme
    val isHighlighted = isExpanded || hasManualAdjustments
    val containerColor by animateColorAsState(
        targetValue = when {
            isHighlighted -> colorScheme.primaryContainer
            floatingOverPreview -> colorScheme.surface.copy(alpha = 0.72f)
            else -> colorScheme.surfaceContainerLow
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ControlsTriggerBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isHighlighted) colorScheme.onPrimaryContainer else colorScheme.onSurface,
        animationSpec = M3Motion.fastEffects(),
        label = "m3ControlsTriggerFg"
    )
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.Tune,
                contentDescription = stringResource(R.string.camera_parameter_exposure),
                tint = contentColor,
                modifier = Modifier
                    .size(18.dp)
                    .autoRotate()
            )
        }
    }
}

/** Material 3 Live Photo active badge for the viewfinder HUD. */
@Composable
internal fun M3LivePhotoBadge(modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        color = colorScheme.primaryContainer.copy(alpha = 0.94f),
        contentColor = colorScheme.onPrimaryContainer,
        shape = CircleShape
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_live_photo),
            contentDescription = stringResource(R.string.settings_use_live_photo),
            modifier = Modifier
                .padding(6.dp)
                .size(16.dp)
        )
    }
}

/** Material 3 Multiple Exposure HUD pill for the viewfinder overlay. */
@Composable
internal fun M3MultipleExposureOverlay(
    state: MultipleExposureSessionState,
    onFinish: () -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit,
    onFrameOpacityChange: (Int, Float) -> Unit,
    onNextFrameOpacityChange: (Float) -> Unit,
    onResetOpacities: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    var opacityPanelExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(state.enabled) {
        if (!state.enabled) {
            opacityPanelExpanded = false
        }
    }

    Box(modifier = modifier.padding(10.dp)) {
        Column(
            modifier = Modifier.align(Alignment.TopEnd),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                modifier = Modifier.wrapContentWidth(),
                color = colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                contentColor = colorScheme.onSurface,
                shape = CircleShape
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Layers,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "${state.capturedCount}/${state.targetCount}",
                        color = colorScheme.onSurface,
                        style = MaterialTheme.typography.labelLarge.tabularNumerals(),
                        fontWeight = FontWeight.SemiBold
                    )
                    IconButton(
                        onClick = { opacityPanelExpanded = !opacityPanelExpanded },
                        enabled = !state.isProcessing,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = stringResource(R.string.multiple_exposure_frame_opacity),
                            modifier = Modifier.size(16.dp),
                            tint = if (opacityPanelExpanded || state.hasCustomOpacity) {
                                colorScheme.primary
                            } else {
                                colorScheme.onSurface
                            }
                        )
                    }
                    if (state.isSessionActive) {
                        IconButton(
                            onClick = onUndo,
                            enabled = state.capturedCount > 0 && !state.isProcessing,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                AppIcons.AutoMirroredOutlinedUndo,
                                contentDescription = stringResource(R.string.multiple_exposure_undo),
                                modifier = Modifier.size(16.dp),
                                tint = colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = onFinish,
                            enabled = state.canFinish,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = stringResource(R.string.multiple_exposure_finish),
                                modifier = Modifier.size(16.dp),
                                tint = colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = onCancel,
                            enabled = !state.isProcessing,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.multiple_exposure_cancel),
                                modifier = Modifier.size(16.dp),
                                tint = colorScheme.error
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
                Surface(
                    modifier = Modifier
                        .width(244.dp)
                        .pointerInput(Unit) { detectTapGestures {} },
                    color = colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                    contentColor = colorScheme.onSurface,
                    shape = M3CameraShapeTokens.QuickSettingCardShape
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.multiple_exposure_frame_opacity),
                                color = colorScheme.onSurface,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            IconButton(
                                onClick = onResetOpacities,
                                enabled = state.hasCustomOpacity && !state.isProcessing,
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.RestartAlt,
                                    contentDescription = stringResource(R.string.multiple_exposure_reset_opacity),
                                    modifier = Modifier.size(16.dp),
                                    tint = if (state.hasCustomOpacity) {
                                        colorScheme.primary
                                    } else {
                                        colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    }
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
                                    accentColor = colorScheme.primary,
                                    labelColor = colorScheme.onSurface,
                                    valueColor = colorScheme.onSurface,
                                    inactiveTrackColor = colorScheme.surfaceVariant,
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
                                    accentColor = colorScheme.primary,
                                    labelColor = colorScheme.primary,
                                    valueColor = colorScheme.primary,
                                    inactiveTrackColor = colorScheme.surfaceVariant,
                                    onOpacityChange = onNextFrameOpacityChange
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
