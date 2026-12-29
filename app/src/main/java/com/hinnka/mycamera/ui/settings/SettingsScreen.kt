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

private enum class SettingsPage {
    ASSIST,
    FOCUS_LENS,
    CAPTURE_STORAGE,
    VIDEO,
    PHOTO_MODE,
    PROFESSIONAL_MODE,
    MONOCHROME_MODE,
    ULTRA_HIGH_RESOLUTION_MODE,
    PHANTOM,
    INTERFACE,
    CONTENT_MANAGEMENT,
    SYSTEM_CONTROL,
    DATA_MAINTENANCE,
    HELP_ABOUT
}

private enum class BackupOperation {
    BACKUP, RESTORE
}

private data class AppLanguageOption(
    val languageTag: String,
    val labelResourceId: Int,
)

private val APP_LANGUAGE_OPTIONS = listOf(
    AppLanguageOption("", R.string.settings_language_system),
    AppLanguageOption("en", R.string.settings_language_english),
    AppLanguageOption("de", R.string.settings_language_german),
    AppLanguageOption("es", R.string.settings_language_spanish),
    AppLanguageOption("fr", R.string.settings_language_french),
    AppLanguageOption("id", R.string.settings_language_indonesian),
    AppLanguageOption("ja", R.string.settings_language_japanese),
    AppLanguageOption("ko", R.string.settings_language_korean),
    AppLanguageOption("pt-BR", R.string.settings_language_portuguese_brazil),
    AppLanguageOption("ru", R.string.settings_language_russian),
    AppLanguageOption("th", R.string.settings_language_thai),
    AppLanguageOption("zh-CN", R.string.settings_language_chinese_simplified),
    AppLanguageOption("zh-HK", R.string.settings_language_chinese_hong_kong),
    AppLanguageOption("zh-TW", R.string.settings_language_chinese_traditional),
)

private val SettingsBackgroundColor = Color(0xFF151515)
private val SettingsBackgroundScrim = Color.Black.copy(alpha = 0.62f)
private val SettingsRippleAlpha = RippleAlpha(
    pressedAlpha = 0.04f,
    focusedAlpha = 0.06f,
    draggedAlpha = 0.08f,
    hoveredAlpha = 0.03f
)

private const val TELEGRAM_GROUP_URL = "https://t.me/photoncameraapp"
private const val QQ_GROUP_URL = "https://qun.qq.com/universal-share/share?ac=1&authKey=SFezWP1Ub5Egb5yMc7dbc1W4BVKGzzs1Ld9RD%2BKYn%2FlXiuqD4XZCGse48v%2FNcvrq&busi_data=eyJncm91cENvZGUiOiI1Njk2MDU0NTIiLCJ0b2tlbiI6IjNTM0Z4MkN1NUpDQVU1OXJDZ0xFVlJOb0xHZHFCQ0xWc1pKQWpSVzNVT0FwaHFRcEFYR0lFTU9mNUxuNFl5TDEiLCJ1aW4iOiI0MTk3NzQ2OTYifQ%3D%3D&data=WwMa6V5hKvkhzfvOaOKz8MKqNOvSSjTxTRj6Dn-1bHP68fZuRJ66cyD5xOhydrUkF8yIA70R_yXqlFRwJGoaCQ&svctype=4&tempid=h5_group_info"

private val RAW_MIN_SHUTTER_SPEED_OPTIONS = listOf(
    0L,
    1_000_000_000L / 30,
    1_000_000_000L / 50,
    1_000_000_000L / 60,
    1_000_000_000L / 100,
    1_000_000_000L / 125,
    1_000_000_000L / 250,
    1_000_000_000L / 500,
    1_000_000_000L / 2000,
)

private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun formatPersistedTreeLabel(uriString: String?): String {
    if (uriString.isNullOrBlank()) return ""
    return runCatching {
        Uri.decode(Uri.parse(uriString).lastPathSegment ?: uriString)
    }.getOrDefault(uriString)
}

@Composable
private fun PhotoSavePath.displayName(): String {
    return when (this) {
        PhotoSavePath.DCIM_PHOTON -> stringResource(R.string.settings_storage_path_dcim)
        PhotoSavePath.EXTERNAL_TREE -> stringResource(R.string.settings_storage_path_external_tree)
    }
}

@Composable
private fun VideoRecordingPath.displayName(): String {
    return when (this) {
        VideoRecordingPath.DCIM_PHOTON -> stringResource(R.string.settings_storage_path_dcim)
        VideoRecordingPath.EXTERNAL_TREE -> stringResource(R.string.settings_storage_path_external_tree)
    }
}

@Composable
private fun AppLanguageSetting() {
    val selectedLanguageTag = AppCompatDelegate.getApplicationLocales()
        .get(0)
        ?.toLanguageTag()
        .orEmpty()
    val languageLabels = APP_LANGUAGE_OPTIONS.map { stringResource(it.labelResourceId) }
    val selectedIndex = APP_LANGUAGE_OPTIONS
        .indexOfFirst { it.languageTag.equals(selectedLanguageTag, ignoreCase = true) }
        .coerceAtLeast(0)

    DropdownSettingItem(
        title = stringResource(R.string.settings_language),
        description = stringResource(R.string.settings_language_description),
        value = languageLabels[selectedIndex],
        options = languageLabels,
        isLoading = false,
        onExpanded = {},
        onOptionSelected = { selectedLabel ->
            val selectedOption = APP_LANGUAGE_OPTIONS.getOrNull(languageLabels.indexOf(selectedLabel))
                ?: return@DropdownSettingItem
            val locales = if (selectedOption.languageTag.isEmpty()) {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(selectedOption.languageTag)
            }
            AppCompatDelegate.setApplicationLocales(locales)
        },
    )
}


/**
 * 设置页面
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: CameraViewModel,
    onBack: () -> Unit,
    onFilterManagementClick: () -> Unit,
    onVideoFilterManagementClick: () -> Unit,
    onFrameManagementClick: () -> Unit,
    onPhantomPipCropClick: () -> Unit,
    onPresetManagementClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val preferencesRepository = rememberUserPreferencesRepository()
    val state by viewModel.state.collectAsState()
    val userPreferences by viewModel.userPreferences.collectAsState()
    var showLevelIndicator by rememberPreference(UserPreferences::showLevelIndicator)
    var focusPeakingEnabled by rememberPreference(UserPreferences::focusPeakingEnabled)
    var focusMagnifierEnabled by rememberPreference(UserPreferences::focusMagnifierEnabled)
    val eyeFocusEnabled by preferenceValue { it.eyeFocusEnabled }
    var showGrid by rememberPreference(UserPreferences::showGrid)
    var shutterSoundEnabled by rememberPreference(UserPreferences::shutterSoundEnabled)
    var vibrationEnabled by rememberPreference(UserPreferences::vibrationEnabled)
    var keepScreenOn by rememberPreference(UserPreferences::keepScreenOn)
    val windowScreenBrightness by preferenceValue { it.windowScreenBrightness }
    var volumeKeyAction by rememberPreference(UserPreferences::volumeKeyAction)
    val topSheetAspectRatios by preferenceValue { it.topSheetAspectRatios }
    val customAspectRatios by preferenceValue { it.customAspectRatios }
    val availablePhotoAspectRatios by viewModel.availablePhotoAspectRatios.collectAsState()
    var autoSaveAfterCapture by rememberPreference(UserPreferences::autoSaveAfterCapture)
    var nrLevel by rememberPreference(UserPreferences::nrLevel)
    var edgeLevel by rememberPreference(UserPreferences::edgeLevel)
    val retainCaptureSettings by preferenceValue { it.retainCaptureSettings }
    var videoNrLevel by rememberPreference(UserPreferences::videoNrLevel)
    var videoInputMode by rememberPreference(UserPreferences::videoInputMode)
    var videoEdgeLevel by rememberPreference(UserPreferences::videoEdgeLevel)
    val vendorCaptureSettingsByLens by preferenceValue { it.vendorCaptureSettingsByLens }
    val customVendorKeySettings by preferenceValue { it.customVendorKeySettings }
    val customSessionModeSettings by preferenceValue { it.customSessionModeSettings }
    val useRaw by preferenceValue { it.useRaw }
    var exportDngWithRawExport by rememberPreference(UserPreferences::exportDngWithRawExport)
    var defaultFocalLength by rememberPreference(UserPreferences::defaultFocalLength)
    val customLensIds by preferenceValue { it.customLensIds }
    val lensIdBlacklist by preferenceValue { it.lensIdBlacklist }
    val iszLensConfigs by preferenceValue { it.iszLensConfigs }
    val preferredMainCameraId by preferenceValue { it.preferredMainCameraId }
    val preferredMacroCameraId by preferenceValue { it.preferredMacroCameraId }
    var enableLogicalMultiCameraDiscovery by rememberPreference(UserPreferences::enableLogicalMultiCameraDiscovery)
    val logicalCameraBindingWhitelist by preferenceValue { it.logicalCameraBindingWhitelist }
    val jpgMultiFrameDenoiseFrameCount by preferenceValue { it.jpgMultiFrameDenoiseFrameCount }
    val monochromeFrameCount by preferenceValue { it.monochromeFrameCount }
    val monochromeOpticalFilter by preferenceValue { it.monochromeOpticalFilter }
    val monochromeToneStyle by preferenceValue { it.monochromeToneStyle }
    val jpgMultiFrameDenoiseOutputScale by viewModel.jpgMultiFrameDenoiseOutputScale.collectAsState()
    val hdrPlusBracketExposureEnabled by preferenceValue { it.hdrPlusBracketExposureEnabled }
    val mlAeMaxHdrRatio by preferenceValue { it.mlAeMaxHdrRatio }
    var multipleExposureCount by rememberPreference(UserPreferences::multipleExposureCount)
    var enableDevelopAnimation by rememberPreference(UserPreferences::enableDevelopAnimation)
    var autoRotateEnabled by rememberPreference(UserPreferences::autoRotateEnabled)
    val developAnimationStyle by preferenceValue { it.developAnimationStyle }
    var photoQuality by rememberPreference(UserPreferences::photoQuality)
    val useHeicExport by preferenceValue { it.useHeicExport }
    val useJpeg444Export by preferenceValue { it.useJpeg444Export }
    var useP010 by rememberPreference(UserPreferences::useP010)
    val useP3ColorSpace by preferenceValue { it.useP3ColorSpace }
    val ultraHdrGainMapEnabled by preferenceValue { it.ultraHdrGainMapEnabled }
    var useHdrScreenMode by rememberPreference(UserPreferences::useHdrScreenMode)
    val isPurchased by viewModel.isPurchased.collectAsState()
    val phantomMode by preferenceValue { it.phantomMode }
    var phantomButtonHidden by rememberPreference(UserPreferences::phantomButtonHidden)
    var launchCameraOnPhantomMode by rememberPreference(UserPreferences::launchCameraOnPhantomMode)
    var phantomPipPreview by rememberPreference(UserPreferences::phantomPipPreview)
    var mirrorFrontCamera by rememberPreference(UserPreferences::mirrorFrontCamera)
    val widgetTheme by viewModel.widgetTheme.collectAsState()
    var saveLocation by rememberPreference(UserPreferences::saveLocation)
    val photoSavePath by preferenceValue { it.photoSavePath }
    val photoSaveTreeUri by preferenceValue { it.photoSaveTreeUri }
    val videoRecordingPath by preferenceValue { it.videoRecordingPath }
    val videoRecordingTreeUri by preferenceValue { it.videoRecordingTreeUri }
    val separateVideoLutEnabled by preferenceValue { it.separateVideoLutEnabled }
    val videoLutId by preferenceValue { it.videoLutId }
    var videoLensLockEnabled by rememberPreference(UserPreferences::videoLensLockEnabled)
    var videoWhiteBalanceLockEnabled by rememberPreference(UserPreferences::videoWhiteBalanceLockEnabled)
    var phantomSaveAsNew by rememberPreference(UserPreferences::phantomSaveAsNew)
    val phantomFrameId by preferenceValue { it.phantomFrameId }
    val defaultVirtualAperture by preferenceValue { it.defaultVirtualAperture }
    val rawBaselineLutId by preferenceValue { it.rawBaselineLutId }
    val rawDcpId by preferenceValue { it.rawDcpId }
    val rawCalibrationDcpId by preferenceValue { it.rawCalibrationDcpId }
    val rawCalibrationDcpIdsByLens by preferenceValue { it.rawCalibrationDcpIdsByLens }
    val rawTuningConfiguration by preferenceValue { it.rawTuningConfiguration }
    val rawTuningProfileId by preferenceValue { it.rawTuningProfileId }
    val rawHncsFilmCurveMode by preferenceValue { it.rawHncsFilmCurveMode }
    val rawExposureCompensation by preferenceValue { it.rawExposureCompensation }
    val rawHighlightsAdjustment by preferenceValue { it.rawHighlightsAdjustment }
    val rawShadowsAdjustment by preferenceValue { it.rawShadowsAdjustment }
    var rawMinShutterSpeedNs by rememberPreference(UserPreferences::rawMinShutterSpeedNs)
    val droMode by preferenceValue { it.droMode }
    val rawBlackPointCorrection by preferenceValue { it.rawBlackPointCorrection }
    val rawWhitePointCorrection by preferenceValue { it.rawWhitePointCorrection }
    var rawLensShadingCorrectionEnabled by rememberPreference(UserPreferences::rawLensShadingCorrectionEnabled)
    val rawBlackLevelModes by preferenceValue { it.rawBlackLevelModes }
    val rawCustomBlackLevels by preferenceValue { it.rawCustomBlackLevels }
    val rawWhiteLevelModes by preferenceValue { it.rawWhiteLevelModes }
    val rawCustomWhiteLevels by preferenceValue { it.rawCustomWhiteLevels }
    val rawCfaCorrectionModes by preferenceValue { it.rawCfaCorrectionModes }
    val rawColorEngine by preferenceValue { it.rawRenderingEngine }
    val rawToneMappingParameters by preferenceValue { it.rawToneMappingParameters }
    val rawSpectralFilmStock by preferenceValue { it.rawSpectralFilmStock }
    val rawSpectralFilmSelection by viewModel.rawSpectralFilmSelection.collectAsState()
    val rawSpectralFilmPrint by preferenceValue { it.rawSpectralFilmPrint }
    val rawFotufilmDocument by viewModel.rawFotufilmDocument.collectAsState()
    val rawMaxOutputScale by viewModel.rawMaxOutputScale.collectAsState()
    val rawOutputUpscaleMode by preferenceValue { it.rawOutputUpscaleMode }
    val rawProcessingMode by preferenceValue { it.rawProcessingMode }
    val rawDemosaicAlgorithm by preferenceValue { it.rawDemosaicAlgorithm }
    val rawDigitalZoomResamplingEnabled by preferenceValue { it.rawDigitalZoomResamplingEnabled }
    val rawColorCalibrationMode by preferenceValue { it.rawColorCalibrationMode }
    val availableDcps = viewModel.availableDcps
    val availableRawNoiseProfiles = viewModel.availableRawNoiseProfiles
    val availableRawTuningProfiles = viewModel.availableRawTuningProfiles
    val availableLuts = viewModel.availableLutList
    val availableFrames = viewModel.availableFrameList
    val previewThumbnail = viewModel.previewThumbnail

    var selectedPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var rawTuningLensId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingRawTuningLensId = rawTuningLensId
    val editingRawTuningSensorSizeGroup = editingRawTuningLensId?.let { id ->
        state.availableCameras.firstOrNull { it.cameraId == id }?.sensorSizeGroup
    }
    val rawTuningValues = rawTuningConfiguration.settingsForLens(
        editingRawTuningLensId,
        editingRawTuningSensorSizeGroup,
    )
    val rawTuningResetValues = if (rawTuningLensId == null) {
        RawTuningConfiguration.bundled.settingsForLens(null)
    } else {
        rawTuningConfiguration.edit(rawTuningLensId) { RawTuningOverride() }.settingsForLens(
            rawTuningLensId,
            editingRawTuningSensorSizeGroup,
        )
    }
    val proRawTuningValues = rawTuningConfiguration.settingsForLens(null)
    val proRawTuningResetValues = RawTuningConfiguration.bundled.settingsForLens(null)
    val rawTuningLensOptions = if (selectedPage == SettingsPage.ULTRA_HIGH_RESOLUTION_MODE) {
        val sensorSizeGroups = listOf(
            RawDcpLensOption(
                id = PhotonSensorSizeGroup.SMALL.key,
                label = stringResource(R.string.settings_raw_tuning_sensor_small),
            ),
            RawDcpLensOption(
                id = PhotonSensorSizeGroup.MEDIUM.key,
                label = stringResource(R.string.settings_raw_tuning_sensor_medium),
            ),
            RawDcpLensOption(
                id = PhotonSensorSizeGroup.LARGE.key,
                label = stringResource(R.string.settings_raw_tuning_sensor_large),
            ),
        )
        val cameras = rawDcpLensOptions(state.availableCameras).distinctBy { it.id }
        val knownIds = (sensorSizeGroups + cameras).map { it.id }.toSet()
        val missingIds = (
            rawTuningConfiguration.lenses.keys +
                RawTuningConfiguration.bundled.lenses.keys +
                listOfNotNull(rawTuningLensId)
            ) - knownIds
        sensorSizeGroups + cameras + missingIds.sorted().map { id ->
            RawDcpLensOption(
                id = id,
                label = stringResource(R.string.settings_raw_tuning_camera_id, id),
            )
        }
    } else {
        emptyList()
    }
    fun editRawTuning(scopeId: String?, transform: (RawTuningOverride) -> RawTuningOverride) {
        preferencesRepository.updateAsync {
            this.rawTuningConfiguration = this.rawTuningConfiguration.edit(scopeId, transform)
        }
    }
    fun editProRawTuning(transform: (RawTuningOverride) -> RawTuningOverride) = editRawTuning(null, transform)
    var isRawSliderAdjusting by remember { mutableStateOf(false) }
    var mainCameraIdOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var macroCameraIdOptions by remember { mutableStateOf<List<String>>(emptyList()) }
    var rawExposureCompensationUi by remember { mutableStateOf(rawExposureCompensation) }
    var rawHighlightsAdjustmentUi by remember { mutableStateOf(rawHighlightsAdjustment) }
    var rawShadowsAdjustmentUi by remember { mutableStateOf(rawShadowsAdjustment) }
    var rawBlackPointCorrectionUi by remember { mutableStateOf(rawBlackPointCorrection) }
    var rawWhitePointCorrectionUi by remember { mutableStateOf(rawWhitePointCorrection) }
    var rawToneMappingParametersUi by remember { mutableStateOf(rawToneMappingParameters) }
    var windowScreenBrightnessUi by remember { mutableStateOf(windowScreenBrightness ?: 1f) }
    var windowScreenBrightnessEnabled by remember { mutableStateOf(windowScreenBrightness != null) }
    var videoEnhancedStabilizationStrengthUi by remember {
        mutableStateOf(userPreferences.videoEnhancedStabilizationStrength)
    }
    var videoEnhancedStabilizationLookaheadUi by remember {
        mutableStateOf(userPreferences.videoEnhancedStabilizationLookahead)
    }
    var showAspectRatioDialog by remember { mutableStateOf(false) }
    var showAddIszLensDialog by remember { mutableStateOf(false) }
    var showExternalLensStabilizationDialog by remember { mutableStateOf(false) }
    var showCustomVendorKeysDialog by remember { mutableStateOf(false) }
    var showCustomSessionModesDialog by remember { mutableStateOf(false) }
    var backupOperation by remember { mutableStateOf<BackupOperation?>(null) }
    var showBackupSelectionDialog by rememberSaveable { mutableStateOf(false) }
    var availableBackupCategories by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selectedBackupCategories by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var pendingBackupCategories by rememberSaveable { mutableStateOf<List<String>?>(null) }

    LaunchedEffect(
        rawExposureCompensation,
        rawHighlightsAdjustment,
        rawShadowsAdjustment,
        rawBlackPointCorrection,
        rawWhitePointCorrection,
        rawToneMappingParameters,
    ) {
        if (!isRawSliderAdjusting) {
            rawExposureCompensationUi = rawExposureCompensation
            rawHighlightsAdjustmentUi = rawHighlightsAdjustment
            rawShadowsAdjustmentUi = rawShadowsAdjustment
            rawBlackPointCorrectionUi = rawBlackPointCorrection
            rawWhitePointCorrectionUi = rawWhitePointCorrection
            rawToneMappingParametersUi = rawToneMappingParameters
        }
    }

    LaunchedEffect(
        customLensIds,
        lensIdBlacklist,
        preferredMacroCameraId,
        enableLogicalMultiCameraDiscovery,
        logicalCameraBindingWhitelist
    ) {
        mainCameraIdOptions = runCatching {
            viewModel.discoverMainCameraIdOptions()
        }.getOrElse {
            emptyList()
        }
        macroCameraIdOptions = runCatching {
            viewModel.discoverMacroCameraIdOptions()
        }.getOrElse {
            emptyList()
        }
    }

    LaunchedEffect(windowScreenBrightness) {
        windowScreenBrightnessEnabled = windowScreenBrightness != null
        windowScreenBrightness?.let {
            windowScreenBrightnessUi = it
        }
    }

    LaunchedEffect(userPreferences.videoEnhancedStabilizationStrength) {
        videoEnhancedStabilizationStrengthUi =
            userPreferences.videoEnhancedStabilizationStrength
    }

    LaunchedEffect(userPreferences.videoEnhancedStabilizationLookahead) {
        videoEnhancedStabilizationLookaheadUi =
            userPreferences.videoEnhancedStabilizationLookahead
    }

    fun commitRawSliderValues() {
        isRawSliderAdjusting = false
        preferencesRepository.updateAsync {
            this.rawExposureCompensation = rawExposureCompensationUi
            this.rawHighlightsAdjustment = rawHighlightsAdjustmentUi
            this.rawShadowsAdjustment = rawShadowsAdjustmentUi
            this.rawBlackPointCorrection = rawBlackPointCorrectionUi
            this.rawWhitePointCorrection = rawWhitePointCorrectionUi
            this.rawToneMappingParameters = rawToneMappingParametersUi
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val depthModelState by remember(context.applicationContext) {
        DepthModelManager.observe(context)
    }.collectAsState()
    val isDepthModelInstalled = DepthModelManager.isInstalled(context)
    var showDepthModelDownloadDialog by remember { mutableStateOf(false) }
    var pendingDefaultVirtualAperture by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(depthModelState, pendingDefaultVirtualAperture) {
        val pendingAperture = pendingDefaultVirtualAperture
        if (depthModelState is DepthModelDownloadState.Ready && pendingAperture != null) {
            viewModel.setDefaultVirtualAperture(pendingAperture)
            pendingDefaultVirtualAperture = null
            showDepthModelDownloadDialog = false
        }
    }

    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    val isHdrSettingsSupported = remember { Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !DeviceUtil.isHarmonyOS }
    val isHeicExportSupported = remember { HeicExportEncoder.isSupported }
    val isJpeg444ExportSupported = remember { Jpeg444ExportEncoder.isSupported }
    val photoSavePathOptions = PhotoSavePath.entries.toList()
    val photoSavePathLabels = photoSavePathOptions.map { it.displayName() }
    val photoSaveTreeLabel = remember(photoSaveTreeUri) {
        formatPersistedTreeLabel(photoSaveTreeUri)
    }
    val photoSavePathValue = when {
        photoSavePath == PhotoSavePath.EXTERNAL_TREE && photoSaveTreeLabel.isNotBlank() ->
            stringResource(R.string.settings_storage_path_external_selected, photoSaveTreeLabel)
        else -> photoSavePath.displayName()
    }
    val videoRecordingPathOptions = VideoRecordingPath.entries.toList()
    val videoRecordingPathLabels = videoRecordingPathOptions.map { it.displayName() }
    val videoRecordingTreeLabel = remember(videoRecordingTreeUri) {
        formatPersistedTreeLabel(videoRecordingTreeUri)
    }
    val videoRecordingPathValue = when {
        videoRecordingPath == VideoRecordingPath.EXTERNAL_TREE && videoRecordingTreeLabel.isNotBlank() ->
            stringResource(R.string.settings_storage_path_external_selected, videoRecordingTreeLabel)
        else -> videoRecordingPath.displayName()
    }

    val backupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val categories = pendingBackupCategories?.map(BackupCategory::valueOf)?.toSet()
        pendingBackupCategories = null
        if (uri != null && !categories.isNullOrEmpty()) {
            backupOperation = BackupOperation.BACKUP
            coroutineScope.launch {
                try {
                    val success = BackupManager.performBackup(context, uri, categories)
                    if (success) {
                        android.widget.Toast.makeText(context, R.string.backup_success, android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        android.widget.Toast.makeText(context, R.string.backup_failed, android.widget.Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    backupOperation = null
                }
            }
        }
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let {
            coroutineScope.launch {
                backupOperation = BackupOperation.RESTORE
                try {
                    val success = com.hinnka.mycamera.data.BackupManager.performRestore(context, it)
                    if (success) {
                        android.widget.Toast.makeText(context, R.string.restore_success, android.widget.Toast.LENGTH_LONG).show()
                    } else {
                        android.widget.Toast.makeText(context, R.string.restore_failed, android.widget.Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    backupOperation = null
                }
            }
        }
    }

    var pendingImportDcpRole by remember { mutableStateOf(DcpRole.PROFILE) }
    val importDcpLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importRawDcps(uris, targetRole = pendingImportDcpRole) { importedDcps, failedCount ->
                when {
                    importedDcps.size == 1 && failedCount == 0 -> {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.raw_dcp_import_success, importedDcps.first().getName()),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                    importedDcps.isNotEmpty() && failedCount == 0 -> {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.raw_dcp_import_success_count, importedDcps.size),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                    importedDcps.isNotEmpty() -> {
                        android.widget.Toast.makeText(
                            context,
                            context.getString(R.string.raw_dcp_import_partial, importedDcps.size, failedCount),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                    else -> {
                        android.widget.Toast.makeText(
                            context,
                            R.string.raw_dcp_import_failed,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    val importRawNoiseProfileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importRawNoiseProfiles(uris) { importedProfiles, failedCount ->
                fun profileName(profile: com.hinnka.mycamera.raw.RawNoiseProfileInfo): String =
                    profile.nameResId?.let(context::getString) ?: profile.getName()
                when {
                    importedProfiles.size == 1 && failedCount == 0 -> android.widget.Toast.makeText(
                        context,
                        context.getString(
                            R.string.raw_noise_profile_import_success,
                            profileName(importedProfiles.first()),
                        ),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    importedProfiles.isNotEmpty() && failedCount == 0 -> android.widget.Toast.makeText(
                        context,
                        context.getString(
                            R.string.raw_noise_profile_import_success_count,
                            importedProfiles.size,
                        ),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    importedProfiles.isNotEmpty() -> android.widget.Toast.makeText(
                        context,
                        context.getString(
                            R.string.raw_noise_profile_import_partial,
                            importedProfiles.size,
                            failedCount,
                        ),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    else -> android.widget.Toast.makeText(
                        context,
                        R.string.raw_noise_profile_import_failed,
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val photoSaveTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val permissionSaved = runCatching {
                context.contentResolver.takePersistableUriPermission(it, flags)
            }.isSuccess
            if (permissionSaved) {
                viewModel.setPhotoSavePath(PhotoSavePath.EXTERNAL_TREE, it.toString())
            } else {
                android.widget.Toast.makeText(
                    context,
                    R.string.settings_storage_path_permission_failed,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val videoRecordingTreeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val permissionSaved = runCatching {
                context.contentResolver.takePersistableUriPermission(it, flags)
            }.isSuccess
            if (permissionSaved) {
                viewModel.setVideoRecordingPath(VideoRecordingPath.EXTERNAL_TREE, it.toString())
            } else {
                android.widget.Toast.makeText(
                    context,
                    R.string.settings_storage_path_permission_failed,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val locationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.values.all { it }
        if (granted) {
            saveLocation = true
        }
    }

    // 日志查看器弹窗状态
    var showLogViewerDialog by remember { mutableStateOf(false) }
    var showGhostPermissionDialog by remember { mutableStateOf(false) }
    var isGhostPermissionFlowActive by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var downloadedUpdateApk by remember { mutableStateOf<File?>(null) }
    var showInstallUpdateDialog by remember { mutableStateOf(false) }
    var showRawBaselineRecipeEditor by remember { mutableStateOf(false) }
    var jpgMultiFrameDenoiseCountSliderValue by remember(jpgMultiFrameDenoiseFrameCount) {
        mutableStateOf(jpgMultiFrameDenoiseFrameCount.toFloat())
    }
    var jpgMultiFrameDenoiseOutputScaleUi by remember(jpgMultiFrameDenoiseOutputScale) {
        mutableStateOf(MultiFrameConfig.normalizeOutputScale(jpgMultiFrameDenoiseOutputScale))
    }
    var mlAeMaxHdrRatioUi by remember(mlAeMaxHdrRatio) {
        mutableStateOf(mlAeMaxHdrRatio)
    }
    var rawMaxOutputScaleUi by remember(rawMaxOutputScale) {
        mutableStateOf(MultiFrameConfig.normalizeOutputScale(rawMaxOutputScale))
    }

    val ghostLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
        onResult = { _ ->
            // Results are handled via the ON_RESUME lifecycle effect to avoid self-reference issues
        }
    )

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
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
    }

    LaunchedEffect(viewModel.showGhostPermissions) {
        if (viewModel.showGhostPermissions) {
            showGhostPermissionDialog = true
            viewModel.showGhostPermissions = false
        }
    }

    if (viewModel.showPaymentDialog) {
        val activity = context.findActivity()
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

    if (showDepthModelDownloadDialog) {
        var depthModelSource by remember { mutableStateOf(HfModelSource.preferred(context)) }
        DepthModelDownloadDialog(
            source = depthModelSource,
            onSourceChange = { depthModelSource = it },
            state = depthModelState,
            onDownload = { DepthModelManager.download(context, depthModelSource) },
            onDismiss = {
                showDepthModelDownloadDialog = false
                pendingDefaultVirtualAperture = null
            }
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

    if (showInstallUpdateDialog) {
        val apkFile = downloadedUpdateApk
        if (apkFile != null) {
            AlertDialog(
                onDismissRequest = { showInstallUpdateDialog = false },
                title = {
                    Text(
                        text = stringResource(R.string.update_ready_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.update_ready_message),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val installStarted = AppUpdateManager.startInstall(context, apkFile)
                            if (installStarted) {
                                showInstallUpdateDialog = false
                            } else {
                                android.widget.Toast.makeText(
                                    context,
                                    R.string.update_install_permission_hint,
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    ) {
                        Text(stringResource(R.string.update_install_now))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showInstallUpdateDialog = false }) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
    }

    val backgroundPainter = rememberBackgroundPainter(viewModel)
    val settingsRippleConfiguration = remember {
        RippleConfiguration(
            color = Color.White,
            rippleAlpha = SettingsRippleAlpha
        )
    }
    val screenTitle = when (selectedPage) {
        null -> stringResource(R.string.settings_title)
        SettingsPage.ASSIST -> stringResource(R.string.settings_section_assist)
        SettingsPage.FOCUS_LENS -> stringResource(R.string.settings_section_focus_lens)
        SettingsPage.CAPTURE_STORAGE -> stringResource(R.string.settings_section_capture_storage)
        SettingsPage.VIDEO -> stringResource(R.string.settings_section_video)
        SettingsPage.PHOTO_MODE -> stringResource(R.string.settings_section_photo_mode)
        SettingsPage.PROFESSIONAL_MODE -> stringResource(R.string.settings_section_professional_mode)
        SettingsPage.MONOCHROME_MODE -> stringResource(R.string.settings_section_monochrome_mode)
        SettingsPage.ULTRA_HIGH_RESOLUTION_MODE ->
            stringResource(R.string.settings_section_ultra_high_resolution_mode)
        SettingsPage.PHANTOM -> stringResource(R.string.phantom)
        SettingsPage.INTERFACE -> stringResource(R.string.settings_section_interface)
        SettingsPage.CONTENT_MANAGEMENT -> stringResource(R.string.settings_section_management)
        SettingsPage.SYSTEM_CONTROL -> stringResource(R.string.settings_section_system_control)
        SettingsPage.DATA_MAINTENANCE -> stringResource(R.string.settings_section_data_maintenance)
        SettingsPage.HELP_ABOUT -> stringResource(R.string.settings_section_help_about)
    }

    BackHandler(enabled = selectedPage != null) {
        selectedPage = null
    }
    val overviewScrollState = rememberScrollState()
    val detailScrollState = rememberScrollState()
    LaunchedEffect(selectedPage) {
        if (selectedPage != null) {
            detailScrollState.scrollTo(0)
        }
    }
    val settingsScrollState = if (selectedPage == null) overviewScrollState else detailScrollState

    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val m3ColorScheme = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalRippleConfiguration provides settingsRippleConfiguration) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .then(
                    if (isM3Style) {
                        Modifier.background(m3ColorScheme.surface)
                    } else {
                        Modifier
                            .background(SettingsBackgroundColor)
                            .paint(backgroundPainter, contentScale = ContentScale.Crop)
                            .background(SettingsBackgroundScrim)
                    }
                )
                .navigationBarsPadding()
        ) {
            // 顶部标题栏
            TopAppBar(
                title = {
                    if (isM3Style) {
                        Text(
                            text = screenTitle,
                            color = m3ColorScheme.onSurface,
                            style = MaterialTheme.typography.titleLarge
                        )
                    } else {
                        Text(
                            text = screenTitle,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (selectedPage == null) {
                                onBack()
                            } else {
                                selectedPage = null
                            }
                        },
                        modifier = Modifier.autoRotate()
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = if (isM3Style) m3ColorScheme.onSurface else Color.White
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isM3Style) m3ColorScheme.surface else Color.Transparent
                )
            )

            // 设置项列表
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(settingsScrollState)
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(modifier = Modifier.height(16.dp))

            when (selectedPage) {
                null -> {
                    SettingsCategoryOverview(
                        showPremium = !isPurchased,
                        onPremiumClick = {
                            context.findActivity()?.let { viewModel.purchase(it) }
                        },
                        onPageSelected = { selectedPage = it }
                    )
                }

                SettingsPage.ASSIST -> {
                    // 辅助工具
                    SettingsSection(
                        title = stringResource(R.string.settings_section_assist),
                        showTitle = false
                    ) {
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_grid_lines),
                            description = stringResource(R.string.settings_grid_description),
                            checked = showGrid,
                            onCheckedChange = { showGrid = it }
                        )

                        val gridStyleLabels = GridStyle.entries.associateWith { style ->
                            stringResource(style.labelRes)
                        }
                        DropdownSettingItem(
                            title = stringResource(R.string.settings_grid_style),
                            value = gridStyleLabels.getValue(state.gridStyle),
                            options = gridStyleLabels.values.toList(),
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { label ->
                                viewModel.setGridStyle(gridStyleLabels.entries.first { it.value == label }.key)
                            }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_level_indicator),
                            description = stringResource(R.string.settings_level_description),
                            checked = showLevelIndicator,
                            onCheckedChange = { showLevelIndicator = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_focus_peaking),
                            description = stringResource(R.string.settings_focus_peaking_description),
                            checked = focusPeakingEnabled,
                            onCheckedChange = { focusPeakingEnabled = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_focus_magnifier),
                            description = stringResource(R.string.settings_focus_magnifier_description),
                            checked = focusMagnifierEnabled,
                            onCheckedChange = { focusMagnifierEnabled = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )


                        SwitchSettingItem(
                            title = stringResource(
                                R.string.settings_photo_preview_stabilization
                            ),
                            description = stringResource(
                                R.string.settings_photo_preview_stabilization_description
                            ),
                            checked = state.photoPreviewStabilizationEnabled,
                            onCheckedChange = viewModel::setPhotoPreviewStabilizationEnabled,
                            enabled = viewModel.realtimeStabilizationCoordinator
                                .isCurrentCameraSupported,
                        )
                    }
                }

                SettingsPage.FOCUS_LENS -> {
                    // 对焦与镜头
                    SettingsSection(
                        title = stringResource(R.string.settings_focus_lens_group_autofocus)
                    ) {
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_eye_focus),
                            description = stringResource(R.string.settings_eye_focus_description),
                            checked = eyeFocusEnabled,
                            onCheckedChange = viewModel::setEyeFocusEnabled
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_focus_lens_group_lens_selection)
                    ) {
                        DefaultFocalLengthSetting(
                            viewModel = viewModel,
                            currentFocalLength = defaultFocalLength,
                            onFocalLengthSelected = { defaultFocalLength = it }
                        )

                        if (mainCameraIdOptions.size > 1) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            val currentMainCameraId = state.availableCameras.firstOrNull {
                                it.lensType == LensType.BACK_MAIN && abs(it.intrinsicZoomRatio - 1f) <= 0.01f
                            }?.cameraId
                            val selectedMainCameraId = preferredMainCameraId
                                ?.takeIf { mainCameraIdOptions.contains(it) }
                                ?: currentMainCameraId?.takeIf { mainCameraIdOptions.contains(it) }
                                ?: mainCameraIdOptions.first()
                            val mainCameraIdLabels = mainCameraIdOptions.map { cameraId ->
                                cameraId to stringResource(R.string.settings_main_camera_id_option, cameraId)
                            }
                            val selectedMainCameraLabel = mainCameraIdLabels
                                .firstOrNull { it.first == selectedMainCameraId }
                                ?.second
                                ?: selectedMainCameraId

                            DropdownSettingItem(
                                title = stringResource(R.string.settings_main_camera_id),
                                description = stringResource(R.string.settings_main_camera_id_description),
                                value = selectedMainCameraLabel,
                                options = mainCameraIdLabels.map { it.second },
                                isLoading = false,
                                onExpanded = {},
                                onOptionSelected = { label ->
                                    mainCameraIdLabels.firstOrNull { it.second == label }?.first?.let {
                                        viewModel.setPreferredMainCameraId(it)
                                    }
                                }
                            )
                        }

                        if (macroCameraIdOptions.size > 1) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            val macroCameraAutoLabel = stringResource(R.string.settings_macro_camera_id_auto)
                            val selectedMacroCameraId = preferredMacroCameraId
                                ?.takeIf { macroCameraIdOptions.contains(it) }
                            val macroCameraIdLabels: List<Pair<String?, String>> =
                                listOf(null to macroCameraAutoLabel) + macroCameraIdOptions.map { cameraId ->
                                    cameraId to stringResource(R.string.settings_main_camera_id_option, cameraId)
                                }
                            val selectedMacroCameraLabel = macroCameraIdLabels
                                .firstOrNull { it.first == selectedMacroCameraId }
                                ?.second
                                ?: macroCameraAutoLabel

                            DropdownSettingItem(
                                title = stringResource(R.string.settings_macro_camera_id),
                                description = stringResource(R.string.settings_macro_camera_id_description),
                                value = selectedMacroCameraLabel,
                                options = macroCameraIdLabels.map { it.second },
                                isLoading = false,
                                onExpanded = {},
                                onOptionSelected = { label ->
                                    macroCameraIdLabels.firstOrNull { it.second == label }?.let {
                                        viewModel.setPreferredMacroCameraId(it.first)
                                    }
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_section_calibration)
                    ) {
                        CameraOrientationSetting(
                            cameras = state.availableCameras,
                            orientationOffsets = userPreferences.cameraOrientationOffsets,
                            onOrientationSelected = viewModel::setCameraOrientationOffset
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_focus_lens_group_virtual_lens_depth),
                        infoText = stringResource(R.string.settings_info_isz_virtual_lenses)
                    ) {
                        NavigationSettingItem(
                            title = stringResource(R.string.depth_model_download_title),
                            description = stringResource(
                                if (isDepthModelInstalled) {
                                    R.string.depth_model_download_ready
                                } else {
                                    R.string.depth_model_download_description
                                }
                            ),
                            onClick = {
                                pendingDefaultVirtualAperture = null
                                showDepthModelDownloadDialog = true
                            }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_add_isz_lens),
                            description = stringResource(
                                R.string.settings_add_isz_lens_description,
                                iszLensConfigs.size
                            ),
                            onClick = { showAddIszLensDialog = true }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_default_virtual_aperture),
                            description = stringResource(
                                R.string.settings_default_virtual_aperture_description
                            ) + "\n" + stringResource(R.string.virtual_aperture_depth_model_description),
                            levels = listOf(0f to stringResource(R.string.settings_nr_level_off)) + listOf(
                                1.0f, 1.2f, 1.4f, 1.8f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f, 11f, 16f
                            ).map { it to "f/${if (it % 1f == 0f) it.toInt() else it}" },
                            currentLevel = if (isDepthModelInstalled) {
                                defaultVirtualAperture
                            } else {
                                0f
                            },
                            onLevelSelected = { aperture ->
                                if (aperture <= 0f || isDepthModelInstalled) {
                                    viewModel.setDefaultVirtualAperture(aperture)
                                } else {
                                    pendingDefaultVirtualAperture = aperture
                                    showDepthModelDownloadDialog = true
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_focus_lens_group_lens_discovery)
                    ) {
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_logical_multi_camera_discovery),
                            description = stringResource(R.string.settings_logical_multi_camera_discovery_description),
                            checked = enableLogicalMultiCameraDiscovery,
                            onCheckedChange = { enableLogicalMultiCameraDiscovery = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        TextInputSettingItem(
                            title = stringResource(R.string.settings_logical_camera_binding_whitelist),
                            description = stringResource(R.string.settings_logical_camera_binding_whitelist_description),
                            value = logicalCameraBindingWhitelist.joinToString(","),
                            onValueChange = { viewModel.setLogicalCameraBindingWhitelist(it) }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        TextInputSettingItem(
                            title = stringResource(R.string.settings_custom_lens_ids),
                            description = stringResource(R.string.settings_custom_lens_ids_description),
                            value = customLensIds.joinToString(","),
                            onValueChange = { viewModel.setCustomLensIds(it) }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        TextInputSettingItem(
                            title = stringResource(R.string.settings_lens_id_blacklist),
                            description = stringResource(R.string.settings_lens_id_blacklist_description),
                            value = lensIdBlacklist.joinToString(","),
                            onValueChange = { viewModel.setLensIdBlacklist(it) }
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_focus_lens_group_camera2_extensions),
                        infoText = stringResource(R.string.settings_info_camera2_extensions)
                    ) {
                        NavigationSettingItem(
                            title = stringResource(R.string.settings_custom_vendor_keys),
                            description = stringResource(
                                R.string.settings_custom_vendor_keys_description,
                                customVendorKeySettings.keys.size
                            ),
                            onClick = { showCustomVendorKeysDialog = true }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_custom_session_modes),
                            description = stringResource(
                                R.string.settings_custom_session_modes_description,
                                customSessionModeSettings.rules.size
                            ),
                            onClick = { showCustomSessionModesDialog = true }
                        )
                    }
                }

                SettingsPage.CAPTURE_STORAGE -> {
                    // 拍摄行为
                    SettingsSection(
                        title = stringResource(R.string.settings_section_capture_storage),
                        showTitle = false
                    ) {
                        NavigationSettingItem(
                            title = stringResource(R.string.settings_top_sheet_aspect_ratios),
                            description = stringResource(
                                R.string.settings_top_sheet_aspect_ratios_summary,
                                topSheetAspectRatios.joinToString(" / ") { it.getDisplayName() }
                            ),
                            onClick = { showAspectRatioDialog = true }
                        )

                        if (showAspectRatioDialog) {
                            AspectRatioDialog(
                                availableRatios = availablePhotoAspectRatios,
                                selectedRatios = topSheetAspectRatios,
                                customRatios = customAspectRatios,
                                onSelectionChange = { viewModel.setTopSheetAspectRatios(it) },
                                onAddCustomRatio = { width, height ->
                                    viewModel.addCustomAspectRatio(width, height)
                                },
                                onDeleteCustomRatio = { viewModel.deleteCustomAspectRatio(it) },
                                onDismiss = { showAspectRatioDialog = false }
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_mirror_front_camera),
                            description = stringResource(R.string.settings_mirror_front_camera_description),
                            checked = mirrorFrontCamera,
                            onCheckedChange = { mirrorFrontCamera = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_multiple_exposure_count),
                            description = stringResource(R.string.settings_multiple_exposure_count_description),
                            levels = listOf(
                                2 to "2",
                                3 to "3",
                                4 to "4",
                                5 to "5",
                                6 to "6"
                            ),
                            currentLevel = multipleExposureCount,
                            onLevelSelected = { multipleExposureCount = it },
                            infoText = stringResource(R.string.settings_info_multiple_exposure)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_photo_quality),
                            description = stringResource(R.string.settings_photo_quality_description),
                            levels = listOf(
                                90 to "90",
                                95 to "95",
                                100 to "100"
                            ),
                            currentLevel = photoQuality,
                            onLevelSelected = { photoQuality = it }
                        )

                        if (isHeicExportSupported) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_use_heic_export),
                                description = stringResource(R.string.settings_use_heic_export_description),
                                checked = useHeicExport,
                                onCheckedChange = { preferencesRepository.updateAsync { this.useHeicExport = it } },
                                infoText = stringResource(R.string.settings_info_heic_export)
                            )
                        }

                        if (isJpeg444ExportSupported) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_use_jpeg_444_export),
                                description = stringResource(R.string.settings_use_jpeg_444_export_description),
                                checked = useJpeg444Export,
                                onCheckedChange = { preferencesRepository.updateAsync { this.useJpeg444Export = it } },
                                infoText = stringResource(R.string.settings_info_jpeg_444)
                            )
                        }

                        if (LivePhotoFormat.isSelectionSupported()) {
                            var livePhotoFormat by rememberPreference(UserPreferences::livePhotoFormat)
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                            QualityLevelSetting(
                                title = stringResource(R.string.settings_live_photo_format),
                                description = null,
                                levels = listOf(
                                    LivePhotoFormat.AUTO to stringResource(R.string.settings_live_photo_format_auto),
                                    LivePhotoFormat.GOOGLE to stringResource(R.string.settings_live_photo_format_google),
                                ),
                                currentLevel = livePhotoFormat,
                                onLevelSelected = { livePhotoFormat = it },
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        DropdownSettingItem(
                            title = stringResource(
                                R.string.settings_storage_path_title,
                                stringResource(R.string.settings_storage_path_photo_title_arg)
                            ),
                            description = stringResource(
                                R.string.settings_storage_path_description,
                                stringResource(R.string.settings_storage_path_photo_description_arg)
                            ),
                            value = photoSavePathValue,
                            options = photoSavePathLabels,
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { selected ->
                                val selectedIndex = photoSavePathLabels.indexOf(selected)
                                when (photoSavePathOptions.getOrNull(selectedIndex)) {
                                    PhotoSavePath.DCIM_PHOTON -> {
                                        viewModel.setPhotoSavePath(PhotoSavePath.DCIM_PHOTON)
                                    }
                                    PhotoSavePath.EXTERNAL_TREE -> {
                                        photoSaveTreeLauncher.launch(null)
                                    }
                                    null -> Unit
                                }
                            }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_auto_save),
                            description = stringResource(R.string.settings_auto_save_description),
                            checked = autoSaveAfterCapture,
                            onCheckedChange = { autoSaveAfterCapture = it },
                            infoText = stringResource(R.string.settings_info_auto_save)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_save_location),
                            description = stringResource(R.string.settings_save_location_description),
                            checked = saveLocation,
                            onCheckedChange = { checked ->
                                if (checked) {
                                    val fineLocation = androidx.core.content.ContextCompat.checkSelfPermission(
                                        context,
                                        android.Manifest.permission.ACCESS_FINE_LOCATION
                                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                    val coarseLocation = androidx.core.content.ContextCompat.checkSelfPermission(
                                        context,
                                        android.Manifest.permission.ACCESS_COARSE_LOCATION
                                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED

                                    if (fineLocation || coarseLocation) {
                                        saveLocation = true
                                    } else {
                                        locationPermissionLauncher.launch(
                                            arrayOf(
                                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                                android.Manifest.permission.ACCESS_COARSE_LOCATION
                                            )
                                        )
                                    }
                                } else {
                                    saveLocation = false
                                }
                            }
                        )
                    }
                }

                SettingsPage.VIDEO -> {
                    val videoSettingsEnabled = !state.videoRecordingState.isRecording &&
                        !state.videoRecordingState.isProcessing
                    val eisRequiresYuv = userPreferences.videoStabilizationMode ==
                        VideoStabilizationMode.ENHANCED
                    val usesYuvInput = userPreferences.effectiveVideoInputMode == VideoInputMode.YUV
                    val videoInputLabels = listOf(
                        VideoInputMode.OES to stringResource(R.string.settings_video_input_oes),
                        VideoInputMode.YUV to stringResource(R.string.settings_video_input_yuv),
                    )
                    val stabilizationModes = state.videoCapabilities
                        .availableStabilizationModes
                        .ifEmpty {
                            VideoStabilizationMode.entries.filter { mode ->
                                mode != VideoStabilizationMode.ENHANCED ||
                                    viewModel.isAlgorithmicStabilizationSupported
                            }
                        }
                    val stabilizationModeLabels = stabilizationModes.map { mode ->
                        mode to when (mode) {
                            VideoStabilizationMode.OFF ->
                                stringResource(R.string.settings_video_stabilization_mode_off)
                            VideoStabilizationMode.EIS ->
                                stringResource(R.string.settings_video_stabilization_mode_eis)
                            VideoStabilizationMode.OIS ->
                                stringResource(R.string.settings_video_stabilization_mode_ois)
                            VideoStabilizationMode.ENHANCED ->
                                stringResource(R.string.settings_video_stabilization_mode_enhanced)
                        }
                    }
                    val selectedStabilizationModeLabel = stabilizationModeLabels
                        .firstOrNull { it.first == state.videoConfig.stabilizationMode }
                        ?.second
                        ?: state.videoConfig.stabilizationMode.displayName
                    SettingsSection(
                        title = stringResource(R.string.settings_section_video),
                        showTitle = false
                    ) {
                        DropdownSettingItem(
                            title = stringResource(R.string.settings_video_input_mode),
                            description = stringResource(
                                if (eisRequiresYuv) R.string.settings_video_input_eis_required
                                else R.string.settings_video_input_mode_description
                            ),
                            value = videoInputLabels.first {
                                it.first == userPreferences.effectiveVideoInputMode
                            }.second,
                            options = videoInputLabels.map { it.second },
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { selectedLabel ->
                                videoInputLabels.firstOrNull { it.second == selectedLabel }
                                    ?.first?.let { videoInputMode = it }
                            },
                            enabled = videoSettingsEnabled && !eisRequiresYuv,
                            infoText = stringResource(R.string.settings_info_video_input_mode),
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_nr_level),
                            description = stringResource(
                                if (usesYuvInput) R.string.settings_video_nr_yuv_description
                                else R.string.settings_video_nr_level_description
                            ),
                            levels = listOf(
                                NoiseReductionLevel.OFF to stringResource(R.string.settings_nr_level_off),
                                NoiseReductionLevel.FAST to stringResource(R.string.settings_nr_level_fast),
                                NoiseReductionLevel.HIGH_QUALITY to stringResource(R.string.settings_nr_level_high_quality),
                                NoiseReductionLevel.ZERO_SHUTTER_LAG to stringResource(R.string.settings_nr_level_zsl),
                                NoiseReductionLevel.MINIMAL to stringResource(R.string.settings_nr_level_minimal)
                            ).filterNot { usesYuvInput && it.first == NoiseReductionLevel.HIGH_QUALITY },
                            currentLevel = userPreferences.effectiveVideoNrLevel,
                            onLevelSelected = { videoNrLevel = it },
                            enabled = videoSettingsEnabled,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_edge_level),
                            description = stringResource(R.string.settings_video_edge_level_description),
                            levels = listOf(
                                0 to stringResource(R.string.settings_nr_level_off),
                                1 to stringResource(R.string.settings_nr_level_fast),
                                2 to stringResource(R.string.settings_nr_level_high_quality),
                                3 to stringResource(R.string.settings_nr_level_zsl)
                            ),
                            currentLevel = videoEdgeLevel,
                            onLevelSelected = { videoEdgeLevel = it },
                            enabled = videoSettingsEnabled,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        DropdownSettingItem(
                            title = stringResource(R.string.settings_video_stabilization_default),
                            description = stringResource(
                                R.string.settings_video_stabilization_default_description
                            ),
                            value = selectedStabilizationModeLabel,
                            options = stabilizationModeLabels.map { it.second },
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { selectedLabel ->
                                stabilizationModeLabels.firstOrNull { it.second == selectedLabel }
                                    ?.first
                                    ?.let(viewModel::setVideoStabilizationMode)
                            },
                            enabled = videoSettingsEnabled,
                        )

                        if (DeviceUtil.isOppo) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(
                                    R.string.settings_oppo_super_stabilization
                                ),
                                description = stringResource(
                                    if (usesYuvInput) R.string.settings_oppo_super_stabilization_yuv_disabled
                                    else R.string.settings_oppo_super_stabilization_description
                                ),
                                checked = userPreferences.effectiveOppoSuperStabilizationEnabled,
                                onCheckedChange =
                                    viewModel::setOppoSuperStabilizationEnabled,
                                enabled = videoSettingsEnabled && !usesYuvInput,
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        val stabilizationStrengthValueFormat = stringResource(
                            R.string.settings_video_stabilization_strength_value
                        )
                        SliderSettingItem(
                            title = stringResource(
                                R.string.settings_video_stabilization_strength
                            ),
                            description = stringResource(
                                R.string.settings_video_stabilization_strength_description
                            ),
                            value = videoEnhancedStabilizationStrengthUi,
                            valueRange = 0f..1f,
                            resetValue = DEFAULT_VIDEO_STABILIZATION_STRENGTH,
                            onResetValue = { strength ->
                                videoEnhancedStabilizationStrengthUi = strength
                                viewModel.setVideoEnhancedStabilizationStrength(strength)
                            },
                            onValueChange = { strength ->
                                videoEnhancedStabilizationStrengthUi =
                                    normalizeStabilizationStrength(strength)
                            },
                            onValueChangeFinished = {
                                viewModel.setVideoEnhancedStabilizationStrength(
                                    videoEnhancedStabilizationStrengthUi
                                )
                            },
                            valueTextFormatter = { strength ->
                                String.format(
                                    stabilizationStrengthValueFormat,
                                    (strength * 100f).roundToInt()
                                )
                            },
                            enabled = viewModel.isAlgorithmicStabilizationSupported,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        val stabilizationLookaheadValueFormat = stringResource(
                            R.string.settings_video_stabilization_lookahead_value
                        )
                        SliderSettingItem(
                            title = stringResource(
                                R.string.settings_video_stabilization_lookahead
                            ),
                            description = stringResource(
                                R.string.settings_video_stabilization_lookahead_description
                            ),
                            value = videoEnhancedStabilizationLookaheadUi.toFloat(),
                            valueRange = MIN_VIDEO_STABILIZATION_LOOKAHEAD.toFloat()..MAX_VIDEO_STABILIZATION_LOOKAHEAD.toFloat(),
                            resetValue = DEFAULT_VIDEO_STABILIZATION_LOOKAHEAD.toFloat(),
                            onResetValue = { lookahead ->
                                val intLookahead = lookahead.roundToInt()
                                videoEnhancedStabilizationLookaheadUi = intLookahead
                                viewModel.setVideoEnhancedStabilizationLookahead(intLookahead)
                            },
                            onValueChange = { lookahead ->
                                videoEnhancedStabilizationLookaheadUi =
                                    normalizeStabilizationLookahead(lookahead.roundToInt())
                            },
                            onValueChangeFinished = {
                                viewModel.setVideoEnhancedStabilizationLookahead(
                                    videoEnhancedStabilizationLookaheadUi
                                )
                            },
                            valueTextFormatter = { lookahead ->
                                String.format(
                                    stabilizationLookaheadValueFormat,
                                    lookahead.roundToInt()
                                )
                            },
                            enabled = viewModel.isAlgorithmicStabilizationSupported,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        val externalLensConfig =
                            userPreferences.externalLensStabilizationConfig
                        val externalLensOptions = remember(state.availableCameras) {
                            externalLensStabilizationOptions(state.availableCameras)
                        }
                        val configuredExternalLens = externalLensOptions.firstOrNull {
                            it.cameraId == externalLensConfig.physicalCameraId
                        }
                        val externalLensSummary = if (externalLensConfig.isEnabled) {
                            stringResource(
                                R.string.settings_external_lens_stabilization_configured,
                                configuredExternalLens?.let {
                                    externalLensStabilizationLabel(it)
                                } ?: externalLensConfig.physicalCameraId,
                                externalLensMagnificationLabel(
                                    externalLensConfig.magnification
                                ),
                            )
                        } else {
                            stringResource(
                                R.string.settings_external_lens_stabilization_description
                            )
                        }
                        NavigationSettingItem(
                            title = stringResource(
                                R.string.settings_external_lens_stabilization
                            ),
                            description = externalLensSummary,
                            enabled = viewModel.isAlgorithmicStabilizationSupported,
                            onClick = { showExternalLensStabilizationDialog = true },
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_separate_video_lut),
                            description = stringResource(R.string.settings_separate_video_lut_description),
                            checked = separateVideoLutEnabled,
                            onCheckedChange = viewModel::setSeparateVideoLutEnabled,
                            infoText = stringResource(R.string.settings_info_separate_video_lut)
                        )

                        if (separateVideoLutEnabled) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            val effectiveVideoLutId = videoLutId
                                ?: userPreferences.lutId
                                ?: availableLuts.firstOrNull { it.isDefault }?.id
                            val selectedVideoLutName = availableLuts
                                .find { it.id == effectiveVideoLutId }
                                ?.getName()
                                ?: stringResource(R.string.none)
                            NavigationSettingItem(
                                title = stringResource(R.string.settings_video_lut),
                                description = stringResource(
                                    R.string.settings_video_lut_description,
                                    selectedVideoLutName
                                ),
                                onClick = onVideoFilterManagementClick
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_video_lock_lens),
                            description = stringResource(R.string.settings_video_lock_lens_description),
                            checked = videoLensLockEnabled,
                            onCheckedChange = { videoLensLockEnabled = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_video_lock_white_balance),
                            description = stringResource(R.string.settings_video_lock_white_balance_description),
                            checked = videoWhiteBalanceLockEnabled,
                            onCheckedChange = { videoWhiteBalanceLockEnabled = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        DropdownSettingItem(
                            title = stringResource(
                                R.string.settings_storage_path_title,
                                stringResource(R.string.settings_storage_path_video_title_arg)
                            ),
                            description = stringResource(
                                R.string.settings_storage_path_description,
                                stringResource(R.string.settings_storage_path_video_description_arg)
                            ),
                            value = videoRecordingPathValue,
                            options = videoRecordingPathLabels,
                            isLoading = false,
                            onExpanded = {},
                            onOptionSelected = { selected ->
                                val selectedIndex = videoRecordingPathLabels.indexOf(selected)
                                when (videoRecordingPathOptions.getOrNull(selectedIndex)) {
                                    VideoRecordingPath.DCIM_PHOTON -> {
                                        viewModel.setVideoRecordingPath(VideoRecordingPath.DCIM_PHOTON)
                                    }
                                    VideoRecordingPath.EXTERNAL_TREE -> {
                                        videoRecordingTreeLauncher.launch(null)
                                    }
                                    null -> Unit
                                }
                            }
                        )
                    }
                }

                SettingsPage.PHOTO_MODE -> {
                    // 照片模式设置
                    var photoCaptureTemplate by rememberPreference(UserPreferences::photoCaptureTemplate)
                    var photoCaptureIntent by rememberPreference(UserPreferences::photoCaptureIntent)
                    val photoPreviewResolutions by preferenceValue { it.photoPreviewResolutions }
                    val photoCaptureResolutions by preferenceValue { it.photoCaptureResolutions }
                    val photoCaptureCapabilities by viewModel.photoCaptureCapabilities.collectAsState()
                    SettingsSection(
                        title = stringResource(R.string.settings_section_photo_mode),
                        showTitle = false
                    ) {
                        PhotoResolutionSetting(
                            title = stringResource(R.string.settings_photo_preview_resolution),
                            description = stringResource(R.string.settings_photo_preview_resolution_description),
                            cameras = state.availableCameras,
                            selectedResolutions = photoPreviewResolutions,
                            showMegapixels = false,
                            choicesProvider = { camera ->
                                val options = viewModel.getPhotoResolutionOptions(camera)
                                PhotoResolutionChoices(
                                    choices = options.previewSizes.map { PhotoResolutionChoice(it) },
                                    autoSize = options.autoPreviewSize,
                                )
                            },
                            onResolutionSelected = viewModel::setPhotoPreviewResolution,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        PhotoResolutionSetting(
                            title = stringResource(R.string.settings_photo_capture_resolution),
                            description = stringResource(R.string.settings_photo_capture_resolution_description),
                            cameras = state.availableCameras,
                            selectedResolutions = photoCaptureResolutions,
                            showMegapixels = true,
                            choicesProvider = { camera ->
                                val options = viewModel.getPhotoResolutionOptions(camera)
                                PhotoResolutionChoices(
                                    choices = options.captureSizes.map {
                                        PhotoResolutionChoice(it.size, isHighResolution = it.isHighResolution)
                                    },
                                    autoSize = options.autoCaptureSize,
                                )
                            },
                            onResolutionSelected = viewModel::setPhotoCaptureResolution,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_photo_capture_template),
                            description = stringResource(R.string.settings_photo_capture_template_description),
                            levels = PhotoCaptureTemplate.entries.map { it to stringResource(it.labelRes) },
                            currentLevel = photoCaptureTemplate,
                            onLevelSelected = { photoCaptureTemplate = it },
                            isLevelEnabled = { it in photoCaptureCapabilities.templates },
                            infoText = stringResource(R.string.settings_info_photo_capture_template)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_photo_capture_intent),
                            description = stringResource(R.string.settings_photo_capture_intent_description),
                            levels = PhotoCaptureIntent.entries.map { it to stringResource(it.labelRes) },
                            currentLevel = photoCaptureIntent,
                            onLevelSelected = { photoCaptureIntent = it },
                            isLevelEnabled = { it in photoCaptureCapabilities.intents },
                            infoText = stringResource(R.string.settings_info_photo_capture_intent)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        SliderSettingItem(
                            title = stringResource(R.string.settings_multi_frame_denoise_frame_count),
                            description = stringResource(
                                R.string.settings_multi_frame_denoise_frame_count_description
                            ),
                            value = jpgMultiFrameDenoiseCountSliderValue,
                            valueRange = MultiFrameConfig.MIN_DENOISE_FRAME_COUNT.toFloat()..
                                MultiFrameConfig.MAX_FRAME_COUNT.toFloat(),
                            onValueChange = {
                                jpgMultiFrameDenoiseCountSliderValue = it.roundToInt().toFloat()
                            },
                            resetValue = MultiFrameConfig.DEFAULT_DENOISE_FRAME_COUNT.toFloat(),
                            onValueChangeFinished = {
                                viewModel.setJpgMultiFrameDenoiseFrameCount(
                                    jpgMultiFrameDenoiseCountSliderValue.roundToInt()
                                )
                            },
                            valueTextFormatter = { it.roundToInt().toString() },
                            infoText = stringResource(R.string.settings_info_multi_frame_denoise)
                        )

                        val jpgOutputScaleValueFormat = stringResource(R.string.settings_jpg_multi_frame_denoise_output_scale_value)
                        SliderSettingItem(
                            title = stringResource(R.string.settings_jpg_multi_frame_denoise_output_scale),
                            description = stringResource(
                                R.string.settings_jpg_multi_frame_denoise_output_scale_description
                            ),
                            value = jpgMultiFrameDenoiseOutputScaleUi,
                            valueRange = MultiFrameConfig.MIN_OUTPUT_SCALE..MultiFrameConfig.MAX_OUTPUT_SCALE,
                            resetValue = MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
                            onResetValue = { scale ->
                                jpgMultiFrameDenoiseOutputScaleUi = scale
                                viewModel.setJpgMultiFrameDenoiseOutputScale(scale)
                            },
                            onValueChange = {
                                jpgMultiFrameDenoiseOutputScaleUi = MultiFrameConfig.normalizeOutputScale(it)
                            },
                            onValueChangeFinished = {
                                viewModel.setJpgMultiFrameDenoiseOutputScale(jpgMultiFrameDenoiseOutputScaleUi)
                            },
                            valueTextFormatter = { scale -> String.format(jpgOutputScaleValueFormat, scale) },
                            infoText = stringResource(R.string.settings_info_multi_frame_output_scale)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_nr_level),
                            description = stringResource(R.string.settings_nr_level_description),
                            levels = listOf(
                                NoiseReductionLevel.OFF to stringResource(R.string.settings_nr_level_off),
                                NoiseReductionLevel.FAST to stringResource(R.string.settings_nr_level_fast),
                                NoiseReductionLevel.HIGH_QUALITY to stringResource(R.string.settings_nr_level_high_quality),
                                NoiseReductionLevel.ZERO_SHUTTER_LAG to stringResource(R.string.settings_nr_level_zsl),
                                NoiseReductionLevel.MINIMAL to stringResource(R.string.settings_nr_level_minimal)
                            ),
                            currentLevel = nrLevel,
                            onLevelSelected = { nrLevel = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_edge_level),
                            description = stringResource(R.string.settings_edge_level_description),
                            levels = listOf(
                                0 to stringResource(R.string.settings_nr_level_off),
                                1 to stringResource(R.string.settings_nr_level_fast),
                                2 to stringResource(R.string.settings_nr_level_high_quality),
                                3 to stringResource(R.string.settings_nr_level_zsl)
                            ),
                            currentLevel = edgeLevel,
                            onLevelSelected = { edgeLevel = it }
                        )

                        if (state.isP010Supported) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_use_p010),
                                description = stringResource(R.string.settings_use_p010_description),
                                checked = useP010,
                                onCheckedChange = { useP010 = it },
                                infoText = stringResource(R.string.settings_info_p010)
                            )
                        }

                        if (state.isP3Supported) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_use_p3_color_space),
                                description = stringResource(R.string.settings_use_p3_color_space_description),
                                checked = useP3ColorSpace,
                                onCheckedChange = { viewModel.setUseP3ColorSpace(it) },
                                infoText = stringResource(R.string.settings_info_p3_color_space)
                            )
                        }

                    }
                }

                SettingsPage.PROFESSIONAL_MODE -> {
                    val rawTuningProfileModified by viewModel.rawTuningProfileModified.collectAsState()
                    val isMultiFrameProMode = rawProcessingMode.isMultiFrame
                    SettingsSection(
                        title = stringResource(R.string.settings_raw_tuning_title),
                        showTitle = false,
                    ) {
                        RawTuningProfileSelector(
                            selectedProfileId = rawTuningProfileId,
                            selectedProfileModified = rawTuningProfileModified,
                            availableProfiles = availableRawTuningProfiles,
                            onSelectProfile = viewModel::selectRawTuningProfile,
                            onImportProfiles = viewModel::importRawTuningProfiles,
                            onRenameProfile = viewModel::renameRawTuningProfile,
                            onDeleteProfile = viewModel::deleteRawTuningProfile,
                            onExportProfile = viewModel::exportRawTuningProfile,
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_professional_group_capture_processing)
                    ) {
                        QualityLevelSetting(
                            title = stringResource(R.string.settings_raw_processing_mode),
                            description = stringResource(R.string.settings_raw_processing_mode_description),
                            levels = listOf(
                                RawProcessingMode.HIGH_QUALITY to stringResource(
                                    R.string.settings_raw_processing_mode_high_quality
                                ),
                                RawProcessingMode.FAST to stringResource(
                                    R.string.settings_raw_processing_mode_fast
                                ),
                            ),
                            currentLevel = rawProcessingMode,
                            onLevelSelected = viewModel::setRawProcessingMode,
                            infoText = stringResource(R.string.settings_info_raw_processing_mode),
                        )

                        if (isMultiFrameProMode) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            RawTuningSlider(
                                lensId = null,
                                title = stringResource(R.string.settings_hdr_plus_frame_count),
                                description = stringResource(
                                    R.string.settings_hdr_plus_frame_count_description
                                ),
                                value = proRawTuningValues.hdrPlusFrameCount.toFloat(),
                                valueRange = MultiFrameConfig.MIN_HDR_PLUS_FRAME_COUNT.toFloat()..
                                    MultiFrameConfig.MAX_FRAME_COUNT.toFloat(),
                                resetValue = proRawTuningResetValues.hdrPlusFrameCount.toFloat(),
                                onCommit = { count ->
                                    editProRawTuning { it.copy(hdrPlusFrameCount = count?.roundToInt()) }
                                },
                                integerValue = true,
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_hdr_plus_bracket_exposure),
                                description = stringResource(R.string.settings_hdr_plus_bracket_exposure_description),
                                checked = hdrPlusBracketExposureEnabled,
                                onCheckedChange = viewModel::setHdrPlusBracketExposureEnabled,
                                infoText = stringResource(R.string.settings_info_hdr_plus_bracket),
                            )
                        } else {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            QualityLevelSetting(
                                title = stringResource(R.string.settings_raw_demosaic_algorithm),
                                description = stringResource(R.string.settings_raw_demosaic_algorithm_description),
                                levels = listOf(
                                    RawDemosaicAlgorithm.SABRE_RESOLVE to stringResource(
                                        R.string.settings_raw_demosaic_algorithm_standard
                                    ),
                                    RawDemosaicAlgorithm.VGN to stringResource(
                                        R.string.settings_raw_demosaic_algorithm_fine
                                    ),
                                ),
                                currentLevel = rawDemosaicAlgorithm,
                                onLevelSelected = viewModel::setRawDemosaicAlgorithm,
                                infoText = stringResource(R.string.settings_info_raw_demosaic),
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_raw_preview_stream),
                            description = stringResource(R.string.settings_raw_preview_stream_description),
                            levels = listOf(
                                RawPreviewStream.AUTO to stringResource(R.string.settings_raw_preview_stream_auto),
                                RawPreviewStream.RAW to stringResource(R.string.settings_raw_preview_stream_raw),
                                RawPreviewStream.YUV to stringResource(R.string.settings_raw_preview_stream_yuv),
                            ),
                            currentLevel = userPreferences.rawPreviewStream,
                            onLevelSelected = viewModel::setRawPreviewStream,
                            infoText = stringResource(R.string.settings_info_raw_preview_stream),
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_raw_capture_format),
                            description = stringResource(R.string.settings_raw_capture_format_description),
                            levels = listOf(
                                RawCaptureFormat.AUTO to stringResource(R.string.settings_raw_capture_format_auto),
                                RawCaptureFormat.RAW12 to stringResource(R.string.settings_raw_capture_format_raw12),
                                RawCaptureFormat.RAW10 to stringResource(R.string.settings_raw_capture_format_raw10),
                                RawCaptureFormat.RAW_SENSOR to stringResource(R.string.settings_raw_capture_format_raw_sensor),
                            ),
                            currentLevel = userPreferences.rawCaptureFormat,
                            onLevelSelected = viewModel::setRawCaptureFormat,
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_professional_group_exposure_dr)
                    ) {
                        val effectiveExposureMode = userPreferences.rawAdaptiveExposureModeForLens(
                            state.currentCameraId, state.getCurrentCameraInfo()?.sensorSizeGroup,
                        )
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
                            currentLevel = effectiveExposureMode,
                            onLevelSelected = { mode ->
                                preferencesRepository.updateAsync { rawAdaptiveExposureModeOverride = mode }
                            },
                        )

                        if (effectiveExposureMode == RawAdaptiveExposureMode.GOOGLE_LTM) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                            SwitchSettingItem(
                                title = stringResource(R.string.settings_google_ltm_dehaze),
                                description = stringResource(R.string.settings_google_ltm_dehaze_description),
                                checked = userPreferences.googleLtmDehazeEnabled,
                                onCheckedChange = { enabled ->
                                    preferencesRepository.updateAsync { googleLtmDehazeEnabled = enabled }
                                },
                            )
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                            SwitchSettingItem(
                                title = stringResource(R.string.settings_google_ltm_dha),
                                description = stringResource(R.string.settings_google_ltm_dha_description),
                                checked = userPreferences.googleLtmDhaEnabled,
                                onCheckedChange = { enabled ->
                                    preferencesRepository.updateAsync { googleLtmDhaEnabled = enabled }
                                },
                            )
                        }

                        if (effectiveExposureMode == RawAdaptiveExposureMode.OFF) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                            SwitchSettingItem(
                                title = stringResource(R.string.settings_raw_auto_exposure),
                                description = stringResource(R.string.settings_raw_auto_exposure_description),
                                checked = userPreferences.rawAutoExposureEnabled,
                                onCheckedChange = { enabled ->
                                    preferencesRepository.updateAsync { rawAutoExposureEnabled = enabled }
                                },
                            )
                        }

                        if (effectiveExposureMode != RawAdaptiveExposureMode.OFF) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                            SliderSettingItem(
                                title = stringResource(R.string.settings_ml_ae_max_hdr_ratio),
                                description = stringResource(R.string.settings_ml_ae_max_hdr_ratio_description),
                                value = mlAeMaxHdrRatioUi,
                                valueRange = RawSceneExposureMath.MIN_CONFIGURED_MAX_HDR_RATIO..
                                    RawSceneExposureMath.MAX_CONFIGURED_MAX_HDR_RATIO,
                                onValueChange = { mlAeMaxHdrRatioUi = (it * 10f).roundToInt() / 10f },
                                onValueChangeFinished = { preferencesRepository.updateAsync { this.mlAeMaxHdrRatio = mlAeMaxHdrRatioUi } },
                                resetValue = RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO,
                                valueTextFormatter = { String.format(Locale.getDefault(), "%.1f×", it) },
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_raw_min_shutter_speed),
                            description = stringResource(
                                R.string.settings_raw_min_shutter_speed_description
                            ),
                            levels = RAW_MIN_SHUTTER_SPEED_OPTIONS.map { value ->
                                value to if (value == 0L) {
                                    stringResource(R.string.video_option_off)
                                } else {
                                    "1/${(1_000_000_000L / value).toInt()}"
                                }
                            },
                            currentLevel = rawMinShutterSpeedNs,
                            onLevelSelected = { rawMinShutterSpeedNs = it },
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_professional_group_image_quality)
                    ) {
                        if (isMultiFrameProMode) {
                            QualityLevelSetting(
                                title = stringResource(R.string.settings_raw_output_upscale_mode),
                                description = stringResource(
                                    R.string.settings_raw_output_upscale_mode_description
                                ),
                                levels = listOf(
                                    RawOutputUpscaleMode.LANCZOS3 to stringResource(
                                        R.string.settings_raw_output_upscale_mode_lanczos
                                    ),
                                    RawOutputUpscaleMode.MGC_RAISR to stringResource(
                                        R.string.settings_raw_output_upscale_mode_raisr
                                    ),
                                ),
                                currentLevel = rawOutputUpscaleMode,
                                onLevelSelected = viewModel::setRawOutputUpscaleMode,
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            val valueFormat = stringResource(R.string.settings_raw_max_output_scale_value)
                            val raisrUpscaleActive = rawOutputUpscaleMode.isMgcRaisr
                            SliderSettingItem(
                                title = stringResource(R.string.settings_raw_max_output_scale),
                                description = stringResource(
                                    if (raisrUpscaleActive) {
                                        R.string.settings_raw_max_output_scale_description_raisr
                                    } else {
                                        R.string.settings_raw_max_output_scale_description
                                    }
                                ),
                                value = rawMaxOutputScaleUi,
                                valueRange = MultiFrameConfig.MIN_OUTPUT_SCALE..MultiFrameConfig.MAX_OUTPUT_SCALE,
                                resetValue = proRawTuningResetValues.requestedRawMaxOutputScale,
                                onResetValue = { scale ->
                                    rawMaxOutputScaleUi = scale
                                    viewModel.setRawMaxOutputScale(scale)
                                },
                                onValueChange = {
                                    rawMaxOutputScaleUi = MultiFrameConfig.normalizeOutputScale(it)
                                },
                                onValueChangeFinished = {
                                    viewModel.setRawMaxOutputScale(rawMaxOutputScaleUi)
                                },
                                valueTextFormatter = { scale -> String.format(valueFormat, scale) },
                                enabled = !raisrUpscaleActive,
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        }

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_raw_digital_zoom_resampling),
                            description = stringResource(R.string.settings_raw_digital_zoom_resampling_description),
                            checked = rawDigitalZoomResamplingEnabled,
                            onCheckedChange = { preferencesRepository.updateAsync { this.rawDigitalZoomResamplingEnabled = it } },
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        RawTuningSlider(
                            lensId = null,
                            title = stringResource(R.string.settings_raw_max_default_sharpening),
                            description = stringResource(
                                R.string.settings_raw_max_default_sharpening_description
                            ),
                            value = proRawTuningValues.rawMaxSharpening,
                            valueRange = RawSharpeningDefaults.valueRange,
                            resetValue = proRawTuningResetValues.rawMaxSharpening,
                            onCommit = { strength ->
                                editProRawTuning { it.copy(rawMaxSharpening = strength) }
                            },
                        )

                        if (availableRawNoiseProfiles.isNotEmpty()) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            val cameras = state.availableCameras.distinctBy { it.cameraId }
                            val profileIdsByLens = cameras.mapNotNull { camera ->
                                val lensId = camera.cameraId
                                rawTuningConfiguration.lenses[lensId]?.rawNoiseProfileId?.let { lensId to it }
                            }.toMap()
                            val inheritedProfileIdsByLens = cameras.associate { camera ->
                                val lensId = camera.cameraId
                                val inherited = if (lensId in profileIdsByLens) {
                                    rawTuningConfiguration.edit(lensId) { it.copy(rawNoiseProfileId = null) }
                                } else {
                                    rawTuningConfiguration
                                }
                                lensId to inherited.settingsForLens(lensId, camera.sensorSizeGroup).rawNoiseProfileId
                            }

                            RawNoiseProfileSelector(
                                selectedProfileId = proRawTuningValues.rawNoiseProfileId,
                                profileIdsByLens = profileIdsByLens,
                                inheritedProfileIdsByLens = inheritedProfileIdsByLens,
                                lensOptions = rawDcpLensOptions(cameras),
                                availableProfiles = availableRawNoiseProfiles,
                                onSelectProfile = { profileId ->
                                    editProRawTuning { it.copy(rawNoiseProfileId = profileId) }
                                },
                                onSelectLensProfile = { lensId, profileId ->
                                    editRawTuning(lensId) { it.copy(rawNoiseProfileId = profileId) }
                                },
                                onImportProfile = {
                                    importRawNoiseProfileLauncher.launch(arrayOf("*/*"))
                                },
                                onDeleteProfile = { profile ->
                                    viewModel.deleteRawNoiseProfile(profile.id) { success ->
                                        android.widget.Toast.makeText(
                                            context,
                                            if (success) {
                                                R.string.raw_noise_profile_delete_success
                                            } else {
                                                R.string.raw_noise_profile_delete_failed
                                            },
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                },
                            )
                            if (availableRawNoiseProfiles.none { it.id == proRawTuningValues.rawNoiseProfileId }) {
                                Text(
                                    text = stringResource(
                                        R.string.settings_raw_tuning_profile_unavailable,
                                        proRawTuningValues.rawNoiseProfileId,
                                    ),
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 13.sp,
                                )
                            }
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        RawTuningSlider(
                            lensId = null,
                            title = stringResource(R.string.settings_raw_max_default_luma_denoise),
                            description = stringResource(
                                R.string.settings_raw_max_default_luma_denoise_description
                            ),
                            value = proRawTuningValues.rawMaxNoiseReduction,
                            valueRange = DenoiseStrength.valueRange,
                            resetValue = proRawTuningResetValues.rawMaxNoiseReduction,
                            onCommit = { strength ->
                                editProRawTuning { it.copy(rawMaxNoiseReduction = strength) }
                            },
                        )

                        val proLumaDenoiseScope = if (isMultiFrameProMode) {
                            LumaDenoiseScope.RAW_MAX
                        } else {
                            LumaDenoiseScope.SINGLE_FRAME
                        }
                        val proLumaCurve = remember(rawTuningConfiguration, proLumaDenoiseScope) {
                            RawLumaDenoiseCurve.fromProfile(
                                rawTuningConfiguration.imagingForLens(null).profile,
                                proLumaDenoiseScope,
                            )
                        }
                        val proDefaultLumaCurve = remember(proLumaDenoiseScope) {
                            RawLumaDenoiseCurve.fromProfile(
                                RawTuningConfiguration.bundled.imagingForLens(null).profile,
                                proLumaDenoiseScope,
                            )
                        }
                        LumaDenoiseCurveDetailEditor(
                            curve = proLumaCurve,
                            defaultCurve = proDefaultLumaCurve,
                            onCommitCurve = { updated ->
                                editProRawTuning { override ->
                                    override.copy(
                                        imaging = RawLumaDenoiseCurve.patchCommonImagingOverride(
                                            currentOverrideJson = override.imaging,
                                            scope = proLumaDenoiseScope,
                                            updatedCurve = updated,
                                            defaultCurve = proDefaultLumaCurve,
                                        ),
                                    )
                                }
                            },
                            stateKey = proLumaDenoiseScope,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        RawTuningSlider(
                            lensId = null,
                            title = stringResource(R.string.settings_raw_max_default_chroma_denoise),
                            description = stringResource(
                                R.string.settings_raw_max_default_chroma_denoise_description
                            ),
                            value = proRawTuningValues.rawMaxChromaNoiseReduction,
                            valueRange = DenoiseStrength.valueRange,
                            resetValue = proRawTuningResetValues.rawMaxChromaNoiseReduction,
                            onCommit = { strength ->
                                editProRawTuning { it.copy(rawMaxChromaNoiseReduction = strength) }
                            },
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(title = stringResource(R.string.recipe_tab_light)) {
                        RawLightAdjustmentSliders(
                            rawExposureCompensation = rawExposureCompensationUi,
                            rawHighlightsAdjustment = rawHighlightsAdjustmentUi,
                            rawShadowsAdjustment = rawShadowsAdjustmentUi,
                            rawBlackPointCorrection = rawBlackPointCorrectionUi,
                            rawWhitePointCorrection = rawWhitePointCorrectionUi,
                            onRawExposureCompensationChange = { rawExposureCompensationUi = it },
                            onRawHighlightsAdjustmentChange = { rawHighlightsAdjustmentUi = it },
                            onRawShadowsAdjustmentChange = { rawShadowsAdjustmentUi = it },
                            onRawBlackPointCorrectionChange = { rawBlackPointCorrectionUi = it },
                            onRawWhitePointCorrectionChange = { rawWhitePointCorrectionUi = it },
                            onAdjustmentStart = { isRawSliderAdjusting = true },
                            onAdjustmentEnd = ::commitRawSliderValues,
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_raw_group_development)
                    ) {
                        RawRenderingEngineSettingsPanel(
                            selectedDcpId = rawDcpId,
                            selectedCalibrationDcpId = rawCalibrationDcpId,
                            rawCalibrationDcpIdsByLens = rawCalibrationDcpIdsByLens,
                            dcpLensOptions = rawDcpLensOptions(state.availableCameras),
                            availableDcps = availableDcps,
                            rawRenderingEngine = rawColorEngine,
                            rawExposureCompensation = rawExposureCompensationUi,
                            rawToneMappingParameters = rawToneMappingParametersUi,
                            spectralFilmSelection = rawSpectralFilmSelection
                                ?: SpectralFilmSelection(rawSpectralFilmStock ?: "kodak_portra_400"),
                            spectralFilmPrint = rawSpectralFilmPrint ?: "kodak_portra_endura",
                            onSelectDcp = { viewModel.setRawDcpId(it) },
                            onSelectCalibrationDcp = { viewModel.setRawCalibrationDcpId(it) },
                            onRawCalibrationDcpIdsByLensChange = { viewModel.setRawCalibrationDcpIdsByLens(it) },
                            onImportDcp = { targetRole ->
                                pendingImportDcpRole = targetRole
                                importDcpLauncher.launch(arrayOf("*/*"))
                            },
                            onDeleteDcp = { dcp ->
                                viewModel.deleteRawDcp(dcp.id) { success ->
                                    android.widget.Toast.makeText(
                                        context,
                                        if (success) R.string.raw_dcp_delete_success else R.string.raw_dcp_delete_failed,
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            onRawColorEngineChange = { viewModel.setRawColorEngine(it) },
                            onRawToneMappingParametersChange = { rawToneMappingParametersUi = it },
                            onSpectralFilmSelectionChange = { viewModel.setRawSpectralFilmSelection(it) },
                            onSpectralFilmPrintChange = { viewModel.setRawSpectralFilmPrint(it) },
                            fotufilmDocument = rawFotufilmDocument,
                            onFotufilmDocumentChange = { viewModel.setRawFotufilmDocument(it) },
                            onAdjustmentStart = { isRawSliderAdjusting = true },
                            onAdjustmentEnd = ::commitRawSliderValues,
                            hncsFilmCurveMode = rawHncsFilmCurveMode,
                            onHncsFilmCurveModeChange = viewModel::setRawHncsFilmCurveMode,
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_baseline_raw_title),
                        showTitle = false,
                    ) {
                        RawBaselineColorCorrectionSelector(
                            selectedLutId = rawBaselineLutId,
                            availableLuts = availableLuts,
                            thumbnail = previewThumbnail,
                            onSelectLut = viewModel::setRawBaselineLutId,
                            onEditRecipe = { showRawBaselineRecipeEditor = true },
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_raw_group_capture_output)
                    ) {
                        if (isHdrSettingsSupported) {
                            SwitchSettingItem(
                                title = stringResource(R.string.settings_ultra_hdr_gain_map),
                                description = stringResource(
                                    R.string.settings_ultra_hdr_gain_map_description
                                ),
                                checked = ultraHdrGainMapEnabled,
                                onCheckedChange = { preferencesRepository.updateAsync { this.ultraHdrGainMapEnabled = it } },
                                infoText = stringResource(R.string.settings_info_ultra_hdr),
                            )

                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 8.dp),
                                color = Color.White.copy(alpha = 0.1f)
                            )
                        }

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_export_dng_with_raw_export),
                            description = stringResource(R.string.settings_export_dng_with_raw_export_description),
                            levels = listOf(
                                false to stringResource(R.string.settings_professional_export_jpg),
                                true to stringResource(R.string.settings_professional_export_raw_jpg),
                            ),
                            currentLevel = exportDngWithRawExport,
                            onLevelSelected = { exportDngWithRawExport = it },
                            infoText = stringResource(R.string.settings_info_export_dng),
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    SettingsSection(
                        title = stringResource(R.string.settings_raw_group_sensor_correction)
                    ) {
                        QualityLevelSetting(
                            title = stringResource(R.string.settings_raw_color_calibration_mode),
                            description = stringResource(
                                R.string.settings_raw_color_calibration_mode_description
                            ),
                            levels = listOf(
                                RawColorCalibrationMode.AUTO to stringResource(
                                    R.string.settings_raw_color_calibration_mode_auto
                                ),
                                RawColorCalibrationMode.DNG_DEFAULT to stringResource(
                                    R.string.settings_raw_color_calibration_mode_dng_default
                                ),
                                RawColorCalibrationMode.BUILT_IN to stringResource(
                                    R.string.settings_raw_color_calibration_mode_built_in
                                ),
                            ),
                            currentLevel = rawColorCalibrationMode,
                            onLevelSelected = { preferencesRepository.updateAsync { this.rawColorCalibrationMode = it } },
                            infoText = stringResource(R.string.settings_info_raw_color_calibration),
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 12.dp),
                            color = Color.White.copy(alpha = 0.1f)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_raw_lens_shading_correction),
                            description = stringResource(R.string.settings_raw_lens_shading_correction_description),
                            checked = rawLensShadingCorrectionEnabled,
                            onCheckedChange = { rawLensShadingCorrectionEnabled = it },
                            infoText = stringResource(R.string.settings_info_raw_lens_shading)
                        )

                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 8.dp),
                            color = Color.White.copy(alpha = 0.1f)
                        )

                        RawDngMetadataCorrectionSetting(
                            cameras = state.availableCameras,
                            blackLevelModes = rawBlackLevelModes,
                            customBlackLevels = rawCustomBlackLevels,
                            whiteLevelModes = rawWhiteLevelModes,
                            customWhiteLevels = rawCustomWhiteLevels,
                            cfaCorrectionModes = rawCfaCorrectionModes,
                            onCorrectionsChange = viewModel::setRawDngMetadataCorrections
                        )
                    }
                }

                SettingsPage.MONOCHROME_MODE -> {
                    SettingsSection(
                        title = stringResource(R.string.settings_section_monochrome_mode),
                        showTitle = false,
                    ) {
                        RawTuningSlider(
                            lensId = null,
                            title = stringResource(R.string.settings_monochrome_frame_count),
                            description = stringResource(R.string.settings_monochrome_frame_count_description),
                            value = monochromeFrameCount.toFloat(),
                            valueRange = MonochromeConfig.MIN_FRAME_COUNT.toFloat()..
                                MonochromeConfig.MAX_FRAME_COUNT.toFloat(),
                            resetValue = MonochromeConfig.DEFAULT_FRAME_COUNT.toFloat(),
                            onCommit = { count ->
                                viewModel.setMonochromeFrameCount(
                                    count?.roundToInt() ?: MonochromeConfig.DEFAULT_FRAME_COUNT,
                                )
                            },
                            integerValue = true,
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 16.dp),
                        )

                        MonochromeToneStyleSelector(
                            selectedStyle = monochromeToneStyle,
                            onStyleSelected = viewModel::setMonochromeToneStyle,
                            showHeader = true,
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        MonochromeOpticalFilterSelector(
                            selectedFilter = monochromeOpticalFilter,
                            onFilterSelected = viewModel::setMonochromeOpticalFilter,
                        )
                    }
                }

                SettingsPage.ULTRA_HIGH_RESOLUTION_MODE -> {
                    UltraHighResolutionSettings(
                        lensOptions = rawTuningLensOptions,
                        lensId = rawTuningLensId,
                        onSelectLens = { rawTuningLensId = it },
                        values = rawTuningValues,
                        resetValues = rawTuningResetValues,
                        currentOverride = rawTuningLensId?.let(rawTuningConfiguration.lenses::get),
                        onEdit = { editRawTuning(editingRawTuningLensId, it) },
                        onResetCommon = {
                            preferencesRepository.updateAsync {
                                RawTuningConfiguration.reloadBundled(context.applicationContext)
                                this.rawTuningConfiguration = this.rawTuningConfiguration.edit(null) {
                                    it.copy(
                                        ultraHighResolutionFrameCount = null,
                                        ultraHighResolutionNoiseReduction = null,
                                        ultraHighResolutionChromaNoiseReduction = null,
                                        ultraHighResolutionSharpening = null,
                                    )
                                }
                            }
                        },
                    )
                }

                SettingsPage.PHANTOM -> {
                    if (DeviceUtil.canShowPhantom) {
                        // 幻影模式设置
                        SettingsSection(
                            title = stringResource(R.string.ghost_mode),
                            showTitle = false
                        ) {
                            SwitchSettingItem(
                                title = stringResource(R.string.ghost_mode),
                                description = stringResource(R.string.ghost_mode_dialog_description),
                                checked = phantomMode,
                                onCheckedChange = { enabled ->
                                    if (enabled && (!Settings.canDrawOverlays(context) || !Environment.isExternalStorageManager())) {
                                        showGhostPermissionDialog = true
                                    } else if (enabled != phantomMode) {
                                        viewModel.togglePhantomMode()
                                    }
                                }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_phantom_button_hidden),
                                description = stringResource(R.string.settings_phantom_button_hidden_description),
                                checked = phantomButtonHidden,
                                onCheckedChange = { phantomButtonHidden = it }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_launch_camera_on_phantom_mode),
                                description = stringResource(R.string.settings_launch_camera_on_phantom_mode_description),
                                checked = launchCameraOnPhantomMode,
                                onCheckedChange = { launchCameraOnPhantomMode = it }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_phantom_pip_preview),
                                description = stringResource(R.string.settings_phantom_pip_preview_description),
                                checked = phantomPipPreview,
                                onCheckedChange = { phantomPipPreview = it }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            NavigationSettingItem(
                                title = stringResource(R.string.settings_phantom_pip_crop),
                                description = stringResource(R.string.settings_phantom_pip_crop_description),
                                onClick = onPhantomPipCropClick
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_phantom_save_as_new),
                                description = stringResource(R.string.settings_phantom_save_as_new_description),
                                checked = phantomSaveAsNew,
                                onCheckedChange = { phantomSaveAsNew = it }
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            FrameWatermarkSetting(
                                title = stringResource(R.string.settings_phantom_frame_title),
                                description = stringResource(R.string.settings_phantom_frame_description),
                                availableFrames = availableFrames,
                                currentFrameId = phantomFrameId,
                                onFrameSelected = { preferencesRepository.updateAsync { this.phantomFrameId = it } }
                            )

                        }
                    }
                }

                SettingsPage.INTERFACE -> {
                    // 界面样式
                    SettingsSection(
                        title = stringResource(R.string.settings_section_interface),
                        showTitle = false
                    ) {
                        UiStyleSetting(
                            currentStyle = userPreferences.uiStyle,
                            useDynamicColor = userPreferences.useDynamicColor,
                            onStyleSelected = { style ->
                                preferencesRepository.updateAsync { this.uiStyle = style }
                            },
                            onDynamicColorChange = { enabled ->
                                preferencesRepository.updateAsync { this.useDynamicColor = enabled }
                            }
                        )

                        HorizontalDivider(
                            color = if (isM3Style) m3ColorScheme.outlineVariant.copy(alpha = 0.6f)
                            else Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        AppLanguageSetting()

                        if (!isM3Style) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            BackgroundSetting(
                                viewModel = viewModel,
                                modifier = Modifier.padding(bottom = 12.dp)
                            )

                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 12.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_classic_viewfinder_rounded_corners),
                                description = stringResource(R.string.settings_classic_viewfinder_rounded_corners_description),
                                checked = userPreferences.classicViewfinderRoundedCorners,
                                onCheckedChange = { enabled ->
                                    preferencesRepository.updateAsync {
                                        this.classicViewfinderRoundedCorners = enabled
                                    }
                                }
                            )
                        }

                        HorizontalDivider(
                            color = if (isM3Style) m3ColorScheme.outlineVariant.copy(alpha = 0.45f)
                            else Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        AccentColorSetting(
                            color = userPreferences.accentColor,
                            onColorSelected = { preferencesRepository.updateAsync { this.accentColor = it } }
                        )

                        HorizontalDivider(
                            color = if (isM3Style) m3ColorScheme.outlineVariant.copy(alpha = 0.45f)
                            else Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        AppIconSetting()

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        CaptureButtonAppearanceSetting(viewModel = viewModel)

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 12.dp)
                        )

                        QualityLevelSetting(
                            title = stringResource(R.string.settings_widget_theme),
                            description = stringResource(R.string.settings_widget_theme_description),
                            levels = listOf(
                                com.hinnka.mycamera.data.WidgetTheme.FOLLOW_SYSTEM to stringResource(R.string.settings_widget_theme_system),
                                com.hinnka.mycamera.data.WidgetTheme.LIGHT to stringResource(R.string.settings_widget_theme_light),
                                com.hinnka.mycamera.data.WidgetTheme.DARK to stringResource(R.string.settings_widget_theme_dark)
                            ),
                            currentLevel = widgetTheme,
                            onLevelSelected = { viewModel.setWidgetTheme(it) }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_auto_rotate),
                            description = stringResource(R.string.settings_auto_rotate_description),
                            checked = autoRotateEnabled,
                            onCheckedChange = { autoRotateEnabled = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_develop_animation),
                            description = stringResource(R.string.settings_develop_animation_description),
                            checked = enableDevelopAnimation,
                            onCheckedChange = { enableDevelopAnimation = it }
                        )
                        if (enableDevelopAnimation) {
                            QualityLevelSetting(
                                title = null,
                                description = null,
                                levels = listOf(
                                    com.hinnka.mycamera.data.DevelopAnimationStyle.FILM to
                                        stringResource(R.string.settings_develop_animation_style_film),
                                    com.hinnka.mycamera.data.DevelopAnimationStyle.INSTANT_PRINT to
                                        stringResource(R.string.settings_develop_animation_style_instant_print)
                                ),
                                currentLevel = developAnimationStyle,
                                onLevelSelected = { preferencesRepository.updateAsync { this.developAnimationStyle = it } },
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                            )
                        }
                    }
                }

                SettingsPage.CONTENT_MANAGEMENT -> {
                    // 内容管理
                    SettingsSection(
                        title = stringResource(R.string.settings_section_management),
                        showTitle = false
                    ) {
                        NavigationSettingItem(
                            title = stringResource(R.string.settings_filter_management),
                            description = stringResource(R.string.settings_filter_management_description),
                            onClick = onFilterManagementClick,
                            infoText = stringResource(R.string.settings_info_filter_management)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_frame_management),
                            description = stringResource(R.string.settings_frame_management_description),
                            onClick = onFrameManagementClick,
                            infoText = stringResource(R.string.settings_info_frame_management)
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_preset_management),
                            description = stringResource(R.string.settings_preset_management_description),
                            onClick = onPresetManagementClick,
                            infoText = stringResource(R.string.settings_info_preset_management)
                        )
                    }
                }

                SettingsPage.SYSTEM_CONTROL -> {
                    // 系统与控制
                    SettingsSection(
                        title = stringResource(R.string.settings_section_system_control),
                        showTitle = false
                    ) {
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_retain_capture_settings),
                            description = stringResource(R.string.settings_retain_capture_settings_description),
                            checked = retainCaptureSettings,
                            onCheckedChange = viewModel::setRetainCaptureSettings
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_shutter_sound),
                            description = stringResource(R.string.settings_shutter_sound_description),
                            checked = shutterSoundEnabled,
                            onCheckedChange = { shutterSoundEnabled = it }
                        )

                        CaptureSoundSetting(viewModel)

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_vibration),
                            description = stringResource(R.string.settings_vibration_description),
                            checked = vibrationEnabled,
                            onCheckedChange = { vibrationEnabled = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SwitchSettingItem(
                            title = stringResource(R.string.settings_keep_screen_on),
                            description = stringResource(R.string.settings_keep_screen_on_description),
                            checked = keepScreenOn,
                            onCheckedChange = { keepScreenOn = it }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        SliderSettingItem(
                            title = stringResource(R.string.settings_window_screen_brightness),
                            description = stringResource(R.string.settings_window_screen_brightness_description),
                            value = windowScreenBrightnessUi,
                            valueRange = 0f..1f,
                            onValueChange = {
                                windowScreenBrightnessUi = it.coerceIn(0f, 1f)
                            },
                            onValueChangeFinished = {
                                if (windowScreenBrightnessEnabled) {
                                    preferencesRepository.updateAsync { this.windowScreenBrightness = windowScreenBrightnessUi }
                                }
                            },
                            valueTextFormatter = { String.format("%.2f", it) },
                            resetValue = 1f,
                            toggleValue = windowScreenBrightnessEnabled,
                            onToggleChange = { enabled ->
                                windowScreenBrightnessEnabled = enabled
                                preferencesRepository.updateAsync { this.windowScreenBrightness = if (enabled) windowScreenBrightnessUi else null }
                            }
                        )

                        if (isHdrSettingsSupported) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            SwitchSettingItem(
                                title = stringResource(R.string.settings_screen_hdr),
                                description = stringResource(R.string.settings_screen_hdr_description),
                                checked = useHdrScreenMode,
                                onCheckedChange = { useHdrScreenMode = it }
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        VolumeKeyActionSetting(
                            action = volumeKeyAction,
                            onActionSelected = { volumeKeyAction = it }
                        )
                    }
                }

                SettingsPage.DATA_MAINTENANCE -> {
                    // 数据维护
                    SettingsSection(
                        title = stringResource(R.string.settings_section_data_maintenance),
                        showTitle = false
                    ) {
                        NavigationSettingItem(
                            title = stringResource(R.string.settings_backup_settings),
                            description = if (backupOperation == BackupOperation.BACKUP) {
                                stringResource(R.string.backup_in_progress)
                            } else {
                                stringResource(R.string.settings_backup_settings_description)
                            },
                            enabled = backupOperation == null && pendingBackupCategories == null,
                            showProgress = backupOperation == BackupOperation.BACKUP,
                            infoText = stringResource(R.string.settings_info_backup_restore),
                            onClick = {
                                coroutineScope.launch {
                                    val categories = BackupManager.availableCategories(context).map { it.name }
                                    availableBackupCategories = categories
                                    selectedBackupCategories = categories
                                    showBackupSelectionDialog = true
                                }
                            }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_restore_settings),
                            description = if (backupOperation == BackupOperation.RESTORE) {
                                stringResource(R.string.restore_in_progress)
                            } else {
                                stringResource(R.string.settings_restore_settings_description)
                            },
                            enabled = backupOperation == null && pendingBackupCategories == null,
                            showProgress = backupOperation == BackupOperation.RESTORE,
                            onClick = { restoreLauncher.launch("*/*") }
                        )
                    }
                }

                SettingsPage.HELP_ABOUT -> {
                    // 帮助与关于
                    val isGoogleFlavor = BuildConfig.FLAVOR == "google"

                    SettingsSection(
                        title = stringResource(R.string.settings_section_help_about),
                        showTitle = false
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showLogViewerDialog = true }
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_log_viewer),
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Normal
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = stringResource(R.string.settings_log_viewer_description),
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                            }

                            Spacer(modifier = Modifier.width(16.dp))

                            Icon(
                                imageVector = AppIcons.Article,
                                contentDescription = stringResource(R.string.logs),
                                tint = Color.White.copy(alpha = 0.6f)
                            )
                        }

                        if (!isGoogleFlavor) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            NavigationSettingItem(
                                title = stringResource(R.string.settings_check_update),
                                description = if (isCheckingUpdate) {
                                    stringResource(R.string.settings_check_update_running)
                                } else {
                                    stringResource(
                                        R.string.settings_check_update_description,
                                        BuildConfig.VERSION_NAME
                                    )
                                },
                                onClick = {
                                    if (!isCheckingUpdate) {
                                        coroutineScope.launch {
                                            isCheckingUpdate = true
                                            try {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    R.string.update_checking,
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                                val release = AppUpdateManager.checkForUpdate()
                                                if (release == null) {
                                                    android.widget.Toast.makeText(
                                                        context,
                                                        R.string.update_no_update,
                                                        android.widget.Toast.LENGTH_SHORT
                                                    ).show()
                                                    return@launch
                                                }

                                                android.widget.Toast.makeText(
                                                    context,
                                                    R.string.update_downloading,
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                                downloadedUpdateApk = AppUpdateManager.downloadApk(context, release)
                                                showInstallUpdateDialog = true
                                            } catch (error: Exception) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    R.string.update_failed,
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            } finally {
                                                isCheckingUpdate = false
                                            }
                                        }
                                    }
                                }
                            )
                        }

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_community_group),
                            description = stringResource(
                                R.string.settings_community_group_telegram_description
                            ),
                            onClick = { openExternalUrl(context, TELEGRAM_GROUP_URL) }
                        )

                        HorizontalDivider(
                            color = Color.White.copy(alpha = 0.1f),
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        NavigationSettingItem(
                            title = stringResource(R.string.settings_community_group),
                            description = stringResource(
                                R.string.settings_community_group_qq_description
                            ),
                            onClick = { openExternalUrl(context, QQ_GROUP_URL) }
                        )

                        if (!isGoogleFlavor) {
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.1f),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )

                            NavigationSettingItem(
                                title = stringResource(R.string.settings_donation),
                                description = stringResource(R.string.settings_donation_description),
                                onClick = {
                                    val qrCodeUrl = "https://qr.alipay.com/fkx103287mz2sqvs1esdh30"
                                    val alipayUrl =
                                        "alipays://platformapi/startapp?saId=10000007&clientVersion=3.7.0.0718&qrcode=${
                                            java.net.URLEncoder.encode(
                                                qrCodeUrl,
                                                "UTF-8"
                                            )
                                        }"
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(alipayUrl))
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    try {
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(qrCodeUrl))
                                        webIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        try {
                                            context.startActivity(webIntent)
                                        } catch (e2: Exception) {
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }

                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }

    if (showBackupSelectionDialog) {
        BackupSelectionDialog(
            availableCategories = availableBackupCategories.map(BackupCategory::valueOf).toSet(),
            selectedCategories = selectedBackupCategories.map(BackupCategory::valueOf).toSet(),
            onSelectionChange = { selectedBackupCategories = it.map { category -> category.name } },
            onDismiss = { showBackupSelectionDialog = false },
            onConfirm = {
                pendingBackupCategories = selectedBackupCategories.toList()
                showBackupSelectionDialog = false
                backupLauncher.launch("photon_camera_backup_${System.currentTimeMillis()}.zip")
            },
        )
    }

    // 显示日志查看器弹窗
    if (showLogViewerDialog) {
        LogViewerDialog(
            onDismiss = { showLogViewerDialog = false }
        )
    }

    if (showAddIszLensDialog) {
        AddIszLensDialog(
            availableCameras = state.availableCameras,
            iszLensConfigs = iszLensConfigs,
            iszLensIdAliases = userPreferences.iszLensIdAliases,
            vendorCaptureSettingsByLens = vendorCaptureSettingsByLens,
            onAddLens = { baseCameraId, iszZoomRatio, isMacro, rawBlackBorderCrop, rawDngMetadataCorrections, settings ->
                viewModel.addIszLensConfig(
                    baseCameraId,
                    iszZoomRatio,
                    isMacro,
                    rawBlackBorderCrop,
                    rawDngMetadataCorrections,
                    settings
                )
                showAddIszLensDialog = false
            },
            onRemoveLens = { viewModel.removeIszLensConfig(it) },
            onDismiss = { showAddIszLensDialog = false }
        )
    }

    if (showExternalLensStabilizationDialog) {
        ExternalLensStabilizationDialog(
            availableCameras = state.availableCameras,
            currentConfig = userPreferences.externalLensStabilizationConfig,
            onApply = { config ->
                viewModel.setExternalLensStabilizationConfig(config)
                showExternalLensStabilizationDialog = false
            },
            onDismiss = { showExternalLensStabilizationDialog = false },
        )
    }

    if (showCustomVendorKeysDialog) {
        CustomVendorKeysDialog(
            availableCameras = state.availableCameras,
            settings = customVendorKeySettings,
            onSave = viewModel::upsertCustomVendorKey,
            onDelete = viewModel::removeCustomVendorKey,
            onDismiss = { showCustomVendorKeysDialog = false }
        )
    }

    if (showCustomSessionModesDialog) {
        CustomSessionModesDialog(
            availableCameras = state.availableCameras,
            settings = customSessionModeSettings,
            showOppoSuperStabilizationNote = DeviceUtil.isOppo && userPreferences.effectiveOppoSuperStabilizationEnabled,
            onSave = viewModel::upsertCustomSessionMode,
            onDelete = viewModel::removeCustomSessionMode,
            onDismiss = { showCustomSessionModesDialog = false }
        )
    }

    LaunchedEffect(rawBaselineLutId) {
        if (rawBaselineLutId == null) {
            showRawBaselineRecipeEditor = false
        }
    }
    if (showRawBaselineRecipeEditor) {
        rawBaselineLutId?.let { lutId ->
            LutEditBottomSheet(
                lutId = lutId,
                editorTarget = LutEditorTarget.BASELINE_RAW,
                onDismiss = { showRawBaselineRecipeEditor = false }
            )
        }
    }
}

@Composable
private fun SettingsCategoryOverview(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AspectRatioDialog(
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
private fun CustomSessionModesDialog(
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
private fun CustomVendorKeysDialog(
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
private data class ExternalLensStabilizationOption(
    val cameraId: String,
    val lensFacing: Int,
    val focalLength35mmEquivalent: Float,
)

private fun externalLensStabilizationOptions(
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
private fun externalLensStabilizationLabel(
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
private fun ExternalLensStabilizationDialog(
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
private fun externalLensMagnificationLabel(magnification: Float): String =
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
private fun AddIszLensDialog(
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

@Composable
private fun VendorCaptureSettingsPanel(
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
private fun VendorCaptureKey.displayName(): String {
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

private fun android.content.Context.findActivity(): android.app.Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is android.app.Activity) return context
        context = context.baseContext
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RawDngMetadataCorrectionSetting(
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
private fun CameraOrientationSetting(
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
private fun CaptureButtonAppearanceSetting(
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
