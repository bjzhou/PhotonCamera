package com.hinnka.mycamera.viewmodel

import com.hinnka.mycamera.lut.ColorMatchReferenceStore
import com.hinnka.mycamera.lut.PhotoColorMatch
import android.app.Application
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.core.content.FileProvider
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.data.ContentRepository
import com.hinnka.mycamera.gallery.DetailTileCache
import com.hinnka.mycamera.gallery.DetailTileSource
import com.hinnka.mycamera.frame.FrameInfo
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.gallery.GalleryRawSource
import com.hinnka.mycamera.gallery.GalleryEditLook
import com.hinnka.mycamera.gallery.SystemGalleryCatalog
import com.hinnka.mycamera.gallery.SystemGalleryClassifier
import com.hinnka.mycamera.gallery.SystemGalleryFilter
import com.hinnka.mycamera.gallery.SystemGalleryViewMode
import com.hinnka.mycamera.gallery.ProcessingPhoto
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.AestheticScoreRepository
import com.hinnka.mycamera.gallery.MediaMetadata
import com.hinnka.mycamera.gallery.MediaType
import com.hinnka.mycamera.gallery.PhotoColorRecipeEdits
import com.hinnka.mycamera.gallery.PostEditGeometry
import com.hinnka.mycamera.gallery.RawHdrSidecarStore
import com.hinnka.mycamera.gallery.changedRecipeFields
import com.hinnka.mycamera.gallery.copyRecipeFields
import com.hinnka.mycamera.gallery.supportsRawHdrSidecar
import com.hinnka.mycamera.hdr.HdrGainmapStrength
import com.hinnka.mycamera.hdr.UnifiedGainmapProducer
import com.hinnka.mycamera.hdr.UltraHdrWriter
import com.hinnka.mycamera.lut.BaselineColorCorrectionTarget
import com.hinnka.mycamera.lut.LivePreviewGeometry
import com.hinnka.mycamera.lut.sortLutsByUserOrder
import com.hinnka.mycamera.lut.LutInfo
import com.hinnka.mycamera.lut.PhotoTransformation
import com.hinnka.mycamera.lut.VideoExportOption
import com.hinnka.mycamera.lut.exportVideoWithEffects
import com.hinnka.mycamera.video.VideoColorMetadata
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.lut.getVideoExportOptions as resolveVideoExportOptions
import com.hinnka.mycamera.lut.isVideoTransformerExportSupported
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.ml.DepthModel
import com.hinnka.mycamera.ml.DepthModelManager
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.model.toEffectParams
import com.hinnka.mycamera.model.withoutIndependentEffects
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.processor.BokehStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.raw.HncsRenderIntent
import com.hinnka.mycamera.raw.HncsProfileManager
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.DcpManager
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawProfileToneMapMode
import com.hinnka.mycamera.raw.RawProcessingPreferences
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.SpectralFilmTuning
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocumentStorage
import com.hinnka.mycamera.ui.gallery.CropAspectOption
import com.hinnka.mycamera.ui.gallery.calculateInitialCropRect
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.utils.StartupTrace
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 相册 Tab
 */
enum class GalleryTab {
    PHOTON, SYSTEM
}

enum class GalleryBatchOperation {
    PASTE_SETTINGS,
    EXPORT
}

data class GalleryBatchOperationProgress(
    val operation: GalleryBatchOperation,
    val completed: Int,
    val total: Int
)

data class GalleryScrollTarget(
    val tab: GalleryTab,
    val photoId: String
)

private data class CopiedEditSettings(
    val metadata: MediaMetadata
)

private data class BokehModelChange(
    val photoId: String,
    val model: DepthModel,
    val onFailure: () -> Unit,
)

/**
 * 相册 ViewModel
 * 管理照片列表、选择状态和各种操作
 */
class GalleryViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        /** Long edge the content and reference are decoded at before the 256 x 256 resize. */
        private const val AI_COLOR_MATCH_MAX_EDGE = 2048

        private const val TAG = "GalleryViewModel"
        private const val FULL_QUALITY_PREVIEW_MAX_EDGE = 4096
        private const val HDR_DETAIL_MAX_BITMAP_BYTES = 80L * 1024L * 1024L
        // Input, intermediate and output bitmaps, readback buffers, and GPU render targets.
        private const val SDR_DETAIL_WORKING_BYTES_PER_PIXEL = 32
        private const val RAW_SIDECAR_DETAIL_WORKING_BYTES_PER_PIXEL = 40
        private const val DNG_HDR_DETAIL_WORKING_BYTES_PER_PIXEL = 64
    }


    // 内容仓库（单例，与 CameraViewModel 共享）
    private val contentRepository = ContentRepository.getInstance(application)

    private val repository = contentRepository.galleryRepository
    private val detailGainmapProducer = UnifiedGainmapProducer()
    private val detailTileCache = DetailTileCache(application)

    // 用户偏好设置仓库
    private val userPreferencesRepository = contentRepository.userPreferencesRepository



    enum class EditSaveTarget {
        INTERNAL,
        OVERWRITE_ORIGINAL,
        SAVE_AS_NEW,
    }

    // 计费管理器
    private val billingManager = com.hinnka.mycamera.billing.BillingManagerImpl(application)
    val isPurchased = billingManager.isPurchased

    // 付费弹窗状态
    var showPaymentDialog by mutableStateOf(false)

    // 水印编辑弹窗状态
    var showWatermarkSheet by mutableStateOf(false)

    private val _retainInternalPhotos = MutableStateFlow(userPreferencesRepository.current.retainInternalPhotos)
    val retainInternalPhotos: StateFlow<Boolean> = _retainInternalPhotos.asStateFlow()

    // 当前选中的 Tab
    var selectedTab by mutableStateOf(
        if (userPreferencesRepository.current.retainInternalPhotos) GalleryTab.PHOTON else GalleryTab.SYSTEM
    )
        private set

    // 系统相册视图模式（全部照片 / 相册分类）及当前激活的分类筛选
    var systemGalleryViewMode by mutableStateOf(SystemGalleryViewMode.PHOTOS)
        private set

    private val _activeSystemFilter = MutableStateFlow<SystemGalleryFilter>(SystemGalleryFilter.All)
    val activeSystemFilter: StateFlow<SystemGalleryFilter> = _activeSystemFilter.asStateFlow()

    // 照片列表
    private val _photos = MutableStateFlow<List<MediaData>>(emptyList())
    val photos = _photos.asStateFlow()
    private val _processingPhotos = MutableStateFlow<Map<String, ProcessingPhoto>>(
        GalleryManager.processingPhotos.value
    )
    val processingPhotos = _processingPhotos.asStateFlow()
    private val _systemPhotos = MutableStateFlow<List<MediaData>>(emptyList())
    val systemPhotos = _systemPhotos.asStateFlow()
    val systemGalleryCatalog: StateFlow<SystemGalleryCatalog> = systemPhotos
        .map { SystemGalleryClassifier.buildCatalog(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SystemGalleryCatalog())

    val currentPhotos = combine(
        photos,
        systemPhotos,
        snapshotFlow { selectedTab },
        retainInternalPhotos,
        activeSystemFilter,
    ) { p, s, tab, retainInternal, systemFilter ->
        if (retainInternal && tab == GalleryTab.PHOTON) {
            p
        } else {
            val filteredSystem = if (systemFilter == SystemGalleryFilter.All) {
                s
            } else {
                s.filter { SystemGalleryClassifier.matches(it, systemFilter) }
            }
            if (!retainInternal) {
                filteredSystem
            } else {
                // Optimize lookup by creating a map of sourceUri to PhotoData
                val photonMap = mutableMapOf<String, MediaData>()
                p.forEach { photo ->
                    photo.sourceUri?.toString()?.let { photonMap[it] = photo }
                    photo.metadata?.sourceUri?.let { photonMap[it] = photo }
                    photo.sourceUri?.lastPathSegment?.let { photonMap[it] = photo }
                    photo.metadata?.sourceUri?.toUri()?.lastPathSegment?.let { photonMap[it] = photo }
                }

                filteredSystem.map { systemPhoto ->
                    val photonPhoto = listOfNotNull(
                        systemPhoto.uri.toString(),
                        systemPhoto.sourceUri?.toString(),
                        systemPhoto.uri.lastPathSegment,
                        systemPhoto.sourceUri?.lastPathSegment
                    ).firstNotNullOfOrNull { key -> photonMap[key] }
                    photonPhoto?.let {
                        systemPhoto.copy(
                            relatedPhoto = it
                        )
                    } ?: systemPhoto
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var systemOffset = 0
    private var photonOffset = 0
    var hasMoreSystemPhotos by mutableStateOf(true)
        private set
    var hasMorePhotonPhotos by mutableStateOf(true)
        private set

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized = _isInitialized.asStateFlow()

    private val _isSystemLoadingMore = MutableStateFlow(false)
    val isSystemLoadingMore: StateFlow<Boolean> = _isSystemLoadingMore.asStateFlow()
    private val _isPhotonLoadingMore = MutableStateFlow(false)
    val isPhotonLoadingMore: StateFlow<Boolean> = _isPhotonLoadingMore.asStateFlow()

    // 权限状态
    var hasGalleryPermission by mutableStateOf(false)
        private set

    // 分享状态
    private val _isSharing = MutableStateFlow(false)
    val isSharing: StateFlow<Boolean> = _isSharing.asStateFlow()

    // 导出状态（照片批量导出）
    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()
    var exportProgress by mutableStateOf(0 to 0)
        private set

    private val _isPastingSettings = MutableStateFlow(false)
    val isPastingSettings: StateFlow<Boolean> = _isPastingSettings.asStateFlow()
    var pasteSettingsProgress by mutableStateOf(0 to 0)
        private set

    private val _batchOperationProgress =
        MutableStateFlow<GalleryBatchOperationProgress?>(null)
    val batchOperationProgress: StateFlow<GalleryBatchOperationProgress?> =
        _batchOperationProgress.asStateFlow()

    private var copiedEditSettings: CopiedEditSettings? = null
    private val _hasCopiedEditSettings = MutableStateFlow(false)
    val hasCopiedEditSettings: StateFlow<Boolean> = _hasCopiedEditSettings.asStateFlow()

    // 视频导出状态
    var isVideoExporting by mutableStateOf(false)
        private set
    var videoExportProgress by mutableStateOf(0)
        private set

    // 多选模式
    var isSelectionMode by mutableStateOf(false)
        private set

    // 选中的照片
    val selectedPhotos = mutableStateListOf<MediaData>()

    // 当前查看的照片索引
    var currentPhotoIndex by mutableStateOf(0)
        private set

    var galleryScrollTarget by mutableStateOf<GalleryScrollTarget?>(null)
        private set

    fun requestGalleryScrollToPhoto(photoId: String?) {
        prepareEditJob?.cancel()
        galleryScrollTarget = photoId?.let { GalleryScrollTarget(selectedTab, it) }
        PLog.d(TAG, "Gallery return target: $galleryScrollTarget")
    }

    fun consumeGalleryScrollTarget(target: GalleryScrollTarget) {
        if (galleryScrollTarget == target) {
            galleryScrollTarget = null
        }
    }

    // 编辑状态
    var isEditing by mutableStateOf(false)
        private set
    var preparingEditPhotoId by mutableStateOf<String?>(null)
        private set
    private var prepareEditJob: Job? = null
    private var transientEditImportedPhotoId: String? = null

    // LUT 编辑状态
    private val _editLook = MutableStateFlow(GalleryEditLook())
    internal val editLook = _editLook.asStateFlow()
    private var editLutLoadJob: Job? = null
    private val _editLookMode = MutableStateFlow(userPreferencesRepository.current.galleryEditLookMode)
    val editLookMode: StateFlow<LutSelectorMode> = _editLookMode.asStateFlow()
    private var editLookModeSelectionGeneration = 0
    private val _preferredEditPresetId = MutableStateFlow<String?>(null)
    val preferredEditPresetId: StateFlow<String?> = _preferredEditPresetId.asStateFlow()

    fun setEditLookMode(mode: LutSelectorMode) {
        if (_editLookMode.value == mode) return
        editLookModeSelectionGeneration++
        _editLookMode.value = mode
        viewModelScope.launch {
            userPreferencesRepository.update { galleryEditLookMode = mode }
        }
    }

    fun setPreferredEditPresetId(presetId: String?) {
        _preferredEditPresetId.value = presetId
    }

    var editSyncAdjustmentsToLut by mutableStateOf(false)
        private set

    var editApplyEffectsToVideo = MutableStateFlow(false)
        private set

    fun setApplyEffectsToVideo(apply: Boolean) {
        editApplyEffectsToVideo.value = apply
    }

    var editVideoSourceProfile: VideoLogProfile? by mutableStateOf(null)
        private set
    var editVideoProfileDetected by mutableStateOf(false)
        private set
    private var editVideoProfileOverride: VideoLogProfile? = null

    val selectableEditLuts: List<LutInfo>
        get() = availableLuts.filter {
            it.id == "none" ||
                (editVideoSourceProfile ?: VideoLogProfile.OFF).matchesLut(it.inputCurve, it.inputColorSpace)
        }

    fun selectEditVideoSourceProfile(profile: VideoLogProfile) {
        if (editVideoProfileDetected || getCurrentPhoto()?.isVideo != true) return
        editVideoProfileOverride = profile
        editVideoSourceProfile = profile
        clearIncompatibleVideoLut()
    }

    private fun clearIncompatibleVideoLut() {
        val profile = editVideoSourceProfile ?: return
        val selected = availableLuts.firstOrNull { it.id == editLook.value.lutId } ?: return
        if (!profile.matchesLut(selected.inputCurve, selected.inputColorSpace)) {
            PLog.d(TAG, "Clearing LUT ${selected.id}: input does not match source $profile")
            setEditLut(null)
        }
    }

    // 系统相册删除
    var systemDeletePendingIntent by mutableStateOf<android.app.PendingIntent?>(null)
        private set
    private var pendingDeleteSystemPhoto: MediaData? = null

    // 当前照片的元数据
    var currentMediaMetadata: MediaMetadata? by mutableStateOf(null)
        private set

    private var currentPhotoMetadataId: String? = null

    // 照片刷新密钥，用于强制 UI 重新加载图片
    val photoRefreshKeys = SnapshotStateMap<String, Long>()
    private val preparedPhotoThumbnailRefreshKeys = SnapshotStateMap<String, Long>()
    private enum class RawPhotoState { WRITING_DNG, DNG_AVAILABLE }

    private var rawPhotoStates by mutableStateOf<Map<String, RawPhotoState>>(emptyMap())
    private val rawPhotoStatesMutex = Mutex()
    private val systemPhotosLoadMutex = Mutex()

    // 正在刷新的照片 ID 集合
    val refreshingPhotos = mutableStateListOf<String>()

    // 编辑预览底图内存缓存（避免滑块每次变动重复从磁盘解码 JPEG）
    private val previewSourceBitmapCache = LruCache<String, Bitmap>(2)

    // 预览图 LRU 缓存，按 Bitmap 字节数计算大小
    private val previewBitmapCache = object : LruCache<String, Bitmap>(
        // 限制缓存大小为可用内存的 1/8
        (Runtime.getRuntime().maxMemory() / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount
        }
    }

    private val detailBitmapCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 6).toInt().coerceAtLeast(48 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount
        }
    }

    private val gridThumbnailCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 16).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount
        }
    }
    private val gridThumbnailSemaphore = Semaphore(4)

    // 可用的 LUT 列表
    var availableLuts: List<LutInfo> by mutableStateOf(emptyList())
        private set

    var availableDcps: List<DcpInfo> by mutableStateOf(emptyList())
        private set

    // 边框编辑状态
    var editFrameId = MutableStateFlow<String?>(null)
        private set

    // 可用的边框列表
    var availableFrames: List<FrameInfo> by mutableStateOf(emptyList())
        private set

    // 细节处理编辑状态 (Sharpening, Noise Reduction, Chroma Noise Reduction)
    var editSharpening = MutableStateFlow(0f)
        private set
    var editNoiseReduction = MutableStateFlow(0f)
        private set
    var editRawImagingTuningJson = MutableStateFlow<String?>(null)
        private set

    /** 编辑中 JPG 降噪基底对应的强度：进入编辑时取已保存的值，之后由松手确认，编辑预览只读取这一组。 */
    private val photonDenoiseEditStrengths = java.util.concurrent.ConcurrentHashMap<String, Pair<Float, Float>>()
    var editChromaNoiseReduction = MutableStateFlow(0f)
        private set
    var editRawExposureCompensation = MutableStateFlow(0f)
    var editRawAutoExposure = MutableStateFlow(false)
        private set
    var editRawMeteringMode = MutableStateFlow<MeteringMode?>(null)
        private set
    var editRawHighlightsAdjustment = MutableStateFlow(0f)
        private set
    var editRawShadowsAdjustment = MutableStateFlow(0f)
        private set
    var editRawBlackPointCorrection = MutableStateFlow(0f)
        private set
    var editRawWhitePointCorrection = MutableStateFlow(0f)
        private set
    var editRawLensShadingCorrectionEnabled = MutableStateFlow(true)
        private set
    var editRawDROMode = MutableStateFlow("OFF")
        private set
    var editRawBlackLevelMode = MutableStateFlow(RawCfaCorrection.MODE_DEFAULT)
        private set
    var editRawCustomBlackLevel = MutableStateFlow(0f)
        private set
    var editRawWhiteLevelMode = MutableStateFlow(RawWhiteLevelCorrection.MODE_DEFAULT)
        private set
    var editRawCustomWhiteLevel = MutableStateFlow(0f)
        private set
    var editRawCfaCorrectionMode = MutableStateFlow(RawCfaCorrection.MODE_DEFAULT)
        private set
    var editRawDcpId = MutableStateFlow<String?>(null)
        private set
    var editRawCalibrationDcpId = MutableStateFlow<String?>(null)
        private set
    var editRawEmbeddedDngProfileId = MutableStateFlow<String?>(null)
        private set
    var editRawHncsProfileId = MutableStateFlow<String?>(HncsProfileManager.DEFAULT_PROFILE_ID)
        private set
    var editRawHncsRenderIntent = MutableStateFlow(HncsRenderIntent.Standard)
        private set
    var editRawHncsFilmCurveMode = MutableStateFlow(HncsFilmCurveMode.Standard)
        private set
    var editRawBaselineLutId = MutableStateFlow<String?>(null)
        private set
    var editRawRenderingEngine = MutableStateFlow(RawRenderingEngine.Standard)
        private set
    var editRawToneMappingParameters = MutableStateFlow(RawToneMappingParameters.DEFAULT)
        private set
    var editRawSpectralFilmStock = MutableStateFlow<String?>(null)
        private set
    var editRawSpectralFilmPrint = MutableStateFlow<String?>(null)
        private set
    var editRawSpectralFilmTuning = MutableStateFlow(SpectralFilmTuning.DEFAULT)
        private set
    val editRawFotufilmDocument = MutableStateFlow<FotufilmDocument?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    var editRawBaselineRecipeParams = editRawBaselineLutId.flatMapLatest { id ->
        if (id == null) {
            flowOf(ColorRecipeParams.DEFAULT)
        } else {
            contentRepository.lutManager.getColorRecipeParams(
                id,
                BaselineColorCorrectionTarget.RAW
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ColorRecipeParams.DEFAULT
    )

    // Computational Bokeh editing state
    var editComputationalAperture = MutableStateFlow<Float?>(null)
        private set
    var editBokehStyle = MutableStateFlow(userPreferencesRepository.current.defaultBokehStyle)
        private set
    var editDepthModel = MutableStateFlow<DepthModel>(DepthModel.DEPTH_ANYTHING_V3)
        private set
    var editFocusPointX = MutableStateFlow<Float?>(null)
        private set
    var editFocusPointY = MutableStateFlow<Float?>(null)
        private set

    // 裁剪编辑状态
    var editCropRect = MutableStateFlow<RectF?>(null)
        private set
    var editCropAspectOption = MutableStateFlow<CropAspectOption>(CropAspectOption.Free)
        private set
    var editRotationDegrees = MutableStateFlow(0)
        private set
    var editStraightenDegrees = MutableStateFlow(0f)
        private set
    var editMirrorHorizontal = MutableStateFlow(false)
        private set

    private val _editAiDenoiseEnabled = MutableStateFlow(false)
    val editAiDenoiseEnabled = _editAiDenoiseEnabled.asStateFlow()

    /** Whether the photo being edited has a saved AI denoised base. */
    private var aiDenoiseApplied = false

    private val _isAiDenoising = MutableStateFlow(false)
    val isAiDenoising = _isAiDenoising.asStateFlow()

    private val _aiDenoiseProgress = MutableStateFlow(0f)
    val aiDenoiseProgress = _aiDenoiseProgress.asStateFlow()

    private var bokehJob: Job? = null
    private var pendingBokehModelChange: BokehModelChange? = null
    private var isSavingEditMetadata = false

    private val _isBokehProcessing = MutableStateFlow(false)
    val isBokehProcessing = _isBokehProcessing.asStateFlow()

    fun requireEditPurchase(): Boolean {
        if (isPurchased.value) return true
        showPaymentDialog = true
        return false
    }

    fun setComputationalAperture(value: Float?) {
        if (isSavingEditMetadata) return
        if (value != null && value > 0f && !requireEditPurchase()) return
        editComputationalAperture.value = value
        updateBokehPhoto()
    }

    fun setBokehStyle(value: BokehStyle) {
        if (isSavingEditMetadata || !requireEditPurchase()) return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            userPreferencesRepository.update { defaultBokehStyle = value }
        }
        if (editBokehStyle.value == value) return
        editBokehStyle.value = value
        updateBokehPhoto()
    }

    fun setDepthModel(model: DepthModel, onFailure: () -> Unit = {}) {
        if (isSavingEditMetadata || !requireEditPurchase()) return
        val photo = getCurrentPhoto() ?: return
        pendingBokehModelChange = BokehModelChange((photo.relatedPhoto ?: photo).id, model, onFailure)
        updateBokehPhoto()
    }

    fun setFocusPoint(x: Float, y: Float) {
        if (isSavingEditMetadata || !requireEditPurchase()) return
        val cropRect = editCropRect.value
        val croppedX = cropRect?.let { it.left + x * it.width() } ?: x
        val croppedY = cropRect?.let { it.top + y * it.height() } ?: y
        val preStraightenPoint = resolveCurrentEditBaseDimensions()?.let { (baseWidth, baseHeight) ->
            val (straightenSourceWidth, straightenSourceHeight) = PostEditGeometry.rotatedDimensions(
                baseWidth,
                baseHeight,
                editRotationDegrees.value
            )
            PostEditGeometry.mapStraightenedPointToSource(
                x = croppedX,
                y = croppedY,
                width = straightenSourceWidth,
                height = straightenSourceHeight,
                straightenDegrees = editStraightenDegrees.value
            )
        } ?: (croppedX to croppedY)
        val (sourceX, sourceY) = PostEditGeometry.mapEditedPointToSource(
            x = preStraightenPoint.first,
            y = preStraightenPoint.second,
            rotationDegrees = editRotationDegrees.value,
            mirrorHorizontal = editMirrorHorizontal.value
        )
        editFocusPointX.value = sourceX
        editFocusPointY.value = sourceY
        updateBokehPhoto()
    }

    private suspend fun updatePhotoMetadata(
        photoId: String,
        transform: (MediaMetadata) -> MediaMetadata
    ): MediaMetadata? {
        val context = getApplication<Application>()
        val current = GalleryManager.loadMetadata(context, photoId)
            ?: _photos.value.firstOrNull { it.id == photoId }?.metadata
            ?: MediaMetadata()
        val updated = transform(current)
        if (!GalleryManager.saveMetadata(context, photoId, updated)) return null
        withContext(Dispatchers.Main) {
            if (currentPhotoMetadataId == photoId) {
                currentMediaMetadata = updated
            }
            _photos.value = _photos.value.map { p ->
                if (p.id == photoId) p.copy(metadata = updated) else p
            }
            if (_latestPhoto.value?.id == photoId) {
                _latestPhoto.value = _latestPhoto.value?.copy(metadata = updated)
            }
        }
        return updated
    }

    private fun updateBokehPhoto() {
        val canceledBokehJob = bokehJob
        bokehJob = null
        canceledBokehJob?.cancel()
        val photoData = getCurrentPhoto()?.let { it.relatedPhoto ?: it }
        val aperture = editComputationalAperture.value ?: 0f
        val style = editBokehStyle.value
        val modelChange = pendingBokehModelChange?.takeIf { it.photoId == photoData?.id }
        pendingBokehModelChange = modelChange
        val depthModel = modelChange?.model ?: editDepthModel.value
        val focusPointX = editFocusPointX.value
        val focusPointY = editFocusPointY.value
        _isBokehProcessing.value = photoData != null && aperture > 0f
        if (photoData == null) return

        val requestedAt = SystemClock.elapsedRealtime()
        if (aperture > 0f) {
            PLog.d(TAG, "Bokeh edit requested: model=$depthModel photo=${photoData.id} aperture=$aperture")
        }
        // Publish the selected model only after its rendition is available to the preview.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val ready = aperture <= 0f || withContext(Dispatchers.IO) {
                    val lookupStartedAt = SystemClock.elapsedRealtime()
                    val context = getApplication<Application>()
                    val metadata = GalleryManager.loadMetadata(context, photoData.id) ?: photoData.metadata ?: MediaMetadata()
                    val requested = metadata.copy(
                        computationalAperture = aperture,
                        computationalBokehStyle = style.persistedName,
                        computationalDepthModel = depthModel.persistedName,
                        focusPointX = focusPointX,
                        focusPointY = focusPointY,
                    ).keepLegacyBokehCache(metadata)
                    val cacheHit = GalleryManager.getCachedBokehFile(
                        context, photoData.id, requested, includeEdit = true, requireCurrentRender = true,
                    ) != null
                    PLog.d(TAG, "Bokeh edit cache lookup: model=$depthModel photo=${photoData.id} hit=$cacheHit " +
                        "dispatch=${lookupStartedAt - requestedAt}ms lookup=${SystemClock.elapsedRealtime() - lookupStartedAt}ms")
                    cacheHit ||
                        refreshBokehRendition(context, photoData.id, requested, photoData.uri, forEdit = true)
                }
                ensureActive()
                val current = getCurrentPhoto()?.let { it.relatedPhoto ?: it }
                if (!isEditing || current?.id != photoData.id) return@launch
                if (!ready) {
                    modelChange?.onFailure?.invoke()
                    return@launch
                }
                invalidatePreviewCache(photoData.id)
                val previousRefresh = photoRefreshKeys[photoData.id] ?: 0L
                photoRefreshKeys[photoData.id] = maxOf(System.currentTimeMillis(), previousRefresh + 1)
                editDepthModel.value = depthModel
                if (aperture > 0f) {
                    PLog.d(TAG, "Bokeh edit ready: model=$depthModel photo=${photoData.id} " +
                        "total=${SystemClock.elapsedRealtime() - requestedAt}ms")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                PLog.e(TAG, "Failed to refresh bokeh for ${photoData.id}", error)
                val current = getCurrentPhoto()?.let { it.relatedPhoto ?: it }
                if (isEditing && current?.id == photoData.id) modelChange?.onFailure?.invoke()
            } finally {
                if (bokehJob === coroutineContext[Job]) {
                    pendingBokehModelChange = null
                    _isBokehProcessing.value = false
                }
            }
        }
        bokehJob = job
        job.start()
    }

    private suspend fun refreshBokehRendition(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        fallbackUri: Uri? = null,
        forEdit: Boolean = false,
    ): Boolean {
        if ((metadata.computationalAperture ?: 0f) <= 0f) {
            GalleryManager.deleteBokehFiles(context, photoId)
            return true
        }
        val decodeStartedAt = SystemClock.elapsedRealtime()
        val denoised = if (metadata.hasAiDenoisedBase) {
            GalleryManager.loadBitmap(context, Uri.fromFile(GalleryManager.getAiDenoiseFile(context, photoId)))
        } else null
        val bitmap = denoised ?: GalleryManager.loadOriginalBitmap(context, photoId)
            ?: fallbackUri?.let { GalleryManager.loadBitmap(context, it) } ?: return false
        return try {
            currentCoroutineContext().ensureActive()
            if (forEdit) {
                PLog.d(TAG, "Bokeh edit input decoded: model=${metadata.bokehDepthModel} photo=$photoId " +
                    "size=${bitmap.width}x${bitmap.height} decode=${SystemClock.elapsedRealtime() - decodeStartedAt}ms")
            }
            GalleryManager.generateBokehPhoto(context, photoId, metadata, bitmap, forEdit)
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun refreshPastedBokeh(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        bokehChanged: Boolean,
    ) {
        val missingBokeh = (metadata.computationalAperture ?: 0f) > 0f &&
            GalleryManager.getCachedBokehFile(context, photoId, metadata, requireCurrentRender = true) == null
        if (bokehChanged || missingBokeh) refreshBokehRendition(context, photoId, metadata)
    }

    private fun MediaMetadata.keepLegacyBokehCache(saved: MediaMetadata): MediaMetadata =
        if (saved.computationalDepthModel == null && hasSameBokehSettings(saved)) {
            copy(computationalDepthModel = null)
        } else this

    fun setAiDenoiseEnabled(enabled: Boolean) {
        _editAiDenoiseEnabled.value = enabled
    }

    /** Puts the switch back to whether a denoised base is saved (after a cancel or failure). */
    fun revertAiDenoiseEnabled() {
        _editAiDenoiseEnabled.value = aiDenoiseApplied
    }

    fun applyAiDenoise(photo: MediaData, onComplete: (Boolean) -> Unit) {
        if (_isAiDenoising.value) return
        if (!requireEditPurchase()) {
            revertAiDenoiseEnabled()
            return
        }
        _isAiDenoising.value = true
        _aiDenoiseProgress.value = 0f

        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            try {
                // Color noise is reduced before AI denoise (FFDNet keeps large color blotches);
                // luma noise reduction, if any, runs on the AI output (see buildPhotonDenoiseBase).
                val inputMetadata = GalleryManager.loadMetadata(context, photo.id)
                    ?: currentMediaMetadata ?: photo.metadata ?: MediaMetadata()
                val bitmap = contentRepository.photoProcessor.renderAiDenoiseInput(
                    context, photo.id, inputMetadata, editChromaNoiseReduction.value
                ) { GalleryManager.loadBitmap(context, photo.uri) }
                if (bitmap == null) {
                    _isAiDenoising.value = false
                    withContext(Dispatchers.Main) { onComplete(false) }
                    return@launch
                }

                // Runs on this IO thread without suspending: the GPU model is thread-bound.
                val denoised = try {
                    com.hinnka.mycamera.ml.AiDenoiser.denoise(context, bitmap) { p ->
                        _aiDenoiseProgress.value = p
                    }
                } finally {
                    bitmap.recycle()
                }

                val file = GalleryManager.getAiDenoiseFile(context, photo.id)
                FileOutputStream(file).use { outputStream ->
                    denoised.compress(Bitmap.CompressFormat.JPEG, 95, outputStream)
                }
                
                // Update metadata to mark that we have an AI denoised base
                val metadata = currentMediaMetadata ?: photo.metadata ?: MediaMetadata()
                val aperture = metadata.computationalAperture ?: 0f
                if (aperture > 0f) {
                    val bokeh = contentRepository.depthBokehProcessor.applyHighQualityBokeh(
                        context,
                        photo.id,
                        denoised,
                        metadata.focusPointX,
                        metadata.focusPointY,
                        aperture,
                        BokehStyle.fromPersistedName(metadata.computationalBokehStyle),
                        depthModel = metadata.bokehDepthModel,
                    )
                    if (bokeh !== denoised && !bokeh.isRecycled) {
                        try {
                            GalleryManager.saveBokehPhoto(context, photo.id, bokeh, metadata.copy(hasAiDenoisedBase = true))
                        } finally {
                            bokeh.recycle()
                        }
                    }
                }
                val updatedMetadata = GalleryManager.updateMetadata(context, photo.id) { current ->
                    current.copy(
                        hasAiDenoisedBase = true,
                        aiDenoiseStrength = 1.0f
                    )
                } ?: run {
                    _isAiDenoising.value = false
                    withContext(Dispatchers.Main) { onComplete(false) }
                    return@launch
                }
                currentMediaMetadata = updatedMetadata
                
                val updatedPhotos = _photos.value.map { p ->
                    if (p.id == photo.id) p.copy(metadata = updatedMetadata) else p
                }
                _photos.value = updatedPhotos
                if (_latestPhoto.value?.id == photo.id) {
                    _latestPhoto.value = _latestPhoto.value?.copy(metadata = updatedMetadata)
                }
                
                buildPhotonDenoiseBase(context, photo.id, updatedMetadata)
                photoRefreshKeys[photo.id] = System.currentTimeMillis()
                invalidatePreviewCache(photo.id)
                
                // Clear and rebuild HDR cache so the user sees the new denoised image in HDR view
                GalleryManager.deleteBakedPreviewFile(context, photo.id)
                GalleryManager.deleteDetailHdrFile(context, photo.id)
                GalleryManager.queueDetailHdrCacheBuild(
                    context = context,
                    photoId = photo.id,
                    metadata = updatedMetadata,
                    sharpening = updatedMetadata.sharpening ?: 0f,
                    noiseReduction = updatedMetadata.noiseReduction ?: 0f,
                    chromaNoiseReduction = updatedMetadata.chromaNoiseReduction ?: 0f
                )
                GalleryManager.updateThumbnail(
                    context = context,
                    photoId = photo.id,
                    photoProcessor = contentRepository.photoProcessor,
                    metadata = updatedMetadata
                )

                _isAiDenoising.value = false
                aiDenoiseApplied = true
                withContext(Dispatchers.Main) { onComplete(true) }
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to apply AI denoise", e)
                _isAiDenoising.value = false
                withContext(Dispatchers.Main) { onComplete(false) }
            }
        }
    }

    fun resetAiDenoise(photo: MediaData, onComplete: (Boolean) -> Unit = {}) {
        if (_isAiDenoising.value) return
        _isAiDenoising.value = true

        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            try {
                GalleryManager.getAiDenoiseFile(context, photo.id).takeIf { it.exists() }?.delete()
                val updatedMetadata = updatePhotoMetadata(photo.id) {
                    it.copy(hasAiDenoisedBase = false, aiDenoiseStrength = 0.0f)
                } ?: run {
                    _isAiDenoising.value = false
                    withContext(Dispatchers.Main) { onComplete(false) }
                    return@launch
                }

                refreshBokehRendition(context, photo.id, updatedMetadata)

                if (!isRawInGallery(photo.id)) buildPhotonDenoiseBase(context, photo.id, updatedMetadata)
                GalleryManager.deleteBakedPreviewFile(context, photo.id)
                GalleryManager.deleteDetailHdrFile(context, photo.id)
                if (updatedMetadata.manualHdrEffectEnabled) {
                    GalleryManager.queueDetailHdrCacheBuild(
                        context = context,
                        photoId = photo.id,
                        metadata = updatedMetadata,
                        sharpening = updatedMetadata.sharpening ?: 0f,
                        noiseReduction = updatedMetadata.noiseReduction ?: 0f,
                        chromaNoiseReduction = updatedMetadata.chromaNoiseReduction ?: 0f
                    )
                }
                GalleryManager.updateThumbnail(
                    context = context,
                    photoId = photo.id,
                    photoProcessor = contentRepository.photoProcessor,
                    metadata = updatedMetadata
                )
                invalidatePreviewCache(photo.id)
                photoRefreshKeys[photo.id] = System.currentTimeMillis()
                _isAiDenoising.value = false
                aiDenoiseApplied = false
                withContext(Dispatchers.Main) { onComplete(true) }
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to reset AI denoise", e)
                _isAiDenoising.value = false
                withContext(Dispatchers.Main) { onComplete(false) }
            }
        }
    }

    // 最新照片（用于相机界面显示入口）
    private val _latestPhoto = MutableStateFlow<MediaData?>(null)
    val latestPhoto: StateFlow<MediaData?> = _latestPhoto.asStateFlow()

    // 待删除的照片（用于 Activity Result 回调）
    var pendingDeletePhoto: MediaData? by mutableStateOf(null)
        private set

    // 删除请求的 PendingIntent（用于启动系统删除对话框）
    var deletePendingIntent: android.app.PendingIntent? by mutableStateOf(null)
        private set

    // 批量删除相关状态
    private var pendingDeletePhotos: List<MediaData> = emptyList()
    var batchDeletePendingIntent: android.app.PendingIntent? by mutableStateOf(null)
        private set

    init {
        val initialEditLookModeGeneration = editLookModeSelectionGeneration
        viewModelScope.launch {
            val persistedMode = userPreferencesRepository.userPreferences.first().galleryEditLookMode
            if (editLookModeSelectionGeneration == initialEditLookModeGeneration) {
                _editLookMode.value = persistedMode
            }
        }
        // 检查系统相册权限
        StartupTrace.measure("GalleryViewModel.checkGalleryPermission") {
            checkGalleryPermission(autoLoadSystemPhotos = false)
        }

        refreshLatestPhoto()
        viewModelScope.launch {
            GalleryManager.processingPhotos.collect { pending ->
                val finishedIds = _processingPhotos.value.keys - pending.keys
                val displayReadyIds = pending.filter { (id, photo) ->
                    photo.isDisplayReady && _processingPhotos.value[id]?.isDisplayReady != true
                }.keys
                (finishedIds + displayReadyIds).forEach { id ->
                    invalidatePreviewCache(id)
                    photoRefreshKeys[id] = System.currentTimeMillis()
                    if (currentPhotoMetadataId == id) currentPhotoMetadataId = null
                }
                mergeProcessingPhotos()
                if (finishedIds.isNotEmpty()) {
                    loadPhotos()
                    currentPhotos.first { selectedTab != GalleryTab.PHOTON || it == _photos.value }
                }
                // Keep the preview visible until the same ID has its final file and metadata.
                _processingPhotos.update { (it - finishedIds) + GalleryManager.processingPhotos.value }
                if (finishedIds.isNotEmpty() || displayReadyIds.isNotEmpty()) loadCurrentPhotoMetadata()
            }
        }
        viewModelScope.launch {
            userPreferencesRepository.userPreferences
                .map { it.retainInternalPhotos }
                .distinctUntilChanged()
                .collect { retainInternal ->
                    val changed = _retainInternalPhotos.value != retainInternal
                    if (!changed) return@collect
                    _retainInternalPhotos.value = retainInternal
                    if (!retainInternal) {
                        if (selectedTab != GalleryTab.SYSTEM) {
                            selectedTab = GalleryTab.SYSTEM
                            galleryScrollTarget = null
                        }
                        if (isSelectionMode) {
                            exitSelectionMode()
                        }
                        copiedEditSettings = null
                        _hasCopiedEditSettings.value = false
                        checkGalleryPermission(autoLoadSystemPhotos = false)
                        if (hasGalleryPermission) {
                            loadSystemPhotos(reset = true)
                        } else {
                            _latestPhoto.value = null
                        }
                    } else {
                        loadPhotos(reset = true)
                    }
                }
        }

        viewModelScope.launch {
            GalleryManager.systemGalleryExportedEvents.collect {
                if (!_retainInternalPhotos.value) {
                    checkGalleryPermission(autoLoadSystemPhotos = false)
                    if (hasGalleryPermission) {
                        loadSystemPhotos(reset = true)
                    }
                }
            }
        }

        viewModelScope.launch {
            if (_retainInternalPhotos.value) {
                loadPhotos()
            } else if (hasGalleryPermission) {
                loadSystemPhotos(reset = true)
            }
        }

        viewModelScope.launch {
            GalleryManager.detailHdrReadyEvents.collect { photoId ->
                invalidatePreviewCache(photoId)
                photoRefreshKeys[photoId] = System.currentTimeMillis()
                PLog.d(TAG, "detail HDR ready, refreshed photo: $photoId")
            }
        }

        viewModelScope.launch {
            GalleryManager.photoLibraryChangedEvents.collect {
                if (_retainInternalPhotos.value) {
                    PLog.d(TAG, "photo library changed, reload photon photos")
                    loadPhotos()
                }
            }
        }

        viewModelScope.launch {
            GalleryManager.photoThumbnailUpdatedEvents.collect { photoId ->
                invalidateGridThumbnailCache(photoId)
                photoRefreshKeys[photoId] = System.currentTimeMillis()
                PLog.d(TAG, "thumbnail updated, refreshed photo thumbnail: $photoId")
            }
        }

        viewModelScope.launch {
            GalleryManager.preparedPhotoThumbnailEvents.collect { photoId ->
                preparedPhotoThumbnailRefreshKeys[photoId] = System.currentTimeMillis()
                PLog.d(TAG, "prepared thumbnail ready for camera entry: $photoId")
            }
        }

        viewModelScope.launch {
            GalleryManager.photoMetadataUpdatedEvents.collect { update ->
                applyPhotoMetadataUpdateToMemory(update.photoId, update.metadata)
            }
        }

        // 订阅 ContentRepository 的 StateFlow，结合用户自定义排序
        viewModelScope.launch {
            contentRepository.availableLuts.combine(
                userPreferencesRepository.userPreferences.map { it.filterOrder }
            ) { luts, order ->
                sortLutsByUserOrder(luts, order)
            }.collect { sortedLuts ->
                availableLuts = sortedLuts
            }
        }

        viewModelScope.launch {
            contentRepository.availableFrames.combine(
                userPreferencesRepository.userPreferences.map { it.frameOrder }
            ) { frames, order ->
                if (order.isEmpty()) {
                    frames
                } else {
                    val orderMap = order.withIndex().associate { it.value to it.index }
                    frames.sortedBy { orderMap[it.id] ?: Int.MAX_VALUE }
                }
            }.collect { sortedFrames ->
                availableFrames = sortedFrames
            }
        }

        viewModelScope.launch {
            contentRepository.availableDcps.collect { dcps ->
                availableDcps = dcps.sortedBy { it.getName() }
            }
        }

        StartupTrace.mark("GalleryViewModel.init end")
    }

    /**
     * 加载当前选中的 Tab 内容
     */
    suspend fun loadCurrentTabData() {
        when (selectedTab) {
            GalleryTab.SYSTEM -> loadSystemPhotos(reset = true)
            GalleryTab.PHOTON -> loadPhotos(reset = true)
        }
    }

    suspend fun loadCurrentTabMore() {
        // 当前相册列表使用全量加载，底部触发不再追加分页数据。
        hasMoreSystemPhotos = false
        hasMorePhotonPhotos = false
    }

    /**
     * 切换 Tab
     */
    suspend fun selectTab(tab: GalleryTab) {
        val targetTab = if (_retainInternalPhotos.value) tab else GalleryTab.SYSTEM
        if (selectedTab != targetTab) {
            galleryScrollTarget = null
            selectedTab = targetTab
            loadCurrentTabData()
        }
    }

    fun selectSystemViewMode(mode: SystemGalleryViewMode) {
        if (isSelectionMode) {
            exitSelectionMode()
        }
        galleryScrollTarget = null
        systemGalleryViewMode = mode
        if (mode == SystemGalleryViewMode.PHOTOS) {
            _activeSystemFilter.value = SystemGalleryFilter.All
        }
    }

    fun openSystemFilter(filter: SystemGalleryFilter) {
        if (isSelectionMode) {
            exitSelectionMode()
        }
        galleryScrollTarget = null
        _activeSystemFilter.value = filter
        systemGalleryViewMode = SystemGalleryViewMode.PHOTOS
    }

    fun exitSystemAlbum() {
        if (isSelectionMode) {
            exitSelectionMode()
        }
        galleryScrollTarget = null
        _activeSystemFilter.value = SystemGalleryFilter.All
        systemGalleryViewMode = SystemGalleryViewMode.ALBUMS
    }

    fun resetSystemGalleryFilter() {
        _activeSystemFilter.value = SystemGalleryFilter.All
        systemGalleryViewMode = SystemGalleryViewMode.PHOTOS
    }

    /**
     * 检查并更新权限状态
     */
    fun checkGalleryPermission(autoLoadSystemPhotos: Boolean = true) {
        val context = getApplication<Application>()
        hasGalleryPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (autoLoadSystemPhotos && hasGalleryPermission && selectedTab == GalleryTab.SYSTEM && _systemPhotos.value.isEmpty()) {
            viewModelScope.launch {
                loadSystemPhotos(reset = true)
            }
        }
    }

    /**
     * 加载系统照片
     */
    suspend fun loadSystemPhotos(reset: Boolean = false) {
        if (!hasGalleryPermission || !reset) return
        loadSystemPhotosInternal()
    }

    private suspend fun loadSystemPhotosInternal() {
        systemPhotosLoadMutex.withLock {
            try {
                if (_systemPhotos.value.isEmpty()) {
                    _isLoading.value = true
                }
                systemOffset = 0
                hasMoreSystemPhotos = false

                val newPhotos = repository.getAllSystemPhotos()
                _systemPhotos.value = newPhotos
                systemOffset = newPhotos.size
                hasMoreSystemPhotos = false
                if (!_retainInternalPhotos.value) {
                    _latestPhoto.value = newPhotos.firstOrNull()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                PLog.e(TAG, "Failed to load system photos", e)
            } finally {
                _isLoading.value = false
                _isSystemLoadingMore.value = false
            }
        }
    }

    /**
     * 加载照片列表
     */
    suspend fun loadPhotos(reset: Boolean = true) {
        if (!reset) return
        loadPhotosInternal()
    }

    private suspend fun loadPhotosInternal() {
        if (!_retainInternalPhotos.value) {
            _isLoading.value = false
            _isPhotonLoadingMore.value = false
            return
        }
        try {
            if (_photos.value.isEmpty()) _isLoading.value = true
            photonOffset = 0
            hasMorePhotonPhotos = false

            val newList = repository.getPhotosSync()
            val currentMap = _photos.value.associateBy { it.id }

            // 保留运行时状态和已加载的复杂 metadata，同时刷新列表基础信息。
            val mergedList = newList.map { fresh ->
                currentMap[fresh.id]?.let { existing ->
                    existing.copy(
                        uri = fresh.uri,
                        thumbnailUri = fresh.thumbnailUri,
                        displayName = fresh.displayName,
                        dateAdded = fresh.dateAdded,
                        size = fresh.size,
                        width = fresh.width,
                        height = fresh.height,
                        mediaType = fresh.mediaType,
                        mimeType = fresh.mimeType,
                        durationMs = fresh.durationMs,
                        sourceUri = fresh.sourceUri,
                        isMotionPhoto = fresh.isMotionPhoto,
                        isBurstPhoto = fresh.isBurstPhoto,
                        metadata = fresh.metadata ?: existing.metadata,
                        relatedPhoto = fresh.relatedPhoto
                    )
                } ?: fresh
            }
            val currentId = getCurrentPhoto()?.id
            _photos.value = mergedList
            mergeProcessingPhotos(currentId)
            updateRawPhotoStates(_photos.value)
            photonOffset = mergedList.size
            hasMorePhotonPhotos = false
            _latestPhoto.value = _photos.value.firstOrNull()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            PLog.e(TAG, "Failed to load photos", e)
        } finally {
            _isLoading.value = false
            _isPhotonLoadingMore.value = false
        }
    }

    private fun mergeProcessingPhotos(currentId: String? = getCurrentPhoto()?.id) {
        if (!_retainInternalPhotos.value) {
            _processingPhotos.value = emptyMap()
            return
        }
        _processingPhotos.update { it + GalleryManager.processingPhotos.value }
        _photos.value = (_photos.value.associateBy { it.id } +
            GalleryManager.processingPhotos.value.mapValues { it.value.photo })
            .values.sortedByDescending { it.dateAdded }
        _latestPhoto.value = _photos.value.firstOrNull()
        if (selectedTab == GalleryTab.PHOTON && currentId != null) {
            _photos.value.indexOfFirst { it.id == currentId }.takeIf { it >= 0 }?.let {
                currentPhotoIndex = it
            }
        }
    }

    private fun removePhotonPhotosFromState(photoIds: Set<String>) {
        if (photoIds.isEmpty()) return
        _photos.update { current -> current.filterNot { it.id in photoIds } }
        selectedPhotos.removeAll { it.id in photoIds }
        rawPhotoStates = rawPhotoStates - photoIds
        photoIds.forEach(::invalidateGridThumbnailCache)
        _latestPhoto.value = _photos.value.firstOrNull()
        if (currentPhotoIndex >= _photos.value.size) {
            currentPhotoIndex = (_photos.value.size - 1).coerceAtLeast(0)
        }
    }

    private fun removeSystemPhotosFromState(photoIds: Set<String>) {
        if (photoIds.isEmpty()) return
        _systemPhotos.update { current -> current.filterNot { it.id in photoIds } }
        selectedPhotos.removeAll { it.id in photoIds }
        if (!_retainInternalPhotos.value) {
            _latestPhoto.value = _systemPhotos.value.firstOrNull()
        }
        if (currentPhotoIndex >= currentPhotos.value.size) {
            currentPhotoIndex = (currentPhotos.value.size - 1).coerceAtLeast(0)
        }
    }

    private suspend fun updateRawPhotoStates(photos: List<MediaData>) {
        val context = getApplication<Application>()
        rawPhotoStatesMutex.withLock {
            rawPhotoStates = withContext(Dispatchers.IO) {
                buildMap {
                    photos.forEach { photo ->
                        if (!photo.isImage) return@forEach
                        when {
                            GalleryManager.getDngFile(context, photo.id).isFile -> put(photo.id, RawPhotoState.DNG_AVAILABLE)
                            GalleryManager.isDeferredRawDngPending(photo.id) -> put(photo.id, RawPhotoState.WRITING_DNG)
                        }
                    }
                }
            }
        }
    }

    fun isRawInGallery(photoId: String): Boolean {
        return photoId in rawPhotoStates
    }

    fun getPreparedPhotoThumbnailRefreshKey(photoId: String): Long {
        return preparedPhotoThumbnailRefreshKeys[photoId] ?: 0L
    }

    /** On-device aesthetic scores by [aestheticScoreKey], computed from the grid thumbnails. */
    val aestheticScores: StateFlow<Map<String, Float>> = AestheticScoreRepository.observe(application)

    fun aestheticScoreKey(photo: MediaData): String = AestheticScoreRepository.keyOf(photo)

    /** Queues [photo] for background scoring; already-current scores are not recomputed. */
    fun requestAestheticScore(photo: MediaData) {
        AestheticScoreRepository.request(getApplication(), photo) { getGridThumbnailBitmap(photo) }
    }

    fun cancelAestheticScore(photo: MediaData) = AestheticScoreRepository.cancel(photo)

    /** The current score of [photo], computed ahead of queued photos when needed; null on failure. */
    suspend fun scoreAesthetic(photo: MediaData): Float? =
        AestheticScoreRepository.score(getApplication(), photo) { getGridThumbnailBitmap(photo) }

    suspend fun getGridThumbnailBitmap(photo: MediaData): Bitmap? {
        val refreshKey = photoRefreshKeys[photo.id] ?: 0L
        val cacheKey = "${photo.id}_${photo.thumbnailUri}_$refreshKey"
        gridThumbnailCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }

        return gridThumbnailSemaphore.withPermit {
            gridThumbnailCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withPermit it }

            withContext(Dispatchers.IO) {
                loadThumbnail(photo)
            }?.also { bitmap ->
                gridThumbnailCache.put(cacheKey, bitmap)
            }
        }
    }

    /**
     * 刷新最新照片
     */
    fun refreshLatestPhoto() {
        viewModelScope.launch {
            if (!_retainInternalPhotos.value) {
                checkGalleryPermission(autoLoadSystemPhotos = false)
                if (hasGalleryPermission) {
                    val latest = repository.getLatestSystemPhoto()
                    _latestPhoto.value = latest
                    latest?.let { item ->
                        _systemPhotos.update { current ->
                            if (current.none { existing -> existing.id == item.id }) {
                                listOf(item) + current
                            } else {
                                current.map { existing -> if (existing.id == item.id) item else existing }
                            }
                        }
                    }
                } else {
                    _latestPhoto.value = null
                }
                if (!_isInitialized.value) {
                    _isInitialized.value = true
                    StartupTrace.mark("GalleryViewModel.isInitialized set to true")
                }
                return@launch
            }
            val photo = repository.getLatestPhoto()
            photo?.let { latest ->
                _latestPhoto.value = latest
                _photos.update { current ->
                    if (current.none { existing -> existing.id == latest.id }) {
                        listOf(latest) + current
                    } else {
                        current.map { existing -> if (existing.id == latest.id) latest else existing }
                    }
                }
                if (!isEditing && currentPhotoMetadataId == latest.id && latest.metadata != null) {
                    applyMetadataToEditState(latest.metadata)
                }
            }
            if (!_isInitialized.value) {
                _isInitialized.value = true
                StartupTrace.mark("GalleryViewModel.isInitialized set to true")
            }
        }
    }

    private fun applyPhotoMetadataUpdateToMemory(photoId: String, metadata: MediaMetadata) {
        _photos.update { current ->
            current.map { photo ->
                if (photo.id == photoId) photo.withMetadataSnapshot(metadata) else photo
            }
        }
        _latestPhoto.update { latest ->
            if (latest?.id == photoId) latest.withMetadataSnapshot(metadata) else latest
        }

        val isCurrentPhoto = getCurrentPhoto()?.id == photoId
        if (!isCurrentPhoto) return

        val previousMetadata = currentMediaMetadata
        val canRefreshRawDevelopState = rawDevelopEditStateMatches(previousMetadata)
        currentPhotoMetadataId = photoId
        currentMediaMetadata = metadata

        if (!isEditing) {
            applyMetadataToEditState(metadata)
        } else if (canRefreshRawDevelopState) {
            applyRawDevelopMetadataToEditState(metadata)
        }
    }

    private fun rawDevelopEditStateMatches(metadata: MediaMetadata?): Boolean {
        if (metadata == null) return false
        return editRawExposureCompensation.value == (metadata.rawExposureCompensation ?: 0f) &&
            editRawAutoExposure.value == (metadata.rawAutoExposure == true) &&
            editRawMeteringMode.value == (metadata.rawMeteringMode ?: metadata.capturedRawMeteringMode) &&
            editRawHighlightsAdjustment.value == (metadata.rawHighlightsAdjustment ?: 0f) &&
            editRawShadowsAdjustment.value == (metadata.rawShadowsAdjustment ?: 0f) &&
            editRawLensShadingCorrectionEnabled.value == resolveRawLensShadingCorrectionForEdit(metadata) &&
            editRawToneMappingParameters.value == metadata.rawToneMappingParameters
    }

    private fun resolveRawLensShadingCorrectionForEdit(metadata: MediaMetadata?): Boolean {
        return metadata?.rawLensShadingCorrectionEnabled
            ?: if (metadata?.isImported == true) true else userPreferencesRepository.current.rawLensShadingCorrectionEnabled
    }

    /**
     * 导入从系统相册分享的照片
     */
    fun importSharedImage(uri: Uri, onSuccess: (String) -> Unit = {}) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val photoId = GalleryManager.importPhoto(context, uri, null)
            if (photoId != null) {
                loadPhotos()
                selectedTab = GalleryTab.PHOTON
                setCurrentPhotoById(photoId)
                onSuccess(photoId)
            }
        }
    }

    /**
     * 批量导入从系统相册分享的照片
     */
    fun importSharedImages(uris: List<Uri>) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            var lastPhotoId: String? = null
            uris.forEach { uri ->
                val id = GalleryManager.importPhoto(context, uri, null)
                if (id != null) lastPhotoId = id
            }
            if (lastPhotoId != null) {
                loadPhotos()
                selectedTab = GalleryTab.PHOTON
                setCurrentPhotoById(lastPhotoId)
            }
        }
    }

    fun openExternalGalleryContent(
        uri: Uri,
        onSuccess: (GalleryTab, String) -> Unit,
        onFallback: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            PLog.d(TAG, "Open external gallery content: $uri")

            if (_retainInternalPhotos.value) {
                loadPhotos(reset = true)
                findPhotonPhotoBySourceUri(uri)?.let { existing ->
                    selectedTab = GalleryTab.PHOTON
                    setCurrentPhotoById(existing.id)
                    onSuccess(GalleryTab.PHOTON, existing.id)
                    return@launch
                }
            }

            val systemMedia = repository.getSystemMediaByUri(uri)
            if (systemMedia != null) {
                selectedTab = GalleryTab.SYSTEM
                upsertSystemMedia(systemMedia)
                setCurrentSystemPhotoById(systemMedia.id)
                onSuccess(GalleryTab.SYSTEM, systemMedia.id)

                if (hasGalleryPermission && _systemPhotos.value.size <= 1) {
                    loadSystemPhotos(reset = true)
                    setCurrentSystemPhotoById(systemMedia.id)
                }
                return@launch
            }

            if (!_retainInternalPhotos.value) {
                PLog.w(TAG, "Internal photo retention disabled; skipping external media import: $uri")
                onFallback()
                return@launch
            }

            val importedPhotoId = GalleryManager.importPhoto(context, uri, null)
            if (importedPhotoId != null) {
                loadPhotos(reset = true)
                selectedTab = GalleryTab.PHOTON
                setCurrentPhotoById(importedPhotoId)
                onSuccess(GalleryTab.PHOTON, importedPhotoId)
            } else {
                PLog.w(TAG, "Unable to open or import external gallery content: $uri")
                onFallback()
            }
        }
    }

    private fun upsertSystemMedia(media: MediaData) {
        _systemPhotos.update { current ->
            val existing = current.firstOrNull { it.id == media.id }
            val updatedMedia = if (existing != null) {
                media.copy(
                    metadata = media.metadata ?: existing.metadata,
                    relatedPhoto = existing.relatedPhoto
                )
            } else {
                media
            }
            (listOf(updatedMedia) + current.filterNot { it.id == media.id })
                .sortedByDescending { it.dateAdded }
        }
    }

    private fun unlinkTransientSystemPhoto(transientPhotoId: String) {
        _systemPhotos.update { current ->
            current.map { systemPhoto ->
                if (systemPhoto.relatedPhoto?.id == transientPhotoId) {
                    systemPhoto.copy(relatedPhoto = null)
                } else {
                    systemPhoto
                }
            }
        }
    }

    fun canOverwriteOriginal(photo: MediaData): Boolean {
        if (photo.isRawLikeMedia() || photo.uri.scheme != "content") return false
        if (photo.isVideo && !isVideoTransformerExportSupported()) return false
        return true
    }

    fun createOverwriteWriteRequest(photo: MediaData): android.app.PendingIntent? {
        val context = getApplication<Application>()
        if (GalleryManager.canWriteUriDirectly(context, photo.uri)) return null
        return GalleryManager.createWriteRequest(context, photo.uri)
    }

    private fun linkSystemPhotoToPhoton(systemPhotoId: String, photonPhoto: MediaData) {
        _systemPhotos.update { current ->
            current.map { systemPhoto ->
                if (systemPhoto.id == systemPhotoId) {
                    systemPhoto.copy(relatedPhoto = photonPhoto)
                } else {
                    systemPhoto
                }
            }
        }
    }

    private fun setCurrentSystemPhotoById(id: String) {
        val index = _systemPhotos.value.indexOfFirst { it.id == id }
        if (index != -1) {
            currentPhotoIndex = index
        }
    }

    private fun findPhotonPhotoBySourceUri(uri: Uri): MediaData? {
        val uriString = uri.toString()
        return _photos.value.firstOrNull { photo ->
            photo.sourceUri?.toString() == uriString ||
                photo.metadata?.sourceUri == uriString ||
                photo.metadata?.exportedUris?.contains(uriString) == true
        }
    }

    private fun loadSystemPhotoMetadataForEdit(photo: MediaData): MediaMetadata {
        val context = getApplication<Application>()
        return photo.relatedPhoto?.metadata
            ?: photo.metadata
            ?: runBlocking {
                withContext(Dispatchers.IO) {
                    val uriMetadata = MediaMetadata.fromUri(context, photo.uri)
                    uriMetadata.copy(
                        sourceUri = photo.uri.toString(),
                        mediaType = photo.mediaType,
                        width = photo.width.takeIf { it > 0 } ?: uriMetadata.width,
                        height = photo.height.takeIf { it > 0 } ?: uriMetadata.height,
                        mimeType = photo.mimeType ?: uriMetadata.mimeType,
                        durationMs = photo.durationMs
                    )
                }
            }.also { metadata ->
                photo.metadata = metadata
                _systemPhotos.update { current ->
                    current.map { if (it.id == photo.id) it.withMetadataSnapshot(metadata) else it }
                }
            }
    }

    /**
     * 加载当前照片的元数据
     */
    fun loadCurrentPhotoMetadata() {
        val photo = getCurrentPhoto() ?: return
        processingPhotos.value[photo.id]?.let { pending ->
            applyMetadataToEditState(pending.photo.metadata)
            // The complete metadata will be loaded after processing finishes.
            currentPhotoMetadataId = null
            return
        }

        // Photon 列表只携带轻量 metadata；只有 currentMediaMetadata 才代表详情所需完整 metadata 已加载。
        if (!isEditing && currentPhotoMetadataId == photo.id && currentMediaMetadata != null) {
            return
        }

        if (selectedTab == GalleryTab.SYSTEM) {
            photo.relatedPhoto?.metadata?.let { m ->
                currentPhotoMetadataId = photo.id
                applyMetadataToEditState(m)
                return
            }
            photo.metadata?.let { m ->
                currentPhotoMetadataId = photo.id
                applyMetadataToEditState(m)
                return
            }
        }

        viewModelScope.launch {
            val context = getApplication<Application>()

            // 在 IO 线程加载元数据
            val metadata = withContext(Dispatchers.IO) {
                if (selectedTab == GalleryTab.SYSTEM) {
                    MediaMetadata.fromUri(context, photo.uri)
                } else {
                    GalleryManager.loadMetadata(context, photo.id)
                }
            }

            // 在主线程更新状态
            applyMetadataToEditState(metadata)

            // 缓存到列表，避免下次滑动到这张图时重复加载
            if (metadata != null) {
                if (selectedTab == GalleryTab.SYSTEM) {
                    _systemPhotos.update { current ->
                        current.map { if (it.id == photo.id) it.withMetadataSnapshot(metadata) else it }
                    }
                } else {
                    _photos.update { current ->
                        current.map { if (it.id == photo.id) it.withMetadataSnapshot(metadata) else it }
                    }
                }
            }
        }
    }

    private fun MediaData.withMetadataSnapshot(metadata: MediaMetadata): MediaData {
        val resolvedWidth = metadata.width.takeIf { it > 0 } ?: width
        val resolvedHeight = metadata.height.takeIf { it > 0 } ?: height
        return copy(
            width = resolvedWidth,
            height = resolvedHeight,
            metadata = metadata
        )
    }

    private fun MediaData.isRawLikeMedia(): Boolean =
        isImage && GalleryRawSource.isImportable(displayName, mimeType)

    private fun restoreCropEditState(photo: MediaData?, metadata: MediaMetadata?) {
        if (metadata == null) {
            editCropRect.value = null
            editCropAspectOption.value = CropAspectOption.Free
            return
        }

        val baseWidth = metadata.width.takeIf { it > 0 } ?: photo?.width ?: 0
        val baseHeight = metadata.height.takeIf { it > 0 } ?: photo?.height ?: 0
        val (cw, ch) = PostEditGeometry.editedDimensions(
            baseWidth,
            baseHeight,
            metadata.postRotationDegrees,
            metadata.postStraightenDegrees
        )
        if (metadata.postCropRegion != null && cw > 0 && ch > 0) {
            val cropRect = RectF(
                metadata.postCropRegion.left.toFloat() / cw,
                metadata.postCropRegion.top.toFloat() / ch,
                metadata.postCropRegion.right.toFloat() / cw,
                metadata.postCropRegion.bottom.toFloat() / ch
            )
            editCropRect.value = normalizeEditCropRect(cropRect).also { normalized ->
                if (normalized != cropRect) {
                    PLog.w(TAG, "Normalized invalid crop edit state for ${photo?.id}: $cropRect -> $normalized")
                }
            }

            editCropAspectOption.value = CropAspectOption.Custom(
                metadata.postCropRegion.width().toFloat(),
                metadata.postCropRegion.height().toFloat()
            )
        } else {
            editCropRect.value = null
            editCropAspectOption.value = CropAspectOption.Free
        }
    }

    private fun applyMetadataToEditState(metadata: MediaMetadata?) {
        val photo = getCurrentPhoto()
        currentPhotoMetadataId = photo?.id
        currentMediaMetadata = metadata
        metadata?.let { m ->
            editFrameId.value = m.frameId
            editSharpening.value = m.sharpening ?: 0f
            editNoiseReduction.value = DenoiseStrength.clamp(m.noiseReduction)
            editChromaNoiseReduction.value = DenoiseStrength.clamp(m.chromaNoiseReduction)
            editRawImagingTuningJson.value = RawMgcTuningSnr.read(m.customProperties)?.imagingTuningJson
            photo?.let {
                photonDenoiseEditStrengths[it.id] = editNoiseReduction.value to editChromaNoiseReduction.value
            }
            editRawExposureCompensation.value = m.rawExposureCompensation ?: 0f
            editRawAutoExposure.value = m.rawAutoExposure == true
            editRawMeteringMode.value = m.rawMeteringMode ?: m.capturedRawMeteringMode
            editRawHighlightsAdjustment.value = m.rawHighlightsAdjustment ?: 0f
            editRawShadowsAdjustment.value = m.rawShadowsAdjustment ?: 0f
            editRawBlackPointCorrection.value = m.rawBlackPointCorrection ?: 0f
            editRawWhitePointCorrection.value = m.rawWhitePointCorrection ?: 0f
            editRawLensShadingCorrectionEnabled.value = resolveRawLensShadingCorrectionForEdit(m)
            editRawBlackLevelMode.value = m.rawBlackLevelMode ?: RawCfaCorrection.MODE_DEFAULT
            editRawCustomBlackLevel.value = m.rawCustomBlackLevel ?: 0f
            editRawWhiteLevelMode.value = m.rawWhiteLevelMode ?: RawWhiteLevelCorrection.MODE_DEFAULT
            editRawCustomWhiteLevel.value = m.rawCustomWhiteLevel ?: 0f
            editRawCfaCorrectionMode.value = m.rawCfaCorrectionMode ?: RawCfaCorrection.MODE_DEFAULT
            editRawDcpId.value = m.rawDcpId
            editRawCalibrationDcpId.value = m.rawCalibrationDcpId
            editRawEmbeddedDngProfileId.value = m.rawEmbeddedDngProfileId
            editRawHncsProfileId.value = HncsProfileManager.DEFAULT_PROFILE_ID
            editRawHncsRenderIntent.value = HncsRenderIntent.Standard
            editRawHncsFilmCurveMode.value = m.rawHncsFilmCurveMode
            editRawRenderingEngine.value = m.rawRenderingEngine
            editRawToneMappingParameters.value = m.rawToneMappingParameters
            editRawSpectralFilmStock.value = m.spectralFilmStock ?: "kodak_portra_400"
            editRawSpectralFilmPrint.value = m.spectralFilmPrint ?: "kodak_portra_endura"
            editRawSpectralFilmTuning.value = m.decodeSpectralFilmTuning()
            editRawFotufilmDocument.value = resolveEditFotufilmDocument(m)
            editRotationDegrees.value = PostEditGeometry.normalizeRotation(m.postRotationDegrees)
            editStraightenDegrees.value =
                PostEditGeometry.normalizeStraightenDegrees(m.postStraightenDegrees)
            editMirrorHorizontal.value = m.postMirrorHorizontal
            aiDenoiseApplied = m.hasAiDenoisedBase
            _editAiDenoiseEnabled.value = aiDenoiseApplied
            restoreCropEditState(photo, m)

        } ?: run {
            editRawImagingTuningJson.value = null
            editRotationDegrees.value = 0
            editStraightenDegrees.value = 0f
            editMirrorHorizontal.value = false
            aiDenoiseApplied = false
            _editAiDenoiseEnabled.value = false
            restoreCropEditState(photo, null)
        }
    }

    fun loadThumbnail(photo: MediaData): Bitmap? {
        val context = getApplication<Application>()
        return try {
            if (photo.isRawLikeMedia()) {
                return GalleryManager.loadBitmap(context, photo.thumbnailUri, maxEdge = 512, preserveHdr = false)
            }
            if (photo.thumbnailUri.scheme == "content") {
                context.contentResolver.loadThumbnail(photo.thumbnailUri, android.util.Size(512, 512), null)
            } else {
                val inputStream = context.contentResolver.openInputStream(photo.thumbnailUri)
                val options = BitmapFactory.Options().apply {
                    // PhotonCamera thumbnails are 512x512, no need to downsample much, but safe is better
                    inJustDecodeBounds = true
                    BitmapFactory.decodeStream(inputStream, null, this)
                    inputStream?.close()

                    inSampleSize = 1
                    if (outWidth > 1024 || outHeight > 1024) {
                        inSampleSize = 2
                    }
                    inJustDecodeBounds = false
                }
                val inputStream2 = context.contentResolver.openInputStream(photo.thumbnailUri)
                val bitmap = BitmapFactory.decodeStream(inputStream2, null, options)
                inputStream2?.close()
                bitmap
            }
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to load thumbnail for ${photo.id}", e)
            null
        }
    }

    /**
     * 进入多选模式
     */
    fun enterSelectionMode() {
        isSelectionMode = true
        selectedPhotos.clear()
    }

    /**
     * 退出多选模式
     */
    fun exitSelectionMode() {
        isSelectionMode = false
        selectedPhotos.clear()
    }

    /**
     * 切换照片选中状态
     */
    fun togglePhotoSelection(photo: MediaData) {
        if (selectedPhotos.contains(photo)) {
            selectedPhotos.remove(photo)
        } else {
            selectedPhotos.add(photo)
        }

        // 如果没有选中的照片，退出多选模式
        if (selectedPhotos.isEmpty()) {
            exitSelectionMode()
        }
    }

    /**
     * 按日期分组全选/取消全选，排除正在处理的照片。
     */
    fun togglePhotoGroupSelection(photos: List<MediaData>) {
        if (!isSelectionMode || _isExporting.value || _isPastingSettings.value) return
        val selectable = photos.filterNot { it.id in processingPhotos.value }
        if (selectable.isEmpty()) return

        val selectedIds = selectedPhotos.mapTo(mutableSetOf()) { it.id }
        if (selectable.all { it.id in selectedIds }) {
            val groupIds = selectable.mapTo(mutableSetOf()) { it.id }
            selectedPhotos.removeAll { it.id in groupIds }
        } else {
            selectedPhotos.addAll(selectable.filterNot { it.id in selectedIds })
        }
        if (selectedPhotos.isEmpty()) {
            exitSelectionMode()
        }
    }

    /**
     * 全选/取消全选
     */
    fun toggleSelectAll() {
        val selectable = _photos.value.filterNot { it.id in processingPhotos.value }
        if (selectedPhotos.size == selectable.size) {
            selectedPhotos.clear()
        } else {
            selectedPhotos.clear()
            selectedPhotos.addAll(selectable)
        }
    }

    /**
     * 设置当前查看的照片索引
     */
    fun setCurrentPhoto(index: Int) {
        val count = if (selectedTab == GalleryTab.PHOTON) _photos.value.size else currentPhotos.value.size
        currentPhotoIndex = index.coerceIn(0, (count - 1).coerceAtLeast(0))
        loadCurrentPhotoMetadata()
    }

    /**
     * 根据 ID 设置当前查看的照片
     */
    fun setCurrentPhotoById(id: String) {
        if (id in GalleryManager.processingPhotos.value) {
            selectedTab = GalleryTab.PHOTON
            _processingPhotos.value = _processingPhotos.value + GalleryManager.processingPhotos.value
            mergeProcessingPhotos()
            currentPhotoIndex = _photos.value.indexOfFirst { it.id == id }
            return
        }
        val index = currentPhotos.value.indexOfFirst { it.id == id }
        if (index != -1) {
            setCurrentPhoto(index)
        } else if (selectedTab == GalleryTab.SYSTEM) {
            val systemIndex = _systemPhotos.value.indexOfFirst { it.id == id }
            if (systemIndex != -1) {
                _activeSystemFilter.value = SystemGalleryFilter.All
                systemGalleryViewMode = SystemGalleryViewMode.PHOTOS
                setCurrentPhoto(systemIndex)
            }
        } else {
            // 如果 combine 后的列表还没更新，尝试从原始列表中查找
            val photoIndex = _photos.value.indexOfFirst { it.id == id }
            if (photoIndex != -1) {
                setCurrentPhoto(photoIndex)
            }
        }
    }

    /**
     * 获取当前照片
     */
    fun getCurrentPhoto(): MediaData? {
        return (if (selectedTab == GalleryTab.PHOTON) _photos.value else currentPhotos.value)
            .getOrNull(currentPhotoIndex)
    }

    /**
     * 获取删除系统相册照片的请求 PendingIntent（用于 Android 11+）
     *
     * @return PendingIntent 如果有导出的照片需要删除，返回 PendingIntent；否则返回 null
     */
    private suspend fun getDeleteRequest(photo: MediaData): android.app.PendingIntent? {
        val context = getApplication<Application>()
        return withContext(Dispatchers.IO) {
            GalleryManager.awaitDeferredRawDng(photo.id)
            val metadata = GalleryManager.loadMetadata(context, photo.id) ?: photo.metadata
            GalleryManager.createDeleteRequest(context, photo.id, metadata)
        }
    }

    /**
     * 请求删除照片
     *
     * 这个方法会：
     * 1. 如果 deleteExported == false，直接删除应用内部照片，不触发系统删除对话框
     * 2. 如果 deleteExported == true 且在 Android 11+ 上，检查是否有导出的照片需要删除
     * 3. 如果有导出的照片，设置 deletePendingIntent 和 pendingDeletePhoto，UI 层需要监听这些状态并启动删除确认对话框
     * 4. 如果没有导出的照片，或者在 Android 10 及以下，直接删除照片
     */
    fun requestDeletePhoto(photo: MediaData, deleteExported: Boolean = true) {
        if (selectedTab == GalleryTab.SYSTEM) {
            viewModelScope.launch {
                // ContentProvider / MediaStore 请求可能跨进程阻塞，不在主线程创建。
                val pendingIntent = withContext(Dispatchers.IO) {
                    GalleryManager.createSystemDeleteRequest(getApplication(), photo.uri)
                }
                if (pendingIntent != null) {
                    pendingDeleteSystemPhoto = photo
                    systemDeletePendingIntent = pendingIntent
                    PLog.d(TAG, "Set system delete pending intent for photo ${photo.id}")
                }
            }
            return
        }

        if (!deleteExported) {
            // 不删除系统相册照片，直接删除应用内部照片
            deletePhotoOnlyInternal(photo)
            return
        }

        viewModelScope.launch {
            // Android 11+: 在 IO 线程筛选 URI 并创建系统删除请求。
            val pendingIntent = getDeleteRequest(photo)

            if (pendingIntent != null) {
                // 有导出的照片，需要用户确认
                pendingDeletePhoto = photo
                deletePendingIntent = pendingIntent
                PLog.d(TAG, "Set delete pending intent for photo ${photo.id}")
            } else {
                // 没有需要系统确认的 MediaStore 项，直接删除 SAF 导出文件和应用内照片
                deletePhotoOnlyInternal(photo, deleteExportedDocuments = true)
            }
        }
    }

    /**
     * 仅删除应用内部照片（不删除系统相册）
     */
    private fun deletePhotoOnlyInternal(
        photo: MediaData,
        deleteExportedDocuments: Boolean = false
    ) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val success = withContext(Dispatchers.IO) {
                if (deleteExportedDocuments) {
                    GalleryManager.deleteExportedDocumentUris(context, photo.id)
                }
                GalleryManager.deletePhotoOnly(context, photo.id)
            }
            if (success) {
                removePhotonPhotosFromState(setOf(photo.id))
                loadPhotosInternal()
                // 如果删除的是当前照片，调整索引
                if (photo == getCurrentPhoto() && currentPhotoIndex >= _photos.value.size) {
                    currentPhotoIndex = (_photos.value.size - 1).coerceAtLeast(0)
                }
                PLog.d(TAG, "Photo deleted (app only): ${photo.id}")
            } else {
                PLog.e(TAG, "Failed to delete photo: ${photo.id}")
            }
        }
    }

    /**
     * 清除删除请求状态
     */
    fun clearDeleteRequest() {
        pendingDeletePhoto = null
        deletePendingIntent = null
        pendingDeleteSystemPhoto = null
        systemDeletePendingIntent = null
    }

    /**
     * 清除批量删除请求状态
     */
    fun clearBatchDeleteRequest() {
        pendingDeletePhotos = emptyList()
        batchDeletePendingIntent = null
    }

    /**
     * 仅删除应用内部的照片（在用户确认删除系统相册照片后调用）
     */
    fun deletePhotoAfterConfirmation(onComplete: (Boolean) -> Unit = {}) {
        val photo = pendingDeletePhoto ?: return
        viewModelScope.launch {
            val context = getApplication<Application>()
            val success = withContext(Dispatchers.IO) {
                GalleryManager.deleteExportedDocumentUris(context, photo.id)
                GalleryManager.deletePhotoOnly(context, photo.id)
            }
            if (success) {
                removePhotonPhotosFromState(setOf(photo.id))
                loadPhotosInternal()

                // 如果删除的是当前照片，调整索引
                if (photo == getCurrentPhoto() && currentPhotoIndex >= _photos.value.size) {
                    currentPhotoIndex = (_photos.value.size - 1).coerceAtLeast(0)
                }

                PLog.d(TAG, "Photo deleted after confirmation: ${photo.id}")
            }
            clearDeleteRequest()
            onComplete(success)
        }
    }

    /**
     * 系统相册照片删除确认后的回调
     */
    fun deleteSystemPhotoAfterConfirmation(onComplete: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            pendingDeleteSystemPhoto?.relatedPhoto?.takeIf { it.isVideo }?.let { relatedVideo ->
                withContext(Dispatchers.IO) {
                    GalleryManager.deletePhotoOnly(getApplication(), relatedVideo.id)
                }
                removePhotonPhotosFromState(setOf(relatedVideo.id))
                loadPhotosInternal()
            }
            pendingDeleteSystemPhoto?.let { removeSystemPhotosFromState(setOf(it.id)) }
            // 系统照片已经被 MediaStore 删除，我们只需要刷新列表
            loadSystemPhotosInternal()

            // 调整索引
            if (currentPhotoIndex >= currentPhotos.value.size) {
                currentPhotoIndex = (currentPhotos.value.size - 1).coerceAtLeast(0)
            }

            clearDeleteRequest()
            onComplete(true)
        }
    }

    /**
     * 设为连拍主图
     */
    fun setMainBurstPhoto(photo: MediaData, burstFile: File, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            val success = GalleryManager.setMainBurstPhoto(context, photo.id, burstFile)
            if (success) {
                photoRefreshKeys[photo.id] = System.currentTimeMillis()
                loadPhotos()
            }
            withContext(Dispatchers.Main) {
                onComplete(success)
            }
        }
    }

    /**
     * 批量删除选中的照片
     *
     * @param deleteExported 是否同时删除系统相册中的导出图片
     * - true: Android 11+ 会使用 MediaStore.createDeleteRequest 弹出系统确认对话框
     * - false: 只删除应用内部照片，不删除系统相册
     */
    fun deleteSelectedPhotos(deleteExported: Boolean = true) {
        val toDelete = selectedPhotos.toList()
        if (toDelete.isEmpty()) return

        if (selectedTab == GalleryTab.SYSTEM) {
            // 系统相册批量删除
            viewModelScope.launch {
                val context = getApplication<Application>()
                val uris = toDelete.mapNotNull { photo ->
                    val uri = photo.uri
                    if (uri.scheme == "content") uri else {
                        PLog.w(TAG, "Ignoring non-content URI in system delete: $uri")
                        null
                    }
                }

                if (uris.isEmpty()) {
                    exitSelectionMode()
                    return@launch
                }

                try {
                    val pendingIntent = MediaStore.createDeleteRequest(
                        context.contentResolver,
                        uris
                    )
                    pendingDeletePhotos = toDelete
                    batchDeletePendingIntent = pendingIntent
                    PLog.d(
                        TAG,
                        "Set system batch delete pending intent for ${toDelete.size} photos"
                    )
                } catch (e: Exception) {
                    PLog.e(TAG, "Failed to create system batch delete request", e)
                }
            }
            return
        }

        if (!deleteExported) {
            // 不删除系统相册照片，直接删除应用内部照片
            deleteBatchPhotosOnlyInternal(toDelete)
            return
        }

        // Android 11+: 收集所有导出的 URIs
        viewModelScope.launch {
            val context = getApplication<Application>()
            val allExportedUris = mutableListOf<Uri>()

            withContext(Dispatchers.IO) {
                toDelete.forEach { photo ->
                    GalleryManager.awaitDeferredRawDng(photo.id)
                    val metadata = GalleryManager.loadMetadata(context, photo.id)
                    metadata?.exportedUris?.forEach { uriString ->
                        try {
                            allExportedUris.add(uriString.toUri())
                        } catch (e: Exception) {
                            PLog.e(TAG, "Invalid URI: $uriString", e)
                        }
                    }
                    val sourceUri = metadata?.sourceUri
                    val shouldDeleteSourceUri = metadata != null &&
                        !metadata.isImported &&
                        !sourceUri.isNullOrBlank() &&
                        metadata.mediaType == MediaType.VIDEO
                    if (shouldDeleteSourceUri) {
                        try {
                            allExportedUris.add(sourceUri.toUri())
                        } catch (e: Exception) {
                            PLog.e(TAG, "Invalid sourceUri: $sourceUri", e)
                        }
                    }
                }
            }

            if (allExportedUris.isNotEmpty()) {
                // MediaStore 导出项需要系统确认；SAF 文档会在最终删除时直接处理
                val pendingIntent = withContext(Dispatchers.IO) {
                    GalleryManager.createDeleteRequest(context, allExportedUris)
                }
                if (pendingIntent != null) {
                    pendingDeletePhotos = toDelete
                    batchDeletePendingIntent = pendingIntent
                    PLog.d(TAG, "Set batch delete pending intent for ${toDelete.size} photos")
                } else {
                    // 没有需要系统确认的 MediaStore 项，直接删除应用内照片
                    deleteBatchPhotosOnlyInternal(toDelete, deleteExportedDocuments = true)
                }
            } else {
                // 没有导出的照片，直接删除应用内照片
                deleteBatchPhotosOnlyInternal(toDelete)
            }
        }
    }

    /**
     * 仅删除应用内部照片（批量，不删除系统相册）
     */
    private fun deleteBatchPhotosOnlyInternal(
        photos: List<MediaData>,
        deleteExportedDocuments: Boolean = false
    ) {
        viewModelScope.launch {
            val context = getApplication<Application>()
            var deletedCount = 0
            val deletedIds = mutableSetOf<String>()

            withContext(Dispatchers.IO) {
                photos.forEach { photo ->
                    if (deleteExportedDocuments) {
                        GalleryManager.deleteExportedDocumentUris(context, photo.id)
                    }
                    val success = GalleryManager.deletePhotoOnly(context, photo.id)
                    if (success) {
                        deletedCount++
                        deletedIds.add(photo.id)
                    }
                }
            }

            exitSelectionMode()
            removePhotonPhotosFromState(deletedIds)
            loadPhotosInternal()
            PLog.d(TAG, "Batch deleted $deletedCount photos (app only)")
        }
    }

    /**
     * 批量删除确认后的回调（在用户确认删除系统相册照片后调用）
     */
    fun deleteBatchPhotosAfterConfirmation(onComplete: (Int) -> Unit = {}) {
        val photos = pendingDeletePhotos
        if (photos.isEmpty()) return

        viewModelScope.launch {
            if (selectedTab == GalleryTab.SYSTEM) {
                val relatedPhotonVideos = photos.mapNotNull { it.relatedPhoto }.filter { it.isVideo }
                if (relatedPhotonVideos.isNotEmpty()) {
                    val context = getApplication<Application>()
                    withContext(Dispatchers.IO) {
                        relatedPhotonVideos.forEach { GalleryManager.deletePhotoOnly(context, it.id) }
                    }
                    removePhotonPhotosFromState(relatedPhotonVideos.map { it.id }.toSet())
                    loadPhotosInternal()
                }
                removeSystemPhotosFromState(photos.map { it.id }.toSet())
                // 系统相册刷新
                loadSystemPhotosInternal()
            } else {
                // 原有的内部照片删除逻辑
                val context = getApplication<Application>()
                var deletedCount = 0
                val deletedIds = mutableSetOf<String>()

                withContext(Dispatchers.IO) {
                    photos.forEach { photo ->
                        GalleryManager.deleteExportedDocumentUris(context, photo.id)
                        val success = GalleryManager.deletePhotoOnly(context, photo.id)
                        if (success) {
                            deletedCount++
                            deletedIds.add(photo.id)
                        }
                    }
                }
                removePhotonPhotosFromState(deletedIds)
                loadPhotosInternal()
                PLog.d(TAG, "Batch deleted $deletedCount internal photos after confirmation")
            }

            exitSelectionMode()
            clearBatchDeleteRequest()
            onComplete(photos.size)
        }
    }

    /**
     * 获取 Motion Photo 视频文件
     */
    fun getMotionPhotoVideo(photo: MediaData): File? {
        val context = getApplication<Application>()
        val videoFile = GalleryManager.getVideoFile(context, photo.id)
        return if (videoFile.exists()) videoFile else null
    }

    /**
     * 分享照片
     */
    fun sharePhoto(photo: MediaData) {
        viewModelScope.launch {
            _isSharing.value = true
            try {
                val context = getApplication<Application>()
                val shareRequest = prepareShareRequest(photo)
                if (shareRequest != null) {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = shareRequest.mimeType
                        putExtra(Intent.EXTRA_STREAM, shareRequest.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(
                        Intent.createChooser(shareIntent, null).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            } finally {
                _isSharing.value = false
            }
        }
    }

    /**
     * 批量分享选中的照片
     */
    fun shareSelectedPhotos() {
        val photosToShare = selectedPhotos.toList()
        if (photosToShare.isEmpty()) return

        viewModelScope.launch {
            _isSharing.value = true
            try {
                val context = getApplication<Application>()
                val requests = photosToShare.mapNotNull { prepareShareRequest(it) }
                if (requests.isNotEmpty()) {
                    val uris = ArrayList(requests.map { it.uri })
                    val mimeType = if (requests.any { it.mimeType.startsWith("video/") }) {
                        "*/*"
                    } else {
                        "image/jpeg"
                    }

                    val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                        type = mimeType
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(shareIntent, null).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                }
            } finally {
                _isSharing.value = false
            }
        }
    }

    private fun applyRawDevelopMetadataToEditState(metadata: MediaMetadata) {
        editRawExposureCompensation.value = metadata.rawExposureCompensation ?: 0f
        editRawAutoExposure.value = metadata.rawAutoExposure == true
        editRawMeteringMode.value = metadata.rawMeteringMode ?: metadata.capturedRawMeteringMode
        editRawHighlightsAdjustment.value = metadata.rawHighlightsAdjustment ?: 0f
        editRawShadowsAdjustment.value = metadata.rawShadowsAdjustment ?: 0f
        editRawLensShadingCorrectionEnabled.value = resolveRawLensShadingCorrectionForEdit(metadata)
        editRawToneMappingParameters.value = metadata.rawToneMappingParameters
    }

    data class DetailZoomSnapshot(
        val photoId: String,
        val userZoom: Float,
        val focusNormalizedX: Float,
        val focusNormalizedY: Float,
    )

    private var detailZoomSnapshot: DetailZoomSnapshot? = null
    private var pendingEditInitialZoom: DetailZoomSnapshot? = null

    fun updateDetailZoomSnapshot(
        photoId: String,
        userZoom: Float,
        focusNormalizedX: Float,
        focusNormalizedY: Float,
    ) {
        detailZoomSnapshot = if (userZoom > 1.01f) {
            DetailZoomSnapshot(
                photoId = photoId,
                userZoom = userZoom,
                focusNormalizedX = focusNormalizedX.coerceIn(0f, 1f),
                focusNormalizedY = focusNormalizedY.coerceIn(0f, 1f),
            )
        } else {
            detailZoomSnapshot?.takeUnless { it.photoId == photoId }
        }
    }

    fun clearDetailZoomSnapshot(photoId: String) {
        if (detailZoomSnapshot?.photoId == photoId) {
            detailZoomSnapshot = null
        }
    }

    fun consumePendingEditInitialZoom(photoId: String): DetailZoomSnapshot? {
        val pending = pendingEditInitialZoom
        pendingEditInitialZoom = null
        return pending?.takeIf { it.photoId == photoId }
    }

    /**
     * 进入编辑模式
     */
    fun enterEditMode() {
        val targetPhoto = getCurrentPhoto() ?: return
        val editPhotoId = (targetPhoto.relatedPhoto ?: targetPhoto).id
        pendingEditInitialZoom = detailZoomSnapshot?.takeIf {
            it.photoId == editPhotoId || it.photoId == targetPhoto.id
        }?.copy(photoId = editPhotoId)
        editVideoSourceProfile = null
        editVideoProfileDetected = false
        editVideoProfileOverride = null

        if (currentMediaMetadata == null || currentPhotoMetadataId != targetPhoto.id) {
            val context = getApplication<Application>()
            val metadata = if (selectedTab == GalleryTab.PHOTON) {
                runBlocking {
                    withContext(Dispatchers.IO) {
                        GalleryManager.loadMetadata(context, targetPhoto.id)
                    }
                }
            } else {
                loadSystemPhotoMetadataForEdit(targetPhoto)
            }
            applyMetadataToEditState(metadata)
        }

        isEditing = true
        editSyncAdjustmentsToLut = false
        _preferredEditPresetId.value = null
        publishEditLook(restoreEditLook(currentMediaMetadata), targetPhoto.isVideo)
        val defaultSharpening = if (isRawMedia(targetPhoto) && currentMediaMetadata?.hasAiDenoisedBase != true) {
            RawSharpeningDefaults.DEFAULT_STRENGTH
        } else {
            0f
        }
        val preferredBokehStyle = userPreferencesRepository.current.defaultBokehStyle
        // 从当前元数据恢复编辑状态
        currentMediaMetadata?.let { metadata ->
            editFrameId.value = metadata.frameId
            editApplyEffectsToVideo.value = metadata.applyEffectsToVideo
            
            if (!targetPhoto.isVideo) {
                editRawDcpId.value = metadata.rawDcpId
                editRawCalibrationDcpId.value = metadata.rawCalibrationDcpId
                editRawEmbeddedDngProfileId.value = metadata.rawEmbeddedDngProfileId
                editRawHncsProfileId.value = HncsProfileManager.DEFAULT_PROFILE_ID
                editRawHncsRenderIntent.value = HncsRenderIntent.Standard
                editRawHncsFilmCurveMode.value = metadata.rawHncsFilmCurveMode
                editRawBaselineLutId.value = metadata.baselineLutId
                editRawRenderingEngine.value = metadata.rawRenderingEngine
                editRawToneMappingParameters.value = metadata.rawToneMappingParameters
                editRawSpectralFilmStock.value = metadata.spectralFilmStock ?: "kodak_portra_400"
                editRawSpectralFilmPrint.value = metadata.spectralFilmPrint ?: "kodak_portra_endura"
                editRawSpectralFilmTuning.value = metadata.decodeSpectralFilmTuning()
                editRawFotufilmDocument.value = resolveEditFotufilmDocument(metadata)
                editRotationDegrees.value =
                    PostEditGeometry.normalizeRotation(metadata.postRotationDegrees)
                editStraightenDegrees.value =
                    PostEditGeometry.normalizeStraightenDegrees(metadata.postStraightenDegrees)
                editMirrorHorizontal.value = metadata.postMirrorHorizontal
                restoreCropEditState(targetPhoto, metadata)
                editSharpening.value = metadata.sharpening ?: defaultSharpening
                editNoiseReduction.value = DenoiseStrength.clamp(
                    metadata.noiseReduction
                )
                editChromaNoiseReduction.value = DenoiseStrength.clamp(
                    metadata.chromaNoiseReduction
                )
                editRawExposureCompensation.value = metadata.rawExposureCompensation ?: 0f
                editRawAutoExposure.value = metadata.rawAutoExposure == true
                editRawMeteringMode.value = metadata.rawMeteringMode ?: metadata.capturedRawMeteringMode
                editRawHighlightsAdjustment.value = metadata.rawHighlightsAdjustment ?: 0f
                editRawShadowsAdjustment.value = metadata.rawShadowsAdjustment ?: 0f
                editRawBlackPointCorrection.value = metadata.rawBlackPointCorrection ?: 0f
                editRawWhitePointCorrection.value = metadata.rawWhitePointCorrection ?: 0f
                editRawLensShadingCorrectionEnabled.value = resolveRawLensShadingCorrectionForEdit(metadata)
                editRawBlackLevelMode.value = metadata.rawBlackLevelMode ?: RawCfaCorrection.MODE_DEFAULT
                editRawCustomBlackLevel.value = metadata.rawCustomBlackLevel ?: 0f
                editRawWhiteLevelMode.value = metadata.rawWhiteLevelMode ?: RawWhiteLevelCorrection.MODE_DEFAULT
                editRawCustomWhiteLevel.value = metadata.rawCustomWhiteLevel ?: 0f
                editRawCfaCorrectionMode.value = metadata.rawCfaCorrectionMode ?: RawCfaCorrection.MODE_DEFAULT
                editRawDROMode.value = RawProcessingPreferences.DROMode.fromPersistedName(metadata.droMode).name
                editComputationalAperture.value = metadata.computationalAperture
                editBokehStyle.value = if ((metadata.computationalAperture ?: 0f) > 0f) {
                    BokehStyle.fromPersistedName(metadata.computationalBokehStyle)
                } else {
                    preferredBokehStyle
                }
                editDepthModel.value = metadata.bokehDepthModel
                editFocusPointX.value = metadata.focusPointX
                editFocusPointY.value = metadata.focusPointY
            }
        } ?: run {
            editFrameId.value = null
            editApplyEffectsToVideo.value = false
            
            if (!targetPhoto.isVideo) {
                editSharpening.value = defaultSharpening
                editNoiseReduction.value = 0f
                editChromaNoiseReduction.value = 0f
                editRawExposureCompensation.value = 0f
                editRawAutoExposure.value = false
                editRawMeteringMode.value = null
                editRawHighlightsAdjustment.value = 0f
                editRawShadowsAdjustment.value = 0f
                editRawBlackPointCorrection.value = 0f
                editRawWhitePointCorrection.value = 0f
                editRawLensShadingCorrectionEnabled.value = userPreferencesRepository.current.rawLensShadingCorrectionEnabled
                editRawBlackLevelMode.value = RawCfaCorrection.MODE_DEFAULT
                editRawCustomBlackLevel.value = 0f
                editRawWhiteLevelMode.value = RawWhiteLevelCorrection.MODE_DEFAULT
                editRawCustomWhiteLevel.value = 0f
                editRawCfaCorrectionMode.value = RawCfaCorrection.MODE_DEFAULT
                editRawDROMode.value = "OFF"
                editRawDcpId.value = null
                editRawCalibrationDcpId.value = null
                editRawEmbeddedDngProfileId.value = null
                editRawHncsProfileId.value = HncsProfileManager.DEFAULT_PROFILE_ID
                editRawHncsRenderIntent.value = HncsRenderIntent.Standard
                editRawHncsFilmCurveMode.value = HncsFilmCurveMode.Standard
                editRawBaselineLutId.value = null
                editRawRenderingEngine.value = RawRenderingEngine.Standard
                editRawToneMappingParameters.value = RawToneMappingParameters.DEFAULT
                editRawSpectralFilmStock.value = "kodak_portra_400"
                editRawSpectralFilmPrint.value = "kodak_portra_endura"
                editRawSpectralFilmTuning.value = SpectralFilmTuning.DEFAULT
                editRawFotufilmDocument.value = null
                editRotationDegrees.value = 0
                editStraightenDegrees.value = 0f
                editMirrorHorizontal.value = false
                editComputationalAperture.value = null
                editBokehStyle.value = preferredBokehStyle
                editDepthModel.value = DepthModel.DEPTH_ANYTHING_V3
                editFocusPointX.value = null
                editFocusPointY.value = null
                restoreCropEditState(targetPhoto, null)
            }
        }

        // Resolve the source from the file before exposing the video effect to the player.
        val manualProfile = VideoColorMetadata.manualProfile(currentMediaMetadata?.customProperties)
        if (targetPhoto.isVideo) {
            viewModelScope.launch {
                val detectedProfile = withContext(Dispatchers.IO) {
                    VideoColorMetadata.readProfile(getApplication(), targetPhoto.sourceUri ?: targetPhoto.uri)
                }
                if (!isEditing || getCurrentPhoto()?.id != targetPhoto.id) return@launch
                editVideoProfileDetected = detectedProfile != null
                editVideoProfileOverride = manualProfile.takeIf { detectedProfile == null }
                editVideoSourceProfile = detectedProfile ?: manualProfile ?: VideoLogProfile.OFF
                clearIncompatibleVideoLut()
            }
        }
    }

    fun prepareCurrentPhotoForEdit(
        index: Int,
        onReady: () -> Unit,
        onFailure: () -> Unit = {}
    ) {
        prepareEditJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                setCurrentPhoto(index)
                val requestedPhoto = getCurrentPhoto()
                if (requestedPhoto == null || requestedPhoto.id in processingPhotos.value) {
                    onFailure()
                    return@launch
                }

                preparingEditPhotoId = requestedPhoto.id
                val requestedTab = selectedTab
                val sourceId = requestedPhoto.relatedPhoto?.id ?: requestedPhoto.id
                val deferredRawDngPending = GalleryManager.isDeferredRawDngPending(sourceId)
                if (deferredRawDngPending || GalleryManager.isDeferredCaptureWorkPending(sourceId)) {
                    GalleryManager.awaitDeferredRawDng(sourceId)
                    if (deferredRawDngPending) {
                        val dngAvailable = withContext(Dispatchers.IO) {
                            GalleryManager.getDngFile(getApplication(), sourceId).isFile
                        }
                        if (!dngAvailable) {
                            onFailure()
                            return@launch
                        }
                    }
                }
                if (selectedTab != requestedTab || getCurrentPhoto()?.id != requestedPhoto.id) return@launch
                val prepared = preparePhotoForEdit(requestedPhoto)
                if (prepared) {
                    enterEditMode()
                    onReady()
                } else {
                    onFailure()
                }
            } finally {
                if (prepareEditJob === coroutineContext[Job]) {
                    prepareEditJob = null
                    preparingEditPhotoId = null
                }
            }
        }
        prepareEditJob = job
        job.start()
    }

    private suspend fun preparePhotoForEdit(photo: MediaData): Boolean {
        val context = getApplication<Application>()
        if (selectedTab == GalleryTab.SYSTEM && photo.isRawLikeMedia()) {
            if (!_retainInternalPhotos.value) {
                val importedPhotoId = GalleryManager.importPhoto(context, photo.uri, null)
                if (importedPhotoId == null) {
                    PLog.w(TAG, "Unable to import transient system RAW for editing: ${photo.uri}")
                    return false
                }
                transientEditImportedPhotoId = importedPhotoId
                if (GalleryManager.getOriginalImageFile(context, importedPhotoId) == null &&
                    GalleryManager.getDngFile(context, importedPhotoId).isFile
                ) {
                    if (!GalleryManager.ensureOriginalImageForEdit(context, importedPhotoId)) {
                        PLog.w(TAG, "Unable to decode transient RAW DNG for editing: $importedPhotoId")
                        transientEditImportedPhotoId = null
                        withContext(Dispatchers.IO) {
                            GalleryManager.deletePhotoOnly(context, importedPhotoId)
                        }
                        return false
                    }
                }
                val metadata = GalleryManager.loadMetadata(context, importedPhotoId)
                val photoFile = GalleryManager.getOriginalImageFile(context, importedPhotoId)
                    ?: GalleryManager.getPhotoFile(context, importedPhotoId)
                val thumbnailFile = GalleryManager.getThumbnailFile(context, importedPhotoId)
                val transientPhoto = MediaData(
                    id = importedPhotoId,
                    uri = Uri.fromFile(photoFile),
                    thumbnailUri = Uri.fromFile(thumbnailFile),
                    displayName = photo.displayName,
                    dateAdded = photo.dateAdded,
                    size = photo.size,
                    width = metadata?.width?.takeIf { it > 0 } ?: photo.width,
                    height = metadata?.height?.takeIf { it > 0 } ?: photo.height,
                    mediaType = photo.mediaType,
                    mimeType = photo.mimeType,
                    sourceUri = photo.uri,
                    metadata = metadata,
                )
                linkSystemPhotoToPhoton(photo.id, transientPhoto)
                metadata?.let { applyMetadataToEditState(it) }
                return true
            }

            loadPhotos(reset = true)
            val importedPhotoId = photo.relatedPhoto?.id
                ?: findPhotonPhotoBySourceUri(photo.uri)?.id
                ?: GalleryManager.importPhoto(context, photo.uri, null)

            if (importedPhotoId == null) {
                PLog.w(TAG, "Unable to import system RAW for editing: ${photo.uri}")
                return false
            }

            if (GalleryManager.getOriginalImageFile(context, importedPhotoId) == null &&
                GalleryManager.getDngFile(context, importedPhotoId).isFile
            ) {
                if (!GalleryManager.ensureOriginalImageForEdit(context, importedPhotoId)) {
                    PLog.w(TAG, "Unable to decode imported RAW DNG for editing: $importedPhotoId")
                    return false
                }
            }

            loadPhotos(reset = true)
            val importedPhoto = _photos.value.firstOrNull { it.id == importedPhotoId }
            if (importedPhoto != null) {
                linkSystemPhotoToPhoton(photo.id, importedPhoto)
            }
            GalleryManager.loadMetadata(context, importedPhotoId)?.let { metadata ->
                applyPhotoMetadataUpdateToMemory(importedPhotoId, metadata)
                applyMetadataToEditState(metadata)
                _photos.value.firstOrNull { it.id == importedPhotoId }?.let { updatedPhoto ->
                    linkSystemPhotoToPhoton(photo.id, updatedPhoto)
                }
            }
            return true
        }

        val targetPhotoId = photo.relatedPhoto?.id ?: photo.id
        if (GalleryManager.getOriginalImageFile(context, targetPhotoId) == null &&
            GalleryManager.getDngFile(context, targetPhotoId).isFile
        ) {
            if (!GalleryManager.ensureOriginalImageForEdit(context, targetPhotoId)) {
                PLog.w(TAG, "Unable to decode RAW DNG for editing: $targetPhotoId")
                return false
            }
            GalleryManager.loadMetadata(context, targetPhotoId)?.let { metadata ->
                applyPhotoMetadataUpdateToMemory(targetPhotoId, metadata)
                applyMetadataToEditState(metadata)
            }
            invalidatePreviewCache(targetPhotoId)
            photoRefreshKeys[targetPhotoId] = System.currentTimeMillis()
        }
        return true
    }

    /**
     * 退出编辑模式
     */
    fun exitEditMode() {
        pendingEditInitialZoom = null
        val editingPhotoId = getCurrentPhoto()?.let { it.relatedPhoto ?: it }?.id
        val transientIdToDelete = transientEditImportedPhotoId
        transientEditImportedPhotoId = null
        if (transientIdToDelete != null) {
            unlinkTransientSystemPhoto(transientIdToDelete)
        }
        val canceledBokehJob = bokehJob
        bokehJob = null
        pendingBokehModelChange = null
        canceledBokehJob?.cancel()
        _isBokehProcessing.value = false
        viewModelScope.launch {
            canceledBokehJob?.join()
            if (transientIdToDelete != null) {
                withContext(Dispatchers.IO) {
                    GalleryManager.deletePhotoOnly(getApplication(), transientIdToDelete)
                }
            } else if (editingPhotoId != null && !isEditing) {
                withContext(Dispatchers.IO) {
                    GalleryManager.deleteEditBokehFile(getApplication(), editingPhotoId)
                }
            }
        }
        isEditing = false
        editVideoSourceProfile = null
        editVideoProfileDetected = false
        editVideoProfileOverride = null
        editSyncAdjustmentsToLut = false
        _preferredEditPresetId.value = null
        editLutLoadJob?.cancel()
        _editLook.value = GalleryEditLook()
        editFrameId.value = null
        editApplyEffectsToVideo.value = false
        editCropRect.value = null
        editCropAspectOption.value = CropAspectOption.Free
        editRotationDegrees.value = 0
        editStraightenDegrees.value = 0f
        editMirrorHorizontal.value = false
        editRawExposureCompensation.value = 0f
        editRawAutoExposure.value = false
        editRawMeteringMode.value = null
        editRawHighlightsAdjustment.value = 0f
        editRawShadowsAdjustment.value = 0f
        editRawBlackPointCorrection.value = 0f
        editRawWhitePointCorrection.value = 0f
        editRawLensShadingCorrectionEnabled.value = true
        editRawBlackLevelMode.value = RawCfaCorrection.MODE_DEFAULT
        editRawCustomBlackLevel.value = 0f
        editRawWhiteLevelMode.value = RawWhiteLevelCorrection.MODE_DEFAULT
        editRawCustomWhiteLevel.value = 0f
        editRawCfaCorrectionMode.value = RawCfaCorrection.MODE_DEFAULT
        editRawDROMode.value = "OFF"
        editRawDcpId.value = null
        editRawCalibrationDcpId.value = null
        editRawEmbeddedDngProfileId.value = null
        editRawHncsProfileId.value = HncsProfileManager.DEFAULT_PROFILE_ID
        editRawHncsRenderIntent.value = HncsRenderIntent.Standard
        editRawHncsFilmCurveMode.value = HncsFilmCurveMode.Standard
        editRawBaselineLutId.value = null
        editRawRenderingEngine.value = RawRenderingEngine.Standard
        editRawToneMappingParameters.value = RawToneMappingParameters.DEFAULT
        editRawSpectralFilmStock.value = null
        editRawSpectralFilmPrint.value = null
        editRawSpectralFilmTuning.value = SpectralFilmTuning.DEFAULT
        editRawFotufilmDocument.value = null
    }

    fun setSyncAdjustmentsToLut(enabled: Boolean) {
        val lutId = editLook.value.lutId
        editSyncAdjustmentsToLut = enabled && lutId != null && lutId != "none" && !PhotoColorMatch.isId(lutId)
    }

    suspend fun loadLutRecipe(lutId: String): ColorRecipeParams =
        withContext(Dispatchers.IO) {
            contentRepository.lutManager.loadColorRecipeParams(lutId)
        }

    fun applyEditedLutRecipe(
        lutId: String,
        previousParams: ColorRecipeParams,
        updatedParams: ColorRecipeParams
    ) {
        val look = editLook.value
        if (look.lutId != lutId) return
        val changedFields = updatedParams.changedRecipeFields(previousParams)
        if (changedFields.isEmpty()) return
        _editLook.value = look.withLutRecipeUpdate(updatedParams, changedFields)
    }

    private fun loadEditLutRecipe(lutId: String?): ColorRecipeParams =
        lutId?.let { id ->
            runBlocking(Dispatchers.IO) {
                contentRepository.lutManager.loadColorRecipeParams(id)
            }
        } ?: ColorRecipeParams.DEFAULT

    private fun restoreEditLook(metadata: MediaMetadata?): GalleryEditLook {
        val lutId = CameraPreset.normalizeLutId(metadata?.lutId)
        val recipe = metadata?.colorRecipeParams?.deepCopy() ?: loadEditLutRecipe(lutId)
        val edits = PhotoColorRecipeEdits.fromJson(metadata?.photoColorRecipeEdits)
            ?: if (lutId == null) {
                PhotoColorRecipeEdits.withoutLut(recipe)
            } else {
                // 旧照片只记录合成结果。保留拍摄时的外观，后续只跟踪明确的照片调节。
                PhotoColorRecipeEdits(base = recipe)
            }
        return GalleryEditLook(lutId = lutId, recipe = recipe, edits = edits)
    }

    private fun publishEditLook(look: GalleryEditLook, loadConfig: Boolean) {
        editLutLoadJob?.cancel()
        val id = look.lutId
        if (id == null || !loadConfig) {
            _editLook.value = look
            return
        }
        _editLook.value = look.copy(isLutConfigLoading = true)
        editLutLoadJob = viewModelScope.launch {
            val config = withContext(Dispatchers.IO) {
                contentRepository.lutManager.loadLut(id)
            }
            _editLook.update { it.copy(lutConfig = config, isLutConfigLoading = false) }
        }
    }

    fun updatePhotoRecipeParams(update: (ColorRecipeParams) -> ColorRecipeParams) {
        val recipe = editLook.value.recipe
        updatePhotoRecipeParams(recipe, update(recipe))
    }

    fun updatePhotoRecipeParams(displayed: ColorRecipeParams, params: ColorRecipeParams) {
        val changedFields = params.changedRecipeFields(displayed)
        if (changedFields.isEmpty()) return
        val look = editLook.value
        val recipe = look.recipe.copyRecipeFields(params, changedFields)
        _editLook.value = look.withPhotoRecipe(recipe, changedFields)
    }

    fun resetPhotoRecipeParams() {
        _editLook.update { it.resetPhotoRecipe() }
    }

    /**
     * 设置 LUT
     */
    private val _isAiColorMatching = MutableStateFlow(false)
    val isAiColorMatching = _isAiColorMatching.asStateFlow()

    /**
     * Matches the photo's colors to the reference of [source] with
     * [com.hinnka.mycamera.ml.AiColorMatcher] and selects the result as this photo's filter. A newly
     * picked image is first saved as a [ColorMatchReferenceStore] record so it can be reused. The
     * LUT belongs to the photo only ([PhotoColorMatch]); it is stored in the photo's directory,
     * with the id of the reference record it was made from, not in the filter library.
     */
    fun applyAiColorMatch(photo: MediaData, source: ColorMatchReferenceStore.Source, onComplete: (Boolean) -> Unit) {
        if (_isAiColorMatching.value || !requireEditPurchase()) return
        _isAiColorMatching.value = true
        viewModelScope.launch {
            val lutId = withContext(Dispatchers.IO) {
                val context = getApplication<Application>()
                var content: Bitmap? = null
                var reference: Bitmap? = null
                try {
                    content = GalleryManager.loadOriginalBitmap(context, photo.id, AI_COLOR_MATCH_MAX_EDGE)
                        ?: GalleryManager.loadBitmap(context, photo.uri, AI_COLOR_MATCH_MAX_EDGE)
                        ?: error("Failed to load photo ${photo.id}")
                    val record = when (source) {
                        is ColorMatchReferenceStore.Source.NewImage ->
                            ColorMatchReferenceStore.add(context, source.uri)
                                ?: error("Failed to save reference image")
                        is ColorMatchReferenceStore.Source.Saved -> source.reference
                    }
                    reference = GalleryManager.loadBitmap(context, Uri.fromFile(record.file), AI_COLOR_MATCH_MAX_EDGE)
                        ?: error("Failed to load reference image ${record.id}")
                    val cube = com.hinnka.mycamera.ml.AiColorMatcher.createCube(context, content, reference, "AI color match")
                    val version = System.currentTimeMillis()
                    val file = GalleryManager.getAiColorMatchFile(context, photo.id, version)
                    val converted = FileOutputStream(file).use { output ->
                        com.hinnka.mycamera.lut.LutConverter.convertCubeToplut(cube.byteInputStream(), output)
                    }
                    check(converted) { "Failed to convert AI color match LUT" }
                    GalleryManager.getAiColorMatchReferenceFile(context, photo.id, version).writeText(record.id)
                    // Keep the match the saved metadata still refers to until the edit is saved.
                    val savedVersion = PhotoColorMatch.parse(GalleryManager.loadMetadata(context, photo.id)?.lutId)
                        ?.takeIf { it.photoId == photo.id }?.version
                    GalleryManager.deleteAiColorMatchFiles(context, photo.id, setOfNotNull(version, savedVersion))
                    PhotoColorMatch.lutId(photo.id, version)
                } catch (e: Exception) {
                    PLog.e(TAG, "AI color match failed", e)
                    null
                } finally {
                    content?.recycle()
                    reference?.recycle()
                }
            }
            _isAiColorMatching.value = false
            if (lutId != null) setEditLut(lutId)
            onComplete(lutId != null)
        }
    }

    /** Id of the reference record the AI color match [lutId] was made from, if known. */
    suspend fun aiColorMatchReferenceId(lutId: String?): String? {
        val ref = PhotoColorMatch.parse(lutId) ?: return null
        return withContext(Dispatchers.IO) {
            val file = GalleryManager.getAiColorMatchReferenceFile(getApplication(), ref.photoId, ref.version)
            file.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        }
    }

    fun deleteColorMatchReference(id: String) {
        viewModelScope.launch {
            ColorMatchReferenceStore.delete(getApplication(), id)
        }
    }

    fun setEditLut(selectedId: String?) {
        val lutId = CameraPreset.normalizeLutId(selectedId)
        val look = editLook.value
        val isVideo = getCurrentPhoto()?.isVideo == true
        if (look.lutId == lutId) return
        if (lutId != null && isVideo &&
            (editVideoSourceProfile == null || selectableEditLuts.none { it.id == lutId })
        ) return
        editSyncAdjustmentsToLut = false
        publishEditLook(look.switchLut(lutId, loadEditLutRecipe(lutId)), isVideo)
    }

    /**
     * 预览下一个滤镜（不切换）
     */
    fun peekNextLut(): LutInfo? {
        val availableLuts = selectableEditLuts
        if (availableLuts.isEmpty()) return null
        val currentLut = editLook.value.lutId ?: "none"
        val currentIndex = availableLuts.indexOfFirst { it.id == currentLut }
        val nextIndex = (currentIndex + 1) % availableLuts.size
        return availableLuts[nextIndex]
    }

    /**
     * 预览上一个滤镜（不切换）
     */
    fun peekPreviousLut(): LutInfo? {
        val availableLuts = selectableEditLuts
        if (availableLuts.isEmpty()) return null
        val currentLut = editLook.value.lutId ?: "none"
        val currentIndex = availableLuts.indexOfFirst { it.id == currentLut }
        val prevIndex = if (currentIndex <= 0) availableLuts.size - 1 else currentIndex - 1
        return availableLuts[prevIndex]
    }

    fun switchToNextLut(): LutInfo? {
        val nextLut = peekNextLut() ?: return null
        setEditLut(nextLut.id)
        return nextLut
    }

    fun switchToPreviousLut(): LutInfo? {
        val previousLut = peekPreviousLut() ?: return null
        setEditLut(previousLut.id)
        return previousLut
    }


    /**
     * 设置边框
     */
    fun setEditFrame(frameId: String?) {
        editFrameId.value = frameId
    }

    suspend fun getEditCustomProperties(frameId: String): Map<String, String> {
        return contentRepository.frameManager.loadCustomProperties(frameId)
    }

    /**
     * 保存当前边框的自定义属性到持久化存储
     */
    fun saveEditCustomProperties(properties: Map<String, String>) {
        currentMediaMetadata = currentMediaMetadata?.let { current ->
            current.copy(
                customProperties = RawMgcTuningSnr.preserveCaptureProperties(current.customProperties, properties),
            )
        }
        viewModelScope.launch {
            editFrameId.value?.let {
                contentRepository.frameManager.saveCustomProperties(
                    it,
                    RawMgcTuningSnr.preserveCaptureProperties(emptyMap(), properties),
                )
            }
        }
    }

    /**
     * 复制当前编辑页中实际生效的后期设置。RAW 开发参数与裁剪/旋转等几何变换刻意不进入
     * 剪贴板，避免粘贴后改变目标照片的 RAW 开发结果或覆盖目标照片自身的构图与方向。
     *
     * 色彩配方保存为当前有效值，而不是继续引用 LUT 的默认值，确保复制后即使 LUT
     * 的全局配方发生变化，粘贴结果仍与复制时看到的画面一致。
     */
    fun copyCurrentEditSettings(customProperties: Map<String, String>) {
        val sourceIsRaw = getCurrentPhoto()?.let(::isRawMedia) == true
        val look = editLook.value
        val lutId = PhotoColorMatch.transferable(look.lutId)
        copiedEditSettings = CopiedEditSettings(
            metadata = MediaMetadata(
                lutId = lutId,
                colorRecipeParams = look.recipe.deepCopy(),
                photoColorRecipeEdits = look.copiedRecipeEdits(lutId),
                sharpening = editSharpening.value.takeUnless { sourceIsRaw },
                noiseReduction = editNoiseReduction.value.takeUnless { sourceIsRaw },
                chromaNoiseReduction =
                    editChromaNoiseReduction.value.takeUnless { sourceIsRaw },
                frameId = editFrameId.value,
                customProperties = RawMgcTuningSnr.stripCaptureProperties(customProperties) -
                    VideoColorMetadata.OVERRIDE_KEY,
                computationalAperture = editComputationalAperture.value,
                computationalBokehStyle = editBokehStyle.value.persistedName,
                computationalDepthModel = editDepthModel.value.persistedName,
                focusPointX = editFocusPointX.value,
                focusPointY = editFocusPointY.value,
                applyEffectsToVideo = editApplyEffectsToVideo.value
            )
        )
        _hasCopiedEditSettings.value = true
    }

    /**
     * 以 [base] 为底，用当前编辑页实际生效的设置生成预设。
     *
     * 照片携带的 LUT、色彩配方、独立效果与边框总是覆盖底稿。RAW 开发参数仅在源照片为 RAW
     * 时覆盖，非 RAW 照片没有这些参数，保留底稿值。
     */
    fun createPresetFromCurrentEdit(base: CameraPreset): CameraPreset {
        val currentPhoto = getCurrentPhoto()
        val isVideo = currentPhoto?.isVideo == true
        val sourcePhoto = currentPhoto?.let { it.relatedPhoto ?: it }
        val sourceIsRaw = !isVideo && sourcePhoto?.let(::isRawMedia) == true
        val look = editLook.value
        val effectiveRecipe = look.recipe
        val lookPreset = base.copy(
            lutId = PhotoColorMatch.transferable(look.lutId),
            colorRecipe = effectiveRecipe.withoutIndependentEffects(),
            effects = effectiveRecipe.toEffectParams(),
            frameId = if (isVideo) base.frameId else editFrameId.value,
        )
        if (!sourceIsRaw) return lookPreset

        val toneMapping = editRawToneMappingParameters.value
        val lensId = currentMediaMetadata?.cameraId ?: sourcePhoto.metadata?.cameraId
        val calibrationUnchanged =
            editRawCalibrationDcpId.value == base.rawCalibrationDcpIdForLens(lensId)
        val resolvedAdaptiveExposureMode = if (toneMapping.monochromeMode) {
            base.rawAdaptiveExposureMode
        } else {
            CameraPreset.normalizeRawAdaptiveExposureMode(
                toneMapping.adaptiveExposureMode.persistedValue
            ).persistedValue
        }
        val resolvedAutoExposureEnabled = if (toneMapping.monochromeMode ||
            toneMapping.adaptiveExposureMode == RawAdaptiveExposureMode.OFF
        ) {
            editRawAutoExposure.value
        } else {
            base.rawAutoExposureEnabled
        }
        val resolvedMeteringMode = (editRawMeteringMode.value ?: MeteringMode.SYSTEM_DEFAULT).name
        return lookPreset.copy(
            rawAdaptiveExposureMode = resolvedAdaptiveExposureMode,
            rawAutoExposureEnabled = resolvedAutoExposureEnabled,
            rawMeteringMode = resolvedMeteringMode,
            rawDcpId = editRawDcpId.value,
            rawDcpIdsByLens = emptyMap(),
            rawCalibrationDcpId = if (calibrationUnchanged) {
                base.rawCalibrationDcpId
            } else {
                editRawCalibrationDcpId.value
            },
            rawCalibrationDcpIdsByLens = if (calibrationUnchanged) {
                base.rawCalibrationDcpIdsByLens
            } else {
                emptyMap()
            },
            rawHncsProfileId = editRawHncsProfileId.value,
            rawHncsRenderIntent = editRawHncsRenderIntent.value.assetValue,
            rawHncsFilmCurveMode = editRawHncsFilmCurveMode.value.persistedValue,
            rawRenderingEngine = editRawRenderingEngine.value.name,
            rawMaxSharpening = editSharpening.value,
            rawMaxNoiseReduction = editNoiseReduction.value,
            rawMaxChromaNoiseReduction = editChromaNoiseReduction.value,
            rawExposureCompensation = editRawExposureCompensation.value,
            rawHighlightsAdjustment = editRawHighlightsAdjustment.value,
            rawShadowsAdjustment = editRawShadowsAdjustment.value,
            rawBlackPointCorrection = editRawBlackPointCorrection.value,
            rawWhitePointCorrection = editRawWhitePointCorrection.value,
            rawFilmToneMap = toneMapping.useFilmToneMap,
            rawLumixPhotoStyle = toneMapping.lumixPhotoStyle.assetName,
            rawCanonPictureStyle = toneMapping.canonPictureStyle.persistedValue,
            rawCanonExposureCompensationEv = toneMapping.canonExposureCompensationEv,
            rawLumixColorMatchingEnabled = toneMapping.lumixColorMatchingEnabled,
            rawHncsColorMatchingEnabled = toneMapping.hncsColorMatchingEnabled,
            rawCanonUseR5ColorMatrix = toneMapping.canonUseR5ColorMatrix,
            rawLeicaUseM9ColorMatrix = toneMapping.leicaUseM9ColorMatrix,
            rawOppoMasterVignetteEnabled = toneMapping.oppoMasterVignetteEnabled,
            rawAgxBlackRelativeExposure = toneMapping.agxBlackRelativeExposure,
            rawAgxWhiteRelativeExposure = toneMapping.agxWhiteRelativeExposure,
            rawAgxToe = toneMapping.agxToe,
            rawAgxShoulder = toneMapping.agxShoulder,
            rawFilmicBlackRelativeExposure = toneMapping.filmicBlackRelativeExposure,
            rawFilmicWhiteRelativeExposure = toneMapping.filmicWhiteRelativeExposure,
            rawSpectralFilmStock = editRawSpectralFilmStock.value,
            rawSpectralFilmPrint = editRawSpectralFilmPrint.value,
            rawFotufilmDocument = FotufilmDocumentStorage.encode(editRawFotufilmDocument.value),
            rawBaselineLutId = editRawBaselineLutId.value,
        )
    }

    fun loadPresetPreviewThumbnail(photo: MediaData): Bitmap? {
        val context = getApplication<Application>()
        if (photo.isVideo) return loadThumbnail(photo)
        val sourcePhoto = photo.relatedPhoto ?: photo
        return try {
            GalleryManager.loadOriginalBitmap(
                context = context,
                photoId = sourcePhoto.id,
                maxEdge = 320,
                preserveHdr = false,
            ) ?: GalleryManager.loadBitmap(
                context = context,
                uri = sourcePhoto.uri,
                maxEdge = 320,
                preserveHdr = false,
            ) ?: loadThumbnail(photo)
        } catch (e: Exception) {
            PLog.w(TAG, "Failed to load clean preset preview thumbnail for ${photo.id}", e)
            loadThumbnail(photo)
        }
    }

    fun applyPresetToCurrentEdit(
        preset: CameraPreset,
        photo: MediaData,
        onRawDevelopChanged: () -> Unit = {},
    ) {
        val sourcePhoto = photo.relatedPhoto ?: photo
        val isVideo = photo.isVideo
        val sourceIsRaw = !isVideo && isRawMedia(sourcePhoto)
        if (!preset.isAvailableInMode(sourceIsRaw)) return

        val lutId = CameraPreset.normalizeLutId(preset.lutId)
        if (isVideo && lutId != null &&
            (editVideoSourceProfile == null || selectableEditLuts.none { it.id == lutId })
        ) {
            return
        }

        val presetRecipe = preset.effects.applyTo(preset.colorRecipe).deepCopy()
        editSyncAdjustmentsToLut = false
        _preferredEditPresetId.value = preset.id
        publishEditLook(GalleryEditLook.fromPreset(lutId, presetRecipe), loadConfig = isVideo)

        if (!isVideo) {
            editFrameId.value = preset.frameId
        }

        if (!sourceIsRaw) return

        val targetEngine = RawRenderingEngine.fromPersistedName(preset.rawRenderingEngine)
        val targetDcpId = preset.rawDcpId
        val targetCalibrationDcpId = preset.rawCalibrationDcpIdForLens(
            currentMediaMetadata?.cameraId ?: sourcePhoto.metadata?.cameraId
        )
        val targetHncsFilmCurveMode = HncsFilmCurveMode.fromPersistedValue(preset.rawHncsFilmCurveMode)
        val targetSharpening = RawSharpeningDefaults.normalize(preset.rawMaxSharpening)
        val targetNoiseReduction = RawDenoiseDefaults.normalize(preset.rawMaxNoiseReduction)
        val targetChromaNoiseReduction = RawDenoiseDefaults.normalize(preset.rawMaxChromaNoiseReduction)
        val targetExposure = preset.rawExposureCompensation
        val targetHighlights = preset.rawHighlightsAdjustment
        val targetShadows = preset.rawShadowsAdjustment
        val targetBlacks = preset.rawBlackPointCorrection
        val targetWhites = preset.rawWhitePointCorrection
        val isMonochrome = editRawToneMappingParameters.value.monochromeMode
        val targetAdaptiveExposureMode = if (isMonochrome) {
            RawAdaptiveExposureMode.OFF
        } else {
            preset.resolvedRawAdaptiveExposureMode()
        }
        val targetAutoExposure = if (isMonochrome) {
            preset.rawAutoExposureEnabled
        } else {
            targetAdaptiveExposureMode == RawAdaptiveExposureMode.OFF && preset.rawAutoExposureEnabled
        }
        val capturedMeteringMode = (currentMediaMetadata ?: sourcePhoto.metadata)?.capturedRawMeteringMode
        val targetMeteringMode = preset.resolvedRawMeteringMode().let { mode ->
            if (capturedMeteringMode == null && mode == MeteringMode.SYSTEM_DEFAULT) {
                null
            } else {
                mode
            }
        }
        val targetToneMapping = editRawToneMappingParameters.value
            .withAdaptiveExposureMode(targetAdaptiveExposureMode)
            .withEngineToneCurveFrom(preset.rawEngineToneCurve())
            .copy(
                useFilmToneMap = preset.rawFilmToneMap,
                lumixPhotoStyle = LumixPhotoStyle.fromPersistedValue(preset.rawLumixPhotoStyle),
                canonPictureStyle = CanonPictureStyle.fromPersistedValue(preset.rawCanonPictureStyle),
                canonExposureCompensationEv = preset.rawCanonExposureCompensationEv,
                lumixColorMatchingEnabled = preset.rawLumixColorMatchingEnabled,
                hncsColorMatchingEnabled = preset.rawHncsColorMatchingEnabled,
                canonUseR5ColorMatrix = preset.rawCanonUseR5ColorMatrix,
                leicaUseM9ColorMatrix = preset.rawLeicaUseM9ColorMatrix,
                oppoMasterVignetteEnabled = preset.rawOppoMasterVignetteEnabled,
            )
            .normalized()
        val targetSpectralFilmStock = preset.rawSpectralFilmStock ?: "kodak_portra_400"
        val targetSpectralFilmPrint = preset.rawSpectralFilmPrint ?: "kodak_portra_endura"
        val targetFotufilmDocument = FotufilmDocumentStorage.decode(
            preset.rawFotufilmDocument,
            "preset ${preset.id}"
        ) ?: if (targetEngine.isFotufilm) {
            FotufilmDocumentStorage.defaultDocument()
        } else {
            null
        }
        val targetBaselineLutId = CameraPreset.normalizeLutId(preset.rawBaselineLutId)

        val rawDevelopChanged =
            editRawRenderingEngine.value != targetEngine ||
                editRawDcpId.value != targetDcpId ||
                editRawCalibrationDcpId.value != targetCalibrationDcpId ||
                editRawHncsFilmCurveMode.value != targetHncsFilmCurveMode ||
                editSharpening.value != targetSharpening ||
                editNoiseReduction.value != targetNoiseReduction ||
                editChromaNoiseReduction.value != targetChromaNoiseReduction ||
                editRawExposureCompensation.value != targetExposure ||
                editRawAutoExposure.value != targetAutoExposure ||
                editRawMeteringMode.value != targetMeteringMode ||
                editRawHighlightsAdjustment.value != targetHighlights ||
                editRawShadowsAdjustment.value != targetShadows ||
                editRawBlackPointCorrection.value != targetBlacks ||
                editRawWhitePointCorrection.value != targetWhites ||
                editRawToneMappingParameters.value.normalized() != targetToneMapping ||
                editRawSpectralFilmStock.value != targetSpectralFilmStock ||
                editRawSpectralFilmPrint.value != targetSpectralFilmPrint ||
                editRawFotufilmDocument.value != targetFotufilmDocument
        val baselineChanged = editRawBaselineLutId.value != targetBaselineLutId

        editRawRenderingEngine.value = targetEngine
        editRawDcpId.value = targetDcpId
        editRawCalibrationDcpId.value = targetCalibrationDcpId
        editRawHncsProfileId.value = HncsProfileManager.DEFAULT_PROFILE_ID
        editRawHncsRenderIntent.value = HncsRenderIntent.Standard
        editRawHncsFilmCurveMode.value = targetHncsFilmCurveMode
        editSharpening.value = targetSharpening
        editNoiseReduction.value = targetNoiseReduction
        editChromaNoiseReduction.value = targetChromaNoiseReduction
        editRawExposureCompensation.value = targetExposure
        editRawAutoExposure.value = targetAutoExposure
        editRawMeteringMode.value = targetMeteringMode
        editRawHighlightsAdjustment.value = targetHighlights
        editRawShadowsAdjustment.value = targetShadows
        editRawBlackPointCorrection.value = targetBlacks
        editRawWhitePointCorrection.value = targetWhites
        editRawToneMappingParameters.value = targetToneMapping
        editRawSpectralFilmStock.value = targetSpectralFilmStock
        editRawSpectralFilmPrint.value = targetSpectralFilmPrint
        editRawFotufilmDocument.value = targetFotufilmDocument
        editRawBaselineLutId.value = targetBaselineLutId

        if (rawDevelopChanged) {
            persistCurrentRawEditMetadata(sourcePhoto) { success ->
                if (success) onRawDevelopChanged()
            }
        } else if (baselineChanged) {
            persistCurrentRawEditMetadata(sourcePhoto)
        }
    }

    fun matchesCurrentEditPreset(
        preset: CameraPreset,
        isRaw: Boolean,
        isVideo: Boolean,
        lensId: String?,
    ): Boolean {
        if (!preset.isAvailableInMode(isRaw)) return false
        val look = editLook.value
        val presetLutId = CameraPreset.normalizeLutId(preset.lutId)
        if (CameraPreset.normalizeLutId(look.lutId) != presetLutId) return false
        if (!look.recipe.withoutIndependentEffects().isSameAs(preset.colorRecipe.withoutIndependentEffects())) {
            return false
        }
        if (look.recipe.toEffectParams() != preset.effects) return false
        if (!isVideo && editFrameId.value != preset.frameId) return false
        if (!isRaw) return true

        val targetEngine = RawRenderingEngine.fromPersistedName(preset.rawRenderingEngine)
        val tone = editRawToneMappingParameters.value
        val targetAdaptiveExposureMode = if (tone.monochromeMode) {
            RawAdaptiveExposureMode.OFF
        } else {
            preset.resolvedRawAdaptiveExposureMode()
        }
        val autoExposureMatches = if (tone.monochromeMode || targetAdaptiveExposureMode == RawAdaptiveExposureMode.OFF) {
            editRawAutoExposure.value == preset.rawAutoExposureEnabled
        } else {
            true
        }
        val meteringModeMatches =
            (editRawMeteringMode.value ?: MeteringMode.SYSTEM_DEFAULT) == preset.resolvedRawMeteringMode()
        val targetFotufilmDocument = FotufilmDocumentStorage.decode(
            preset.rawFotufilmDocument,
            "preset ${preset.id}"
        ) ?: if (targetEngine.isFotufilm) FotufilmDocumentStorage.defaultDocument() else null
        return editRawRenderingEngine.value == targetEngine &&
            tone.adaptiveExposureMode == targetAdaptiveExposureMode &&
            autoExposureMatches &&
            meteringModeMatches &&
            editRawDcpId.value == preset.rawDcpId &&
            editRawCalibrationDcpId.value == preset.rawCalibrationDcpIdForLens(lensId) &&
            editRawHncsFilmCurveMode.value == HncsFilmCurveMode.fromPersistedValue(preset.rawHncsFilmCurveMode) &&
            RawSharpeningDefaults.normalize(editSharpening.value) == RawSharpeningDefaults.normalize(preset.rawMaxSharpening) &&
            RawDenoiseDefaults.normalize(editNoiseReduction.value) == RawDenoiseDefaults.normalize(preset.rawMaxNoiseReduction) &&
            RawDenoiseDefaults.normalize(editChromaNoiseReduction.value) == RawDenoiseDefaults.normalize(preset.rawMaxChromaNoiseReduction) &&
            editRawExposureCompensation.value == preset.rawExposureCompensation &&
            editRawHighlightsAdjustment.value == preset.rawHighlightsAdjustment &&
            editRawShadowsAdjustment.value == preset.rawShadowsAdjustment &&
            editRawBlackPointCorrection.value == preset.rawBlackPointCorrection &&
            editRawWhitePointCorrection.value == preset.rawWhitePointCorrection &&
            tone.useFilmToneMap == preset.rawFilmToneMap &&
            tone.lumixPhotoStyle == LumixPhotoStyle.fromPersistedValue(preset.rawLumixPhotoStyle) &&
            tone.canonPictureStyle == CanonPictureStyle.fromPersistedValue(preset.rawCanonPictureStyle) &&
            tone.canonExposureCompensationEv == preset.rawCanonExposureCompensationEv &&
            tone.lumixColorMatchingEnabled == preset.rawLumixColorMatchingEnabled &&
            tone.hncsColorMatchingEnabled == preset.rawHncsColorMatchingEnabled &&
            tone.canonUseR5ColorMatrix == preset.rawCanonUseR5ColorMatrix &&
            tone.leicaUseM9ColorMatrix == preset.rawLeicaUseM9ColorMatrix &&
            tone.oppoMasterVignetteEnabled == preset.rawOppoMasterVignetteEnabled &&
            tone.engineToneCurve() == preset.rawEngineToneCurve() &&
            (editRawSpectralFilmStock.value ?: "kodak_portra_400") == (preset.rawSpectralFilmStock ?: "kodak_portra_400") &&
            (editRawSpectralFilmPrint.value ?: "kodak_portra_endura") == (preset.rawSpectralFilmPrint ?: "kodak_portra_endura") &&
            editRawFotufilmDocument.value == targetFotufilmDocument &&
            CameraPreset.normalizeLutId(editRawBaselineLutId.value) == CameraPreset.normalizeLutId(preset.rawBaselineLutId)
    }

    /**
     * 从详情页复制照片已经保存的后期设置。
     */
    fun copyPhotoSettings(
        photo: MediaData,
        onComplete: (Boolean) -> Unit = {}
    ) {
        if (!_retainInternalPhotos.value) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val sourcePhoto = photo.relatedPhoto ?: photo
                val sourceIsRaw = isRawMedia(photo)
                val metadata = withContext(Dispatchers.IO) {
                    GalleryManager.loadMetadata(context, sourcePhoto.id)
                        ?: sourcePhoto.metadata
                        ?: photo.metadata
                        ?: if (selectedTab == GalleryTab.SYSTEM) {
                            MediaMetadata.fromUri(context, photo.uri)
                        } else {
                            null
                        }
                } ?: run {
                    onComplete(false)
                    return@launch
                }
                val look = restoreEditLook(metadata)
                val lutId = PhotoColorMatch.transferable(look.lutId)
                val hasRecipe = metadata.colorRecipeParams != null || look.lutId != null

                copiedEditSettings = CopiedEditSettings(
                    metadata = MediaMetadata(
                        lutId = lutId,
                        colorRecipeParams = look.recipe.deepCopy().takeIf { hasRecipe },
                        photoColorRecipeEdits = if (hasRecipe) look.copiedRecipeEdits(lutId) else null,
                        sharpening = metadata.sharpening.takeUnless { sourceIsRaw },
                        noiseReduction = metadata.noiseReduction.takeUnless { sourceIsRaw },
                        chromaNoiseReduction =
                            metadata.chromaNoiseReduction.takeUnless { sourceIsRaw },
                        frameId = metadata.frameId,
                        customProperties = metadata.customProperties - VideoColorMetadata.OVERRIDE_KEY,
                        computationalAperture = metadata.computationalAperture,
                        computationalBokehStyle = metadata.computationalBokehStyle,
                        computationalDepthModel = metadata.computationalDepthModel,
                        focusPointX = metadata.focusPointX,
                        focusPointY = metadata.focusPointY,
                        applyEffectsToVideo = metadata.applyEffectsToVideo
                    )
                )
                _hasCopiedEditSettings.value = true
                onComplete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to copy settings from photo ${photo.id}", e)
                onComplete(false)
            }
        }
    }

    /**
     * 将已复制设置放入当前编辑态；返回边框自定义属性供编辑页同步本地预览状态。
     */
    fun pasteCopiedEditSettingsToCurrentEdit(): Map<String, String>? {
        if (isSavingEditMetadata) return null
        val copied = copiedEditSettings ?: return null
        val settings = copied.metadata
        val canPasteBokeh = canPasteBokehSettings(settings)

        editSyncAdjustmentsToLut = false

        publishEditLook(restoreEditLook(settings), getCurrentPhoto()?.isVideo == true)
        editFrameId.value = settings.frameId
        val targetIsRaw = getCurrentPhoto()?.let(::isRawMedia) == true
        if (!targetIsRaw) {
            settings.sharpening?.let { editSharpening.value = it }
            settings.noiseReduction?.let {
                editNoiseReduction.value = DenoiseStrength.clamp(it)
            }
            settings.chromaNoiseReduction?.let {
                editChromaNoiseReduction.value = DenoiseStrength.clamp(it)
            }
        }
        if (canPasteBokeh) {
            editComputationalAperture.value = settings.computationalAperture
            editBokehStyle.value = BokehStyle.fromPersistedName(settings.computationalBokehStyle)
            editFocusPointX.value = settings.focusPointX
            editFocusPointY.value = settings.focusPointY
        }
        editApplyEffectsToVideo.value = settings.applyEffectsToVideo
        val targetMetadata = currentMediaMetadata ?: MediaMetadata()
        val properties = RawMgcTuningSnr.preserveCaptureProperties(
            original = targetMetadata.customProperties,
            edited = settings.customProperties,
        )
        currentMediaMetadata = targetMetadata.copy(customProperties = properties)

        clearIncompatibleVideoLut()
        if (canPasteBokeh) setDepthModel(settings.bokehDepthModel)
        return properties
    }

    private fun ColorRecipeParams.deepCopy(): ColorRecipeParams {
        return copy(
            masterCurvePoints = masterCurvePoints?.copyOf(),
            redCurvePoints = redCurvePoints?.copyOf(),
            greenCurvePoints = greenCurvePoints?.copyOf(),
            blueCurvePoints = blueCurvePoints?.copyOf()
        )
    }

    private fun GalleryEditLook.copiedRecipeEdits(transferableLutId: String?): String =
        (if (transferableLutId == lutId) edits else PhotoColorRecipeEdits.withoutLut(recipe)).toJson()

    /**
     * 设置锐化强度
     */
    fun setSharpening(value: Float) {
        editSharpening.value = value
    }

    /**
     * 设置降噪强度
     */
    fun setNoiseReduction(value: Float) {
        editNoiseReduction.value = DenoiseStrength.clamp(value)
    }

    /**
     * 设置减少杂色强度
     */
    fun setChromaNoiseReduction(value: Float) {
        if (hasAppliedAiDenoise() && !requireEditPurchase()) return
        editChromaNoiseReduction.value = DenoiseStrength.clamp(value)
    }

    /**
     * 更新当前 RAW 照片的 imaging tuning 快照（用于亮度降噪分层曲线细节调整）。
     */
    fun setRawImagingTuningJson(json: String?) {
        if (hasAppliedAiDenoise() && !requireEditPurchase()) return
        editRawImagingTuningJson.value = json?.takeIf(String::isNotBlank)
    }

    private suspend fun loadRawBaselineRecipeParams(lutId: String?): ColorRecipeParams? {
        return lutId?.let {
            contentRepository.lutManager.loadColorRecipeParams(
                it,
                BaselineColorCorrectionTarget.RAW
            )
        }
    }

    private fun persistRawEditMetadata(
        mediaData: MediaData,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        val sharpening = editSharpening.value
        val noiseReduction = editNoiseReduction.value
        val chromaNoiseReduction = editChromaNoiseReduction.value
        val rawImagingTuningJson = editRawImagingTuningJson.value
        val exposure = editRawExposureCompensation.value
        val highlights = editRawHighlightsAdjustment.value
        val shadows = editRawShadowsAdjustment.value
        val blackPoint = editRawBlackPointCorrection.value
        val whitePoint = editRawWhitePointCorrection.value
        val lensShadingCorrectionEnabled = editRawLensShadingCorrectionEnabled.value
        val droMode = editRawDROMode.value
        val blackLevelMode = editRawBlackLevelMode.value
        val customBlackLevel = editRawCustomBlackLevel.value
        val whiteLevelMode = editRawWhiteLevelMode.value
        val customWhiteLevel = editRawCustomWhiteLevel.value
        val cfaCorrectionMode = editRawCfaCorrectionMode.value
        val dcpId = editRawDcpId.value
        val calibrationDcpId = editRawCalibrationDcpId.value
        val embeddedDngProfileId = editRawEmbeddedDngProfileId.value
        val hncsProfileId = editRawHncsProfileId.value
        val hncsRenderIntent = editRawHncsRenderIntent.value
        val hncsFilmCurveMode = editRawHncsFilmCurveMode.value
        val baselineLutId = editRawBaselineLutId.value
        val rawColorEngine = editRawRenderingEngine.value
        val rawToneMappingParameters = editRawToneMappingParameters.value.normalized()
        val spectralFilmStock = editRawSpectralFilmStock.value
        val spectralFilmPrint = editRawSpectralFilmPrint.value
        val spectralFilmTuning = editRawSpectralFilmTuning.value
        val fotufilmDocument = editRawFotufilmDocument.value

        viewModelScope.launch {
            val context = getApplication<Application>()
            val baselineRecipeParams = loadRawBaselineRecipeParams(baselineLutId)
            PLog.d(
                TAG,
                "persist RAW edit metadata: ${mediaData.id}, dro=$droMode, noise=$noiseReduction, " +
                    "chromaNoise=$chromaNoiseReduction, " +
                    "profileToneMap=${rawToneMappingParameters.profileToneMapMode}"
            )
            val updated = GalleryManager.updateMetadata(context, mediaData.id) { current ->
                current.copy(
                    sharpening = sharpening,
                    noiseReduction = noiseReduction,
                    chromaNoiseReduction = chromaNoiseReduction,
                    customProperties = RawMgcTuningSnr.writeImagingTuning(
                        current.customProperties,
                        rawImagingTuningJson,
                    ).let { props ->
                        if (rawToneMappingParameters.monochromeMode) {
                            props + mapOf(
                                MonochromeConfig.CUSTOM_PROPERTY_FILTER to rawToneMappingParameters.monochromeFilter.id,
                                MonochromeConfig.CUSTOM_PROPERTY_CURVE to rawToneMappingParameters.monochromeToneStyle.id,
                            )
                        } else {
                            props
                        }
                    },
                    rawExposureCompensation = exposure,
                    rawAutoExposure = editRawAutoExposure.value &&
                        rawToneMappingParameters.adaptiveExposureMode == RawAdaptiveExposureMode.OFF,
                    rawMeteringMode = editRawMeteringMode.value,
                    rawHighlightsAdjustment = highlights,
                    rawShadowsAdjustment = shadows,
                    rawBlackPointCorrection = blackPoint,
                    rawWhitePointCorrection = whitePoint,
                    rawLensShadingCorrectionEnabled = lensShadingCorrectionEnabled,
                    rawBlackLevelMode = blackLevelMode,
                    rawCustomBlackLevel = customBlackLevel,
                    rawWhiteLevelMode = whiteLevelMode,
                    rawCustomWhiteLevel = customWhiteLevel,
                    rawCfaCorrectionMode = cfaCorrectionMode,
                    droMode = droMode,
                    rawDcpId = dcpId,
                    rawCalibrationDcpId = calibrationDcpId,
                    rawEmbeddedDngProfileId = embeddedDngProfileId,
                    rawHncsProfileId = hncsProfileId,
                    rawHncsRenderIntent = hncsRenderIntent,
                    rawHncsFilmCurveMode = hncsFilmCurveMode,
                    baselineTarget = baselineLutId?.let { BaselineColorCorrectionTarget.RAW },
                    baselineLutId = baselineLutId,
                    baselineColorRecipeParams = baselineRecipeParams,
                    rawRenderingEngine = rawColorEngine,
                    rawToneMappingParameters = rawToneMappingParameters,
                    spectralFilmStock = spectralFilmStock,
                    spectralFilmPrint = spectralFilmPrint,
                    spectralFilmParameters = spectralFilmTuning.encodeParameters(),
                    fotufilmDocument = FotufilmDocumentStorage.encode(fotufilmDocument)
                )
            }
            withContext(Dispatchers.Main) {
                if (updated != null) {
                    withContext(Dispatchers.IO) {
                        GalleryManager.patchDngCorrections(context, mediaData.id, updated)
                    }
                    invalidatePreviewCache(mediaData.id)
                    GalleryManager.deleteBakedPreviewFile(context, mediaData.id)
                    GalleryManager.deleteDetailHdrFile(context, mediaData.id)
                    if (currentPhotoMetadataId == mediaData.id || currentMediaMetadata != null) {
                        currentMediaMetadata = updated
                        currentPhotoMetadataId = mediaData.id
                    }
                    mediaData.metadata = updated
                    _photos.value = _photos.value.map { photo ->
                        if (photo.id == mediaData.id) photo.copy(metadata = updated) else photo
                    }
                    if (_latestPhoto.value?.id == mediaData.id) {
                        _latestPhoto.value = _latestPhoto.value?.copy(metadata = updated)
                    }
                }
                onComplete?.invoke(updated != null)
            }
        }
    }

    fun persistCurrentRawEditMetadata(mediaData: MediaData, onComplete: ((Boolean) -> Unit)? = null) {
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawToneMappingParameters(
        mediaData: MediaData,
        value: RawToneMappingParameters,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val updated = value.normalized()
        editRawToneMappingParameters.value = updated
        persistRawEditMetadata(
            mediaData = mediaData,
            onComplete = onComplete,
        )
    }

    fun selectRawAdaptiveExposureModeForEdit(
        mode: RawAdaptiveExposureMode,
        activeEmbeddedHasPgtm: Boolean = false,
    ) {
        if (mode != RawAdaptiveExposureMode.OFF &&
            editRawRenderingEngine.value == RawRenderingEngine.Standard &&
            editRawDcpId.value == null &&
            activeEmbeddedHasPgtm
        ) {
            // Profile PGTM and DRO are distinct local tone stages; enabling DRO switches away
            // from an embedded PGTM profile to Standard so DRO can run cleanly without double LTM.
            editRawDcpId.value = DcpManager.DEFAULT_PROFILE_ID
            editRawEmbeddedDngProfileId.value = null
        }
        editRawToneMappingParameters.value = editRawToneMappingParameters.value
            .withAdaptiveExposureMode(mode)
    }

    /** Selects one embedded DNG profile; the caller commits the combined edit state. */
    fun selectRawEmbeddedDngProfileForEdit(profileId: String, hasProfileGainTableMap: Boolean) {
        editRawDcpId.value = null
        editRawCalibrationDcpId.value = null
        editRawEmbeddedDngProfileId.value = profileId
        var updatedToneMapping = editRawToneMappingParameters.value
            .withProfileToneMapMode(RawProfileToneMapMode.Profile)
        if (hasProfileGainTableMap) {
            updatedToneMapping = updatedToneMapping.withAdaptiveExposureMode(RawAdaptiveExposureMode.OFF)
            editRawAutoExposure.value = false
        }
        editRawToneMappingParameters.value = updatedToneMapping
    }

    fun saveRawAutoExposureEnabled(
        mediaData: MediaData,
        enabled: Boolean,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        editRawAutoExposure.value = enabled
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawMeteringMode(
        mediaData: MediaData,
        mode: MeteringMode,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        editRawMeteringMode.value = mode
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawExposureCompensationValue(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawExposureCompensation.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun resetRawExposureCompensationValue(mediaData: MediaData, onComplete: ((Boolean) -> Unit)? = null) {
        editRawExposureCompensation.value = 0f
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawHighlightsAdjustmentValue(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawHighlightsAdjustment.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawShadowsAdjustmentValue(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawShadowsAdjustment.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawDROModeValue(mediaData: MediaData, mode: String, onComplete: ((Boolean) -> Unit)? = null) {
        val resolvedMode = RawProcessingPreferences.DROMode.fromPersistedName(mode)
        editRawDROMode.value = resolvedMode.name
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawBlackPointCorrectionValue(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawBlackPointCorrection.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawWhitePointCorrectionValue(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawWhitePointCorrection.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawLensShadingCorrectionEnabled(
        mediaData: MediaData,
        enabled: Boolean,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        editRawLensShadingCorrectionEnabled.value = enabled
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawBlackLevelMode(mediaData: MediaData, mode: String, onComplete: ((Boolean) -> Unit)? = null) {
        editRawBlackLevelMode.value = mode
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawCustomBlackLevel(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawCustomBlackLevel.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawWhiteLevelMode(mediaData: MediaData, mode: String, onComplete: ((Boolean) -> Unit)? = null) {
        editRawWhiteLevelMode.value = mode
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawCustomWhiteLevel(mediaData: MediaData, value: Float, onComplete: ((Boolean) -> Unit)? = null) {
        editRawCustomWhiteLevel.value = value
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawCfaCorrectionMode(mediaData: MediaData, mode: String, onComplete: ((Boolean) -> Unit)? = null) {
        editRawCfaCorrectionMode.value = mode
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawDcpSelection(mediaData: MediaData, dcpId: String?, onComplete: ((Boolean) -> Unit)? = null) {
        editRawDcpId.value = dcpId
        if (dcpId != null) {
            editRawEmbeddedDngProfileId.value = null
            editRawToneMappingParameters.value = editRawToneMappingParameters.value
                .withProfileToneMapMode(RawProfileToneMapMode.Profile)
        }
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawCalibrationDcpSelection(
        mediaData: MediaData,
        calibrationDcpId: String?,
        onComplete: ((Boolean) -> Unit)? = null,
    ) {
        editRawCalibrationDcpId.value = calibrationDcpId
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawHncsFilmCurveMode(
        mediaData: MediaData,
        mode: HncsFilmCurveMode,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        editRawHncsFilmCurveMode.value = mode
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawBaselineLutSelection(mediaData: MediaData, lutId: String?, onComplete: ((Boolean) -> Unit)? = null) {
        editRawBaselineLutId.value = lutId
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawColorEngine(mediaData: MediaData, engine: RawRenderingEngine, onComplete: ((Boolean) -> Unit)? = null) {
        editRawRenderingEngine.value = engine
        if (engine == RawRenderingEngine.Spektrafilm) {
            if (editRawSpectralFilmStock.value == null) {
                editRawSpectralFilmStock.value = "kodak_portra_400"
            }
            if (editRawSpectralFilmPrint.value == null) {
                editRawSpectralFilmPrint.value = "kodak_portra_endura"
            }
        }
        if (engine == RawRenderingEngine.Fotufilm && editRawFotufilmDocument.value == null) {
            editRawFotufilmDocument.value = FotufilmDocumentStorage.defaultDocument()
        }
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawFotufilmDocument(
        mediaData: MediaData,
        document: FotufilmDocument?,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        editRawFotufilmDocument.value = document
        persistRawEditMetadata(mediaData, onComplete)
    }

    /**
     * The photo's stored Fotufilm document, else the default film when it renders with Fotufilm
     * (as the Spektrafilm edit state falls back to a default stock).
     */
    private fun resolveEditFotufilmDocument(metadata: MediaMetadata): FotufilmDocument? {
        return FotufilmDocumentStorage.decode(metadata.fotufilmDocument, "photo metadata")
            ?: if (metadata.rawRenderingEngine == RawRenderingEngine.Fotufilm) {
                FotufilmDocumentStorage.defaultDocument()
            } else {
                null
            }
    }

    fun saveRawSpectralFilmPrint(mediaData: MediaData, print: String?, onComplete: ((Boolean) -> Unit)? = null) {
        editRawSpectralFilmPrint.value = print
        persistRawEditMetadata(mediaData, onComplete)
    }

    fun saveRawSpectralFilmSelection(
        mediaData: MediaData,
        selection: SpectralFilmSelection?,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        editRawSpectralFilmStock.value = selection?.id
        editRawSpectralFilmTuning.value = selection?.tuning?.normalized() ?: SpectralFilmTuning.DEFAULT
        persistRawEditMetadata(mediaData, onComplete)
    }

    suspend fun importRawDcp(uri: Uri, targetRole: DcpRole = DcpRole.PROFILE): DcpInfo? {
        val importedId = withContext(Dispatchers.IO) {
            contentRepository.getCustomImportManager().importDcp(uri, targetRole = targetRole)
        } ?: return null
        contentRepository.refreshCustomContent()
        return contentRepository.getAvailableDcps().firstOrNull { it.id == importedId }?.also {
            if (targetRole == DcpRole.CAMERA_CALIBRATION) {
                editRawCalibrationDcpId.value = it.id
            } else {
                editRawDcpId.value = it.id
                editRawEmbeddedDngProfileId.value = null
            }
        }
    }

    suspend fun importRawDcps(uris: List<Uri>, targetRole: DcpRole = DcpRole.PROFILE): List<DcpInfo> {
        if (uris.isEmpty()) return emptyList()
        val importedIds = withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                contentRepository.getCustomImportManager().importDcp(uri, targetRole = targetRole)
            }
        }
        if (importedIds.isEmpty()) return emptyList()

        contentRepository.refreshCustomContent()
        val dcpById = contentRepository.getAvailableDcps().associateBy { it.id }
        val importedDcps = importedIds.mapNotNull { dcpById[it] }
        importedDcps.lastOrNull()?.let {
            if (targetRole == DcpRole.CAMERA_CALIBRATION) {
                editRawCalibrationDcpId.value = it.id
            } else {
                editRawDcpId.value = it.id
                editRawEmbeddedDngProfileId.value = null
            }
        }
        return importedDcps
    }

    fun deleteRawDcp(mediaData: MediaData, dcpId: String, onComplete: (Boolean) -> Unit) {
        viewModelScope.launch {
            val success = withContext(Dispatchers.IO) {
                contentRepository.getCustomImportManager().deleteCustomDcp(dcpId)
            }
            if (success) {
                var needsPersist = false
                if (editRawDcpId.value == dcpId) {
                    editRawDcpId.value = null
                    needsPersist = true
                }
                if (editRawCalibrationDcpId.value == dcpId) {
                    editRawCalibrationDcpId.value = null
                    needsPersist = true
                }
                if (needsPersist) {
                    persistRawEditMetadata(mediaData)
                }
                contentRepository.refreshCustomContent()
            }
            onComplete(success)
        }
    }

    /**
     * 设置裁剪矩形（归一化坐标 0-1）
     */
    fun setCropRect(rect: RectF?) {
        editCropRect.value = normalizeEditCropRect(rect)
    }

    /**
     * 设置裁剪比例选项。
     *
     * 系统相册中的 RAW 会先导入为 Photon 副本再进入编辑，外层系统条目的尺寸/方向
     * 可能与实际编辑预览不同，因此裁剪框必须使用实际编辑源的元数据坐标系。
     */
    fun setCropAspectOption(option: CropAspectOption) {
        editCropAspectOption.value = option
        val photo = getCurrentPhoto()?.let { it.relatedPhoto ?: it } ?: return
        val baseWidth = photo.metadata?.width?.takeIf { it > 0 }
            ?: currentMediaMetadata?.width?.takeIf { it > 0 }
            ?: photo.width
        val baseHeight = photo.metadata?.height?.takeIf { it > 0 }
            ?: currentMediaMetadata?.height?.takeIf { it > 0 }
            ?: photo.height
        val (straightenSourceWidth, straightenSourceHeight) = PostEditGeometry.rotatedDimensions(
            baseWidth,
            baseHeight,
            editRotationDegrees.value
        )
        val (w, h) = PostEditGeometry.straightenedDimensions(
            straightenSourceWidth,
            straightenSourceHeight,
            editStraightenDegrees.value
        )
        if (w > 0 && h > 0) {
            val selectedPixelAspect = when (option) {
                CropAspectOption.Free -> null
                CropAspectOption.Original ->
                    straightenSourceWidth.toFloat() / straightenSourceHeight
                else -> option.getAspectRatioValue(
                    straightenSourceWidth,
                    straightenSourceHeight
                )
            }
            val cropBounds = selectedPixelAspect?.let { aspect ->
                PostEditGeometry.straightenSafeCropRectForAspect(
                    width = straightenSourceWidth,
                    height = straightenSourceHeight,
                    straightenDegrees = editStraightenDegrees.value,
                    pixelAspect = aspect
                )
            } ?: PostEditGeometry.straightenSafeCropRect(
                straightenSourceWidth,
                straightenSourceHeight,
                editStraightenDegrees.value
            )
            editCropRect.value = calculateInitialCropRect(
                imageWidth = w,
                imageHeight = h,
                aspectOption = option,
                cropBounds = cropBounds,
                originalAspectRatio = straightenSourceWidth.toFloat() / straightenSourceHeight
            )
        }
    }

    fun setStraightenDegrees(degrees: Float) {
        val normalized = PostEditGeometry.normalizeStraightenDegrees(degrees)
        val previous = editStraightenDegrees.value
        if (normalized == previous) return

        resolveCurrentEditBaseDimensions()?.let { (baseWidth, baseHeight) ->
            val (sourceWidth, sourceHeight) = PostEditGeometry.rotatedDimensions(
                baseWidth,
                baseHeight,
                editRotationDegrees.value
            )
            editCropRect.value = PostEditGeometry.remapCropRectForStraighten(
                rect = editCropRect.value,
                width = sourceWidth,
                height = sourceHeight,
                oldDegrees = previous,
                newDegrees = normalized
            )
        }
        editStraightenDegrees.value = normalized
    }

    fun rotateEditClockwise() {
        editCropRect.value = editCropRect.value?.let {
            PostEditGeometry.rotateNormalizedRect(it, 90)
        }
        editCropAspectOption.value = when (val option = editCropAspectOption.value) {
            is CropAspectOption.FromAspectRatio -> CropAspectOption.Custom(
                option.heightRatio,
                option.widthRatio
            )
            is CropAspectOption.Custom -> CropAspectOption.Custom(
                option.heightRatio,
                option.widthRatio
            )
            else -> option
        }
        editRotationDegrees.value = PostEditGeometry.rotationAfterClockwiseTurn(
            rotationDegrees = editRotationDegrees.value,
            mirrorHorizontal = editMirrorHorizontal.value
        )
    }

    fun toggleEditHorizontalMirror() {
        editCropRect.value = editCropRect.value?.let {
            PostEditGeometry.mirrorNormalizedRectHorizontally(it)
        }
        editStraightenDegrees.value = -editStraightenDegrees.value
        editMirrorHorizontal.value = !editMirrorHorizontal.value
    }

    /**
     * 重置裁剪
     */
    fun resetCrop() {
        editCropRect.value = null
        editCropAspectOption.value = CropAspectOption.Free
        editStraightenDegrees.value = 0f
    }

    private fun resolveCurrentEditBaseDimensions(): Pair<Int, Int>? {
        val photo = getCurrentPhoto()?.let { it.relatedPhoto ?: it } ?: return null
        val width = photo.metadata?.width?.takeIf { it > 0 }
            ?: currentMediaMetadata?.width?.takeIf { it > 0 }
            ?: photo.width.takeIf { it > 0 }
            ?: return null
        val height = photo.metadata?.height?.takeIf { it > 0 }
            ?: currentMediaMetadata?.height?.takeIf { it > 0 }
            ?: photo.height.takeIf { it > 0 }
            ?: return null
        return width to height
    }

    private fun normalizeEditCropRect(rect: RectF?, minSize: Float = 0.01f): RectF? {
        rect ?: return null

        val rawLeft = kotlin.math.min(rect.left.safeCropValue(0f), rect.right.safeCropValue(1f))
        val rawTop = kotlin.math.min(rect.top.safeCropValue(0f), rect.bottom.safeCropValue(1f))
        val rawRight = kotlin.math.max(rect.left.safeCropValue(0f), rect.right.safeCropValue(1f))
        val rawBottom = kotlin.math.max(rect.top.safeCropValue(0f), rect.bottom.safeCropValue(1f))

        var left = rawLeft.coerceIn(0f, 1f)
        var top = rawTop.coerceIn(0f, 1f)
        var right = rawRight.coerceIn(0f, 1f)
        var bottom = rawBottom.coerceIn(0f, 1f)

        val safeMinSize = minSize.coerceIn(0f, 1f)
        if (right - left < safeMinSize) {
            val centerX = ((left + right) / 2f).coerceIn(0f, 1f)
            left = (centerX - safeMinSize / 2f).coerceIn(0f, 1f - safeMinSize)
            right = left + safeMinSize
        }
        if (bottom - top < safeMinSize) {
            val centerY = ((top + bottom) / 2f).coerceIn(0f, 1f)
            top = (centerY - safeMinSize / 2f).coerceIn(0f, 1f - safeMinSize)
            bottom = top + safeMinSize
        }

        return RectF(left, top, right, bottom)
    }

    private fun Float.safeCropValue(fallback: Float): Float {
        return if (isFinite()) this else fallback
    }


    fun isRaw(photoId: String): Boolean {
        val context = getApplication<Application>()
        val sourceId = if (selectedTab == GalleryTab.SYSTEM) {
            currentPhotos.value.firstOrNull { it.id == photoId }?.relatedPhoto?.id ?: photoId
        } else {
            photoId
        }
        return rawPhotoStates[sourceId] == RawPhotoState.DNG_AVAILABLE ||
            GalleryManager.getDngFile(context, sourceId).isFile
    }

    fun isRawMedia(photo: MediaData): Boolean {
        val context = getApplication<Application>()
        if (isRawInGallery(photo.id) || isRawCapture(context, photo.id)) return true
        photo.relatedPhoto?.let { relatedPhoto ->
            if (isRawInGallery(relatedPhoto.id) || isRawCapture(context, relatedPhoto.id)) return true
            if (relatedPhoto.isRawLikeMedia()) return true
        }
        return photo.isRawLikeMedia()
    }

    /**
     * 获取指定照片的缩略图转换器（LUT + 边框）
     */
    fun getPhotoTransformation(photo: MediaData): PhotoTransformation? {
        if (photo.isVideo) return null
        val metadata = photo.metadata ?: return null

        // 缩略图不跑锐化/降噪，避免小图在 GL bitmap 后处理后出现异常纯色输出。

        return PhotoTransformation(
            context = getApplication<Application>(),
            metadata = metadata,
            photoProcessor = contentRepository.photoProcessor,
        )
    }

    /**
     * 生成预览缓存 key
     */
    private fun previewCacheKey(
        mediaData: MediaData,
        metadata: MediaMetadata,
        showOrigin: Boolean,
        maxEdge: Int = FULL_QUALITY_PREVIEW_MAX_EDGE
    ): String {
        val photoId = mediaData.id
        val metadataHash = metadata.hashCode()
        val refreshKey = photoRefreshKeys[photoId] ?: 0L
        return if (showOrigin) {
            "${photoId}_${refreshKey}"
        } else if (maxEdge < FULL_QUALITY_PREVIEW_MAX_EDGE) {
            "${photoId}_${metadataHash}_${refreshKey}_${maxEdge}"
        } else {
            "${photoId}_${metadataHash}_${refreshKey}"
        }
    }

    private fun detailCacheKey(
        mediaData: MediaData,
        metadata: MediaMetadata,
        showOrigin: Boolean,
        maxEdge: Int = FULL_QUALITY_PREVIEW_MAX_EDGE,
    ): String {
        return "detail_${previewCacheKey(mediaData, metadata, showOrigin, maxEdge)}_edge_$maxEdge"
    }

    private fun shouldUseHdrDetail(metadata: MediaMetadata): Boolean {
        return metadata.manualHdrEffectEnabled
    }

    /**
     * 清除指定照片的预览缓存
     */
    /** 非 RAW 照片降噪基底的源图：与预览底图同序（虚化 > AI 降噪 > 原图）。 */
    private fun photonDenoiseSource(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        includeEdit: Boolean = false,
    ): File? {
        val bokehFile = GalleryManager.getCachedBokehFile(context, photoId, metadata, includeEdit)
        return when {
            bokehFile != null -> bokehFile
            metadata.hasAiDenoisedBase -> GalleryManager.getAiDenoiseFile(context, photoId).takeIf { it.exists() }
            else -> GalleryManager.getOriginalImageFile(context, photoId)
        }
    }

    private suspend fun <T> withPreviewDenoiseBase(
        context: Context,
        photo: MediaData,
        metadata: MediaMetadata,
        isRaw: Boolean,
        strengths: Pair<Float, Float>?,
        includeEdit: Boolean = false,
        load: suspend (File) -> T,
    ): T? {
        if (strengths == null || isRaw && !metadata.hasAiDenoisedBase) return null
        val source = photonDenoiseSource(context, photo.id, metadata, includeEdit) ?: return null
        return contentRepository.photoProcessor.withPhotonDenoiseBase(
            context, photo.id, source, strengths.first,
            if (metadata.hasAiDenoisedBase) 0f else strengths.second,
            metadata.iso, load,
        )
    }

    private fun previewInputUris(
        context: Context,
        photo: MediaData,
        metadata: MediaMetadata,
        showOrigin: Boolean,
        includeEdit: Boolean = false,
    ): List<Uri> = buildList {
        val bokeh = if (showOrigin) null else GalleryManager.getCachedBokehFile(context, photo.id, metadata, includeEdit)
        when {
            bokeh != null -> add(Uri.fromFile(bokeh))
            !showOrigin && metadata.hasAiDenoisedBase -> add(Uri.fromFile(GalleryManager.getAiDenoiseFile(context, photo.id)))
            else -> {
                val original = GalleryManager.getOriginalImageFile(context, photo.id)
                if (original != null) {
                    add(Uri.fromFile(original))
                    val jpeg = GalleryManager.getPhotoFile(context, photo.id)
                    if (original != jpeg && jpeg.length() > 0L) add(Uri.fromFile(jpeg))
                } else {
                    GalleryManager.getExistingBakedPreviewFile(context, photo.id)?.let { bakedPreview ->
                        add(Uri.fromFile(bakedPreview))
                    }
                }
            }
        }
        val external = photo.sourceUri ?: metadata.sourceUri?.toUri()
            ?: photo.uri.takeIf { selectedTab == GalleryTab.SYSTEM && it.scheme == "content" }
        if (external != null) add(external)
    }

    private fun isRawCapture(context: Context, photoId: String): Boolean =
        GalleryManager.processingPhotos.value[photoId]?.isRawSource == true ||
            GalleryManager.isDeferredRawDngPending(photoId) ||
            GalleryManager.getDngFile(context, photoId).isFile

    private suspend fun <T : Any> loadPreviewInput(
        context: Context,
        photo: MediaData,
        metadata: MediaMetadata,
        showOrigin: Boolean,
        isRaw: Boolean,
        denoise: Pair<Float, Float>?,
        includeEdit: Boolean = false,
        load: suspend (Uri) -> T?,
    ): T? {
        if (!showOrigin) {
            withPreviewDenoiseBase(context, photo, metadata, isRaw, denoise, includeEdit) { load(Uri.fromFile(it)) }
                ?.let { return it }
        }
        for (uri in previewInputUris(context, photo, metadata, showOrigin, includeEdit)) {
            load(uri)?.let { return it }
        }
        return null
    }

    private var photonDenoiseBaseJob: Job? = null
    private val _isPhotonDenoising = MutableStateFlow(false)
    val isPhotonDenoising = _isPhotonDenoising.asStateFlow()

    /**
     * 按当前编辑强度生成非 RAW 照片的降噪基底，并确认为编辑预览使用的强度。JPG 降噪的唯一
     * 入口：只在编辑页降噪滑块松手时调用。RAW 照片的降噪在 RAW 开发中烘焙，不走这里。
     */
    fun refreshPhotonDenoiseBase(photo: MediaData) {
        if (photo.isVideo) return
        val savedMetadata = currentMediaMetadata ?: photo.metadata ?: MediaMetadata()
        val metadataNow = savedMetadata.copy(
            computationalAperture = editComputationalAperture.value,
            computationalBokehStyle = editBokehStyle.value.persistedName,
            computationalDepthModel = editDepthModel.value.persistedName,
            focusPointX = editFocusPointX.value,
            focusPointY = editFocusPointY.value,
        ).keepLegacyBokehCache(savedMetadata)
        // RAW denoise is baked in RAW development, except on an AI denoised base (a bitmap).
        if (isRawInGallery(photo.id) && !metadataNow.hasAiDenoisedBase) return
        photonDenoiseBaseJob?.cancel()
        // LAZY 启动保证 photonDenoiseBaseJob 已赋值，被新任务取消的旧任务不会清掉新任务的处理中状态
        val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val context = getApplication<Application>()
            try {
                val (built, strengthsChanged) = buildPhotonDenoiseBase(
                    context, photo.id, metadataNow, includeEdit = true, onBuild = { _isPhotonDenoising.value = true }
                ) ?: return@launch
                if (built || strengthsChanged) {
                    invalidatePreviewCache(photo.id)
                    photoRefreshKeys[photo.id] = System.currentTimeMillis()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to build Photon denoise base", e)
            } finally {
                if (photonDenoiseBaseJob === coroutineContext[Job]) _isPhotonDenoising.value = false
            }
        }
        photonDenoiseBaseJob = job
        job.start()
    }

    /**
     * Builds the Photon denoise base of [photoId]'s current base image at the edit strengths and
     * records those strengths for the edit preview. With an AI denoised base only luma noise
     * reduction runs here: color noise was reduced before AI denoise. Returns (built, strengths
     * changed), or null when there is no source.
     */
    private suspend fun buildPhotonDenoiseBase(
        context: Context,
        photoId: String,
        metadata: MediaMetadata,
        includeEdit: Boolean = false,
        onBuild: () -> Unit = {},
    ): Pair<Boolean, Boolean>? {
        val noiseReduction = editNoiseReduction.value
        val chromaNoiseReduction = editChromaNoiseReduction.value
        val source = photonDenoiseSource(context, photoId, metadata, includeEdit) ?: return null
        val built = contentRepository.photoProcessor.updatePhotonDenoiseBase(
            context, photoId, source, noiseReduction,
            if (metadata.hasAiDenoisedBase) 0f else chromaNoiseReduction,
            sensorIso = metadata.iso,
            onBuild = onBuild,
        )
        val strengths = noiseReduction to chromaNoiseReduction
        return built to (photonDenoiseEditStrengths.put(photoId, strengths) != strengths)
    }

    /** True when the photo being edited has an AI denoised base. */
    fun hasAppliedAiDenoise(): Boolean = aiDenoiseApplied

    fun invalidatePreviewCache(photoId: String) {
        val sourceSnapshot = previewSourceBitmapCache.snapshot()
        sourceSnapshot.keys.filter { it.startsWith("${photoId}_") }.forEach {
            previewSourceBitmapCache.remove(it)
        }
        val snapshot = previewBitmapCache.snapshot()
        snapshot.keys.filter { it.startsWith("${photoId}_") }.forEach {
            previewBitmapCache.remove(it)
        }
        val detailSnapshot = detailBitmapCache.snapshot()
        detailSnapshot.keys.filter { it.contains("detail_${photoId}_") }.forEach {
            detailBitmapCache.remove(it)
        }
        invalidateGridThumbnailCache(photoId)
    }

    /**
     * Waits for an empty prepared-photo placeholder to be replaced by its final internal image.
     * External and already-materialized media are not watched here.
     */
    suspend fun awaitPreparedPhotoReady(photo: MediaData): Boolean {
        val localPath = photo.uri.takeIf { it.scheme == "file" }?.path ?: return false
        val context = getApplication<Application>()
        val placeholderFile = GalleryManager.getPhotoFile(context, photo.id)
        if (File(localPath).absolutePath != placeholderFile.absolutePath) return false
        return GalleryManager.awaitInternalPhotoReady(context, photo.id)
    }

    private fun invalidateGridThumbnailCache(photoId: String) {
        val snapshot = gridThumbnailCache.snapshot()
        snapshot.keys.filter { it.startsWith("${photoId}_") }.forEach {
            gridThumbnailCache.remove(it)
        }
    }

    /**
     * 获取应用 LUT 和边框后的预览 Bitmap
     */
    suspend fun getPreviewBitmap(
        photo: MediaData,
        useGlobalEdit: Boolean = false,
        showOrigin: Boolean = false,
        bitmap: Bitmap? = null,
        ignoreCrop: Boolean = false,
        ignoreStraighten: Boolean = false,
        ignoreFrame: Boolean = false,
        ignoreDenoise: Boolean = false,
        recipeParamsOverride: ColorRecipeParams? = null,
        maxEdge: Int = FULL_QUALITY_PREVIEW_MAX_EDGE,
        burstFrame: File? = null,
    ): Bitmap? {
        if (photo.isVideo) return null
        return withContext(Dispatchers.IO) {
            try {
                val context = getApplication<Application>()
                val isSystemExternal = selectedTab == GalleryTab.SYSTEM && photo.uri.scheme == "content"

                var finalMetadata: MediaMetadata
                var finalS = 0f
                var finalNR = 0f
                var finalCNR = 0f

                val metadata =
                    photo.metadata
                        ?: photo.relatedPhoto?.metadata
                        ?: GalleryManager.loadMetadata(context, photo.id)
                        ?: MediaMetadata()

                if (useGlobalEdit) {
                    val look = editLook.value
                    val spectralFilmTuning = editRawSpectralFilmTuning.value
                    val savedMetadata = currentMediaMetadata ?: metadata
                    finalMetadata = savedMetadata.copy(
                        lutId = look.lutId,
                        frameId = editFrameId.value,
                        colorRecipeParams = recipeParamsOverride ?: look.recipe,
                        sharpening = editSharpening.value,
                        noiseReduction = editNoiseReduction.value,
                        chromaNoiseReduction = editChromaNoiseReduction.value,
                        rawExposureCompensation = editRawExposureCompensation.value,
                        rawAutoExposure = editRawAutoExposure.value &&
                            editRawToneMappingParameters.value.adaptiveExposureMode == RawAdaptiveExposureMode.OFF,
                        rawMeteringMode = editRawMeteringMode.value,
                        rawHighlightsAdjustment = editRawHighlightsAdjustment.value,
                        rawShadowsAdjustment = editRawShadowsAdjustment.value,
                        rawBlackPointCorrection = editRawBlackPointCorrection.value,
                        rawWhitePointCorrection = editRawWhitePointCorrection.value,
                        rawLensShadingCorrectionEnabled = editRawLensShadingCorrectionEnabled.value,
                        rawBlackLevelMode = editRawBlackLevelMode.value,
                        rawCustomBlackLevel = editRawCustomBlackLevel.value,
                        rawWhiteLevelMode = editRawWhiteLevelMode.value,
                        rawCustomWhiteLevel = editRawCustomWhiteLevel.value,
                        rawCfaCorrectionMode = editRawCfaCorrectionMode.value,
                        rawDcpId = editRawDcpId.value,
                        rawCalibrationDcpId = editRawCalibrationDcpId.value,
                        rawEmbeddedDngProfileId = editRawEmbeddedDngProfileId.value,
                        rawHncsProfileId = editRawHncsProfileId.value,
                        rawHncsRenderIntent = editRawHncsRenderIntent.value,
                        rawHncsFilmCurveMode = editRawHncsFilmCurveMode.value,
                        baselineTarget = editRawBaselineLutId.value?.let { BaselineColorCorrectionTarget.RAW },
                        baselineLutId = editRawBaselineLutId.value,
                        baselineColorRecipeParams = editRawBaselineLutId.value?.let {
                            editRawBaselineRecipeParams.value
                        },
                        rawRenderingEngine = editRawRenderingEngine.value,
                        rawToneMappingParameters = editRawToneMappingParameters.value.normalized(),
                        customProperties = if (editRawToneMappingParameters.value.monochromeMode) {
                            savedMetadata.customProperties + mapOf(
                                MonochromeConfig.CUSTOM_PROPERTY_FILTER to editRawToneMappingParameters.value.monochromeFilter.id,
                                MonochromeConfig.CUSTOM_PROPERTY_CURVE to editRawToneMappingParameters.value.monochromeToneStyle.id,
                            )
                        } else {
                            savedMetadata.customProperties
                        },
                        spectralFilmStock = editRawSpectralFilmStock.value,
                        spectralFilmPrint = editRawSpectralFilmPrint.value,
                        spectralFilmParameters = spectralFilmTuning.encodeParameters(),
                        fotufilmDocument = FotufilmDocumentStorage.encode(editRawFotufilmDocument.value),
                        computationalAperture = editComputationalAperture.value,
                        computationalBokehStyle = editBokehStyle.value.persistedName,
                        computationalDepthModel = editDepthModel.value.persistedName,
                        focusPointX = editFocusPointX.value,
                        focusPointY = editFocusPointY.value,
                        postCropRegion = editCropRect.value?.let { rectF ->
                            val baseWidth = photo.metadata?.width ?: photo.width
                            val baseHeight = photo.metadata?.height ?: photo.height
                            val (cw, ch) = PostEditGeometry.editedDimensions(
                                baseWidth,
                                baseHeight,
                                editRotationDegrees.value,
                                editStraightenDegrees.value
                            )
                            android.graphics.Rect(
                                (rectF.left * cw).roundToInt(),
                                (rectF.top * ch).roundToInt(),
                                (rectF.right * cw).roundToInt(),
                                (rectF.bottom * ch).roundToInt()
                            )
                        },
                        postRotationDegrees = editRotationDegrees.value,
                        postStraightenDegrees = editStraightenDegrees.value,
                        postMirrorHorizontal = editMirrorHorizontal.value
                    ).keepLegacyBokehCache(savedMetadata)
                    
                    if (ignoreCrop) {
                        finalMetadata = finalMetadata.copy(postCropRegion = null)
                    }
                    if (ignoreStraighten) {
                        finalMetadata = finalMetadata.copy(postStraightenDegrees = 0f)
                    }
                    finalS = editSharpening.value
                    finalNR = editNoiseReduction.value
                    finalCNR = editChromaNoiseReduction.value
                } else {
                    finalMetadata = metadata

                    if (!ignoreDenoise) {
                        finalS = finalMetadata.sharpening ?: 0f
                        finalNR = finalMetadata.noiseReduction ?: 0f
                        finalCNR = finalMetadata.chromaNoiseReduction ?: 0f
                    }
                        
                    if (ignoreCrop) {
                        finalMetadata = finalMetadata.copy(postCropRegion = null)
                    }
                    if (ignoreStraighten) {
                        finalMetadata = finalMetadata.copy(postStraightenDegrees = 0f)
                    }
                }

                if (ignoreFrame) {
                    finalMetadata = finalMetadata.copy(frameId = null)
                }

                // 使用多级缓存优化性能
                val isolatedBurstFrame = burstFrame?.takeIf {
                    bitmap != null && (finalMetadata.computationalAperture ?: 0f) > 0f
                }
                var previewCacheKey = previewCacheKey(photo, finalMetadata, showOrigin, maxEdge)
                if (isolatedBurstFrame != null) {
                    previewCacheKey += "_burst_${isolatedBurstFrame.name}_${isolatedBurstFrame.lastModified()}"
                }

                val cached = previewBitmapCache.get(previewCacheKey)
                if (cached != null && !cached.isRecycled) {
                    return@withContext cached
                }

                // Reused export preview already has capture LUT, geometry, and frame baked in.
                // Serve it directly in gallery viewing even after background original.jpg is ready;
                // any edit/save/refresh invalidates preview.jpg so subsequent views render from original.jpg.
                if (
                    bitmap == null &&
                    !useGlobalEdit &&
                    !showOrigin &&
                    !ignoreCrop &&
                    !ignoreStraighten &&
                    !ignoreFrame &&
                    recipeParamsOverride == null
                ) {
                    val bakedPreview = GalleryManager.getExistingBakedPreviewFile(context, photo.id)
                    if (bakedPreview != null) {
                        val decoded = GalleryManager.loadBitmap(
                            context,
                            Uri.fromFile(bakedPreview),
                            maxEdge,
                            preserveHdr = false,
                        )
                        if (decoded != null) {
                            if (maxEdge >= FULL_QUALITY_PREVIEW_MAX_EDGE) {
                                previewBitmapCache.put(previewCacheKey, decoded)
                            }
                            return@withContext decoded
                        }
                    }
                }

                val timeBokehPreview = useGlobalEdit && !showOrigin && (finalMetadata.computationalAperture ?: 0f) > 0f
                val inputStartedAt = SystemClock.elapsedRealtime()
                val isRawPhoto = isRawCapture(context, photo.id)
                val preserveExternalHdr = isSystemExternal && showOrigin && !useGlobalEdit
                // 编辑中使用最后一次松手时确认的降噪基底，详情页使用已保存的强度。
                val denoise = if (useGlobalEdit) photonDenoiseEditStrengths[photo.id] else finalNR to finalCNR
                val sourceCacheKey = buildPreviewSourceCacheKey(
                    photoId = photo.id,
                    refreshKey = photoRefreshKeys[photo.id] ?: 0L,
                    metadata = finalMetadata,
                    showOrigin = showOrigin,
                    maxEdge = maxEdge,
                    denoise = denoise,
                    includeEdit = useGlobalEdit,
                )
                val cachedSource = if (bitmap == null) {
                    previewSourceBitmapCache.get(sourceCacheKey)?.takeUnless { it.isRecycled }
                } else {
                    null
                }
                val currentBitmap = bitmap ?: cachedSource ?: loadPreviewInput(
                    context, photo, finalMetadata, showOrigin, isRawPhoto, denoise, includeEdit = useGlobalEdit,
                ) { uri ->
                    GalleryManager.loadBitmap(context, uri, maxEdge, preserveExternalHdr)
                }?.also { decoded ->
                    if (!decoded.isRecycled) {
                        previewSourceBitmapCache.put(sourceCacheKey, decoded)
                    }
                } ?: return@withContext null

                // 只在全分辨率路径下缓存原始底图（避免低分辨率污染 origin 缓存）
                if (showOrigin && maxEdge >= FULL_QUALITY_PREVIEW_MAX_EDGE) {
                    previewBitmapCache.put(previewCacheKey, currentBitmap)
                }

                if (showOrigin) {
                    currentBitmap
                } else {
                    val processingStartedAt = SystemClock.elapsedRealtime()
                    val applyBitmapSharpening = !isRawPhoto
                    val previewMetadata = if (applyBitmapSharpening) {
                        finalMetadata
                    } else {
                        finalMetadata.copy(sharpening = 0f)
                    }
                    val previewSharpening = if (applyBitmapSharpening) finalS else 0f

                    // 预览生成
                    val result = contentRepository.photoProcessor.processBitmap(
                        context = context,
                        photoId = photo.id.takeIf { isolatedBurstFrame == null },
                        input = currentBitmap,
                        metadata = previewMetadata,
                        sharpening = previewSharpening,
                        useComputationalAperture = isolatedBurstFrame != null,
                    )
                    // 仅全分辨率路径写入渲染结果缓存，避免高频滑块中间帧冲爆 LRU
                    if (maxEdge >= FULL_QUALITY_PREVIEW_MAX_EDGE) {
                        previewBitmapCache.put(previewCacheKey, result)
                    }

                    if (timeBokehPreview) {
                        PLog.d(TAG, "Bokeh edit display bitmap: model=${finalMetadata.bokehDepthModel} photo=${photo.id} " +
                            "maxEdge=$maxEdge input=${processingStartedAt - inputStartedAt}ms " +
                            "processing=${SystemClock.elapsedRealtime() - processingStartedAt}ms")
                    }
                    result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to create preview", e)
                null
            }
        }
    }

    private fun buildPreviewSourceCacheKey(
        photoId: String,
        refreshKey: Long,
        metadata: MediaMetadata,
        showOrigin: Boolean,
        maxEdge: Int,
        denoise: Pair<Float, Float>?,
        includeEdit: Boolean,
    ): String {
        return "${photoId}_${refreshKey}_${showOrigin}_${maxEdge}_${includeEdit}_" +
            "${metadata.computationalAperture}_${metadata.computationalBokehStyle}_" +
            "${metadata.bokehDepthModel.modelId}_${metadata.focusPointX}_${metadata.focusPointY}_" +
            "${metadata.hasAiDenoisedBase}_${denoise?.first}_${denoise?.second}"
    }

    private fun buildLiveEditMetadata(photo: MediaData): MediaMetadata {
        val look = editLook.value
        val savedMetadata = currentMediaMetadata ?: photo.metadata ?: MediaMetadata()
        return savedMetadata.copy(
            lutId = look.lutId,
            colorRecipeParams = look.recipe,
            baselineTarget = editRawBaselineLutId.value?.let { BaselineColorCorrectionTarget.RAW },
            baselineLutId = editRawBaselineLutId.value,
            baselineColorRecipeParams = editRawBaselineLutId.value?.let { editRawBaselineRecipeParams.value },
            computationalAperture = editComputationalAperture.value,
            computationalBokehStyle = editBokehStyle.value.persistedName,
            computationalDepthModel = editDepthModel.value.persistedName,
            focusPointX = editFocusPointX.value,
            focusPointY = editFocusPointY.value,
        ).keepLegacyBokehCache(savedMetadata)
    }

    /**
     * 准备并上传编辑页实时预览底图到常驻 GPU 纹理，相同基底直接命中显存。
     */
    internal suspend fun prepareLivePreviewSource(
        photo: MediaData,
        maxEdge: Int = 1440,
    ): String? = withContext(Dispatchers.IO) {
        if (photo.isVideo) return@withContext null
        val context = getApplication<Application>()
        val isRawPhoto = isRawCapture(context, photo.id)
        val finalMetadata = buildLiveEditMetadata(photo)
        val denoise = photonDenoiseEditStrengths[photo.id]
        val sourceKey = buildPreviewSourceCacheKey(
            photoId = photo.id,
            refreshKey = photoRefreshKeys[photo.id] ?: 0L,
            metadata = finalMetadata,
            showOrigin = false,
            maxEdge = maxEdge,
            denoise = denoise,
            includeEdit = true,
        )
        val sourceBitmap = previewSourceBitmapCache.get(sourceKey)?.takeUnless { it.isRecycled }
            ?: loadPreviewInput(
                context = context,
                photo = photo,
                metadata = finalMetadata,
                showOrigin = false,
                isRaw = isRawPhoto,
                denoise = denoise,
                includeEdit = true,
            ) { uri ->
                GalleryManager.loadBitmap(context, uri, maxEdge, preserveHdr = false)
            }?.also { decoded ->
                if (!decoded.isRecycled) {
                    previewSourceBitmapCache.put(sourceKey, decoded)
                }
            }
            ?: return@withContext null

        val uploaded = contentRepository.photoProcessor.uploadLivePreviewSource(sourceKey, sourceBitmap)
        if (uploaded) sourceKey else null
    }

    /**
     * 准备并上传编辑页带透明照片窗口的边框层到常驻 GPU 纹理；相同基底与参数直接命中显存。
     */
    internal suspend fun prepareLivePreviewFrameOverlay(
        photo: MediaData,
        frameCustomProperties: Map<String, String>,
        maxEdge: Int = 1440,
    ): String? = withContext(Dispatchers.IO) {
        if (photo.isVideo) return@withContext null
        val frameId = editFrameId.value ?: run {
            contentRepository.photoProcessor.clearLivePreviewFrameOverlay()
            return@withContext null
        }
        val context = getApplication<Application>()
        val isRawPhoto = isRawCapture(context, photo.id)
        val savedMetadata = currentMediaMetadata ?: photo.metadata ?: GalleryManager.loadMetadata(context, photo.id) ?: MediaMetadata()
        val baseLiveMetadata = buildLiveEditMetadata(photo)
        val mergedCustomProperties = if (editRawToneMappingParameters.value.monochromeMode) {
            frameCustomProperties + mapOf(
                MonochromeConfig.CUSTOM_PROPERTY_FILTER to editRawToneMappingParameters.value.monochromeFilter.id,
                MonochromeConfig.CUSTOM_PROPERTY_CURVE to editRawToneMappingParameters.value.monochromeToneStyle.id,
            )
        } else {
            frameCustomProperties
        }
        val cropRegion = editCropRect.value?.let { rectF ->
            val baseWidth = photo.metadata?.width ?: photo.width
            val baseHeight = photo.metadata?.height ?: photo.height
            val (cw, ch) = PostEditGeometry.editedDimensions(
                baseWidth,
                baseHeight,
                editRotationDegrees.value,
                editStraightenDegrees.value
            )
            android.graphics.Rect(
                (rectF.left * cw).roundToInt(),
                (rectF.top * ch).roundToInt(),
                (rectF.right * cw).roundToInt(),
                (rectF.bottom * ch).roundToInt()
            )
        }
        val overlayMetadata = baseLiveMetadata.copy(
            frameId = frameId,
            customProperties = mergedCustomProperties.ifEmpty { savedMetadata.customProperties },
            postCropRegion = cropRegion,
            postRotationDegrees = editRotationDegrees.value,
            postStraightenDegrees = editStraightenDegrees.value,
            postMirrorHorizontal = editMirrorHorizontal.value,
        ).keepLegacyBokehCache(savedMetadata)

        val denoise = photonDenoiseEditStrengths[photo.id]
        val sourceKey = buildPreviewSourceCacheKey(
            photoId = photo.id,
            refreshKey = photoRefreshKeys[photo.id] ?: 0L,
            metadata = overlayMetadata,
            showOrigin = false,
            maxEdge = maxEdge,
            denoise = denoise,
            includeEdit = true,
        )
        val usesPhotoBackground = contentRepository.photoProcessor.isPhotoDependentFrame(frameId)
        val lookSuffix = if (usesPhotoBackground) {
            "_${overlayMetadata.lutId}_${overlayMetadata.colorRecipeParams?.toJson()}_" +
                "${overlayMetadata.baselineLutId}_${overlayMetadata.baselineColorRecipeParams?.toJson()}"
        } else {
            ""
        }
        val overlayKey = "${sourceKey}_frame_${frameId}_${overlayMetadata.customProperties.hashCode()}_" +
            "${overlayMetadata.postRotationDegrees}_${overlayMetadata.postStraightenDegrees}_" +
            "${overlayMetadata.postMirrorHorizontal}_${overlayMetadata.postCropRegion}$lookSuffix"

        val sourceBitmap = previewSourceBitmapCache.get(sourceKey)?.takeUnless { it.isRecycled }
            ?: loadPreviewInput(
                context = context,
                photo = photo,
                metadata = overlayMetadata,
                showOrigin = false,
                isRaw = isRawPhoto,
                denoise = denoise,
                includeEdit = true,
            ) { uri ->
                GalleryManager.loadBitmap(context, uri, maxEdge, preserveHdr = false)
            }?.also { decoded ->
                if (!decoded.isRecycled) {
                    previewSourceBitmapCache.put(sourceKey, decoded)
                }
            }
            ?: return@withContext null

        val uploaded = contentRepository.photoProcessor.uploadLivePreviewFrameOverlay(
            overlayKey = overlayKey,
            sourceBitmap = sourceBitmap,
            metadata = overlayMetadata,
        )
        if (uploaded) overlayKey else null
    }

    internal suspend fun clearLivePreviewFrameOverlay() {
        contentRepository.photoProcessor.clearLivePreviewFrameOverlay()
    }

    /**
     * 执行一帧 60fps 编辑页 GPU 直出渲染（零回读、零 Bitmap 分配）。
     */
    internal suspend fun renderLivePreviewFrame(
        photo: MediaData,
        surfaceTexture: SurfaceTexture,
        surfaceWidth: Int,
        surfaceHeight: Int,
        sourceKey: String,
        geometry: LivePreviewGeometry,
        frameOverlayKey: String? = null,
        showOrigin: Boolean,
    ): Boolean {
        val metadata = buildLiveEditMetadata(photo)
        val colorCorrection = contentRepository.photoProcessor.resolveColorCorrection(metadata)
        return contentRepository.photoProcessor.renderLivePreviewToSurface(
            surfaceTexture = surfaceTexture,
            surfaceWidth = surfaceWidth,
            surfaceHeight = surfaceHeight,
            sourceKey = sourceKey,
            baselineLayer = colorCorrection.baselineLayer,
            creativeLayer = colorCorrection.creativeLayer,
            geometry = geometry,
            frameOverlayKey = frameOverlayKey,
            showOrigin = showOrigin,
        )
    }

    internal fun detachLivePreviewSurfaceAsync(
        surfaceTexture: SurfaceTexture,
        releaseAfterDetach: Boolean = false,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                contentRepository.photoProcessor.detachLivePreviewSurface(surfaceTexture)
            } finally {
                if (releaseAfterDetach) {
                    runCatching { surfaceTexture.release() }
                }
            }
        }
    }

    internal fun releaseLivePreviewResourcesAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            contentRepository.photoProcessor.releaseLivePreviewResources()
        }
    }

    internal suspend fun getDetailTileSource(
        photo: MediaData,
        showOrigin: Boolean,
        allowRender: Boolean,
    ): DetailTileSource? = withContext(Dispatchers.IO) {
        if (photo.isVideo) return@withContext null
        val context = getApplication<Application>()
        val refreshKey = photoRefreshKeys[photo.id] ?: 0L

        try {
            val metadata = photo.metadata ?: photo.relatedPhoto?.metadata
                ?: GalleryManager.loadMetadata(context, photo.id) ?: MediaMetadata()
            if (showOrigin) {
                val originals = previewInputUris(context, photo, metadata, showOrigin = true)
                return@withContext originals.firstOrNull()?.let {
                    DetailTileSource(it, metadata.hasEmbeddedGainmap, originals.drop(1))
                }
            }

            val isRaw = isRawCapture(context, photo.id)
            val wantsHdr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                metadata.manualHdrEffectEnabled
            GalleryManager.getExistingBakedPreviewFile(context, photo.id)?.let { bakedPreview ->
                return@withContext DetailTileSource(Uri.fromFile(bakedPreview), isHdr = wantsHdr)
            }
            if (wantsHdr) {
                if (GalleryManager.isHdrWorkInFlight(photo.id)) return@withContext null
                val hdr = GalleryManager.getDetailHdrTileFile(context, photo.id, metadata)
                if (hdr != null) return@withContext DetailTileSource(Uri.fromFile(hdr), isHdr = true)
                // The RAW preview may already be displaying its gainmap. Keep that rendition
                // until the corresponding full-size HDR source is available.
                if (isRaw) {
                    val generation = GalleryManager.detailHdrTileGeneration(context, photo.id, metadata)
                        ?: return@withContext null
                    val key = detailTileKey(photo, metadata, generation)
                    return@withContext detailTileCache.getOrRender(key, true, allowRender, isCurrent = {
                        (photoRefreshKeys[photo.id] ?: 0L) == refreshKey &&
                            GalleryManager.detailHdrTileGeneration(context, photo.id, metadata) == generation &&
                            detailTileKey(photo, metadata, generation) == key
                    }) { output ->
                        val processor = contentRepository.photoProcessor
                        val budget = detailRenderBudget(context)
                        val textureLimit = processor.detailTileTextureLimit()
                        try {
                            GalleryManager.writeRawHdrDetailTileFile(context, photo.id, metadata, output) { w, h, dng ->
                                val bytesPerPixel = if (dng) DNG_HDR_DETAIL_WORKING_BYTES_PER_PIXEL
                                    else RAW_SIDECAR_DETAIL_WORKING_BYTES_PER_PIXEL
                                canRenderDetail(w, h, textureLimit, budget, bytesPerPixel)
                            }
                        } finally {
                            processor.releaseDetailTileRenderBuffers()
                        }
                    }
                }
            }

            val inputs = previewInputUris(context, photo, metadata, showOrigin = false)
            val denoise = (metadata.noiseReduction ?: 0f) to (metadata.chromaNoiseReduction ?: 0f)
            val denoised = withPreviewDenoiseBase(context, photo, metadata, isRaw, denoise) { it }
            if (!wantsHdr && !metadata.hasEmbeddedGainmap && !hasDetailComposition(metadata)) {
                val sources = listOfNotNull(denoised?.let(Uri::fromFile)) + inputs
                return@withContext sources.firstOrNull()?.let { DetailTileSource(it, false, sources.drop(1)) }
            }
            if (inputs.isEmpty() && denoised == null) return@withContext null

            val generation = detailSourceGeneration(context, photo, inputs, denoised)
            val key = detailTileKey(photo, metadata, generation)
            detailTileCache.getOrRender(key, false, allowRender, isCurrent = {
                (photoRefreshKeys[photo.id] ?: 0L) == refreshKey &&
                    detailTileKey(photo, metadata, detailSourceGeneration(
                        context, photo, previewInputUris(context, photo, metadata, false),
                        withPreviewDenoiseBase(context, photo, metadata, isRaw, denoise) { it },
                    )) == key
            }) { output ->
                writeSdrDetailTileFile(context, photo, metadata, isRaw, denoise, output)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: OutOfMemoryError) {
            PLog.w(TAG, "Full-resolution preview allocations failed for ${photo.id}", error)
            null
        } catch (error: Exception) {
            PLog.w(TAG, "Full-resolution preview unavailable for ${photo.id}", error)
            null
        }
    }

    private suspend fun writeSdrDetailTileFile(
        context: Context,
        photo: MediaData,
        metadata: MediaMetadata,
        isRaw: Boolean,
        denoise: Pair<Float, Float>,
        output: File,
    ): Boolean {
        val processor = contentRepository.photoProcessor
        val budget = detailRenderBudget(context)
        val textureLimit = processor.detailTileTextureLimit()
        val input = loadPreviewInput(context, photo, metadata, false, isRaw, denoise) { uri ->
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            } catch (error: IOException) {
                PLog.w(TAG, "Cannot read detail preview dimensions: $uri", error)
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) return@loadPreviewInput null
            check(canRenderDetail(options.outWidth, options.outHeight, textureLimit, budget, SDR_DETAIL_WORKING_BYTES_PER_PIXEL)) {
                "Detail render exceeds resource budget for ${options.outWidth}x${options.outHeight}"
            }
            GalleryManager.loadBitmap(context, uri)
        } ?: return false

        var rendered: Bitmap? = null
        try {
            if (maxOf(input.width, input.height) <= FULL_QUALITY_PREVIEW_MAX_EDGE) return false
            val bitmap = processor.processBitmap(
                context, photo.id, input, if (isRaw) metadata.copy(sharpening = 0f) else metadata,
                sharpening = if (isRaw) 0f else metadata.sharpening ?: 0f,
                forDetailTiles = true,
            )
            rendered = bitmap
            currentCoroutineContext().ensureActive()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()) {
                bitmap.gainmap = null
            }
            return FileOutputStream(output).use { UltraHdrWriter.writeJpeg(UltraHdrWriter.Request(bitmap, it, 96)) }
        } finally {
            rendered?.takeIf { it !== input }?.recycle()
            input.recycle()
            processor.releaseDetailTileRenderBuffers()
        }
    }

    private fun detailSourceGeneration(context: Context, photo: MediaData, inputs: List<Uri>, denoised: File?): String {
        // The denoise file's mtime is its LRU access time. Its name already identifies
        // the original content and noise parameters.
        val denoiseStamp = denoised?.let { "${it.name}:${it.length()}" }
        return "$denoiseStamp|" + inputs.joinToString("|") { detailInputGeneration(context, it, photo) }
    }

    private fun hasDetailComposition(metadata: MediaMetadata): Boolean =
        metadata.lutId != null || metadata.colorRecipeParams?.isDefault() == false ||
            metadata.baselineTarget == BaselineColorCorrectionTarget.RAW &&
            (metadata.baselineLutId != null || metadata.baselineColorRecipeParams?.isDefault() == false) ||
            metadata.frameId != null || metadata.postCropRegion != null || metadata.postMirrorHorizontal ||
            PostEditGeometry.normalizeRotation(metadata.postRotationDegrees) != 0 ||
            PostEditGeometry.normalizeStraightenDegrees(metadata.postStraightenDegrees) != 0f

    private suspend fun detailTileKey(photo: MediaData, metadata: MediaMetadata, generation: String): String =
        buildString {
            append(photo.id).append('|').append(generation).append('|')
            append(metadata.copy(exportedUris = emptyList(), customProperties = metadata.customProperties.toSortedMap()))
            val lutManager = contentRepository.lutManager
            for (lut in listOfNotNull(metadata.lutId, metadata.baselineLutId)) {
                val info = lutManager.getLutInfo(lut)
                append('|').append(info?.fileName)
                if (info != null && !info.isBuiltIn) append(RawHdrSidecarStore.originalGeneration(File(info.fileName)))
            }
            if (metadata.colorRecipeParams == null) metadata.lutId?.let {
                append('|').append(lutManager.loadColorRecipeParams(it))
            }
            if (metadata.baselineColorRecipeParams == null) metadata.baselineLutId?.let {
                append('|').append(lutManager.loadColorRecipeParams(it, metadata.baselineTarget))
            }
            metadata.frameId?.let { id ->
                val frameManager = contentRepository.frameManager
                val info = frameManager.getFrameInfo(id)
                append('|').append(info?.path)
                if (info != null && !info.isBuiltIn) append(RawHdrSidecarStore.originalGeneration(File(info.path)))
                if (metadata.customProperties.isEmpty()) append('|').append(frameManager.loadCustomProperties(id).toSortedMap())
            }
        }

    private fun detailInputGeneration(context: Context, uri: Uri, photo: MediaData): String {
        val generation = if (uri.scheme == "file") {
            uri.path?.let { RawHdrSidecarStore.originalGeneration(File(it)) }
        } else {
            runCatching {
                val columns = arrayOf(MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE)
                context.contentResolver.query(uri, columns, null, null, null)?.use {
                    if (it.moveToFirst()) "${it.getLong(0)}:${it.getLong(1)}" else null
                }
            }.getOrNull() ?: "${photo.dateAdded}:${photo.size}:${photoRefreshKeys[photo.id] ?: 0L}"
        }
        return "$uri:$generation"
    }

    private fun detailRenderBudget(context: Context): Long {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return 0L
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        return (memory.availMem - memory.threshold).coerceAtLeast(0L)
    }

    private fun canRenderDetail(width: Int, height: Int, textureLimit: Int, budget: Long, bytesPerPixel: Int): Boolean =
        width in 1..textureLimit && height in 1..textureLimit &&
            width.toLong() * height <= budget / bytesPerPixel

    suspend fun getDetailBitmap(
        photo: MediaData,
        maxEdge: Int = FULL_QUALITY_PREVIEW_MAX_EDGE,
    ): Bitmap? {
        if (photo.isVideo) return null
        return withContext(Dispatchers.IO) {
            try {
                val context = getApplication<Application>()
                val metadata =
                    photo.metadata
                        ?: photo.relatedPhoto?.metadata
                        ?: GalleryManager.loadMetadata(context, photo.id)
                        ?: MediaMetadata()

                val detailCacheKey = detailCacheKey(photo, metadata, false, maxEdge)
                val shouldUseHdrDetail = shouldUseHdrDetail(metadata)

                // HDR detail must be derived from the original render path, not bokeh.jpg,
                // otherwise SDR bokeh cache would override HDR-capable sources.

                if (!shouldUseHdrDetail) {
                    return@withContext null
                }

                if (GalleryManager.isHdrWorkInFlight(photo.id)) {
                    PLog.d(TAG, "getDetailBitmap: HDR work in flight for ${photo.id}, using preview fallback")
                    return@withContext null
                }

                val detailMaxBytes = minOf(
                    HDR_DETAIL_MAX_BITMAP_BYTES,
                    detailBitmapCache.maxSize().toLong() / 2L,
                )

                if (supportsRawHdrSidecar(metadata)) {
                    val generation = GalleryManager.rawHdrDetailGeneration(context, photo.id, metadata)
                    if (generation != null) {
                        val rawCacheKey = "${detailCacheKey}_raw_$generation"
                        val cachedRaw = detailBitmapCache.get(rawCacheKey)
                        if (cachedRaw != null && !cachedRaw.isRecycled) return@withContext cachedRaw

                        val rawDetail = GalleryManager.buildRawHdrDetailBitmap(
                            context, photo.id, metadata, maxEdge, detailMaxBytes,
                        )
                        if (rawDetail != null) {
                            val stillCurrent = GalleryManager.rawHdrDetailGeneration(context, photo.id, metadata) == generation &&
                                detailCacheKey(photo, metadata, false, maxEdge) == detailCacheKey &&
                                !GalleryManager.isHdrWorkInFlight(photo.id)
                            if (!stillCurrent) {
                                rawDetail.recycle()
                                return@withContext null
                            }
                            detailBitmapCache.put(rawCacheKey, rawDetail)
                            return@withContext rawDetail
                        }
                    }
                }

                val cachedDetail = detailBitmapCache.get(detailCacheKey)
                if (cachedDetail != null && !cachedDetail.isRecycled) {
                    PLog.d(TAG, "getDetailBitmap: hit detail cache for ${photo.id}")
                    return@withContext cachedDetail
                }

                val bakedPreview = GalleryManager.getExistingBakedPreviewFile(context, photo.id)
                if (bakedPreview != null) {
                    val bakedHdr = GalleryManager.loadBitmap(
                        context = context,
                        uri = Uri.fromFile(bakedPreview),
                        maxEdge = maxEdge,
                        preserveHdr = true,
                        maxByteCount = detailMaxBytes,
                    )
                    if (bakedHdr != null) {
                        val hasGainmap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                            bakedHdr.hasGainmap()
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || hasGainmap) {
                            detailBitmapCache.put(detailCacheKey, bakedHdr)
                            return@withContext bakedHdr
                        }
                        bakedHdr.recycle()
                    }
                }

                val detailFile = GalleryManager.getDetailHdrFile(context, photo.id)
                if (detailFile.exists()) {
                    val diskCached = GalleryManager.loadBitmap(
                        context = context,
                        uri = Uri.fromFile(detailFile),
                        maxEdge = maxEdge,
                        preserveHdr = true,
                        maxByteCount = detailMaxBytes,
                    )
                    if (diskCached != null) {
                        val hasGainmap = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                            diskCached.hasGainmap()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !hasGainmap) {
                            PLog.e(
                                TAG,
                                "Scaled HDR detail lost gainmap: photo=${photo.id} " +
                                    "size=${diskCached.width}x${diskCached.height} " +
                                    "config=${diskCached.config} bytes=${diskCached.byteCount}"
                            )
                            diskCached.recycle()
                        } else {
                            detailBitmapCache.put(detailCacheKey, diskCached)
                            PLog.d(
                                TAG,
                                "getDetailBitmap: loaded scaled HDR detail for ${photo.id}, " +
                                    "size=${diskCached.width}x${diskCached.height} " +
                                    "config=${diskCached.config} bytes=${diskCached.byteCount} " +
                                    "hasGainmap=$hasGainmap maxEdge=$maxEdge"
                            )
                            return@withContext diskCached
                        }
                    }
                }

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return@withContext null
                val dngFile = GalleryManager.getDngFile(context, photo.id)
                val dngGeneration = RawHdrSidecarStore.originalGeneration(dngFile) ?: return@withContext null
                val rawFallbackKey = "${detailCacheKey}_dng_$dngGeneration"
                val cachedRawFallback = detailBitmapCache.get(rawFallbackKey)
                if (cachedRawFallback != null && !cachedRawFallback.isRecycled) return@withContext cachedRawFallback

                val rawFallback = GalleryManager.buildRawHdrDetailBitmap(
                    context, photo.id, metadata, maxEdge, detailMaxBytes,
                    renderDngFallback = true,
                ) ?: return@withContext null
                val stillCurrent = RawHdrSidecarStore.originalGeneration(dngFile) == dngGeneration &&
                    detailCacheKey(photo, metadata, false, maxEdge) == detailCacheKey &&
                    !GalleryManager.isHdrWorkInFlight(photo.id)
                if (!stillCurrent) {
                    rawFallback.recycle()
                    return@withContext null
                }
                val persistedGeneration = if (supportsRawHdrSidecar(metadata)) {
                    GalleryManager.rawHdrDetailGeneration(context, photo.id, metadata)
                } else {
                    null
                }
                detailBitmapCache.put(
                    persistedGeneration?.let { "${detailCacheKey}_raw_$it" } ?: rawFallbackKey,
                    rawFallback,
                )
                rawFallback
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to create detail bitmap", e)
                null
            }
        }
    }

    fun shouldPrioritizeDetailBitmap(photo: MediaData): Boolean {
        val context = getApplication<Application>()
        val metadata =
            photo.metadata
                ?: photo.relatedPhoto?.metadata
                ?: MediaMetadata()
        if (!shouldUseHdrDetail(metadata)) {
            return false
        }
        val detailCacheKey = detailCacheKey(photo, metadata, false)
        val cachedDetail = detailBitmapCache.get(detailCacheKey)
        if (cachedDetail != null && !cachedDetail.isRecycled) {
            return true
        }
        if (GalleryManager.rawHdrDetailGeneration(context, photo.id, metadata) != null) {
            return true
        }
        if (GalleryManager.getDetailHdrFile(context, photo.id).exists()) {
            return true
        }
        if (GalleryManager.getExistingBakedPreviewFile(context, photo.id) != null) {
            return true
        }
        return metadata.hasEmbeddedGainmap
    }

    /**
     * 保存编辑：
     * - [EditSaveTarget.INTERNAL]：在应用内部保存非破坏性元数据（保留内部照片模式）
     * - [EditSaveTarget.OVERWRITE_ORIGINAL]：直接渲染并覆盖系统相册原文件，不在应用内保留照片
     * - [EditSaveTarget.SAVE_AS_NEW]：直接渲染并另存为系统相册新文件，不在应用内保留照片
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun saveEditMetadata(
        photo: MediaData,
        saveTarget: EditSaveTarget = if (_retainInternalPhotos.value) {
            EditSaveTarget.INTERNAL
        } else {
            EditSaveTarget.SAVE_AS_NEW
        },
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (isSavingEditMetadata) return
        val look = editLook.value
        val syncLutId = look.lutId?.takeIf {
            editSyncAdjustmentsToLut && it != "none" && !PhotoColorMatch.isId(it)
        }
        val savedLook = if (syncLutId != null) {
            look.withSyncedLutRecipe()
        } else {
            look
        }
        // 检查 VIP 权限
        val currentLut = availableLuts.find { it.id == savedLook.lutId }
        if (currentLut?.isVip == true && !isPurchased.value) {
            showPaymentDialog = true
            onComplete(false)
            return
        }

        isSavingEditMetadata = true
        viewModelScope.launch {
            val context = getApplication<Application>()
            var transientTargetIdToCleanup: String? = null
            try {
                bokehJob?.join()
                if (saveTarget != EditSaveTarget.INTERNAL && photo.isVideo) {
                    if (!isVideoTransformerExportSupported()) {
                        onComplete(false)
                        return@launch
                    }
                    val exportOption = getVideoExportOptions(photo).firstOrNull {
                        it.resolution == com.hinnka.mycamera.lut.VideoExportResolution.ORIGINAL && it.isSelectable
                    }
                    if (exportOption == null) {
                        onComplete(false)
                        return@launch
                    }
                    if (syncLutId != null) {
                        contentRepository.lutManager.saveColorRecipeParams(syncLutId, savedLook.recipe)
                    }
                    val lutId = savedLook.lutId
                    val lutConfig = lutId?.let { contentRepository.lutManager.loadLut(it) }
                    val inputUri = photo.sourceUri ?: photo.uri
                    val baseName = photo.displayName
                        .substringBeforeLast(".")
                        .ifBlank { "PhotonCamera_video" }
                    val lutSuffix = lutId?.let {
                        contentRepository.lutManager.getLutInfo(it)?.getName() ?: ""
                    }?.let { if (it.isNotEmpty()) ".$it" else "" } ?: ""
                    val outputName = "${baseName}${lutSuffix}_edit"
                    val resultUri = exportVideoWithEffects(
                        context = context,
                        inputUri = inputUri,
                        lutConfig = lutConfig,
                        recipeParams = savedLook.recipe,
                        exportOption = exportOption,
                        outputDisplayName = outputName,
                        sourceLogProfileOverride = editVideoProfileOverride,
                        overwriteTargetUri = photo.uri.takeIf { saveTarget == EditSaveTarget.OVERWRITE_ORIGINAL },
                    )
                    if (resultUri != null) {
                        GalleryManager.notifySystemGalleryExported(resultUri)
                        if (saveTarget == EditSaveTarget.OVERWRITE_ORIGINAL) {
                            invalidatePreviewCache(photo.id)
                            photoRefreshKeys[photo.id] = System.currentTimeMillis()
                            preparedPhotoThumbnailRefreshKeys[photo.id] = System.currentTimeMillis()
                            coil.Coil.imageLoader(context).memoryCache?.clear()
                        }
                        exitEditMode()
                        loadSystemPhotos(reset = true)
                        if (saveTarget == EditSaveTarget.SAVE_AS_NEW) {
                            resultUri.lastPathSegment?.let(::setCurrentSystemPhotoById)
                        }
                        onComplete(true)
                    } else {
                        onComplete(false)
                    }
                    return@launch
                }

                val wasSystemPhoto = selectedTab == GalleryTab.SYSTEM

                val targetPhotoId = if (saveTarget != EditSaveTarget.INTERNAL) {
                    val existingTransient = transientEditImportedPhotoId ?: photo.relatedPhoto?.id
                    val resolvedId = existingTransient ?: GalleryManager.importPhoto(
                        context,
                        photo.uri,
                        savedLook.lutId
                    )
                    if (resolvedId != null) {
                        transientTargetIdToCleanup = resolvedId
                        if (existingTransient == null) {
                            photo.metadata = GalleryManager.loadMetadata(context, resolvedId)
                            currentMediaMetadata = photo.metadata
                        }
                    }
                    resolvedId
                } else if (wasSystemPhoto) {
                    photo.relatedPhoto?.id ?: run {
                        val importedId = GalleryManager.importPhoto(
                            context,
                            photo.uri,
                            savedLook.lutId
                        )
                        if (importedId != null) {
                            photo.metadata = GalleryManager.loadMetadata(context, importedId)
                            currentMediaMetadata = photo.metadata
                        }
                        importedId
                    }
                } else {
                    photo.id
                }

                if (targetPhotoId == null) {
                    onComplete(false)
                    return@launch
                }

                val targetMetadata = GalleryManager.loadMetadata(context, targetPhotoId)
                    ?: photo.relatedPhoto?.metadata
                    ?: currentMediaMetadata
                    ?: photo.metadata
                val rawBaselineLutId = editRawBaselineLutId.value
                val rawBaselineRecipeParams = loadRawBaselineRecipeParams(rawBaselineLutId)
                val baseWidth = targetMetadata?.width?.takeIf { it > 0 }
                    ?: photo.relatedPhoto?.width?.takeIf { it > 0 }
                    ?: photo.width
                val baseHeight = targetMetadata?.height?.takeIf { it > 0 }
                    ?: photo.relatedPhoto?.height?.takeIf { it > 0 }
                    ?: photo.height
                val (w, h) = PostEditGeometry.editedDimensions(
                    baseWidth,
                    baseHeight,
                    editRotationDegrees.value,
                    editStraightenDegrees.value
                )
                val finalCropRegion = editCropRect.value?.let { rectF ->
                    android.graphics.Rect(
                        (rectF.left * w).roundToInt(),
                        (rectF.top * h).roundToInt(),
                        (rectF.right * w).roundToInt(),
                        (rectF.bottom * h).roundToInt()
                    )
                }
                
                val spectralFilmTuning = editRawSpectralFilmTuning.value
                val success = GalleryManager.updateMetadata(context, targetPhotoId) { current ->
                    current.copy(
                        lutId = savedLook.lutId,
                        frameId = editFrameId.value,
                        customProperties = RawMgcTuningSnr.preserveCaptureProperties(
                            original = current.customProperties,
                            edited = (currentMediaMetadata?.customProperties
                                ?: targetMetadata?.customProperties.orEmpty()).toMutableMap().apply {
                                if (photo.isVideo) {
                                    remove(VideoColorMetadata.OVERRIDE_KEY)
                                    editVideoProfileOverride?.let { put(VideoColorMetadata.OVERRIDE_KEY, it.name) }
                                }
                                if (editRawToneMappingParameters.value.monochromeMode) {
                                    put(
                                        MonochromeConfig.CUSTOM_PROPERTY_FILTER,
                                        editRawToneMappingParameters.value.monochromeFilter.id,
                                    )
                                    put(
                                        MonochromeConfig.CUSTOM_PROPERTY_CURVE,
                                        editRawToneMappingParameters.value.monochromeToneStyle.id,
                                    )
                                }
                            },
                        ),
                        colorRecipeParams = savedLook.recipe,
                        photoColorRecipeEdits = savedLook.edits.toJson(),
                        sharpening = editSharpening.value,
                        noiseReduction = editNoiseReduction.value,
                        chromaNoiseReduction = editChromaNoiseReduction.value,
                        rawExposureCompensation = editRawExposureCompensation.value,
                        rawAutoExposure = editRawAutoExposure.value &&
                            editRawToneMappingParameters.value.adaptiveExposureMode == RawAdaptiveExposureMode.OFF,
                        rawMeteringMode = editRawMeteringMode.value,
                        rawHighlightsAdjustment = editRawHighlightsAdjustment.value,
                        rawShadowsAdjustment = editRawShadowsAdjustment.value,
                        rawBlackPointCorrection = editRawBlackPointCorrection.value,
                        rawWhitePointCorrection = editRawWhitePointCorrection.value,
                        rawLensShadingCorrectionEnabled = editRawLensShadingCorrectionEnabled.value,
                        rawBlackLevelMode = editRawBlackLevelMode.value,
                        rawCustomBlackLevel = editRawCustomBlackLevel.value,
                        rawWhiteLevelMode = editRawWhiteLevelMode.value,
                        rawCustomWhiteLevel = editRawCustomWhiteLevel.value,
                        rawCfaCorrectionMode = editRawCfaCorrectionMode.value,
                        rawDcpId = editRawDcpId.value,
                        rawCalibrationDcpId = editRawCalibrationDcpId.value,
                        rawEmbeddedDngProfileId = editRawEmbeddedDngProfileId.value,
                        rawHncsProfileId = editRawHncsProfileId.value,
                        rawHncsRenderIntent = editRawHncsRenderIntent.value,
                        rawHncsFilmCurveMode = editRawHncsFilmCurveMode.value,
                        baselineTarget = rawBaselineLutId?.let { BaselineColorCorrectionTarget.RAW },
                        baselineLutId = rawBaselineLutId,
                        baselineColorRecipeParams = rawBaselineRecipeParams,
                        rawRenderingEngine = editRawRenderingEngine.value,
                        rawToneMappingParameters = editRawToneMappingParameters.value.normalized(),
                        spectralFilmStock = editRawSpectralFilmStock.value,
                        spectralFilmPrint = editRawSpectralFilmPrint.value,
                        spectralFilmParameters = spectralFilmTuning.encodeParameters(),
                        fotufilmDocument = FotufilmDocumentStorage.encode(editRawFotufilmDocument.value),
                        computationalAperture = editComputationalAperture.value,
                        computationalBokehStyle = editBokehStyle.value.persistedName,
                        computationalDepthModel = current.computationalDepthModel
                            ?.takeIf { current.bokehDepthModel == editDepthModel.value }
                            ?: editDepthModel.value.persistedName,
                        focusPointX = editFocusPointX.value,
                        focusPointY = editFocusPointY.value,
                        postCropRegion = finalCropRegion,
                        postRotationDegrees = editRotationDegrees.value,
                        postStraightenDegrees = editStraightenDegrees.value,
                        postMirrorHorizontal = editMirrorHorizontal.value,
                        applyEffectsToVideo = editApplyEffectsToVideo.value
                    ).keepLegacyBokehCache(current)
                }

                if (success != null) {
                    if (syncLutId != null) {
                        contentRepository.lutManager.saveColorRecipeParams(syncLutId, savedLook.recipe)
                    }
                    withContext(Dispatchers.IO) {
                        GalleryManager.patchDngCorrections(context, targetPhotoId, success)
                        if ((success.computationalAperture ?: 0f) <= 0f) {
                            GalleryManager.deleteBokehFiles(context, targetPhotoId)
                        } else if (!GalleryManager.publishEditBokehFile(context, targetPhotoId, success) &&
                            (targetMetadata?.hasSameBokehSettings(success) != true ||
                                GalleryManager.getCachedBokehFile(context, targetPhotoId, success) == null)
                        ) {
                            refreshBokehRendition(context, targetPhotoId, success, photo.uri)
                        }
                    }

                    if (saveTarget != EditSaveTarget.INTERNAL) {
                        val isTargetRaw = GalleryManager.getDngFile(context, targetPhotoId).isFile
                        if (!isTargetRaw &&
                            ((success.noiseReduction ?: 0f) > 0f || (success.chromaNoiseReduction ?: 0f) > 0f)
                        ) {
                            withContext(Dispatchers.IO) {
                                buildPhotonDenoiseBase(context, targetPhotoId, success)
                            }
                        }
                        val quality = userPreferencesRepository.latest().photoQuality
                        val exported = GalleryManager.exportPhoto(
                            context = context,
                            id = targetPhotoId,
                            photoProcessor = contentRepository.photoProcessor,
                            metadata = success,
                            sharpeningValue = success.sharpening,
                            noiseReductionValue = success.noiseReduction ?: 0f,
                            chromaNoiseReductionValue = success.chromaNoiseReduction ?: 0f,
                            photoQuality = quality,
                            overwriteTargetUri = photo.uri.takeIf { saveTarget == EditSaveTarget.OVERWRITE_ORIGINAL },
                        )
                        val exportedSystemId = if (saveTarget == EditSaveTarget.SAVE_AS_NEW) {
                            GalleryManager.consumeExportedSystemPhotoId(targetPhotoId)
                        } else {
                            null
                        }
                        if (exported) {
                            if (saveTarget == EditSaveTarget.OVERWRITE_ORIGINAL) {
                                invalidatePreviewCache(photo.id)
                                photoRefreshKeys[photo.id] = System.currentTimeMillis()
                                preparedPhotoThumbnailRefreshKeys[photo.id] = System.currentTimeMillis()
                                coil.Coil.imageLoader(context).memoryCache?.clear()
                            }
                            transientEditImportedPhotoId = null
                            unlinkTransientSystemPhoto(targetPhotoId)
                            withContext(Dispatchers.IO) {
                                GalleryManager.deletePhotoOnly(context, targetPhotoId)
                                if (photo.id != targetPhotoId) {
                                    GalleryManager.deleteEditBokehFile(context, photo.id)
                                }
                            }
                            transientTargetIdToCleanup = null
                            exitEditMode()
                            loadSystemPhotos(reset = true)
                            if (saveTarget == EditSaveTarget.SAVE_AS_NEW && exportedSystemId != null) {
                                setCurrentSystemPhotoById(exportedSystemId)
                            }
                        }
                        onComplete(exported)
                        return@launch
                    }

                    currentMediaMetadata = success
                    photo.metadata = success
                    photo.relatedPhoto?.metadata = success

                    // 系统相册项保存后保留 SYSTEM tab，通过 relatedPhoto 展示导入副本的编辑结果。
                    if (wasSystemPhoto) {
                        loadPhotos(reset = true)
                        applyPhotoMetadataUpdateToMemory(targetPhotoId, success)
                        _photos.value.firstOrNull { it.id == targetPhotoId }?.let { updatedPhoto ->
                            linkSystemPhotoToPhoton(photo.id, updatedPhoto)
                        }
                    } else {
                        // 更新 photos 列表中对应照片的 metadata，触发 UI 刷新
                        val updatedPhotos = _photos.value.map { p ->
                            if (p.id == targetPhotoId) {
                                p.copy(metadata = success)
                            } else {
                                p
                            }
                        }
                        _photos.value = updatedPhotos
                    }

                    // 同步更新 latestPhoto
                    if (_latestPhoto.value?.id == targetPhotoId) {
                        _latestPhoto.value = _latestPhoto.value?.copy(metadata = success)
                    }

                    exitEditMode()
                    invalidatePreviewCache(targetPhotoId)
                    GalleryManager.deleteBakedPreviewFile(context, targetPhotoId)
                    GalleryManager.deleteDetailHdrFile(context, targetPhotoId)
                    GalleryManager.queueDetailHdrCacheBuild(
                        context = context,
                        photoId = targetPhotoId,
                        metadata = success,
                        sharpening = success.sharpening ?: 0f,
                        noiseReduction = success.noiseReduction ?: 0f,
                        chromaNoiseReduction = success.chromaNoiseReduction ?: 0f
                    )
                    GalleryManager.updateThumbnail(
                        context = context,
                        photoId = targetPhotoId,
                        photoProcessor = contentRepository.photoProcessor,
                        metadata = success
                    )
                    photoRefreshKeys[targetPhotoId] = System.currentTimeMillis()
                }
                onComplete(success != null)
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to save metadata", e)
                onComplete(false)
            } finally {
                val leftoverTransient = transientTargetIdToCleanup
                if (leftoverTransient != null && leftoverTransient != transientEditImportedPhotoId) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        GalleryManager.deletePhotoOnly(context, leftoverTransient)
                    }
                }
                isSavingEditMetadata = false
            }
        }
    }

    /**
     * 刷新 RAW 照片的预览图
     */
    fun refreshRawPreview(
        photo: MediaData,
        forceRegeneratePhotonPgtm: Boolean = false,
        refreshLegacyExposure: Boolean = false,
        onComplete: (Boolean) -> Unit = {},
    ) {
        if (refreshingPhotos.contains(photo.id)) return

        viewModelScope.launch {
            refreshingPhotos.add(photo.id)
            try {
                val context = getApplication<Application>()
                val result = GalleryManager.refreshRawPreview(
                    context = context,
                    photoId = photo.id,
                    forceRegeneratePhotonPgtm = forceRegeneratePhotonPgtm,
                    refreshLegacyExposure = refreshLegacyExposure,
                )
                if (result != null) {
                    val updatedMetadata = updatePhotoMetadata(photo.id) { it }
                    updatedMetadata?.let { applyRawDevelopMetadataToEditState(it) }
                    // 更新刷新密钥以强制 UI 重新加载
                    photoRefreshKeys[photo.id] = System.currentTimeMillis()
                    invalidatePreviewCache(photo.id)

                    // 触发列表更新
                    val updatedPhotos = _photos.value.map { p ->
                        if (p.id == photo.id) {
                            p.copy()
                        } else {
                            p
                        }
                    }
                    _photos.value = updatedPhotos
                    onComplete(true)
                } else {
                    onComplete(false)
                }
            } finally {
                refreshingPhotos.remove(photo.id)
            }
        }
    }

    /**
     * 导出照片到公共目录（带 LUT 烘焙）
     */
    fun exportPhoto(
        photo: MediaData,
        bitmap: Bitmap? = null,
        suffix: String? = null,
        bitmapIsBurstFrame: Boolean = false,
        onComplete: (Boolean) -> Unit = {}
    ) {
        if (photo.isVideo) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            var photoId = photo.id
            if (selectedTab == GalleryTab.SYSTEM) {
                photoId = photo.relatedPhoto?.id ?: photoId
            }
            GalleryManager.awaitDeferredRawDng(photoId)
            val metadata = GalleryManager.loadMetadata(getApplication(), photoId) ?: photo.metadata
            ?: MediaMetadata()
            val context = getApplication<Application>()
            val success = GalleryManager.exportPhoto(
                context, photoId, bitmap, contentRepository.photoProcessor, metadata,
                null, 0f, 0f, userPreferencesRepository.latest().photoQuality, suffix,
                bitmapIsBurstFrame = bitmapIsBurstFrame,
            )
            if (success) {
                exitEditMode()
                loadPhotos()
            }
            onComplete(success)
        }
    }

    /**
     * 导出视频：使用 Media3 Transformer 将 LUT / 色彩配方效果烘焙到视频文件并保存到系统相册。
     * 导出不修改原始视频，结果保存在 Movies/PhotonCamera/ 目录。
     */
    suspend fun getVideoExportOptions(photo: MediaData): List<VideoExportOption> {
        if (!photo.isVideo) return emptyList()
        val inputUri = photo.sourceUri ?: photo.uri
        return withContext(Dispatchers.IO) {
            resolveVideoExportOptions(
                context = getApplication<Application>(),
                inputUri = inputUri,
                fallbackWidth = photo.width,
                fallbackHeight = photo.height,
            )
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun exportVideo(
        photo: MediaData,
        exportOption: VideoExportOption,
        onComplete: (success: Boolean, exportedUri: android.net.Uri?) -> Unit = { _, _ -> }
    ) {
        if (!photo.isVideo) {
            onComplete(false, null)
            return
        }
        if (!exportOption.isSelectable) {
            PLog.w(TAG, "exportVideo skipped: selected option is not available: $exportOption")
            onComplete(false, null)
            return
        }
        if (!isVideoTransformerExportSupported()) {
            PLog.w(TAG, "exportVideo skipped: Media3 Transformer video export requires Android 12/API 31")
            onComplete(false, null)
            return
        }
        if (isVideoExporting) return

        viewModelScope.launch {
            isVideoExporting = true
            videoExportProgress = 0
            try {
                val context = getApplication<android.app.Application>()

                // 获取最新元数据（包含 lutId 和 colorRecipeParams）
                val metadata = GalleryManager.loadMetadata(context, photo.id) ?: photo.metadata

                // 加载 LUT 配置
                val lutId = metadata?.lutId
                val lutConfig = lutId?.let {
                    contentRepository.lutManager.loadLut(it)
                }

                // 获取色彩配方
                val recipeParams = metadata?.colorRecipeParams

                // 视频输入 URI：优先使用 sourceUri（PhotonCamera 录制的视频），否则使用 uri
                val inputUri = photo.sourceUri ?: photo.uri

                // 生成输出文件名（基于原始文件名加 _edit 后缀）
                val baseName = photo.displayName
                    .substringBeforeLast(".")
                    .ifBlank { "PhotonCamera_video" }
                val lutSuffix = lutId?.let {
                    contentRepository.lutManager.getLutInfo(it)?.getName() ?: ""
                }?.let { if (it.isNotEmpty()) ".$it" else "" } ?: ""
                val outputName = "${baseName}${lutSuffix}_edit"

                val resultUri = exportVideoWithEffects(
                    context = context,
                    inputUri = inputUri,
                    lutConfig = lutConfig,
                    recipeParams = recipeParams,
                    exportOption = exportOption,
                    outputDisplayName = outputName,
                    sourceLogProfileOverride = VideoColorMetadata.manualProfile(metadata?.customProperties),
                    onProgress = { progress ->
                        videoExportProgress = progress
                    }
                )

                // 记录导出 URI 到元数据并更新 UI 状态
                if (resultUri != null) {
                    updatePhotoMetadata(photo.id) { current ->
                        current.copy(exportedUris = current.exportedUris + resultUri.toString())
                    }
                    photoRefreshKeys[photo.id] = System.currentTimeMillis()
                }

                onComplete(resultUri != null, resultUri)
            } catch (e: Exception) {
                PLog.e(TAG, "exportVideo failed", e)
                onComplete(false, null)
            } finally {
                isVideoExporting = false
                videoExportProgress = 0
            }
        }
    }

    fun exportDng(
        photo: MediaData,
        onComplete: (Boolean) -> Unit = {}
    ) {
        if (photo.isVideo) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            var photoId = photo.id
            if (selectedTab == GalleryTab.SYSTEM) {
                photoId = photo.relatedPhoto?.id ?: photoId
            }
            val context = getApplication<Application>()
            GalleryManager.awaitDeferredRawDng(photoId)
            val dngFile = GalleryManager.getDngFile(context, photoId)
            val metadata = GalleryManager.loadMetadata(context, photoId) ?: photo.metadata ?: MediaMetadata()
            val success = GalleryManager.exportDng(context, photoId, dngFile, metadata)
            if (success) {
                loadPhotos()
            }
            onComplete(success)
        }
    }

    private fun canPasteBokehSettings(settings: MediaMetadata): Boolean {
        val model = settings.bokehDepthModel
        return isPurchased.value && (model !is DepthModel.Imported || DepthModelManager.isInstalled(getApplication(), model))
    }

    private fun applyCopiedEditSettings(
        current: MediaMetadata,
        copied: CopiedEditSettings,
        copyDetailProcessing: Boolean
    ): MediaMetadata {
        val settings = copied.metadata
        val canPasteBokeh = canPasteBokehSettings(settings)

        return current.copy(
            lutId = settings.lutId,
            frameId = settings.frameId,
            customProperties = RawMgcTuningSnr.preserveCaptureProperties(
                original = current.customProperties,
                edited = (settings.customProperties - VideoColorMetadata.OVERRIDE_KEY) +
                    current.customProperties.filterKeys { it == VideoColorMetadata.OVERRIDE_KEY },
            ),
            colorRecipeParams = settings.colorRecipeParams?.deepCopy(),
            photoColorRecipeEdits = settings.photoColorRecipeEdits,
            sharpening = if (copyDetailProcessing && settings.sharpening != null) {
                settings.sharpening
            } else {
                current.sharpening
            },
            noiseReduction =
                if (copyDetailProcessing && settings.noiseReduction != null) {
                    settings.noiseReduction
                } else {
                    current.noiseReduction
                },
            chromaNoiseReduction =
                if (copyDetailProcessing && settings.chromaNoiseReduction != null) {
                    settings.chromaNoiseReduction
                } else {
                    current.chromaNoiseReduction
                },
            computationalAperture = if (canPasteBokeh) settings.computationalAperture else current.computationalAperture,
            computationalBokehStyle = if (canPasteBokeh) settings.computationalBokehStyle else current.computationalBokehStyle,
            computationalDepthModel = if (canPasteBokeh) {
                settings.computationalDepthModel ?: settings.bokehDepthModel.persistedName
            } else current.computationalDepthModel,
            focusPointX = if (canPasteBokeh) settings.focusPointX else current.focusPointX,
            focusPointY = if (canPasteBokeh) settings.focusPointY else current.focusPointY,
            applyEffectsToVideo = settings.applyEffectsToVideo
        ).keepLegacyBokehCache(current)
    }

    /**
     * 从详情页将剪贴板设置直接保存到当前照片，不进入编辑模式。
     */
    fun pasteCopiedSettingsToPhoto(
        photo: MediaData,
        onComplete: (Boolean) -> Unit = {}
    ) {
        if (!_retainInternalPhotos.value) {
            onComplete(false)
            return
        }
        val copied = copiedEditSettings ?: run {
            onComplete(false)
            return
        }
        val selectedTabSnapshot = selectedTab

        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val result = withContext(Dispatchers.IO) {
                    val targetPhotoId = if (selectedTabSnapshot == GalleryTab.SYSTEM) {
                        photo.relatedPhoto?.id
                            ?: findPhotonPhotoBySourceUri(photo.uri)?.id
                            ?: GalleryManager.importPhoto(context, photo.uri, null)
                    } else {
                        photo.id
                    } ?: return@withContext null

                    val targetIsRaw = isRawCapture(context, targetPhotoId)
                    val fallbackMetadata = photo.relatedPhoto?.metadata
                        ?: photo.metadata
                        ?: MediaMetadata(
                            mediaType = photo.mediaType,
                            width = photo.width,
                            height = photo.height
                        )
                    var bokehChanged = false
                    val updated = GalleryManager.updateMetadata(
                        context,
                        targetPhotoId
                    ) { latest ->
                        val metadataWithResolvedSize =
                            if (latest.width > 0 && latest.height > 0) {
                                latest
                            } else {
                                latest.copy(
                                    width = fallbackMetadata.width,
                                    height = fallbackMetadata.height
                                )
                            }
                        applyCopiedEditSettings(
                            current = metadataWithResolvedSize,
                            copied = copied,
                            copyDetailProcessing = !targetIsRaw
                        ).also { bokehChanged = !latest.hasSameBokehSettings(it) }
                    } ?: return@withContext null

                    refreshPastedBokeh(context, targetPhotoId, updated, bokehChanged)
                    invalidatePreviewCache(targetPhotoId)
                    GalleryManager.deleteBakedPreviewFile(context, targetPhotoId)
                    GalleryManager.deleteDetailHdrFile(context, targetPhotoId)
                    GalleryManager.queueDetailHdrCacheBuild(
                        context = context,
                        photoId = targetPhotoId,
                        metadata = updated,
                        sharpening = updated.sharpening ?: 0f,
                        noiseReduction = updated.noiseReduction ?: 0f,
                        chromaNoiseReduction = updated.chromaNoiseReduction ?: 0f
                    )
                    GalleryManager.updateThumbnail(
                        context = context,
                        photoId = targetPhotoId,
                        photoProcessor = contentRepository.photoProcessor,
                        metadata = updated
                    )
                    targetPhotoId to updated
                }

                if (result == null) {
                    onComplete(false)
                    return@launch
                }
                val (targetPhotoId, updated) = result
                currentMediaMetadata = updated
                currentPhotoMetadataId = photo.id
                photo.relatedPhoto?.metadata = updated
                if (selectedTabSnapshot == GalleryTab.PHOTON) {
                    photo.metadata = updated
                }
                applyPhotoMetadataUpdateToMemory(targetPhotoId, updated)
                if (selectedTabSnapshot == GalleryTab.SYSTEM) {
                    loadPhotos(reset = true)
                    _photos.value.firstOrNull { it.id == targetPhotoId }?.let {
                        linkSystemPhotoToPhoton(photo.id, it)
                    }
                }
                photoRefreshKeys[targetPhotoId] = System.currentTimeMillis()
                onComplete(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to paste settings to photo ${photo.id}", e)
                onComplete(false)
            }
        }
    }

    /**
     * 将剪贴板中的设置批量应用到选中的照片。系统相册照片会先建立 Photon 副本，
     * 使粘贴保持非破坏性，并与单张编辑保存使用同一份元数据链路。
     */
    fun pasteCopiedSettingsToSelectedPhotos(
        onComplete: (successCount: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        if (!_retainInternalPhotos.value) {
            onComplete(0, 0)
            return
        }
        if (_isExporting.value || _isPastingSettings.value) return
        val copied = copiedEditSettings ?: run {
            onComplete(0, 0)
            return
        }
        val selectedSnapshot = selectedPhotos.filter { it.isImage }
        if (selectedSnapshot.isEmpty()) {
            onComplete(0, 0)
            return
        }
        val selectedTabSnapshot = selectedTab

        viewModelScope.launch {
            _isPastingSettings.value = true
            val total = selectedSnapshot.size
            pasteSettingsProgress = 0 to total
            _batchOperationProgress.value = GalleryBatchOperationProgress(
                operation = GalleryBatchOperation.PASTE_SETTINGS,
                completed = 0,
                total = total
            )
            var successCount = 0

            try {
                val context = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    selectedSnapshot.forEachIndexed { index, photo ->
                        var refreshedPhotoId: String? = null
                        try {
                            val targetPhotoId = if (selectedTabSnapshot == GalleryTab.SYSTEM) {
                                photo.relatedPhoto?.id
                                    ?: findPhotonPhotoBySourceUri(photo.uri)?.id
                                    ?: GalleryManager.importPhoto(context, photo.uri, null)
                            } else {
                                photo.id
                            }
                            if (targetPhotoId != null) {
                                val targetIsRaw = isRawCapture(context, targetPhotoId)
                                val current = GalleryManager.loadMetadata(context, targetPhotoId)
                                    ?: photo.relatedPhoto?.metadata
                                    ?: photo.metadata
                                    ?: MediaMetadata(
                                        width = photo.width,
                                        height = photo.height,
                                        mediaType = photo.mediaType
                                    )
                                var bokehChanged = false
                                val updated = GalleryManager.updateMetadata(
                                    context,
                                    targetPhotoId
                                ) { latest ->
                                    val metadataWithResolvedSize =
                                        if (latest.width > 0 && latest.height > 0) {
                                            latest
                                        } else {
                                            latest.copy(
                                                width = current.width,
                                                height = current.height
                                            )
                                        }
                                    applyCopiedEditSettings(
                                        metadataWithResolvedSize,
                                        copied,
                                        copyDetailProcessing = !targetIsRaw
                                    ).also { bokehChanged = !latest.hasSameBokehSettings(it) }
                                }
                                if (updated != null) {
                                    refreshPastedBokeh(context, targetPhotoId, updated, bokehChanged)
                                    invalidatePreviewCache(targetPhotoId)
                                    GalleryManager.deleteBakedPreviewFile(context, targetPhotoId)
                                    GalleryManager.deleteDetailHdrFile(context, targetPhotoId)
                                    GalleryManager.queueDetailHdrCacheBuild(
                                        context = context,
                                        photoId = targetPhotoId,
                                        metadata = updated,
                                        sharpening = updated.sharpening ?: 0f,
                                        noiseReduction = updated.noiseReduction ?: 0f,
                                        chromaNoiseReduction =
                                            updated.chromaNoiseReduction ?: 0f
                                    )
                                    GalleryManager.updateThumbnail(
                                        context = context,
                                        photoId = targetPhotoId,
                                        photoProcessor = contentRepository.photoProcessor,
                                        metadata = updated
                                    )
                                    refreshedPhotoId = targetPhotoId
                                    successCount += 1
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            PLog.e(
                                TAG,
                                "Failed to paste settings to selected photo ${photo.id}",
                                e
                            )
                        } finally {
                            withContext(Dispatchers.Main) {
                                val completed = index + 1
                                pasteSettingsProgress = completed to total
                                _batchOperationProgress.value =
                                    GalleryBatchOperationProgress(
                                        operation =
                                            GalleryBatchOperation.PASTE_SETTINGS,
                                        completed = completed,
                                        total = total
                                    )
                                refreshedPhotoId?.let { photoId ->
                                    photoRefreshKeys[photoId] = System.currentTimeMillis()
                                }
                            }
                        }
                    }
                }

                exitSelectionMode()
                loadPhotos(reset = true)
                onComplete(successCount, total)
            } finally {
                _isPastingSettings.value = false
                pasteSettingsProgress = 0 to 0
                _batchOperationProgress.value = null
            }
        }
    }

    /**
     * 批量导出选中的照片
     */
    fun exportSelectedPhotos(onComplete: (Int) -> Unit = {}) {
        if (_isExporting.value || _isPastingSettings.value) return
        val selectedSnapshot = selectedPhotos.toList()
        if (selectedSnapshot.isEmpty()) return
        val toExport = selectedSnapshot.filter { it.isImage }
        if (toExport.isEmpty()) {
            onComplete(0)
            return
        }
        val selectedTabSnapshot = selectedTab

        viewModelScope.launch {
            _isExporting.value = true
            val total = toExport.size
            exportProgress = 0 to total
            _batchOperationProgress.value = GalleryBatchOperationProgress(
                operation = GalleryBatchOperation.EXPORT,
                completed = 0,
                total = total
            )
            var successCount = 0
            
            try {
                val context = getApplication<Application>()
                val quality = userPreferencesRepository.latest().photoQuality
                
                withContext(Dispatchers.IO) {
                    toExport.forEachIndexed { index, photo ->
                        try {
                            val photoId = if (selectedTabSnapshot == GalleryTab.SYSTEM) {
                                photo.relatedPhoto?.id
                            } else {
                                photo.id
                            }
                            if (photoId != null) {
                                GalleryManager.awaitDeferredRawDng(photoId)
                                val metadata = GalleryManager.loadMetadata(context, photoId)
                                    ?: photo.relatedPhoto?.metadata
                                    ?: photo.metadata
                                    ?: MediaMetadata()
                                val exported = GalleryManager.exportPhoto(
                                    context = context,
                                    id = photoId,
                                    photoProcessor = contentRepository.photoProcessor,
                                    metadata = metadata,
                                    sharpeningValue = null,
                                    noiseReductionValue = 0f,
                                    chromaNoiseReductionValue = 0f,
                                    photoQuality = quality,
                                )
                                if (exported) {
                                    successCount += 1
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            PLog.e(
                                TAG,
                                "Failed to export selected photo ${photo.id}",
                                e
                            )
                        } finally {
                            withContext(Dispatchers.Main) {
                                val completed = index + 1
                                exportProgress = completed to total
                                _batchOperationProgress.value =
                                    GalleryBatchOperationProgress(
                                        operation = GalleryBatchOperation.EXPORT,
                                        completed = completed,
                                        total = total
                                    )
                            }
                        }
                    }
                }
                
                exitSelectionMode()
                loadPhotos()
                onComplete(successCount)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to batch export photos", e)
                onComplete(0)
            } finally {
                _isExporting.value = false
                exportProgress = 0 to 0
                _batchOperationProgress.value = null
            }
        }
    }

    private data class ShareRequest(val uri: Uri, val mimeType: String)

    private suspend fun prepareShareRequest(photo: MediaData): ShareRequest? = withContext(Dispatchers.IO) {
        try {
            val context = getApplication<Application>()
            if (photo.isVideo) {
                val shareUri = photo.sourceUri ?: photo.metadata?.sourceUri?.toUri() ?: photo.uri
                return@withContext ShareRequest(
                    uri = shareUri,
                    mimeType = photo.mimeType ?: photo.metadata?.mimeType ?: "video/*"
                )
            }
            GalleryManager.awaitDeferredRawDng(photo.id)
            val metadata =
                photo.metadata ?: GalleryManager.loadMetadata(context, photo.id) ?: MediaMetadata()

            // 处理照片：跟随用户设置
            val processedBitmap = contentRepository.photoProcessor.process(
                context, photo.id, metadata,
                0f, 0f, 0f
            ) ?: return@withContext null

            // 保存到缓存目录
            val sharedDir = File(context.cacheDir, "shared")
            if (!sharedDir.exists()) sharedDir.mkdirs()

            val sharedFile = File(sharedDir, "share_${photo.id}.jpg")
            FileOutputStream(sharedFile).use { out ->
                // 使用用户设置的照片质量
                processedBitmap.compress(
                    Bitmap.CompressFormat.JPEG,
                    userPreferencesRepository.latest().photoQuality,
                    out
                )
            }

            processedBitmap.recycle()

            ShareRequest(
                uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    sharedFile
                ),
                mimeType = "image/jpeg"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to prepare shared photo", e)
            null
        }
    }

    /**
     * 批量导入照片
     */
    fun importPhotos(uris: List<Uri>, videoUris: List<Uri?>? = null, onImportFinished: (List<String>) -> Unit = {}) {
        if (uris.isEmpty()) return

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val context = getApplication<Application>()
                val importedIds = mutableListOf<String>()

                withContext(Dispatchers.IO) {
                    uris.forEachIndexed { index, uri ->
                        val videoUri = videoUris?.getOrNull(index)
                        val photoId = GalleryManager.importPhoto(context, uri, null, null, videoUri = videoUri)
                        if (photoId != null) {
                            importedIds.add(photoId)
                        }
                    }
                }

                if (importedIds.isNotEmpty()) {
                    if (importedIds.size == 1 && selectedTab != GalleryTab.PHOTON) {
                        selectTab(GalleryTab.PHOTON)
                    } else {
                        loadPhotos()
                    }
                }
                onImportFinished(importedIds)
                PLog.d(TAG, "Imported ${importedIds.size} of ${uris.size} photos")
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to import photos", e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        AestheticScoreRepository.cancelAll()
        contentRepository.lutManager.clearCache()
    }

    /**
     * 发起购买
     */
    fun purchase(activity: android.app.Activity) {
        billingManager.purchase(activity)
    }

    /**
     * 获取自定义导入管理器
     */
    fun getCustomImportManager() = contentRepository.getCustomImportManager()

    fun canToggleManualHdrEnhance(photo: MediaData): Boolean {
        if (!_retainInternalPhotos.value || photo.isVideo) return false
        val metadata = photo.metadata ?: photo.relatedPhoto?.metadata ?: return false
        return metadata.hasEmbeddedGainmap ||
            GalleryManager.getDngFile(getApplication(), photo.id).exists() ||
            GalleryManager.getHighQualityPhotoFile(getApplication(), photo.id).exists() ||
            GalleryManager.getPhotoFile(getApplication(), photo.id).exists()
    }

    fun isManualHdrEnhanceEnabled(photo: MediaData): Boolean {
        if (photo.isVideo) return false
        val metadata = photo.metadata ?: photo.relatedPhoto?.metadata ?: return false
        return metadata.manualHdrEffectEnabled
    }

    fun getManualHdrStrength(photo: MediaData): Float {
        val metadata = photo.metadata ?: photo.relatedPhoto?.metadata
        return HdrGainmapStrength.coerce(metadata?.hdrEffectStrength)
    }

    fun toggleManualHdrEnhance(photo: MediaData, onComplete: (Boolean) -> Unit = {}) {
        if (!canToggleManualHdrEnhance(photo)) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val updatedMetadata = updatePhotoMetadata(photo.id) {
                    it.copy(manualHdrEffectEnabled = !it.manualHdrEffectEnabled)
                }
                if (updatedMetadata != null) {
                    invalidatePreviewCache(photo.id)
                    GalleryManager.deleteBakedPreviewFile(context, photo.id)
                    if (updatedMetadata.manualHdrEffectEnabled) {
                        GalleryManager.queueDetailHdrCacheBuild(
                            context = context,
                            photoId = photo.id,
                            metadata = updatedMetadata,
                            sharpening = updatedMetadata.sharpening ?: 0f,
                            noiseReduction = updatedMetadata.noiseReduction ?: 0f,
                            chromaNoiseReduction = updatedMetadata.chromaNoiseReduction ?: 0f
                        )
                    } else {
                        GalleryManager.deleteDetailHdrFile(context, photo.id)
                    }
                    photoRefreshKeys[photo.id] = System.currentTimeMillis()
                }
                onComplete(updatedMetadata != null)
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to toggle manual HDR enhance", e)
                onComplete(false)
            }
        }
    }

    fun setManualHdrStrength(
        photo: MediaData,
        strength: Float,
        onComplete: (Boolean) -> Unit = {}
    ) {
        if (!canToggleManualHdrEnhance(photo)) {
            onComplete(false)
            return
        }
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val updatedMetadata = updatePhotoMetadata(photo.id) {
                    it.copy(
                        manualHdrEffectEnabled = true,
                        hdrEffectStrength = HdrGainmapStrength.coerce(strength)
                    )
                }
                if (updatedMetadata != null) {
                    invalidatePreviewCache(photo.id)
                    GalleryManager.deleteBakedPreviewFile(context, photo.id)
                    GalleryManager.deleteDetailHdrFile(context, photo.id)
                    GalleryManager.queueDetailHdrCacheBuild(
                        context = context,
                        photoId = photo.id,
                        metadata = updatedMetadata,
                        sharpening = updatedMetadata.sharpening ?: 0f,
                        noiseReduction = updatedMetadata.noiseReduction ?: 0f,
                        chromaNoiseReduction = updatedMetadata.chromaNoiseReduction ?: 0f
                    )
                    photoRefreshKeys[photo.id] = System.currentTimeMillis()
                }
                onComplete(updatedMetadata != null)
            } catch (e: Exception) {
                PLog.e(TAG, "Failed to update manual HDR strength", e)
                onComplete(false)
            }
        }
    }
}
