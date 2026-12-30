package com.hinnka.mycamera.ui.gallery

import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.lut.ColorMatchReferenceStore
import com.hinnka.mycamera.lut.LivePreviewGeometry
import com.hinnka.mycamera.lut.PhotoColorMatch
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import com.hinnka.mycamera.ml.ColorFmModelManager
import com.hinnka.mycamera.ui.prefs.preferenceValue
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.zIndex
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.request.ImageRequest
import com.hinnka.mycamera.ui.theme.PremiumGold
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.R
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.gallery.PostEditGeometry
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.model.RecipeParam
import com.hinnka.mycamera.model.toEffectParams
import com.hinnka.mycamera.ml.DepthModel
import com.hinnka.mycamera.ml.DepthModelDownloadState
import com.hinnka.mycamera.ml.DepthModelManager
import com.hinnka.mycamera.ml.HfModelSource
import com.hinnka.mycamera.ml.AiDenoiseModelManager
import com.hinnka.mycamera.ml.HfModelState
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.DngEmbeddedProfile
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.data.LumaDenoiseScope
import com.hinnka.mycamera.data.RawLumaDenoiseCurve
import com.hinnka.mycamera.data.RawTuningConfiguration
import com.hinnka.mycamera.data.RawTuningImagingCodec
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.processor.BokehStyle
import com.hinnka.mycamera.ui.camera.LutEditBottomSheet
import com.hinnka.mycamera.ui.camera.LutEditorTarget
import com.hinnka.mycamera.ui.components.*
import com.hinnka.mycamera.ui.components.RawEditPanel
import com.hinnka.mycamera.ui.components.RawBaselineColorCorrectionBottomSheet
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.tabularNumerals
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.viewmodel.CameraViewModel
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import me.saket.telephoto.zoomable.ZoomSpec

import androidx.compose.ui.viewinterop.AndroidView
import android.view.LayoutInflater
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoFrameProcessor
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import com.hinnka.mycamera.lut.VideoLutEffect
import com.hinnka.mycamera.lut.LutConfig
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.components.RawEditPanelContentMode
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomableContentTransformation
import me.saket.telephoto.zoomable.ZoomableState
import com.hinnka.mycamera.ui.icons.AppIcons
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign
import androidx.compose.ui.input.pointer.util.VelocityTracker

private const val EDIT_TAB_LOOK = 0
private const val EDIT_TAB_PRESETS = 1
private const val EDIT_TAB_ADJUSTMENTS = 2
private const val EDIT_TAB_DETAIL = 3
private const val EDIT_TAB_RAW = 4
private const val EDIT_TAB_CROP = 5
private const val DEFAULT_COMPUTATIONAL_APERTURE = 1.4f
private const val EDIT_PREVIEW_MIN_ZOOM = 0.25f
private const val EDIT_PREVIEW_DOUBLE_TAP_ZOOM = 3f
private const val EDIT_CONTENT_LONG_EDGE = 4096f
private val EditPanelMaxHeight = 544.dp
private val EditPanelCornerRadius = 24.dp
private val EditPanelShape = RoundedCornerShape(topStart = EditPanelCornerRadius, topEnd = EditPanelCornerRadius)
private val EditPanelGlassStyle = LiquidGlassStyle(
    blurRadius = 24.dp,
    refractionAmount = 0.dp,
    saturation = 1f,
    tint = AppPanelMaterial.Tint.copy(alpha = 0.15f),
    highlightAlpha = 0f,
    fallbackColor = AppPanelMaterial.Tint.copy(alpha = 0.55f),
)

private data class EmbeddedDngProfileUiState(
    val options: List<RawEmbeddedDngProfileOption> = emptyList(),
    val defaultProfileId: String? = null,
)

private data class PendingDepthModelDownload(
    val photoId: String,
    val sourcePhotoId: String,
    val model: DepthModel,
    val apertureToEnable: Float?,
)

private data class PreviewViewportBounds(
    val contentBounds: androidx.compose.ui.geometry.Rect,
    val viewportSize: androidx.compose.ui.geometry.Size,
)

private data class LiveGpuRenderState(
    val lutId: String?,
    val recipe: ColorRecipeParams,
    val baselineLutId: String?,
    val baselineRecipe: ColorRecipeParams?,
    val rotationDegrees: Int,
    val straightenDegrees: Float,
    val mirrorHorizontal: Boolean,
    val cropRect: android.graphics.RectF?,
    val viewportBounds: PreviewViewportBounds?,
)

private data class PreviewRenderSignature(
    val photoId: String,
    val refreshKey: Long,
    val editLutId: String?,
    val recipeParams: ColorRecipeParams,
    val editFrameId: String?,
    val editFrameCustomProperties: Map<String, String>,
    val editSharpening: Float,
    val editNoiseReduction: Float,
    val editChromaNoiseReduction: Float,
    val editRawExposureCompensation: Float,
    val editRawHighlightsAdjustment: Float,
    val editRawShadowsAdjustment: Float,
    val editRawBlackPointCorrection: Float,
    val editRawWhitePointCorrection: Float,
    val editRawLensShadingCorrectionEnabled: Boolean,
    val editRawDROMode: String,
    val editRawBlackLevelMode: String,
    val editRawCustomBlackLevel: Float,
    val editRawWhiteLevelMode: String,
    val editRawCustomWhiteLevel: Float,
    val editRawCfaCorrectionMode: String,
    val editRawDcpId: String?,
    val editRawCalibrationDcpId: String?,
    val editRawEmbeddedDngProfileId: String?,
    val editRawHncsProfileId: String?,
    val editRawHncsRenderIntent: String,
    val editRawHncsFilmCurveMode: String,
    val editRawRenderingEngine: String,
    val editRawBaselineLutId: String?,
    val editRawBaselineRecipeParams: ColorRecipeParams?,
    val editComputationalAperture: Float?,
    val editBokehStyle: BokehStyle,
    val editDepthModel: DepthModel?,
    val editFocusX: Float?,
    val editFocusY: Float?,
    val editRotationDegrees: Int,
    val editStraightenDegrees: Float,
    val editMirrorHorizontal: Boolean,
    val showOrigin: Boolean,
    val isCropTab: Boolean,
)

/**
 * 照片编辑界面
 */
@SuppressLint("LocalContextGetResourceValueCall")
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    FlowPreview::class
)
@Composable
fun GalleryEditScreen(
    viewModel: GalleryViewModel,
    cameraViewModel: CameraViewModel,
    onBack: () -> Unit,
    onOpenFrameEditor: (String) -> Unit,
    onFilterManagementClick: (String?) -> Unit,
    onCreatePresetClick: () -> Unit,
    onEditPresetClick: (String) -> Unit,
    onPresetManagementClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isPurchased by viewModel.isPurchased.collectAsState()
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val editDepthModel by viewModel.editDepthModel.collectAsState()
    val depthModelState by remember(context.applicationContext, editDepthModel) {
        DepthModelManager.observe(context, editDepthModel)
    }.collectAsState()
    val isDepthModelInstalled = depthModelState is DepthModelDownloadState.Ready
    val isSelectedImportedModelUnavailable = editDepthModel is DepthModel.Imported && !isDepthModelInstalled
    val canSetPreviewFocus by rememberUpdatedState(!isSelectedImportedModelUnavailable && editDepthModel != DepthModel.PORTRAIT_MATTE)
    val importedDepthModels by remember(context.applicationContext) {
        DepthModelManager.observeImported(context)
    }.collectAsState()
    val colorFmModelState by remember(context.applicationContext) {
        ColorFmModelManager.observe(context)
    }.collectAsState()
    val isAiColorMatching by viewModel.isAiColorMatching.collectAsState()
    var pendingColorMatchReference by remember { mutableStateOf<ColorMatchReferenceStore.Source?>(null) }
    var colorMatchReferenceToDelete by remember { mutableStateOf<ColorMatchReferenceStore.Reference?>(null) }
    val colorMatchReferences by ColorMatchReferenceStore.references.collectAsState()
    LaunchedEffect(Unit) { ColorMatchReferenceStore.load(context.applicationContext) }
    val colorMatchReferenceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && viewModel.requireEditPurchase()) {
            pendingColorMatchReference = ColorMatchReferenceStore.Source.NewImage(uri)
        }
    }

    val userPreferencesRepository = remember {
        com.hinnka.mycamera.data.ContentRepository.getInstance(context).userPreferencesRepository
    }
    val userPreferences by userPreferencesRepository.userPreferences.collectAsState(
        initial = com.hinnka.mycamera.data.UserPreferences()
    )
    val currentPhotos by viewModel.currentPhotos.collectAsState()
    val currentPhoto = currentPhotos.getOrNull(viewModel.currentPhotoIndex)
    val editSourcePhoto = currentPhoto?.relatedPhoto ?: currentPhoto
    val hasPortraitMatteSource = editDepthModel == DepthModel.PORTRAIT_MATTE ||
        editSourcePhoto?.metadata?.bokehDepthModel == DepthModel.PORTRAIT_MATTE
    val availableDepthModels = remember(hasPortraitMatteSource, importedDepthModels) {
        buildList {
            if (hasPortraitMatteSource) add(DepthModel.PORTRAIT_MATTE)
            addAll(DepthModel.builtIns.filter(DepthModelManager::isDownloadAvailable))
            addAll(importedDepthModels)
        }
    }
    var pendingDepthModel by remember(currentPhoto?.id, editSourcePhoto?.id) {
        mutableStateOf<PendingDepthModelDownload?>(null)
    }
    var depthModelToDelete by remember { mutableStateOf<DepthModel.Imported?>(null) }
    var deletingDepthModel by remember { mutableStateOf(false) }
    var depthImportPhotoId by rememberSaveable { mutableStateOf<String?>(null) }
    var depthImportSourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var depthModelImportUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val depthModelImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        depthModelImportUri = uri.takeIf {
            currentPhoto?.id == depthImportPhotoId &&
                editSourcePhoto?.id == depthImportSourceId &&
                isPurchased
        }
    }
    fun applyDepthModel(model: DepthModel, apertureToEnable: Float?) {
        viewModel.setDepthModel(model) {
            Toast.makeText(context, R.string.refresh_failed, Toast.LENGTH_SHORT).show()
        }
        apertureToEnable?.let(viewModel::setComputationalAperture)
    }
    fun requestDepthModel(model: DepthModel, apertureToEnable: Float? = null) {
        val photo = currentPhoto ?: return
        val source = editSourcePhoto ?: return
        if (!viewModel.requireEditPurchase()) return
        if (DepthModelManager.isInstalled(context, model)) {
            pendingDepthModel = null
            applyDepthModel(model, apertureToEnable)
        } else if (DepthModelManager.isDownloadAvailable(model)) {
            pendingDepthModel = PendingDepthModelDownload(photo.id, source.id, model, apertureToEnable)
        } else {
            Toast.makeText(context, R.string.depth_model_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
    val editLook by viewModel.editLook.collectAsState()
    val editLutId = editLook.lutId
    val effectiveRecipe = editLook.recipe
    val activeColorMatchReferenceId by produceState<String?>(null, editLutId) {
        value = viewModel.aiColorMatchReferenceId(editLutId)
    }
    val availableLuts = viewModel.selectableEditLuts
    val allPresets by cameraViewModel.allPresets.collectAsState()
    val preferredEditPresetId by viewModel.preferredEditPresetId.collectAsState()
    val videoSourceProfile = viewModel.editVideoSourceProfile
    val lutSwipeState = rememberLutSwipeState()
    val density = LocalDensity.current
    val showPaymentDialog = viewModel.showPaymentDialog
    val categoryOrder by preferenceValue { it.categoryOrder }
    val hasCopiedEditSettings by viewModel.hasCopiedEditSettings.collectAsState()

    var isSaving by remember { mutableStateOf(false) }
    var isLoadingPreview by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    val defaultPresetName = stringResource(R.string.preset_new_preset_default)
    var showImageHistogram by remember { mutableStateOf(false) }
    val frameScrollState = rememberLazyListState()
    var showCreativeLutEditSheet by remember(editSourcePhoto?.id) { mutableStateOf(false) }
    var creativeLutEditId by remember(editSourcePhoto?.id) { mutableStateOf<String?>(null) }
    var creativeLutInitialParams by remember(editSourcePhoto?.id) { mutableStateOf<ColorRecipeParams?>(null) }
    var lastEditedCreativeLutParams by remember(editSourcePhoto?.id) { mutableStateOf<ColorRecipeParams?>(null) }
    var showBaselineLutEditSheet by remember { mutableStateOf(false) }
    var baselineLutEditId by remember { mutableStateOf<String?>(null) }
    var showRawBaselineLutSelectorSheet by remember { mutableStateOf(false) }
    val syncAdjustmentsToLut = viewModel.editSyncAdjustmentsToLut

    BackHandler {
        pendingDepthModel = null
        viewModel.exitEditMode()
        onBack()
    }

    // 预览 Bitmap 状态
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var cropPreviewBitmap by remember(editSourcePhoto?.id) { mutableStateOf<Bitmap?>(null) }
    var thumbnailBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var presetThumbnailBitmap by remember(editSourcePhoto?.id) { mutableStateOf<Bitmap?>(null) }
    var imageHistogram by remember { mutableStateOf<ImageHistogram?>(null) }
    var isRecipeScrubbing by remember { mutableStateOf(false) }
    var isLutIntensityScrubbing by remember { mutableStateOf(false) }
    var isCreativeLutSheetScrubbing by remember { mutableStateOf(false) }
    val isLiveAdjusting by remember {
        derivedStateOf {
            isRecipeScrubbing || isLutIntensityScrubbing || isCreativeLutSheetScrubbing
        }
    }

    // 编辑页 GPU 实时直出预览状态（仅在实时编辑调整会话期间按需挂载与渲染）
    var liveSurfaceTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    var liveSurfaceSize by remember { mutableStateOf(IntSize.Zero) }
    var liveSourceKey by remember(editSourcePhoto?.id) { mutableStateOf<String?>(null) }
    var liveFrameOverlayKey by remember(editSourcePhoto?.id) { mutableStateOf<String?>(null) }
    var lastFrameOverlayStructuralKey by remember(editSourcePhoto?.id) { mutableStateOf<Any?>(null) }
    var hasRenderedLiveFrame by remember(editSourcePhoto?.id) { mutableStateOf(false) }
    var keepLiveGpuUntilSettled by remember(editSourcePhoto?.id) { mutableStateOf(false) }
    var previewContentBounds by remember(editSourcePhoto?.id) {
        mutableStateOf<PreviewViewportBounds?>(null)
    }
    var settledFullSignature by remember(editSourcePhoto?.id) {
        mutableStateOf<PreviewRenderSignature?>(null)
    }

    // 边框编辑状态
    val editFrameId by viewModel.editFrameId.collectAsState()
    val availableFrames = viewModel.availableFrames
    var editFrameCustomProperties by remember { mutableStateOf(emptyMap<String, String>()) }

    val editSharpening by viewModel.editSharpening.collectAsState()
    val editNoiseReduction by viewModel.editNoiseReduction.collectAsState()
    val editChromaNoiseReduction by viewModel.editChromaNoiseReduction.collectAsState()
    val editRawImagingTuningJson by viewModel.editRawImagingTuningJson.collectAsState()
    val editRawExposureCompensation by viewModel.editRawExposureCompensation.collectAsState()
    val editRawAutoExposure by viewModel.editRawAutoExposure.collectAsState()
    val editRawMeteringMode by viewModel.editRawMeteringMode.collectAsState()
    val editRawHighlightsAdjustment by viewModel.editRawHighlightsAdjustment.collectAsState()
    val editRawShadowsAdjustment by viewModel.editRawShadowsAdjustment.collectAsState()
    val editRawBlackPointCorrection by viewModel.editRawBlackPointCorrection.collectAsState()
    val editRawWhitePointCorrection by viewModel.editRawWhitePointCorrection.collectAsState()
    val editRawLensShadingCorrectionEnabled by viewModel.editRawLensShadingCorrectionEnabled.collectAsState()
    val editRawDROMode by viewModel.editRawDROMode.collectAsState()
    val editRawBlackLevelMode by viewModel.editRawBlackLevelMode.collectAsState()
    val editRawCustomBlackLevel by viewModel.editRawCustomBlackLevel.collectAsState()
    val editRawWhiteLevelMode by viewModel.editRawWhiteLevelMode.collectAsState()
    val editRawCustomWhiteLevel by viewModel.editRawCustomWhiteLevel.collectAsState()
    val editRawCfaCorrectionMode by viewModel.editRawCfaCorrectionMode.collectAsState()
    val editRawDcpId by viewModel.editRawDcpId.collectAsState()
    val editRawCalibrationDcpId by viewModel.editRawCalibrationDcpId.collectAsState()
    val editRawEmbeddedDngProfileId by
        viewModel.editRawEmbeddedDngProfileId.collectAsState()
    val editRawHncsProfileId by viewModel.editRawHncsProfileId.collectAsState()
    val editRawHncsRenderIntent by viewModel.editRawHncsRenderIntent.collectAsState()
    val editRawHncsFilmCurveMode by viewModel.editRawHncsFilmCurveMode.collectAsState()
    val editRawBaselineLutId by viewModel.editRawBaselineLutId.collectAsState()
    val editRawBaselineRecipeParams by viewModel.editRawBaselineRecipeParams.collectAsState()
    val editRawColorEngine by viewModel.editRawRenderingEngine.collectAsState()
    val editRawToneMappingParameters by viewModel.editRawToneMappingParameters.collectAsState()
    val editRawSpectralFilmStock by viewModel.editRawSpectralFilmStock.collectAsState()
    val editRawSpectralFilmPrint by viewModel.editRawSpectralFilmPrint.collectAsState()
    val editRawFotufilmDocument by viewModel.editRawFotufilmDocument.collectAsState()
    val editRawSpectralFilmTuning by viewModel.editRawSpectralFilmTuning.collectAsState()
    val availableDcps = viewModel.availableDcps
    
    val editComputationalAperture by viewModel.editComputationalAperture.collectAsState()
    val editBokehStyle by viewModel.editBokehStyle.collectAsState()
    val isBokehProcessing by viewModel.isBokehProcessing.collectAsState()
    val isPhotonDenoising by viewModel.isPhotonDenoising.collectAsState()
    val editFocusX by viewModel.editFocusPointX.collectAsState()
    val editFocusY by viewModel.editFocusPointY.collectAsState()

    val editCropRect by viewModel.editCropRect.collectAsState()
    val editCropAspectOption by viewModel.editCropAspectOption.collectAsState()
    val editRotationDegrees by viewModel.editRotationDegrees.collectAsState()
    val editStraightenDegrees by viewModel.editStraightenDegrees.collectAsState()
    val editMirrorHorizontal by viewModel.editMirrorHorizontal.collectAsState()

    val editAiDenoiseEnabled by viewModel.editAiDenoiseEnabled.collectAsState()

    val isRaw = editSourcePhoto?.let { viewModel.isRaw(it.id) } ?: false
    val refreshKey = editSourcePhoto?.id?.let { viewModel.photoRefreshKeys[it] } ?: 0L
    val dngProfileStamp = remember(editSourcePhoto?.id, refreshKey, isRaw) {
        editSourcePhoto
            ?.takeIf { isRaw }
            ?.let { GalleryManager.getDngFile(context, it.id) }
            ?.takeIf { it.exists() }
            ?.let { it.lastModified() xor it.length() }
            ?: 0L
    }
    val embeddedProfileFallbackName = stringResource(
        R.string.settings_raw_profile_tone_map_embedded
    )
    var embeddedDngProfileUiState by remember(editSourcePhoto?.id, dngProfileStamp) {
        mutableStateOf(EmbeddedDngProfileUiState())
    }

    LaunchedEffect(
        editSourcePhoto?.id,
        dngProfileStamp,
        isRaw,
        editSourcePhoto?.metadata?.isImported,
        embeddedProfileFallbackName,
    ) {
        val photo = editSourcePhoto
        embeddedDngProfileUiState = if (photo != null && isRaw) {
            withContext(Dispatchers.IO) {
                val dngFile = GalleryManager.getDngFile(context, photo.id)
                val profiles = DngEmbeddedProfile.readAllFrom(dngFile)
                val isImported = (photo.metadata ?: GalleryManager.loadMetadata(context, photo.id))
                    ?.isImported == true
                val visibleProfiles = if (isImported) profiles else profiles.filterNot { it.isPhotonHdr }
                PLog.d(
                    "GalleryEditScreen",
                    "DNG embedded profiles: " + profiles.joinToString { profile ->
                        "${profile.id}:${profile.profileName}" +
                            "(pgtm=${profile.hasProfileGainTableMap},photon=${profile.isPhotonHdr})"
                    }
                )
                EmbeddedDngProfileUiState(
                    options = visibleProfiles.map { profile ->
                        RawEmbeddedDngProfileOption(
                            id = profile.id,
                            name = profile.profileName
                                .trim()
                                .takeUnless {
                                    it.isEmpty() || it.equals("Embedded", ignoreCase = true)
                                }
                                ?: embeddedProfileFallbackName,
                            hasProfileGainTableMap = profile.hasProfileGainTableMap,
                        )
                    },
                    defaultProfileId = visibleProfiles
                        .firstOrNull { it.id == DngEmbeddedProfile.PRIMARY_PROFILE_ID }
                        ?.id,
                )
            }
        } else {
            EmbeddedDngProfileUiState()
        }
    }
    val activeEmbeddedDngProfileId = editRawEmbeddedDngProfileId
        ?.takeIf { selectedId ->
            embeddedDngProfileUiState.options.any { it.id == selectedId }
        }
        ?: embeddedDngProfileUiState.defaultProfileId

    var showOrigin by remember { mutableStateOf(false) }

    // 编辑标签页状态
    val editLookMode by viewModel.editLookMode.collectAsState()
    var editTab by remember {
        mutableIntStateOf(
            if (editLookMode == LutSelectorMode.Presets &&
                !(currentPhoto?.isVideo == true && videoSourceProfile?.isEnabled == true)
            ) {
                EDIT_TAB_PRESETS
            } else {
                EDIT_TAB_LOOK
            }
        )
    }
    var userChangedEditTab by remember { mutableStateOf(false) }
    var lastLookSubMode by remember {
        mutableStateOf(
            if (editLookMode == LutSelectorMode.Frame) LutSelectorMode.Frame else LutSelectorMode.Style
        )
    }
    var presetActionSheetTarget by remember { mutableStateOf<CameraPreset?>(null) }
    var showSavePresetSheet by remember { mutableStateOf(false) }
    var areEditControlsHidden by remember { mutableStateOf(false) }
    val previewZoom = remember { mutableFloatStateOf(1f) }
    val isZoomed by remember { derivedStateOf { previewZoom.floatValue > 1.01f } }
    val editTabsScrollState = rememberScrollState()
    val editPanelScrollState = rememberScrollState()
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    var editPanelHeightPx by remember { mutableIntStateOf(0) }
    var activeBottomSheetHeightPx by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val isCreativeLutEditSheetVisible = showCreativeLutEditSheet && creativeLutEditId != null
    val isBaselineLutEditSheetVisible = showBaselineLutEditSheet && baselineLutEditId != null
    val isOverlayBottomSheetVisible = isCreativeLutEditSheetVisible ||
        isBaselineLutEditSheetVisible ||
        showRawBaselineLutSelectorSheet
    val shouldShowEditPanel = !isOverlayBottomSheetVisible

    LaunchedEffect(isOverlayBottomSheetVisible) {
        if (!isOverlayBottomSheetVisible) {
            activeBottomSheetHeightPx = 0
        }
    }

    fun toggleEditControls() {
        areEditControlsHidden = !areEditControlsHidden
    }

    var previewRenderRequestId by remember { mutableLongStateOf(0L) }
    val shouldCalculateImageHistogram =
        (currentPhoto?.isVideo != true && showImageHistogram) ||
            editTab == EDIT_TAB_ADJUSTMENTS ||
            isCreativeLutEditSheetVisible ||
            isBaselineLutEditSheetVisible

    fun currentPreviewSignature(): PreviewRenderSignature? {
        val photo = editSourcePhoto ?: return null
        val rawDevelopIsBaked = isRaw
        val look = editLook
        return PreviewRenderSignature(
            photoId = photo.id,
            refreshKey = refreshKey,
            editLutId = look.lutId,
            recipeParams = look.recipe,
            editFrameId = editFrameId,
            editFrameCustomProperties = editFrameCustomProperties.toMap(),
            editSharpening = if (rawDevelopIsBaked) 0f else editSharpening,
            // 降噪烘焙在底图里（RAW 开发 / JPG 降噪基底），松手后通过 refreshKey 刷新。
            editNoiseReduction = 0f,
            editChromaNoiseReduction = 0f,
            editRawExposureCompensation = if (rawDevelopIsBaked) 0f else editRawExposureCompensation,
            editRawHighlightsAdjustment = if (rawDevelopIsBaked) 0f else editRawHighlightsAdjustment,
            editRawShadowsAdjustment = if (rawDevelopIsBaked) 0f else editRawShadowsAdjustment,
            editRawBlackPointCorrection = if (rawDevelopIsBaked) 0f else editRawBlackPointCorrection,
            editRawWhitePointCorrection = if (rawDevelopIsBaked) 0f else editRawWhitePointCorrection,
            editRawLensShadingCorrectionEnabled = if (rawDevelopIsBaked) false else editRawLensShadingCorrectionEnabled,
            editRawDROMode = if (rawDevelopIsBaked) "" else editRawDROMode,
            editRawBlackLevelMode = if (rawDevelopIsBaked) "" else editRawBlackLevelMode,
            editRawCustomBlackLevel = if (rawDevelopIsBaked) 0f else editRawCustomBlackLevel,
            editRawWhiteLevelMode = if (rawDevelopIsBaked) "" else editRawWhiteLevelMode,
            editRawCustomWhiteLevel = if (rawDevelopIsBaked) 0f else editRawCustomWhiteLevel,
            editRawCfaCorrectionMode = if (rawDevelopIsBaked) "" else editRawCfaCorrectionMode,
            editRawDcpId = if (rawDevelopIsBaked) null else editRawDcpId,
            editRawCalibrationDcpId = if (rawDevelopIsBaked) null else editRawCalibrationDcpId,
            editRawEmbeddedDngProfileId =
                if (rawDevelopIsBaked) null else editRawEmbeddedDngProfileId,
            editRawHncsProfileId =
                if (rawDevelopIsBaked) null else editRawHncsProfileId,
            editRawHncsRenderIntent =
                if (rawDevelopIsBaked) "" else editRawHncsRenderIntent.assetValue,
            editRawHncsFilmCurveMode =
                if (rawDevelopIsBaked) "" else editRawHncsFilmCurveMode.persistedValue,
            editRawRenderingEngine = if (rawDevelopIsBaked) "" else editRawColorEngine.name,
            // RAW develop controls above are baked into original.jpg, while baseline color
            // correction is still applied by PhotoProcessor to that bitmap preview.
            editRawBaselineLutId = editRawBaselineLutId,
            editRawBaselineRecipeParams = editRawBaselineRecipeParams,
            editComputationalAperture = editComputationalAperture,
            editBokehStyle = editBokehStyle,
            editDepthModel = editDepthModel.takeIf { !showOrigin && (editComputationalAperture ?: 0f) > 0f },
            editFocusX = editFocusX,
            editFocusY = editFocusY,
            editRotationDegrees = editRotationDegrees,
            // 裁剪页通过 Compose Canvas 实时校正，不触发防抖后的 Bitmap 重渲染。
            editStraightenDegrees = if (editTab == EDIT_TAB_CROP) 0f else editStraightenDegrees,
            editMirrorHorizontal = editMirrorHorizontal,
            showOrigin = showOrigin,
            isCropTab = editTab == EDIT_TAB_CROP
        )
    }

    suspend fun renderPreview(photo: MediaData) {
        val requestId = ++previewRenderRequestId
        val renderRefreshKey = viewModel.photoRefreshKeys[photo.id]
        val renderOrigin = showOrigin
        val renderSignature = currentPreviewSignature()
        val renderDepthModel = viewModel.editDepthModel.value.takeIf {
            !renderOrigin && (viewModel.editComputationalAperture.value ?: 0f) > 0f
        }
        val isCropPreview = editTab == EDIT_TAB_CROP
        val bitmap = withContext(Dispatchers.IO) {
            viewModel.getPreviewBitmap(
                photo,
                useGlobalEdit = true,
                showOrigin = renderOrigin,
                ignoreCrop = isCropPreview,
                ignoreStraighten = isCropPreview,
                ignoreFrame = isCropPreview,
                maxEdge = 4096
            )
        }
        if (renderRefreshKey != viewModel.photoRefreshKeys[photo.id] || renderOrigin != showOrigin ||
            (renderDepthModel != null && renderDepthModel != viewModel.editDepthModel.value)
        ) return
        if (requestId == previewRenderRequestId && bitmap != null) {
            if (isCropPreview) {
                if (editTab == EDIT_TAB_CROP) {
                    cropPreviewBitmap = bitmap
                }
            } else {
                previewBitmap = bitmap
                settledFullSignature = renderSignature
            }
            isLoadingPreview = false
        } else if (requestId == previewRenderRequestId) {
            if (!isLiveAdjusting) {
                keepLiveGpuUntilSettled = false
            }
            isLoadingPreview = false
        }
    }



    LaunchedEffect(editSourcePhoto) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        editFrameCustomProperties = photo.metadata?.customProperties
            ?: viewModel.getEditCustomProperties(photo.id)
    }

    var pendingImportDcpRole by remember { mutableStateOf(DcpRole.PROFILE) }
    val rawDcpLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val photo = editSourcePhoto ?: return@rememberLauncherForActivityResult
        val importRole = pendingImportDcpRole
        scope.launch {
            val importedDcps = viewModel.importRawDcps(uris, targetRole = importRole)
            val failedCount = uris.size - importedDcps.size
            importedDcps.lastOrNull()?.let {
                if (importRole == DcpRole.CAMERA_CALIBRATION) {
                    viewModel.saveRawCalibrationDcpSelection(photo, it.id) {
                        viewModel.refreshRawPreview(photo = photo)
                    }
                } else {
                    viewModel.saveRawDcpSelection(photo, it.id) {
                        viewModel.refreshRawPreview(photo = photo)
                    }
                }
            }
            when {
                importedDcps.size == 1 && failedCount == 0 -> {
                    Toast.makeText(context, context.getString(R.string.raw_dcp_import_success, importedDcps.first().getName()), Toast.LENGTH_SHORT).show()
                }
                importedDcps.isNotEmpty() && failedCount == 0 -> {
                    Toast.makeText(context, context.getString(R.string.raw_dcp_import_success_count, importedDcps.size), Toast.LENGTH_SHORT).show()
                }
                importedDcps.isNotEmpty() -> {
                    Toast.makeText(context, context.getString(R.string.raw_dcp_import_partial, importedDcps.size, failedCount), Toast.LENGTH_SHORT).show()
                }
                else -> {
                    Toast.makeText(context, context.getString(R.string.raw_dcp_import_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val isEditPhotoStatic by rememberUpdatedState(editSourcePhoto?.isVideo == false)
    val isLiveGpuPreviewSupported by remember {
        derivedStateOf {
            isEditPhotoStatic &&
                editTab != EDIT_TAB_CROP &&
                !showOrigin
        }
    }
    val canUseLiveGpuPreview by remember {
        derivedStateOf {
            isLiveGpuPreviewSupported &&
                liveSourceKey != null &&
                (editFrameId == null || liveFrameOverlayKey != null)
        }
    }
    val currentFullSignature = currentPreviewSignature()
    val isSettledPreviewUpToDate = !isLiveAdjusting &&
        settledFullSignature != null &&
        settledFullSignature == currentFullSignature

    // 除实时编辑调整外（如刷新 RAW / 切换 LUT / 切换相框 / 长按原图等），不切换至 GPU 渲染图
    LaunchedEffect(
        isLiveAdjusting,
        canUseLiveGpuPreview,
        isSettledPreviewUpToDate,
        editSourcePhoto?.id,
    ) {
        if (!canUseLiveGpuPreview) {
            keepLiveGpuUntilSettled = false
        } else if (isLiveAdjusting) {
            keepLiveGpuUntilSettled = true
        } else if (isSettledPreviewUpToDate) {
            keepLiveGpuUntilSettled = false
        }
    }
    LaunchedEffect(refreshKey, editLutId, editFrameId) {
        if (!isLiveAdjusting) {
            keepLiveGpuUntilSettled = false
        }
    }
    val isLiveGpuSessionActive by remember {
        derivedStateOf {
            canUseLiveGpuPreview && (isLiveAdjusting || keepLiveGpuUntilSettled)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.releaseLivePreviewResourcesAsync()
        }
    }

    // 底图常驻 GPU 纹理（仅在切图、RAW 刷新、虚化或降噪基底变更时静默预热上传，不触发切换 GPU 渲染）
    LaunchedEffect(
        editSourcePhoto?.id,
        refreshKey,
        editComputationalAperture,
        editBokehStyle,
        editDepthModel,
        editFocusX,
        editFocusY,
        viewModel.hasAppliedAiDenoise(),
    ) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        if (photo.isVideo) return@LaunchedEffect
        liveSourceKey = null
        val uploadedKey = viewModel.prepareLivePreviewSource(photo, maxEdge = 1440)
        if (uploadedKey != null) {
            liveSourceKey = uploadedKey
        }
    }

    // 边框透明窗口层常驻 GPU 纹理（切边框、改边框属性或几何变换时生成一次，拖动滑块期间零重建）
    LaunchedEffect(
        editSourcePhoto?.id,
        refreshKey,
        liveSourceKey,
        editFrameId,
        editFrameCustomProperties,
        editRotationDegrees,
        editStraightenDegrees,
        editMirrorHorizontal,
        editCropRect,
        settledFullSignature,
    ) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        if (photo.isVideo) return@LaunchedEffect
        if (editFrameId == null) {
            liveFrameOverlayKey = null
            lastFrameOverlayStructuralKey = null
            viewModel.clearLivePreviewFrameOverlay()
            return@LaunchedEffect
        }
        val structuralKey = listOf(
            photo.id,
            refreshKey,
            liveSourceKey,
            editFrameId,
            editFrameCustomProperties,
            editRotationDegrees,
            editStraightenDegrees,
            editMirrorHorizontal,
            editCropRect?.let { android.graphics.RectF(it) },
        )
        if (structuralKey != lastFrameOverlayStructuralKey) {
            liveFrameOverlayKey = null
            lastFrameOverlayStructuralKey = structuralKey
        }
        val uploadedOverlayKey = viewModel.prepareLivePreviewFrameOverlay(
            photo = photo,
            frameCustomProperties = editFrameCustomProperties,
            maxEdge = 1440,
        )
        liveFrameOverlayKey = uploadedOverlayKey
    }

    // 仅在实时编辑调整会话期间执行 60fps 零回读 GPU 直出渲染（含边框单 Pass 合成）
    LaunchedEffect(
        editSourcePhoto?.id,
        liveSourceKey,
        liveFrameOverlayKey,
        editFrameId,
        liveSurfaceTexture,
        liveSurfaceSize,
        isLiveGpuSessionActive,
    ) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        val sourceKey = liveSourceKey ?: return@LaunchedEffect
        val activeFrameOverlayKey = if (editFrameId != null) {
            liveFrameOverlayKey ?: return@LaunchedEffect
        } else {
            null
        }
        val surfaceTexture = liveSurfaceTexture ?: return@LaunchedEffect
        if (!isLiveGpuSessionActive || liveSurfaceSize.width <= 0 || liveSurfaceSize.height <= 0) {
            return@LaunchedEffect
        }
        snapshotFlow {
            LiveGpuRenderState(
                lutId = editLook.lutId,
                recipe = editLook.recipe,
                baselineLutId = editRawBaselineLutId,
                baselineRecipe = editRawBaselineRecipeParams,
                rotationDegrees = editRotationDegrees,
                straightenDegrees = editStraightenDegrees,
                mirrorHorizontal = editMirrorHorizontal,
                cropRect = editCropRect?.let { android.graphics.RectF(it) },
                viewportBounds = previewContentBounds,
            )
        }
            .conflate()
            .collect { state ->
                val bounds = state.viewportBounds?.contentBounds
                val refSize = state.viewportBounds?.viewportSize
                val crop = state.cropRect
                val geometry = LivePreviewGeometry(
                    rotationDegrees = state.rotationDegrees,
                    straightenDegrees = state.straightenDegrees,
                    mirrorHorizontal = state.mirrorHorizontal,
                    cropLeft = crop?.left ?: 0f,
                    cropTop = crop?.top ?: 0f,
                    cropRight = crop?.right ?: 1f,
                    cropBottom = crop?.bottom ?: 1f,
                    viewportLeft = bounds?.left ?: Float.NaN,
                    viewportTop = bounds?.top ?: Float.NaN,
                    viewportRight = bounds?.right ?: Float.NaN,
                    viewportBottom = bounds?.bottom ?: Float.NaN,
                    viewportWidth = refSize?.width ?: Float.NaN,
                    viewportHeight = refSize?.height ?: Float.NaN,
                )
                val rendered = viewModel.renderLivePreviewFrame(
                    photo = photo,
                    surfaceTexture = surfaceTexture,
                    surfaceWidth = liveSurfaceSize.width,
                    surfaceHeight = liveSurfaceSize.height,
                    sourceKey = sourceKey,
                    geometry = geometry,
                    frameOverlayKey = activeFrameOverlayKey,
                    showOrigin = false,
                )
                if (rendered) {
                    hasRenderedLiveFrame = true
                    isLoadingPreview = false
                }
            }
    }

    LaunchedEffect(editSourcePhoto?.id, refreshKey) {
        cropPreviewBitmap = null
    }

    // 非实时拖动状态下直接生成 4096px 高清静态预览，支撑 1:1 放大检视、毛玻璃取样与直方图
    LaunchedEffect(editSourcePhoto?.id, refreshKey) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        if (photo.isVideo) return@LaunchedEffect
        snapshotFlow {
            if (isLiveAdjusting) null else currentPreviewSignature()
        }
            .conflate()
            .debounce { signature ->
                if (signature == null || signature.isCropTab) {
                    0L
                } else if (keepLiveGpuUntilSettled) {
                    180L
                } else {
                    0L
                }
            }
            .collectLatest { signature ->
                if (signature == null) return@collectLatest
                renderPreview(photo)
            }
    }

    LaunchedEffect(editSourcePhoto) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        thumbnailBitmap = withContext(Dispatchers.IO) {
            viewModel.loadThumbnail(photo)
        }
    }

    LaunchedEffect(editSourcePhoto?.id, refreshKey) {
        val photo = editSourcePhoto ?: return@LaunchedEffect
        presetThumbnailBitmap = withContext(Dispatchers.IO) {
            viewModel.loadPresetPreviewThumbnail(photo)
        }
    }

    LaunchedEffect(shouldCalculateImageHistogram, previewBitmap, isLiveAdjusting) {
        if (isLiveAdjusting) return@LaunchedEffect
        val bitmap = previewBitmap
        if (!shouldCalculateImageHistogram || bitmap == null || bitmap.isRecycled) {
            imageHistogram = null
            return@LaunchedEffect
        }

        imageHistogram = try {
            withContext(Dispatchers.Default) {
                ImageHistogram.fromBitmap(bitmap)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            PLog.e(
                "GalleryEditScreen",
                "Failed to calculate histogram from the current preview",
                error,
            )
            null
        }
    }

    LaunchedEffect(editFrameId) {
        editFrameId?.let { lutId ->
            val selectedIndex = availableFrames.indexOfFirst { it.id == lutId }
            if (selectedIndex >= 1) {
                frameScrollState.animateScrollToItem(selectedIndex - 1)
            }
        }
    }

    if (currentPhoto == null) {
        LaunchedEffect(Unit) {
            onBack()
        }
        return
    }
    val currentEditSourcePhoto = editSourcePhoto ?: currentPhoto
    val currentEditMetadata = currentEditSourcePhoto.metadata ?: viewModel.currentMediaMetadata
    val aiDenoiseModelState by remember(context.applicationContext) {
        AiDenoiseModelManager.observe(context)
    }.collectAsState()
    // AI denoise was requested while its model is missing; applied once the model is installed.
    var pendingAiDenoise by remember { mutableStateOf(false) }
    val showAiDenoiseFailure = {
        Toast.makeText(context, context.getString(R.string.ai_denoise_failed), Toast.LENGTH_SHORT).show()
    }
    val startAiDenoise = {
        viewModel.applyAiDenoise(photo = currentEditSourcePhoto) { success ->
            if (!success) {
                viewModel.revertAiDenoiseEnabled()
                showAiDenoiseFailure()
            }
        }
    }
    LaunchedEffect(isPurchased, aiDenoiseModelState, pendingAiDenoise) {
        if (!pendingAiDenoise) return@LaunchedEffect
        if (!isPurchased) {
            pendingAiDenoise = false
            viewModel.revertAiDenoiseEnabled()
        } else if (aiDenoiseModelState is HfModelState.Ready) {
            pendingAiDenoise = false
            startAiDenoise()
        }
    }
    val isImportedRaw = currentEditMetadata?.isImported == true && isRaw

    val previewSourceWidth = previewBitmap?.width?.takeIf { it > 0 }
        ?: currentPhoto.width.takeIf { it > 0 }
    val previewSourceHeight = previewBitmap?.height?.takeIf { it > 0 }
        ?: currentPhoto.height.takeIf { it > 0 }
    val visibleEditPanelHeightPx = when {
        isOverlayBottomSheetVisible -> activeBottomSheetHeightPx.takeIf { it > 0 } ?: editPanelHeightPx
        shouldShowEditPanel && !areEditControlsHidden -> editPanelHeightPx
        else -> 0
    }
    val visibleTopBarHeightPx = if (areEditControlsHidden) 0 else topBarHeightPx
    val allowZoomOutBelowFit =
        ((shouldShowEditPanel && !areEditControlsHidden) || isOverlayBottomSheetVisible) &&
            editTab != EDIT_TAB_CROP
    val viewportHeight = viewportSize.height.toFloat()
    val previewHeightAtFit = if (previewSourceWidth != null && previewSourceHeight != null) {
        val sourceAspectRatio = previewSourceWidth.toFloat() / previewSourceHeight.toFloat()
        (viewportSize.width / sourceAspectRatio).coerceAtMost(viewportHeight)
    } else {
        0f
    }
    val targetPreviewTop = visibleTopBarHeightPx.toFloat().coerceAtMost(viewportHeight)
    val previewTopPx by animateFloatAsState(targetPreviewTop, label = "editPreviewTop")
    val previewBottomPx by animateFloatAsState(
        targetValue = (viewportHeight - visibleEditPanelHeightPx).coerceAtLeast(targetPreviewTop),
        label = "editPreviewBottom",
    )
    val previewBackdrop = rememberLiquidGlassBackdrop()

    var pendingRawPreviewRefresh by remember(currentEditSourcePhoto.id) { mutableStateOf(false) }
    var pendingPhotonPgtmRegeneration by remember(currentEditSourcePhoto.id) { mutableStateOf(false) }
    var pendingLegacyExposureRefresh by remember(currentEditSourcePhoto.id) { mutableStateOf(false) }
    var pendingRawRefreshToast by remember(currentEditSourcePhoto.id) { mutableStateOf(false) }
    val isRefreshingRawPreview = viewModel.refreshingPhotos.contains(currentEditSourcePhoto.id)

    fun refreshRawPreview(
        showResultToast: Boolean = false,
        forceRegeneratePhotonPgtm: Boolean = false,
        refreshLegacyExposure: Boolean = false,
    ) {
        viewModel.refreshRawPreview(
            photo = currentEditSourcePhoto,
            forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
            refreshLegacyExposure = refreshLegacyExposure,
        ) { success ->
            if (showResultToast) {
                Toast.makeText(
                    context,
                    if (success) R.string.refresh_success else R.string.refresh_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun requestRawPreviewRefresh(
        showResultToast: Boolean = false,
        forceRegeneratePhotonPgtm: Boolean = false,
        refreshLegacyExposure: Boolean = false,
    ) {
        if (!isRaw) return
        if (viewModel.refreshingPhotos.contains(currentEditSourcePhoto.id)) {
            pendingPhotonPgtmRegeneration = pendingPhotonPgtmRegeneration || forceRegeneratePhotonPgtm
            pendingLegacyExposureRefresh = pendingLegacyExposureRefresh || refreshLegacyExposure
            pendingRawRefreshToast = pendingRawRefreshToast || showResultToast
            pendingRawPreviewRefresh = true
            return
        }
        refreshRawPreview(
            showResultToast = showResultToast,
            forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
            refreshLegacyExposure = refreshLegacyExposure,
        )
    }

    LaunchedEffect(isRefreshingRawPreview, pendingRawPreviewRefresh, currentEditSourcePhoto.id) {
        if (!isRefreshingRawPreview && pendingRawPreviewRefresh) {
            val forceRegeneratePhotonPgtm = pendingPhotonPgtmRegeneration
            val refreshLegacyExposure = pendingLegacyExposureRefresh
            val showResultToast = pendingRawRefreshToast
            pendingRawPreviewRefresh = false
            pendingPhotonPgtmRegeneration = false
            pendingLegacyExposureRefresh = false
            pendingRawRefreshToast = false
            refreshRawPreview(
                showResultToast = showResultToast,
                forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
                refreshLegacyExposure = refreshLegacyExposure,
            )
        }
    }

    Scaffold(
        containerColor = Color.Black,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportSize = it }
                .padding(it)
                .animateContentSize()
        ) {
            // Draggable Floating Reference Photo
            val referencePhotoUrl = userPreferences.referencePhotoUrl
            var isMinimized by remember { mutableStateOf(false) }
            var isLarge by remember { mutableStateOf(false) }
            
            referencePhotoUrl?.let { url ->
                val density = androidx.compose.ui.platform.LocalDensity.current
                val initialOffsetX = remember(density) { with(density) { 20.dp.toPx() } }
                val initialOffsetY = remember(density) { with(density) { 80.dp.toPx() } }
                
                var offsetX by remember { mutableStateOf(initialOffsetX) }
                var offsetY by remember { mutableStateOf(initialOffsetY) }

                Box(
                    modifier = Modifier
                        .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                offsetX += dragAmount.x
                                offsetY += dragAmount.y
                            }
                        }
                        .zIndex(10f)
                ) {
                    if (isMinimized) {
                        Card(
                            modifier = Modifier
                                .size(48.dp)
                                .clickable { isMinimized = false },
                            shape = CircleShape,
                            colors = CardDefaults.cardColors(containerColor = Color.Black.copy(alpha = 0.8f)),
                            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                            border = BorderStroke(1.5.dp, Color.White)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.PushPin,
                                    contentDescription = "Show Reference",
                                    tint = AccentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    } else {
                        val cardSize = if (isLarge) 240.dp else 120.dp
                        Card(
                            modifier = Modifier
                                .width(cardSize),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                            border = BorderStroke(2.dp, Color.White)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    coil.compose.AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(url)
                                            .placeholder(R.mipmap.ic_launcher)
                                            .build(),
                                        contentDescription = "Reference Photo",
                                        modifier = Modifier
                                            .fillMaxWidth(),
                                        contentScale = ContentScale.FillWidth
                                    )
                                    
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.6f))
                                                .clickable { isMinimized = true },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.PushPin,
                                                contentDescription = "Minimize",
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(Color.Black.copy(alpha = 0.6f))
                                                .clickable {
                                                    scope.launch {
                                                        userPreferencesRepository.update { this.referencePhotoUrl = null }
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Close",
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                                
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color.White)
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                        .clickable { isLarge = !isLarge },
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (isLarge) stringResource(R.string.zoom_out) else stringResource(R.string.zoom_in),
                                        color = Color.Black,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 预览区域
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isZoomed, currentPhoto.isVideo, editTab) {
                        if (
                            !isZoomed &&
                            !currentPhoto.isVideo &&
                            editTab != EDIT_TAB_CROP
                        ) {
                            val switchThreshold = max(size.width * 0.25f, 96.dp.toPx())
                            val flingVelocity = 900.dp.toPx()
                            val minFlingDistance = 48.dp.toPx()
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val start = down.position
                                val velocityTracker = VelocityTracker()
                                velocityTracker.addPosition(down.uptimeMillis, start)
                                var swipeDecided = false
                                var swipeTracking = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.changes.size > 1) {
                                        // 多指（缩放）时放弃切换
                                        if (swipeTracking) lutSwipeState.cancel()
                                        break
                                    }
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        if (swipeTracking) {
                                            val direction = lutSwipeState.release(
                                                velocityX = velocityTracker.calculateVelocity().x,
                                                flingVelocity = flingVelocity,
                                                minFlingDistance = minFlingDistance,
                                            )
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
                                        break
                                    }
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    val dx = change.position.x - start.x
                                    val dy = change.position.y - start.y
                                    if (!swipeDecided && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                                        swipeDecided = true
                                        val nextLut = viewModel.peekNextLut()
                                        // 先确认以横向为主，竖向/斜向手势不触发切换
                                        val horizontal = abs(dx) > abs(dy) * 1.5f
                                        if (horizontal && nextLut != null && nextLut.id != (editLook.lutId ?: "none")) {
                                            swipeTracking = true
                                            lutSwipeState.begin(
                                                width = size.width,
                                                threshold = switchThreshold,
                                                previousName = viewModel.peekPreviousLut()?.getName(),
                                                nextName = nextLut.getName(),
                                            )
                                        } else {
                                            break
                                        }
                                    }
                                    if (swipeTracking) {
                                        change.consume()
                                        lutSwipeState.drag(sign(dx) * max(abs(dx) - touchSlop, 0f))
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(currentPhoto.isVideo) {
                        if (!currentPhoto.isVideo) awaitPointerEventScope {
                            while (true) {
                                // 确认第一个手指按下，且当前只有一个指针
                                val downEvent = awaitPointerEvent(PointerEventPass.Initial)
                                if (downEvent.type == PointerEventType.Press && downEvent.changes.size == 1) {
                                    val touchSlop = viewConfiguration.touchSlop
                                    val initialPosition = downEvent.changes[0].position
                                    val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                                    var upEvent: PointerEvent? = null
                                    var isMultiTouch = false
                                    var isMoved = false

                                    // 期间如果出现第二个手指或位移过大，立即标志并退出
                                    withTimeoutOrNull(longPressTimeout) {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            if (event.changes.size > 1) {
                                                isMultiTouch = true
                                                break
                                            }

                                            val currentPosition = event.changes[0].position
                                            if ((currentPosition - initialPosition).getDistance() > touchSlop) {
                                                isMoved = true
                                                break
                                            }

                                            if (event.type == PointerEventType.Release) {
                                                upEvent = event
                                                break
                                            }
                                        }
                                    }

                                    // 如果既没有多指操作也没有明显位移，才根据结果执行逻辑
                                    if (!isMultiTouch && !isMoved) {
                                        if (upEvent != null) {
                                            // 控制区展开时，预览点击始终优先隐藏控制区；
                                            // 仅在控制区已隐藏时允许点击图像设置景深焦点。
                                            if (!areEditControlsHidden) {
                                                toggleEditControls()
                                            } else if (
                                                editTab == EDIT_TAB_DETAIL &&
                                                canSetPreviewFocus &&
                                                viewModel.editComputationalAperture.value?.let { it > 0f } == true &&
                                                previewBitmap != null
                                            ) {
                                                val tapPosition = upEvent.changes[0].position
                                                val boxWidth = size.width.toFloat()
                                                val boxHeight = size.height.toFloat()
                                                val imageRatio = previewBitmap!!.width.toFloat() / previewBitmap!!.height.toFloat()
                                                val boxRatio = boxWidth / boxHeight

                                                var imageDisplayWidth = boxWidth
                                                var imageDisplayHeight = boxHeight
                                                if (imageRatio > boxRatio) {
                                                    imageDisplayHeight = boxWidth / imageRatio
                                                } else {
                                                    imageDisplayWidth = boxHeight * imageRatio
                                                }

                                                val offsetX = (boxWidth - imageDisplayWidth) / 2f
                                                val offsetY = (boxHeight - imageDisplayHeight) / 2f

                                                val relativeX = (tapPosition.x - offsetX) / imageDisplayWidth
                                                val relativeY = (tapPosition.y - offsetY) / imageDisplayHeight

                                                if (relativeX in 0f..1f && relativeY in 0f..1f) {
                                                    viewModel.setFocusPoint(relativeX, relativeY)
                                                } else {
                                                    toggleEditControls()
                                                }
                                            } else {
                                                toggleEditControls()
                                            }
                                        } else {
                                            // 确认为长按：显示原图
                                            showOrigin = true
                                            // 继续监控直到手指抬起，或者变成多指（开始缩放）
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                if (event.type == PointerEventType.Release || event.changes.size > 1) {
                                                    break
                                                }
                                            }
                                            showOrigin = false
                                        }
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                val previewOffsetModifier = Modifier.offset {
                    if (previewHeightAtFit == 0f) return@offset IntOffset.Zero

                    val previewScale = if (currentPhoto.isVideo || editTab == EDIT_TAB_CROP) {
                        1f
                    } else {
                        minOf(previewZoom.floatValue, 1f)
                    }
                    val photoHeight = previewHeightAtFit * previewScale
                    val top = previewTopPx.coerceIn(0f, viewportHeight)
                    val bottom = previewBottomPx.coerceIn(top, viewportHeight)
                    val availableHeight = bottom - top
                    val photoTop = if (photoHeight <= availableHeight) {
                        top + (availableHeight - photoHeight) / 2f
                    } else {
                        (bottom - photoHeight).coerceAtLeast(0f)
                    }
                    val centeredPhotoTop = (viewportHeight - photoHeight) / 2f
                    IntOffset(0, (photoTop - centeredPhotoTop).roundToInt())
                }
                val previewMediaModifier = Modifier
                    .fillMaxSize()
                    .liquidGlassBackdropSource(previewBackdrop)
                    .background(if (isM3) colorScheme.surface else Color.Black)
                    .then(previewOffsetModifier)

                // 显示预览
                if (currentPhoto.isVideo) {
                    if (videoSourceProfile != null) {
                        VideoEditPlayer(
                            photo = currentPhoto,
                            lutConfig = if (showOrigin) null else editLook.lutConfig,
                            recipeParams = if (showOrigin) null else effectiveRecipe,
                            updateLook = showOrigin || !editLook.isLutConfigLoading,
                            sourceLogProfile = videoSourceProfile,
                            modifier = previewMediaModifier
                        )
                    } else {
                        CircularProgressIndicator(color = Color.White)
                    }
                } else if (editTab == EDIT_TAB_CROP && cropPreviewBitmap != null) {
                    val geometryBaseWidth = currentEditSourcePhoto.metadata?.width?.takeIf { it > 0 }
                        ?: currentEditSourcePhoto.width.coerceAtLeast(1)
                    val geometryBaseHeight = currentEditSourcePhoto.metadata?.height?.takeIf { it > 0 }
                        ?: currentEditSourcePhoto.height.coerceAtLeast(1)
                    val (straightenSourceWidth, straightenSourceHeight) =
                        PostEditGeometry.rotatedDimensions(
                            geometryBaseWidth,
                            geometryBaseHeight,
                            editRotationDegrees
                        )
                    val (straightenedWidth, straightenedHeight) =
                        PostEditGeometry.straightenedDimensions(
                            straightenSourceWidth,
                            straightenSourceHeight,
                            editStraightenDegrees
                        )
                    val cropAspectRatio = when (editCropAspectOption) {
                        CropAspectOption.Free -> null
                        CropAspectOption.Original ->
                            straightenSourceWidth.toFloat() / straightenSourceHeight
                        else -> editCropAspectOption.getAspectRatioValue(
                            straightenSourceWidth,
                            straightenSourceHeight
                        )
                    }
                    // Keep the no-black-corner constraint stable while the user drags a free crop
                    // handle. Recomputing it from editCropRect on every pointer move changes the
                    // pointerInput key and cancels the active gesture after each small movement.
                    val effectiveCropAspectRatio = remember(
                        currentEditSourcePhoto.id,
                        editRotationDegrees,
                        editStraightenDegrees,
                        editCropAspectOption,
                        straightenSourceWidth,
                        straightenSourceHeight
                    ) {
                        cropAspectRatio
                            ?: editCropRect?.takeIf { it.width() > 0f && it.height() > 0f }?.let {
                                it.width() * straightenedWidth /
                                    (it.height() * straightenedHeight)
                            }
                            ?: straightenSourceWidth.toFloat() / straightenSourceHeight
                    }
                    val cropBounds = PostEditGeometry.straightenSafeCropRectForAspect(
                        width = straightenSourceWidth,
                        height = straightenSourceHeight,
                        straightenDegrees = editStraightenDegrees,
                        pixelAspect = effectiveCropAspectRatio
                    )
                    CropOverlay(
                        bitmap = cropPreviewBitmap,
                        cropRect = editCropRect ?: cropBounds,
                        cropAspectRatio = cropAspectRatio,
                        straightenDegrees = editStraightenDegrees,
                        geometrySourceWidth = straightenSourceWidth,
                        geometrySourceHeight = straightenSourceHeight,
                        onCropRectChanged = { rect -> viewModel.setCropRect(rect) },
                        aspectOption = editCropAspectOption,
                        contentPadding = 28.dp,
                        modifier = previewMediaModifier
                    )
                } else {
                    val stableSourceMaxEdge = max(
                        currentEditSourcePhoto.metadata?.width?.takeIf { it > 0 } ?: currentEditSourcePhoto.width,
                        currentEditSourcePhoto.metadata?.height?.takeIf { it > 0 } ?: currentEditSourcePhoto.height,
                    ).coerceAtMost(4096)
                    val initialZoomSnapshot = remember(currentEditSourcePhoto.id) {
                        viewModel.consumePendingEditInitialZoom(currentEditSourcePhoto.id)
                    }
                    ZoomableEditImage(
                        previewBitmap = previewBitmap,
                        stableMaxEdge = stableSourceMaxEdge,
                        initialZoomSnapshot = initialZoomSnapshot,
                        viewportSize = viewportSize,
                        allowZoomOutBelowFit = allowZoomOutBelowFit,
                        contentDescription = stringResource(R.string.edit),
                        onZoomChange = { previewZoom.floatValue = it },
                        onContentBoundsChange = { previewContentBounds = it },
                        modifier = previewMediaModifier
                    )

                    // 60fps GPU 直出实时层：仅在实时编辑调整会话期间按需挂载；
                    // 每次挂载均使用全新的空 SurfaceTexture 队列，待当前视口包围盒首帧渲染完成后再显示，
                    // 确保任意放大与平移状态下与 Bitmap 像素级对齐且绝不残留旧缩放帧。
                    if (isLiveGpuSessionActive) {
                        AndroidView(
                            factory = { ctx ->
                                TextureView(ctx).apply {
                                    isOpaque = true
                                    isClickable = false
                                    isFocusable = false
                                    alpha = 0f
                                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(
                                            surface: SurfaceTexture,
                                            width: Int,
                                            height: Int
                                        ) {
                                            hasRenderedLiveFrame = false
                                            liveSurfaceTexture = surface
                                            liveSurfaceSize = IntSize(width, height)
                                        }

                                        override fun onSurfaceTextureSizeChanged(
                                            surface: SurfaceTexture,
                                            width: Int,
                                            height: Int
                                        ) {
                                            liveSurfaceTexture = surface
                                            liveSurfaceSize = IntSize(width, height)
                                        }

                                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                            if (liveSurfaceTexture === surface) {
                                                liveSurfaceTexture = null
                                                liveSurfaceSize = IntSize.Zero
                                            }
                                            hasRenderedLiveFrame = false
                                            viewModel.detachLivePreviewSurfaceAsync(
                                                surfaceTexture = surface,
                                                releaseAfterDetach = true,
                                            )
                                            return false
                                        }

                                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                                    }
                                }
                            },
                            update = { view ->
                                val targetAlpha = if (hasRenderedLiveFrame) 1f else 0f
                                if (view.alpha != targetAlpha) {
                                    view.alpha = targetAlpha
                                    if (targetAlpha > 0f) {
                                        view.invalidate()
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .then(previewOffsetModifier)
                        )
                    }
                }

                // 加载指示器
                if (isLoadingPreview) {
                    CircularProgressIndicator(
                        color = AccentColor,
                        modifier = Modifier.size(48.dp)
                    )
                }

                // 虚化 / 降噪基底处理中提示
                AnimatedVisibility(
                    visible = (isBokehProcessing || isPhotonDenoising) && !currentPhoto.isVideo,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = with(density) { visibleTopBarHeightPx.toDp() } + 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = AccentColor,
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (isBokehProcessing) R.string.gallery_bokeh_processing
                                else R.string.gallery_denoise_processing
                            ),
                            color = Color.White,
                            fontSize = 13.sp
                        )
                    }
                }

                // 切换动画只覆盖顶部栏与编辑面板之间的可见预览区，不遮挡控制区
                LutSwipeIndicator(
                    state = lutSwipeState,
                    modifier = Modifier.padding(
                        top = with(density) { visibleTopBarHeightPx.toDp() },
                        bottom = with(density) { visibleEditPanelHeightPx.toDp() },
                    ),
                )

                AnimatedVisibility(
                    visible = showImageHistogram && !currentPhoto.isVideo,
                    enter = fadeIn(animationSpec = tween(150)),
                    exit = fadeOut(animationSpec = tween(150)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                        .padding(top = 64.dp, start = 20.dp, end = 20.dp)
                        .widthIn(max = 520.dp)
                        .fillMaxWidth()
                ) {
                    RgbHistogramView(
                        histogram = imageHistogram,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(3.15f)
                    )
                }
            }

            val supportsPresets = !(currentPhoto.isVideo && videoSourceProfile?.isEnabled == true)
            val supportsFrames = !currentPhoto.isVideo
            val resolvedLookSubMode = when {
                supportsFrames && editLookMode == LutSelectorMode.Frame -> LutSelectorMode.Frame
                else -> LutSelectorMode.Style
            }
            LaunchedEffect(editLookMode, supportsPresets) {
                if (editLookMode == LutSelectorMode.Style || editLookMode == LutSelectorMode.Frame) {
                    lastLookSubMode = editLookMode
                }
                if (!userChangedEditTab) {
                    editTab = if (editLookMode == LutSelectorMode.Presets && supportsPresets) {
                        EDIT_TAB_PRESETS
                    } else {
                        EDIT_TAB_LOOK
                    }
                } else if (editTab == EDIT_TAB_PRESETS && !supportsPresets) {
                    editTab = EDIT_TAB_LOOK
                }
            }
            val visibleEditPresets = remember(allPresets, isRaw, currentPhoto.isVideo, availableLuts) {
                val allowedLutIds = if (currentPhoto.isVideo) {
                    availableLuts.map { it.id }.toSet()
                } else {
                    null
                }
                allPresets.filter { preset ->
                    preset.isAvailableInMode(isRaw) &&
                        (allowedLutIds == null ||
                            CameraPreset.normalizeLutId(preset.lutId)
                                ?.let { it in allowedLutIds } != false)
                }
            }
            val currentEditLensId = currentEditMetadata?.cameraId
            val activeEditPresetId = remember(
                visibleEditPresets,
                preferredEditPresetId,
                isRaw,
                currentPhoto.isVideo,
                currentEditLensId,
                editLook,
                editFrameId,
                editRawColorEngine,
                editRawDcpId,
                editRawCalibrationDcpId,
                editRawHncsFilmCurveMode,
                editSharpening,
                editNoiseReduction,
                editChromaNoiseReduction,
                editRawExposureCompensation,
                editRawAutoExposure,
                editRawMeteringMode,
                editRawHighlightsAdjustment,
                editRawShadowsAdjustment,
                editRawBlackPointCorrection,
                editRawWhitePointCorrection,
                editRawToneMappingParameters,
                editRawSpectralFilmStock,
                editRawSpectralFilmPrint,
                editRawFotufilmDocument,
                editRawBaselineLutId,
            ) {
                val preferred = preferredEditPresetId?.let { id ->
                    visibleEditPresets.firstOrNull { it.id == id }
                }
                if (preferred != null && viewModel.matchesCurrentEditPreset(
                        preset = preferred,
                        isRaw = isRaw,
                        isVideo = currentPhoto.isVideo,
                        lensId = currentEditLensId,
                    )
                ) {
                    preferred.id
                } else {
                    visibleEditPresets.firstOrNull { preset ->
                        viewModel.matchesCurrentEditPreset(
                            preset = preset,
                            isRaw = isRaw,
                            isVideo = currentPhoto.isVideo,
                            lensId = currentEditLensId,
                        )
                    }?.id
                }
            }
            val activeEditPreset = visibleEditPresets.firstOrNull { it.id == activeEditPresetId }

            AnimatedVisibility(
                visible = !areEditControlsHidden,
                enter = slideInVertically(initialOffsetY = { -it }) + expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { -it }) + shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isM3) {
                                Modifier.background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            colorScheme.surface.copy(alpha = 0.78f),
                                            colorScheme.surface.copy(alpha = 0.28f),
                                            Color.Transparent
                                        )
                                    )
                                )
                            } else {
                                Modifier
                            }
                        )
                        .onSizeChanged { topBarHeightPx = it.height }
                ) {
                    Spacer(
                        modifier = Modifier.windowInsetsTopHeight(
                            WindowInsets.statusBarsIgnoringVisibility
                        )
                    )
                    TopAppBar(
                        title = {},
                        navigationIcon = {
                            IconButton(onClick = {
                                viewModel.exitEditMode()
                                onBack()
                            }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.back),
                                    tint = if (isM3) colorScheme.onSurface else Color.White
                                )
                            }
                        },
                        actions = {
                            if (isRaw) {
                                val infiniteTransition = rememberInfiniteTransition(label = "refresh")
                                val rotation by infiniteTransition.animateFloat(
                                    initialValue = 0f,
                                    targetValue = 360f,
                                    animationSpec = infiniteRepeatable(
                                        animation = tween(1000, easing = LinearEasing),
                                        repeatMode = RepeatMode.Restart
                                    ),
                                    label = "rotation"
                                )

                                IconButton(
                                    onClick = {
                                        requestRawPreviewRefresh(
                                            showResultToast = true,
                                            forceRegeneratePhotonPgtm =
                                                editRawToneMappingParameters.adaptiveExposureMode.generatesProfileGainTableMap,
                                            refreshLegacyExposure = true,
                                        )
                                    },
                                    enabled = !isRefreshingRawPreview
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = stringResource(R.string.refresh),
                                        tint = if (isM3) {
                                            colorScheme.onSurface.copy(alpha = if (isRefreshingRawPreview) 0.38f else 1f)
                                        } else {
                                            if (isRefreshingRawPreview) Color.White.copy(alpha = 0.5f) else Color.White
                                        },
                                        modifier = Modifier.graphicsLayer {
                                            if (isRefreshingRawPreview) {
                                                rotationZ = rotation
                                            }
                                        }
                                    )
                                }
                            }
                            if (!currentPhoto.isVideo) {
                                if (isM3) {
                                    FilledTonalIconToggleButton(
                                        checked = showImageHistogram,
                                        onCheckedChange = { showImageHistogram = it },
                                        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                                            containerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.86f),
                                            contentColor = colorScheme.onSurface,
                                            checkedContainerColor = colorScheme.primaryContainer,
                                            checkedContentColor = colorScheme.onPrimaryContainer
                                        ),
                                        modifier = Modifier.padding(end = 4.dp)
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.BarChart,
                                            contentDescription = stringResource(R.string.histogram)
                                        )
                                    }
                                } else {
                                    IconToggleButton(
                                        checked = showImageHistogram,
                                        onCheckedChange = { showImageHistogram = it }
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.BarChart,
                                            contentDescription = stringResource(R.string.histogram),
                                            tint = if (showImageHistogram) AccentColor else Color.White
                                        )
                                    }
                                }
                            }
                            // 保存元数据按钮
                            if (isM3) {
                                FilledIconButton(
                                    onClick = {
                                        val currentLut = availableLuts.find { it.id == editLutId }
                                        if (currentLut?.isVip == true && !isPurchased) {
                                            viewModel.showPaymentDialog = true
                                            return@FilledIconButton
                                        }
                                        isSaving = true
                                        viewModel.saveEditMetadata(currentPhoto) { success ->
                                            isSaving = false
                                            if (success) {
                                                onBack()
                                            }
                                        }
                                    },
                                    enabled = !isSaving,
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = colorScheme.primary,
                                        contentColor = colorScheme.onPrimary
                                    ),
                                    modifier = Modifier.padding(end = 2.dp)
                                ) {
                                    if (isSaving) {
                                        CircularProgressIndicator(
                                            color = colorScheme.onPrimary,
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = stringResource(R.string.save)
                                        )
                                    }
                                }
                            } else {
                                IconButton(
                                    onClick = {
                                        val currentLut = availableLuts.find { it.id == editLutId }
                                        if (currentLut?.isVip == true && !isPurchased) {
                                            viewModel.showPaymentDialog = true
                                            return@IconButton
                                        }
                                        isSaving = true
                                        viewModel.saveEditMetadata(currentPhoto) { success ->
                                            isSaving = false
                                            if (success) {
                                                onBack()
                                            }
                                        }
                                    },
                                    enabled = !isSaving
                                ) {
                                    if (isSaving) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = stringResource(R.string.save),
                                            tint = AccentColor
                                        )
                                    }
                                }
                            }
                            // 更多始终放在 actions 的最右侧。
                            Box {
                                IconButton(onClick = { showMoreMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = stringResource(R.string.more_options),
                                        tint = if (isM3) colorScheme.onSurface else Color.White
                                    )
                                }
                                DropdownMenu(
                                    expanded = showMoreMenu,
                                    onDismissRequest = { showMoreMenu = false },
                                    containerColor = if (isM3) colorScheme.surfaceContainerHigh else MenuDefaults.containerColor
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.copy_settings)) },
                                        onClick = {
                                            showMoreMenu = false
                                            viewModel.copyCurrentEditSettings(
                                                editFrameCustomProperties
                                            )
                                            Toast.makeText(
                                                context,
                                                R.string.copy_settings_success,
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = AppIcons.ContentCopy,
                                                contentDescription = null
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.paste_settings)) },
                                        onClick = {
                                            showMoreMenu = false
                                            viewModel
                                                .pasteCopiedEditSettingsToCurrentEdit()
                                                ?.let { pastedCustomProperties ->
                                                    editFrameCustomProperties =
                                                        pastedCustomProperties
                                                    Toast.makeText(
                                                        context,
                                                        R.string.paste_settings_success,
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                        },
                                        enabled = hasCopiedEditSettings,
                                        leadingIcon = {
                                            Icon(
                                                imageVector = AppIcons.ContentCopy,
                                                contentDescription = null
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.save_as_preset)) },
                                        onClick = {
                                            showMoreMenu = false
                                            if (visibleEditPresets.isNotEmpty()) {
                                                showSavePresetSheet = true
                                            } else {
                                                cameraViewModel.draftPreset =
                                                    viewModel.createPresetFromCurrentEdit(
                                                        cameraViewModel.prepareCurrentSettingsPresetDraft(
                                                            defaultPresetName
                                                        )
                                                    )
                                                onCreatePresetClick()
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = AppIcons.Bookmark,
                                                contentDescription = null
                                            )
                                        }
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent
                        ),
                        windowInsets = WindowInsets(0, 0, 0, 0)
                    )
                }
            }

            // 编辑控制区域
            LaunchedEffect(editTab) {
                if (editTab != EDIT_TAB_ADJUSTMENTS) isRecipeScrubbing = false
                if (editTab != EDIT_TAB_LOOK) isLutIntensityScrubbing = false
            }
            LaunchedEffect(resolvedLookSubMode) {
                if (resolvedLookSubMode != LutSelectorMode.Style) isLutIntensityScrubbing = false
            }
            LaunchedEffect(isCreativeLutEditSheetVisible) {
                if (!isCreativeLutEditSheetVisible) isCreativeLutSheetScrubbing = false
            }
            val editPanelBgAlpha by animateFloatAsState(
                targetValue = if (isRecipeScrubbing) 0f else 1f,
                animationSpec = tween(140),
                label = "galleryEditPanelBgAlpha",
            )
            val editHeaderAlpha by animateFloatAsState(
                targetValue = if (isRecipeScrubbing) 0.06f else 1f,
                animationSpec = tween(140),
                label = "galleryEditHeaderAlpha",
            )
            AnimatedVisibility(
                visible = shouldShowEditPanel,
                enter = slideInVertically(initialOffsetY = { it }) + expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val hasPresetActive = activeEditPresetId != null
                val hasLookActive = (editLutId != null && editLutId != "none") || editFrameId != null
                val hasAdjustmentActive = !effectiveRecipe
                    .copy(lutIntensity = RecipeParam.LUT_INTENSITY.defaultValue)
                    .isDefault()
                val hasDetailActive = editAiDenoiseEnabled ||
                    (editComputationalAperture ?: 0f) > 0f ||
                    editNoiseReduction > 0.001f ||
                    editChromaNoiseReduction > 0.001f ||
                    (isRaw && abs(editSharpening - RawSharpeningDefaults.DEFAULT_STRENGTH) > 0.001f)
                val hasCropActive = editCropRect != null ||
                    editRotationDegrees != 0 ||
                    abs(editStraightenDegrees) > 0.01f ||
                    editMirrorHorizontal
                val editPanelContent: @Composable () -> Unit = {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(bottom = 8.dp)
                    ) {
                        AnimatedVisibility(
                            visible = !areEditControlsHidden,
                            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
                            modifier = Modifier.weight(1f, fill = false),
                        ) {
                            Column(
                                modifier = Modifier
                                    .padding(
                                        start = if (editTab == EDIT_TAB_ADJUSTMENTS) 0.dp else 16.dp,
                                        end = if (editTab == EDIT_TAB_ADJUSTMENTS) 0.dp else 16.dp,
                                        top = when (editTab) {
                                            EDIT_TAB_PRESETS, EDIT_TAB_LOOK -> 6.dp
                                            else -> 0.dp
                                        },
                                        bottom = if (editTab == EDIT_TAB_ADJUSTMENTS) 0.dp else 8.dp,
                                    )
                                    .verticalScroll(editPanelScrollState)
                            ) {
                                when (editTab) {
                                    EDIT_TAB_PRESETS -> {
                                        val openSavePresetFlow = {
                                            if (visibleEditPresets.isNotEmpty()) {
                                                showSavePresetSheet = true
                                            } else {
                                                cameraViewModel.draftPreset =
                                                    viewModel.createPresetFromCurrentEdit(
                                                        cameraViewModel.prepareCurrentSettingsPresetDraft(
                                                            defaultPresetName
                                                        )
                                                    )
                                                onCreatePresetClick()
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(6.dp))
                                        val activePresetName = activeEditPreset?.let { presetDisplayName(it) }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = activePresetName.orEmpty(),
                                                color = if (isM3) colorScheme.onSurface else Color.White,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                EditLookActionIconButton(
                                                    icon = Icons.Default.Add,
                                                    contentDescription = stringResource(R.string.save_as_preset),
                                                    emphasized = activeEditPreset == null,
                                                    isM3 = isM3,
                                                    onClick = openSavePresetFlow,
                                                )
                                                EditLookActionIconButton(
                                                    icon = AppIcons.Tune,
                                                    contentDescription = stringResource(R.string.settings_preset_management),
                                                    emphasized = false,
                                                    isM3 = isM3,
                                                    onClick = onPresetManagementClick,
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(8.dp))
                                        PresetsPanel(
                                            activePresetId = activeEditPresetId,
                                            allPresets = visibleEditPresets,
                                            onPresetSelected = { preset ->
                                                if (preset != null) {
                                                    viewModel.applyPresetToCurrentEdit(
                                                        preset = preset,
                                                        photo = currentPhoto,
                                                        onRawDevelopChanged = {
                                                            requestRawPreviewRefresh()
                                                        }
                                                    )
                                                }
                                            },
                                            onManagePresets = onPresetManagementClick,
                                            thumbnail = presetThumbnailBitmap ?: thumbnailBitmap,
                                            onEditPreset = { presetId ->
                                                onEditPresetClick(presetId)
                                            },
                                            onPresetLongClick = { preset ->
                                                presetActionSheetTarget = preset
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    EDIT_TAB_LOOK -> {
                                        val currentFrame = availableFrames.find { it.id == editFrameId }
                                        if (supportsFrames) {
                                            Spacer(modifier = Modifier.height(6.dp))
                                            EditLookModeBar(
                                                selectedMode = resolvedLookSubMode,
                                                isM3 = isM3,
                                                onModeSelected = { mode ->
                                                    lastLookSubMode = mode
                                                    viewModel.setEditLookMode(mode)
                                                },
                                                trailingActions = {
                                                    if (resolvedLookSubMode == LutSelectorMode.Frame &&
                                                        currentFrame?.isEditable == true
                                                    ) {
                                                        EditLookActionChipButton(
                                                            icon = AppIcons.Tune,
                                                            label = stringResource(R.string.edit),
                                                            isM3 = isM3,
                                                            onClick = { onOpenFrameEditor(currentFrame.id) },
                                                        )
                                                    }
                                                },
                                            )
                                        }
                                        when (resolvedLookSubMode) {
                                            LutSelectorMode.Style -> {
                                                Spacer(modifier = Modifier.height(6.dp))
                                                if (currentPhoto.isVideo && videoSourceProfile != null) {
                                                    VideoSourceLogSelector(
                                                        profile = videoSourceProfile,
                                                        detectedFromFile = viewModel.editVideoProfileDetected,
                                                        onProfileSelected = viewModel::selectEditVideoSourceProfile,
                                                    )
                                                }
                                                val canEditSelectedLut = editLutId != null &&
                                                    editLutId != "none" &&
                                                    !PhotoColorMatch.isId(editLutId)
                                                LutSelector(
                                                    availableLuts = availableLuts,
                                                    currentLutId = editLutId ?: "none",
                                                    thumbnail = thumbnailBitmap.takeUnless { videoSourceProfile?.isEnabled == true },
                                                    onLutSelected = { viewModel.setEditLut(it) },
                                                    onEditClick = if (canEditSelectedLut) {
                                                        {
                                                            val targetLutId = editLutId
                                                            if (!isCreativeLutEditSheetVisible) {
                                                                scope.launch {
                                                                    val lutParams = viewModel.loadLutRecipe(targetLutId)
                                                                    creativeLutEditId = targetLutId
                                                                    creativeLutInitialParams = lutParams
                                                                    lastEditedCreativeLutParams = lutParams
                                                                    showCreativeLutEditSheet = true
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                    onManageClick = { onFilterManagementClick(it) },
                                                    categoryOrder = categoryOrder,
                                                    showHorizontalHeader = false,
                                                    pinNoneToCategoryBar = true,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                                if (!currentPhoto.isVideo) {
                                                    Spacer(modifier = Modifier.height(8.dp))
                                                    AiColorMatchRow(
                                                        active = PhotoColorMatch.isId(editLutId),
                                                        activeReferenceId = activeColorMatchReferenceId
                                                            .takeIf { PhotoColorMatch.isId(editLutId) },
                                                        references = colorMatchReferences,
                                                        enabled = !isAiColorMatching,
                                                        onAddReference = {
                                                            if (viewModel.requireEditPurchase()) {
                                                                colorMatchReferenceLauncher.launch(
                                                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                                )
                                                            }
                                                        },
                                                        onReuseReference = {
                                                            if (viewModel.requireEditPurchase()) {
                                                                pendingColorMatchReference =
                                                                    ColorMatchReferenceStore.Source.Saved(it)
                                                            }
                                                        },
                                                        onDeleteReference = { colorMatchReferenceToDelete = it },
                                                        onRemove = { viewModel.setEditLut(null) },
                                                    )
                                                }

                                                Spacer(modifier = Modifier.height(8.dp))
                                                LutIntensitySlider(
                                                    intensity = effectiveRecipe.lutIntensity,
                                                    onIntensityChange = { intensity ->
                                                        viewModel.updatePhotoRecipeParams { current ->
                                                            RecipeParam.LUT_INTENSITY.setValue(current, intensity)
                                                        }
                                                    },
                                                    onScrubbingChange = { isLutIntensityScrubbing = it },
                                                    enabled = editLutId != null,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                            LutSelectorMode.Frame,
                                            LutSelectorMode.Presets -> {
                                                Spacer(modifier = Modifier.height(10.dp))
                                                LazyRow(
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    state = frameScrollState
                                                ) {
                                                    item {
                                                        FrameOption(
                                                            name = stringResource(R.string.none),
                                                            isSelected = editFrameId == null,
                                                            onClick = { viewModel.setEditFrame(null) }
                                                        )
                                                    }
                                                    items(availableFrames) { frame ->
                                                        FrameOption(
                                                            name = frame.name,
                                                            isSelected = editFrameId == frame.id,
                                                            isCustom = !frame.isBuiltIn,
                                                            isEditable = frame.isEditable,
                                                            onClick = {
                                                                if (editFrameId == frame.id) {
                                                                    if (frame.isEditable) {
                                                                        onOpenFrameEditor(frame.id)
                                                                    }
                                                                } else {
                                                                    viewModel.setEditFrame(frame.id)
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    EDIT_TAB_ADJUSTMENTS -> {
                                        val applyEffectsToVideo by viewModel.editApplyEffectsToVideo.collectAsState()
                                        val canSyncAdjustmentsToLut = editLutId != null &&
                                            editLutId != "none" &&
                                            !PhotoColorMatch.isId(editLutId)

                                        ColorRecipePanel(
                                            currentParams = effectiveRecipe,
                                            onParamChange = { param, value ->
                                                viewModel.updatePhotoRecipeParams { current ->
                                                    param.setValue(current, value)
                                                }
                                            },
                                            onParamsChange = { params ->
                                                viewModel.updatePhotoRecipeParams(displayed = effectiveRecipe, params = params)
                                            },
                                            onRemarksChange = { remarks ->
                                                viewModel.updatePhotoRecipeParams { current ->
                                                    current.copy(remarks = remarks)
                                                }
                                            },
                                            onCurveChange = { channel, points ->
                                                viewModel.updatePhotoRecipeParams { current ->
                                                    when (channel) {
                                                        CurveChannel.MASTER -> current.copy(masterCurvePoints = points)
                                                        CurveChannel.RED -> current.copy(redCurvePoints = points)
                                                        CurveChannel.GREEN -> current.copy(greenCurvePoints = points)
                                                        CurveChannel.BLUE -> current.copy(blueCurvePoints = points)
                                                    }
                                                }
                                            },
                                            onResetAll = viewModel::resetPhotoRecipeParams,
                                            imageHistogram = imageHistogram,
                                            currentEffects = effectiveRecipe.toEffectParams(),
                                            onEffectsChange = { effects ->
                                                viewModel.updatePhotoRecipeParams(
                                                    displayed = effectiveRecipe,
                                                    params = effects.applyTo(effectiveRecipe)
                                                )
                                            },
                                            headerControls = if (
                                                canSyncAdjustmentsToLut || currentPhoto.isMotionPhoto
                                            ) {
                                                {
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        if (canSyncAdjustmentsToLut) {
                                                            CompactToggleChip(
                                                                title = stringResource(
                                                                    R.string.edit_sync_lut_recipe
                                                                ),
                                                                checked = syncAdjustmentsToLut,
                                                                onCheckedChange = viewModel::setSyncAdjustmentsToLut
                                                            )
                                                        }

                                                        if (currentPhoto.isMotionPhoto) {
                                                            CompactToggleChip(
                                                                title = stringResource(
                                                                    R.string.settings_use_live_photo
                                                                ),
                                                                checked = applyEffectsToVideo,
                                                                onCheckedChange = {
                                                                    viewModel.setApplyEffectsToVideo(it)
                                                                }
                                                            )
                                                        }
                                                    }
                                                }
                                            } else {
                                                null
                                            },
                                            containerColor = Color.Transparent,
                                            onScrubbingChange = { isRecipeScrubbing = it },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    EDIT_TAB_DETAIL -> {
                                        Spacer(modifier = Modifier.height(16.dp))
                                        if (!currentPhoto.isVideo) {
                                            val isAiDenoising by viewModel.isAiDenoising.collectAsState()
                                            val aiDenoiseProgress by viewModel.aiDenoiseProgress.collectAsState()

                                            SwitchSettingItem(
                                                title = stringResource(R.string.ai_denoise_title),
                                                description = if (isAiDenoising) stringResource(
                                                    R.string.ai_denoise_processing,
                                                    aiDenoiseProgress * 100
                                                ) else stringResource(R.string.ai_denoise_description),
                                                checked = editAiDenoiseEnabled,
                                                isVip = true,
                                                onCheckedChange = { enabled ->
                                                    if (isAiDenoising) return@SwitchSettingItem
                                                    if (enabled && !viewModel.requireEditPurchase()) {
                                                        return@SwitchSettingItem
                                                    }
                                                    viewModel.setAiDenoiseEnabled(enabled)
                                                    if (enabled) {
                                                        if (AiDenoiseModelManager.isInstalled(context)) {
                                                            startAiDenoise()
                                                        } else {
                                                            pendingAiDenoise = true
                                                        }
                                                    } else {
                                                        viewModel.resetAiDenoise(photo = currentEditSourcePhoto) { success ->
                                                            if (!success) {
                                                                viewModel.revertAiDenoiseEnabled()
                                                                showAiDenoiseFailure()
                                                            }
                                                        }
                                                    }
                                                }
                                            )
                                            Spacer(modifier = Modifier.height(8.dp))
                                            // 细节处理调整 (锐化, 降噪, 杂色降噪)
                                            val aperture = editComputationalAperture
                                            val bokehEnabled = aperture != null && aperture > 0f
                                            val canAdjustBokeh = isPurchased && isDepthModelInstalled && bokehEnabled
                                            DepthModelSelector(
                                                selectedModel = editDepthModel,
                                                models = availableDepthModels,
                                                onModelSelected = { requestDepthModel(it) },
                                                onDeleteModel = { depthModelToDelete = it },
                                                onImport = {
                                                    if (viewModel.requireEditPurchase()) {
                                                        depthImportPhotoId = currentPhoto.id
                                                        depthImportSourceId = currentEditSourcePhoto.id
                                                        depthModelImportUri = null
                                                        depthModelImportLauncher.launch(arrayOf("*/*"))
                                                    }
                                                },
                                                enabled = !isSaving && !deletingDepthModel,
                                            )
                                            if (isSelectedImportedModelUnavailable) {
                                                Text(
                                                    text = stringResource(R.string.depth_model_unavailable),
                                                    color = MaterialTheme.colorScheme.error,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    modifier = Modifier.padding(bottom = 8.dp),
                                                )
                                            }
                                            ApertureScaleSettingItem(
                                                title = stringResource(
                                                    R.string.gallery_large_aperture_blur_title
                                                ),
                                                description = stringResource(
                                                    R.string.gallery_large_aperture_blur_description
                                                ),
                                                value = aperture ?: DEFAULT_COMPUTATIONAL_APERTURE,
                                                onValueChange = viewModel::setComputationalAperture,
                                                toggleValue = bokehEnabled,
                                                enabled = canAdjustBokeh,
                                                isVip = true,
                                                onToggleChange = { checked ->
                                                    if (checked) {
                                                        if (!viewModel.requireEditPurchase()) {
                                                            return@ApertureScaleSettingItem
                                                        }
                                                        val requestedAperture = aperture
                                                            ?.takeIf { it > 0f }
                                                            ?: DEFAULT_COMPUTATIONAL_APERTURE
                                                        requestDepthModel(editDepthModel, requestedAperture)
                                                    } else {
                                                        pendingDepthModel = null
                                                        viewModel.setComputationalAperture(null)
                                                    }
                                                }
                                            )
                                            if (canAdjustBokeh) {
                                                BokehStyleSelector(
                                                    selectedStyle = editBokehStyle,
                                                    onStyleSelected = viewModel::setBokehStyle,
                                                )
                                            }
                                        }
                                        if (isRaw) {
                                            SliderSettingItem(
                                                title = stringResource(R.string.settings_sharpening),
                                                value = editSharpening,
                                                valueRange = RawSharpeningDefaults.valueRange,
                                                resetValue = RawSharpeningDefaults.DEFAULT_STRENGTH,
                                                enabled = !editAiDenoiseEnabled,
                                                onValueChange = { viewModel.setSharpening(it) },
                                                onValueChangeFinished = {
                                                    viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) { success ->
                                                        if (success) requestRawPreviewRefresh()
                                                    }
                                                }
                                            )
                                        }
                                        SliderSettingItem(
                                            title = stringResource(R.string.settings_noise_reduction),
                                            value = editNoiseReduction,
                                            valueRange = DenoiseStrength.valueRange,
                                            resetValue = 0f,
                                            onValueChange = { viewModel.setNoiseReduction(it) },
                                            onValueChangeFinished = {
                                                if (viewModel.hasAppliedAiDenoise()) {
                                                    // Luma noise reduction runs on the AI output.
                                                    if (isRaw) {
                                                        viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) { success ->
                                                            if (success) viewModel.refreshPhotonDenoiseBase(currentEditSourcePhoto)
                                                        }
                                                    } else {
                                                        viewModel.refreshPhotonDenoiseBase(currentEditSourcePhoto)
                                                    }
                                                } else if (isRaw) {
                                                    viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) { success ->
                                                        if (success) requestRawPreviewRefresh()
                                                    }
                                                } else {
                                                    viewModel.refreshPhotonDenoiseBase(currentEditSourcePhoto)
                                                }
                                            }
                                        )
                                        if (isRaw) {
                                            val sourceCustomProps = currentEditSourcePhoto.metadata?.customProperties.orEmpty()
                                            val mgcTuning = remember(sourceCustomProps) {
                                                RawMgcTuningSnr.read(sourceCustomProps)
                                            }
                                            val photoLumaScope = if (mgcTuning?.isMergedCapture == true) {
                                                LumaDenoiseScope.RAW_MAX
                                            } else {
                                                LumaDenoiseScope.SINGLE_FRAME
                                            }
                                            val photoDenoiseSnr = remember(sourceCustomProps) {
                                                RawMgcTuningSnr.readDenoiseSnr(sourceCustomProps)
                                            }
                                            val photoSensorGroup = mgcTuning?.photonSensorSizeGroup
                                            val defaultPhotoLumaCurve = remember(photoSensorGroup, photoLumaScope) {
                                                RawLumaDenoiseCurve.fromProfile(
                                                    RawTuningConfiguration.bundled.imagingForLens(null, photoSensorGroup).profile,
                                                    photoLumaScope,
                                                )
                                            }
                                            val currentPhotoLumaCurve = remember(
                                                editRawImagingTuningJson,
                                                photoSensorGroup,
                                                photoLumaScope,
                                            ) {
                                                val profile = editRawImagingTuningJson?.let { json ->
                                                    runCatching { RawTuningImagingCodec.parse(json) }.getOrNull()
                                                } ?: RawTuningConfiguration.bundled.imagingForLens(null, photoSensorGroup).profile
                                                RawLumaDenoiseCurve.fromProfile(profile, photoLumaScope)
                                            }
                                            LumaDenoiseCurveDetailEditor(
                                                curve = currentPhotoLumaCurve,
                                                defaultCurve = defaultPhotoLumaCurve,
                                                enabled = !editAiDenoiseEnabled,
                                                activeSnr = photoDenoiseSnr,
                                                stateKey = currentEditSourcePhoto.id to photoLumaScope,
                                                onCommitCurve = { updatedCurve ->
                                                    val patchedJson = RawLumaDenoiseCurve.patchPhotoImagingSnapshot(
                                                        currentSnapshotJson = editRawImagingTuningJson,
                                                        sensorSizeGroup = photoSensorGroup,
                                                        scope = photoLumaScope,
                                                        updatedCurve = updatedCurve,
                                                    )
                                                    viewModel.setRawImagingTuningJson(patchedJson)
                                                    viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) { success ->
                                                        if (success) requestRawPreviewRefresh()
                                                    }
                                                },
                                            )
                                        }
                                        SliderSettingItem(
                                            title = stringResource(R.string.settings_chroma_noise_reduction),
                                            value = editChromaNoiseReduction,
                                            valueRange = DenoiseStrength.valueRange,
                                            resetValue = 0f,
                                            enabled = isPurchased || !editAiDenoiseEnabled,
                                            onValueChange = { viewModel.setChromaNoiseReduction(it) },
                                            onValueChangeFinished = {
                                                if (viewModel.hasAppliedAiDenoise()) {
                                                    if (!viewModel.requireEditPurchase()) return@SliderSettingItem
                                                    // Color noise is reduced before AI denoise: run AI denoise again.
                                                    if (isRaw) {
                                                        viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) { success ->
                                                            if (success) startAiDenoise()
                                                        }
                                                    } else {
                                                        startAiDenoise()
                                                    }
                                                } else if (isRaw) {
                                                    viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) { success ->
                                                        if (success) requestRawPreviewRefresh()
                                                    }
                                                } else {
                                                    viewModel.refreshPhotonDenoiseBase(currentEditSourcePhoto)
                                                }
                                            }
                                        )
                                    }
                                    EDIT_TAB_RAW -> {
                                        RawEditPanel(
                                            selectedDcpId = editRawDcpId,
                                            selectedCalibrationDcpId = editRawCalibrationDcpId,
                                            availableDcps = availableDcps,
                                            selectedBaselineLutId = editRawBaselineLutId,
                                            onSelectBaselineLut = { lutId ->
                                                viewModel.saveRawBaselineLutSelection(currentEditSourcePhoto, lutId) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onEditBaselineRecipe = { lutId ->
                                                baselineLutEditId = lutId
                                                showBaselineLutEditSheet = true
                                            },
                                            availableLuts = availableLuts,
                                            thumbnail = previewBitmap,
                                            rawExposureCompensation = editRawExposureCompensation,
                                            rawAdaptiveExposureMode = editRawToneMappingParameters.adaptiveExposureMode,
                                            rawAutoExposureEnabled = editRawAutoExposure,
                                            rawMeteringMode = editRawMeteringMode ?: MeteringMode.SYSTEM_DEFAULT,
                                            rawHighlightsAdjustment = editRawHighlightsAdjustment,
                                            rawShadowsAdjustment = editRawShadowsAdjustment,
                                            rawBlackPointCorrection = editRawBlackPointCorrection,
                                            rawWhitePointCorrection = editRawWhitePointCorrection,
                                            rawBlackLevelMode = editRawBlackLevelMode,
                                            rawCustomBlackLevel = editRawCustomBlackLevel,
                                            rawWhiteLevelMode = editRawWhiteLevelMode,
                                            rawCustomWhiteLevel = editRawCustomWhiteLevel,
                                            rawCfaCorrectionMode = editRawCfaCorrectionMode,
                                            rawRenderingEngine = editRawColorEngine,
                                            rawToneMappingParameters = editRawToneMappingParameters,
                                            spectralFilmSelection = editRawSpectralFilmStock?.let { stock ->
                                                SpectralFilmSelection(
                                                    id = stock,
                                                    tuning = editRawSpectralFilmTuning
                                                )
                                            },
                                            spectralFilmPrint = editRawSpectralFilmPrint,
                                            onSelectDcp = { dcpId ->
                                                viewModel.saveRawDcpSelection(currentEditSourcePhoto, dcpId) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onSelectCalibrationDcp = { calibrationDcpId ->
                                                viewModel.saveRawCalibrationDcpSelection(
                                                    currentEditSourcePhoto,
                                                    calibrationDcpId,
                                                ) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onImportDcp = { targetRole ->
                                                pendingImportDcpRole = targetRole
                                                rawDcpLauncher.launch(arrayOf("*/*"))
                                            },
                                            onDeleteDcp = { dcp ->
                                                val isDeletingSelectedDcp =
                                                    editRawDcpId == dcp.id || editRawCalibrationDcpId == dcp.id
                                                viewModel.deleteRawDcp(currentEditSourcePhoto, dcp.id) { success ->
                                                    Toast.makeText(
                                                        context,
                                                        if (success) R.string.raw_dcp_delete_success else R.string.raw_dcp_delete_failed,
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                    if (success && isDeletingSelectedDcp) {
                                                        requestRawPreviewRefresh()
                                                    }
                                                }
                                            },
                                            hncsFilmCurveMode = editRawHncsFilmCurveMode,
                                            onHncsFilmCurveModeChange = { mode ->
                                                viewModel.saveRawHncsFilmCurveMode(
                                                    currentEditSourcePhoto,
                                                    mode
                                                ) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawExposureCompensationChange = {
                                                viewModel.saveRawExposureCompensationValue(currentEditSourcePhoto, it)
                                            },
                                            onRawExposureCompensationReset = {
                                                viewModel.resetRawExposureCompensationValue(currentEditSourcePhoto) { success ->
                                                    if (success) requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawAdaptiveExposureModeChange = { mode ->
                                                val activeEmbeddedHasPgtm = embeddedDngProfileUiState.options
                                                    .firstOrNull { it.id == activeEmbeddedDngProfileId }
                                                    ?.hasProfileGainTableMap == true
                                                viewModel.selectRawAdaptiveExposureModeForEdit(
                                                    mode = mode,
                                                    activeEmbeddedHasPgtm = activeEmbeddedHasPgtm,
                                                )
                                                viewModel.persistCurrentRawEditMetadata(
                                                    currentEditSourcePhoto
                                                ) { success ->
                                                    if (success) {
                                                        requestRawPreviewRefresh(
                                                            forceRegeneratePhotonPgtm = mode.generatesProfileGainTableMap,
                                                        )
                                                    }
                                                }
                                            },
                                            onRawAutoExposureChange = { enabled ->
                                                viewModel.saveRawAutoExposureEnabled(
                                                    currentEditSourcePhoto,
                                                    enabled,
                                                ) { success ->
                                                    if (success) {
                                                        requestRawPreviewRefresh()
                                                    }
                                                }
                                            },
                                            onRawMeteringModeChange = { mode ->
                                                viewModel.saveRawMeteringMode(
                                                    currentEditSourcePhoto,
                                                    mode,
                                                ) { success ->
                                                    if (success) {
                                                        requestRawPreviewRefresh()
                                                    }
                                                }
                                            },
                                            onRawHighlightsAdjustmentChange = {
                                                viewModel.saveRawHighlightsAdjustmentValue(currentEditSourcePhoto, it)
                                            },
                                            onRawShadowsAdjustmentChange = {
                                                viewModel.saveRawShadowsAdjustmentValue(currentEditSourcePhoto, it)
                                            },
                                            onRawBlackPointCorrectionChange = {
                                                viewModel.saveRawBlackPointCorrectionValue(currentEditSourcePhoto, it)
                                            },
                                            onRawWhitePointCorrectionChange = {
                                                viewModel.saveRawWhitePointCorrectionValue(currentEditSourcePhoto, it)
                                            },
                                            onRawBlackLevelModeChange = {
                                                viewModel.saveRawBlackLevelMode(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawCustomBlackLevelChange = {
                                                viewModel.saveRawCustomBlackLevel(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawWhiteLevelModeChange = {
                                                viewModel.saveRawWhiteLevelMode(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawCustomWhiteLevelChange = {
                                                viewModel.saveRawCustomWhiteLevel(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawCfaCorrectionModeChange = {
                                                viewModel.saveRawCfaCorrectionMode(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawColorEngineChange = {
                                                viewModel.saveRawColorEngine(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onRawToneMappingParametersChange = { updated ->
                                                val monochromeLookChanged = updated.monochromeMode && (
                                                    updated.monochromeFilter != editRawToneMappingParameters.monochromeFilter ||
                                                        updated.monochromeToneStyle != editRawToneMappingParameters.monochromeToneStyle
                                                    )
                                                viewModel.saveRawToneMappingParameters(currentEditSourcePhoto, updated) {
                                                    if (monochromeLookChanged) {
                                                        requestRawPreviewRefresh()
                                                    }
                                                }
                                            },
                                            embeddedDngProfiles = embeddedDngProfileUiState.options,
                                            selectedEmbeddedDngProfileId = activeEmbeddedDngProfileId,
                                            onSelectEmbeddedDngProfile = { profile ->
                                                viewModel.selectRawEmbeddedDngProfileForEdit(
                                                    profileId = profile.id,
                                                    hasProfileGainTableMap =
                                                        profile.hasProfileGainTableMap,
                                                )
                                            },
                                            onSpectralFilmSelectionChange = {
                                                viewModel.saveRawSpectralFilmSelection(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onSpectralFilmPrintChange = {
                                                viewModel.saveRawSpectralFilmPrint(currentEditSourcePhoto, it) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            // The panel ends every Fotufilm change with onAdjustmentEnd, which persists it.
                                            fotufilmDocument = editRawFotufilmDocument,
                                            onFotufilmDocumentChange = { viewModel.editRawFotufilmDocument.value = it },
                                            onAdjustmentStart = { },
                                            onAdjustmentEnd = {
                                                viewModel.persistCurrentRawEditMetadata(currentEditSourcePhoto) {
                                                    requestRawPreviewRefresh()
                                                }
                                            },
                                            onOpenBaselineLutSheet = {
                                                showRawBaselineLutSelectorSheet = true
                                            },
                                            showAdaptiveExposureControl = true,
                                            showDngMetadataControls = true,
                                            contentMode = RawEditPanelContentMode.FULL,
                                            compactLayout = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        SwitchSettingItem(
                                            title = stringResource(R.string.settings_raw_lens_shading_correction),
                                            description = stringResource(R.string.settings_raw_lens_shading_correction_description),
                                            checked = editRawLensShadingCorrectionEnabled,
                                            onCheckedChange = { enabled ->
                                                viewModel.saveRawLensShadingCorrectionEnabled(
                                                    currentEditSourcePhoto,
                                                    enabled
                                                ) { success ->
                                                    if (success) requestRawPreviewRefresh()
                                                }
                                            }
                                        )
                                    }
                                    EDIT_TAB_CROP -> {
                                        if (!currentPhoto.isVideo) {
                                            // 裁剪编辑
                                            val availablePhotoAspectRatios by cameraViewModel.availablePhotoAspectRatios.collectAsState()
                                            CropEditPanel(
                                                selectedOption = editCropAspectOption,
                                                onOptionSelected = { viewModel.setCropAspectOption(it) },
                                                straightenDegrees = editStraightenDegrees,
                                                onStraightenDegreesChanged = {
                                                    viewModel.setStraightenDegrees(it)
                                                },
                                                isHorizontallyMirrored = editMirrorHorizontal,
                                                onRotate = {
                                                    cropPreviewBitmap = null
                                                    viewModel.rotateEditClockwise()
                                                },
                                                onMirrorHorizontal = {
                                                    cropPreviewBitmap = null
                                                    viewModel.toggleEditHorizontalMirror()
                                                },
                                                availableRatios = availablePhotoAspectRatios,
                                                imageWidth = cropPreviewBitmap?.width ?: 1,
                                                imageHeight = cropPreviewBitmap?.height ?: 1
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Box(modifier = Modifier.graphicsLayer { alpha = editHeaderAlpha }) {
                            EditPanelBottomDock(
                                showTopDivider = !areEditControlsHidden,
                                selectedTab = if (areEditControlsHidden) -1 else editTab,
                                supportsPresets = supportsPresets,
                                isVideo = currentPhoto.isVideo,
                                isRaw = isRaw,
                                hasPresetActive = hasPresetActive,
                                hasLookActive = hasLookActive,
                                hasAdjustmentActive = hasAdjustmentActive,
                                hasDetailActive = hasDetailActive,
                                hasCropActive = hasCropActive,
                                scrollState = editTabsScrollState,
                                onTabSelected = { tab ->
                                    userChangedEditTab = true
                                    if (!areEditControlsHidden && tab == editTab) {
                                        areEditControlsHidden = true
                                        return@EditPanelBottomDock
                                    }
                                    if (areEditControlsHidden) {
                                        areEditControlsHidden = false
                                    }
                                    if (tab == EDIT_TAB_CROP && editTab != EDIT_TAB_CROP) {
                                        cropPreviewBitmap = null
                                    }
                                    editTab = tab
                                    when (tab) {
                                        EDIT_TAB_PRESETS -> viewModel.setEditLookMode(LutSelectorMode.Presets)
                                        EDIT_TAB_LOOK -> viewModel.setEditLookMode(
                                            if (supportsFrames) lastLookSubMode else LutSelectorMode.Style
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
                if (isM3) {
                    val m3PanelShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                    Surface(
                        color = colorScheme.surfaceContainerLow.copy(alpha = editPanelBgAlpha),
                        contentColor = colorScheme.onSurface,
                        shape = m3PanelShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = EditPanelMaxHeight)
                            .onSizeChanged { editPanelHeightPx = it.height }
                    ) {
                        editPanelContent()
                    }
                } else {
                    LiquidGlassSurface(
                        backdrop = previewBackdrop,
                        cornerRadius = EditPanelCornerRadius,
                        openBottomEdge = true,
                        style = EditPanelGlassStyle,
                        backgroundAlpha = { editPanelBgAlpha },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = EditPanelMaxHeight)
                            .onSizeChanged { editPanelHeightPx = it.height }
                            .clip(EditPanelShape)
                    ) {
                        editPanelContent()
                    }
                }
            }

            if (showSavePresetSheet) {
                SavePresetSheet(
                    presets = visibleEditPresets,
                    activePresetId = activeEditPresetId,
                    onDismiss = { showSavePresetSheet = false },
                    onCreateNewPreset = {
                        cameraViewModel.draftPreset =
                            viewModel.createPresetFromCurrentEdit(
                                cameraViewModel.prepareCurrentSettingsPresetDraft(defaultPresetName)
                            )
                        onCreatePresetClick()
                    },
                    onUpdatePreset = { preset ->
                        val updatedPreset = viewModel.createPresetFromCurrentEdit(preset)
                        cameraViewModel.savePreset(updatedPreset, applyToCamera = false)
                        viewModel.setPreferredEditPresetId(updatedPreset.id)
                        Toast.makeText(
                            context,
                            context.getString(R.string.preset_updated_toast, presetDisplayName(context, preset)),
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                )
            }
        }
    }

    if (isCreativeLutEditSheetVisible) {
        val editingLutId = creativeLutEditId!!
        key(editingLutId) {
            LutEditBottomSheet(
                lutId = editingLutId,
                initialParams = creativeLutInitialParams,
                onParamsPreviewChange = { updatedParams ->
                    val previousParams = lastEditedCreativeLutParams
                        ?: creativeLutInitialParams
                        ?: ColorRecipeParams.DEFAULT
                    lastEditedCreativeLutParams = updatedParams
                    viewModel.applyEditedLutRecipe(
                        lutId = editingLutId,
                        previousParams = previousParams,
                        updatedParams = updatedParams
                    )
                },
                imageHistogram = imageHistogram,
                showEffects = true,
                containerColor = if (isM3) colorScheme.surfaceContainerLow else Color.Transparent,
                onSheetHeightChanged = { activeBottomSheetHeightPx = it },
                onScrubbingChange = { isCreativeLutSheetScrubbing = it },
                onDismiss = {
                    showCreativeLutEditSheet = false
                    creativeLutEditId = null
                    creativeLutInitialParams = null
                    lastEditedCreativeLutParams = null
                }
            )
        }
    }

    if (isBaselineLutEditSheetVisible) {
        LutEditBottomSheet(
            lutId = baselineLutEditId!!,
            editorTarget = LutEditorTarget.BASELINE_RAW,
            imageHistogram = imageHistogram,
            onSheetHeightChanged = { activeBottomSheetHeightPx = it },
            onDismiss = {
                showBaselineLutEditSheet = false
                showRawBaselineLutSelectorSheet = true
            }
        )
    }

    if (showRawBaselineLutSelectorSheet) {
        RawBaselineColorCorrectionBottomSheet(
            selectedLutId = editRawBaselineLutId,
            availableLuts = availableLuts,
            thumbnail = thumbnailBitmap,
            onSelectLut = { lutId ->
                viewModel.saveRawBaselineLutSelection(currentEditSourcePhoto, lutId)
            },
            onEditRecipe = { lutId ->
                baselineLutEditId = lutId
                showRawBaselineLutSelectorSheet = false
                showBaselineLutEditSheet = true
            },
            onSheetHeightChanged = { activeBottomSheetHeightPx = it },
            onDismiss = {
                showRawBaselineLutSelectorSheet = false
            }
        )
    }

    if (showPaymentDialog) {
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

    // AI color match: download the model first if needed, then run once it is Ready.
    LaunchedEffect(isPurchased, pendingColorMatchReference, colorFmModelState) {
        val reference = pendingColorMatchReference ?: return@LaunchedEffect
        if (!isPurchased) {
            pendingColorMatchReference = null
            return@LaunchedEffect
        }
        if (colorFmModelState !is HfModelState.Ready) return@LaunchedEffect
        pendingColorMatchReference = null
        val photo = editSourcePhoto ?: return@LaunchedEffect
        viewModel.applyAiColorMatch(photo, reference) { success ->
            if (!success) {
                Toast.makeText(context, R.string.ai_color_match_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (isPurchased && pendingColorMatchReference != null && colorFmModelState !is HfModelState.Ready) {
        var colorFmModelSource by remember { mutableStateOf(HfModelSource.preferred(context)) }
        HfModelDownloadDialog(
            title = stringResource(R.string.ai_color_match_model_title),
            description = stringResource(R.string.ai_color_match_model_description),
            state = colorFmModelState,
            source = colorFmModelSource,
            onSourceChange = { colorFmModelSource = it },
            onDownload = { ColorFmModelManager.download(context, colorFmModelSource) },
            onDismiss = { pendingColorMatchReference = null }
        )
    }
    presetActionSheetTarget?.let { targetPreset ->
        val presetName = presetDisplayName(targetPreset)
        PresetActionSheet(
            preset = targetPreset,
            onDismiss = { presetActionSheetTarget = null },
            onUpdateWithCurrent = { preset ->
                val updatedPreset = viewModel.createPresetFromCurrentEdit(preset)
                cameraViewModel.savePreset(updatedPreset, applyToCamera = false)
                viewModel.setPreferredEditPresetId(updatedPreset.id)
                Toast.makeText(
                    context,
                    context.getString(R.string.preset_updated_toast, presetName),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onEditPreset = onEditPresetClick,
            onManagePresets = onPresetManagementClick,
        )
    }
    colorMatchReferenceToDelete?.let { reference ->
        AlertDialog(
            onDismissRequest = { colorMatchReferenceToDelete = null },
            title = { Text(stringResource(R.string.ai_color_match_delete_reference_title)) },
            text = { Text(stringResource(R.string.ai_color_match_delete_reference_message)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteColorMatchReference(reference.id)
                    colorMatchReferenceToDelete = null
                }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { colorMatchReferenceToDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
    if (isAiColorMatching) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.ai_color_match_action)) },
            text = {
                Column {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.ai_color_match_progress))
                }
            },
            confirmButton = {}
        )
    }

    if (isPurchased && pendingAiDenoise) {
        var aiDenoiseModelSource by remember { mutableStateOf(HfModelSource.preferred(context)) }
        HfModelDownloadDialog(
            title = stringResource(R.string.ai_denoise_model_title),
            description = stringResource(R.string.ai_denoise_model_description),
            state = aiDenoiseModelState,
            source = aiDenoiseModelSource,
            onSourceChange = { aiDenoiseModelSource = it },
            onDownload = { AiDenoiseModelManager.download(context, aiDenoiseModelSource) },
            onDismiss = {
                pendingAiDenoise = false
                viewModel.revertAiDenoiseEnabled()
            }
        )
    }

    val modelImportUri = depthModelImportUri
    if (isPurchased && modelImportUri != null && currentPhoto.id == depthImportPhotoId &&
        currentEditSourcePhoto.id == depthImportSourceId
    ) {
        val photoId = depthImportPhotoId
        val sourceId = depthImportSourceId
        DepthModelImportDialog(
            uri = modelImportUri,
            onDismiss = { depthModelImportUri = null },
            onImported = { model ->
                depthModelImportUri = null
                val activePhoto = viewModel.currentPhotos.value.getOrNull(viewModel.currentPhotoIndex)
                val activeSource = activePhoto?.relatedPhoto ?: activePhoto
                if (activePhoto?.id == photoId && activeSource?.id == sourceId && viewModel.isPurchased.value) {
                    pendingDepthModel = null
                    applyDepthModel(model, apertureToEnable = null)
                }
            },
        )
    }

    depthModelToDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { if (!deletingDepthModel) depthModelToDelete = null },
            title = { Text(stringResource(R.string.depth_model_delete_title, model.displayName)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(model.outputType.labelResId), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.depth_model_delete_message))
                    if (deletingDepthModel) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !deletingDepthModel && !isSaving,
                    onClick = {
                        if (deletingDepthModel || isSaving) return@TextButton
                        deletingDepthModel = true
                        scope.launch {
                            try {
                                DepthModelManager.deleteImportedModel(context, model)
                                depthModelToDelete = null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                PLog.w("GalleryEditScreen", "Could not delete imported depth model $model", e)
                                Toast.makeText(context, R.string.depth_model_delete_failed, Toast.LENGTH_SHORT).show()
                            } finally {
                                deletingDepthModel = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(enabled = !deletingDepthModel, onClick = { depthModelToDelete = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    val depthRequest = pendingDepthModel
    if (depthRequest != null) {
        val requestedModelState by remember(context.applicationContext, depthRequest.model) {
            DepthModelManager.observe(context, depthRequest.model)
        }.collectAsState()
        LaunchedEffect(depthRequest, requestedModelState, isPurchased) {
            if (pendingDepthModel != depthRequest) return@LaunchedEffect
            val activePhoto = viewModel.currentPhotos.value.getOrNull(viewModel.currentPhotoIndex)
            val activeSource = activePhoto?.relatedPhoto ?: activePhoto
            if (activePhoto?.id != depthRequest.photoId || activeSource?.id != depthRequest.sourcePhotoId ||
                !isPurchased
            ) {
                pendingDepthModel = null
                return@LaunchedEffect
            }
            if (requestedModelState is DepthModelDownloadState.Ready) {
                pendingDepthModel = null
                applyDepthModel(depthRequest.model, depthRequest.apertureToEnable)
            }
        }
        if (isPurchased) {
            var depthModelSource by remember(context.applicationContext, depthRequest.model) {
                mutableStateOf(HfModelSource.preferred(context))
            }
            DepthModelDownloadDialog(
                source = depthModelSource,
                onSourceChange = { depthModelSource = it },
                state = requestedModelState,
                onDownload = { DepthModelManager.download(context, depthModelSource, depthRequest.model) },
                onDismiss = { if (pendingDepthModel == depthRequest) pendingDepthModel = null },
                model = depthRequest.model,
            )
        }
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

@Composable
private fun DepthModelSelector(
    selectedModel: DepthModel,
    models: List<DepthModel>,
    onModelSelected: (DepthModel) -> Unit,
    onDeleteModel: (DepthModel.Imported) -> Unit,
    onImport: () -> Unit,
    enabled: Boolean,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(
            text = stringResource(R.string.depth_model_download_title),
            color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.72f),
            style = if (isM3) MaterialTheme.typography.labelLarge else LocalTextStyle.current.copy(fontSize = 13.sp),
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = depthModelDisplayName(selectedModel),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = if (isM3) colorScheme.surfaceContainerHigh else MenuDefaults.containerColor
            ) {
                models.forEach { model ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    depthModelDisplayName(model),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (model is DepthModel.Imported) {
                                    Text(
                                        text = stringResource(model.outputType.labelResId),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        },
                        onClick = {
                            expanded = false
                            onModelSelected(model)
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (model == selectedModel) Icon(Icons.Default.Check, contentDescription = null)
                                if (model is DepthModel.Imported) {
                                    IconButton(
                                        enabled = enabled,
                                        onClick = {
                                            expanded = false
                                            onDeleteModel(model)
                                        },
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = stringResource(R.string.depth_model_delete_title, model.displayName),
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.depth_model_import_action)) },
                    onClick = {
                        expanded = false
                        onImport()
                    },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                )
            }
        }
    }
}

@Composable
private fun BokehStyleSelector(
    selectedStyle: BokehStyle,
    onStyleSelected: (BokehStyle) -> Unit,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Text(
            text = stringResource(R.string.gallery_bokeh_style_title),
            color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.72f),
            style = if (isM3) MaterialTheme.typography.labelLarge else LocalTextStyle.current.copy(fontSize = 13.sp),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BokehStyle.entries.forEach { style ->
                BokehStyleButton(
                    style = style,
                    selected = selectedStyle == style,
                    onClick = { onStyleSelected(style) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun BokehStyleButton(
    style: BokehStyle,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (isM3) 14.dp else 10.dp)
    val previewResource = when (style) {
        BokehStyle.DEFAULT -> R.drawable.bokeh_style_swirl_preview
        BokehStyle.NATURAL -> R.drawable.bokeh_style_natural_preview
        BokehStyle.BUBBLE -> R.drawable.bokeh_style_bubble_preview
    }
    val labelResource = when (style) {
        BokehStyle.DEFAULT -> R.string.gallery_bokeh_style_default
        BokehStyle.NATURAL -> R.string.gallery_bokeh_style_natural
        BokehStyle.BUBBLE -> R.string.gallery_bokeh_style_bubble
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(
                if (isM3) {
                    if (selected) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh
                } else {
                    Color(0xFF121212)
                }
            )
            .then(
                if (isM3) {
                    if (selected) Modifier.border(2.dp, colorScheme.primary, shape) else Modifier
                } else {
                    Modifier.border(
                        width = if (selected) 3.dp else 1.dp,
                        color = if (selected) AccentColor else Color.White.copy(alpha = 0.22f),
                        shape = shape,
                    )
                }
            )
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(if (isM3) 6.dp else 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(previewResource),
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(if (isM3) 10.dp else 7.dp)),
            contentScale = ContentScale.Crop,
        )
        Text(
            text = stringResource(labelResource),
            color = if (isM3) {
                if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurface
            } else {
                Color.White
            },
            style = if (isM3) {
                MaterialTheme.typography.labelMedium
            } else {
                LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium)
            },
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
}

@Composable
private fun CompactToggleChip(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    if (isM3) {
        FilterChip(
            selected = checked,
            onClick = { onCheckedChange(!checked) },
            label = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1
                )
            },
            leadingIcon = if (checked) {
                {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else null,
            colors = FilterChipDefaults.filterChipColors(
                containerColor = colorScheme.surfaceContainerHigh,
                labelColor = colorScheme.onSurfaceVariant,
                selectedContainerColor = colorScheme.secondaryContainer,
                selectedLabelColor = colorScheme.onSecondaryContainer,
                selectedLeadingIconColor = colorScheme.onSecondaryContainer
            ),
            border = null,
            shape = CircleShape,
            modifier = modifier.height(32.dp)
        )
        return
    }
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 12.dp else 2.dp,
        label = "compactToggleThumb"
    )
    Row(
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (checked) AccentColor.copy(alpha = 0.18f)
                else Color.White.copy(alpha = 0.1f)
            )
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            color = if (checked) AccentColor else Color.White.copy(alpha = 0.72f),
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .size(width = 24.dp, height = 14.dp)
                .clip(CircleShape)
                .background(
                    if (checked) AccentColor
                    else Color.White.copy(alpha = 0.18f)
                )
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset, y = 2.dp)
                    .size(10.dp)
                    .background(
                        if (checked) OnAccentColor else Color.White.copy(alpha = 0.78f),
                        CircleShape
                    )
            )
        }
    }
}

@Composable
private fun EditLookModeBar(
    selectedMode: LutSelectorMode,
    isM3: Boolean,
    onModeSelected: (LutSelectorMode) -> Unit,
    trailingActions: @Composable RowScope.() -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val segmentShape = if (isM3) CircleShape else RoundedCornerShape(10.dp)
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .horizontalScroll(rememberScrollState())
                    .clip(segmentShape)
                    .background(
                        if (isM3) colorScheme.surfaceContainerHigh else Color.White.copy(alpha = 0.06f)
                    )
                    .border(
                        width = 1.dp,
                        color = if (isM3) colorScheme.outlineVariant.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.10f),
                        shape = segmentShape,
                    )
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EditLookModePill(
                    label = stringResource(R.string.filter),
                    selected = selectedMode == LutSelectorMode.Style,
                    isM3 = isM3,
                    onClick = { onModeSelected(LutSelectorMode.Style) },
                )
                EditLookModePill(
                    label = stringResource(R.string.frame),
                    selected = selectedMode == LutSelectorMode.Frame,
                    isM3 = isM3,
                    onClick = { onModeSelected(LutSelectorMode.Frame) },
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = trailingActions,
        )
    }
}

@Composable
private fun EditLookModePill(
    label: String,
    selected: Boolean,
    isM3: Boolean,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val pillShape = if (isM3) CircleShape else RoundedCornerShape(8.dp)
    val bgColor = when {
        selected && isM3 -> colorScheme.secondaryContainer
        selected -> Color(0xFF282E36)
        else -> Color.Transparent
    }
    val textColor = when {
        selected && isM3 -> colorScheme.onSecondaryContainer
        selected -> AccentColor
        isM3 -> colorScheme.onSurfaceVariant
        else -> Color.White.copy(alpha = 0.72f)
    }
    val borderColor = if (selected && !isM3) AccentColor.copy(alpha = 0.35f) else Color.Transparent

    Box(
        modifier = Modifier
            .clip(pillShape)
            .background(bgColor, pillShape)
            .border(1.dp, borderColor, pillShape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun EditLookActionIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    emphasized: Boolean,
    isM3: Boolean,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val bgColor = when {
        isM3 && emphasized -> colorScheme.primaryContainer.copy(alpha = 0.7f)
        isM3 -> colorScheme.surfaceContainerHigh
        emphasized -> AccentColor.copy(alpha = 0.16f)
        else -> Color.White.copy(alpha = 0.08f)
    }
    val tint = when {
        isM3 && emphasized -> colorScheme.onPrimaryContainer
        isM3 -> colorScheme.onSurfaceVariant
        emphasized -> AccentColor
        else -> Color.White.copy(alpha = 0.88f)
    }
    Box(
        modifier = Modifier
            .requiredSize(30.dp)
            .clip(CircleShape)
            .background(bgColor, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun EditLookActionChipButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isM3: Boolean,
    onClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .height(30.dp)
            .clip(CircleShape)
            .background(
                if (isM3) colorScheme.surfaceContainerHigh else Color.White.copy(alpha = 0.10f)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isM3) colorScheme.primary else AccentColor,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = if (isM3) colorScheme.onSurface else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private enum class EditPanelTabIcon {
    PRESETS,
    LOOK,
    ADJUSTMENTS,
    DETAIL,
    RAW,
    CROP,
}

private data class EditPanelTabSpec(
    val tabId: Int,
    val titleRes: Int,
    val icon: EditPanelTabIcon,
    val isActive: Boolean,
)

@Composable
private fun EditPanelBottomDock(
    showTopDivider: Boolean,
    selectedTab: Int,
    supportsPresets: Boolean,
    isVideo: Boolean,
    isRaw: Boolean,
    hasPresetActive: Boolean,
    hasLookActive: Boolean,
    hasAdjustmentActive: Boolean,
    hasDetailActive: Boolean,
    hasCropActive: Boolean,
    scrollState: ScrollState,
    onTabSelected: (Int) -> Unit,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceAtLeast(1f)
    val dockLabelStyle = TextStyle(
        fontSize = 9.5.sp,
        lineHeight = 11.5.sp,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
    )
    val dividerColor = if (isM3) colorScheme.outlineVariant.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f)

    val tabs = buildList {
        if (supportsPresets) {
            add(EditPanelTabSpec(EDIT_TAB_PRESETS, R.string.preset_title, EditPanelTabIcon.PRESETS, hasPresetActive))
        }
        add(EditPanelTabSpec(EDIT_TAB_LOOK, R.string.edit_tab_look, EditPanelTabIcon.LOOK, hasLookActive))
        add(EditPanelTabSpec(EDIT_TAB_ADJUSTMENTS, R.string.edit, EditPanelTabIcon.ADJUSTMENTS, hasAdjustmentActive))
        add(EditPanelTabSpec(EDIT_TAB_DETAIL, R.string.recipe_tab_post, EditPanelTabIcon.DETAIL, hasDetailActive))
        if (isRaw) {
            add(EditPanelTabSpec(EDIT_TAB_RAW, R.string.gallery_raw_badge, EditPanelTabIcon.RAW, false))
        }
        if (!isVideo) {
            add(EditPanelTabSpec(EDIT_TAB_CROP, R.string.crop, EditPanelTabIcon.CROP, hasCropActive))
        }
    }

    val fadeEdgeColor = if (isM3) {
        colorScheme.surfaceContainerLow.copy(alpha = 0.92f)
    } else {
        Color.Black.copy(alpha = 0.65f)
    }
    val arrowTint = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.72f)

    Column(modifier = Modifier.fillMaxWidth()) {
        if (showTopDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .height(0.5.dp)
                    .background(dividerColor)
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 10.dp,
                    end = 10.dp,
                    top = if (showTopDivider) 6.dp else 8.dp,
                )
                .heightIn(min = 44.dp),
            contentAlignment = Alignment.Center,
        ) {
            val minFitSlotWidth = 42.dp * fontScale
            val fitAllOnScreen = tabs.isNotEmpty() && (maxWidth / tabs.size) >= minFitSlotWidth

            if (fitAllOnScreen) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { spec ->
                        EditPanelDockTabItem(
                            title = stringResource(spec.titleRes),
                            icon = spec.icon,
                            isSelected = selectedTab == spec.tabId,
                            isActive = spec.isActive,
                            isM3 = isM3,
                            labelStyle = dockLabelStyle,
                            horizontalPadding = 1.dp,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTabSelected(spec.tabId)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(end = if (scrollState.canScrollForward) 12.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { spec ->
                        EditPanelDockTabItem(
                            title = stringResource(spec.titleRes),
                            icon = spec.icon,
                            isSelected = selectedTab == spec.tabId,
                            isActive = spec.isActive,
                            isM3 = isM3,
                            labelStyle = dockLabelStyle,
                            horizontalPadding = 4.dp,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTabSelected(spec.tabId)
                            },
                            modifier = Modifier.widthIn(min = 44.dp),
                        )
                    }
                }
                if (scrollState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(16.dp)
                            .height(40.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, fadeEdgeColor)
                                )
                            ),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Text(
                            text = "›",
                            color = arrowTint,
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 13.sp,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                            ),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(end = 1.dp),
                        )
                    }
                }
                if (scrollState.canScrollBackward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(14.dp)
                            .height(40.dp)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(fadeEdgeColor, Color.Transparent)
                                )
                            ),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = "‹",
                            color = arrowTint,
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 13.sp,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                            ),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(start = 1.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 编辑页功能切换标签项（与色彩配方底部工具坞统一视觉语言）
 */
@Composable
private fun EditPanelDockTabItem(
    title: String,
    icon: EditPanelTabIcon,
    isSelected: Boolean,
    isActive: Boolean,
    isM3: Boolean,
    labelStyle: TextStyle,
    horizontalPadding: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val selectedBg = if (isM3) {
        colorScheme.secondaryContainer.copy(alpha = 0.85f)
    } else {
        Color.White.copy(alpha = 0.12f)
    }
    val iconTint = when {
        isSelected -> AccentColor
        isActive -> if (isM3) colorScheme.onSurface.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.9f)
        else -> if (isM3) colorScheme.onSurfaceVariant.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.5f)
    }
    val textColor = when {
        isSelected -> if (isM3) colorScheme.onSecondaryContainer else Color.White
        isActive -> if (isM3) colorScheme.onSurface.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.78f)
        else -> if (isM3) colorScheme.onSurfaceVariant.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.48f)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (isSelected) selectedBg else Color.Transparent)
            .selectable(
                selected = isSelected,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = horizontalPadding, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            EditPanelTabVectorIcon(
                icon = icon,
                tint = iconTint,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                color = textColor,
                style = labelStyle,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (isActive) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 2.dp, end = 2.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(AccentColor)
            )
        }
    }
}

/**
 * 编辑页功能切换矢量图标（与色彩配方工具坞统一的 1.4dp 无反相机仪器风线宽）
 */
@Composable
private fun EditPanelTabVectorIcon(
    icon: EditPanelTabIcon,
    tint: Color,
    modifier: Modifier = Modifier.size(16.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.4.dp.toPx()
        val strokeStyle = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (icon) {
            EditPanelTabIcon.PRESETS -> {
                val r = 2.dp.toPx()
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.56f, h * 0.56f),
                    cornerRadius = CornerRadius(r, r),
                    style = strokeStyle,
                )
                drawCircle(
                    color = tint,
                    radius = 1.45.dp.toPx(),
                    center = Offset(w * 0.42f, h * 0.42f),
                )
                val backPath = Path().apply {
                    moveTo(w * 0.36f, h * 0.86f)
                    lineTo(w * 0.78f, h * 0.86f)
                    quadraticTo(w * 0.86f, h * 0.86f, w * 0.86f, h * 0.78f)
                    lineTo(w * 0.86f, h * 0.36f)
                }
                drawPath(backPath, color = tint.copy(alpha = 0.72f), style = strokeStyle)
            }

            EditPanelTabIcon.LOOK -> {
                val r = w * 0.27f
                drawCircle(
                    color = tint,
                    radius = r,
                    center = Offset(w * 0.40f, h * 0.45f),
                    style = strokeStyle,
                )
                drawCircle(
                    color = tint,
                    radius = r,
                    center = Offset(w * 0.61f, h * 0.57f),
                    style = strokeStyle,
                )
            }

            EditPanelTabIcon.ADJUSTMENTS -> {
                val pad = w * 0.12f
                listOf(0.26f to 0.34f, 0.50f to 0.68f, 0.74f to 0.46f).forEach { (yRatio, xRatio) ->
                    val y = h * yRatio
                    drawLine(tint, Offset(pad, y), Offset(w - pad, y), stroke, StrokeCap.Round)
                    val cx = pad + (w - pad * 2f) * xRatio
                    drawCircle(tint, radius = 2.0.dp.toPx(), center = Offset(cx, y))
                }
            }

            EditPanelTabIcon.DETAIL -> {
                val diamond = Path().apply {
                    moveTo(w * 0.50f, h * 0.13f)
                    lineTo(w * 0.87f, h * 0.50f)
                    lineTo(w * 0.50f, h * 0.87f)
                    lineTo(w * 0.13f, h * 0.50f)
                    close()
                }
                drawPath(diamond, color = tint, style = strokeStyle)
                drawCircle(
                    color = tint,
                    radius = 1.75.dp.toPx(),
                    center = Offset(w * 0.50f, h * 0.50f),
                )
            }

            EditPanelTabIcon.RAW -> {
                val pad = w * 0.14f
                val boxSize = w - pad * 2f
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(pad, pad),
                    size = Size(boxSize, boxSize),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = strokeStyle,
                )
                val dotR = 1.25.dp.toPx()
                drawCircle(tint, radius = dotR, center = Offset(w * 0.38f, h * 0.38f))
                drawCircle(tint.copy(alpha = 0.6f), radius = dotR, center = Offset(w * 0.62f, h * 0.38f))
                drawCircle(tint.copy(alpha = 0.6f), radius = dotR, center = Offset(w * 0.38f, h * 0.62f))
                drawCircle(tint, radius = dotR, center = Offset(w * 0.62f, h * 0.62f))
            }

            EditPanelTabIcon.CROP -> {
                val topLeftL = Path().apply {
                    moveTo(w * 0.28f, h * 0.13f)
                    lineTo(w * 0.28f, h * 0.72f)
                    lineTo(w * 0.87f, h * 0.72f)
                }
                val bottomRightL = Path().apply {
                    moveTo(w * 0.13f, h * 0.28f)
                    lineTo(w * 0.72f, h * 0.28f)
                    lineTo(w * 0.72f, h * 0.87f)
                }
                drawPath(topLeftL, color = tint, style = strokeStyle)
                drawPath(bottomRightL, color = tint, style = strokeStyle)
            }
        }
    }
}

/**
 * LUT 选项
 */
@Composable
private fun FrameOption(
    name: String,
    previewBitmap: Bitmap? = null,
    isSelected: Boolean,
    isVip: Boolean = false,
    isCustom: Boolean = false,  // 添加自定义标识参数
    isEditable: Boolean = false,
    onClick: () -> Unit
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(if (isM3) 12.dp else 8.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(cardShape)
                .background(
                    if (isM3) {
                        if (isSelected) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh
                    } else {
                        if (isSelected) AccentColor.copy(alpha = 0.3f)
                        else Color.White.copy(alpha = 0.1f)
                    }
                )
                .then(
                    if (isSelected) {
                        Modifier.border(
                            2.dp,
                            if (isM3) colorScheme.primary else AccentColor,
                            cardShape
                        )
                    } else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = name.take(2).uppercase(),
                    color = if (isM3) {
                        if (isSelected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant
                    } else {
                        if (isSelected) AccentColor else Color.White.copy(alpha = 0.7f)
                    },
                    style = if (isM3) MaterialTheme.typography.titleMedium else LocalTextStyle.current.copy(fontSize = 16.sp)
                )
            }

            if (isSelected && isEditable) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.3f)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .background(
                                if (isM3) colorScheme.primaryContainer else Color.White.copy(alpha = 0.2f),
                                CircleShape
                            )
                            .then(
                                if (isM3) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = stringResource(R.string.edit),
                            tint = if (isM3) colorScheme.onPrimaryContainer else Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            if (showVipBadges && isVip) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .background(
                            color = if (isM3) colorScheme.tertiaryContainer else PremiumGold,
                            shape = RoundedCornerShape(bottomStart = 6.dp)
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.billing_vip_tag),
                        color = if (isM3) colorScheme.onTertiaryContainer else Color.Black,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 8.sp
                    )
                }
            }

            // 自定义标识
            if (isCustom) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .background(
                            color = if (isM3) colorScheme.secondaryContainer else Color(0xFF4CAF50),
                            shape = RoundedCornerShape(bottomEnd = 6.dp)
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.custom_tag),
                        color = if (isM3) colorScheme.onSecondaryContainer else Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 8.sp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = name,
            color = if (isM3) {
                if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant
            } else {
                if (isSelected) AccentColor else Color.White.copy(alpha = 0.7f)
            },
            style = if (isM3) MaterialTheme.typography.labelSmall else LocalTextStyle.current.copy(fontSize = 11.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}


/**
 * 用于编辑界面的可缩放图片组件
 * 使用 Telephoto 库支持大尺寸图片查看和缩放
 */
@OptIn(me.saket.telephoto.ExperimentalTelephotoApi::class)
@Composable
private fun ZoomableEditImage(
    previewBitmap: Bitmap?,
    stableMaxEdge: Int,
    initialZoomSnapshot: GalleryViewModel.DetailZoomSnapshot?,
    viewportSize: IntSize,
    allowZoomOutBelowFit: Boolean,
    contentDescription: String,
    onZoomChange: (Float) -> Unit,
    onContentBoundsChange: (PreviewViewportBounds?) -> Unit,
    modifier: Modifier = Modifier
) {
    val effectiveMaxEdge = stableMaxEdge.takeIf { it > 0 }
        ?: previewBitmap?.let { max(it.width, it.height) }
        ?: 0
    val maxZoom = if (effectiveMaxEdge > 0) (effectiveMaxEdge / 500f).coerceAtLeast(1f) else 1f
    val zoomSpec = remember(maxZoom, allowZoomOutBelowFit) {
        DynamicZoomSpec { inputs ->
            val fitScale = minOf(
                inputs.paddedViewportBounds.width / inputs.unscaledContentSize.width,
                inputs.paddedViewportBounds.height / inputs.unscaledContentSize.height,
            ).coerceAtLeast(0.001f)
            ZoomSpec(
                maxZoomFactor = fitScale * maxZoom,
                minZoomFactor = if (allowZoomOutBelowFit) EDIT_PREVIEW_MIN_ZOOM else 1f,
            )
        }
    }
    val zoomState = rememberZoomableState(
        zoomSpec = zoomSpec,
        autoApplyTransformations = false,
    )
    zoomState.contentScale = ContentScale.Fit
    zoomState.contentAlignment = Alignment.Center

    val imageBitmap = remember(previewBitmap) {
        previewBitmap?.takeUnless { it.isRecycled }?.asImageBitmap()
    }
    if (imageBitmap != null) {
        // 统一归一化手势内容坐标系，确保预览位图更新时 Telephoto baseZoom 与位置严格稳定
        val contentSize = remember(imageBitmap.width, imageBitmap.height) {
            val scale = EDIT_CONTENT_LONG_EDGE / maxOf(imageBitmap.width, imageBitmap.height)
            androidx.compose.ui.geometry.Size(
                imageBitmap.width * scale,
                imageBitmap.height * scale,
            )
        }
        zoomState.setContentLocation(ZoomableContentLocation.unscaledAndTopLeftAligned(contentSize))
    } else {
        zoomState.setContentLocation(ZoomableContentLocation.Unspecified)
    }

    val currentOnZoomChange by rememberUpdatedState(onZoomChange)
    val currentOnContentBoundsChange by rememberUpdatedState(onContentBoundsChange)
    var appliedInitialZoom by remember(initialZoomSnapshot) { mutableStateOf(false) }

    LaunchedEffect(zoomState) {
        snapshotFlow {
            val transformation = zoomState.contentTransformation
            val vpSize = zoomState.coordinateSystem.viewportSize
            if (transformation.isSpecified && vpSize.width > 0f && vpSize.height > 0f) {
                transformation.scaleMetadata.userZoom to PreviewViewportBounds(
                    contentBounds = zoomState.detailImageBounds(),
                    viewportSize = vpSize,
                )
            } else {
                1f to null
            }
        }.collect { (zoom, bounds) ->
            currentOnZoomChange(zoom)
            currentOnContentBoundsChange(bounds)
        }
    }

    LaunchedEffect(zoomState, initialZoomSnapshot, viewportSize) {
        val target = initialZoomSnapshot ?: return@LaunchedEffect
        if (appliedInitialZoom || target.userZoom <= 1.01f) return@LaunchedEffect
        if (viewportSize.width <= 0 || viewportSize.height <= 0) return@LaunchedEffect
        val transformation = zoomState.awaitContentTransformation()
        val fitScale = transformation.scaleMetadata.initialScale.scaleX
        val maxAllowedFactor = zoomState.zoomSpec.maximum.factor.coerceAtLeast(fitScale)
        val targetFactor = (fitScale * target.userZoom).coerceIn(fitScale, maxAllowedFactor)
        zoomState.zoomTo(zoomFactor = targetFactor, animationSpec = snap())
        val zoomedBounds = zoomState.detailImageBounds()
        if (zoomedBounds.width > 1f && zoomedBounds.height > 1f) {
            val focusX = zoomedBounds.left + zoomedBounds.width * target.focusNormalizedX
            val focusY = zoomedBounds.top + zoomedBounds.height * target.focusNormalizedY
            val delta = androidx.compose.ui.geometry.Offset(
                x = viewportSize.width * 0.5f - focusX,
                y = viewportSize.height * 0.5f - focusY,
            )
            if (abs(delta.x) > 0.5f || abs(delta.y) > 0.5f) {
                zoomState.panBy(offset = delta, animationSpec = snap())
            }
        }
        appliedInitialZoom = true
    }

    LaunchedEffect(zoomState, allowZoomOutBelowFit) {
        if (!allowZoomOutBelowFit) {
            val scale = zoomState.awaitContentTransformation().scaleMetadata
            if (scale.userZoom < 1f) {
                zoomState.zoomTo(scale.initialScale.scaleX, animationSpec = snap())
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zoomable(
                    state = zoomState,
                    onDoubleClick = EditPreviewDoubleClick,
                )
                .semantics {
                    this.contentDescription = contentDescription
                    role = Role.Image
                }
                .drawBehind {
                    val bitmap = imageBitmap ?: return@drawBehind
                    val bounds = zoomState.detailImageBounds()
                    if (bounds.isEmpty) return@drawBehind
                    withTransform({
                        translate(bounds.left, bounds.top)
                        scale(
                            scaleX = bounds.width / bitmap.width,
                            scaleY = bounds.height / bitmap.height,
                            pivot = androidx.compose.ui.geometry.Offset.Zero,
                        )
                    }) {
                        drawImage(bitmap)
                    }
                }
        )
    }
}

private suspend fun ZoomableState.awaitContentTransformation(): ZoomableContentTransformation =
    snapshotFlow { contentTransformation }.first { it.isSpecified }

private val EditPreviewDoubleClick = DoubleClickToZoomListener { state, centroid ->
    val transformation = state.contentTransformation
    if (transformation.isSpecified) {
        val scale = transformation.scaleMetadata
        val fitScale = scale.initialScale.scaleX
        val zoomedScale = minOf(
            fitScale * EDIT_PREVIEW_DOUBLE_TAP_ZOOM,
            state.zoomSpec.maximum.factor,
        ).coerceAtLeast(fitScale)
        if (scale.userZoom < 1f || transformation.scale.scaleX >= zoomedScale - 0.05f * fitScale) {
            state.zoomTo(fitScale)
        } else {
            state.zoomTo(zoomedScale, centroid)
        }
    }
}


@Composable
private fun <T> SegmentedControl(
    title: String,
    items: List<T>,
    selectedItem: T,
    onItemSelected: (T) -> Unit,
    itemLabel: @Composable (T) -> String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            color = Color.White.copy(alpha = 0.6f),
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 4.dp)
        ) {
            items(items) { item ->
                val isSelected = item == selectedItem
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) Color.White.copy(alpha = 0.2f) else Color.Transparent)
                        .border(
                            1.dp,
                            if (isSelected) Color.White else Color.White.copy(alpha = 0.1f),
                            RoundedCornerShape(16.dp)
                        )
                        .clickable { onItemSelected(item) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = itemLabel(item),
                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoEditPlayer(
    photo: MediaData,
    lutConfig: LutConfig?,
    recipeParams: ColorRecipeParams?,
    updateLook: Boolean,
    sourceLogProfile: VideoLogProfile,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val mediaUri = remember(photo.id, photo.uri, photo.sourceUri) {
        photo.sourceUri ?: photo.uri
    }
    
    PLog.d("VideoEditPlayer", "VideoEditPlayer composable recomposing/initializing. photoId: ${photo.id}, mediaUri: $mediaUri")

    var isPlayerActive by remember(photo.id, mediaUri, sourceLogProfile) { mutableStateOf(false) }
    LaunchedEffect(photo.id, mediaUri, sourceLogProfile, updateLook) {
        if (isPlayerActive || !updateLook) return@LaunchedEffect
        delay(150) // Wait for the transitions to complete and EGL context release
        isPlayerActive = true
    }

    val videoLutEffect = remember(photo.id, mediaUri, sourceLogProfile, isPlayerActive) {
        if (!isPlayerActive) return@remember null
        PLog.d("VideoEditPlayer", "Instantiating new VideoLutEffect.")
        VideoLutEffect(lutConfig, recipeParams, sourceLogProfile)
    }
    
    val exoPlayer = remember(videoLutEffect) {
        val effect = videoLutEffect ?: return@remember null
        PLog.d("VideoEditPlayer", "Re-creating loopable ExoPlayer instance for video preview.")
        ExoPlayer.Builder(context, VideoEditRenderersFactory(context, sourceLogProfile.isEnabled)).build().apply {
            setMediaItem(MediaItem.fromUri(mediaUri))
            repeatMode = Player.REPEAT_MODE_ONE
            setVideoEffects(listOf(effect))
            prepare()
            playWhenReady = true
            
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    PLog.d("VideoEditPlayer", "ExoPlayer state changed: $state")
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    PLog.e("VideoEditPlayer", "ExoPlayer encountered playback error!", error)
                }
            })
        }
    }

    LaunchedEffect(lutConfig, recipeParams, updateLook, exoPlayer) {
        if (!updateLook || videoLutEffect == null) return@LaunchedEffect
        PLog.d("VideoEditPlayer", "Updating VideoLutEffect with lutConfig: ${lutConfig?.title}, recipeParams: ${recipeParams != null}")
        videoLutEffect.update(lutConfig, recipeParams)

        // A paused player does not submit another frame to the GL effect pipeline. REDRAW asks the
        // Media3 video graph to process its retained frame again without seeking or changing the
        // playback state, so the controller stays hidden and the new LUT is visible immediately.
        if (exoPlayer != null && !exoPlayer.playWhenReady) {
            exoPlayer.setVideoEffects(VideoFrameProcessor.REDRAW)
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            if (exoPlayer != null) {
                PLog.d("VideoEditPlayer", "Disposing loopable ExoPlayer.")
                exoPlayer.release()
            }
        }
    }

    if (exoPlayer != null) {
        AndroidView(
            factory = {
                PLog.d("VideoEditPlayer", "Creating PlayerView factory.")
                LayoutInflater.from(context).inflate(R.layout.view_motion_photo_player, null) as PlayerView
            },
            update = {
                PLog.d("VideoEditPlayer", "Updating PlayerView with ExoPlayer.")
                it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                it.useController = true
                it.controllerAutoShow = true
                it.player = exoPlayer
                it.visibility = android.view.View.VISIBLE
            },
            modifier = modifier.autoRotate(matchParentSize = true)
        )
    } else {
        Spacer(modifier = modifier.fillMaxSize())
    }
}

/**
 * AI color match for the photo being edited. The match is this photo's own filter (not in the
 * filter library). Saved [references] can be tapped to match again; the add tile picks a new
 * image, which becomes a new record. [activeReferenceId] marks the reference of the current match.
 */
@Composable
private fun AiColorMatchRow(
    active: Boolean,
    activeReferenceId: String?,
    references: List<ColorMatchReferenceStore.Reference>,
    enabled: Boolean,
    onAddReference: () -> Unit,
    onReuseReference: (ColorMatchReferenceStore.Reference) -> Unit,
    onDeleteReference: (ColorMatchReferenceStore.Reference) -> Unit,
    onRemove: () -> Unit,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val tileShape = RoundedCornerShape(if (isM3) 12.dp else 8.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (isM3) 16.dp else 12.dp))
            .background(
                if (isM3) {
                    if (active) colorScheme.primaryContainer.copy(alpha = 0.35f) else colorScheme.surfaceContainerHigh
                } else {
                    Color.White.copy(alpha = if (active) 0.12f else 0.06f)
                }
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(if (active) R.string.ai_color_match_active else R.string.ai_color_match_action),
                    modifier = Modifier.weight(1f, fill = false),
                    color = if (isM3) {
                        if (active) colorScheme.primary else colorScheme.onSurface
                    } else {
                        if (active) AccentColor else Color.White
                    },
                    style = MaterialTheme.typography.titleSmall
                )
                VipBadge(Modifier.padding(start = 8.dp))
            }
            if (active) {
                TextButton(
                    onClick = onRemove,
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 32.dp)
                ) {
                    Text(
                        stringResource(R.string.ai_color_match_remove),
                        color = if (isM3) colorScheme.primary else Color.White
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.ai_color_match_hint),
            color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(modifier = Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "add") {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(tileShape)
                        .then(
                            if (isM3) {
                                Modifier
                                    .background(colorScheme.surfaceContainerHighest)
                                    .border(1.dp, colorScheme.outlineVariant, tileShape)
                            } else {
                                Modifier.border(1.dp, Color.White.copy(alpha = 0.3f), tileShape)
                            }
                        )
                        .clickable(enabled = enabled, onClick = onAddReference),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.ai_color_match_add),
                        tint = if (isM3) {
                            colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f)
                        } else {
                            Color.White.copy(alpha = if (enabled) 0.8f else 0.3f)
                        }
                    )
                }
            }
            items(references, key = { it.id }) { reference ->
                val selected = reference.id == activeReferenceId
                Box(modifier = Modifier.size(64.dp)) {
                    coil.compose.AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(reference.file)
                            .size(256)
                            .build(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(tileShape)
                            .border(
                                width = if (selected) 2.dp else 0.dp,
                                color = if (selected) {
                                    if (isM3) colorScheme.primary else AccentColor
                                } else {
                                    Color.Transparent
                                },
                                shape = tileShape
                            )
                            .clickable(enabled = enabled) { onReuseReference(reference) }
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(
                                if (isM3) colorScheme.surfaceContainerHighest.copy(alpha = 0.88f)
                                else Color.Black.copy(alpha = 0.6f)
                            )
                            .clickable(enabled = enabled) { onDeleteReference(reference) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.delete),
                            tint = if (isM3) colorScheme.onSurface else Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
        }
    }
}

