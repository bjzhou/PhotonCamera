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

@Composable
fun RawRenderingEngineSettingsPanel(
    selectedDcpId: String?,
    selectedCalibrationDcpId: String? = null,
    rawCalibrationDcpIdsByLens: Map<String, String?> = emptyMap(),
    dcpLensOptions: List<RawDcpLensOption> = emptyList(),
    availableDcps: List<DcpInfo>,
    rawRenderingEngine: RawRenderingEngine,
    rawExposureCompensation: Float,
    rawToneMappingParameters: RawToneMappingParameters,
    spectralFilmSelection: SpectralFilmSelection?,
    spectralFilmPrint: String?,
    onSelectDcp: (String?) -> Unit,
    onSelectCalibrationDcp: ((String?) -> Unit)? = null,
    onRawCalibrationDcpIdsByLensChange: ((Map<String, String?>) -> Unit)? = null,
    onImportDcp: ((DcpRole) -> Unit)?,
    onDeleteDcp: ((DcpInfo) -> Unit)?,
    onRawColorEngineChange: (RawRenderingEngine) -> Unit,
    onRawToneMappingParametersChange: (RawToneMappingParameters) -> Unit,
    embeddedDngProfiles: List<RawEmbeddedDngProfileOption> = emptyList(),
    selectedEmbeddedDngProfileId: String? = null,
    onSelectEmbeddedDngProfile: ((RawEmbeddedDngProfileOption) -> Unit)? = null,
    onSpectralFilmSelectionChange: (SpectralFilmSelection?) -> Unit,
    onSpectralFilmPrintChange: (String?) -> Unit,
    fotufilmDocument: FotufilmDocument? = null,
    onFotufilmDocumentChange: (FotufilmDocument) -> Unit = {},
    hncsFilmCurveMode: HncsFilmCurveMode = HncsFilmCurveMode.Standard,
    onHncsFilmCurveModeChange: (HncsFilmCurveMode) -> Unit = {},
    onAdjustmentStart: () -> Unit = {},
    onAdjustmentEnd: () -> Unit = {},
    inlineEngineOptions: Boolean = false,
    showToneMappingControls: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val filmLutSettings = filmLutGenerationSettings(
        engine = rawRenderingEngine,
        exposureEv = rawExposureCompensation,
        tone = rawToneMappingParameters,
        spectralFilmSelection = spectralFilmSelection,
        spectralFilmPrint = spectralFilmPrint,
        fotufilmDocument = fotufilmDocument,
    )
    Column(modifier = modifier.fillMaxWidth()) {
        RawRenderingEngineSelector(
            selectedEngine = rawRenderingEngine,
            onSelectEngine = onRawColorEngineChange,
            inlineOptions = inlineEngineOptions,
        )
        Spacer(modifier = Modifier.height(16.dp))

        if (rawRenderingEngine.isHncs) {
            RawSwitchSettingItem(
                title = stringResource(R.string.settings_raw_camera_color_matching),
                description = stringResource(R.string.settings_raw_camera_color_matching_description),
                checked = rawToneMappingParameters.hncsColorMatchingEnabled,
                onCheckedChange = { enabled ->
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.copy(hncsColorMatchingEnabled = enabled)
                    )
                    onAdjustmentEnd()
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
            RawChoiceSetting(
                title = stringResource(R.string.settings_raw_hncs_film_curve),
                description = stringResource(R.string.settings_raw_hncs_film_curve_description),
                levels = listOf(
                    HncsFilmCurveMode.Standard.persistedValue to
                        stringResource(R.string.settings_raw_hncs_film_curve_standard),
                    HncsFilmCurveMode.Reproduction.persistedValue to
                        stringResource(R.string.settings_raw_hncs_film_curve_reproduction),
                ),
                currentLevel = hncsFilmCurveMode.persistedValue,
                onLevelSelected = { persistedValue ->
                    onHncsFilmCurveModeChange(
                        HncsFilmCurveMode.fromPersistedValue(persistedValue)
                    )
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (rawRenderingEngine.isLumix) {
            LumixPhotoStyleSelector(
                selectedStyle = rawToneMappingParameters.lumixPhotoStyle,
                onSelectStyle = {
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(rawToneMappingParameters.copy(lumixPhotoStyle = it))
                    onAdjustmentEnd()
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
            RawSwitchSettingItem(
                title = stringResource(R.string.settings_raw_camera_color_matching),
                description = stringResource(R.string.settings_raw_camera_color_matching_description),
                checked = rawToneMappingParameters.lumixColorMatchingEnabled,
                onCheckedChange = { enabled ->
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.copy(lumixColorMatchingEnabled = enabled)
                    )
                    onAdjustmentEnd()
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (rawRenderingEngine.isCanon) {
            CanonPictureStyleSelector(
                selectedStyle = rawToneMappingParameters.canonPictureStyle,
                onSelectStyle = {
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(rawToneMappingParameters.copy(canonPictureStyle = it))
                    onAdjustmentEnd()
                },
            )
            CanonExposureCompensationSetting(
                value = rawToneMappingParameters.canonExposureCompensationEv,
                onValueChange = {
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(rawToneMappingParameters.copy(canonExposureCompensationEv = it))
                },
                onValueChangeFinished = onAdjustmentEnd,
            )
            Spacer(modifier = Modifier.height(16.dp))
            RawChoiceSetting(
                title = stringResource(R.string.settings_raw_canon_color_matrix),
                description = stringResource(R.string.settings_raw_canon_color_matrix_description),
                levels = listOf(
                    "device" to stringResource(R.string.settings_raw_canon_color_matrix_device),
                    "r5" to stringResource(R.string.settings_raw_canon_color_matrix_r5),
                ),
                currentLevel = if (rawToneMappingParameters.canonUseR5ColorMatrix) "r5" else "device",
                onLevelSelected = { source ->
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.copy(canonUseR5ColorMatrix = source == "r5")
                    )
                    onAdjustmentEnd()
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (rawRenderingEngine.isLeica) {
            RawChoiceSetting(
                title = stringResource(R.string.settings_raw_leica_color_matrix),
                description = stringResource(R.string.settings_raw_leica_color_matrix_description),
                levels = listOf(
                    "device" to stringResource(R.string.settings_raw_leica_color_matrix_device),
                    "m9" to stringResource(R.string.settings_raw_leica_color_matrix_m9),
                ),
                currentLevel = if (rawToneMappingParameters.leicaUseM9ColorMatrix) "m9" else "device",
                onLevelSelected = { source ->
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.copy(leicaUseM9ColorMatrix = source == "m9")
                    )
                    onAdjustmentEnd()
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (rawRenderingEngine.isOppoMaster) {
            RawSwitchSettingItem(
                title = stringResource(R.string.settings_raw_oppo_master_vignette),
                description = stringResource(R.string.settings_raw_oppo_master_vignette_description),
                checked = rawToneMappingParameters.oppoMasterVignetteEnabled,
                onCheckedChange = { enabled ->
                    onAdjustmentStart()
                    onRawToneMappingParametersChange(
                        rawToneMappingParameters.copy(oppoMasterVignetteEnabled = enabled)
                    )
                    onAdjustmentEnd()
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (rawRenderingEngine == RawRenderingEngine.Standard) {
            val normalizedTone = rawToneMappingParameters.normalized()
            val activeEmbeddedProfile = if (selectedDcpId == null &&
                normalizedTone.profileToneMapMode == RawProfileToneMapMode.Profile
            ) {
                embeddedDngProfiles.firstOrNull { it.id == selectedEmbeddedDngProfileId }
            } else {
                null
            }
            val effectiveSelectedProfileId = if (activeEmbeddedProfile != null) {
                null
            } else {
                DcpManager.resolveEffectiveProfileId(selectedDcpId, normalizedTone)
                    ?: DcpManager.DEFAULT_PROFILE_ID
            }
            val selectedProfileTakesOverCalibration = activeEmbeddedProfile != null ||
                availableDcps.firstOrNull { it.id == effectiveSelectedProfileId }?.takesOverCameraCalibration == true

            if (onSelectCalibrationDcp != null) {
                RawCameraCalibrationSelector(
                    selectedCalibrationDcpId = selectedCalibrationDcpId,
                    rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
                    lensOptions = dcpLensOptions,
                    availableDcps = availableDcps,
                    isTakenOverByProfile = selectedProfileTakesOverCalibration,
                    onSelectCalibrationDcp = onSelectCalibrationDcp,
                    onRawCalibrationDcpIdsByLensChange = onRawCalibrationDcpIdsByLensChange,
                    onImportDcp = onImportDcp?.let { importHandler ->
                        { importHandler(DcpRole.CAMERA_CALIBRATION) }
                    },
                    onDeleteDcp = onDeleteDcp,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }

            RawDcpSelector(
                selectedDcpId = selectedDcpId,
                availableDcps = availableDcps,
                onSelectDcp = onSelectDcp,
                onImportDcp = onImportDcp?.let { importHandler ->
                    { importHandler(DcpRole.PROFILE) }
                },
                onDeleteDcp = onDeleteDcp,
                embeddedDngProfiles = embeddedDngProfiles,
                selectedEmbeddedDngProfileId = selectedEmbeddedDngProfileId,
                onSelectEmbeddedDngProfile = onSelectEmbeddedDngProfile,
                toneMappingParameters = normalizedTone,
                onToneMappingParametersChange = onRawToneMappingParametersChange,
                onAdjustmentEnd = onAdjustmentEnd,
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (rawRenderingEngine == RawRenderingEngine.Spektrafilm) {
            val isPositiveFilm = SpectralFilmUiInfo.isPositiveFilm(spectralFilmSelection?.id)
            RawSpectralFilmSelector(
                selectedFilm = spectralFilmSelection?.id,
                onSelectFilm = { film ->
                    onSpectralFilmSelectionChange(film?.let(::SpectralFilmSelection))
                },
            )
            Spacer(modifier = Modifier.height(16.dp))
            if (!isPositiveFilm && spectralFilmSelection != null) {
                SwitchSettingItem(
                    title = stringResource(R.string.spektrafilm_scan_film),
                    description = stringResource(R.string.spektrafilm_scan_film_description),
                    checked = spectralFilmSelection.tuning.scanFilm,
                    onCheckedChange = { scanFilm ->
                        onSpectralFilmSelectionChange(
                            spectralFilmSelection.copy(tuning = spectralFilmSelection.tuning.copy(scanFilm = scanFilm))
                        )
                    },
                )
            }
            if (!isPositiveFilm && spectralFilmSelection?.tuning?.scanFilm != true) {
                RawSpectralPrintSelector(
                    selectedPrint = spectralFilmPrint,
                    onSelectPrint = onSpectralFilmPrintChange,
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
            if (showToneMappingControls && spectralFilmSelection != null) {
                SpektrafilmControls(
                    selection = spectralFilmSelection,
                    onSelectionChange = onSpectralFilmSelectionChange,
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        if (rawRenderingEngine.isFotufilm && fotufilmDocument != null) {
            FotufilmControls(
                document = fotufilmDocument,
                onDocumentChange = onFotufilmDocumentChange,
                onAdjustmentStart = onAdjustmentStart,
                onAdjustmentEnd = onAdjustmentEnd,
            )
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (showToneMappingControls) {
            RawToneMappingControls(
                rawRenderingEngine = rawRenderingEngine,
                params = rawToneMappingParameters.normalized(),
                onParamsChange = onRawToneMappingParametersChange,
                onAdjustmentStart = onAdjustmentStart,
                onAdjustmentEnd = onAdjustmentEnd,
            )
        }

        if (filmLutSettings != null) {
            FilmLutSaveAction(filmLutSettings, rawRenderingEngineName(rawRenderingEngine))
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/** Shared RAW DNG metadata correction controls for a lens-specific configuration. */
@Composable
fun RawDngMetadataCorrectionSettings(
    rawBlackLevelMode: String,
    rawCustomBlackLevel: Float,
    rawWhiteLevelMode: String,
    rawCustomWhiteLevel: Float,
    rawCfaCorrectionMode: String,
    onRawBlackLevelModeChange: (String) -> Unit,
    onRawCustomBlackLevelChange: (Float) -> Unit,
    onRawWhiteLevelModeChange: (String) -> Unit,
    onRawCustomWhiteLevelChange: (Float) -> Unit,
    onRawCfaCorrectionModeChange: (String) -> Unit,
    useDropdowns: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        RawChoiceSetting(
            title = stringResource(R.string.settings_raw_black_level_correction),
            description = stringResource(R.string.settings_raw_black_level_correction_description),
            levels = listOf(
                RawCfaCorrection.MODE_DEFAULT to stringResource(R.string.settings_black_level_default),
                "0" to "0",
                "16" to "16",
                "64" to "64",
                "256" to "256",
                "512" to "512",
                "Custom" to stringResource(R.string.settings_black_level_custom)
            ),
            currentLevel = rawBlackLevelMode,
            onLevelSelected = onRawBlackLevelModeChange,
            useDropdown = useDropdowns,
        )
        if (rawBlackLevelMode == "Custom") {
            RawNumberInputSetting(
                title = stringResource(R.string.settings_black_level_custom),
                value = rawCustomBlackLevel,
                onValueChange = onRawCustomBlackLevelChange
            )
        }
        RawChoiceSetting(
            title = stringResource(R.string.settings_raw_white_level_correction),
            description = stringResource(R.string.settings_raw_white_level_correction_description),
            levels = listOf(
                RawWhiteLevelCorrection.MODE_DEFAULT to stringResource(R.string.settings_white_level_default),
                RawWhiteLevelCorrection.MODE_RAW10 to stringResource(R.string.settings_white_level_raw10),
                RawWhiteLevelCorrection.MODE_RAW12 to stringResource(R.string.settings_white_level_raw12),
                RawWhiteLevelCorrection.MODE_RAW14 to stringResource(R.string.settings_white_level_raw14),
                RawWhiteLevelCorrection.MODE_RAW_SENSOR to stringResource(R.string.settings_white_level_raw_sensor),
                RawWhiteLevelCorrection.MODE_CUSTOM to stringResource(R.string.settings_white_level_custom)
            ),
            currentLevel = rawWhiteLevelMode,
            onLevelSelected = onRawWhiteLevelModeChange,
            useDropdown = useDropdowns,
        )
        if (rawWhiteLevelMode == RawWhiteLevelCorrection.MODE_CUSTOM) {
            RawNumberInputSetting(
                title = stringResource(R.string.settings_white_level_custom),
                value = rawCustomWhiteLevel,
                onValueChange = onRawCustomWhiteLevelChange
            )
        }
        RawChoiceSetting(
            title = stringResource(R.string.settings_raw_cfa_correction),
            description = stringResource(R.string.settings_raw_cfa_correction_description),
            levels = listOf(
                RawCfaCorrection.MODE_DEFAULT to stringResource(R.string.settings_cfa_correction_default),
                RawCfaCorrection.MODE_2X2_RGGB to stringResource(R.string.settings_cfa_correction_2x2_rggb),
                RawCfaCorrection.MODE_2X2_GRBG to stringResource(R.string.settings_cfa_correction_2x2_grbg),
                RawCfaCorrection.MODE_2X2_GBRG to stringResource(R.string.settings_cfa_correction_2x2_gbrg),
                RawCfaCorrection.MODE_2X2_BGGR to stringResource(R.string.settings_cfa_correction_2x2_bggr),
                RawCfaCorrection.MODE_4X4_RGGB to stringResource(R.string.settings_cfa_correction_4x4_rggb),
                RawCfaCorrection.MODE_4X4_GRBG to stringResource(R.string.settings_cfa_correction_4x4_grbg),
                RawCfaCorrection.MODE_4X4_GBRG to stringResource(R.string.settings_cfa_correction_4x4_gbrg),
                RawCfaCorrection.MODE_4X4_BGGR to stringResource(R.string.settings_cfa_correction_4x4_bggr),
                RawCfaCorrection.MODE_8X8_RGGB to stringResource(R.string.settings_cfa_correction_8x8_rggb),
                RawCfaCorrection.MODE_8X8_GRBG to stringResource(R.string.settings_cfa_correction_8x8_grbg),
                RawCfaCorrection.MODE_8X8_GBRG to stringResource(R.string.settings_cfa_correction_8x8_gbrg),
                RawCfaCorrection.MODE_8X8_BGGR to stringResource(R.string.settings_cfa_correction_8x8_bggr)
            ),
            currentLevel = rawCfaCorrectionMode,
            onLevelSelected = onRawCfaCorrectionModeChange,
            useDropdown = useDropdowns,
        )
    }
}

@Composable
fun LumixPhotoStyleSelector(
    selectedStyle: LumixPhotoStyle,
    onSelectStyle: (LumixPhotoStyle) -> Unit,
) {
    val title = stringResource(R.string.settings_raw_lumix_photo_style)
    val labels = LumixPhotoStyle.entries.associateWith { style ->
        stringResource(when (style) {
            LumixPhotoStyle.Standard -> R.string.settings_raw_lumix_style_standard
            LumixPhotoStyle.Vivid -> R.string.settings_raw_lumix_style_vivid
            LumixPhotoStyle.Natural -> R.string.settings_raw_lumix_style_natural
            LumixPhotoStyle.Landscape -> R.string.settings_raw_lumix_style_landscape
            LumixPhotoStyle.Portrait -> R.string.settings_raw_lumix_style_portrait
            LumixPhotoStyle.Monochrome -> R.string.settings_raw_lumix_style_monochrome
            LumixPhotoStyle.LMonochrome -> R.string.settings_raw_lumix_style_l_monochrome
            LumixPhotoStyle.LMonochromeD -> R.string.settings_raw_lumix_style_l_monochrome_d
            LumixPhotoStyle.LMonochromeS -> R.string.settings_raw_lumix_style_l_monochrome_s
            LumixPhotoStyle.LeicaMonochrome -> R.string.settings_raw_lumix_style_leica_monochrome
            LumixPhotoStyle.LClassicNeo -> R.string.settings_raw_lumix_style_l_classicneo
            LumixPhotoStyle.Flat -> R.string.settings_raw_lumix_style_flat
            LumixPhotoStyle.CinelikeD2 -> R.string.settings_raw_lumix_style_cinelike_d2
            LumixPhotoStyle.CinelikeV2 -> R.string.settings_raw_lumix_style_cinelike_v2
            LumixPhotoStyle.Like709 -> R.string.settings_raw_lumix_style_709like
            LumixPhotoStyle.VLog -> R.string.settings_raw_lumix_style_vlog
        })
    }
    RawPhotoStyleSelector(
        title = title,
        description = stringResource(R.string.settings_raw_lumix_photo_style_description),
        styles = LumixPhotoStyle.entries,
        styleKey = { it.assetName },
        labels = labels,
        selectedStyle = selectedStyle,
        onSelectStyle = onSelectStyle,
    )
}

@Composable
fun CanonPictureStyleSelector(
    selectedStyle: CanonPictureStyle,
    onSelectStyle: (CanonPictureStyle) -> Unit,
) {
    val labels = CanonPictureStyle.entries.associateWith { style ->
        stringResource(when (style) {
            CanonPictureStyle.Standard -> R.string.settings_raw_canon_style_standard
            CanonPictureStyle.Portrait -> R.string.settings_raw_canon_style_portrait
            CanonPictureStyle.Landscape -> R.string.settings_raw_canon_style_landscape
            CanonPictureStyle.Neutral -> R.string.settings_raw_canon_style_neutral
            CanonPictureStyle.Faithful -> R.string.settings_raw_canon_style_faithful
            CanonPictureStyle.Monochrome -> R.string.settings_raw_canon_style_monochrome
        })
    }
    RawPhotoStyleSelector(
        title = stringResource(R.string.settings_raw_canon_picture_style),
        description = stringResource(R.string.settings_raw_canon_picture_style_description),
        styles = CanonPictureStyle.entries,
        styleKey = { it.persistedValue },
        labels = labels,
        selectedStyle = selectedStyle,
        onSelectStyle = onSelectStyle,
    )
}

@Composable
fun CanonExposureCompensationSetting(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    SliderSettingItem(
        title = stringResource(R.string.settings_raw_canon_exposure_compensation),
        description = stringResource(R.string.settings_raw_canon_exposure_compensation_description),
        value = value,
        valueRange = RawToneMappingParameters.CANON_EXPOSURE_COMPENSATION_MIN..
            RawToneMappingParameters.CANON_EXPOSURE_COMPENSATION_MAX,
        resetValue = RawToneMappingParameters.CANON_EXPOSURE_COMPENSATION_DEFAULT,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
    )
}

@Composable
private fun <T> RawPhotoStyleSelector(
    title: String,
    description: String,
    styles: List<T>,
    styleKey: (T) -> String,
    labels: Map<T, String>,
    selectedStyle: T,
    onSelectStyle: (T) -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showDialog = true }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                description,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                labels.getValue(selectedStyle),
                color = AccentColor,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(16.dp))
        Icon(AppIcons.ExpandMore, contentDescription = null, tint = Color.White.copy(alpha = 0.4f))
    }

    if (showDialog) {
        // A long, anchor-positioned popup can be constrained and repositioned as the
        // host panel/window moves. Keep this list in its own bounded dialog viewport.
        Dialog(onDismissRequest = { showDialog = false }) {
            Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF2C2C2E)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .padding(vertical = 16.dp),
                ) {
                    Text(
                        title,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                    val listState = rememberLazyListState(initialFirstVisibleItemIndex = styles.indexOf(selectedStyle))
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup(),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        items(styles, key = styleKey) { style ->
                            val selected = style == selectedStyle
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = {
                                            showDialog = false
                                            onSelectStyle(style)
                                        },
                                    )
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    labels.getValue(style),
                                    color = if (selected) AccentColor else Color.White,
                                    fontSize = 16.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(12.dp))
                                // Reserve the indicator width for every row, including unselected rows.
                                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                    if (selected) {
                                        Icon(Icons.Default.Check, contentDescription = null, tint = AccentColor)
                                    }
                                }
                            }
                        }
                    }
                    TextButton(
                        onClick = { showDialog = false },
                        modifier = Modifier.align(Alignment.End).padding(horizontal = 12.dp),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
        }
    }
}

@Composable
internal fun RawChoiceSetting(
    title: String,
    description: String,
    levels: List<Pair<String, String>>,
    currentLevel: String,
    onLevelSelected: (String) -> Unit,
    useDropdown: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (useDropdown) {
        RawChoiceDropdown(title, description, levels, currentLevel, onLevelSelected, modifier)
        return
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = description,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
        Spacer(modifier = Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            levels.forEach { (level, label) ->
                val selected = currentLevel == level
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) AccentColor else Color.White.copy(alpha = 0.1f))
                        .clickable { onLevelSelected(level) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selected) OnAccentColor else Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun RawChoiceDropdown(
    title: String,
    description: String,
    levels: List<Pair<String, String>>,
    currentLevel: String,
    onLevelSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { expanded = true }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = Color.White, fontSize = 16.sp)
            Text(description, color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp, lineHeight = 18.sp)
            Text(
                text = levels.firstOrNull { (level, _) -> level == currentLevel }?.second ?: currentLevel,
                color = AccentColor,
                fontSize = 14.sp,
            )
        }
        Spacer(Modifier.width(16.dp))
        Box {
            Icon(AppIcons.ExpandMore, contentDescription = null, tint = Color.White.copy(alpha = 0.6f))
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.heightIn(max = 320.dp),
                containerColor = Color(0xFF2C2C2E),
            ) {
                levels.forEach { (level, label) ->
                    DropdownMenuItem(
                        text = { Text(label, color = if (level == currentLevel) AccentColor else Color.White) },
                        onClick = {
                            expanded = false
                            onLevelSelected(level)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RawNumberInputSetting(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var text by remember(value) {
        mutableStateOf(if (value == 0f) "" else value.toString())
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { input ->
                text = input
                input.toFloatOrNull()?.let(onValueChange)
            },
            singleLine = true,
            textStyle = LocalTextStyle.current.copy(color = Color.White),
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = Color.White,
                focusedBorderColor = AccentColor,
                unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent
            )
        )
    }
}

/** AgX / Filmic 引擎的曲线参数滑块；其它引擎不绘制内容。 */
@Composable
fun RawEngineToneCurveControls(
    rawRenderingEngine: RawRenderingEngine,
    params: RawToneMappingParameters,
    onParamsChange: (RawToneMappingParameters) -> Unit,
    onAdjustmentStart: () -> Unit = {},
    onAdjustmentEnd: () -> Unit = {},
) {
    fun updateParams(value: RawToneMappingParameters) {
        onAdjustmentStart()
        onParamsChange(value.normalized())
    }

    fun formatEv(value: Float): String = String.format("%.2f EV", value)
    fun formatPower(value: Float): String = String.format("%.2f", value)

    when (rawRenderingEngine) {
        RawRenderingEngine.AgX -> {
            SliderSettingItem(
                title = stringResource(R.string.settings_raw_agx_white_relative_exposure),
                value = params.agxWhiteRelativeExposure,
                valueRange = RawToneMappingParameters.AGX_WHITE_RELATIVE_EXPOSURE_MIN..
                    RawToneMappingParameters.AGX_WHITE_RELATIVE_EXPOSURE_MAX,
                resetValue = RawToneMappingParameters.AGX_WHITE_RELATIVE_EXPOSURE_DEFAULT,
                valueTextFormatter = ::formatEv,
                onValueChange = {
                    updateParams(params.copy(agxWhiteRelativeExposure = it))
                },
                onValueChangeFinished = onAdjustmentEnd
            )
            SliderSettingItem(
                title = stringResource(R.string.settings_raw_agx_black_relative_exposure),
                value = params.agxBlackRelativeExposure,
                valueRange = RawToneMappingParameters.AGX_BLACK_RELATIVE_EXPOSURE_MIN..
                    RawToneMappingParameters.AGX_BLACK_RELATIVE_EXPOSURE_MAX,
                resetValue = RawToneMappingParameters.AGX_BLACK_RELATIVE_EXPOSURE_DEFAULT,
                valueTextFormatter = ::formatEv,
                onValueChange = {
                    updateParams(params.copy(agxBlackRelativeExposure = it))
                },
                onValueChangeFinished = onAdjustmentEnd
            )
            SliderSettingItem(
                title = stringResource(R.string.settings_raw_agx_shoulder),
                value = params.agxShoulder,
                valueRange = RawToneMappingParameters.AGX_SHOULDER_MIN..
                    RawToneMappingParameters.AGX_SHOULDER_MAX,
                resetValue = RawToneMappingParameters.AGX_SHOULDER_DEFAULT,
                valueTextFormatter = ::formatPower,
                onValueChange = {
                    updateParams(params.copy(agxShoulder = it))
                },
                onValueChangeFinished = onAdjustmentEnd
            )
            SliderSettingItem(
                title = stringResource(R.string.settings_raw_agx_toe),
                value = params.agxToe,
                valueRange = RawToneMappingParameters.AGX_TOE_MIN..
                    RawToneMappingParameters.AGX_TOE_MAX,
                resetValue = RawToneMappingParameters.AGX_TOE_DEFAULT,
                valueTextFormatter = ::formatPower,
                onValueChange = {
                    updateParams(params.copy(agxToe = it))
                },
                onValueChangeFinished = onAdjustmentEnd
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        RawRenderingEngine.DarktableFilmic -> {
            SliderSettingItem(
                title = stringResource(R.string.settings_raw_filmic_white_relative_exposure),
                value = params.filmicWhiteRelativeExposure,
                valueRange = RawToneMappingParameters.FILMIC_WHITE_RELATIVE_EXPOSURE_MIN..
                    RawToneMappingParameters.FILMIC_WHITE_RELATIVE_EXPOSURE_MAX,
                resetValue = RawToneMappingParameters.FILMIC_WHITE_RELATIVE_EXPOSURE_DEFAULT,
                valueTextFormatter = ::formatEv,
                onValueChange = {
                    updateParams(params.copy(filmicWhiteRelativeExposure = it))
                },
                onValueChangeFinished = onAdjustmentEnd
            )
            SliderSettingItem(
                title = stringResource(R.string.settings_raw_filmic_black_relative_exposure),
                value = params.filmicBlackRelativeExposure,
                valueRange = RawToneMappingParameters.FILMIC_BLACK_RELATIVE_EXPOSURE_MIN..
                    RawToneMappingParameters.FILMIC_BLACK_RELATIVE_EXPOSURE_MAX,
                resetValue = RawToneMappingParameters.FILMIC_BLACK_RELATIVE_EXPOSURE_DEFAULT,
                valueTextFormatter = ::formatEv,
                onValueChange = {
                    updateParams(params.copy(filmicBlackRelativeExposure = it))
                },
                onValueChangeFinished = onAdjustmentEnd
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        else -> Unit
    }
}

@Composable
private fun RawToneMappingControls(
    rawRenderingEngine: RawRenderingEngine,
    params: RawToneMappingParameters,
    onParamsChange: (RawToneMappingParameters) -> Unit,
    onAdjustmentStart: () -> Unit,
    onAdjustmentEnd: () -> Unit
) {
    when (rawRenderingEngine) {
        RawRenderingEngine.AgX,
        RawRenderingEngine.DarktableFilmic -> {
            RawEngineToneCurveControls(
                rawRenderingEngine = rawRenderingEngine,
                params = params,
                onParamsChange = onParamsChange,
                onAdjustmentStart = onAdjustmentStart,
                onAdjustmentEnd = onAdjustmentEnd,
            )
        }

        else -> Unit
    }
}

@Composable
private fun RawDROModeSettingItem(
    title: String,
    description: String,
    currentMode: DROMode,
    onModeSelected: (DROMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val levels = listOf(
        DROMode.OFF to stringResource(R.string.settings_dro_off),
        DROMode.DR100 to stringResource(R.string.settings_dro_dr100),
        DROMode.DR200 to stringResource(R.string.settings_dro_dr200),
        DROMode.DR400 to stringResource(R.string.settings_dro_dr400)
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = description,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp,
            lineHeight = 18.sp
        )
        Spacer(modifier = Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            levels.forEach { (mode, label) ->
                val isSelected = currentMode == mode
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSelected) AccentColor else Color.White.copy(alpha = 0.1f)
                        )
                        .clickable { onModeSelected(mode) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) OnAccentColor else Color.White,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 8.dp)
                            .widthIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun RawSwitchSettingItem(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = OnAccentColor,
                checkedTrackColor = AccentColor,
                uncheckedThumbColor = Color.Gray,
                uncheckedTrackColor = Color.White.copy(alpha = 0.2f),
                uncheckedBorderColor = Color.Transparent
            )
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RawRenderingEngineSelector(
    selectedEngine: RawRenderingEngine,
    onSelectEngine: (RawRenderingEngine) -> Unit,
    inlineOptions: Boolean = false,
) {
    var showSheet by remember { mutableStateOf(false) }
    val visibleEngines = RawRenderingEngine.entries

    if (inlineOptions) {
        visibleEngines.forEach { engine ->
            RawColorEngineItem(
                name = rawRenderingEngineName(engine),
                description = rawColorEngineDescription(engine),
                isSelected = engine == selectedEngine,
                onClick = { onSelectEngine(engine) },
            )
        }
        return
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_raw_color_engine),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = rawRenderingEngineName(selectedEngine),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f)
        )
    }

    if (showSheet) {
        AppModalBottomSheet(
            onDismissRequest = { showSheet = false },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(R.string.settings_raw_color_engine),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(bottom = 32.dp)
                ) {
                    items(visibleEngines, key = { it.name }) { engine ->
                        RawColorEngineItem(
                            name = rawRenderingEngineName(engine),
                            description = rawColorEngineDescription(engine),
                            isSelected = engine == selectedEngine,
                            onClick = {
                                onSelectEngine(engine)
                                showSheet = false
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun rawRenderingEngineName(engine: RawRenderingEngine): String {
    return when (engine) {
        RawRenderingEngine.Standard -> stringResource(R.string.settings_raw_color_engine_adobe_curve)
        RawRenderingEngine.AgX -> stringResource(R.string.settings_raw_color_engine_agx)
        RawRenderingEngine.DarktableSigmoid -> stringResource(R.string.settings_raw_color_engine_darktable_sigmoid)
        RawRenderingEngine.DarktableFilmic -> stringResource(R.string.settings_raw_color_engine_darktable_filmic)
        RawRenderingEngine.Spektrafilm -> stringResource(R.string.settings_raw_color_engine_spectral_film)
        RawRenderingEngine.Hncs -> stringResource(R.string.settings_raw_color_engine_hncs)
        RawRenderingEngine.Lumix -> stringResource(R.string.settings_raw_color_engine_lumix)
        RawRenderingEngine.Canon -> stringResource(R.string.settings_raw_color_engine_canon)
        RawRenderingEngine.Leica -> stringResource(R.string.settings_raw_color_engine_leica)
        RawRenderingEngine.OppoMaster -> stringResource(R.string.settings_raw_profile_tone_map_oppo_master)
        RawRenderingEngine.Fotufilm -> stringResource(R.string.settings_raw_color_engine_fotufilm)
    }
}

@Composable
private fun rawColorEngineDescription(engine: RawRenderingEngine): String {
    return when (engine) {
        RawRenderingEngine.Standard -> stringResource(R.string.settings_raw_color_engine_adobe_curve_description)
        RawRenderingEngine.AgX -> stringResource(R.string.settings_raw_color_engine_agx_description)
        RawRenderingEngine.DarktableSigmoid -> stringResource(R.string.settings_raw_color_engine_darktable_sigmoid_description)
        RawRenderingEngine.DarktableFilmic -> stringResource(R.string.settings_raw_color_engine_darktable_filmic_description)
        RawRenderingEngine.Spektrafilm -> stringResource(R.string.settings_raw_color_engine_spectral_film_description)
        RawRenderingEngine.Hncs -> stringResource(R.string.settings_raw_color_engine_hncs_description)
        RawRenderingEngine.Lumix -> stringResource(R.string.settings_raw_color_engine_lumix_description)
        RawRenderingEngine.Canon -> stringResource(R.string.settings_raw_color_engine_canon_description)
        RawRenderingEngine.Leica -> stringResource(R.string.settings_raw_color_engine_leica_description)
        RawRenderingEngine.OppoMaster -> stringResource(R.string.settings_raw_color_engine_oppo_master_description)
        RawRenderingEngine.Fotufilm -> stringResource(R.string.settings_raw_color_engine_fotufilm_description)
    }
}

@Composable
private fun RawColorEngineItem(
    name: String,
    description: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) AccentColor.copy(alpha = 0.15f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = if (isSelected) AccentColor else Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
        if (isSelected) {
            Spacer(modifier = Modifier.width(12.dp))
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = AccentColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
