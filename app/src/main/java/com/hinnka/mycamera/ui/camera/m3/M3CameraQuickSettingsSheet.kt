package com.hinnka.mycamera.ui.camera.m3

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.GridStyle
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.ui.camera.MonochromeFrameCountControl
import com.hinnka.mycamera.ui.camera.MonochromeOpticalFilterSelector
import com.hinnka.mycamera.ui.camera.labelRes
import com.hinnka.mycamera.ui.camera.selectedVideoAudioInputLabel
import com.hinnka.mycamera.ui.camera.videoAspectRatioLabel
import com.hinnka.mycamera.ui.camera.videoLogProfileLabel
import com.hinnka.mycamera.ui.components.RawDcpLensOption
import com.hinnka.mycamera.ui.components.RawRenderingEngineSettingsPanel
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.expressiveVividAccent
import com.hinnka.mycamera.ui.theme.onExpressiveVividAccent
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VIDEO_AUDIO_INPUT_AUTO
import com.hinnka.mycamera.video.VideoAspectRatio
import com.hinnka.mycamera.video.VideoAudioInputOption
import com.hinnka.mycamera.video.VideoBitratePreset
import com.hinnka.mycamera.video.VideoCodec
import com.hinnka.mycamera.video.VideoLogProfile

private enum class M3QuickDropdownId {
    ASPECT_RATIO,
    GRID_STYLE,
    LOG_PROFILE,
    BITRATE,
    CODEC,
    MICROPHONE
}

private val QuickDropdownHeight = 62.dp
private val QuickTileHeight = 52.dp
private val QuickGridGap = 8.dp
private val InlineExpandSpec = tween<IntSize>(durationMillis = 180, easing = FastOutSlowInEasing)
private val InlineShrinkSpec = tween<IntSize>(durationMillis = 150, easing = FastOutSlowInEasing)
private val InlineFadeInSpec = tween<Float>(durationMillis = 140, easing = FastOutSlowInEasing)
private val InlineFadeOutSpec = tween<Float>(durationMillis = 100, easing = FastOutSlowInEasing)

/**
 * Immutable snapshot containing only the low-frequency fields used by the Quick Settings sheet.
 * Isolates the sheet from 30-60Hz camera telemetry (ISO, shutter, focus, AWB) updates so inline
 * expand/collapse animations run at full frame rate with zero unnecessary recompositions.
 */
@Immutable
internal data class M3QuickSettingsUiState(
    val captureMode: CaptureMode,
    val aspectRatio: AspectRatio,
    val topSheetAspectRatios: List<AspectRatio>,
    val videoAspectRatio: VideoAspectRatio,
    val videoLogProfile: VideoLogProfile,
    val availableVideoLogProfiles: List<VideoLogProfile>,
    val videoBitrate: VideoBitratePreset,
    val videoCodec: VideoCodec,
    val videoAudioInputId: String,
    val videoAudioInputOptions: List<VideoAudioInputOption>,
    val useRaw: Boolean,
    val isRawSupported: Boolean,
    val isMonochromeMode: Boolean = false,
    val monochromeOpticalFilter: MonochromeOpticalFilter = MonochromeOpticalFilter.DEFAULT,
    val monochromeFrameCount: Int = MonochromeConfig.DEFAULT_FRAME_COUNT,
    val ultraHdrEnabled: Boolean,
    val photoPreviewStabilizationEnabled: Boolean,
    val photoPreviewStabilizationAvailable: Boolean,
    val showHistogram: Boolean,
    val simpleModeEnabled: Boolean = false,
    val showGrid: Boolean,
    val gridStyle: GridStyle,
    val showLevelIndicator: Boolean,
    val useJpgMax: Boolean,
    val ultraHighResolutionEnabled: Boolean,
    val useMultipleExposure: Boolean,
)

@Immutable
internal data class M3QuickSettingsRawState(
    val rawDcpId: String?,
    val rawCalibrationDcpId: String? = null,
    val rawCalibrationDcpIdsByLens: Map<String, String?> = emptyMap(),
    val rawDcpLensOptions: List<RawDcpLensOption>,
    val availableDcps: List<DcpInfo>,
    val rawHncsFilmCurveMode: HncsFilmCurveMode,
    val rawRenderingEngine: RawRenderingEngine,
    val rawExposureCompensation: Float,
    val rawToneMappingParameters: RawToneMappingParameters,
    val rawSpectralFilmSelection: SpectralFilmSelection?,
    val rawSpectralFilmPrint: String?,
    val rawFotufilmDocument: FotufilmDocument?,
)

@Stable
internal class M3QuickSettingsActions(
    var onDismiss: () -> Unit,
    var onAspectRatioChange: (AspectRatio) -> Unit,
    var onVideoAspectRatioChange: (VideoAspectRatio) -> Unit,
    var onVideoLogProfileChange: (VideoLogProfile) -> Unit,
    var onVideoBitrateChange: (VideoBitratePreset) -> Unit,
    var onVideoCodecChange: (VideoCodec) -> Unit,
    var onVideoAudioInputChange: (String) -> Unit,
    var onUltraHdrToggle: (Boolean) -> Unit,
    var onPhotoPreviewStabilizationChange: (Boolean) -> Unit,
    var onRawDcpChange: (String?) -> Unit,
    var onRawCalibrationDcpChange: ((String?) -> Unit)? = null,
    var onRawCalibrationDcpIdsByLensChange: ((Map<String, String?>) -> Unit)? = null,
    var onRawHncsFilmCurveModeChange: (HncsFilmCurveMode) -> Unit,
    var onImportRawDcp: ((DcpRole) -> Unit)?,
    var onDeleteRawDcp: ((DcpInfo) -> Unit)?,
    var onRawColorEngineChange: (RawRenderingEngine) -> Unit,
    var onMonochromeOpticalFilterChange: (MonochromeOpticalFilter) -> Unit = {},
    var onMonochromeFrameCountChange: (Int) -> Unit = {},
    var onRawToneMappingParametersChange: (RawToneMappingParameters) -> Unit,
    var onRawSpectralFilmSelectionChange: (SpectralFilmSelection?) -> Unit,
    var onRawSpectralFilmPrintChange: (String?) -> Unit,
    var onRawFotufilmDocumentChange: (FotufilmDocument) -> Unit,
    var onFilterManageClick: () -> Unit,
    var onFrameManageClick: () -> Unit,
    var onPresetManageClick: () -> Unit,
    var onToolboxClick: () -> Unit,
    var onHistogramChange: (Boolean) -> Unit,
    var onSimpleModeChange: (Boolean) -> Unit = {},
    var onGridStyleChange: (GridStyle?) -> Unit,
    var onLevelIndicatorChange: (Boolean) -> Unit,
    var onMoreSettingsClick: () -> Unit,
    var onJpgMaxToggle: (Boolean) -> Unit,
    var onMultipleExposureToggle: (Boolean) -> Unit,
)

/**
 * Material 3 Top Quick Settings Sheet.
 * Strict symmetrical 2-column grid with uniform card heights (`62.dp` dropdowns, `52.dp` tiles),
 * isolated recomposition scope, GPU-only outer slide, and lightweight inline pill grids.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun M3CameraQuickSettingsSheet(
    visible: Boolean,
    uiState: M3QuickSettingsUiState,
    rawState: M3QuickSettingsRawState,
    actions: M3QuickSettingsActions,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var expandedMenu by remember(uiState.captureMode) { mutableStateOf<M3QuickDropdownId?>(null) }
    var showLibraryOptions by rememberSaveable { mutableStateOf(false) }
    var showRenderingEngineSheet by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(visible, uiState.captureMode) {
        if (!visible) {
            expandedMenu = null
            showLibraryOptions = false
            showRenderingEngineSheet = false
        }
    }
    LaunchedEffect(uiState.useRaw) {
        if (!uiState.useRaw) showRenderingEngineSheet = false
    }

    val topPanelVisible = visible && !showRenderingEngineSheet
    BackHandler(enabled = topPanelVisible) {
        when {
            expandedMenu != null -> expandedMenu = null
            showLibraryOptions -> showLibraryOptions = false
            else -> actions.onDismiss()
        }
    }

    val topSafeInset = with(density) {
        maxOf(
            WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp(),
            WindowInsets.displayCutout.getTop(this).toDp(),
            12.dp
        )
    }

    // Dimmed Scrim
    AnimatedVisibility(
        visible = topPanelVisible,
        enter = fadeIn(M3Motion.defaultEffects()),
        exit = fadeOut(M3Motion.fastEffects())
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colorScheme.scrim.copy(alpha = 0.56f))
                .pointerInput(actions) {
                    detectTapGestures { actions.onDismiss() }
                }
        )
    }

    // Top-Anchored M3 Sheet with GPU-only vertical slide (never fights inner height transitions)
    AnimatedVisibility(
        visible = topPanelVisible,
        enter = slideInVertically(
            animationSpec = tween(durationMillis = 220, easing = M3Motion.EmphasizedDecelerate),
            initialOffsetY = { -it }
        ) + fadeIn(M3Motion.fastEffects()),
        exit = slideOutVertically(
            animationSpec = tween(durationMillis = 170, easing = M3Motion.EmphasizedAccelerate),
            targetOffsetY = { -it }
        ) + fadeOut(M3Motion.fastEffects())
    ) {
        M3QuickSettingsSheetContent(
            uiState = uiState,
            actions = actions,
            topSafeInset = topSafeInset,
            expandedMenu = expandedMenu,
            onToggleExpand = { id -> expandedMenu = if (expandedMenu == id) null else id },
            showLibraryOptions = showLibraryOptions,
            onToggleLibrary = { showLibraryOptions = !showLibraryOptions },
            onOpenRenderingEngine = {
                expandedMenu = null
                showRenderingEngineSheet = true
            }
        )
    }

    // RAW Rendering Engine ModalBottomSheet (only composed when explicitly opened)
    if (visible && uiState.useRaw && showRenderingEngineSheet) {
        val rawSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showRenderingEngineSheet = false },
            sheetState = rawSheetState,
            shape = M3CameraShapeTokens.SheetTopShape,
            containerColor = colorScheme.surfaceContainerLow,
            contentColor = colorScheme.onSurface,
            scrimColor = colorScheme.scrim.copy(alpha = 0.45f),
            dragHandle = {
                BottomSheetDefaults.DragHandle(color = colorScheme.onSurfaceVariant.copy(alpha = 0.45f))
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp)
            ) {
                RawRenderingEngineSettingsPanel(
                    selectedDcpId = rawState.rawDcpId,
                    selectedCalibrationDcpId = rawState.rawCalibrationDcpId,
                    rawCalibrationDcpIdsByLens = rawState.rawCalibrationDcpIdsByLens,
                    dcpLensOptions = rawState.rawDcpLensOptions,
                    availableDcps = rawState.availableDcps,
                    rawRenderingEngine = rawState.rawRenderingEngine,
                    rawExposureCompensation = rawState.rawExposureCompensation,
                    rawToneMappingParameters = rawState.rawToneMappingParameters,
                    spectralFilmSelection = rawState.rawSpectralFilmSelection,
                    spectralFilmPrint = rawState.rawSpectralFilmPrint,
                    onSelectDcp = actions.onRawDcpChange,
                    onSelectCalibrationDcp = actions.onRawCalibrationDcpChange,
                    onRawCalibrationDcpIdsByLensChange = actions.onRawCalibrationDcpIdsByLensChange,
                    onImportDcp = actions.onImportRawDcp,
                    onDeleteDcp = actions.onDeleteRawDcp,
                    hncsFilmCurveMode = rawState.rawHncsFilmCurveMode,
                    onHncsFilmCurveModeChange = actions.onRawHncsFilmCurveModeChange,
                    onRawColorEngineChange = actions.onRawColorEngineChange,
                    onRawToneMappingParametersChange = actions.onRawToneMappingParametersChange,
                    onSpectralFilmSelectionChange = actions.onRawSpectralFilmSelectionChange,
                    onSpectralFilmPrintChange = actions.onRawSpectralFilmPrintChange,
                    fotufilmDocument = rawState.rawFotufilmDocument,
                    onFotufilmDocumentChange = actions.onRawFotufilmDocumentChange,
                    inlineEngineOptions = true,
                    showToneMappingControls = true
                )
            }
        }
    }
}

@Composable
private fun M3QuickSettingsSheetContent(
    uiState: M3QuickSettingsUiState,
    actions: M3QuickSettingsActions,
    topSafeInset: androidx.compose.ui.unit.Dp,
    expandedMenu: M3QuickDropdownId?,
    onToggleExpand: (M3QuickDropdownId) -> Unit,
    showLibraryOptions: Boolean,
    onToggleLibrary: () -> Unit,
    onOpenRenderingEngine: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val isPhoto = uiState.captureMode.isPhoto
    val sanitizedRatios = remember(uiState.topSheetAspectRatios) {
        AspectRatio.sanitizeTopSheetRatios(uiState.topSheetAspectRatios)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) { detectTapGestures { } },
        shape = M3CameraShapeTokens.TopSheetBottomShape,
        color = colorScheme.surfaceContainerLow,
        contentColor = colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topSafeInset + 12.dp, bottom = 18.dp)
                .padding(horizontal = 16.dp)
                .heightIn(max = 580.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(QuickGridGap)
        ) {
            Text(
                text = stringResource(R.string.m3_quick_settings_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colorScheme.primary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )

            // Row 1: Aspect Ratio & Grid
            val aspectMenu = if (isPhoto) {
                M3DropdownSpec(
                    id = M3QuickDropdownId.ASPECT_RATIO,
                    title = stringResource(R.string.aspect_ratio),
                    valueLabel = uiState.aspectRatio.getDisplayName(),
                    choices = sanitizedRatios.map { ratio ->
                        M3DropdownChoice(
                            label = ratio.getDisplayName(),
                            selected = ratio == uiState.aspectRatio,
                            onSelect = { actions.onAspectRatioChange(ratio) }
                        )
                    }
                )
            } else {
                M3DropdownSpec(
                    id = M3QuickDropdownId.ASPECT_RATIO,
                    title = stringResource(R.string.video_aspect_chip),
                    valueLabel = videoAspectRatioLabel(uiState.videoAspectRatio),
                    choices = VideoAspectRatio.entries.map { ratio ->
                        M3DropdownChoice(
                            label = videoAspectRatioLabel(ratio),
                            selected = ratio == uiState.videoAspectRatio,
                            onSelect = { actions.onVideoAspectRatioChange(ratio) }
                        )
                    }
                )
            }
            val currentGrid = uiState.gridStyle.takeIf { uiState.showGrid }
            val gridMenu = M3DropdownSpec(
                id = M3QuickDropdownId.GRID_STYLE,
                title = stringResource(R.string.settings_grid_lines),
                valueLabel = stringResource(currentGrid?.labelRes ?: R.string.grid_style_off),
                choices = (listOf<GridStyle?>(null) + GridStyle.entries).map { style ->
                    M3DropdownChoice(
                        label = stringResource(style?.labelRes ?: R.string.grid_style_off),
                        selected = style == currentGrid,
                        onSelect = { actions.onGridStyleChange(style) }
                    )
                }
            )
            M3ExpressiveDropdownRow(
                left = aspectMenu,
                right = gridMenu,
                expandedId = expandedMenu,
                onToggleExpand = onToggleExpand
            )

            if (isPhoto) {
                if (uiState.isMonochromeMode) {
                    MonochromeOpticalFilterSelector(
                        selectedFilter = uiState.monochromeOpticalFilter,
                        onFilterSelected = actions.onMonochromeOpticalFilterChange,
                    )
                    MonochromeFrameCountControl(
                        frameCount = uiState.monochromeFrameCount,
                        onFrameCountChange = actions.onMonochromeFrameCountChange,
                    )
                } else if (uiState.useRaw && uiState.isRawSupported) {
                    M3FullWidthActionTile(
                        title = stringResource(R.string.settings_raw_color_engine),
                        onClick = onOpenRenderingEngine
                    )
                }

                M3QuickTileRow {
                    M3ExpressiveToggleCard(
                        title = stringResource(R.string.settings_simple_mode),
                        checked = uiState.simpleModeEnabled,
                        onCheckedChange = actions.onSimpleModeChange,
                        modifier = Modifier.weight(1f)
                    )
                    M3ExpressiveToggleCard(
                        title = stringResource(R.string.settings_level_indicator),
                        checked = uiState.showLevelIndicator,
                        onCheckedChange = actions.onLevelIndicatorChange,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (!uiState.simpleModeEnabled) {
                    M3QuickTileRow {
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.histogram),
                            checked = uiState.showHistogram,
                            onCheckedChange = actions.onHistogramChange,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                if (!uiState.isMonochromeMode && !(uiState.useRaw && uiState.isRawSupported)) {
                    M3QuickTileRow {
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.settings_use_jpg_max),
                            checked = uiState.useJpgMax && !uiState.ultraHighResolutionEnabled,
                            onCheckedChange = actions.onJpgMaxToggle,
                            enabled = !uiState.ultraHighResolutionEnabled,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.settings_use_multiple_exposure),
                            checked = uiState.useMultipleExposure,
                            onCheckedChange = actions.onMultipleExposureToggle,
                            enabled = !uiState.ultraHighResolutionEnabled,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                M3QuickTileRow {
                    M3ExpressiveToggleCard(
                        title = stringResource(R.string.settings_ultra_hdr_gain_map),
                        checked = uiState.ultraHdrEnabled,
                        onCheckedChange = actions.onUltraHdrToggle,
                        modifier = Modifier.weight(1f)
                    )
                    M3ExpressiveToggleCard(
                        title = stringResource(R.string.camera_preview_stabilization),
                        checked = uiState.photoPreviewStabilizationEnabled,
                        onCheckedChange = actions.onPhotoPreviewStabilizationChange,
                        enabled = uiState.photoPreviewStabilizationAvailable,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                M3ExpressiveDropdownRow(
                    left = M3DropdownSpec(
                        id = M3QuickDropdownId.LOG_PROFILE,
                        title = stringResource(R.string.video_log_chip),
                        valueLabel = videoLogProfileLabel(uiState.videoLogProfile),
                        choices = uiState.availableVideoLogProfiles.map { profile ->
                            M3DropdownChoice(
                                label = videoLogProfileLabel(profile),
                                selected = profile == uiState.videoLogProfile,
                                onSelect = { actions.onVideoLogProfileChange(profile) }
                            )
                        }
                    ),
                    right = M3DropdownSpec(
                        id = M3QuickDropdownId.BITRATE,
                        title = stringResource(R.string.video_bitrate_chip),
                        valueLabel = stringResource(R.string.video_bitrate_value, uiState.videoBitrate.bitrateMbps),
                        choices = VideoBitratePreset.entries.map { preset ->
                            M3DropdownChoice(
                                label = stringResource(R.string.video_bitrate_value, preset.bitrateMbps),
                                selected = preset == uiState.videoBitrate,
                                onSelect = { actions.onVideoBitrateChange(preset) }
                            )
                        }
                    ),
                    expandedId = expandedMenu,
                    onToggleExpand = onToggleExpand
                )

                M3ExpressiveDropdownRow(
                    left = M3DropdownSpec(
                        id = M3QuickDropdownId.CODEC,
                        title = stringResource(R.string.video_codec_chip),
                        valueLabel = uiState.videoCodec.displayName,
                        choices = VideoCodec.entries.map { codec ->
                            M3DropdownChoice(
                                label = codec.displayName,
                                selected = codec == uiState.videoCodec,
                                onSelect = { actions.onVideoCodecChange(codec) }
                            )
                        }
                    ),
                    right = M3DropdownSpec(
                        id = M3QuickDropdownId.MICROPHONE,
                        title = stringResource(R.string.video_microphone_title),
                        valueLabel = selectedVideoAudioInputLabel(uiState.videoAudioInputId, uiState.videoAudioInputOptions),
                        choices = (listOf(VIDEO_AUDIO_INPUT_AUTO) + uiState.videoAudioInputOptions.map { it.id }).map { audioId ->
                            M3DropdownChoice(
                                label = selectedVideoAudioInputLabel(audioId, uiState.videoAudioInputOptions),
                                selected = audioId == uiState.videoAudioInputId,
                                onSelect = { actions.onVideoAudioInputChange(audioId) }
                            )
                        }
                    ),
                    expandedId = expandedMenu,
                    onToggleExpand = onToggleExpand
                )
            }

            // Library Row + Expandable Sub-panel
            Column(modifier = Modifier.fillMaxWidth()) {
                if (isPhoto) {
                    M3QuickTileRow {
                        M3ExpressiveActionCard(
                            title = stringResource(R.string.toolbox_title),
                            active = false,
                            onClick = actions.onToolboxClick,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveActionCard(
                            title = stringResource(R.string.quick_settings_library),
                            active = showLibraryOptions,
                            onClick = onToggleLibrary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    M3QuickTileRow {
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.settings_level_indicator),
                            checked = uiState.showLevelIndicator,
                            onCheckedChange = actions.onLevelIndicatorChange,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveActionCard(
                            title = stringResource(R.string.quick_settings_library),
                            active = showLibraryOptions,
                            onClick = onToggleLibrary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showLibraryOptions,
                    enter = expandVertically(InlineExpandSpec, expandFrom = Alignment.Top) + fadeIn(InlineFadeInSpec),
                    exit = shrinkVertically(InlineShrinkSpec, shrinkTowards = Alignment.Top) + fadeOut(InlineFadeOutSpec)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = QuickGridGap),
                        horizontalArrangement = Arrangement.spacedBy(QuickGridGap)
                    ) {
                        M3CompactSubActionPill(
                            title = stringResource(R.string.quick_settings_luts),
                            onClick = {
                                onToggleLibrary()
                                actions.onFilterManageClick()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        M3CompactSubActionPill(
                            title = stringResource(R.string.quick_settings_frames),
                            onClick = {
                                onToggleLibrary()
                                actions.onFrameManageClick()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        M3CompactSubActionPill(
                            title = stringResource(R.string.quick_settings_presets),
                            onClick = {
                                onToggleLibrary()
                                actions.onPresetManageClick()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // Balanced Full-Width Settings CTA Pill
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(CircleShape)
                    .background(colorScheme.expressiveVividAccent)
                    .clickable(role = Role.Button, onClick = actions.onMoreSettingsClick)
                    .padding(horizontal = 20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onExpressiveVividAccent
                    )
                    Icon(
                        imageVector = AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = colorScheme.onExpressiveVividAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun M3QuickTileRow(
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(QuickGridGap),
        content = content
    )
}

private data class M3DropdownSpec(
    val id: M3QuickDropdownId,
    val title: String,
    val valueLabel: String,
    val choices: List<M3DropdownChoice>
)

private data class M3DropdownChoice(
    val label: String,
    val selected: Boolean,
    val onSelect: () -> Unit
)

@Composable
private fun M3ExpressiveDropdownRow(
    left: M3DropdownSpec,
    right: M3DropdownSpec,
    expandedId: M3QuickDropdownId?,
    onToggleExpand: (M3QuickDropdownId) -> Unit
) {
    val openSpec = when (expandedId) {
        left.id -> left
        right.id -> right
        else -> null
    }
    var lastExpandedId by remember { mutableStateOf<M3QuickDropdownId?>(null) }
    if (openSpec != null) {
        lastExpandedId = openSpec.id
    }
    val displayedSpec = openSpec ?: when (lastExpandedId) {
        left.id -> left
        right.id -> right
        else -> null
    }
    val colorScheme = MaterialTheme.colorScheme

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(QuickGridGap)
        ) {
            M3ExpressiveDropdownCard(
                spec = left,
                expanded = expandedId == left.id,
                onClick = { onToggleExpand(left.id) },
                modifier = Modifier.weight(1f)
            )
            M3ExpressiveDropdownCard(
                spec = right,
                expanded = expandedId == right.id,
                onClick = { onToggleExpand(right.id) },
                modifier = Modifier.weight(1f)
            )
        }

        AnimatedVisibility(
            visible = openSpec != null,
            enter = expandVertically(InlineExpandSpec, expandFrom = Alignment.Top) + fadeIn(InlineFadeInSpec),
            exit = shrinkVertically(InlineShrinkSpec, shrinkTowards = Alignment.Top) + fadeOut(InlineFadeOutSpec)
        ) {
            displayedSpec?.let { spec ->
                // Lightweight symmetrical pill grid (single-pass Row layout, no FlowRow multi-measure cost)
                val columns = when {
                    spec.choices.size <= 3 -> spec.choices.size.coerceAtLeast(1)
                    spec.choices.size == 4 -> 2
                    else -> 3
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = QuickGridGap)
                        .clip(M3CameraShapeTokens.QuickSettingCardShape)
                        .background(colorScheme.surfaceContainerHighest)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    spec.choices.chunked(columns).forEach { rowChoices ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowChoices.forEach { choice ->
                                val pillBg = if (choice.selected) {
                                    colorScheme.primary
                                } else {
                                    colorScheme.surfaceContainerHigh
                                }
                                val pillFg = if (choice.selected) {
                                    colorScheme.onPrimary
                                } else {
                                    colorScheme.onSurface
                                }
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(36.dp)
                                        .clip(CircleShape)
                                        .background(pillBg)
                                        .clickable(role = Role.RadioButton) {
                                            onToggleExpand(spec.id)
                                            if (!choice.selected) choice.onSelect()
                                        }
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                                ) {
                                    if (choice.selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = pillFg,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = choice.label,
                                        color = pillFg,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (choice.selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            repeat(columns - rowChoices.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun M3ExpressiveDropdownCard(
    spec: M3DropdownSpec,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val bgColor by animateColorAsState(
        targetValue = if (expanded) colorScheme.surfaceContainerHighest else colorScheme.surfaceContainerHigh,
        animationSpec = M3Motion.fastEffects(),
        label = "m3DropdownBg"
    )
    Row(
        modifier = modifier
            .height(QuickDropdownHeight)
            .clip(M3CameraShapeTokens.QuickSettingCardShape)
            .background(bgColor)
            .clickable(
                enabled = spec.choices.isNotEmpty(),
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
        ) {
            Text(
                text = spec.title,
                style = MaterialTheme.typography.labelSmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = spec.valueLabel,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
            contentDescription = null,
            tint = colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun M3ExpressiveToggleCard(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val active = checked && enabled
    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> colorScheme.surfaceContainer.copy(alpha = 0.6f)
            active -> colorScheme.primaryContainer
            else -> colorScheme.surfaceContainerHigh
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ToggleCardBg"
    )
    val textColor by animateColorAsState(
        targetValue = when {
            !enabled -> colorScheme.onSurface.copy(alpha = 0.36f)
            active -> colorScheme.onPrimaryContainer
            else -> colorScheme.onSurface
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ToggleCardFg"
    )

    Row(
        modifier = modifier
            .height(QuickTileHeight)
            .clip(M3CameraShapeTokens.QuickSettingCardShape)
            .background(bgColor)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = textColor,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        if (active) {
            Box(
                modifier = Modifier
                    .size(width = 16.dp, height = 24.dp)
                    .clip(CircleShape)
                    .background(colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = colorScheme.onPrimary,
                    modifier = Modifier.size(12.dp)
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.50f else 0.24f))
            )
        }
    }
}

@Composable
private fun M3ExpressiveActionCard(
    title: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val bgColor by animateColorAsState(
        targetValue = if (active) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
        animationSpec = M3Motion.fastEffects(),
        label = "m3ActionCardBg"
    )
    val textColor by animateColorAsState(
        targetValue = if (active) colorScheme.onPrimaryContainer else colorScheme.onSurface,
        animationSpec = M3Motion.fastEffects(),
        label = "m3ActionCardFg"
    )
    Row(
        modifier = modifier
            .height(QuickTileHeight)
            .clip(M3CameraShapeTokens.QuickSettingCardShape)
            .background(bgColor)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = textColor,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp)
        )
        Icon(
            imageVector = if (active) AppIcons.ExpandLess else AppIcons.ChevronRight,
            contentDescription = null,
            tint = if (active) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun M3FullWidthActionTile(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(QuickTileHeight)
            .clip(M3CameraShapeTokens.QuickSettingCardShape)
            .background(colorScheme.secondaryContainer)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = colorScheme.onSecondaryContainer,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun M3CompactSubActionPill(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colorScheme.surfaceContainerHighest)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            color = colorScheme.onSurface,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
