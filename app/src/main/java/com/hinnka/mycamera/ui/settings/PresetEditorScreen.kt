package com.hinnka.mycamera.ui.settings

import android.widget.Toast
import com.hinnka.mycamera.ui.prefs.preferenceValue
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.ui.components.ColorRecipePanel
import com.hinnka.mycamera.ui.components.LutSelector
import com.hinnka.mycamera.ui.components.CurveChannel
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.DcpManager
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawProfileToneMapMode
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.MeteringSystem
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.SpectralFilmUiInfo
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocumentStorage
import com.hinnka.mycamera.ui.components.FrameSelector
import com.hinnka.mycamera.ui.components.RawBaselineColorCorrectionSelector
import com.hinnka.mycamera.ui.components.LumixPhotoStyleSelector
import com.hinnka.mycamera.ui.components.CanonPictureStyleSelector
import com.hinnka.mycamera.ui.components.CanonExposureCompensationSetting
import com.hinnka.mycamera.ui.components.RawCameraCalibrationSelector
import com.hinnka.mycamera.ui.components.RawDcpSelector
import com.hinnka.mycamera.ui.components.RawEngineToneCurveControls
import com.hinnka.mycamera.ui.components.FotufilmControls
import com.hinnka.mycamera.ui.components.SliderSettingItem
import com.hinnka.mycamera.ui.components.rawDcpLensOptions
import com.hinnka.mycamera.ui.camera.LutEditBottomSheet
import com.hinnka.mycamera.ui.camera.LutEditorTarget
import com.hinnka.mycamera.viewmodel.CameraViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetEditorScreen(
    viewModel: CameraViewModel,
    presetId: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    applyToCameraOnSave: Boolean = true,
    buildUpdatedPreset: (CameraPreset) -> CameraPreset = viewModel::mergeCurrentSettingsIntoPreset,
    onSavedPreset: ((CameraPreset) -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val cameraState by viewModel.state.collectAsState()
    val allPresets by viewModel.allPresets.collectAsState()
    val availableLuts = viewModel.availableLutList
    val availableDcps = viewModel.availableDcps
    val availableFrames = viewModel.availableFrameList
    val context = androidx.compose.ui.platform.LocalContext.current
    val defaultNewPresetName = stringResource(R.string.preset_new_preset_default)

    val storedPreset = allPresets.firstOrNull { it.id == presetId }
    val sourcePreset = if (presetId != null) {
        storedPreset ?: return
    } else {
        remember { viewModel.draftPreset ?: viewModel.prepareCurrentSettingsPresetDraft(defaultNewPresetName) }
    }

    var presetName by remember { mutableStateOf(sourcePreset.name) }
    var professionalModeOnly by remember { mutableStateOf(sourcePreset.professionalModeOnly) }
    var selectedLutId by remember { mutableStateOf(sourcePreset.lutId) }
    var colorRecipe by remember { mutableStateOf(sourcePreset.colorRecipe) }
    var effects by remember { mutableStateOf(sourcePreset.effects) }
    var frameId by remember { mutableStateOf(sourcePreset.frameId) }
    var ultraHdrGainMapEnabled by remember { mutableStateOf(sourcePreset.ultraHdrGainMapEnabled) }

    var rawAdaptiveExposureMode by remember { mutableStateOf(sourcePreset.resolvedRawAdaptiveExposureMode()) }
    var rawAutoExposureEnabled by remember { mutableStateOf(sourcePreset.rawAutoExposureEnabled) }
    var rawMeteringMode by remember { mutableStateOf(sourcePreset.resolvedRawMeteringMode()) }
    var rawDcpId by remember { mutableStateOf(sourcePreset.rawDcpId) }
    var rawCalibrationDcpId by remember { mutableStateOf(sourcePreset.rawCalibrationDcpId) }
    var rawCalibrationDcpIdsByLens by remember { mutableStateOf(sourcePreset.rawCalibrationDcpIdsByLens) }
    var rawMaxSharpening by remember { mutableStateOf(sourcePreset.rawMaxSharpening) }
    var rawMaxNoiseReduction by remember { mutableStateOf(sourcePreset.rawMaxNoiseReduction) }
    var rawMaxChromaNoiseReduction by remember { mutableStateOf(sourcePreset.rawMaxChromaNoiseReduction) }
    var rawExposureCompensation by remember { mutableStateOf(sourcePreset.rawExposureCompensation) }
    var rawHighlightsAdjustment by remember { mutableStateOf(sourcePreset.rawHighlightsAdjustment) }
    var rawShadowsAdjustment by remember { mutableStateOf(sourcePreset.rawShadowsAdjustment) }
    var rawBlackPointCorrection by remember { mutableStateOf(sourcePreset.rawBlackPointCorrection) }
    var rawWhitePointCorrection by remember { mutableStateOf(sourcePreset.rawWhitePointCorrection) }
    var rawHncsFilmCurveMode by remember { mutableStateOf(HncsFilmCurveMode.fromPersistedValue(sourcePreset.rawHncsFilmCurveMode)) }
    var rawHncsColorMatchingEnabled by remember { mutableStateOf(sourcePreset.rawHncsColorMatchingEnabled) }
    var rawLumixColorMatchingEnabled by remember { mutableStateOf(sourcePreset.rawLumixColorMatchingEnabled) }
    var rawEngineToneCurve by remember { mutableStateOf(sourcePreset.rawEngineToneCurve()) }
    var rawRenderingEngine by remember { mutableStateOf(RawRenderingEngine.fromPersistedName(sourcePreset.rawRenderingEngine)) }
    var rawLumixPhotoStyle by remember { mutableStateOf(LumixPhotoStyle.fromPersistedValue(sourcePreset.rawLumixPhotoStyle)) }
    var rawCanonPictureStyle by remember { mutableStateOf(CanonPictureStyle.fromPersistedValue(sourcePreset.rawCanonPictureStyle)) }
    var rawCanonUseR5ColorMatrix by remember { mutableStateOf(sourcePreset.rawCanonUseR5ColorMatrix) }
    var rawLeicaUseM9ColorMatrix by remember { mutableStateOf(sourcePreset.rawLeicaUseM9ColorMatrix) }
    var rawOppoMasterVignetteEnabled by remember { mutableStateOf(sourcePreset.rawOppoMasterVignetteEnabled) }
    var rawCanonExposureCompensationEv by remember { mutableStateOf(sourcePreset.rawCanonExposureCompensationEv) }
    var rawFilmToneMap by remember { mutableStateOf(sourcePreset.rawFilmToneMap) }
    var rawSpectralFilmStock by remember { mutableStateOf(sourcePreset.rawSpectralFilmStock) }
    var rawSpectralFilmPrint by remember { mutableStateOf(sourcePreset.rawSpectralFilmPrint) }
    var rawFotufilmDocument by remember {
        mutableStateOf(
            FotufilmDocumentStorage.decode(sourcePreset.rawFotufilmDocument, "preset ${sourcePreset.id}")
                ?: if (RawRenderingEngine.fromPersistedName(sourcePreset.rawRenderingEngine) == RawRenderingEngine.Fotufilm) {
                    FotufilmDocumentStorage.defaultDocument()
                } else {
                    null
                }
        )
    }

    // 专业模式基准色彩校正
    var rawBaselineLutId by remember { mutableStateOf(sourcePreset.rawBaselineLutId) }

    // 折叠卡片展开控制
    var expandProfessionalSettings by remember { mutableStateOf(false) }
    var baselineRecipeEditLutId by remember { mutableStateOf<String?>(null) }
    var baselineRecipeEditorTarget by remember { mutableStateOf<LutEditorTarget?>(null) }

    val encodedDocument by remember { derivedStateOf { FotufilmDocumentStorage.encode(rawFotufilmDocument) } }
    val editedPreset = sourcePreset.copy(
        name = presetName,
        professionalModeOnly = professionalModeOnly,
        lutId = selectedLutId,
        colorRecipe = colorRecipe,
        effects = effects,
        frameId = frameId,
        ultraHdrGainMapEnabled = ultraHdrGainMapEnabled,
        rawAdaptiveExposureMode = rawAdaptiveExposureMode.persistedValue,
        rawAutoExposureEnabled = rawAutoExposureEnabled,
        rawMeteringMode = rawMeteringMode.name,
        rawDcpId = rawDcpId,
        rawDcpIdsByLens = emptyMap(),
        rawCalibrationDcpId = rawCalibrationDcpId,
        rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
        rawHncsFilmCurveMode = rawHncsFilmCurveMode.persistedValue,
        rawRenderingEngine = rawRenderingEngine.name,
        rawMaxSharpening = rawMaxSharpening,
        rawMaxNoiseReduction = rawMaxNoiseReduction,
        rawMaxChromaNoiseReduction = rawMaxChromaNoiseReduction,
        rawExposureCompensation = rawExposureCompensation,
        rawHighlightsAdjustment = rawHighlightsAdjustment,
        rawShadowsAdjustment = rawShadowsAdjustment,
        rawBlackPointCorrection = rawBlackPointCorrection,
        rawWhitePointCorrection = rawWhitePointCorrection,
        rawFilmToneMap = rawFilmToneMap,
        rawLumixPhotoStyle = rawLumixPhotoStyle.assetName,
        rawCanonPictureStyle = rawCanonPictureStyle.persistedValue,
        rawCanonExposureCompensationEv = rawCanonExposureCompensationEv,
        rawLumixColorMatchingEnabled = rawLumixColorMatchingEnabled,
        rawHncsColorMatchingEnabled = rawHncsColorMatchingEnabled,
        rawCanonUseR5ColorMatrix = rawCanonUseR5ColorMatrix,
        rawLeicaUseM9ColorMatrix = rawLeicaUseM9ColorMatrix,
        rawOppoMasterVignetteEnabled = rawOppoMasterVignetteEnabled,
        rawAgxBlackRelativeExposure = rawEngineToneCurve.agxBlackRelativeExposure,
        rawAgxWhiteRelativeExposure = rawEngineToneCurve.agxWhiteRelativeExposure,
        rawAgxToe = rawEngineToneCurve.agxToe,
        rawAgxShoulder = rawEngineToneCurve.agxShoulder,
        rawFilmicBlackRelativeExposure = rawEngineToneCurve.filmicBlackRelativeExposure,
        rawFilmicWhiteRelativeExposure = rawEngineToneCurve.filmicWhiteRelativeExposure,
        rawSpectralFilmStock = rawSpectralFilmStock,
        rawSpectralFilmPrint = rawSpectralFilmPrint,
        rawFotufilmDocument = encodedDocument,
        rawBaselineLutId = rawBaselineLutId
    )
    val initialForm = remember(sourcePreset) { editedPreset }
    fun applyPresetToForm(target: CameraPreset) {
        presetName = target.name
        professionalModeOnly = target.professionalModeOnly
        selectedLutId = target.lutId
        colorRecipe = target.colorRecipe
        effects = target.effects
        frameId = target.frameId
        ultraHdrGainMapEnabled = target.ultraHdrGainMapEnabled
        rawAdaptiveExposureMode = target.resolvedRawAdaptiveExposureMode()
        rawAutoExposureEnabled = target.rawAutoExposureEnabled
        rawMeteringMode = target.resolvedRawMeteringMode()
        rawDcpId = target.rawDcpId
        rawCalibrationDcpId = target.rawCalibrationDcpId
        rawCalibrationDcpIdsByLens = target.rawCalibrationDcpIdsByLens
        rawMaxSharpening = target.rawMaxSharpening
        rawMaxNoiseReduction = target.rawMaxNoiseReduction
        rawMaxChromaNoiseReduction = target.rawMaxChromaNoiseReduction
        rawExposureCompensation = target.rawExposureCompensation
        rawHighlightsAdjustment = target.rawHighlightsAdjustment
        rawShadowsAdjustment = target.rawShadowsAdjustment
        rawBlackPointCorrection = target.rawBlackPointCorrection
        rawWhitePointCorrection = target.rawWhitePointCorrection
        rawHncsFilmCurveMode = HncsFilmCurveMode.fromPersistedValue(target.rawHncsFilmCurveMode)
        rawHncsColorMatchingEnabled = target.rawHncsColorMatchingEnabled
        rawLumixColorMatchingEnabled = target.rawLumixColorMatchingEnabled
        rawEngineToneCurve = target.rawEngineToneCurve()
        val targetEngine = RawRenderingEngine.fromPersistedName(target.rawRenderingEngine)
        rawRenderingEngine = targetEngine
        rawLumixPhotoStyle = LumixPhotoStyle.fromPersistedValue(target.rawLumixPhotoStyle)
        rawCanonPictureStyle = CanonPictureStyle.fromPersistedValue(target.rawCanonPictureStyle)
        rawCanonUseR5ColorMatrix = target.rawCanonUseR5ColorMatrix
        rawLeicaUseM9ColorMatrix = target.rawLeicaUseM9ColorMatrix
        rawOppoMasterVignetteEnabled = target.rawOppoMasterVignetteEnabled
        rawCanonExposureCompensationEv = target.rawCanonExposureCompensationEv
        rawFilmToneMap = target.rawFilmToneMap
        rawSpectralFilmStock = target.rawSpectralFilmStock
        rawSpectralFilmPrint = target.rawSpectralFilmPrint
        rawFotufilmDocument = FotufilmDocumentStorage.decode(target.rawFotufilmDocument, "preset ${target.id}")
            ?: if (targetEngine == RawRenderingEngine.Fotufilm) {
                FotufilmDocumentStorage.defaultDocument()
            } else {
                null
            }
        rawBaselineLutId = target.rawBaselineLutId
    }
    val closeEditor = {
        viewModel.draftPreset = null
        onBack()
    }
    BackHandler { closeEditor() }
    val onSave = {
        viewModel.savePreset(editedPreset, applyToCamera = applyToCameraOnSave)
        onSavedPreset?.invoke(editedPreset)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        closeEditor()
    }

    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (isM3Style) colorScheme.primary else AccentColor
    val surfaceColor = if (isM3Style) colorScheme.surface else Color(0xFF0A0A0A)
    val topBarColor = if (isM3Style) colorScheme.surface else Color(0xFF0F0F0F)
    val dividerColor = if (isM3Style) colorScheme.outlineVariant.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (presetId != null) stringResource(R.string.preset_editor_title) else stringResource(R.string.preset_new),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = closeEditor) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = Color.White
                        )
                    }
                },
                actions = {
                    if (storedPreset != null && editedPreset != initialForm) {
                        TextButton(onClick = { applyPresetToForm(initialForm) }) {
                            Text(
                                text = stringResource(R.string.preset_revert),
                                color = Color.White.copy(alpha = 0.78f),
                            )
                        }
                    }
                    TextButton(onClick = { onSave() }) {
                        Text(
                            text = stringResource(R.string.preset_save),
                            color = accent,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = topBarColor
                )
            )
        },
        containerColor = surfaceColor,
        modifier = modifier.fillMaxSize()
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SettingsSection(title = stringResource(R.string.preset_name_hint), isExpandable = false) {
                val inputShape = RoundedCornerShape(if (isM3Style) 14.dp else 10.dp)
                val inputBg = if (isM3Style) colorScheme.surfaceContainerHigh else Color.White.copy(alpha = 0.06f)
                val inputBorder = if (isM3Style) colorScheme.outlineVariant.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.12f)
                BasicTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    cursorBrush = SolidColor(accent),
                    decorationBox = { innerTextField ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .background(inputBg, inputShape)
                                .border(1.dp, inputBorder, inputShape)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (presetName.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.preset_name_hint),
                                    color = Color.White.copy(alpha = 0.36f),
                                    fontSize = 15.sp,
                                )
                            }
                            innerTextField()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = dividerColor)
                Spacer(modifier = Modifier.height(6.dp))
                SwitchSettingItem(
                    title = stringResource(R.string.preset_professional_mode_only),
                    checked = professionalModeOnly,
                    onCheckedChange = { professionalModeOnly = it },
                )
                if (presetId != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(color = dividerColor)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                val updated = buildUpdatedPreset(editedPreset)
                                applyPresetToForm(updated)
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                Toast.makeText(
                                    context,
                                    R.string.preset_update_with_current,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isM3Style) colorScheme.primaryContainer else AccentColor.copy(alpha = 0.16f)
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = if (isM3Style) colorScheme.onPrimaryContainer else AccentColor,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.preset_update_with_current),
                                color = accent,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = stringResource(R.string.preset_update_with_current_description),
                                color = Color.White.copy(alpha = 0.56f),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }

            SettingsSection(title = stringResource(R.string.filter), isExpandable = false) {
                LutSelector(
                    availableLuts = availableLuts,
                    currentLutId = selectedLutId ?: "none",
                    thumbnail = null,
                    onLutSelected = { selectedLutId = it },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Column {
                Text(
                    text = stringResource(R.string.edit),
                    color = if (isM3Style) colorScheme.primary else Color.White.copy(alpha = 0.6f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                ColorRecipePanel(
                    currentParams = colorRecipe,
                    onParamChange = { param, value ->
                        colorRecipe = param.setValue(colorRecipe, value)
                    },
                    onParamsChange = { newParams ->
                        colorRecipe = newParams
                    },
                    onRemarksChange = { remarks ->
                        colorRecipe = colorRecipe.copy(remarks = remarks)
                    },
                    onCurveChange = { channel, points ->
                        colorRecipe = when (channel) {
                            CurveChannel.MASTER -> colorRecipe.copy(masterCurvePoints = points)
                            CurveChannel.RED -> colorRecipe.copy(redCurvePoints = points)
                            CurveChannel.GREEN -> colorRecipe.copy(greenCurvePoints = points)
                            CurveChannel.BLUE -> colorRecipe.copy(blueCurvePoints = points)
                        }
                    },
                    hideNonBakeable = true,
                    showLutIntensity = selectedLutId != null && selectedLutId != "none",
                    currentEffects = effects,
                    onEffectsChange = { effects = it },
                    containerShape = RoundedCornerShape(if (isM3Style) 24.dp else 12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SettingsSection(title = stringResource(R.string.settings_section_frame), isExpandable = false) {
                FrameSelector(
                    availableFrames = availableFrames,
                    currentFrameId = frameId,
                    onFrameSelected = { frameId = it },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            SettingsSection(title = "", showTitle = false, isExpandable = false) {
                SwitchSettingItem(
                    title = stringResource(R.string.settings_ultra_hdr_gain_map),
                    checked = ultraHdrGainMapEnabled,
                    onCheckedChange = { ultraHdrGainMapEnabled = it },
                )
            }

            val editBaselineRecipe: (String, LutEditorTarget) -> Unit = { lutId, target ->
                baselineRecipeEditLutId = lutId
                baselineRecipeEditorTarget = target
            }

            if (baselineRecipeEditLutId != null && baselineRecipeEditorTarget != null) {
                LutEditBottomSheet(
                    lutId = baselineRecipeEditLutId!!,
                    editorTarget = baselineRecipeEditorTarget!!,
                    onDismiss = {
                        baselineRecipeEditLutId = null
                        baselineRecipeEditorTarget = null
                    }
                )
            }

            SettingsSection(
                title = stringResource(R.string.settings_section_professional_mode),
                isExpandable = true,
                isExpanded = expandProfessionalSettings,
                onToggleExpand = { expandProfessionalSettings = !expandProfessionalSettings }
            ) {
                QualityLevelSetting(
                    title = stringResource(R.string.settings_raw_adaptive_exposure_mode),
                    description = stringResource(R.string.settings_raw_adaptive_exposure_mode_description),
                    levels = listOf(
                        RawAdaptiveExposureMode.HDR_NET to
                            stringResource(R.string.settings_raw_adaptive_exposure_mode_hdrnet),
                        RawAdaptiveExposureMode.GOOGLE_LTM to
                            stringResource(R.string.settings_raw_adaptive_exposure_mode_google_ltm),
                        RawAdaptiveExposureMode.OFF to stringResource(R.string.video_option_off),
                    ),
                    currentLevel = rawAdaptiveExposureMode,
                    onLevelSelected = { rawAdaptiveExposureMode = it },
                )

                AnimatedVisibility(visible = rawAdaptiveExposureMode == RawAdaptiveExposureMode.OFF) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.05f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_raw_auto_exposure),
                            description = stringResource(R.string.settings_raw_auto_exposure_description),
                            checked = rawAutoExposureEnabled,
                            onCheckedChange = { rawAutoExposureEnabled = it },
                        )
                    }
                }

                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.05f),
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                val meteringLabels = mapOf(
                    MeteringMode.SYSTEM_DEFAULT to stringResource(R.string.metering_system_default),
                    MeteringMode.CENTER_WEIGHTED to stringResource(R.string.metering_center_weighted),
                    MeteringMode.AVERAGE to stringResource(R.string.metering_average),
                    MeteringMode.HIGHLIGHT_PRIORITY to stringResource(R.string.metering_highlight_priority),
                    MeteringMode.SPOT to stringResource(R.string.metering_spot),
                )
                DropdownSettingItem(
                    title = stringResource(R.string.metering_mode),
                    description = stringResource(R.string.settings_raw_metering_mode_description),
                    value = meteringLabels[rawMeteringMode].orEmpty(),
                    options = meteringLabels.values.toList(),
                    isLoading = false,
                    onExpanded = {},
                    onOptionSelected = { selectedLabel ->
                        meteringLabels.entries.firstOrNull { it.value == selectedLabel }
                            ?.key
                            ?.let { rawMeteringMode = it }
                    },
                )

                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.05f),
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_exposure_compensation),
                    value = rawExposureCompensation,
                    valueRange = MeteringSystem.RAW_EXPOSURE_MIN_EV..MeteringSystem.RAW_EXPOSURE_MAX_EV,
                    resetValue = 0f,
                    onValueChange = { rawExposureCompensation = it },
                )

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_highlights_adjustment),
                    value = rawHighlightsAdjustment,
                    valueRange = -1f..1f,
                    resetValue = 0f,
                    onValueChange = { rawHighlightsAdjustment = it },
                )

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_shadows_adjustment),
                    value = rawShadowsAdjustment,
                    valueRange = -1f..1f,
                    resetValue = 0f,
                    onValueChange = { rawShadowsAdjustment = it },
                )

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_blacks_adjustment),
                    value = rawBlackPointCorrection,
                    valueRange = -1f..1f,
                    resetValue = 0f,
                    onValueChange = { rawBlackPointCorrection = it },
                )

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_whites_adjustment),
                    value = rawWhitePointCorrection,
                    valueRange = -1f..1f,
                    resetValue = 0f,
                    onValueChange = { rawWhitePointCorrection = it },
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.05f), modifier = Modifier.padding(vertical = 8.dp))

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_max_default_sharpening),
                    description = stringResource(
                        R.string.settings_raw_max_default_sharpening_description
                    ),
                    value = rawMaxSharpening,
                    valueRange = RawSharpeningDefaults.valueRange,
                    resetValue = RawSharpeningDefaults.DEFAULT_STRENGTH,
                    onValueChange = { rawMaxSharpening = it },
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.05f), modifier = Modifier.padding(vertical = 8.dp))

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_max_default_luma_denoise),
                    description = stringResource(
                        R.string.settings_raw_max_default_luma_denoise_description
                    ),
                    value = rawMaxNoiseReduction,
                    valueRange = DenoiseStrength.valueRange,
                    resetValue = RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
                    onValueChange = { rawMaxNoiseReduction = it },
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.05f), modifier = Modifier.padding(vertical = 8.dp))

                SliderSettingItem(
                    title = stringResource(R.string.settings_raw_max_default_chroma_denoise),
                    description = stringResource(
                        R.string.settings_raw_max_default_chroma_denoise_description
                    ),
                    value = rawMaxChromaNoiseReduction,
                    valueRange = DenoiseStrength.valueRange,
                    resetValue = RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
                    onValueChange = { rawMaxChromaNoiseReduction = it },
                )

                HorizontalDivider(color = Color.White.copy(alpha = 0.05f), modifier = Modifier.padding(vertical = 8.dp))

                val engineNames = RawRenderingEngine.entries.associateWith { engine ->
                    when (engine) {
                        RawRenderingEngine.Standard -> stringResource(R.string.settings_raw_color_engine_adobe_curve)
                        RawRenderingEngine.AgX -> stringResource(R.string.settings_raw_color_engine_agx)
                        RawRenderingEngine.DarktableSigmoid -> stringResource(R.string.settings_raw_color_engine_darktable_sigmoid)
                        RawRenderingEngine.DarktableFilmic -> stringResource(R.string.settings_raw_color_engine_darktable_filmic)
                        RawRenderingEngine.Spektrafilm -> stringResource(R.string.settings_raw_color_engine_spectral_film)
                        RawRenderingEngine.Lumix -> stringResource(R.string.settings_raw_color_engine_lumix)
                        RawRenderingEngine.Canon -> stringResource(R.string.settings_raw_color_engine_canon)
                        RawRenderingEngine.Leica -> stringResource(R.string.settings_raw_color_engine_leica)
                        RawRenderingEngine.OppoMaster -> stringResource(R.string.settings_raw_profile_tone_map_oppo_master)
                        RawRenderingEngine.Fotufilm -> stringResource(R.string.settings_raw_color_engine_fotufilm)
                        RawRenderingEngine.Hncs -> stringResource(
                            R.string.settings_raw_color_engine_hncs
                        )
                    }
                }
                DropdownSettingItem(
                    title = stringResource(R.string.settings_raw_color_engine),
                    value = engineNames[rawRenderingEngine] ?: rawRenderingEngine.name,
                    options = engineNames.values.toList(),
                    isLoading = false,
                    onExpanded = {},
                    onOptionSelected = { selectedName ->
                        engineNames.entries.find { it.value == selectedName }?.key?.let { engine ->
                            rawRenderingEngine = engine
                            if (engine == RawRenderingEngine.Spektrafilm) {
                                if (rawSpectralFilmStock.isNullOrBlank()) rawSpectralFilmStock = "kodak_portra_400"
                                if (rawSpectralFilmPrint.isNullOrBlank()) rawSpectralFilmPrint = "kodak_2383"
                            }
                            if (engine == RawRenderingEngine.Fotufilm && rawFotufilmDocument == null) {
                                rawFotufilmDocument = FotufilmDocumentStorage.defaultDocument()
                            }
                        }
                    }
                )

                AnimatedVisibility(visible = rawRenderingEngine.isHncs) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_raw_camera_color_matching),
                            description = stringResource(R.string.settings_raw_camera_color_matching_description),
                            checked = rawHncsColorMatchingEnabled,
                            onCheckedChange = { rawHncsColorMatchingEnabled = it },
                        )
                        val filmCurveLabels = mapOf(
                            HncsFilmCurveMode.Standard to stringResource(R.string.settings_raw_hncs_film_curve_standard),
                            HncsFilmCurveMode.Reproduction to stringResource(R.string.settings_raw_hncs_film_curve_reproduction),
                        )
                        DropdownSettingItem(
                            title = stringResource(R.string.settings_raw_hncs_film_curve),
                            description = stringResource(R.string.settings_raw_hncs_film_curve_description),
                            value = filmCurveLabels[rawHncsFilmCurveMode].orEmpty(),
                            options = filmCurveLabels.values.toList(),
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { selectedLabel ->
                                filmCurveLabels.entries.firstOrNull { it.value == selectedLabel }
                                    ?.key
                                    ?.let { rawHncsFilmCurveMode = it }
                            },
                        )
                    }
                }

                AnimatedVisibility(visible = rawRenderingEngine.isLumix) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LumixPhotoStyleSelector(
                            selectedStyle = rawLumixPhotoStyle,
                            onSelectStyle = { rawLumixPhotoStyle = it },
                        )
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_raw_camera_color_matching),
                            description = stringResource(R.string.settings_raw_camera_color_matching_description),
                            checked = rawLumixColorMatchingEnabled,
                            onCheckedChange = { rawLumixColorMatchingEnabled = it },
                        )
                    }
                }

                AnimatedVisibility(
                    visible = rawRenderingEngine == RawRenderingEngine.AgX ||
                        rawRenderingEngine == RawRenderingEngine.DarktableFilmic
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        RawEngineToneCurveControls(
                            rawRenderingEngine = rawRenderingEngine,
                            params = rawEngineToneCurve,
                            onParamsChange = { rawEngineToneCurve = it.engineToneCurve() },
                        )
                    }
                }

                AnimatedVisibility(visible = rawRenderingEngine.isCanon) {
                    val matrixLabels = mapOf(
                        false to stringResource(R.string.settings_raw_canon_color_matrix_device),
                        true to stringResource(R.string.settings_raw_canon_color_matrix_r5),
                    )
                    DropdownSettingItem(
                        title = stringResource(R.string.settings_raw_canon_color_matrix),
                        description = stringResource(R.string.settings_raw_canon_color_matrix_description),
                        value = matrixLabels.getValue(rawCanonUseR5ColorMatrix),
                        options = matrixLabels.values.toList(),
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selectedLabel ->
                            rawCanonUseR5ColorMatrix = matrixLabels.entries
                                .first { it.value == selectedLabel }.key
                        },
                    )
                }

                AnimatedVisibility(visible = rawRenderingEngine.isLeica) {
                    val matrixLabels = mapOf(
                        false to stringResource(R.string.settings_raw_leica_color_matrix_device),
                        true to stringResource(R.string.settings_raw_leica_color_matrix_m9),
                    )
                    DropdownSettingItem(
                        title = stringResource(R.string.settings_raw_leica_color_matrix),
                        description = stringResource(R.string.settings_raw_leica_color_matrix_description),
                        value = matrixLabels.getValue(rawLeicaUseM9ColorMatrix),
                        options = matrixLabels.values.toList(),
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selectedLabel ->
                            rawLeicaUseM9ColorMatrix = matrixLabels.entries
                                .first { it.value == selectedLabel }.key
                        },
                    )
                }

                AnimatedVisibility(visible = rawRenderingEngine.isOppoMaster) {
                    SwitchSettingItem(
                        title = stringResource(R.string.settings_raw_oppo_master_vignette),
                        description = stringResource(R.string.settings_raw_oppo_master_vignette_description),
                        checked = rawOppoMasterVignetteEnabled,
                        onCheckedChange = { rawOppoMasterVignetteEnabled = it },
                    )
                }

                AnimatedVisibility(visible = rawRenderingEngine.isCanon) {
                    Column {
                        CanonPictureStyleSelector(
                            selectedStyle = rawCanonPictureStyle,
                            onSelectStyle = { rawCanonPictureStyle = it },
                        )
                        CanonExposureCompensationSetting(
                            value = rawCanonExposureCompensationEv,
                            onValueChange = { rawCanonExposureCompensationEv = it },
                        )
                    }
                }

                AnimatedVisibility(visible = rawRenderingEngine == RawRenderingEngine.Standard) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.05f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        val effectivePresetProfileId = rawDcpId ?: when {
                            rawFilmToneMap -> DcpManager.BUILTIN_PROFILE_FILM
                            else -> DcpManager.DEFAULT_PROFILE_ID
                        }
                        val presetProfileTakesOverCalibration =
                            availableDcps.firstOrNull { it.id == effectivePresetProfileId }?.takesOverCameraCalibration == true

                        RawCameraCalibrationSelector(
                            selectedCalibrationDcpId = rawCalibrationDcpId,
                            rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
                            lensOptions = rawDcpLensOptions(cameraState.availableCameras),
                            availableDcps = availableDcps,
                            isTakenOverByProfile = presetProfileTakesOverCalibration,
                            onSelectCalibrationDcp = { rawCalibrationDcpId = it },
                            onRawCalibrationDcpIdsByLensChange = { rawCalibrationDcpIdsByLens = it },
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        RawDcpSelector(
                            selectedDcpId = effectivePresetProfileId,
                            availableDcps = availableDcps,
                            onSelectDcp = { selectedId ->
                                rawDcpId = selectedId
                                rawFilmToneMap = false
                            },
                        )
                    }
                }

                AnimatedVisibility(visible = rawRenderingEngine == RawRenderingEngine.Spektrafilm) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val currentStockLabel = SpectralFilmUiInfo.getFilmDisplayName(rawSpectralFilmStock ?: "kodak_portra_400")
                        val stockMap = SpectralFilmUiInfo.availableFilms.associateWith { SpectralFilmUiInfo.getFilmDisplayName(it) }
                        DropdownSettingItem(
                            title = stringResource(R.string.settings_negative_film),
                            value = currentStockLabel,
                            options = stockMap.values.toList(),
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { selectedName ->
                                val matchedKey = stockMap.entries.find { it.value == selectedName }?.key
                                if (matchedKey != null) {
                                    rawSpectralFilmStock = matchedKey
                                }
                            }
                        )

                        AnimatedVisibility(visible = !SpectralFilmUiInfo.isPositiveFilm(rawSpectralFilmStock)) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                HorizontalDivider(color = Color.White.copy(alpha = 0.05f), modifier = Modifier.padding(vertical = 8.dp))

                                val currentPrintLabel = SpectralFilmUiInfo.getPrintDisplayName(rawSpectralFilmPrint ?: "kodak_2383")
                                val printMap = SpectralFilmUiInfo.availablePrints.associateWith { SpectralFilmUiInfo.getPrintDisplayName(it) }
                                DropdownSettingItem(
                                    title = stringResource(R.string.settings_print_paper),
                                    value = currentPrintLabel,
                                    options = printMap.values.toList(),
                                    isLoading = false,
                                    onExpanded = {},
                                    onOptionSelected = { selectedName ->
                                        val matchedKey = printMap.entries.find { it.value == selectedName }?.key
                                        if (matchedKey != null) {
                                            rawSpectralFilmPrint = matchedKey
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = rawRenderingEngine.isFotufilm) {
                    rawFotufilmDocument?.let { document ->
                        FotufilmControls(
                            document = document,
                            onDocumentChange = { rawFotufilmDocument = it },
                            onAdjustmentStart = {},
                            onAdjustmentEnd = {},
                        )
                    }
                }

                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.05f),
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Text(
                    text = stringResource(R.string.lut_selector_baseline_tab),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                RawBaselineColorCorrectionSelector(
                    title = stringResource(R.string.settings_baseline_raw_title),
                    selectedLutId = rawBaselineLutId,
                    availableLuts = availableLuts,
                    thumbnail = null,
                    onSelectLut = { rawBaselineLutId = it },
                    onEditRecipe = { editBaselineRecipe(it, LutEditorTarget.BASELINE_RAW) }
                )
            }
        }
    }
}

@Composable
fun borderStroke(width: androidx.compose.ui.unit.Dp, color: Color) =
    androidx.compose.foundation.BorderStroke(width, color)
