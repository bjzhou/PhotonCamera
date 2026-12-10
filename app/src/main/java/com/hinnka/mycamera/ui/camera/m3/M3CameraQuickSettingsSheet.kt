package com.hinnka.mycamera.ui.camera.m3

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.GridStyle
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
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

/**
 * Material 3 Top Quick Settings Sheet.
 * Strict symmetrical 2-column grid with uniform card heights (`62.dp` dropdowns, `52.dp` tiles),
 * safe-area awareness (`statusBarsIgnoringVisibility` + `displayCutout`), and clean tonal hierarchy.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun M3CameraQuickSettingsSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    captureMode: CaptureMode,
    aspectRatio: AspectRatio,
    topSheetAspectRatios: List<AspectRatio>,
    onAspectRatioChange: (AspectRatio) -> Unit,
    videoAspectRatio: VideoAspectRatio,
    onVideoAspectRatioChange: (VideoAspectRatio) -> Unit,
    videoLogProfile: VideoLogProfile,
    availableVideoLogProfiles: List<VideoLogProfile>,
    onVideoLogProfileChange: (VideoLogProfile) -> Unit,
    videoBitrate: VideoBitratePreset,
    onVideoBitrateChange: (VideoBitratePreset) -> Unit,
    videoCodec: VideoCodec,
    onVideoCodecChange: (VideoCodec) -> Unit,
    videoAudioInputId: String,
    videoAudioInputOptions: List<VideoAudioInputOption>,
    onVideoAudioInputChange: (String) -> Unit,
    useRaw: Boolean,
    isRawSupported: Boolean,
    rawDcpId: String?,
    rawDcpIdsByLens: Map<String, String?>,
    rawDcpLensOptions: List<RawDcpLensOption>,
    availableDcps: List<DcpInfo>,
    rawHncsFilmCurveMode: HncsFilmCurveMode,
    rawRenderingEngine: RawRenderingEngine,
    rawExposureCompensation: Float,
    rawToneMappingParameters: RawToneMappingParameters,
    rawSpectralFilmSelection: SpectralFilmSelection?,
    rawSpectralFilmPrint: String?,
    rawFotufilmDocument: FotufilmDocument?,
    ultraHdrEnabled: Boolean,
    onUltraHdrToggle: (Boolean) -> Unit,
    photoPreviewStabilizationEnabled: Boolean,
    photoPreviewStabilizationAvailable: Boolean,
    onPhotoPreviewStabilizationChange: (Boolean) -> Unit,
    onRawDcpChange: (String?) -> Unit,
    onRawDcpIdsByLensChange: ((Map<String, String?>) -> Unit)?,
    onRawHncsFilmCurveModeChange: (HncsFilmCurveMode) -> Unit,
    onImportRawDcp: () -> Unit,
    onDeleteRawDcp: (DcpInfo) -> Unit,
    onRawColorEngineChange: (RawRenderingEngine) -> Unit,
    onRawToneMappingParametersChange: (RawToneMappingParameters) -> Unit,
    onRawSpectralFilmSelectionChange: (SpectralFilmSelection?) -> Unit,
    onRawSpectralFilmPrintChange: (String?) -> Unit,
    onRawFotufilmDocumentChange: (FotufilmDocument) -> Unit,
    onFilterManageClick: () -> Unit,
    onFrameManageClick: () -> Unit,
    onPresetManageClick: () -> Unit,
    onToolboxClick: () -> Unit,
    showHistogram: Boolean,
    onHistogramChange: (Boolean) -> Unit,
    showGrid: Boolean,
    gridStyle: GridStyle,
    onGridStyleChange: (GridStyle?) -> Unit,
    showLevelIndicator: Boolean,
    onLevelIndicatorChange: (Boolean) -> Unit,
    onMoreSettingsClick: () -> Unit,
    useJpgMax: Boolean,
    ultraHighResolutionEnabled: Boolean,
    onJpgMaxToggle: (Boolean) -> Unit,
    useMultipleExposure: Boolean,
    onMultipleExposureToggle: (Boolean) -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var expandedMenu by remember(captureMode) { mutableStateOf<M3QuickDropdownId?>(null) }
    var showLibraryOptions by rememberSaveable { mutableStateOf(false) }
    var showRenderingEngineSheet by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(visible, captureMode) {
        if (!visible) {
            expandedMenu = null
            showLibraryOptions = false
            showRenderingEngineSheet = false
        }
    }
    LaunchedEffect(useRaw) {
        if (!useRaw) showRenderingEngineSheet = false
    }

    val topPanelVisible = visible && !showRenderingEngineSheet
    BackHandler(enabled = topPanelVisible) {
        when {
            expandedMenu != null -> expandedMenu = null
            showLibraryOptions -> showLibraryOptions = false
            else -> onDismiss()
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
                .pointerInput(Unit) {
                    detectTapGestures { onDismiss() }
                }
        )
    }

    // Top-Anchored M3 Sheet with uniform 2-column grid proportions
    AnimatedVisibility(
        visible = topPanelVisible,
        enter = expandVertically(
            animationSpec = M3Motion.defaultSpatial(),
            expandFrom = Alignment.Top
        ) + fadeIn(M3Motion.fastEffects()),
        exit = shrinkVertically(
            animationSpec = M3Motion.defaultSpatial(),
            shrinkTowards = Alignment.Top
        ) + fadeOut(M3Motion.fastEffects())
    ) {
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

                val isPhoto = captureMode.isPhoto

                // Row 1: Aspect Ratio & Grid (2-column uniform dropdown cards)
                val aspectMenu = if (isPhoto) {
                    M3DropdownSpec(
                        id = M3QuickDropdownId.ASPECT_RATIO,
                        title = stringResource(R.string.aspect_ratio),
                        valueLabel = aspectRatio.getDisplayName(),
                        choices = AspectRatio.sanitizeTopSheetRatios(topSheetAspectRatios).map { ratio ->
                            M3DropdownChoice(
                                label = ratio.getDisplayName(),
                                selected = ratio == aspectRatio,
                                onSelect = { onAspectRatioChange(ratio) }
                            )
                        }
                    )
                } else {
                    M3DropdownSpec(
                        id = M3QuickDropdownId.ASPECT_RATIO,
                        title = stringResource(R.string.video_aspect_chip),
                        valueLabel = videoAspectRatioLabel(videoAspectRatio),
                        choices = VideoAspectRatio.entries.map { ratio ->
                            M3DropdownChoice(
                                label = videoAspectRatioLabel(ratio),
                                selected = ratio == videoAspectRatio,
                                onSelect = { onVideoAspectRatioChange(ratio) }
                            )
                        }
                    )
                }
                val currentGrid = gridStyle.takeIf { showGrid }
                val gridMenu = M3DropdownSpec(
                    id = M3QuickDropdownId.GRID_STYLE,
                    title = stringResource(R.string.settings_grid_lines),
                    valueLabel = stringResource(currentGrid?.labelRes ?: R.string.grid_style_off),
                    choices = (listOf<GridStyle?>(null) + GridStyle.entries).map { style ->
                        M3DropdownChoice(
                            label = stringResource(style?.labelRes ?: R.string.grid_style_off),
                            selected = style == currentGrid,
                            onSelect = { onGridStyleChange(style) }
                        )
                    }
                )
                M3ExpressiveDropdownRow(
                    left = aspectMenu,
                    right = gridMenu,
                    expandedId = expandedMenu,
                    onToggleExpand = { id -> expandedMenu = if (expandedMenu == id) null else id }
                )

                if (isPhoto) {
                    // In RAW mode, display RAW Color Engine as a full-width card so remaining 6 tiles
                    // form a symmetrical 3x2 grid with zero uneven stretching.
                    if (useRaw && isRawSupported) {
                        M3FullWidthActionTile(
                            title = stringResource(R.string.settings_raw_color_engine),
                            onClick = {
                                expandedMenu = null
                                showRenderingEngineSheet = true
                            }
                        )
                    }

                    // Uniform 2-Column Symmetrical Tile Rows (every card exact 52.dp height)
                    M3QuickTileRow {
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.histogram),
                            checked = showHistogram,
                            onCheckedChange = onHistogramChange,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.settings_level_indicator),
                            checked = showLevelIndicator,
                            onCheckedChange = onLevelIndicatorChange,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    if (!(useRaw && isRawSupported)) {
                        M3QuickTileRow {
                            M3ExpressiveToggleCard(
                                title = stringResource(R.string.settings_use_jpg_max),
                                checked = useJpgMax && !ultraHighResolutionEnabled,
                                onCheckedChange = onJpgMaxToggle,
                                enabled = !ultraHighResolutionEnabled,
                                modifier = Modifier.weight(1f)
                            )
                            M3ExpressiveToggleCard(
                                title = stringResource(R.string.settings_use_multiple_exposure),
                                checked = useMultipleExposure,
                                onCheckedChange = onMultipleExposureToggle,
                                enabled = !ultraHighResolutionEnabled,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    M3QuickTileRow {
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.settings_ultra_hdr_gain_map),
                            checked = ultraHdrEnabled,
                            onCheckedChange = onUltraHdrToggle,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.camera_preview_stabilization),
                            checked = photoPreviewStabilizationEnabled,
                            onCheckedChange = onPhotoPreviewStabilizationChange,
                            enabled = photoPreviewStabilizationAvailable,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    M3QuickTileRow {
                        M3ExpressiveActionCard(
                            title = stringResource(R.string.toolbox_title),
                            active = false,
                            onClick = onToolboxClick,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveActionCard(
                            title = stringResource(R.string.settings_section_management),
                            active = showLibraryOptions,
                            onClick = { showLibraryOptions = !showLibraryOptions },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    // Video Encoding Dropdown Rows (uniform 2-column 62.dp cards)
                    M3ExpressiveDropdownRow(
                        left = M3DropdownSpec(
                            id = M3QuickDropdownId.LOG_PROFILE,
                            title = stringResource(R.string.video_log_chip),
                            valueLabel = videoLogProfileLabel(videoLogProfile),
                            choices = availableVideoLogProfiles.map { profile ->
                                M3DropdownChoice(
                                    label = videoLogProfileLabel(profile),
                                    selected = profile == videoLogProfile,
                                    onSelect = { onVideoLogProfileChange(profile) }
                                )
                            }
                        ),
                        right = M3DropdownSpec(
                            id = M3QuickDropdownId.BITRATE,
                            title = stringResource(R.string.video_bitrate_chip),
                            valueLabel = stringResource(R.string.video_bitrate_value, videoBitrate.bitrateMbps),
                            choices = VideoBitratePreset.entries.map { preset ->
                                M3DropdownChoice(
                                    label = stringResource(R.string.video_bitrate_value, preset.bitrateMbps),
                                    selected = preset == videoBitrate,
                                    onSelect = { onVideoBitrateChange(preset) }
                                )
                            }
                        ),
                        expandedId = expandedMenu,
                        onToggleExpand = { id -> expandedMenu = if (expandedMenu == id) null else id }
                    )

                    M3ExpressiveDropdownRow(
                        left = M3DropdownSpec(
                            id = M3QuickDropdownId.CODEC,
                            title = stringResource(R.string.video_codec_chip),
                            valueLabel = videoCodec.displayName,
                            choices = VideoCodec.entries.map { codec ->
                                M3DropdownChoice(
                                    label = codec.displayName,
                                    selected = codec == videoCodec,
                                    onSelect = { onVideoCodecChange(codec) }
                                )
                            }
                        ),
                        right = M3DropdownSpec(
                            id = M3QuickDropdownId.MICROPHONE,
                            title = stringResource(R.string.video_microphone_title),
                            valueLabel = selectedVideoAudioInputLabel(videoAudioInputId, videoAudioInputOptions),
                            choices = (listOf(VIDEO_AUDIO_INPUT_AUTO) + videoAudioInputOptions.map { it.id }).map { audioId ->
                                M3DropdownChoice(
                                    label = selectedVideoAudioInputLabel(audioId, videoAudioInputOptions),
                                    selected = audioId == videoAudioInputId,
                                    onSelect = { onVideoAudioInputChange(audioId) }
                                )
                            }
                        ),
                        expandedId = expandedMenu,
                        onToggleExpand = { id -> expandedMenu = if (expandedMenu == id) null else id }
                    )

                    M3QuickTileRow {
                        M3ExpressiveToggleCard(
                            title = stringResource(R.string.settings_level_indicator),
                            checked = showLevelIndicator,
                            onCheckedChange = onLevelIndicatorChange,
                            modifier = Modifier.weight(1f)
                        )
                        M3ExpressiveActionCard(
                            title = stringResource(R.string.settings_section_management),
                            active = showLibraryOptions,
                            onClick = { showLibraryOptions = !showLibraryOptions },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Expandable Library Sub-panel (sleek 3-column 44.dp chips)
                AnimatedVisibility(
                    visible = showLibraryOptions,
                    enter = expandVertically(M3Motion.defaultSpatial()) + fadeIn(M3Motion.fastEffects()),
                    exit = shrinkVertically(M3Motion.defaultSpatial()) + fadeOut(M3Motion.fastEffects())
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(QuickGridGap)
                    ) {
                        M3CompactSubActionPill(
                            title = stringResource(R.string.settings_filter_management),
                            onClick = {
                                showLibraryOptions = false
                                onFilterManageClick()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        M3CompactSubActionPill(
                            title = stringResource(R.string.settings_frame_management),
                            onClick = {
                                showLibraryOptions = false
                                onFrameManageClick()
                            },
                            modifier = Modifier.weight(1f)
                        )
                        M3CompactSubActionPill(
                            title = stringResource(R.string.settings_preset_management),
                            onClick = {
                                showLibraryOptions = false
                                onPresetManageClick()
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Balanced Full-Width Settings CTA Pill
                Surface(
                    onClick = onMoreSettingsClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = CircleShape,
                    color = colorScheme.expressiveVividAccent,
                    contentColor = colorScheme.onExpressiveVividAccent
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp),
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

    // RAW Rendering Engine ModalBottomSheet
    if (visible && useRaw && showRenderingEngineSheet) {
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
                    selectedDcpId = rawDcpId,
                    rawDcpIdsByLens = rawDcpIdsByLens,
                    dcpLensOptions = rawDcpLensOptions,
                    availableDcps = availableDcps,
                    rawRenderingEngine = rawRenderingEngine,
                    rawExposureCompensation = rawExposureCompensation,
                    rawToneMappingParameters = rawToneMappingParameters,
                    spectralFilmSelection = rawSpectralFilmSelection,
                    spectralFilmPrint = rawSpectralFilmPrint,
                    onSelectDcp = onRawDcpChange,
                    onRawDcpIdsByLensChange = onRawDcpIdsByLensChange,
                    onImportDcp = onImportRawDcp,
                    onDeleteDcp = onDeleteRawDcp,
                    hncsFilmCurveMode = rawHncsFilmCurveMode,
                    onHncsFilmCurveModeChange = onRawHncsFilmCurveModeChange,
                    onRawColorEngineChange = onRawColorEngineChange,
                    onRawToneMappingParametersChange = onRawToneMappingParametersChange,
                    onSpectralFilmSelectionChange = onRawSpectralFilmSelectionChange,
                    onSpectralFilmPrintChange = onRawSpectralFilmPrintChange,
                    fotufilmDocument = rawFotufilmDocument,
                    onFotufilmDocumentChange = onRawFotufilmDocumentChange,
                    inlineEngineOptions = true,
                    showToneMappingControls = true
                )
            }
        }
    }
}

@Composable
private fun M3QuickTileRow(
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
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

@OptIn(ExperimentalLayoutApi::class)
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
    val colorScheme = MaterialTheme.colorScheme

    Column(verticalArrangement = Arrangement.spacedBy(QuickGridGap)) {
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
            enter = expandVertically(M3Motion.defaultSpatial()) + fadeIn(M3Motion.fastEffects()),
            exit = shrinkVertically(M3Motion.defaultSpatial()) + fadeOut(M3Motion.fastEffects())
        ) {
            openSpec?.let { spec ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = M3CameraShapeTokens.QuickSettingCardShape,
                    color = colorScheme.surfaceContainerHighest
                ) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        spec.choices.forEach { choice ->
                            Surface(
                                onClick = {
                                    onToggleExpand(spec.id)
                                    if (!choice.selected) choice.onSelect()
                                },
                                shape = CircleShape,
                                color = if (choice.selected) colorScheme.primary else colorScheme.surfaceContainerHigh,
                                contentColor = if (choice.selected) colorScheme.onPrimary else colorScheme.onSurface
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (choice.selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = choice.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (choice.selected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                }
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
    Surface(
        onClick = onClick,
        enabled = spec.choices.isNotEmpty(),
        modifier = modifier.height(QuickDropdownHeight),
        shape = M3CameraShapeTokens.QuickSettingCardShape,
        color = bgColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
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

    Surface(
        modifier = modifier
            .height(QuickTileHeight)
            .clip(M3CameraShapeTokens.QuickSettingCardShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        shape = M3CameraShapeTokens.QuickSettingCardShape,
        color = bgColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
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
    Surface(
        onClick = onClick,
        modifier = modifier.height(QuickTileHeight),
        shape = M3CameraShapeTokens.QuickSettingCardShape,
        color = bgColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                color = textColor,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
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
}

@Composable
private fun M3FullWidthActionTile(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(QuickTileHeight),
        shape = M3CameraShapeTokens.QuickSettingCardShape,
        color = colorScheme.secondaryContainer,
        contentColor = colorScheme.onSecondaryContainer
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = AppIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun M3CompactSubActionPill(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(14.dp),
        color = colorScheme.surfaceContainerHighest,
        contentColor = colorScheme.onSurface
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
