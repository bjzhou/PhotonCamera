package com.hinnka.mycamera.ui.settings

import com.hinnka.mycamera.ui.prefs.rememberUserPreferencesRepository
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.ui.prefs.preferenceValue
import com.hinnka.mycamera.ui.components.AppModalBottomSheet
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.ripple.RippleAlpha
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.ui.camera.MonochromeOpticalFilterSelector
import com.hinnka.mycamera.ui.camera.MonochromeToneStyleSelector
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.ui.theme.PremiumAmber
import com.hinnka.mycamera.ui.theme.PremiumGold
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.data.LumaDenoiseScope
import com.hinnka.mycamera.data.RawLumaDenoiseCurve
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawColorCalibrationMode
import com.hinnka.mycamera.raw.RawDemosaicAlgorithm
import com.hinnka.mycamera.raw.RawOutputUpscaleMode
import com.hinnka.mycamera.raw.RawProcessingMode
import com.hinnka.mycamera.raw.RawSceneExposureMath
import androidx.core.net.toUri
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.BackupCategory
import com.hinnka.mycamera.data.BackupManager
import com.hinnka.mycamera.data.RawTuningConfiguration
import com.hinnka.mycamera.data.RawTuningOverride
import com.hinnka.mycamera.processor.PhotonSensorSizeGroup
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.GridStyle
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.CustomFocalLengthValue
import com.hinnka.mycamera.camera.CustomSessionModeRule
import com.hinnka.mycamera.camera.CustomSessionModeSettings
import com.hinnka.mycamera.camera.CustomSessionModeTarget
import com.hinnka.mycamera.camera.CustomVendorKey
import com.hinnka.mycamera.camera.CustomVendorKeySettings
import com.hinnka.mycamera.camera.CustomVendorKeyTarget
import com.hinnka.mycamera.camera.CustomVendorKeyValueType
import com.hinnka.mycamera.camera.IszLensConfig
import com.hinnka.mycamera.camera.IszRawDngMetadataCorrections
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.MultiFrameConfig
import com.hinnka.mycamera.camera.NoiseReductionLevel
import com.hinnka.mycamera.camera.PhotoCaptureIntent
import com.hinnka.mycamera.camera.PhotoCaptureTemplate
import com.hinnka.mycamera.camera.RawBlackBorderCrop
import com.hinnka.mycamera.camera.RawCaptureFormat
import com.hinnka.mycamera.camera.RawPreviewStream
import com.hinnka.mycamera.camera.UltraHighResolutionProfiles
import com.hinnka.mycamera.camera.VendorCaptureKey
import com.hinnka.mycamera.camera.VendorCaptureSettings
import com.hinnka.mycamera.camera.VendorCaptureSettingsByLens
import com.hinnka.mycamera.camera.VendorCaptureValueType
import com.hinnka.mycamera.data.CaptureButtonStyle
import com.hinnka.mycamera.data.VolumeKeyAction
import com.hinnka.mycamera.ui.prefs.rememberPreference
import com.hinnka.mycamera.frame.FrameInfo
import com.hinnka.mycamera.gallery.PhotoSavePath
import com.hinnka.mycamera.gallery.HeicExportEncoder
import com.hinnka.mycamera.gallery.Jpeg444ExportEncoder
import com.hinnka.mycamera.livephoto.LivePhotoFormat
import com.hinnka.mycamera.ml.DepthModelDownloadState
import com.hinnka.mycamera.ml.DepthModelManager
import com.hinnka.mycamera.ml.HfModelSource
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.stabilization.DEFAULT_VIDEO_STABILIZATION_LOOKAHEAD
import com.hinnka.mycamera.stabilization.DEFAULT_VIDEO_STABILIZATION_STRENGTH
import com.hinnka.mycamera.stabilization.ExternalLensStabilizationConfig
import com.hinnka.mycamera.stabilization.MIN_VIDEO_STABILIZATION_LOOKAHEAD
import com.hinnka.mycamera.stabilization.MAX_VIDEO_STABILIZATION_LOOKAHEAD
import com.hinnka.mycamera.stabilization.MIN_EXTERNAL_LENS_MAGNIFICATION
import com.hinnka.mycamera.stabilization.normalizeStabilizationLookahead
import com.hinnka.mycamera.stabilization.normalizeStabilizationStrength
import com.hinnka.mycamera.ui.camera.LutEditBottomSheet
import com.hinnka.mycamera.ui.camera.LutEditorTarget
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.camera.labelRes
import com.hinnka.mycamera.ui.components.LogViewerDialog
import com.hinnka.mycamera.ui.components.LumaDenoiseCurveDetailEditor
import com.hinnka.mycamera.ui.components.PaymentDialog
import com.hinnka.mycamera.ui.components.DepthModelDownloadDialog
import com.hinnka.mycamera.ui.components.RawBaselineColorCorrectionSelector
import com.hinnka.mycamera.ui.components.RawLightAdjustmentSliders
import com.hinnka.mycamera.ui.components.RawRenderingEngineSettingsPanel
import com.hinnka.mycamera.ui.components.SliderSettingItem
import com.hinnka.mycamera.ui.components.RawNoiseProfileSelector
import com.hinnka.mycamera.ui.components.RawDcpLensOption
import com.hinnka.mycamera.ui.components.RawDngMetadataCorrectionSettings
import com.hinnka.mycamera.ui.components.rawDcpLensOptions
import com.hinnka.mycamera.ui.components.rememberBackgroundPainter
import com.hinnka.mycamera.update.AppUpdateManager
import com.hinnka.mycamera.utils.DeviceUtil
import com.hinnka.mycamera.viewmodel.CameraViewModel
import com.hinnka.mycamera.video.VideoInputMode
import com.hinnka.mycamera.video.VideoRecordingPath
import com.hinnka.mycamera.video.VideoStabilizationMode
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import com.hinnka.mycamera.ui.icons.AppIcons

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AspectRatioDialog(
    availableRatios: List<AspectRatio>,
    selectedRatios: List<AspectRatio>,
    customRatios: List<AspectRatio>,
    onSelectionChange: (List<AspectRatio>) -> Unit,
    onAddCustomRatio: (Int, Int) -> Unit,
    onDeleteCustomRatio: (AspectRatio) -> Unit,
    onDismiss: () -> Unit
) {
    val selected = AspectRatio.sanitizeTopSheetRatios(selectedRatios)
    var customWidth by remember { mutableStateOf("") }
    var customHeight by remember { mutableStateOf("") }
    val parsedWidth = customWidth.toIntOrNull()
    val parsedHeight = customHeight.toIntOrNull()
    val canAddCustomRatio = parsedWidth != null && parsedHeight != null && parsedWidth > 0 && parsedHeight > 0

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A1A1A),
        title = {
            Text(
                text = stringResource(R.string.settings_top_sheet_aspect_ratios),
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.settings_top_sheet_aspect_ratios_description),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(20.dp))

                // Built-in Ratios
                Text(
                    text = stringResource(R.string.built_in).uppercase(),
                    color = Color.White.copy(alpha = 0.4f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(bottom = 12.dp)
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AspectRatio.entries.forEach { ratio ->
                        val isChecked = selected.any { it.name == ratio.name }
                        val canToggle = if (isChecked) selected.size > 1 else selected.size < AspectRatio.TOP_SHEET_MAX_COUNT
                        AspectRatioGridItem(
                            ratio = ratio,
                            isSelected = isChecked,
                            enabled = canToggle,
                            onClick = {
                                if (canToggle) {
                                    onSelectionChange(toggleTopSheetAspectRatio(selected, ratio))
                                }
                            }
                        )
                    }
                }

                if (customRatios.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(24.dp))

                    Text(
                        text = stringResource(R.string.category_custom).uppercase(),
                        color = Color.White.copy(alpha = 0.4f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        customRatios.forEach { ratio ->
                            val isChecked = selected.any { it.name == ratio.name }
                            val canToggle = if (isChecked) selected.size > 1 else selected.size < AspectRatio.TOP_SHEET_MAX_COUNT
                            AspectRatioGridItem(
                                ratio = ratio,
                                isSelected = isChecked,
                                enabled = canToggle,
                                isCustom = true,
                                onClick = {
                                    if (canToggle) {
                                        onSelectionChange(toggleTopSheetAspectRatio(selected, ratio))
                                    }
                                },
                                onDelete = { onDeleteCustomRatio(ratio) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = stringResource(R.string.settings_custom_aspect_ratio),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = customWidth,
                        onValueChange = { customWidth = it.filter(Char::isDigit).take(3) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(stringResource(R.string.settings_custom_aspect_ratio_width), fontSize = 12.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedBorderColor = AccentColor,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            cursorColor = AccentColor
                        )
                    )
                    Text(
                        text = ":",
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = customHeight,
                        onValueChange = { customHeight = it.filter(Char::isDigit).take(3) },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text(stringResource(R.string.settings_custom_aspect_ratio_height), fontSize = 12.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedBorderColor = AccentColor,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
                            cursorColor = AccentColor
                        )
                    )
                    IconButton(
                        enabled = canAddCustomRatio,
                        onClick = {
                            onAddCustomRatio(parsedWidth ?: 1, parsedHeight ?: 1)
                            customWidth = ""
                            customHeight = ""
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .background(
                                if (canAddCustomRatio) AccentColor else Color.White.copy(alpha = 0.1f),
                                RoundedCornerShape(12.dp)
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.settings_custom_aspect_ratio),
                            tint = if (canAddCustomRatio) OnAccentColor else Color.White.copy(alpha = 0.3f)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.confirm),
                    color = AccentColor,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}

@Composable
private fun AspectRatioGridItem(
    ratio: AspectRatio,
    isSelected: Boolean,
    enabled: Boolean,
    isCustom: Boolean = false,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    Box(
        modifier = Modifier
            .width(72.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) AccentColor.copy(alpha = 0.15f)
                else Color.White.copy(alpha = 0.05f)
            )
            .border(
                1.dp,
                if (isSelected) AccentColor else Color.White.copy(alpha = 0.1f),
                RoundedCornerShape(12.dp)
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Visual Shape Preview
            Box(
                modifier = Modifier
                    .size(32.dp, 24.dp),
                contentAlignment = Alignment.Center
            ) {
                val w = ratio.widthRatio.toFloat()
                val h = ratio.heightRatio.toFloat()
                val maxWidth = 28.dp
                val maxHeight = 20.dp
                
                val displayW: androidx.compose.ui.unit.Dp
                val displayH: androidx.compose.ui.unit.Dp
                
                if (w / h > maxWidth / maxHeight) {
                    displayW = maxWidth
                    displayH = maxWidth * (h / w)
                } else {
                    displayH = maxHeight
                    displayW = maxHeight * (w / h)
                }
                
                Box(
                    modifier = Modifier
                        .size(displayW, displayH)
                        .background(
                            if (isSelected) AccentColor else Color.White.copy(alpha = 0.3f),
                            RoundedCornerShape(2.dp)
                        )
                )
            }
            
            Text(
                text = ratio.getDisplayName(),
                color = if (isSelected) AccentColor else if (enabled) Color.White else Color.White.copy(alpha = 0.3f),
                fontSize = 11.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        }

        if (isCustom && onDelete != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.3f))
                    .clickable { onDelete() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(10.dp)
                )
            }
        }
    }
}

private fun toggleTopSheetAspectRatio(
    selectedRatios: List<AspectRatio>,
    ratio: AspectRatio
): List<AspectRatio> {
    val updated = if (selectedRatios.any { it.name == ratio.name }) {
        selectedRatios.filterNot { it.name == ratio.name }
    } else {
        selectedRatios + ratio
    }
    return AspectRatio.sanitizeTopSheetRatios(
        updated
    )
}

@Composable
internal fun CustomSessionModesDialog(
    availableCameras: List<CameraInfo>,
    settings: CustomSessionModeSettings,
    showOppoSuperStabilizationNote: Boolean,
    onSave: (CustomSessionModeRule, CustomSessionModeRule?) -> Unit,
    onDelete: (CustomSessionModeTarget, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var showEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<CustomSessionModeRule?>(null) }
    var target by remember { mutableStateOf(CustomSessionModeTarget.PHOTO) }
    var sessionModeText by remember { mutableStateOf("") }
    var lensId by remember { mutableStateOf<String?>(null) }

    val lensIds = remember(availableCameras, settings.rules) {
        (availableCameras.map { it.cameraId } + settings.rules.mapNotNull { it.lensId })
            .distinct()
    }
    val allLensesLabel = stringResource(R.string.settings_custom_vendor_key_all_lenses)
    val photoTargetLabel = stringResource(R.string.settings_custom_session_mode_target_photo)
    val professionalTargetLabel = stringResource(R.string.settings_custom_session_mode_target_professional)
    val videoTargetLabel = stringResource(R.string.settings_custom_session_mode_target_video)
    val regularModeLabel = stringResource(R.string.settings_custom_session_mode_regular)
    val targetOptions = listOf(
        CustomSessionModeTarget.PHOTO to photoTargetLabel,
        CustomSessionModeTarget.PROFESSIONAL to professionalTargetLabel,
        CustomSessionModeTarget.VIDEO to videoTargetLabel,
    )
    val lensOptions = listOf<String?>(null) + lensIds
    val lensLabels = lensOptions.map { id ->
        id to if (id == null) {
            allLensesLabel
        } else {
            stringResource(R.string.settings_custom_vendor_key_lens_id, id)
        }
    }

    fun beginAdd() {
        editingRule = null
        target = CustomSessionModeTarget.PHOTO
        sessionModeText = ""
        lensId = null
        showEditor = true
    }

    fun beginEdit(rule: CustomSessionModeRule) {
        editingRule = rule
        target = rule.target
        sessionModeText = rule.sessionMode.toString()
        lensId = rule.lensId
        showEditor = true
    }

    val parsedMode = CustomSessionModeRule.parseSessionMode(sessionModeText)
    val isModeValid = parsedMode != null
    val hasDuplicate = settings.rules.any { existing ->
        val isEditingSameRule = editingRule?.sameScope(existing) == true
        !isEditingSameRule && existing.sameScope(target, lensId)
    }
    val isDraftValid = isModeValid && !hasDuplicate

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (showEditor) {
                        R.string.settings_custom_session_mode_editor_title
                    } else {
                        R.string.settings_custom_session_modes
                    }
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.settings_custom_session_modes_warning),
                    color = Color(0xFFFFB74D),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (showEditor) {
                    DropdownSettingItem(
                        title = stringResource(R.string.settings_custom_session_mode_target),
                        description = stringResource(
                            when (target) {
                                CustomSessionModeTarget.PHOTO ->
                                    R.string.settings_custom_session_mode_target_photo_description
                                CustomSessionModeTarget.PROFESSIONAL ->
                                    R.string.settings_custom_session_mode_target_professional_description
                                CustomSessionModeTarget.VIDEO ->
                                    R.string.settings_custom_session_mode_target_video_description
                            }
                        ),
                        value = targetOptions.first { it.first == target }.second,
                        options = targetOptions.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selected ->
                            targetOptions.firstOrNull { it.second == selected }?.let {
                                target = it.first
                            }
                        }
                    )

                    if (showOppoSuperStabilizationNote && target == CustomSessionModeTarget.VIDEO) {
                        Text(
                            text = stringResource(R.string.settings_custom_session_mode_oppo_override_note),
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }

                    DropdownSettingItem(
                        title = stringResource(R.string.settings_custom_vendor_key_lens),
                        value = lensLabels.firstOrNull { it.first == lensId }?.second ?: allLensesLabel,
                        options = lensLabels.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selected ->
                            lensLabels.firstOrNull { it.second == selected }?.let {
                                lensId = it.first
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    androidx.compose.material3.OutlinedTextField(
                        value = sessionModeText,
                        onValueChange = { sessionModeText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.settings_custom_session_mode_value)) },
                        placeholder = { Text(stringResource(R.string.settings_custom_session_mode_placeholder)) },
                        supportingText = {
                            Text(
                                when {
                                    hasDuplicate ->
                                        stringResource(R.string.settings_custom_session_mode_duplicate)
                                    sessionModeText.isBlank() ->
                                        stringResource(R.string.settings_custom_session_mode_value_description)
                                    parsedMode == null ->
                                        stringResource(R.string.settings_custom_session_mode_invalid_value)
                                    parsedMode == CustomSessionModeRule.SESSION_MODE_REGULAR ->
                                        regularModeLabel
                                    else ->
                                        stringResource(
                                            R.string.settings_custom_session_mode_parsed_preview,
                                            parsedMode,
                                            CustomSessionModeRule.formatHex(parsedMode)
                                        )
                                }
                            )
                        },
                        isError = hasDuplicate || (sessionModeText.isNotBlank() && !isModeValid),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        colors = customVendorKeyTextFieldColors()
                    )
                } else {
                    if (settings.rules.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_custom_session_modes_empty),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 14.sp,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        settings.rules.forEachIndexed { index, rule ->
                            if (index > 0) {
                                HorizontalDivider(
                                    color = Color.White.copy(alpha = 0.08f),
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                            }
                            val ruleTargetLabel = when (rule.target) {
                                CustomSessionModeTarget.PHOTO -> photoTargetLabel
                                CustomSessionModeTarget.PROFESSIONAL -> professionalTargetLabel
                                CustomSessionModeTarget.VIDEO -> videoTargetLabel
                            }
                            val ruleLensLabel = lensLabels.firstOrNull { it.first == rule.lensId }
                                ?.second
                                ?: rule.lensId.orEmpty()
                            val modeTitle = if (rule.sessionMode == CustomSessionModeRule.SESSION_MODE_REGULAR) {
                                regularModeLabel
                            } else {
                                CustomSessionModeRule.formatDisplay(rule.sessionMode)
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { beginEdit(rule) }
                                        .padding(vertical = 6.dp)
                                ) {
                                    Text(
                                        text = modeTitle,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(
                                            R.string.settings_custom_session_mode_summary,
                                            ruleTargetLabel,
                                            ruleLensLabel
                                        ),
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp
                                    )
                                }
                                IconButton(onClick = { beginEdit(rule) }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.edit),
                                        tint = Color.White.copy(alpha = 0.7f)
                                    )
                                }
                                IconButton(onClick = { onDelete(rule.target, rule.lensId) }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.delete),
                                        tint = Color(0xFFFF8A80)
                                    )
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = ::beginAdd,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_custom_session_mode_add))
                    }
                }
            }
        },
        confirmButton = {
            if (showEditor) {
                TextButton(
                    enabled = isDraftValid,
                    onClick = {
                        val validMode = parsedMode ?: return@TextButton
                        onSave(
                            CustomSessionModeRule(
                                target = target,
                                sessionMode = validMode,
                                lensId = lensId
                            ),
                            editingRule
                        )
                        showEditor = false
                    }
                ) {
                    Text(stringResource(R.string.save))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.close))
                }
            }
        },
        dismissButton = if (showEditor) {
            {
                TextButton(onClick = { showEditor = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        } else {
            null
        }
    )
}

@Composable
internal fun CustomVendorKeysDialog(
    availableCameras: List<CameraInfo>,
    settings: CustomVendorKeySettings,
    onSave: (CustomVendorKey) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var showEditor by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var keyNameText by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(CustomVendorKeyTarget.CAPTURE_REQUEST) }
    var valueType by remember { mutableStateOf(CustomVendorKeyValueType.INT32) }
    var valueText by remember { mutableStateOf("0") }
    var lensId by remember { mutableStateOf<String?>(null) }

    val lensIds = remember(availableCameras, settings.keys) {
        (availableCameras.map { it.cameraId } + settings.keys.mapNotNull { it.lensId })
            .distinct()
    }
    val allLensesLabel = stringResource(R.string.settings_custom_vendor_key_all_lenses)
    val captureTargetLabel = stringResource(R.string.settings_custom_vendor_key_target_capture)
    val sessionTargetLabel = stringResource(R.string.settings_custom_vendor_key_target_session)
    val int32TypeLabel = stringResource(R.string.settings_custom_vendor_key_type_int32)
    val u8TypeLabel = stringResource(R.string.settings_custom_vendor_key_type_u8)
    val targetOptions = listOf(
        CustomVendorKeyTarget.CAPTURE_REQUEST to captureTargetLabel,
        CustomVendorKeyTarget.SESSION_PARAMETER to sessionTargetLabel
    )
    val valueTypeOptions = listOf(
        CustomVendorKeyValueType.INT32 to int32TypeLabel,
        CustomVendorKeyValueType.U8 to u8TypeLabel
    )
    val lensOptions = listOf<String?>(null) + lensIds
    val lensLabels = lensOptions.map { id ->
        id to if (id == null) {
            allLensesLabel
        } else {
            stringResource(R.string.settings_custom_vendor_key_lens_id, id)
        }
    }

    fun beginAdd() {
        editingId = null
        keyNameText = ""
        target = CustomVendorKeyTarget.CAPTURE_REQUEST
        valueType = CustomVendorKeyValueType.INT32
        valueText = "0"
        lensId = null
        showEditor = true
    }

    fun beginEdit(key: CustomVendorKey) {
        editingId = key.id
        keyNameText = key.keyName
        target = key.target
        valueType = key.valueType
        valueText = key.normalizedValue.toString()
        lensId = key.lensId
        showEditor = true
    }

    val normalizedKeyName = keyNameText.trim()
    val isKeyNameValid = CustomVendorKey.isValidKeyName(normalizedKeyName)
    val parsedValue = valueText.toIntOrNull()
    val isValueValid = parsedValue != null && valueType.isValid(parsedValue)
    val hasDuplicate = settings.keys.any { existing ->
        if (
            existing.id == editingId ||
            existing.keyName != normalizedKeyName ||
            existing.target != target
        ) {
            false
        } else {
            val lensScopesOverlap =
                existing.lensId == null || lensId == null || existing.lensId == lensId
            existing.lensId == lensId ||
                (lensScopesOverlap && existing.valueType != valueType)
        }
    }
    val isDraftValid = isKeyNameValid && isValueValid && !hasDuplicate

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (showEditor) {
                        R.string.settings_custom_vendor_key_editor_title
                    } else {
                        R.string.settings_custom_vendor_keys
                    }
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.settings_custom_vendor_keys_warning),
                    color = Color(0xFFFFB74D),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (showEditor) {
                    androidx.compose.material3.OutlinedTextField(
                        value = keyNameText,
                        onValueChange = { keyNameText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.settings_custom_vendor_key_name)) },
                        supportingText = {
                            Text(
                                when {
                                    hasDuplicate ->
                                        stringResource(R.string.settings_custom_vendor_key_duplicate)
                                    keyNameText.isNotEmpty() && !isKeyNameValid ->
                                        stringResource(R.string.settings_custom_vendor_key_invalid_name)
                                    else ->
                                        stringResource(R.string.settings_custom_vendor_key_name_description)
                                }
                            )
                        },
                        isError = hasDuplicate || (keyNameText.isNotEmpty() && !isKeyNameValid),
                        singleLine = true,
                        colors = customVendorKeyTextFieldColors()
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    DropdownSettingItem(
                        title = stringResource(R.string.settings_custom_vendor_key_target),
                        description = stringResource(
                            if (target == CustomVendorKeyTarget.CAPTURE_REQUEST) {
                                R.string.settings_custom_vendor_key_target_capture_description
                            } else {
                                R.string.settings_custom_vendor_key_target_session_description
                            }
                        ),
                        value = targetOptions.first { it.first == target }.second,
                        options = targetOptions.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selected ->
                            targetOptions.firstOrNull { it.second == selected }?.let {
                                target = it.first
                            }
                        }
                    )

                    DropdownSettingItem(
                        title = stringResource(R.string.settings_custom_vendor_key_value_type),
                        value = valueTypeOptions.first { it.first == valueType }.second,
                        options = valueTypeOptions.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selected ->
                            valueTypeOptions.firstOrNull { it.second == selected }?.let {
                                valueType = it.first
                            }
                        }
                    )

                    androidx.compose.material3.OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.settings_custom_vendor_key_value)) },
                        supportingText = {
                            Text(
                                if (isValueValid) {
                                    stringResource(
                                        if (valueType == CustomVendorKeyValueType.INT32) {
                                            R.string.settings_custom_vendor_key_int32_range
                                        } else {
                                            R.string.settings_custom_vendor_key_u8_range
                                        }
                                    )
                                } else {
                                    stringResource(R.string.settings_custom_vendor_key_invalid_value)
                                }
                            )
                        },
                        isError = !isValueValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (valueType == CustomVendorKeyValueType.INT32) {
                                KeyboardType.Ascii
                            } else {
                                KeyboardType.Number
                            }
                        ),
                        colors = customVendorKeyTextFieldColors()
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    DropdownSettingItem(
                        title = stringResource(R.string.settings_custom_vendor_key_lens),
                        value = lensLabels.firstOrNull { it.first == lensId }?.second ?: allLensesLabel,
                        options = lensLabels.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { selected ->
                            lensLabels.firstOrNull { it.second == selected }?.let {
                                lensId = it.first
                            }
                        }
                    )
                } else {
                    if (settings.keys.isEmpty()) {
                        Text(
                            text = stringResource(R.string.settings_custom_vendor_keys_empty),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 14.sp,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        settings.keys.forEachIndexed { index, key ->
                            if (index > 0) {
                                HorizontalDivider(
                                    color = Color.White.copy(alpha = 0.08f),
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                            }
                            val keyTargetLabel = when (key.target) {
                                CustomVendorKeyTarget.CAPTURE_REQUEST -> captureTargetLabel
                                CustomVendorKeyTarget.SESSION_PARAMETER -> sessionTargetLabel
                            }
                            val keyTypeLabel = when (key.valueType) {
                                CustomVendorKeyValueType.INT32 -> int32TypeLabel
                                CustomVendorKeyValueType.U8 -> u8TypeLabel
                            }
                            val keyLensLabel = lensLabels.firstOrNull { it.first == key.lensId }
                                ?.second
                                ?: key.lensId.orEmpty()

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable { beginEdit(key) }
                                        .padding(vertical = 6.dp)
                                ) {
                                    Text(
                                        text = key.keyName,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(
                                            R.string.settings_custom_vendor_key_summary,
                                            keyTargetLabel,
                                            keyTypeLabel,
                                            key.normalizedValue,
                                            keyLensLabel
                                        ),
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp
                                    )
                                }
                                IconButton(onClick = { beginEdit(key) }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.edit),
                                        tint = Color.White.copy(alpha = 0.7f)
                                    )
                                }
                                IconButton(onClick = { onDelete(key.id) }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.delete),
                                        tint = Color(0xFFFF8A80)
                                    )
                                }
                            }
                        }
                    }

                    TextButton(
                        onClick = ::beginAdd,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_custom_vendor_key_add))
                    }
                }
            }
        },
        confirmButton = {
            if (showEditor) {
                TextButton(
                    enabled = isDraftValid,
                    onClick = {
                        val validValue = parsedValue ?: return@TextButton
                        onSave(
                            CustomVendorKey(
                                id = editingId ?: UUID.randomUUID().toString(),
                                keyName = normalizedKeyName,
                                target = target,
                                valueType = valueType,
                                value = validValue,
                                lensId = lensId
                            )
                        )
                        showEditor = false
                    }
                ) {
                    Text(stringResource(R.string.save))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.close))
                }
            }
        },
        dismissButton = if (showEditor) {
            {
                TextButton(onClick = { showEditor = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        } else {
            null
        }
    )
}

@Composable
private fun customVendorKeyTextFieldColors() =
    androidx.compose.material3.OutlinedTextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedBorderColor = AccentColor,
        unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
        focusedLabelColor = AccentColor,
        unfocusedLabelColor = Color.White.copy(alpha = 0.6f),
        focusedSupportingTextColor = Color.White.copy(alpha = 0.55f),
        unfocusedSupportingTextColor = Color.White.copy(alpha = 0.55f),
        errorTextColor = Color.White,
        errorSupportingTextColor = Color(0xFFFF8A80),
        errorBorderColor = Color(0xFFFF8A80),
        cursorColor = AccentColor
    )

/**
 * Physical camera selected for external-lens stabilization calibration.
 */
internal data class ExternalLensStabilizationOption(
    val cameraId: String,
    val lensFacing: Int,
    val focalLength35mmEquivalent: Float,
)

internal fun externalLensStabilizationOptions(
    availableCameras: List<CameraInfo>,
): List<ExternalLensStabilizationOption> = buildList {
    availableCameras
        .filter {
            !it.isVirtualIszLens &&
                it.lensFacing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
        }
        .forEach { camera ->
            val fixedPhysicalCameraId = camera.outputPhysicalCameraId
            when {
                fixedPhysicalCameraId != null -> {
                    val physical = camera.physicalCameras.firstOrNull {
                        it.cameraId == fixedPhysicalCameraId
                    }
                    add(
                        ExternalLensStabilizationOption(
                            cameraId = fixedPhysicalCameraId,
                            lensFacing = camera.lensFacing,
                            focalLength35mmEquivalent =
                                physical?.focalLength35mmEquivalent
                                    ?.takeIf { it > 0f }
                                    ?: camera.focalLength35mmEquivalent,
                        )
                    )
                }

                camera.physicalCameras.isNotEmpty() -> {
                    camera.physicalCameras.forEach { physical ->
                        add(
                            ExternalLensStabilizationOption(
                                cameraId = physical.cameraId,
                                lensFacing = camera.lensFacing,
                                focalLength35mmEquivalent =
                                    physical.focalLength35mmEquivalent,
                            )
                        )
                    }
                }

                else -> add(
                    ExternalLensStabilizationOption(
                        cameraId = camera.cameraId,
                        lensFacing = camera.lensFacing,
                        focalLength35mmEquivalent = camera.focalLength35mmEquivalent,
                    )
                )
            }
        }
}.filter { it.cameraId.isNotBlank() }
    .distinctBy { it.cameraId }
    .sortedWith(
        compareBy<ExternalLensStabilizationOption> {
            it.focalLength35mmEquivalent.takeIf { focal -> focal > 0f } ?: Float.MAX_VALUE
        }.thenBy { it.cameraId }
    )

@Composable
internal fun externalLensStabilizationLabel(
    option: ExternalLensStabilizationOption,
): String {
    val prefix = when (option.lensFacing) {
        android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK ->
            stringResource(R.string.rear_camera)
        android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT ->
            stringResource(R.string.front_camera)
        else -> stringResource(R.string.camera)
    }
    val focalLength = if (option.focalLength35mmEquivalent > 0f) {
        stringResource(
            R.string.settings_isz_lens_focal_length,
            option.focalLength35mmEquivalent.roundToInt(),
        )
    } else {
        stringResource(R.string.settings_isz_lens_unknown_focal_length)
    }
    return stringResource(
        R.string.settings_isz_lens_label,
        prefix,
        option.cameraId,
        focalLength,
    )
}

@Composable
internal fun ExternalLensStabilizationDialog(
    availableCameras: List<CameraInfo>,
    currentConfig: ExternalLensStabilizationConfig,
    onApply: (ExternalLensStabilizationConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val discoveredOptions = remember(availableCameras) {
        externalLensStabilizationOptions(availableCameras)
    }
    val options = remember(discoveredOptions, currentConfig.physicalCameraId) {
        if (currentConfig.isEnabled &&
            discoveredOptions.none { it.cameraId == currentConfig.physicalCameraId }
        ) {
            discoveredOptions + ExternalLensStabilizationOption(
                cameraId = currentConfig.physicalCameraId,
                lensFacing = android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK,
                focalLength35mmEquivalent = 0f,
            )
        } else {
            discoveredOptions
        }
    }
    var enabled by remember(currentConfig) { mutableStateOf(currentConfig.isEnabled) }
    var inverted by remember(currentConfig) { mutableStateOf(currentConfig.inverted) }
    var selectedCameraId by remember(options, currentConfig) {
        mutableStateOf(
            currentConfig.physicalCameraId.takeIf { configuredId ->
                options.any { it.cameraId == configuredId }
            } ?: options.firstOrNull()?.cameraId.orEmpty()
        )
    }
    var magnificationText by remember(currentConfig) {
        mutableStateOf(
            editableExternalLensMagnification(
                currentConfig.magnification.takeIf { currentConfig.isEnabled } ?: 2f
            )
        )
    }
    val magnification = magnificationText.replace(',', '.').toFloatOrNull()
    val magnificationValid = magnification != null &&
        magnification.isFinite() && magnification > MIN_EXTERNAL_LENS_MAGNIFICATION
    val lensLabels = options.map { it.cameraId to externalLensStabilizationLabel(it) }
    val selectedLensLabel = lensLabels.firstOrNull { it.first == selectedCameraId }
        ?.second.orEmpty()
    val canApply = !enabled ||
        (selectedCameraId.isNotBlank() && magnificationValid)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A1A1A),
        title = { Text(stringResource(R.string.settings_external_lens_stabilization)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                SwitchSettingItem(
                    title = stringResource(
                        R.string.settings_external_lens_stabilization_enabled
                    ),
                    description = stringResource(
                        R.string.settings_external_lens_stabilization_enabled_description
                    ),
                    checked = enabled,
                    enabled = options.isNotEmpty(),
                    onCheckedChange = { enabled = it },
                )

                if (options.isEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(
                            R.string.settings_external_lens_stabilization_no_physical_lens
                        ),
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                } else if (enabled) {
                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    DropdownSettingItem(
                        title = stringResource(
                            R.string.settings_external_lens_stabilization_physical_lens
                        ),
                        description = stringResource(
                            R.string.settings_external_lens_stabilization_physical_lens_description
                        ),
                        value = selectedLensLabel,
                        options = lensLabels.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { label ->
                            lensLabels.firstOrNull { it.second == label }?.let {
                                selectedCameraId = it.first
                            }
                        },
                    )

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    SwitchSettingItem(
                        title = stringResource(R.string.settings_external_lens_stabilization_inverted),
                        description = stringResource(
                            R.string.settings_external_lens_stabilization_inverted_description
                        ),
                        checked = inverted,
                        onCheckedChange = { inverted = it },
                    )

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    QualityLevelSetting(
                        title = stringResource(
                            R.string.settings_external_lens_stabilization_magnification
                        ),
                        description = stringResource(
                            R.string.settings_external_lens_stabilization_magnification_description
                        ),
                        levels = listOf(1.5f, 2f, 3f).map {
                            it to externalLensMagnificationLabel(it)
                        },
                        currentLevel = magnification ?: Float.NaN,
                        onLevelSelected = {
                            magnificationText = editableExternalLensMagnification(it)
                        },
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = magnificationText,
                        onValueChange = {
                            magnificationText = sanitizeExternalLensMagnificationInput(it)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(
                                stringResource(
                                    R.string.settings_external_lens_stabilization_custom_magnification
                                )
                            )
                        },
                        supportingText = {
                            Text(
                                stringResource(
                                    if (magnificationValid) {
                                        R.string.settings_external_lens_stabilization_custom_magnification_hint
                                    } else {
                                        R.string.settings_external_lens_stabilization_magnification_error
                                    },
                                )
                            )
                        },
                        isError = !magnificationValid,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        colors = customVendorKeyTextFieldColors(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canApply,
                onClick = {
                    onApply(
                        if (enabled) {
                            ExternalLensStabilizationConfig(
                                physicalCameraId = selectedCameraId,
                                magnification = requireNotNull(magnification),
                                inverted = inverted,
                            ).normalized()
                        } else {
                            ExternalLensStabilizationConfig.Disabled
                        }
                    )
                },
            ) {
                Text(stringResource(R.string.settings_external_lens_stabilization_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
internal fun externalLensMagnificationLabel(magnification: Float): String =
    stringResource(
        R.string.settings_external_lens_stabilization_magnification_value,
        editableExternalLensMagnification(magnification),
    )

private fun editableExternalLensMagnification(magnification: Float): String =
    magnification.toString().toBigDecimal().stripTrailingZeros().toPlainString()

private fun sanitizeExternalLensMagnificationInput(value: String): String {
    val normalized = value.replace(',', '.')
    val result = StringBuilder()
    var decimalSeen = false
    normalized.forEach { character ->
        when {
            character.isDigit() -> result.append(character)
            character == '.' && !decimalSeen -> {
                decimalSeen = true
                result.append(character)
            }
        }
    }
    return result.toString()
}

/**
 * 图像质量等级设置（通用组件）
 */
@Composable
internal fun AddIszLensDialog(
    availableCameras: List<CameraInfo>,
    iszLensConfigs: List<IszLensConfig>,
    iszLensIdAliases: Map<String, String>,
    vendorCaptureSettingsByLens: VendorCaptureSettingsByLens,
    onAddLens: (String, Float, Boolean, RawBlackBorderCrop, IszRawDngMetadataCorrections, VendorCaptureSettings) -> Unit,
    onRemoveLens: (IszLensConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val baseLensCandidates = availableCameras.filter {
        it.lensType != LensType.FRONT &&
            it.lensType != LensType.BACK_MACRO &&
            !it.isVirtualIszLens
    }
    var selectedBaseCameraId by remember(baseLensCandidates) {
        mutableStateOf(baseLensCandidates.firstOrNull()?.cameraId.orEmpty())
    }
    var selectedIszZoomRatio by remember { mutableStateOf(1f) }
    var isMacroLens by remember { mutableStateOf(false) }
    var rawBlackBorderCropLeftText by remember { mutableStateOf("0") }
    var rawBlackBorderCropTopText by remember { mutableStateOf("0") }
    var rawBlackBorderCropRightText by remember { mutableStateOf("0") }
    var rawBlackBorderCropBottomText by remember { mutableStateOf("0") }
    var rawBlackLevelMode by remember { mutableStateOf(RawCfaCorrection.MODE_DEFAULT) }
    var rawCustomBlackLevel by remember { mutableStateOf(0f) }
    var rawWhiteLevelMode by remember { mutableStateOf(RawWhiteLevelCorrection.MODE_DEFAULT) }
    var rawCustomWhiteLevel by remember { mutableStateOf(0f) }
    var rawCfaCorrectionMode by remember { mutableStateOf(RawCfaCorrection.MODE_DEFAULT) }
    var settings by remember {
        mutableStateOf(
            VendorCaptureSettings(emptyMap())
        )
    }

    LaunchedEffect(baseLensCandidates) {
        if (baseLensCandidates.none { it.cameraId == selectedBaseCameraId }) {
            selectedBaseCameraId = baseLensCandidates.firstOrNull()?.cameraId.orEmpty()
        }
    }

    val selectedBaseCamera = baseLensCandidates.firstOrNull { it.cameraId == selectedBaseCameraId }
    val selectedBaseLabel = selectedBaseCamera?.let { iszBaseLensLabel(it) }.orEmpty()
    val baseLensLabels = baseLensCandidates.map { it.cameraId to iszBaseLensLabel(it) }
    val virtualLensId = IszLensConfig(
        selectedBaseCameraId,
        selectedIszZoomRatio,
        vendorCaptureProfileId = settings.toVirtualLensProfileId(),
    ).withAssignedCameraId(iszLensConfigs, iszLensIdAliases).virtualCameraId
    val virtualLensName = selectedBaseCamera?.let {
        stringResource(
            R.string.settings_isz_virtual_lens_name,
            iszBaseLensLabel(it),
            IszLensConfig.displayRatioLabel(selectedIszZoomRatio),
            IszLensConfig.displayRatioLabel(it.displayIntrinsicZoomRatio * selectedIszZoomRatio)
        )
    } ?: virtualLensId
    val portraitRawBlackBorderCrop = IszLensConfig.sanitizeRawBlackBorderCrop(
        RawBlackBorderCrop(
            leftPx = rawBlackBorderCropLeftText.toIntOrNull() ?: 0,
            topPx = rawBlackBorderCropTopText.toIntOrNull() ?: 0,
            rightPx = rawBlackBorderCropRightText.toIntOrNull() ?: 0,
            bottomPx = rawBlackBorderCropBottomText.toIntOrNull() ?: 0
        )
    )
    val rawDngMetadataCorrections = IszRawDngMetadataCorrections(
        blackLevelMode = rawBlackLevelMode,
        customBlackLevel = rawCustomBlackLevel,
        whiteLevelMode = rawWhiteLevelMode,
        customWhiteLevel = rawCustomWhiteLevel,
        cfaCorrectionMode = rawCfaCorrectionMode
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A1A1A),
        title = { Text(stringResource(R.string.settings_add_isz_lens)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                if (baseLensCandidates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_isz_lens_no_physical_lens),
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                } else {
                    DropdownSettingItem(
                        title = stringResource(R.string.settings_isz_base_lens),
                        description = stringResource(R.string.settings_isz_base_lens_description),
                        value = selectedBaseLabel,
                        options = baseLensLabels.map { it.second },
                        isLoading = false,
                        onExpanded = {},
                        onOptionSelected = { label ->
                            baseLensLabels.firstOrNull { it.second == label }?.let {
                                selectedBaseCameraId = it.first
                            }
                        }
                    )

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    QualityLevelSetting(
                        title = stringResource(R.string.settings_isz_zoom_ratio),
                        description = stringResource(R.string.settings_isz_zoom_ratio_description),
                        levels = listOf(1f, 2f, 4f)
                            .map { it to IszLensConfig.displayRatioLabel(it) },
                        currentLevel = selectedIszZoomRatio,
                        onLevelSelected = { selectedIszZoomRatio = it }
                    )

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    SwitchSettingItem(
                        title = stringResource(R.string.settings_isz_macro_lens),
                        description = stringResource(R.string.settings_isz_macro_lens_description),
                        checked = isMacroLens,
                        onCheckedChange = { isMacroLens = it }
                    )

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    Text(
                        text = stringResource(R.string.settings_isz_raw_black_border_crop),
                        color = Color.White,
                        fontSize = 14.sp
                    )
                    Text(
                        text = stringResource(R.string.settings_isz_raw_black_border_crop_description),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RawBlackBorderCropField(
                                value = rawBlackBorderCropLeftText,
                                onValueChange = { rawBlackBorderCropLeftText = it },
                                label = stringResource(R.string.settings_isz_raw_black_border_crop_left),
                                modifier = Modifier.weight(1f)
                            )
                            RawBlackBorderCropField(
                                value = rawBlackBorderCropTopText,
                                onValueChange = { rawBlackBorderCropTopText = it },
                                label = stringResource(R.string.settings_isz_raw_black_border_crop_top),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            RawBlackBorderCropField(
                                value = rawBlackBorderCropRightText,
                                onValueChange = { rawBlackBorderCropRightText = it },
                                label = stringResource(R.string.settings_isz_raw_black_border_crop_right),
                                modifier = Modifier.weight(1f)
                            )
                            RawBlackBorderCropField(
                                value = rawBlackBorderCropBottomText,
                                onValueChange = { rawBlackBorderCropBottomText = it },
                                label = stringResource(R.string.settings_isz_raw_black_border_crop_bottom),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    RawDngMetadataCorrectionSettings(
                        rawBlackLevelMode = rawBlackLevelMode,
                        rawCustomBlackLevel = rawCustomBlackLevel,
                        rawWhiteLevelMode = rawWhiteLevelMode,
                        rawCustomWhiteLevel = rawCustomWhiteLevel,
                        rawCfaCorrectionMode = rawCfaCorrectionMode,
                        onRawBlackLevelModeChange = { rawBlackLevelMode = it },
                        onRawCustomBlackLevelChange = { rawCustomBlackLevel = it },
                        onRawWhiteLevelModeChange = { rawWhiteLevelMode = it },
                        onRawCustomWhiteLevelChange = { rawCustomWhiteLevel = it },
                        onRawCfaCorrectionModeChange = { rawCfaCorrectionMode = it }
                    )

                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    VendorCaptureSettingsPanel(
                        currentLensId = virtualLensId,
                        currentLensName = virtualLensName,
                        settings = settings,
                        onSettingsChange = { settings = it }
                    )
                }

                if (iszLensConfigs.isNotEmpty()) {
                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.1f),
                        modifier = Modifier.padding(vertical = 12.dp)
                    )

                    Text(
                        text = stringResource(R.string.settings_isz_added_lenses),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    iszLensConfigs.forEach { config ->
                        val baseCamera = availableCameras.firstOrNull { it.cameraId == config.baseCameraId }
                        val portraitCrop = baseCamera?.let {
                            config.rawBlackBorderCropForPortraitDisplay(it.sensorOrientation)
                        } ?: config.rawBlackBorderCrop
                        val baseName = baseCamera?.let { iszBaseLensLabel(it) } ?: config.baseCameraId
                        val displayRatio = baseCamera?.let {
                            IszLensConfig.displayRatioLabel(it.displayIntrinsicZoomRatio * config.iszZoomRatio)
                        } ?: IszLensConfig.displayRatioLabel(config.iszZoomRatio)
                        val vendorSettings = vendorCaptureSettingsByLens.settingsFor(config.virtualCameraId)
                        val vendorProfileSummary = vendorCaptureSettingsSummary(vendorSettings)
                        val lensKind = stringResource(
                            if (config.isMacro) {
                                R.string.settings_isz_lens_kind_macro
                            } else {
                                R.string.settings_isz_lens_kind_normal
                            }
                        )
                        ExistingIszLensRow(
                            title = stringResource(
                                R.string.settings_isz_existing_lens_title,
                                baseName,
                                IszLensConfig.displayRatioLabel(config.iszZoomRatio)
                            ),
                            description = stringResource(
                                R.string.settings_isz_existing_lens_description,
                                config.virtualCameraId,
                                displayRatio,
                                lensKind,
                                vendorProfileSummary,
                                stringResource(
                                    R.string.settings_isz_raw_black_border_crop_summary,
                                    portraitCrop.leftPx,
                                    portraitCrop.topPx,
                                    portraitCrop.rightPx,
                                    portraitCrop.bottomPx
                                )
                            ),
                            onRemove = { onRemoveLens(config) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onAddLens(
                        selectedBaseCameraId,
                        selectedIszZoomRatio,
                        isMacroLens,
                        portraitRawBlackBorderCrop,
                        rawDngMetadataCorrections,
                        settings
                    )
                },
                enabled = selectedBaseCameraId.isNotBlank()
            ) {
                Text(stringResource(R.string.settings_isz_add_lens_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
private fun RawBlackBorderCropField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier
) {
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = { newValue ->
            onValueChange(newValue.filter { it.isDigit() }.take(4))
        },
        modifier = modifier,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedBorderColor = AccentColor,
            unfocusedBorderColor = Color.White.copy(alpha = 0.2f),
            focusedLabelColor = AccentColor,
            unfocusedLabelColor = Color.White.copy(alpha = 0.6f),
            cursorColor = AccentColor
        )
    )
}

@Composable
private fun ExistingIszLensRow(
    title: String,
    description: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }

        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.delete),
                tint = Color.White.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun iszBaseLensLabel(camera: CameraInfo): String {
    val prefix = when (camera.lensFacing) {
        android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK -> stringResource(R.string.rear_camera)
        android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT -> stringResource(R.string.front_camera)
        else -> stringResource(R.string.camera)
    }
    val focalLength = if (camera.focalLength35mmEquivalent > 0) {
        stringResource(R.string.settings_isz_lens_focal_length, camera.focalLength35mmEquivalent.roundToInt())
    } else {
        stringResource(R.string.settings_isz_lens_unknown_focal_length)
    }
    return stringResource(R.string.settings_isz_lens_label, prefix, camera.cameraId, focalLength)
}

@Composable
private fun vendorCaptureSettingsSummary(settings: VendorCaptureSettings): String {
    if (!settings.isEnabled) {
        return stringResource(R.string.settings_isz_vendor_profile_none)
    }

    val parts = mutableListOf<String>()
    for ((key, value) in settings.values.entries.sortedBy { it.key.ordinal }) {
        parts += stringResource(
            R.string.settings_isz_vendor_profile_entry,
            key.displayName(),
            key.normalizeValue(value)
        )
    }
    return parts.joinToString(" / ")
}
