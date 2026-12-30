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

@Composable
internal fun SettingsCategoryOverview(
    showPremium: Boolean,
    onPremiumClick: () -> Unit,
    onPageSelected: (SettingsPage) -> Unit
) {
    if (showPremium) {
        PremiumCard(onClick = onPremiumClick)
        Spacer(modifier = Modifier.height(24.dp))
    }

    SettingsSection(title = stringResource(R.string.settings_tab_camera)) {
        NavigationSettingItem(
            title = stringResource(R.string.settings_section_assist),
            description = listOf(
                stringResource(R.string.settings_grid_lines),
                stringResource(R.string.settings_level_indicator),
                stringResource(R.string.settings_focus_peaking),
                stringResource(R.string.settings_focus_magnifier)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.ASSIST) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_focus_lens),
            description = listOf(
                stringResource(R.string.settings_eye_focus),
                stringResource(R.string.settings_default_focal_length),
                stringResource(R.string.settings_camera_orientation),
                stringResource(R.string.settings_add_isz_lens)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.FOCUS_LENS) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_capture_storage),
            description = listOf(
                stringResource(R.string.settings_top_sheet_aspect_ratios),
                stringResource(R.string.settings_multiple_exposure_count),
                stringResource(R.string.settings_photo_quality),
                stringResource(R.string.settings_auto_save),
                stringResource(R.string.settings_save_location)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.CAPTURE_STORAGE) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_video),
            description = listOf(
                stringResource(R.string.settings_nr_level),
                stringResource(R.string.settings_edge_level),
                stringResource(R.string.settings_separate_video_lut),
                stringResource(R.string.settings_video_lock_lens),
                stringResource(R.string.settings_video_lock_white_balance),
                stringResource(
                    R.string.settings_storage_path_title,
                    stringResource(R.string.settings_storage_path_video_title_arg)
                )
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.VIDEO) }
        )

    }

    Spacer(modifier = Modifier.height(24.dp))

    SettingsSection(title = stringResource(R.string.imaging)) {
        NavigationSettingItem(
            title = stringResource(R.string.settings_section_photo_mode),
            description = listOf(
                stringResource(R.string.settings_photo_capture_template),
                stringResource(R.string.settings_photo_capture_intent),
                stringResource(R.string.settings_multi_frame_denoise_frame_count),
                stringResource(R.string.settings_jpg_multi_frame_denoise_output_scale),
                stringResource(R.string.settings_nr_level),
                stringResource(R.string.settings_edge_level)
            ).joinToString(" · "),
            infoText = stringResource(R.string.settings_info_photo_mode),
            onClick = { onPageSelected(SettingsPage.PHOTO_MODE) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_professional_mode),
            description = listOf(
                stringResource(R.string.settings_professional_group_capture_processing),
                stringResource(R.string.settings_professional_group_exposure_dr),
                stringResource(R.string.settings_professional_group_image_quality),
                stringResource(R.string.settings_raw_group_development),
                stringResource(R.string.settings_raw_group_capture_output),
                stringResource(R.string.settings_raw_group_sensor_correction),
            ).joinToString(" · "),
            infoText = stringResource(R.string.settings_info_professional_mode),
            onClick = { onPageSelected(SettingsPage.PROFESSIONAL_MODE) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_monochrome_mode),
            description = listOf(
                stringResource(R.string.settings_monochrome_frame_count),
                stringResource(R.string.monochrome_tone_curve),
                stringResource(R.string.monochrome_optical_filter),
            ).joinToString(" · "),
            infoText = stringResource(R.string.settings_info_monochrome_mode),
            onClick = { onPageSelected(SettingsPage.MONOCHROME_MODE) }
        )

        if (UltraHighResolutionProfiles.isSupportedDevice()) {
            SettingsCategoryDivider()

            NavigationSettingItem(
                title = stringResource(R.string.settings_section_ultra_high_resolution_mode),
                description = listOf(
                    stringResource(R.string.settings_hdr_plus_frame_count),
                    stringResource(R.string.settings_raw_max_default_luma_denoise),
                    stringResource(R.string.settings_raw_max_default_chroma_denoise),
                    stringResource(R.string.settings_sharpening),
                ).joinToString(" · "),
                onClick = { onPageSelected(SettingsPage.ULTRA_HIGH_RESOLUTION_MODE) }
            )
        }

        if (DeviceUtil.canShowPhantom) {
            SettingsCategoryDivider()

            NavigationSettingItem(
                title = stringResource(R.string.phantom),
                description = listOf(
                    stringResource(R.string.settings_phantom_pip_preview),
                    stringResource(R.string.settings_phantom_save_as_new),
                    stringResource(R.string.settings_phantom_frame_title)
                ).joinToString(" · "),
                onClick = { onPageSelected(SettingsPage.PHANTOM) }
            )
        }
    }

    Spacer(modifier = Modifier.height(24.dp))

    SettingsSection(title = stringResource(R.string.settings_tab_system)) {
        NavigationSettingItem(
            title = stringResource(R.string.settings_section_interface),
            description = listOf(
                stringResource(R.string.settings_app_icon),
                stringResource(R.string.settings_background),
                stringResource(R.string.settings_widget_theme),
                stringResource(R.string.settings_develop_animation)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.INTERFACE) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_management),
            description = listOf(
                stringResource(R.string.settings_filter_management),
                stringResource(R.string.settings_frame_management),
                stringResource(R.string.settings_preset_management)
            ).joinToString(" · "),
            infoText = stringResource(R.string.settings_info_content_management),
            onClick = { onPageSelected(SettingsPage.CONTENT_MANAGEMENT) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_system_control),
            description = listOf(
                stringResource(R.string.settings_shutter_sound),
                stringResource(R.string.settings_keep_screen_on),
                stringResource(R.string.settings_screen_hdr),
                stringResource(R.string.settings_volume_key_action)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.SYSTEM_CONTROL) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_data_maintenance),
            description = listOf(
                stringResource(R.string.settings_backup_settings),
                stringResource(R.string.settings_restore_settings)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.DATA_MAINTENANCE) }
        )

        SettingsCategoryDivider()

        NavigationSettingItem(
            title = stringResource(R.string.settings_section_help_about),
            description = listOf(
                stringResource(R.string.settings_log_viewer),
                stringResource(R.string.settings_community_group)
            ).joinToString(" · "),
            onClick = { onPageSelected(SettingsPage.HELP_ABOUT) }
        )
    }
}

@Composable
private fun SettingsCategoryDivider() {
    HorizontalDivider(
        color = Color.White.copy(alpha = 0.1f),
        modifier = Modifier.padding(vertical = 8.dp)
    )
}

/**
 * 设置分组
 */
@Composable
fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    showTitle: Boolean = true,
    isExpandable: Boolean = false,
    isExpanded: Boolean = true,
    onToggleExpand: () -> Unit = {},
    infoText: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val sectionShape = RoundedCornerShape(if (isM3Style) 24.dp else 12.dp)

    Column(modifier = modifier) {
        if (showTitle && !isExpandable) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 12.dp)
            ) {
                Text(
                    text = title,
                    color = if (isM3Style) colorScheme.primary else Color.White.copy(alpha = 0.6f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                if (infoText != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    SettingInfoButton(
                        title = title,
                        body = infoText
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sectionShape)
                .background(if (isM3Style) colorScheme.surfaceContainerLow else Color.White.copy(alpha = 0.05f))
        ) {
            if (isExpandable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onToggleExpand)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Normal
                        )
                        if (description != null) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = description,
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                    if (isExpanded) {
                        Icon(
                            imageVector = AppIcons.ExpandLess,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f)
                        )
                    } else {
                        Icon(
                            imageVector = AppIcons.ExpandMore,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f)
                        )
                    }
                }
            }

            if (!isExpandable || isExpanded) {
                Column(modifier = Modifier.padding(16.dp)) {
                    content()
                }
            }
        }
    }
}

/**
 * 开关设置项
 */
@Composable
fun SwitchSettingItem(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    infoText: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White.copy(alpha = if (enabled) 1f else 0.38f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (infoText != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    SettingInfoButton(
                        title = title,
                        body = infoText,
                        enabled = enabled
                    )
                }
            }
            if (description != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = Color.White.copy(alpha = if (enabled) 0.6f else 0.38f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = OnAccentColor,
                checkedTrackColor = AccentColor,
                uncheckedThumbColor = Color.White.copy(alpha = 0.6f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.2f)
            )
        )
    }
}

/**
 * 文本输入设置项
 */
@Composable
fun TextInputSettingItem(
    title: String,
    description: String? = null,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isSecret: Boolean = false,
) {
    var showDialog by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { showDialog = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            if (description != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
            if (value.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isSecret) "\u2022".repeat(8) else value,
                    color = AccentColor, // 主题色
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.4f)
        )
    }

    if (showDialog) {
        var tempValue by remember { mutableStateOf(value) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(text = title) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = tempValue,
                    onValueChange = { tempValue = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = if (isSecret) {
                        KeyboardOptions(keyboardType = KeyboardType.Password)
                    } else {
                        KeyboardOptions.Default
                    },
                    visualTransformation = if (isSecret) {
                        PasswordVisualTransformation()
                    } else {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    },
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        onValueChange(tempValue)
                        showDialog = false
                    }
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showDialog = false }
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

/**
 * 下拉选择菜单设置项
 */
@Composable
fun DropdownSettingItem(
    title: String,
    description: String? = null,
    value: String,
    options: List<String>,
    isLoading: Boolean,
    onExpanded: () -> Unit,
    onOptionSelected: (String) -> Unit,
    enabled: Boolean = true,
    infoText: String? = null,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val alpha = if (enabled) 1f else 0.4f

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) {
                onExpanded()
                expanded = true
            }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White.copy(alpha = alpha),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (infoText != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    SettingInfoButton(
                        title = title,
                        body = infoText,
                        enabled = enabled
                    )
                }
            }
            if (description != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = Color.White.copy(alpha = 0.6f * alpha),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isLoading && options.isEmpty()) stringResource(R.string.settings_ai_model_loading) else value.ifEmpty {
                    stringResource(
                        R.string.settings_ai_model_select
                    )
                },
                color = AccentColor.copy(alpha = alpha), // 主题色
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Box {
            Icon(
                imageVector = AppIcons.ExpandMore,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.4f)
            )

            DropdownMenu(
                expanded = expanded && enabled,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(Color(0xFF2C2C2E))
            ) {
                if (isLoading) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(R.string.settings_ai_model_fetching),
                                color = Color.White.copy(alpha = 0.6f)
                            )
                        },
                        onClick = { }
                    )
                } else if (options.isEmpty()) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(R.string.settings_ai_model_empty),
                                color = Color.White.copy(alpha = 0.6f)
                            )
                        },
                        onClick = { expanded = false }
                    )
                } else {
                    options.forEach { option ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = option,
                                    color = if (option == value) AccentColor else Color.White
                                )
                            },
                            onClick = {
                                onOptionSelected(option)
                                expanded = false
                            }
                        )
                    }
                }
            }
        }
    }
}


/**
 * 导航设置项（点击后跳转到其他页面）
 */
@Composable
fun NavigationSettingItem(
    title: String,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    showProgress: Boolean = false,
    infoText: String? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    color = Color.White.copy(alpha = if (enabled || showProgress) 1f else 0.5f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (infoText != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    SettingInfoButton(
                        title = title,
                        body = infoText,
                        enabled = enabled
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        if (showProgress) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Color.White.copy(alpha = 0.8f),
                strokeWidth = 2.dp
            )
        } else {
            Icon(
                imageVector = AppIcons.ChevronRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = if (enabled) 0.6f else 0.3f)
            )
        }
    }
}


/**
 * 边框水印设置
 */
@Composable
fun FrameWatermarkSetting(
    title: String,
    description: String,
    availableFrames: List<FrameInfo>,
    currentFrameId: String?,
    onFrameSelected: (String?) -> Unit,
    modifier: Modifier = Modifier
) {

    val frameScrollState = rememberLazyListState()

    LaunchedEffect(currentFrameId, availableFrames) {
        val selectedIndex = currentFrameId
            ?.let { frameId -> availableFrames.indexOfFirst { it.id == frameId } }
            ?.takeIf { it >= 0 }
            ?.plus(1)
            ?: 0
        frameScrollState.animateScrollToItem(selectedIndex)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        // 边框选择器
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            state = frameScrollState
        ) {
            // "无边框" 选项
            item {
                FrameItem(
                    name = stringResource(R.string.none),
                    isSelected = currentFrameId == null,
                    onClick = { onFrameSelected(null) },
                    isNone = true
                )
            }

            // 边框列表
            items(availableFrames) { frame ->
                FrameItem(
                    name = frame.name,
                    isSelected = currentFrameId == frame.id,
                    onClick = { onFrameSelected(frame.id) }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = description,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp
        )
    }
}


/**
 * 单个边框选项
 */
@Composable
private fun FrameItem(
    name: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    isNone: Boolean = false,
    modifier: Modifier = Modifier
) {
    val backgroundColor = if (isSelected) {
        Color.White.copy(alpha = 0.3f)
    } else {
        Color.Transparent
    }

    val borderColor = if (isSelected) {
        Color.White
    } else {
        Color.Gray.copy(alpha = 0.5f)
    }

    Column(
        modifier = modifier
            .width(60.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(backgroundColor)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // 预览区域
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (isNone) Color.DarkGray else Color.White.copy(alpha = 0.2f))
                .then(
                    if (!isNone) {
                        Modifier.border(
                            width = 2.dp,
                            color = Color.White.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(4.dp)
                        )
                    } else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isNone) {
                Icon(
                    imageVector = AppIcons.FilterNone,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(24.dp)
                )
            } else {
                // 模拟边框预览
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(4.dp)
                        .background(Color.Gray.copy(alpha = 0.5f))
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(12.dp)
                        .background(Color.White.copy(alpha = 0.8f))
                )
            }

            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.4f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = stringResource(R.string.selected),
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 名称
        Text(
            text = name,
            color = Color.White,
            fontSize = 9.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun PremiumCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(PremiumGold, PremiumAmber)
                    )
                )
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_premium_title),
                        color = Color.Black,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.settings_premium_description),
                        color = Color.Black.copy(alpha = 0.7f),
                        fontSize = 13.sp
                    )
                }

                Icon(
                    imageVector = Icons.Default.Check, // Reuse an icon or add Star
                    contentDescription = null,
                    tint = Color.Black,
                    modifier = Modifier
                        .size(40.dp)
                        .background(Color.Black.copy(alpha = 0.1f), CircleShape)
                        .padding(8.dp)
                )
            }
        }
    }
}

@Composable
internal fun VendorCaptureSettingsPanel(
    currentLensId: String,
    currentLensName: String,
    settings: VendorCaptureSettings,
    onSettingsChange: (VendorCaptureSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_vendor_capture_title),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            text = stringResource(R.string.settings_vendor_capture_description, currentLensName),
            color = Color(0xFFFFB74D),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        VendorCaptureKey.entries.forEachIndexed { index, key ->
            if (index > 0) {
                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.08f),
                    modifier = Modifier.padding(vertical = 10.dp)
                )
            }
            VendorCaptureKeySettingItem(
                key = key,
                currentLensId = currentLensId,
                settings = settings,
                onSettingsChange = onSettingsChange
            )
        }
    }
}

@Composable
private fun VendorCaptureKeySettingItem(
    key: VendorCaptureKey,
    currentLensId: String,
    settings: VendorCaptureSettings,
    onSettingsChange: (VendorCaptureSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    val enabled = settings.isEnabled(key)
    val currentValue = settings.valueFor(key)
    var valueText by remember(key, currentLensId, currentValue) { mutableStateOf(currentValue.toString()) }
    val parsedValue = valueText.toIntOrNull()
    val isValueValid = parsedValue != null && key.normalizeValue(parsedValue) == parsedValue
    val description = key.requestKeyName
    val valueRangeDescription = when (key.valueType) {
        VendorCaptureValueType.INT -> stringResource(R.string.settings_vendor_capture_int_value)
        VendorCaptureValueType.BYTE -> stringResource(R.string.settings_vendor_capture_byte_value)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = key.displayName(),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Switch(
                checked = enabled,
                onCheckedChange = { checked ->
                    val value = parsedValue?.let { key.normalizeValue(it) } ?: key.defaultValue
                    onSettingsChange(settings.withOverride(key, checked, value))
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = OnAccentColor,
                    checkedTrackColor = AccentColor,
                    uncheckedThumbColor = Color.White.copy(alpha = 0.6f),
                    uncheckedTrackColor = Color.White.copy(alpha = 0.2f)
                )
            )
        }

        if (enabled) {
            Spacer(modifier = Modifier.height(10.dp))
            androidx.compose.material3.OutlinedTextField(
                value = valueText,
                onValueChange = { newValue ->
                    valueText = newValue
                    val updatedValue = newValue.toIntOrNull()
                    if (updatedValue != null && key.normalizeValue(updatedValue) == updatedValue) {
                        onSettingsChange(settings.withValue(key, updatedValue))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.settings_vendor_capture_value_label)) },
                supportingText = {
                    Text(
                        text = if (isValueValid) {
                            valueRangeDescription
                        } else {
                            stringResource(R.string.settings_vendor_capture_invalid_value)
                        }
                    )
                },
                isError = !isValueValid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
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
            )
        }
    }
}

@Composable
internal fun VendorCaptureKey.displayName(): String {
    return when (this) {
        VendorCaptureKey.INSENSOR_ZOOM -> stringResource(R.string.settings_vendor_capture_insensor_zoom)
        VendorCaptureKey.QCOM_SENSOR_CURRENT_MODE -> stringResource(R.string.settings_vendor_capture_qcom_sensor_mode)
        VendorCaptureKey.VIVO_FORCE_SENSOR_MODE -> stringResource(R.string.settings_vendor_capture_vivo_sensor_mode)
        VendorCaptureKey.MTK_RAW_BPP -> stringResource(R.string.settings_vendor_capture_mtk_raw_bpp)
        VendorCaptureKey.OPLUS_AGINGTEST_MODE_SELECT -> stringResource(R.string.settings_vendor_capture_oplus_agingtest_mode)
    }
}

@Composable
fun <T> QualityLevelSetting(
    title: String?,
    description: String?,
    levels: List<Pair<T, String>>,
    currentLevel: T,
    onLevelSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLevelEnabled: (T) -> Boolean = { true },
    infoText: String? = null,
) {

    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 4.dp)
            ) {
                Text(
                    text = title,
                    color = Color.White.copy(alpha = if (enabled) 1f else 0.38f),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (infoText != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    SettingInfoButton(
                        title = title,
                        body = infoText,
                        enabled = enabled
                    )
                }
            }
        }
        if (description != null) {
            Text(
                text = description,
                color = Color.White.copy(alpha = if (enabled) 0.6f else 0.38f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            levels.forEach { (level, label) ->
                val isSelected = currentLevel == level
                val levelEnabled = enabled && isLevelEnabled(level)
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSelected) AccentColor.copy(alpha = if (levelEnabled) 1f else 0.38f)
                            else Color.White.copy(alpha = if (levelEnabled) 0.1f else 0.04f)
                        )
                        .clickable(enabled = levelEnabled) { onLevelSelected(level) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = (if (isSelected) OnAccentColor else Color.White)
                            .copy(alpha = if (levelEnabled) 1f else 0.38f),
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .widthIn(min = 44.dp)
                    )
                }
            }
        }
    }
}

internal fun android.content.Context.findActivity(): android.app.Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is android.app.Activity) return context
        context = context.baseContext
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RawDngMetadataCorrectionSetting(
    cameras: List<CameraInfo>,
    blackLevelModes: Map<String, String>,
    customBlackLevels: Map<String, Float>,
    whiteLevelModes: Map<String, String>,
    customWhiteLevels: Map<String, Float>,
    cfaCorrectionModes: Map<String, String>,
    onCorrectionsChange: (cameraId: String, corrections: IszRawDngMetadataCorrections) -> Unit,
    modifier: Modifier = Modifier
) {
    val lensOptions = rawDcpLensOptions(cameras)
    var showSheet by remember { mutableStateOf(false) }
    var selectingLensId by remember { mutableStateOf<String?>(null) }
    var editingCorrections by remember { mutableStateOf<IszRawDngMetadataCorrections?>(null) }

    fun correctionsFor(cameraId: String) = IszRawDngMetadataCorrections(
        blackLevelMode = blackLevelModes[cameraId] ?: RawCfaCorrection.MODE_DEFAULT,
        customBlackLevel = customBlackLevels[cameraId] ?: 0f,
        whiteLevelMode = whiteLevelModes[cameraId] ?: RawWhiteLevelCorrection.MODE_DEFAULT,
        customWhiteLevel = customWhiteLevels[cameraId] ?: 0f,
        cfaCorrectionMode = cfaCorrectionModes[cameraId] ?: RawCfaCorrection.MODE_DEFAULT
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = lensOptions.isNotEmpty()) { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_raw_dng_metadata_corrections),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_raw_dng_metadata_corrections_description),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (lensOptions.isNotEmpty()) 0.6f else 0.25f)
        )
    }

    if (showSheet) {
        val selectedLens = lensOptions.firstOrNull { it.id == selectingLensId }
        AppModalBottomSheet(
            onDismissRequest = {
                showSheet = false
                selectingLensId = null
                editingCorrections = null
            },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedLens != null) {
                        IconButton(
                            onClick = {
                                selectingLensId = null
                                editingCorrections = null
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.back),
                                tint = Color.White.copy(alpha = 0.8f)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = selectedLens?.label
                            ?: stringResource(R.string.settings_raw_dng_metadata_corrections),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedLens == null) {
                        items(lensOptions, key = { it.id }) { lens ->
                            val corrections = correctionsFor(lens.id)
                            RawDngMetadataCorrectionLensItem(
                                name = lens.label,
                                summary = rawDngMetadataCorrectionSummary(corrections),
                                isCorrected = corrections.blackLevelMode != RawCfaCorrection.MODE_DEFAULT ||
                                    corrections.whiteLevelMode != RawWhiteLevelCorrection.MODE_DEFAULT ||
                                    corrections.cfaCorrectionMode != RawCfaCorrection.MODE_DEFAULT,
                                onClick = {
                                    editingCorrections = corrections
                                    selectingLensId = lens.id
                                }
                            )
                        }
                    } else {
                        item {
                            val corrections = editingCorrections ?: correctionsFor(selectedLens.id)
                            fun saveCorrections(updated: IszRawDngMetadataCorrections) {
                                editingCorrections = updated
                                onCorrectionsChange(selectedLens.id, updated)
                            }
                            RawDngMetadataCorrectionSettings(
                                rawBlackLevelMode = corrections.blackLevelMode,
                                rawCustomBlackLevel = corrections.customBlackLevel,
                                rawWhiteLevelMode = corrections.whiteLevelMode,
                                rawCustomWhiteLevel = corrections.customWhiteLevel,
                                rawCfaCorrectionMode = corrections.cfaCorrectionMode,
                                onRawBlackLevelModeChange = {
                                    saveCorrections(corrections.copy(blackLevelMode = it))
                                },
                                onRawCustomBlackLevelChange = {
                                    saveCorrections(corrections.copy(customBlackLevel = it))
                                },
                                onRawWhiteLevelModeChange = {
                                    saveCorrections(corrections.copy(whiteLevelMode = it))
                                },
                                onRawCustomWhiteLevelChange = {
                                    saveCorrections(corrections.copy(customWhiteLevel = it))
                                },
                                onRawCfaCorrectionModeChange = {
                                    saveCorrections(corrections.copy(cfaCorrectionMode = it))
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RawDngMetadataCorrectionLensItem(
    name: String,
    summary: String,
    isCorrected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isCorrected) AccentColor.copy(alpha = 0.12f) else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = if (isCorrected) AccentColor else Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = summary,
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.5f)
        )
    }
}

@Composable
private fun rawDngMetadataCorrectionSummary(
    corrections: IszRawDngMetadataCorrections
): String {
    val cfa = when (corrections.cfaCorrectionMode) {
        RawCfaCorrection.MODE_2X2_RGGB -> stringResource(R.string.settings_cfa_correction_2x2_rggb)
        RawCfaCorrection.MODE_2X2_GRBG -> stringResource(R.string.settings_cfa_correction_2x2_grbg)
        RawCfaCorrection.MODE_2X2_GBRG -> stringResource(R.string.settings_cfa_correction_2x2_gbrg)
        RawCfaCorrection.MODE_2X2_BGGR -> stringResource(R.string.settings_cfa_correction_2x2_bggr)
        RawCfaCorrection.MODE_4X4_RGGB -> stringResource(R.string.settings_cfa_correction_4x4_rggb)
        RawCfaCorrection.MODE_4X4_GRBG -> stringResource(R.string.settings_cfa_correction_4x4_grbg)
        RawCfaCorrection.MODE_4X4_GBRG -> stringResource(R.string.settings_cfa_correction_4x4_gbrg)
        RawCfaCorrection.MODE_4X4_BGGR -> stringResource(R.string.settings_cfa_correction_4x4_bggr)
        RawCfaCorrection.MODE_8X8_RGGB -> stringResource(R.string.settings_cfa_correction_8x8_rggb)
        RawCfaCorrection.MODE_8X8_GRBG -> stringResource(R.string.settings_cfa_correction_8x8_grbg)
        RawCfaCorrection.MODE_8X8_GBRG -> stringResource(R.string.settings_cfa_correction_8x8_gbrg)
        RawCfaCorrection.MODE_8X8_BGGR -> stringResource(R.string.settings_cfa_correction_8x8_bggr)
        else -> stringResource(R.string.settings_cfa_correction_default)
    }
    val blackLevel = when (corrections.blackLevelMode) {
        "Custom" -> stringResource(
            R.string.settings_raw_correction_custom_value,
            corrections.customBlackLevel.toString()
        )
        RawCfaCorrection.MODE_DEFAULT -> stringResource(R.string.settings_black_level_default)
        else -> corrections.blackLevelMode
    }
    val whiteLevel = when (corrections.whiteLevelMode) {
        RawWhiteLevelCorrection.MODE_RAW10 -> stringResource(R.string.settings_white_level_raw10)
        RawWhiteLevelCorrection.MODE_RAW12 -> stringResource(R.string.settings_white_level_raw12)
        RawWhiteLevelCorrection.MODE_RAW14 -> stringResource(R.string.settings_white_level_raw14)
        RawWhiteLevelCorrection.MODE_RAW_SENSOR -> stringResource(R.string.settings_white_level_raw_sensor)
        RawWhiteLevelCorrection.MODE_CUSTOM -> stringResource(
            R.string.settings_raw_correction_custom_value,
            corrections.customWhiteLevel.toString()
        )
        else -> stringResource(R.string.settings_white_level_default)
    }
    return stringResource(
        R.string.settings_raw_dng_metadata_corrections_summary,
        cfa,
        blackLevel,
        whiteLevel
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CameraOrientationSetting(
    cameras: List<CameraInfo>,
    orientationOffsets: Map<String, Int>,
    onOrientationSelected: (cameraId: String, offset: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val lensOptions = rawDcpLensOptions(cameras)
    val orientationOptions = listOf(
        0 to stringResource(R.string.settings_orientation_normal),
        90 to stringResource(R.string.settings_orientation_90),
        180 to stringResource(R.string.settings_orientation_180),
        270 to stringResource(R.string.settings_orientation_270)
    )
    var showSheet by remember { mutableStateOf(false) }
    var selectingLensId by remember { mutableStateOf<String?>(null) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = lensOptions.isNotEmpty()) { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_camera_orientation),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_camera_orientation_description),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (lensOptions.isNotEmpty()) 0.6f else 0.25f)
        )
    }

    if (showSheet) {
        val selectedLens = lensOptions.firstOrNull { it.id == selectingLensId }
        AppModalBottomSheet(
            onDismissRequest = {
                showSheet = false
                selectingLensId = null
            },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedLens != null) {
                        IconButton(
                            onClick = { selectingLensId = null },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.back),
                                tint = Color.White.copy(alpha = 0.8f)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = selectedLens?.label
                            ?: stringResource(R.string.settings_camera_orientation),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedLens == null) {
                        items(lensOptions, key = { it.id }) { lens ->
                            val offset = orientationOffsets[lens.id] ?: 0
                            CameraOrientationLensItem(
                                name = lens.label,
                                orientation = orientationOptions.first { it.first == offset }.second,
                                isCorrected = offset != 0,
                                onClick = { selectingLensId = lens.id }
                            )
                        }
                    } else {
                        val currentOffset = orientationOffsets[selectedLens.id] ?: 0
                        items(orientationOptions, key = { it.first }) { (offset, label) ->
                            CameraOrientationOptionItem(
                                label = label,
                                isSelected = currentOffset == offset,
                                onClick = {
                                    onOrientationSelected(selectedLens.id, offset)
                                    selectingLensId = null
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraOrientationLensItem(
    name: String,
    orientation: String,
    isCorrected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isCorrected) AccentColor.copy(alpha = 0.12f) else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = orientation,
                color = if (isCorrected) AccentColor else Color.White.copy(alpha = 0.58f),
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.5f)
        )
    }
}

@Composable
private fun CameraOrientationOptionItem(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) AccentColor.copy(alpha = 0.12f) else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = if (isSelected) AccentColor else Color.White,
            fontSize = 14.sp
        )
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = AccentColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * 音量键操作设置
 */
@Composable
fun VolumeKeyActionSetting(
    action: VolumeKeyAction,
    onActionSelected: (VolumeKeyAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_volume_key_action),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            text = stringResource(R.string.settings_volume_key_action_description),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        val options = listOf(
            VolumeKeyAction.NONE to stringResource(R.string.settings_volume_key_action_none),
            VolumeKeyAction.CAPTURE to stringResource(R.string.settings_volume_key_action_capture),
            VolumeKeyAction.EXPOSURE_COMPENSATION to stringResource(R.string.settings_volume_key_action_exposure),
            VolumeKeyAction.ZOOM to stringResource(R.string.settings_volume_key_action_zoom)
        )

        // Use a wrapping layout or Row with weight
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEach { (option, label) ->
                val isSelected = action == option
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) AccentColor else Color.White.copy(alpha = 0.1f))
                        .clickable { onActionSelected(option) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) OnAccentColor else Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        lineHeight = 12.sp
                    )
                }
            }
        }
    }
}

/**
 * 默认焦段设置
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DefaultFocalLengthSetting(
    viewModel: CameraViewModel,
    currentFocalLength: Float,
    onFocalLengthSelected: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var inputValue by remember { mutableStateOf("") }
    val customFocalLengths by preferenceValue { it.customFocalLengths }
    val hiddenFocalLengths by preferenceValue { it.hiddenFocalLengths }
    val cameraState by viewModel.state.collectAsState()

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_default_focal_length),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            text = stringResource(R.string.settings_default_focal_length_description),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        val availableFLs = remember(cameraState.availableCameras) {
            viewModel.getAvailableFocalLengths()
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // None chip
            val noneSelected = currentFocalLength == 0f
            Box(
                modifier = Modifier
                    .width(64.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (noneSelected) AccentColor else Color.White.copy(alpha = 0.1f))
                    .clickable { onFocalLengthSelected(0f) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.none),
                    color = if (noneSelected) OnAccentColor else Color.White.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    fontWeight = if (noneSelected) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center
                )
            }

            // Device focal length chips
            availableFLs.forEach { fl ->
                FocalLengthChip(
                    focalLength = fl,
                    isCustom = false,
                    isSelected = abs(currentFocalLength - fl) < 0.5f,
                    isHidden = hiddenFocalLengths.any { abs(it - fl) < 0.5f },
                    onSelect = { onFocalLengthSelected(fl) },
                    onToggleVisibility = { viewModel.toggleFocalLengthVisibility(fl) }
                )
            }

            // Custom focal length chips
            customFocalLengths.forEach { fl ->
                FocalLengthChip(
                    focalLength = fl,
                    isCustom = true,
                    isSelected = CustomFocalLengthValue.matches(currentFocalLength, fl),
                    isHidden = false,
                    onSelect = { onFocalLengthSelected(fl) },
                    onToggleVisibility = { },
                    onRemove = { viewModel.removeCustomFocalLength(fl) }
                )
            }

            // Add button (shown when total visible < 8)
            val visibleFLCount = availableFLs.count { fl ->
                hiddenFocalLengths.none { abs(it - fl) < 0.5f }
            } + customFocalLengths.size
            if (visibleFLCount < 8) {
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable { showAddDialog = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.settings_custom_focal_length_add),
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false; inputValue = "" },
            title = { Text(stringResource(R.string.settings_custom_focal_length_add)) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = inputValue,
                    onValueChange = {
                        inputValue = it.filter { c -> c.isDigit() || c == '.' || c == 'x' || c == 'X' }
                    },
                    placeholder = { Text(stringResource(R.string.settings_custom_focal_length_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val fl = CustomFocalLengthValue.parseInput(inputValue)
                    if (fl != null && fl > 0f) {
                        viewModel.addCustomFocalLength(fl)
                    } else if (fl != null && CustomFocalLengthValue.isZoomRatio(fl)) {
                        viewModel.addCustomFocalLength(fl)
                    }
                    showAddDialog = false
                    inputValue = ""
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false; inputValue = "" }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

/**
 * 背景设置
 */
@Composable
fun BackgroundSetting(
    viewModel: CameraViewModel,
    modifier: Modifier = Modifier
) {
    val preferencesRepository = rememberUserPreferencesRepository()
    val currentBg by preferenceValue { it.backgroundImage }
    val context = androidx.compose.ui.platform.LocalContext.current

    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { viewModel.saveCustomBackgroundImage(it) }
    }

    val bgList = listOf("camera_bg", "camera_bg_black", "camera_bg2", "camera_bg3", "camera_bg4")

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_background),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(bgList) { bgName ->
                BackgroundItem(
                    name = bgName,
                    isSelected = currentBg == bgName,
                    onClick = { preferencesRepository.updateAsync { this.backgroundImage = bgName } }
                )
            }

            item {
                CustomBackgroundItem(
                    isSelected = currentBg.startsWith("/"),
                    onClick = { launcher.launch("image/*") }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = stringResource(R.string.settings_background_description),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp
        )
    }
}

@Composable
internal fun CaptureButtonAppearanceSetting(
    viewModel: CameraViewModel,
    modifier: Modifier = Modifier
) {
    val preferencesRepository = rememberUserPreferencesRepository()
    val style by preferenceValue { it.captureButtonStyle }
    val color by preferenceValue { it.captureButtonColor }
    val imagePath by preferenceValue { it.captureButtonImagePath }
    var showColorPicker by remember { mutableStateOf(false) }

    val imageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let(viewModel::saveCustomCaptureButtonImage)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_capture_button),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CaptureButtonAppearanceItem(
                label = stringResource(R.string.settings_capture_button_default),
                selected = style == CaptureButtonStyle.DEFAULT,
                onClick = { preferencesRepository.updateAsync { this.captureButtonStyle = CaptureButtonStyle.DEFAULT } },
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.White, Color(0xFFD7D7D7))
                            )
                        )
                )
            }

            CaptureButtonAppearanceItem(
                label = stringResource(R.string.settings_capture_button_color),
                selected = style == CaptureButtonStyle.COLOR,
                onClick = { showColorPicker = true },
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(color))
                        .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                )
            }

            CaptureButtonAppearanceItem(
                label = stringResource(R.string.settings_capture_button_image),
                selected = style == CaptureButtonStyle.IMAGE,
                onClick = { imageLauncher.launch("image/*") },
                modifier = Modifier.weight(1f)
            ) {
                val imageFile = imagePath?.let(::File)
                if (imageFile?.isFile == true) {
                    AsyncImage(
                        model = imageFile,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                    )
                } else {
                    Icon(
                        imageVector = AppIcons.FilterNone,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = stringResource(R.string.settings_capture_button_description),
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 13.sp
        )
    }

    if (showColorPicker) {
        ColorPickerDialog(
            title = stringResource(R.string.settings_capture_button_color_picker),
            initialColor = color,
            onDismiss = { showColorPicker = false },
            onConfirm = {
                showColorPicker = false
                viewModel.setCaptureButtonColor(it)
            }
        )
    }
}

@Composable
private fun CaptureButtonAppearanceItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(
                width = 2.dp,
                color = if (selected) AccentColor else Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier.height(48.dp),
            contentAlignment = Alignment.Center
        ) {
            preview()
        }
        Text(
            text = label,
            color = if (selected) Color.White else Color.White.copy(alpha = 0.7f),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BackgroundItem(
    name: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val resId = context.resources.getIdentifier(name, "drawable", context.packageName)

    Box(
        modifier = Modifier
            .size(80.dp, 80.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(
                width = 2.dp,
                color = if (isSelected) AccentColor else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
    ) {
        if (resId != 0) {
            Image(
                painter = painterResource(resId),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.3f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun CustomBackgroundItem(
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(80.dp, 80.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.1f))
            .border(
                width = 2.dp,
                color = if (isSelected) AccentColor else Color.White.copy(alpha = 0.2f),
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = AppIcons.FilterNone,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_custom_background),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.3f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun FocalLengthChip(
    focalLength: Float,
    isCustom: Boolean,
    isSelected: Boolean,
    isHidden: Boolean,
    onSelect: () -> Unit,
    onToggleVisibility: () -> Unit,
    onRemove: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isSelected) AccentColor
                else if (isHidden) Color.White.copy(alpha = 0.05f)
                else if (isCustom) Color(0xFF2A3A5C)
                else Color.White.copy(alpha = 0.1f)
            )
            .border(
                width = 1.dp,
                color = if (isHidden && !isSelected) Color.White.copy(alpha = 0.1f) else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable {
                if (isHidden) {
                    onToggleVisibility()
                }
                onSelect()
            },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "${CustomFocalLengthValue.displayText(focalLength)}${if (isCustom) "*" else ""}",
                color = if (isSelected) OnAccentColor else if (isHidden) Color.White.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.7f),
                fontSize = 11.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                textAlign = TextAlign.Center
            )
            if (!isCustom) {
                Icon(
                    imageVector = if (isHidden) AppIcons.VisibilityOff else AppIcons.Visibility,
                    contentDescription = null,
                    tint = if (isSelected) OnAccentColor else if (isHidden) Color.White.copy(alpha = 0.3f) else Color.White.copy(alpha = 0.5f),
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { onToggleVisibility() }
                )
            }
            if (onRemove != null) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = if (isSelected) OnAccentColor else Color.White.copy(alpha = 0.5f),
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { onRemove() }
                )
            }
        }
    }
}
