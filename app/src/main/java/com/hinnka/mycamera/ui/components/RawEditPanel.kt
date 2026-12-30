package com.hinnka.mycamera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import android.graphics.Bitmap
import com.hinnka.mycamera.camera.MeteringMode
import android.hardware.camera2.CameraCharacteristics
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.lut.LutInfo
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.DcpManager
import com.hinnka.mycamera.raw.DcpProfileGroup
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.ui.camera.MonochromeOpticalFilterSelector
import com.hinnka.mycamera.ui.camera.MonochromeToneStyleSelector
import com.hinnka.mycamera.raw.MeteringSystem
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawProcessingPreferences.DROMode
import com.hinnka.mycamera.raw.RawProfileToneMapMode
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import com.hinnka.mycamera.raw.RawNoiseProfileInfo
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.SpectralFilmUiInfo
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import kotlin.math.roundToInt
import com.hinnka.mycamera.ui.icons.AppIcons

enum class RawEditPanelContentMode {
    FULL,
    QUICK,
}

data class RawEmbeddedDngProfileOption(
    val id: String,
    val name: String,
    val hasProfileGainTableMap: Boolean,
)

data class RawDcpLensOption(
    val id: String,
    val label: String
)

@Composable
fun rawDcpLensOptions(cameras: List<CameraInfo>): List<RawDcpLensOption> {
    return cameras.map { camera ->
        val prefix = when (camera.lensFacing) {
            CameraCharacteristics.LENS_FACING_BACK -> stringResource(R.string.rear_camera)
            CameraCharacteristics.LENS_FACING_FRONT -> stringResource(R.string.front_camera)
            else -> stringResource(R.string.camera)
        }
        val focalLength = if (camera.focalLength35mmEquivalent > 0) {
            stringResource(R.string.settings_isz_lens_focal_length, camera.focalLength35mmEquivalent.roundToInt())
        } else {
            stringResource(R.string.settings_isz_lens_unknown_focal_length)
        }
        RawDcpLensOption(
            id = camera.cameraId,
            label = stringResource(R.string.settings_isz_lens_label, prefix, camera.cameraId, focalLength)
        )
    }
}

@Composable
fun RawEditPanel(
    selectedDcpId: String?,
    selectedCalibrationDcpId: String? = null,
    rawCalibrationDcpIdsByLens: Map<String, String?> = emptyMap(),
    dcpLensOptions: List<RawDcpLensOption> = emptyList(),
    availableDcps: List<DcpInfo>,
    selectedBaselineLutId: String?,
    onSelectBaselineLut: (String?) -> Unit,
    onEditBaselineRecipe: (String) -> Unit,
    availableLuts: List<LutInfo>,
    thumbnail: Bitmap?,
    rawExposureCompensation: Float,
    rawHighlightsAdjustment: Float,
    rawShadowsAdjustment: Float,
    rawBlackPointCorrection: Float,
    rawWhitePointCorrection: Float,
    rawBlackLevelMode: String = RawCfaCorrection.MODE_DEFAULT,
    rawCustomBlackLevel: Float = 0f,
    rawWhiteLevelMode: String = RawWhiteLevelCorrection.MODE_DEFAULT,
    rawCustomWhiteLevel: Float = 0f,
    rawCfaCorrectionMode: String = RawCfaCorrection.MODE_DEFAULT,
    rawRenderingEngine: RawRenderingEngine,
    rawToneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
    spectralFilmSelection: SpectralFilmSelection?,
    spectralFilmPrint: String?,
    onSelectDcp: (String?) -> Unit,
    onSelectCalibrationDcp: ((String?) -> Unit)? = null,
    onRawCalibrationDcpIdsByLensChange: ((Map<String, String?>) -> Unit)? = null,
    onImportDcp: ((DcpRole) -> Unit)?,
    onDeleteDcp: ((DcpInfo) -> Unit)?,
    onRawExposureCompensationChange: (Float) -> Unit,
    onRawHighlightsAdjustmentChange: (Float) -> Unit,
    onRawShadowsAdjustmentChange: (Float) -> Unit,
    onRawBlackPointCorrectionChange: (Float) -> Unit,
    onRawWhitePointCorrectionChange: (Float) -> Unit,
    onRawBlackLevelModeChange: (String) -> Unit = {},
    onRawCustomBlackLevelChange: (Float) -> Unit = {},
    onRawWhiteLevelModeChange: (String) -> Unit = {},
    onRawCustomWhiteLevelChange: (Float) -> Unit = {},
    onRawCfaCorrectionModeChange: (String) -> Unit = {},
    onRawColorEngineChange: (RawRenderingEngine) -> Unit,
    onRawToneMappingParametersChange: (RawToneMappingParameters) -> Unit = {},
    embeddedDngProfiles: List<RawEmbeddedDngProfileOption> = emptyList(),
    selectedEmbeddedDngProfileId: String? = null,
    onSelectEmbeddedDngProfile: ((RawEmbeddedDngProfileOption) -> Unit)? = null,
    onSpectralFilmSelectionChange: (SpectralFilmSelection?) -> Unit,
    onSpectralFilmPrintChange: (String?) -> Unit,
    onAdjustmentStart: () -> Unit,
    onAdjustmentEnd: () -> Unit,
    fotufilmDocument: FotufilmDocument? = null,
    onFotufilmDocumentChange: (FotufilmDocument) -> Unit = {},
    onRawExposureCompensationReset: ((Float) -> Unit)? = null,
    onOpenBaselineLutSheet: (() -> Unit)? = null,
    showAdaptiveExposureControl: Boolean = false,
    rawAdaptiveExposureMode: RawAdaptiveExposureMode = RawAdaptiveExposureMode.DEFAULT,
    onRawAdaptiveExposureModeChange: (RawAdaptiveExposureMode) -> Unit = {},
    rawAutoExposureEnabled: Boolean = false,
    onRawAutoExposureChange: (Boolean) -> Unit = {},
    rawMeteringMode: MeteringMode = MeteringMode.SYSTEM_DEFAULT,
    onRawMeteringModeChange: (MeteringMode) -> Unit = {},
    showDngMetadataControls: Boolean = false,
    contentMode: RawEditPanelContentMode = RawEditPanelContentMode.FULL,
    hncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
    onHncsFilmCurveModeChange: (HncsFilmCurveMode) -> Unit = {},
    compactLayout: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        if (showAdaptiveExposureControl) {
            if (!rawToneMappingParameters.monochromeMode) {
                val modeOptions = listOf(
                    RawAdaptiveExposureMode.HDR_NET.persistedValue to
                        stringResource(R.string.settings_raw_adaptive_exposure_mode_hdrnet),
                    RawAdaptiveExposureMode.GOOGLE_LTM.persistedValue to
                        stringResource(R.string.settings_raw_adaptive_exposure_mode_google_ltm),
                    RawAdaptiveExposureMode.OFF.persistedValue to
                        stringResource(R.string.video_option_off),
                )
                RawChoiceSetting(
                    title = stringResource(R.string.settings_raw_adaptive_exposure_mode),
                    description = stringResource(R.string.settings_raw_adaptive_exposure_mode_description),
                    levels = modeOptions,
                    currentLevel = rawAdaptiveExposureMode.persistedValue,
                    onLevelSelected = { selected ->
                        onRawAdaptiveExposureModeChange(
                            RawAdaptiveExposureMode.fromPersistedValue(selected)
                        )
                    },
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
            if (rawToneMappingParameters.monochromeMode || rawAdaptiveExposureMode == RawAdaptiveExposureMode.OFF) {
                RawSwitchSettingItem(
                    title = stringResource(R.string.settings_raw_auto_exposure),
                    description = stringResource(R.string.settings_raw_auto_exposure_description),
                    checked = rawAutoExposureEnabled,
                    onCheckedChange = onRawAutoExposureChange,
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
            val showMeteringMode = if (rawToneMappingParameters.monochromeMode) {
                rawAutoExposureEnabled
            } else {
                rawAdaptiveExposureMode != RawAdaptiveExposureMode.OFF || rawAutoExposureEnabled
            }
            if (showMeteringMode) {
                val meteringOptions = listOf(
                    MeteringMode.SYSTEM_DEFAULT.name to stringResource(R.string.metering_system_default),
                    MeteringMode.CENTER_WEIGHTED.name to stringResource(R.string.metering_center_weighted),
                    MeteringMode.AVERAGE.name to stringResource(R.string.metering_average),
                    MeteringMode.HIGHLIGHT_PRIORITY.name to stringResource(R.string.metering_highlight_priority),
                    MeteringMode.SPOT.name to stringResource(R.string.metering_spot),
                )
                RawChoiceSetting(
                    title = stringResource(R.string.metering_mode),
                    description = stringResource(R.string.settings_raw_metering_mode_description),
                    levels = meteringOptions,
                    currentLevel = rawMeteringMode.name,
                    onLevelSelected = { selected ->
                        runCatching { MeteringMode.valueOf(selected) }
                            .getOrNull()
                            ?.let(onRawMeteringModeChange)
                    },
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        if (rawToneMappingParameters.monochromeMode) {
            MonochromeToneStyleSelector(
                selectedStyle = rawToneMappingParameters.monochromeToneStyle,
                onStyleSelected = { style ->
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.withMonochromeToneStyle(style),
                    )
                },
                showHeader = true,
            )
            Spacer(modifier = Modifier.height(14.dp))
            MonochromeOpticalFilterSelector(
                selectedFilter = rawToneMappingParameters.monochromeFilter,
                onFilterSelected = { filter ->
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.withMonochromeFilter(filter),
                    )
                },
                showHeader = true,
            )
            Spacer(modifier = Modifier.height(12.dp))
        } else {
        RawRenderingEngineSettingsPanel(
            selectedDcpId = selectedDcpId,
            selectedCalibrationDcpId = selectedCalibrationDcpId,
            rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
            dcpLensOptions = dcpLensOptions,
            availableDcps = availableDcps,
            rawRenderingEngine = rawRenderingEngine,
            rawExposureCompensation = rawExposureCompensation,
            rawToneMappingParameters = rawToneMappingParameters,
            spectralFilmSelection = spectralFilmSelection,
            spectralFilmPrint = spectralFilmPrint,
            onSelectDcp = onSelectDcp,
            onSelectCalibrationDcp = onSelectCalibrationDcp,
            onRawCalibrationDcpIdsByLensChange = onRawCalibrationDcpIdsByLensChange,
            onImportDcp = onImportDcp,
            onDeleteDcp = onDeleteDcp,
            onRawColorEngineChange = onRawColorEngineChange,
            onRawToneMappingParametersChange = onRawToneMappingParametersChange,
            embeddedDngProfiles = embeddedDngProfiles,
            selectedEmbeddedDngProfileId = selectedEmbeddedDngProfileId,
            onSelectEmbeddedDngProfile = onSelectEmbeddedDngProfile,
            onSpectralFilmSelectionChange = onSpectralFilmSelectionChange,
            onSpectralFilmPrintChange = onSpectralFilmPrintChange,
            fotufilmDocument = fotufilmDocument,
            onFotufilmDocumentChange = onFotufilmDocumentChange,
            hncsFilmCurveMode = hncsFilmCurveMode,
            onHncsFilmCurveModeChange = onHncsFilmCurveModeChange,
            onAdjustmentStart = onAdjustmentStart,
            onAdjustmentEnd = onAdjustmentEnd,
            inlineEngineOptions = false,
            showToneMappingControls = contentMode != RawEditPanelContentMode.QUICK,
        )
        }

        if (contentMode == RawEditPanelContentMode.FULL) {
            var lightAdjustmentsExpanded by remember { mutableStateOf(false) }
            if (compactLayout) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) {
                            lightAdjustmentsExpanded = !lightAdjustmentsExpanded
                        }
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.recipe_tab_light), color = Color.White, fontSize = 16.sp)
                    Icon(
                        imageVector = if (lightAdjustmentsExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.6f),
                    )
                }
            }
            if (!compactLayout || lightAdjustmentsExpanded) {
                RawLightAdjustmentSliders(
                    rawExposureCompensation = rawExposureCompensation,
                    rawHighlightsAdjustment = rawHighlightsAdjustment,
                    rawShadowsAdjustment = rawShadowsAdjustment,
                    rawBlackPointCorrection = rawBlackPointCorrection,
                    rawWhitePointCorrection = rawWhitePointCorrection,
                    onRawExposureCompensationChange = onRawExposureCompensationChange,
                    onRawHighlightsAdjustmentChange = onRawHighlightsAdjustmentChange,
                    onRawShadowsAdjustmentChange = onRawShadowsAdjustmentChange,
                    onRawBlackPointCorrectionChange = onRawBlackPointCorrectionChange,
                    onRawWhitePointCorrectionChange = onRawWhitePointCorrectionChange,
                    onAdjustmentStart = onAdjustmentStart,
                    onAdjustmentEnd = onAdjustmentEnd,
                    onRawExposureCompensationReset = onRawExposureCompensationReset,
                )
            }
            if (showDngMetadataControls) {
                RawDngMetadataCorrectionSettings(
                    rawBlackLevelMode = rawBlackLevelMode,
                    rawCustomBlackLevel = rawCustomBlackLevel,
                    rawWhiteLevelMode = rawWhiteLevelMode,
                    rawCustomWhiteLevel = rawCustomWhiteLevel,
                    rawCfaCorrectionMode = rawCfaCorrectionMode,
                    onRawBlackLevelModeChange = onRawBlackLevelModeChange,
                    onRawCustomBlackLevelChange = onRawCustomBlackLevelChange,
                    onRawWhiteLevelModeChange = onRawWhiteLevelModeChange,
                    onRawCustomWhiteLevelChange = onRawCustomWhiteLevelChange,
                    onRawCfaCorrectionModeChange = onRawCfaCorrectionModeChange,
                    useDropdowns = compactLayout,
                )
            }
        }

        RawBaselineColorCorrectionSelector(
            selectedLutId = selectedBaselineLutId,
            availableLuts = availableLuts,
            thumbnail = thumbnail,
            onSelectLut = onSelectBaselineLut,
            onEditRecipe = onEditBaselineRecipe,
            onOpenSheet = onOpenBaselineLutSheet
        )
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
internal fun RawLightAdjustmentSliders(
    rawExposureCompensation: Float,
    rawHighlightsAdjustment: Float,
    rawShadowsAdjustment: Float,
    rawBlackPointCorrection: Float,
    rawWhitePointCorrection: Float,
    onRawExposureCompensationChange: (Float) -> Unit,
    onRawHighlightsAdjustmentChange: (Float) -> Unit,
    onRawShadowsAdjustmentChange: (Float) -> Unit,
    onRawBlackPointCorrectionChange: (Float) -> Unit,
    onRawWhitePointCorrectionChange: (Float) -> Unit,
    onAdjustmentStart: () -> Unit,
    onAdjustmentEnd: () -> Unit,
    onRawExposureCompensationReset: ((Float) -> Unit)? = null,
) {
    SliderSettingItem(
        title = stringResource(R.string.settings_raw_exposure_compensation),
        value = rawExposureCompensation,
        valueRange = MeteringSystem.RAW_EXPOSURE_MIN_EV..MeteringSystem.RAW_EXPOSURE_MAX_EV,
        resetValue = 0f,
        onResetValue = onRawExposureCompensationReset,
        onValueChange = {
            onAdjustmentStart()
            onRawExposureCompensationChange(it)
        },
        onValueChangeFinished = onAdjustmentEnd,
    )
    SliderSettingItem(
        title = stringResource(R.string.settings_raw_highlights_adjustment),
        value = rawHighlightsAdjustment,
        valueRange = -1f..1f,
        resetValue = 0f,
        onValueChange = {
            onAdjustmentStart()
            onRawHighlightsAdjustmentChange(it)
        },
        onValueChangeFinished = onAdjustmentEnd,
    )
    SliderSettingItem(
        title = stringResource(R.string.settings_raw_shadows_adjustment),
        value = rawShadowsAdjustment,
        valueRange = -1f..1f,
        resetValue = 0f,
        onValueChange = {
            onAdjustmentStart()
            onRawShadowsAdjustmentChange(it)
        },
        onValueChangeFinished = onAdjustmentEnd,
    )
    SliderSettingItem(
        title = stringResource(R.string.settings_raw_blacks_adjustment),
        value = rawBlackPointCorrection,
        valueRange = -1f..1f,
        resetValue = 0f,
        onValueChange = {
            onAdjustmentStart()
            onRawBlackPointCorrectionChange(it)
        },
        onValueChangeFinished = onAdjustmentEnd,
    )
    SliderSettingItem(
        title = stringResource(R.string.settings_raw_whites_adjustment),
        value = rawWhitePointCorrection,
        valueRange = -1f..1f,
        resetValue = 0f,
        onValueChange = {
            onAdjustmentStart()
            onRawWhitePointCorrectionChange(it)
        },
        onValueChangeFinished = onAdjustmentEnd,
    )
}
