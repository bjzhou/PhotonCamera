package com.hinnka.mycamera.ui.gallery

import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.ui.prefs.rememberPreference
import com.hinnka.mycamera.ui.components.AppModalBottomSheet
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.tabularNumerals

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.hinnka.mycamera.ui.theme.WarningYellow
import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.R
import androidx.compose.ui.res.painterResource
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.MediaMetadata
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import kotlinx.coroutines.delay
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.ui.AspectRatioFrameLayout
import coil.request.ImageRequest
import coil.compose.AsyncImage
import com.hinnka.mycamera.hdr.HdrGainmapStrength
import com.hinnka.mycamera.ml.AestheticModelManager
import com.hinnka.mycamera.ml.HfModelSource
import com.hinnka.mycamera.ml.HfModelState
import com.hinnka.mycamera.ui.components.HfModelDownloadDialog
import com.hinnka.mycamera.lut.isVideoTransformerExportSupported
import com.hinnka.mycamera.lut.VideoExportOption
import com.hinnka.mycamera.lut.VideoExportResolution
import com.hinnka.mycamera.lut.VideoExportSupport
import com.hinnka.mycamera.lut.VideoLutEffect
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.components.CustomSlider
import com.hinnka.mycamera.ui.components.PaymentDialog
import com.hinnka.mycamera.ui.components.PhysicalButton
import com.hinnka.mycamera.ui.components.ProcessingPhotoPreview
import com.hinnka.mycamera.utils.DeviceUtil
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.viewmodel.GalleryTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import me.saket.telephoto.ExperimentalTelephotoApi
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.OverzoomEffect
import me.saket.telephoto.zoomable.ZoomLimit
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.rememberZoomableState
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import java.io.File
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt
import com.hinnka.mycamera.ui.icons.AppIcons
import kotlin.math.max

private val GalleryToolbarSurface = Color(0xFF0E0E0E)
private val GalleryToolbarButton = Color(0xFF242424)
private val GalleryToolbarContent = Color(0xFFF2F2F2)
private val GallerySheetSurface = Color(0xFF171717)
private const val GALLERY_MAX_NATIVE_ZOOM = 10f

private class VideoPreviewHandle {
    private var activeLease: Lease? = null

    fun attach(player: ExoPlayer): Lease {
        release()
        return Lease(player).also { activeLease = it }
    }

    fun release(lease: Lease) {
        if (activeLease === lease) {
            activeLease = null
        }
        lease.release()
    }

    fun release() {
        activeLease?.release()
        activeLease = null
    }

    class Lease(private val player: ExoPlayer) {
        private var isReleased = false

        fun release() {
            if (isReleased) return
            isReleased = true
            player.release()
        }
    }
}

@Composable
private fun videoExportResolutionLabel(resolution: VideoExportResolution): String {
    return stringResource(
        when (resolution) {
            VideoExportResolution.ORIGINAL -> R.string.export_video_resolution_original
            VideoExportResolution.UHD_8K -> R.string.export_video_resolution_8k
            VideoExportResolution.UHD_4K -> R.string.export_video_resolution_4k
            VideoExportResolution.FHD_1080P -> R.string.export_video_resolution_1080p
            VideoExportResolution.HD_720P -> R.string.export_video_resolution_720p
        }
    )
}

/**
 * 照片详情界面
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryDetailScreen(
    viewModel: GalleryViewModel,
    initialIndex: Int = 0,
    selectedTab: GalleryTab? = null,
    photoId: String? = null,
    isExpanded: Boolean = false,
    onBack: () -> Unit = {},
    onGoToGallery: (() -> Unit)? = null,
    onEdit: () -> Unit,
    onViewBurst: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val photos by viewModel.currentPhotos.collectAsState()
    val processingPhotos by viewModel.processingPhotos.collectAsState()
    var previousProcessingIds by remember { mutableStateOf(processingPhotos.keys.toSet()) }
    LaunchedEffect(processingPhotos.keys) {
        (previousProcessingIds - processingPhotos.keys).forEach(viewModel::invalidatePreviewCache)
        previousProcessingIds = processingPhotos.keys.toSet()
    }
    val context = LocalContext.current
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme

    var showDeleteDialog by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var isZoomed by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    var isExportingDng by remember { mutableStateOf(false) }
    var isCopyingSettings by remember { mutableStateOf(false) }
    var isPastingSettings by remember { mutableStateOf(false) }
    val isVideoExporting = viewModel.isVideoExporting
    val videoExportProgress = viewModel.videoExportProgress
    var showVideoExportConfirmDialog by remember { mutableStateOf(false) }
    var videoExportOptions by remember { mutableStateOf<List<VideoExportOption>>(emptyList()) }
    var selectedVideoExportOption by remember { mutableStateOf<VideoExportOption?>(null) }
    var isLoadingVideoExportOptions by remember { mutableStateOf(false) }
    val isSharing by viewModel.isSharing.collectAsState()
    val hasCopiedEditSettings by viewModel.hasCopiedEditSettings.collectAsState()
    var showAestheticSheet by remember { mutableStateOf(false) }
    // The aesthetic score was requested while its model is missing; the sheet opens once it is installed.
    var pendingAestheticSheet by remember { mutableStateOf(false) }
    val aestheticModelState by remember(context.applicationContext) {
        AestheticModelManager.observe(context)
    }.collectAsState()
    LaunchedEffect(aestheticModelState, pendingAestheticSheet) {
        if (aestheticModelState is HfModelState.Ready && pendingAestheticSheet) {
            pendingAestheticSheet = false
            showAestheticSheet = true
        }
    }
    var showMoreSheet by remember { mutableStateOf(false) }
    var showHdrStrengthPanel by remember { mutableStateOf(false) }
    val videoPreviewHandle = remember { VideoPreviewHandle() }

    val currentColorSpace = remember { mutableStateOf<ColorSpace?>(null) }

    // Activity Result Launcher for delete confirmation
    val deletePhotoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK || viewModel.selectedTab == GalleryTab.PHOTON) {
            // User confirmed deletion or we are in PHOTON tab (delete internal photo anyway)
            viewModel.deletePhotoAfterConfirmation { success ->
                if (success && viewModel.currentPhotos.value.isEmpty()) {
                    onBack()
                }
            }
        } else {
            // User cancelled deletion in SYSTEM tab
            viewModel.clearDeleteRequest()
        }
    }

    val systemDeletePhotoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.deleteSystemPhotoAfterConfirmation { success ->
                if (success && viewModel.currentPhotos.value.isEmpty()) {
                    onBack()
                }
            }
        } else {
            viewModel.clearDeleteRequest()
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab != null) {
            viewModel.selectTab(selectedTab)
        }
    }

    // Monitor deletePendingIntent and launch system delete dialog
    LaunchedEffect(viewModel.deletePendingIntent) {
        viewModel.deletePendingIntent?.let { pendingIntent ->
            try {
                deletePhotoLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } catch (e: Exception) {
                // Failed to launch, clear the request
                viewModel.clearDeleteRequest()
            }
        }
    }

    LaunchedEffect(viewModel.systemDeletePendingIntent) {
        viewModel.systemDeletePendingIntent?.let { pendingIntent ->
            try {
                systemDeletePhotoLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } catch (e: Exception) {
                viewModel.clearDeleteRequest()
            }
        }
    }

    val pagerState = rememberPagerState(
        initialPage = remember(initialIndex, photoId) {
            // 初始页只在首次组合时计算，后续通过 LaunchedEffect 跳转
            if (photoId != null) {
                val index = photos.indexOfFirst { it.id == photoId }
                if (index != -1) index else initialIndex
            } else {
                initialIndex
            }
        },
        pageCount = { photos.size }
    )

    // 记录是否已经执行过初始的 photoId 跳转
    var initialJumpDone by rememberSaveable(photoId) { mutableStateOf(false) }
    // 记录上次的照片数量，用于判断是否有新照片增加
    var lastPhotosCount by rememberSaveable { mutableIntStateOf(photos.size) }

    // 同步当前索引
    LaunchedEffect(pagerState.currentPage, photos.getOrNull(pagerState.currentPage)?.id,
        photos.getOrNull(pagerState.currentPage)?.id in processingPhotos) {
        viewModel.setCurrentPhoto(pagerState.currentPage)
        currentColorSpace.value = null
    }

    // 在快到底部时加载更多系统照片
    LaunchedEffect(pagerState.currentPage, photos.size) {
        if (pagerState.currentPage >= photos.size - 5) {
            viewModel.loadCurrentTabMore()
        }
    }

    LaunchedEffect(viewModel.selectedTab, photos, viewModel.currentPhotoIndex) {
        val targetIndex = viewModel.currentPhotoIndex
        if (targetIndex in photos.indices && pagerState.currentPage != targetIndex) {
            pagerState.scrollToPage(targetIndex)
        }
    }

    LaunchedEffect(photos.size, isExpanded) {
        // 仅在分屏模式且照片数量增加（通常是新拍摄）时才自动跳到第一张
        if (isExpanded == true && photos.size > lastPhotosCount) {
            pagerState.scrollToPage(0)
        }
        lastPhotosCount = photos.size
    }

    // 当 photoId 提供时，确保在照片列表加载后自动跳转到该照片（仅执行一次）
    LaunchedEffect(photos, photoId) {
        if (photoId != null && initialJumpDone == false) {
            val index = photos.indexOfFirst { it.id == photoId }
            if (index != -1) {
                // 即使 index == currentPage 也执行跳转，以应对 HorizontalPager 内部键位同步导致的索引偏移
                pagerState.scrollToPage(index)
                initialJumpDone = true
            }
        }
    }

    val currentPhoto = photos.getOrNull(pagerState.currentPage)
    val currentProcessingPhoto = currentPhoto?.id?.let(processingPhotos::get)
    val isCurrentPhotoProcessing = currentProcessingPhoto != null
    val canViewCurrentPhoto = currentPhoto != null && currentProcessingPhoto?.isDisplayReady != false

    LaunchedEffect(currentPhoto?.id, isCurrentPhotoProcessing, canViewCurrentPhoto) {
        if (isCurrentPhotoProcessing) {
            isZoomed = false
            showDeleteDialog = false
            showExportDialog = false
            showVideoExportConfirmDialog = false
            showMoreSheet = false
            showAestheticSheet = false
            showHdrStrengthPanel = false
        }
        if (!canViewCurrentPhoto) showInfoDialog = false
    }

    LaunchedEffect(showVideoExportConfirmDialog, currentPhoto?.id) {
        if (!showVideoExportConfirmDialog || isCurrentPhotoProcessing || currentPhoto?.isVideo != true) return@LaunchedEffect
        selectedVideoExportOption = null
        videoExportOptions = emptyList()
        isLoadingVideoExportOptions = true
        try {
            videoExportOptions = viewModel.getVideoExportOptions(currentPhoto)
            selectedVideoExportOption = videoExportOptions.firstOrNull {
                it.resolution == VideoExportResolution.ORIGINAL && it.isSelectable
            }
        } finally {
            isLoadingVideoExportOptions = false
        }
    }
    val preparingEditPhotoId = viewModel.preparingEditPhotoId
    var hdrStrengthSliderValue by remember(currentPhoto?.id) {
        mutableFloatStateOf(currentPhoto?.let { viewModel.getManualHdrStrength(it) } ?: HdrGainmapStrength.DEFAULT)
    }
    LaunchedEffect(currentPhoto?.id, currentPhoto?.metadata?.hdrEffectStrength) {
        hdrStrengthSliderValue = currentPhoto?.let { viewModel.getManualHdrStrength(it) } ?: HdrGainmapStrength.DEFAULT
    }
    LaunchedEffect(currentPhoto?.id) {
        showHdrStrengthPanel = false
    }
    val isCurrentRawPhoto = !isCurrentPhotoProcessing && currentPhoto?.let {
        it.isImage && (viewModel.selectedTab == GalleryTab.PHOTON || it.relatedPhoto != null) && viewModel.isRaw(it.id)
    } == true

    fun leaveDetail(onNavigate: () -> Unit) {
        viewModel.requestGalleryScrollToPhoto(photos.getOrNull(pagerState.currentPage)?.id)
        onNavigate()
    }

    BackHandler(enabled = !isExpanded) {
        leaveDetail(onBack)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                modifier = Modifier,
                title = {
                    if (onGoToGallery != null) {
                        Surface(
                            onClick = { leaveDetail(onGoToGallery) },
                            shape = CircleShape,
                            color = if (isM3) colorScheme.surfaceContainerHigh else Color.White.copy(alpha = 0.15f),
                            contentColor = if (isM3) colorScheme.onSurface else Color.White
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = AppIcons.GridView,
                                    contentDescription = stringResource(R.string.gallery),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${pagerState.currentPage + 1} / ${photos.size}",
                                    style = if (isM3) {
                                        MaterialTheme.typography.labelLarge.tabularNumerals()
                                    } else {
                                        LocalTextStyle.current.copy(
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "${pagerState.currentPage + 1} / ${photos.size}",
                            maxLines = 1,
                            color = if (isM3) colorScheme.onSurface else Color.White,
                            style = if (isM3) {
                                MaterialTheme.typography.titleMedium.tabularNumerals()
                            } else {
                                LocalTextStyle.current.copy(fontSize = 18.sp)
                            }
                        )
                    }
                },
                navigationIcon = {
                    if (!isExpanded) {
                        IconButton(onClick = { leaveDetail(onBack) }, modifier = Modifier.autoRotate()) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.back),
                                tint = if (isM3) colorScheme.onSurface else Color.White
                            )
                        }
                    }
                },
                actions = {
                    // LIVE 标记
                    if (!isCurrentPhotoProcessing && currentPhoto?.isMotionPhoto == true) {
                        Box(
                            modifier = Modifier.padding(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    painterResource(R.drawable.ic_live_photo),
                                    contentDescription = stringResource(R.string.settings_use_live_photo),
                                    tint = if (isM3) colorScheme.onSurface else Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    if (!isCurrentPhotoProcessing && currentPhoto != null && currentPhoto.isImage && viewModel.isRaw(currentPhoto.id)) {
                        val isRefreshing = viewModel.refreshingPhotos.contains(currentPhoto.id)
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
                                viewModel.refreshRawPreview(currentPhoto) { success ->
                                    if (success) {
                                        Toast.makeText(context, R.string.refresh_success, Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, R.string.refresh_failed, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            enabled = !isRefreshing,
                            modifier = Modifier.autoRotate()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.refresh),
                                tint = if (isM3) {
                                    colorScheme.onSurface.copy(alpha = if (isRefreshing) 0.38f else 1f)
                                } else {
                                    if (isRefreshing) Color.White.copy(alpha = 0.5f) else Color.White
                                },
                                modifier = Modifier.graphicsLayer {
                                    if (isRefreshing) {
                                        rotationZ = rotation
                                    }
                                }
                            )
                        }
                    }
                    if (!isCurrentPhotoProcessing && currentPhoto != null && currentPhoto.isImage && currentPhoto.isBurstPhoto) {
                        IconButton(onClick = { onViewBurst?.invoke(currentPhoto.id) }, modifier = Modifier.autoRotate()) {
                            Icon(
                                imageVector = AppIcons.BurstMode,
                                contentDescription = "查看连拍照片", // 连拍照片
                                tint = if (isM3) colorScheme.onSurface else Color.White
                            )
                        }
                    }
                    if (
                        !isCurrentPhotoProcessing &&
                        currentPhoto != null &&
                        currentPhoto.isImage &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                        !DeviceUtil.isHarmonyOS &&
                        viewModel.canToggleManualHdrEnhance(currentPhoto)
                    ) {
                        val hdrEnabled = viewModel.isManualHdrEnhanceEnabled(currentPhoto)
                        if (isM3) {
                            Surface(
                                onClick = { showHdrStrengthPanel = !showHdrStrengthPanel },
                                shape = CircleShape,
                                color = if (hdrEnabled) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
                                contentColor = if (hdrEnabled) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.hdr_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        } else {
                            TextButton(
                                onClick = {
                                    showHdrStrengthPanel = !showHdrStrengthPanel
                                },
                            ) {
                                Text(
                                    text = stringResource(R.string.hdr_label),
                                    color = if (hdrEnabled) AccentColor else Color.White.copy(alpha = 0.72f),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    IconButton(onClick = { showInfoDialog = true }, enabled = canViewCurrentPhoto, modifier = Modifier.autoRotate()) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = stringResource(if (currentPhoto?.isVideo == true) R.string.video_info else R.string.photo_info),
                            tint = if (isM3) {
                                colorScheme.onSurface.copy(alpha = if (canViewCurrentPhoto) 1f else 0.38f)
                            } else {
                                Color.White
                            }
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isM3) colorScheme.surface.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.8f),
                    navigationIconContentColor = if (isM3) colorScheme.onSurface else Color.White,
                    titleContentColor = if (isM3) colorScheme.onSurface else Color.White,
                    actionIconContentColor = if (isM3) colorScheme.onSurface else Color.White
                )
            )
        },
        bottomBar = {
            GalleryBottomActionBar(
                leadingAction = {
                    GalleryCircleActionButton(
                        icon = Icons.Default.Share,
                        contentDescription = stringResource(R.string.share),
                        isLoading = isSharing,
                        enabled = currentPhoto != null && !isSharing && !isCurrentPhotoProcessing,
                        onClick = {
                            currentPhoto?.let(viewModel::sharePhoto)
                        }
                    )
                },
                groupedActions = {
                    if (currentPhoto?.isImage == true) {
                        GalleryGroupedActionButton(
                            icon = AppIcons.AutoAwesome,
                            contentDescription = stringResource(R.string.gallery_aesthetic_score),
                            enabled = !isCurrentPhotoProcessing,
                            onClick = {
                                if (AestheticModelManager.isInstalled(context)) {
                                    showAestheticSheet = true
                                } else {
                                    pendingAestheticSheet = true
                                }
                            }
                        )
                    }

                    if (currentPhoto?.isImage == true || currentPhoto?.isVideo == true) {
                        GalleryGroupedActionButton(
                            icon = Icons.Default.Edit,
                            contentDescription = stringResource(R.string.edit),
                            enabled = !isCurrentPhotoProcessing,
                            isLoading = preparingEditPhotoId == currentPhoto.id,
                            onClick = {
                                viewModel.prepareCurrentPhotoForEdit(
                                    index = pagerState.currentPage,
                                    onReady = onEdit,
                                    onFailure = {
                                        Toast.makeText(
                                            context,
                                            R.string.gallery_prepare_edit_failed,
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            }
                        )
                    }

                    GalleryGroupedActionButton(
                        icon = Icons.Default.Delete,
                        contentDescription = stringResource(R.string.delete),
                        enabled = currentPhoto != null && !isCurrentPhotoProcessing,
                        isDestructive = true,
                        onClick = { showDeleteDialog = true }
                    )
                },
                trailingAction = {
                    GalleryCircleActionButton(
                        icon = AppIcons.MoreHoriz,
                        contentDescription = stringResource(R.string.more_options),
                        enabled = currentPhoto != null && !isCurrentPhotoProcessing,
                        onClick = { showMoreSheet = true }
                    )
                }
            )
        },
        containerColor = if (isM3) colorScheme.surface else Color.Black,
        modifier = modifier
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (photos.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.no_photos),
                        color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f),
                        style = if (isM3) MaterialTheme.typography.bodyLarge else LocalTextStyle.current.copy(fontSize = 16.sp)
                    )
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    key = { page -> if (page < photos.size) photos[page].id else page },
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = !isZoomed,
                    beyondViewportPageCount = 1
                ) { page ->
                    val photo = photos.getOrNull(page)
                    if (photo != null) {
                        val processingPhoto = processingPhotos[photo.id]
                        val waitingForImage = processingPhoto != null && !processingPhoto.isDisplayReady
                        key(photo.id, waitingForImage) {
                            if (processingPhoto != null && waitingForImage) {
                                ProcessingPhotoPreview(processingPhoto, Modifier.fillMaxSize())
                            } else {

                                var showOrigin by remember { mutableStateOf(false) }
                                var isPlaying by remember { mutableStateOf(false) }

                                Box(
                                    modifier = Modifier.fillMaxSize().pointerInput(photo.id, photo.isImage, photo.isMotionPhoto) {
                                        if (!photo.isImage) return@pointerInput
                                        awaitPointerEventScope {
                                            while (true) {
                                                val downEvent = awaitPointerEvent(PointerEventPass.Initial)
                                                if (downEvent.type == PointerEventType.Press && downEvent.changes.size == 1) {
                                                    val touchSlop = viewConfiguration.touchSlop
                                                    val initialPosition = downEvent.changes[0].position
                                                    val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                                                    var upEvent: PointerEvent? = null
                                                    var isMultiTouch = false
                                                    var isMoved = false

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

                                                    if (!isMultiTouch && !isMoved && upEvent == null) {
                                                        if (photo.isMotionPhoto) {
                                                            isPlaying = true
                                                        } else {
                                                            showOrigin = true
                                                        }
                                                        while (true) {
                                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                                            if (event.type == PointerEventType.Release || event.changes.size > 1) {
                                                                break
                                                            }
                                                        }
                                                        showOrigin = false
                                                        isPlaying = false
                                                    }
                                                }
                                            }
                                        }
                                    }
                                ) {
                                    if (photo.isVideo) {
                                        VideoDetailPlayer(
                                            photo = photo,
                                            isActive = page == pagerState.currentPage &&
                                                !viewModel.isEditing &&
                                                !showVideoExportConfirmDialog &&
                                                !isVideoExporting,
                                            viewModel = viewModel,
                                            previewHandle = videoPreviewHandle,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        val forceSystemOrigin = viewModel.selectedTab == GalleryTab.SYSTEM &&
                                            photo.relatedPhoto == null
                                        GalleryDetailImage(
                                            photo = photo,
                                            colorSpace = currentColorSpace,
                                            showOrigin = showOrigin || forceSystemOrigin,
                                            isActive = page == pagerState.currentPage,
                                            isScrollInProgress = pagerState.isScrollInProgress,
                                            viewModel = viewModel,
                                            showRawBadge = photo.isImage &&
                                                (processingPhoto?.isRawSource == true || viewModel.isRawMedia(photo)),
                                            onZoomChange = { zoomed ->
                                                if (page == pagerState.currentPage) {
                                                    isZoomed = zoomed
                                                }
                                            },
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        MotionPhotoPlayer(
                                            photo = photo,
                                            isPlaying = isPlaying,
                                            viewModel = viewModel,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (
                !isCurrentPhotoProcessing &&
                showHdrStrengthPanel &&
                currentPhoto != null &&
                currentPhoto.isImage &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                !DeviceUtil.isHarmonyOS &&
                viewModel.canToggleManualHdrEnhance(currentPhoto)
            ) {
                HdrStrengthPanel(
                    enabled = viewModel.isManualHdrEnhanceEnabled(currentPhoto),
                    strength = hdrStrengthSliderValue,
                    onEnabledChange = {
                        viewModel.toggleManualHdrEnhance(currentPhoto) { success ->
                            if (!success) {
                                Toast.makeText(context, R.string.hdr_toggle_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onStrengthChange = { hdrStrengthSliderValue = it },
                    onStrengthChangeFinished = {
                        viewModel.setManualHdrStrength(currentPhoto, hdrStrengthSliderValue) { success ->
                            if (!success) {
                                Toast.makeText(context, R.string.hdr_strength_update_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 12.dp, end = 12.dp)
                )
            }
        }
    }

    var deleteExportedPref by rememberPreference(UserPreferences::deleteExported)

    // 删除确认对话框
    if (showDeleteDialog && !isCurrentPhotoProcessing) {
        val exportedPhotosCount = remember(currentPhoto, currentPhoto?.metadata, currentPhoto?.metadata?.exportedUris) {
            val baseCount = currentPhoto?.metadata?.exportedUris?.size ?: 0
            val sourceUri = currentPhoto?.metadata?.sourceUri
            val isVideoAndCaptured = currentPhoto?.isVideo == true &&
                    currentPhoto.metadata?.isImported != true &&
                    !sourceUri.isNullOrBlank()
            baseCount + (if (isVideoAndCaptured) 1 else 0)
        }
        var deleteExportedState by remember(showDeleteDialog) { mutableStateOf(deleteExportedPref) }

        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.delete)) },
            text = {
                Column {
                    Text(stringResource(R.string.delete_confirm))
                    if (viewModel.selectedTab == GalleryTab.PHOTON) {
                        if (exportedPhotosCount > 0) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { deleteExportedState = !deleteExportedState }
                                    .padding(vertical = 4.dp)
                            ) {
                                Checkbox(
                                    checked = deleteExportedState,
                                    onCheckedChange = { deleteExportedState = it },
                                    colors = if (isM3) {
                                        CheckboxDefaults.colors()
                                    } else {
                                        CheckboxDefaults.colors(
                                            checkedColor = AccentColor,
                                            checkmarkColor = OnAccentColor,
                                            uncheckedColor = Color.White.copy(alpha = 0.6f)
                                        )
                                    }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (currentPhoto?.isVideo == true) {
                                        stringResource(R.string.delete_exported_videos_count, exportedPhotosCount)
                                    } else {
                                        stringResource(R.string.delete_exported_photos_count, exportedPhotosCount)
                                    },
                                    color = if (isM3) colorScheme.onSurface else Color.White,
                                    style = if (isM3) MaterialTheme.typography.bodyMedium else LocalTextStyle.current.copy(fontSize = 14.sp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        currentPhoto?.let { photo ->
                            val finalDeleteExported = if (viewModel.selectedTab == GalleryTab.PHOTON && exportedPhotosCount > 0) deleteExportedState else true
                            if (viewModel.selectedTab == GalleryTab.PHOTON && exportedPhotosCount > 0) {
                                deleteExportedPref = deleteExportedState
                            }
                            viewModel.requestDeletePhoto(photo, finalDeleteExported)
                        }
                        showDeleteDialog = false
                    }
                ) {
                    Text(stringResource(R.string.delete), color = if (isM3) colorScheme.error else Color.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF2D2D2D),
            titleContentColor = if (isM3) colorScheme.onSurface else Color.White,
            textContentColor = if (isM3) colorScheme.onSurfaceVariant else Color.White
        )
    }

    // 导出确认对话框
    if (showExportDialog && !isCurrentPhotoProcessing) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text(stringResource(R.string.export)) },
            text = {
                Text(stringResource(R.string.export_confirm))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExportDialog = false
                        currentPhoto?.let {
                            isSaving = true
                            viewModel.exportPhoto(it) { success ->
                                isSaving = false
                                if (success) {
                                    Toast.makeText(context, R.string.export_success, Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) {
                    Text(stringResource(R.string.export), color = if (isM3) colorScheme.primary else AccentColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF2D2D2D),
            titleContentColor = if (isM3) colorScheme.onSurface else Color.White,
            textContentColor = if (isM3) colorScheme.onSurfaceVariant else Color.White
        )
    }

    // 视频导出确认对话框
    if (showVideoExportConfirmDialog && !isCurrentPhotoProcessing) {
        AlertDialog(
            onDismissRequest = {
                showVideoExportConfirmDialog = false
                selectedVideoExportOption = null
            },
            title = { Text(stringResource(R.string.export_video)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.export_video_select_resolution))
                    if (isLoadingVideoExportOptions) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    } else {
                        videoExportOptions.forEach { option ->
                            val selectable = option.isSelectable && !isVideoExporting
                            val statusText = when (option.support) {
                                VideoExportSupport.SUPPORTED -> null
                                VideoExportSupport.MAY_FAIL -> R.string.export_video_resolution_may_fail
                                VideoExportSupport.UNSUPPORTED -> R.string.export_video_resolution_unsupported
                                VideoExportSupport.SOURCE_TOO_SMALL -> R.string.export_video_resolution_source_too_small
                            }
                            val statusColor = when (option.support) {
                                VideoExportSupport.SUPPORTED -> MaterialTheme.colorScheme.primary
                                VideoExportSupport.MAY_FAIL -> WarningYellow
                                VideoExportSupport.UNSUPPORTED,
                                VideoExportSupport.SOURCE_TOO_SMALL -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = selectable) {
                                        selectedVideoExportOption = option
                                    }
                                    .padding(horizontal = 4.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selectedVideoExportOption == option,
                                    onClick = { selectedVideoExportOption = option },
                                    enabled = selectable,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = videoExportResolutionLabel(option.resolution),
                                        color = if (selectable) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                        },
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = if (statusText == null) {
                                            stringResource(
                                                R.string.export_video_resolution_dimensions,
                                                option.outputWidth,
                                                option.outputHeight,
                                            )
                                        } else {
                                            stringResource(
                                                R.string.export_video_resolution_details,
                                                option.outputWidth,
                                                option.outputHeight,
                                                stringResource(statusText),
                                            )
                                        },
                                        color = statusColor,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.export_video_confirm),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = selectedVideoExportOption != null && !isLoadingVideoExportOptions,
                    onClick = {
                        val exportOption = selectedVideoExportOption ?: return@TextButton
                        showVideoExportConfirmDialog = false
                        selectedVideoExportOption = null
                        currentPhoto?.let { photo ->
                            viewModel.exportVideo(photo, exportOption) { success, _ ->
                                val msgRes = if (success) R.string.export_video_success else R.string.export_video_failed
                                Toast.makeText(context, msgRes, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.export_video))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showVideoExportConfirmDialog = false
                    selectedVideoExportOption = null
                }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    // 照片信息对话框
    if (showInfoDialog && currentPhoto != null && canViewCurrentPhoto) {
        val infoPhoto = currentPhoto.relatedPhoto ?: currentPhoto
        val fallbackMetadata = infoPhoto.metadata ?: currentPhoto.metadata
        var resolvedInfoMetadata by remember(infoPhoto.id, fallbackMetadata) {
            mutableStateOf(fallbackMetadata)
        }
        var exportedFileInfo by remember(currentPhoto.id, viewModel.selectedTab) {
            mutableStateOf(
                if (viewModel.selectedTab == GalleryTab.SYSTEM) {
                    ExportedFileInfo(
                        displayName = currentPhoto.displayName.takeIf { it.isNotBlank() },
                        formattedSize = currentPhoto.size.takeIf { it > 0L }?.let(::formatExportedFileSize),
                    )
                } else {
                    ExportedFileInfo()
                }
            )
        }
        var isExportedFileInfoLoaded by remember(currentPhoto.id, viewModel.selectedTab) {
            mutableStateOf(
                viewModel.selectedTab == GalleryTab.SYSTEM &&
                    !exportedFileInfo.displayName.isNullOrBlank() &&
                    !exportedFileInfo.formattedSize.isNullOrBlank()
            )
        }
        LaunchedEffect(currentPhoto.id, infoPhoto.id, viewModel.selectedTab, viewModel.photoRefreshKeys[infoPhoto.id]) {
            val (latestMetadata, resolvedFileInfo) = withContext(Dispatchers.IO) {
                val metadata = if (viewModel.selectedTab == GalleryTab.PHOTON || currentPhoto.relatedPhoto != null) {
                    GalleryManager.loadMetadata(context, infoPhoto.id) ?: fallbackMetadata
                } else {
                    fallbackMetadata
                }
                val fileInfo = resolveExportedFileInfo(
                    context = context,
                    photo = currentPhoto,
                    metadata = metadata,
                    selectedTab = viewModel.selectedTab,
                )
                metadata to fileInfo
            }
            resolvedInfoMetadata = latestMetadata
            exportedFileInfo = resolvedFileInfo
            isExportedFileInfoLoaded = true
        }
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            title = { Text(stringResource(if (currentPhoto.isVideo) R.string.video_info else R.string.photo_info)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (exportedFileInfo.displayName != null || isExportedFileInfoLoaded) {
                        InfoRow(
                            stringResource(R.string.photo_info_file_name),
                            exportedFileInfo.displayName ?: "N/A",
                        )
                    }
                    InfoRow(stringResource(R.string.photo_info_date), currentPhoto.getFormattedDate())
                    InfoRow(stringResource(R.string.photo_info_resolution), currentPhoto.getResolution())
                    if (exportedFileInfo.formattedSize != null || isExportedFileInfoLoaded) {
                        InfoRow(
                            stringResource(R.string.photo_info_size),
                            exportedFileInfo.formattedSize ?: "N/A",
                        )
                    }
                    resolvedInfoMetadata?.let {
                        if (currentPhoto.isVideo) {
                            InfoRow(stringResource(R.string.video_info_duration), currentPhoto.getFormattedDuration())
                            InfoRow(stringResource(R.string.video_info_mime), it.mimeType ?: (currentPhoto.mimeType ?: "N/A"))
                            InfoRow(stringResource(R.string.video_info_frame_rate), it.frameRate?.toString() ?: "N/A")
                            InfoRow(stringResource(R.string.video_info_bitrate), it.bitrate?.let { bitrate -> "${bitrate / 1000} kbps" } ?: "N/A")
                            InfoRow(stringResource(R.string.video_info_has_audio), it.hasAudio?.let { hasAudio -> if (hasAudio) stringResource(R.string.yes) else stringResource(R.string.no) } ?: "N/A")
                            InfoRow(stringResource(R.string.video_info_rotation), it.rotationDegrees?.toString() ?: "N/A")
                        } else {
                            InfoRow(stringResource(R.string.photo_info_focal_length), it.focalLength35mm ?: "N/A")
                            InfoRow(stringResource(R.string.photo_info_aperture), it.aperture ?: "N/A")
                            InfoRow(stringResource(R.string.photo_info_iso), it.iso?.toString() ?: "N/A")
                            InfoRow(stringResource(R.string.photo_info_shutter_speed), it.shutterSpeed ?: "N/A")
                            if (BuildConfig.DEBUG) {
                                RawMgcTuningSnr.readDenoiseSnr(it.customProperties)?.let { snr ->
                                    InfoRow("SNR", String.format(Locale.US, "%.2f", snr))
                                }
                            }
                        }
                    }
                    currentColorSpace.value?.let {
                        InfoRow(stringResource(R.string.color_space), it.name)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInfoDialog = false }) {
                    Text(stringResource(R.string.close))
                }
            },
            containerColor = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF2D2D2D),
            titleContentColor = if (isM3) colorScheme.onSurface else Color.White,
            textContentColor = if (isM3) colorScheme.onSurfaceVariant else Color.White
        )
    }

    // 美学评分 BottomSheet
    if (showAestheticSheet && currentPhoto != null && currentPhoto.isImage && !isCurrentPhotoProcessing) {
        AestheticScoreSheet(
            photo = currentPhoto,
            viewModel = viewModel,
            onDismissRequest = { showAestheticSheet = false }
        )
    }
    if (pendingAestheticSheet) {
        var aestheticModelSource by remember { mutableStateOf(HfModelSource.preferred(context)) }
        HfModelDownloadDialog(
            title = stringResource(R.string.aesthetic_model_title),
            description = stringResource(R.string.aesthetic_model_description),
            state = aestheticModelState,
            source = aestheticModelSource,
            onSourceChange = { aestheticModelSource = it },
            onDownload = { AestheticModelManager.download(context, aestheticModelSource) },
            onDismiss = { pendingAestheticSheet = false }
        )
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

    // 更多 BottomSheet
    if (showMoreSheet && currentPhoto != null && !isCurrentPhotoProcessing) {
        val moreSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val moreActions = buildList {
            if (currentPhoto.isImage && (viewModel.selectedTab == GalleryTab.PHOTON || currentPhoto.relatedPhoto != null)) {
                add(
                    GalleryMoreAction(
                        icon = AppIcons.Output,
                        text = context.getString(R.string.export),
                        isLoading = isSaving,
                        enabled = !isCopyingSettings && !isPastingSettings,
                        onClick = {
                            showExportDialog = true
                        }
                    )
                )
            }

            if (currentPhoto.isVideo) {
                add(
                    GalleryMoreAction(
                        icon = AppIcons.Output,
                        text = if (isVideoExporting && videoExportProgress > 0) {
                            "$videoExportProgress%"
                        } else {
                            context.getString(R.string.export)
                        },
                        isLoading = isVideoExporting,
                        enabled = !isCopyingSettings && !isPastingSettings,
                        onClick = {
                            if (isVideoTransformerExportSupported()) {
                                videoPreviewHandle.release()
                                showVideoExportConfirmDialog = true
                            } else {
                                Toast.makeText(
                                    context,
                                    R.string.export_video_requires_android12,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                )
            }

            add(
                GalleryMoreAction(
                    icon = AppIcons.ContentCopy,
                    text = context.getString(R.string.copy_settings),
                    isLoading = isCopyingSettings,
                    enabled = !isCopyingSettings &&
                        !isPastingSettings &&
                        !isSharing &&
                        !isSaving,
                    onClick = {
                        isCopyingSettings = true
                        viewModel.copyPhotoSettings(currentPhoto) { success ->
                            isCopyingSettings = false
                            if (success) {
                                showMoreSheet = false
                            }
                            Toast.makeText(
                                context,
                                if (success) {
                                    R.string.copy_settings_success
                                } else {
                                    R.string.copy_settings_failed
                                },
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            )

            add(
                GalleryMoreAction(
                    icon = AppIcons.ContentCopy,
                    text = context.getString(R.string.paste_settings),
                    isLoading = isPastingSettings,
                    enabled = hasCopiedEditSettings &&
                        !isCopyingSettings &&
                        !isPastingSettings &&
                        !isSharing &&
                        !isSaving,
                    onClick = {
                        isPastingSettings = true
                        viewModel.pasteCopiedSettingsToPhoto(currentPhoto) { success ->
                            isPastingSettings = false
                            if (success) {
                                showMoreSheet = false
                            }
                            Toast.makeText(
                                context,
                                if (success) {
                                    R.string.paste_settings_success
                                } else {
                                    R.string.paste_settings_failed
                                },
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
            )

            if (isCurrentRawPhoto) {
                add(
                    GalleryMoreAction(
                        iconText = context.getString(R.string.dng_format),
                        text = context.getString(R.string.dng_format),
                        isLoading = isExportingDng,
                        enabled = !isSaving &&
                            !isExportingDng &&
                            !isCopyingSettings &&
                            !isPastingSettings,
                        onClick = {
                            showMoreSheet = false
                            isExportingDng = true
                            viewModel.exportDng(currentPhoto) { success ->
                                isExportingDng = false
                                Toast.makeText(
                                    context,
                                    if (success) R.string.export_dng_success else R.string.export_dng_failed,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                )
            }
        }

        @OptIn(ExperimentalMaterial3Api::class)
        AppModalBottomSheet(
            containerColor = if (isM3) null else GallerySheetSurface,
            shape = RoundedCornerShape(topStart = if (isM3) 28.dp else 30.dp, topEnd = if (isM3) 28.dp else 30.dp),
            scrimColor = if (isM3) null else Color.Black.copy(alpha = 0.64f),
            onDismissRequest = { showMoreSheet = false },
            sheetState = moreSheetState,
            contentColor = if (isM3) colorScheme.onSurface else GalleryToolbarContent,
            dragHandle = {
                if (isM3) {
                    BottomSheetDefaults.DragHandle()
                } else {
                    BottomSheetDefaults.DragHandle(
                        width = 36.dp,
                        height = 4.dp,
                        color = GalleryToolbarContent.copy(alpha = 0.24f)
                    )
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .then(if (isM3) Modifier else Modifier.navigationBarsPadding())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 4.dp)) {
                    Text(
                        text = stringResource(R.string.more_options),
                        color = if (isM3) colorScheme.onSurface else GalleryToolbarContent,
                        style = if (isM3) {
                            MaterialTheme.typography.titleLarge
                        } else {
                            LocalTextStyle.current.copy(
                                fontSize = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.2).sp
                            )
                        }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider(
                    color = if (isM3) colorScheme.outlineVariant else GalleryToolbarContent.copy(alpha = 0.09f)
                )
                Spacer(modifier = Modifier.height(16.dp))

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    moreActions.chunked(4).forEach { rowActions ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowActions.forEach { action ->
                                GalleryMoreActionCard(
                                    action = action,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(4 - rowActions.size) {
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
private fun HdrStrengthPanel(
    enabled: Boolean,
    strength: Float,
    onEnabledChange: (Boolean) -> Unit,
    onStrengthChange: (Float) -> Unit,
    onStrengthChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = if (isM3) colorScheme.surfaceContainerHigh else Color(0x881E1E1E),
        shape = RoundedCornerShape(if (isM3) 20.dp else 16.dp),
        tonalElevation = if (isM3) 3.dp else 0.dp,
        modifier = modifier.width(if (isM3) 220.dp else 200.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.hdr_label),
                    color = if (isM3) colorScheme.onSurface else Color.White,
                    style = if (isM3) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    },
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onEnabledChange,
                    colors = if (isM3) {
                        SwitchDefaults.colors()
                    } else {
                        SwitchDefaults.colors(
                            checkedThumbColor = OnAccentColor,
                            checkedTrackColor = AccentColor,
                            uncheckedThumbColor = Color.LightGray,
                            uncheckedTrackColor = Color.DarkGray
                        )
                    }
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.hdr_strength_label),
                        color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.86f),
                        style = if (isM3) {
                            MaterialTheme.typography.labelMedium
                        } else {
                            LocalTextStyle.current.copy(fontSize = 9.sp)
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(strength * 100f).roundToInt()}%",
                        color = if (isM3) colorScheme.primary else AccentColor,
                        style = if (isM3) {
                            MaterialTheme.typography.labelMedium.tabularNumerals()
                        } else {
                            LocalTextStyle.current.copy(fontWeight = FontWeight.Bold, fontSize = 9.sp)
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
                CustomSlider(
                    value = strength,
                    onValueChange = onStrengthChange,
                    valueRange = HdrGainmapStrength.MIN..HdrGainmapStrength.MAX,
                    enabled = enabled,
                    onValueChangeFinished = onStrengthChangeFinished,
                )
            }
        }
    }
}

private data class GalleryMoreAction(
    val text: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val iconText: String? = null,
    val enabled: Boolean = true,
    val contentColor: Color = GalleryToolbarContent,
    val isLoading: Boolean = false
)

@Composable
private fun GalleryBottomActionBar(
    leadingAction: @Composable () -> Unit,
    groupedActions: @Composable RowScope.() -> Unit,
    trailingAction: @Composable () -> Unit
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    if (isM3) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                leadingAction()
                Surface(
                    modifier = Modifier
                        .height(48.dp)
                        .widthIn(min = 144.dp),
                    shape = CircleShape,
                    color = colorScheme.surfaceContainerHigh,
                    contentColor = colorScheme.onSurface
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                        content = groupedActions
                    )
                }
                trailingAction()
            }
        }
        return
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = GalleryToolbarSurface,
        shadowElevation = 10.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                leadingAction()
                Surface(
                    modifier = Modifier
                        .height(40.dp)
                        .widthIn(min = 116.dp)
                        .shadow(
                            elevation = 5.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = 0.18f),
                            spotColor = Color.Black.copy(alpha = 0.18f)
                        ),
                    shape = CircleShape,
                    color = GalleryToolbarButton,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        content = groupedActions
                    )
                }
                trailingAction()
            }
        }
    }
}

@Composable
private fun GalleryCircleActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    isLoading: Boolean = false
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val isInteractive = enabled && !isLoading
    if (isM3) {
        Surface(
            onClick = onClick,
            enabled = isInteractive,
            shape = CircleShape,
            color = colorScheme.surfaceContainerHigh,
            contentColor = colorScheme.onSurface,
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (isLoading) {
                    CircularProgressIndicator(
                        color = colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = contentDescription,
                        tint = colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
                        modifier = Modifier
                            .size(22.dp)
                            .autoRotate()
                    )
                }
            }
        }
        return
    }
    PhysicalButton(
        modifier = Modifier
            .size(40.dp)
            .shadow(
                elevation = 5.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = 0.18f),
                spotColor = Color.Black.copy(alpha = 0.18f)
            )
            .alpha(if (enabled || isLoading) 1f else 0.42f),
        onClick = onClick,
        enabled = isInteractive,
        shape = CircleShape,
        backgroundColor = GalleryToolbarButton
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = GalleryToolbarContent,
                modifier = Modifier.size(17.dp),
                strokeWidth = 1.8.dp
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = GalleryToolbarContent,
                modifier = Modifier
                    .size(18.dp)
                    .autoRotate()
            )
        }
    }
}

@Composable
private fun GalleryGroupedActionButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isDestructive: Boolean = false
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    if (isM3) {
        val baseTint = if (isDestructive) colorScheme.error else colorScheme.onSurface
        IconButton(
            onClick = onClick,
            enabled = enabled && !isLoading,
            modifier = Modifier.size(48.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = baseTint.copy(alpha = if (enabled) 1f else 0.38f),
                    modifier = Modifier
                        .size(22.dp)
                        .autoRotate()
                )
            }
        }
        return
    }
    IconButton(
        onClick = onClick,
        enabled = enabled && !isLoading,
        modifier = Modifier.size(36.dp)
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                color = GalleryToolbarContent,
                modifier = Modifier.size(17.dp),
                strokeWidth = 1.8.dp
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = GalleryToolbarContent.copy(alpha = if (enabled) 1f else 0.38f),
                modifier = Modifier
                    .size(18.dp)
                    .autoRotate()
            )
        }
    }
}

@Composable
private fun GalleryMoreActionCard(
    action: GalleryMoreAction,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val isInteractive = action.enabled && !action.isLoading
    if (isM3) {
        val iconTint = if (action.contentColor == GalleryToolbarContent) colorScheme.onSurface else action.contentColor
        Column(
            modifier = modifier.alpha(if (action.enabled || action.isLoading) 1f else 0.38f),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                onClick = action.onClick,
                enabled = isInteractive,
                shape = RoundedCornerShape(16.dp),
                color = colorScheme.surfaceContainerHigh,
                contentColor = iconTint,
                modifier = Modifier.size(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (action.isLoading) {
                        CircularProgressIndicator(
                            color = colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else if (action.icon != null) {
                        Icon(
                            imageVector = action.icon,
                            contentDescription = action.text,
                            tint = iconTint,
                            modifier = Modifier.size(22.dp)
                        )
                    } else if (action.iconText != null) {
                        Text(
                            text = action.iconText,
                            color = iconTint,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = action.text,
                color = colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }
        return
    }
    Column(
        modifier = modifier.alpha(if (action.enabled || action.isLoading) 1f else 0.38f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        PhysicalButton(
            modifier = Modifier
                .size(44.dp)
                .shadow(
                    elevation = 4.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.15f),
                    spotColor = Color.Black.copy(alpha = 0.15f)
                ),
            onClick = action.onClick,
            enabled = isInteractive,
            shape = CircleShape,
            backgroundColor = GalleryToolbarButton
        ) {
            if (action.isLoading) {
                CircularProgressIndicator(
                    color = action.contentColor,
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 1.8.dp
                )
            } else if (action.icon != null) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = action.text,
                    tint = action.contentColor,
                    modifier = Modifier.size(19.dp)
                )
            } else if (action.iconText != null) {
                Text(
                    text = action.iconText,
                    color = action.contentColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = action.text,
            color = GalleryToolbarContent.copy(alpha = 0.86f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 14.sp,
            maxLines = 2,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.7f),
            style = if (isM3) MaterialTheme.typography.bodyMedium else LocalTextStyle.current.copy(fontSize = 14.sp),
            modifier = Modifier.width(88.dp)
        )
        Text(
            text = value,
            color = if (isM3) colorScheme.onSurface else Color.White,
            style = if (isM3) MaterialTheme.typography.bodyMedium.tabularNumerals() else LocalTextStyle.current.copy(fontSize = 14.sp)
        )
    }
}

private data class ExportedFileEntry(
    val displayName: String,
    val sizeBytes: Long?,
)

private data class ExportedFileInfo(
    val displayName: String? = null,
    val formattedSize: String? = null,
)

private fun resolveExportedFileInfo(
    context: Context,
    photo: MediaData,
    metadata: MediaMetadata?,
    selectedTab: GalleryTab,
): ExportedFileInfo {
    if (selectedTab == GalleryTab.SYSTEM) {
        val queried = if (photo.displayName.isBlank() || photo.size <= 0L) {
            resolveUriFileEntry(context, photo.uri)
        } else {
            null
        }
        val displayName = photo.displayName.takeIf { it.isNotBlank() } ?: queried?.displayName
        val sizeBytes = photo.size.takeIf { it > 0L } ?: queried?.sizeBytes
        return ExportedFileInfo(
            displayName = displayName,
            formattedSize = sizeBytes?.let(::formatExportedFileSize),
        )
    }

    val candidateUris = buildList {
        metadata?.exportedUris?.forEach { uriString ->
            runCatching { Uri.parse(uriString) }.getOrNull()?.let(::add)
        }
        if (photo.isVideo && metadata?.isImported != true) {
            val recordedUri = metadata?.sourceUri
                ?.takeIf { it.isNotBlank() }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                ?: photo.sourceUri
            recordedUri?.let(::add)
        }
    }.distinctBy { it.toString() }

    val entries = candidateUris
        .mapNotNull { uri -> resolveUriFileEntry(context, uri) }
        .distinctBy { it.displayName to it.sizeBytes }

    if (entries.isEmpty()) return ExportedFileInfo()

    val displayName = entries.map { it.displayName }.distinct().joinToString("\n")
    val formattedSize = entries
        .mapNotNull { it.sizeBytes }
        .takeIf { it.isNotEmpty() }
        ?.joinToString("\n", transform = ::formatExportedFileSize)

    return ExportedFileInfo(
        displayName = displayName,
        formattedSize = formattedSize,
    )
}

private fun resolveUriFileEntry(context: Context, uri: Uri): ExportedFileEntry? {
    if (uri.scheme == "file") {
        val file = uri.path?.let(::File)?.takeIf(File::exists) ?: return null
        val name = file.name.takeIf { it.isNotBlank() } ?: return null
        return ExportedFileEntry(
            displayName = name,
            sizeBytes = file.length().takeIf { it > 0L },
        )
    }
    if (uri.scheme == "content") {
        val queried = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val name = if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                    cursor.getString(nameIndex)?.takeIf { it.isNotBlank() }
                } else {
                    null
                } ?: return@use null
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                val size = if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                    cursor.getLong(sizeIndex).takeIf { it > 0L }
                } else {
                    null
                }
                ExportedFileEntry(displayName = name, sizeBytes = size)
            }
        }.getOrNull() ?: return null

        val resolvedSize = queried.sizeBytes ?: runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.statSize.takeIf { it > 0L }
            }
        }.getOrNull()

        return queried.copy(sizeBytes = resolvedSize)
    }
    return null
}

private fun formatExportedFileSize(sizeBytes: Long): String {
    return when {
        sizeBytes < 1024L -> "$sizeBytes B"
        sizeBytes < 1024L * 1024L -> "${sizeBytes / 1024L} KB"
        else -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
    }
}

private fun Context.findActivity(): Activity? {
    var currentContext = this
    while (currentContext is ContextWrapper) {
        if (currentContext is Activity) return currentContext
        currentContext = currentContext.baseContext
    }
    return null
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun rememberVideoPlayerView(player: ExoPlayer?): PlayerView {
    val context = LocalContext.current
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val playerView = remember(context) {
        LayoutInflater.from(context).inflate(R.layout.view_motion_photo_player, null) as PlayerView
    }

    DisposableEffect(player, playerView, lifecycle) {
        fun updatePlayback() {
            val isForeground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!isForeground && player?.playWhenReady == true) {
                PLog.d("GalleryVideoPlayback", "Pausing playback while the screen is not resumed.")
                player.pause()
            }
            playerView.keepScreenOn = isForeground && player?.isPlaying == true
        }

        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                updatePlayback()
            }
        }
        val observer = LifecycleEventObserver { _, _ -> updatePlayback() }
        playerView.player = player
        player?.addListener(listener)
        lifecycle.addObserver(observer)
        updatePlayback()

        onDispose {
            lifecycle.removeObserver(observer)
            player?.removeListener(listener)
            playerView.keepScreenOn = false
            playerView.player = null
        }
    }

    return playerView
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoDetailPlayer(
    photo: MediaData,
    isActive: Boolean,
    viewModel: GalleryViewModel,
    previewHandle: VideoPreviewHandle,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mediaUri = remember(photo.id, photo.uri, photo.sourceUri) {
        photo.sourceUri ?: photo.uri
    }

    PLog.d("VideoDetailPlayer", "VideoDetailPlayer recomposing/initializing. photoId: ${photo.id}, isActive: $isActive, mediaUri: $mediaUri")

    val contentRepository = remember {
        com.hinnka.mycamera.data.ContentRepository.getInstance(context)
    }

    var lutConfig by remember { mutableStateOf<com.hinnka.mycamera.lut.LutConfig?>(null) }
    var recipeParams by remember { mutableStateOf<com.hinnka.mycamera.model.ColorRecipeParams?>(null) }
    val refreshKey = viewModel.photoRefreshKeys[photo.id] ?: 0L

    LaunchedEffect(photo.id, refreshKey) {
        withContext(Dispatchers.IO) {
            PLog.d("VideoDetailPlayer", "Loading video metadata from DB.")
            val metadata = com.hinnka.mycamera.gallery.GalleryManager.loadMetadata(context, photo.id) ?: photo.metadata
            val lutId = metadata?.lutId
            val params = metadata?.colorRecipeParams
            PLog.d("VideoDetailPlayer", "Metadata loaded. lutId: $lutId, recipeEnabled: ${params != null}")

            val config = if (lutId != null) {
                contentRepository.lutManager.loadLut(lutId)
            } else {
                null
            }

            withContext(Dispatchers.Main) {
                lutConfig = config
                recipeParams = params
            }
        }
    }

    // Maintain the video LUT effect
    val videoLutEffect = remember(photo.id, mediaUri) {
        PLog.d("VideoDetailPlayer", "Instantiating new VideoLutEffect.")
        VideoLutEffect(lutConfig, recipeParams)
    }
    val videoOutputSize by videoLutEffect.outputSize.collectAsState()
    LaunchedEffect(videoOutputSize) {
        videoOutputSize?.let { size ->
            PLog.d("VideoDetailPlayer", "Effect output size: photo=${photo.id}, size=${size.width}x${size.height}")
        }
    }

    // Update effect parameters dynamically on the GL pipeline without reconstruction
    LaunchedEffect(lutConfig, recipeParams) {
        PLog.d("VideoDetailPlayer", "Updating VideoLutEffect params. lut: ${lutConfig?.title}, recipe: ${recipeParams != null}")
        videoLutEffect.update(lutConfig, recipeParams)
    }

    val exoPlayer = remember(photo.id, mediaUri, isActive) {
        if (!isActive) return@remember null
        PLog.d("VideoDetailPlayer", "Creating ExoPlayer for detail video.")
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            setVideoEffects(listOf(videoLutEffect))

            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    PLog.d("VideoDetailPlayer", "ExoPlayer state changed: $state")
                }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    PLog.w("VideoDetailPlayer", "ExoPlayer encountered error!", error)
                }
            })
        }
    }

    val playerView = rememberVideoPlayerView(exoPlayer)

    DisposableEffect(exoPlayer, previewHandle) {
        val previewLease = exoPlayer?.let(previewHandle::attach)
        onDispose {
            if (previewLease != null) {
                PLog.d("VideoDetailPlayer", "Disposing ExoPlayer.")
                previewHandle.release(previewLease)
            }
        }
    }

    LaunchedEffect(exoPlayer, isActive, lifecycle) {
        PLog.d("VideoDetailPlayer", "VideoDetailPlayer isActive changed: $isActive, player: $exoPlayer")
        if (exoPlayer != null && isActive) {
            delay(150) // Wait for transitions to complete and EGL surface to be fully ready
            PLog.d("VideoDetailPlayer", "Preparing and starting ExoPlayer.")
            exoPlayer.setMediaItem(MediaItem.fromUri(mediaUri))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
    }

    if (exoPlayer != null) {
        AndroidView(
            factory = {
                PLog.d("VideoDetailPlayer", "Creating PlayerView factory.")
                playerView
            },
            update = {
                PLog.d("VideoDetailPlayer", "Updating PlayerView with player.")
                it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                // With effects, Player.videoSize may remain UNKNOWN. Fit the Surface itself
                // to the effect output so a paused/ended buffer has no baked-in letterboxing
                // that would be stretched when autoRotate swaps the container dimensions.
                videoOutputSize?.let { size ->
                    it.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
                        .setAspectRatio(size.width.toFloat() / size.height)
                }
                it.useController = true
                it.controllerAutoShow = false
                it.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                it.isVisible = true
            },
            modifier = modifier.autoRotate(matchParentSize = true)
        )
    } else {
        // Show video thumbnail with a play icon when player is not active
        Box(
            modifier = modifier.autoRotate(matchParentSize = true),
            contentAlignment = Alignment.Center
        ) {
            val transformation = remember(photo) {
                viewModel.getPhotoTransformation(photo)
            }
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(photo.thumbnailUri)
                    .crossfade(true)
                    .apply {
                        if (transformation != null) {
                            transformations(transformation)
                        }
                    }
                    .build(),
                contentDescription = photo.displayName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.8f),
                modifier = Modifier.size(64.dp)
            )
        }
    }
}

@OptIn(ExperimentalTelephotoApi::class)
@Composable
private fun GalleryDetailImage(
    photo: MediaData,
    colorSpace: MutableState<ColorSpace?>,
    showOrigin: Boolean,
    isActive: Boolean,
    isScrollInProgress: Boolean,
    viewModel: GalleryViewModel,
    showRawBadge: Boolean,
    onZoomChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val displayPhoto = if (viewModel.selectedTab == GalleryTab.SYSTEM) photo.relatedPhoto ?: photo else photo
    val metadata = displayPhoto.metadata ?: photo.metadata
    val refreshKey = viewModel.photoRefreshKeys[displayPhoto.id] ?: 0L
    val isSettledActive = isActive && !isScrollInProgress
    val previewMaxEdge = if (isSettledActive) 4096 else 1024
    val useHdrScreenMode by rememberPreference(UserPreferences::useHdrScreenMode)
    val allowHdrWindow = useHdrScreenMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        !DeviceUtil.isHarmonyOS && LocalConfiguration.current.isScreenHdr
    val photoLongEdge = max(
        metadata?.width?.takeIf { it > 0 } ?: displayPhoto.width,
        metadata?.height?.takeIf { it > 0 } ?: displayPhoto.height,
    )
    val zoomSpec = remember(photoLongEdge) {
        DynamicZoomSpec { inputs ->
            ZoomSpec(
                maximum = ZoomLimit(photoLongEdge * GALLERY_MAX_NATIVE_ZOOM / inputs.unscaledContentSize.maxDimension, OverzoomEffect.Disabled),
            )
        }
    }
    val zoom = rememberZoomableState(zoomSpec, autoApplyTransformations = false)
    val isZoomed by remember(zoom) { derivedStateOf { zoom.relativeImageZoom() > 1.01f } }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var touchInProgress by remember { mutableStateOf(false) }
    val doubleTap = remember(zoom, photoLongEdge) {
        DoubleClickToZoomListener { state, centroid ->
            val transformation = state.contentTransformation
            if (!transformation.isSpecified) return@DoubleClickToZoomListener
            val fittedEdge = (state.detailImageBounds().size.maxDimension / state.relativeImageZoom())
            if (fittedEdge <= 0f) return@DoubleClickToZoomListener
            val initialScale = transformation.scaleMetadata.initialScale
            val fitScale = max(initialScale.scaleX, initialScale.scaleY)
            val tapZoom = max(3f, photoLongEdge / fittedEdge)
            DoubleClickToZoomListener.cycle(tapZoom * fitScale).onDoubleClick(state, centroid)
        }
    }

    LaunchedEffect(isActive, isZoomed) {
        if (isActive) onZoomChange(isZoomed)
    }

    LaunchedEffect(isActive, zoom, displayPhoto.id) {
        if (!isActive) return@LaunchedEffect
        snapshotFlow {
            val transformation = zoom.contentTransformation
            val vp = viewportSize
            if (transformation.isSpecified && vp.width > 0 && vp.height > 0) {
                val userZoom = transformation.scaleMetadata.userZoom
                val bounds = zoom.detailImageBounds()
                if (userZoom > 1.01f && bounds.width > 1f && bounds.height > 1f) {
                    val fx = ((vp.width * 0.5f - bounds.left) / bounds.width).coerceIn(0f, 1f)
                    val fy = ((vp.height * 0.5f - bounds.top) / bounds.height).coerceIn(0f, 1f)
                    Triple(userZoom, fx, fy)
                } else {
                    null
                }
            } else {
                null
            }
        }.collect { snapshot ->
            if (snapshot != null) {
                viewModel.updateDetailZoomSnapshot(
                    photoId = displayPhoto.id,
                    userZoom = snapshot.first,
                    focusNormalizedX = snapshot.second,
                    focusNormalizedY = snapshot.third,
                )
            } else {
                viewModel.clearDetailZoomSnapshot(displayPhoto.id)
            }
        }
    }

    val previewRequest = remember(displayPhoto.id, displayPhoto.uri, metadata, showOrigin, refreshKey, isSettledActive) {
        Any()
    }
    var displayedBitmap by remember(displayPhoto.id) { mutableStateOf<Bitmap?>(null) }
    var sdrUnderlayBitmap by remember(displayPhoto.id) { mutableStateOf<Bitmap?>(null) }
    var loadedPreview by remember(previewRequest) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(previewRequest) {
        suspend fun loadPreview(): Bitmap? = viewModel.getPreviewBitmap(
            displayPhoto,
            showOrigin = showOrigin,
            ignoreDenoise = !isSettledActive,
            maxEdge = previewMaxEdge,
        )

        val base = (loadPreview() ?: if (viewModel.awaitPreparedPhotoReady(displayPhoto)) loadPreview() else null)
            ?: return@LaunchedEffect
        if (displayedBitmap == null) displayedBitmap = base
        val hdr = if (isSettledActive && !showOrigin && metadata?.manualHdrEffectEnabled == true) {
            viewModel.getDetailBitmap(displayPhoto, maxEdge = previewMaxEdge)
        } else {
            null
        }
        val displayed = hdr ?: base
        sdrUnderlayBitmap = if (hdr != null) base else null
        displayedBitmap = displayed
        loadedPreview = displayed
    }

    LaunchedEffect(isActive, displayedBitmap) {
        if (isActive) colorSpace.value = displayedBitmap?.colorSpace
    }

    var tileSource by remember(previewRequest, allowHdrWindow) { mutableStateOf<GalleryDetailTiles?>(null) }
    LaunchedEffect(previewRequest, loadedPreview, allowHdrWindow) {
        val preview = loadedPreview ?: return@LaunchedEffect
        if (!isSettledActive) return@LaunchedEffect

        suspend fun displayTiles(allowRender: Boolean) {
            val source = viewModel.getDetailTileSource(displayPhoto, showOrigin, allowRender) ?: return
            source.displayInGallery(context, preview, allowHdrWindow) {
                if (!showOrigin) snapshotFlow { !touchInProgress && !zoom.isAnimationRunning }.first { it }
                tileSource = it
            }
        }
        displayTiles(allowRender = false)
        if (showOrigin) return@LaunchedEffect
        val previewEdge = max(preview.width, preview.height)
        snapshotFlow { zoom.relativeImageZoom() > 1.01f && zoom.detailImageBounds().size.maxDimension >= previewEdge * 0.9f }
            .first { it }
        displayTiles(allowRender = true)
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bitmap = displayedBitmap
        if (bitmap != null) {
            GalleryDetailImageViewport(
                photoId = displayPhoto.id,
                bitmap = bitmap,
                sdrUnderlayBitmap = sdrUnderlayBitmap,
                allowHdrTransition = allowHdrWindow,
                tiles = tileSource,
                zoom = zoom,
                description = displayPhoto.displayName,
                onDoubleClick = doubleTap,
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { viewportSize = it }
                    .autoRotate(matchParentSize = true)
                    .pointerInput(Unit) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                touchInProgress = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                            }
                        }
                    } finally {
                        touchInProgress = false
                    }
                },
            )
        }

        if (showRawBadge && bitmap != null) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color.Black.copy(alpha = 0.58f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    text = stringResource(R.string.gallery_raw_badge),
                    color = AccentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        if (bitmap == null) {
            CircularProgressIndicator(
                color = AccentColor,
                modifier = Modifier.size(48.dp)
            )
        }
    }
}

private fun ZoomableState.relativeImageZoom(): Float {
    val transformation = contentTransformation
    return if (transformation.isSpecified) transformation.scaleMetadata.userZoom else 1f
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun MotionPhotoPlayer(
    photo: MediaData,
    isPlaying: Boolean,
    viewModel: GalleryViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val videoFile = remember(photo.id) {
        viewModel.getMotionPhotoVideo(photo)
    }

    if (!photo.isMotionPhoto || videoFile == null || !videoFile.exists()) {
        if (photo.isMotionPhoto) {
            PLog.w("MotionPhotoPlayer", "Motion Photo video file missing: ${photo.id}")
        }
        return
    }

    val contentRepository = remember {
        com.hinnka.mycamera.data.ContentRepository.getInstance(context)
    }

    var lutConfig by remember { mutableStateOf<com.hinnka.mycamera.lut.LutConfig?>(null) }
    var recipeParams by remember { mutableStateOf<com.hinnka.mycamera.model.ColorRecipeParams?>(null) }
    var effectMetadataLoaded by remember(photo.id) { mutableStateOf(false) }
    val refreshKey = viewModel.photoRefreshKeys[photo.id] ?: 0L

    LaunchedEffect(photo.id, refreshKey) {
        effectMetadataLoaded = false
        withContext(Dispatchers.IO) {
            PLog.d("MotionPhotoPlayer", "Loading video metadata from DB.")
            val metadata = com.hinnka.mycamera.gallery.GalleryManager.loadMetadata(context, photo.id) ?: photo.metadata
            val applyEffects = metadata?.applyEffectsToVideo == true
            val lutId = if (applyEffects) metadata.lutId else null
            val params = if (applyEffects) metadata.colorRecipeParams else null
            PLog.d("MotionPhotoPlayer", "Metadata loaded. applyEffects: $applyEffects, lutId: $lutId, recipeEnabled: ${params != null}")

            val config = if (lutId != null) {
                contentRepository.lutManager.loadLut(lutId)
            } else {
                null
            }

            withContext(Dispatchers.Main) {
                lutConfig = config
                recipeParams = params
                effectMetadataLoaded = true
            }
        }
    }

    // Maintain the video LUT effect
    val videoLutEffect = remember {
        PLog.d("MotionPhotoPlayer", "Instantiating new VideoLutEffect.")
        VideoLutEffect(lutConfig, recipeParams)
    }

    // Update effect parameters dynamically on the GL pipeline without reconstruction
    LaunchedEffect(lutConfig, recipeParams) {
        PLog.d("MotionPhotoPlayer", "Updating VideoLutEffect params. lut: ${lutConfig?.title}, recipe: ${recipeParams != null}")
        videoLutEffect.update(lutConfig, recipeParams)
    }

    if (!effectMetadataLoaded) return

    val hasVideoEffects = lutConfig != null || recipeParams != null
    val shouldApplyVideoEffects = hasVideoEffects

    var isReadyToShow by remember(photo.id) { mutableStateOf(false) }

    val exoPlayer = remember(photo.id, videoFile.absolutePath, shouldApplyVideoEffects) {
        ExoPlayer.Builder(context).build().apply {
            PLog.d(
                "MotionPhotoPlayer",
                "Creating ExoPlayer for ${photo.id}, video=${videoFile.absolutePath}, size=${videoFile.length()}, effects=$shouldApplyVideoEffects"
            )
            repeatMode = Player.REPEAT_MODE_ONE
            if (shouldApplyVideoEffects) {
                setVideoEffects(listOf(videoLutEffect))
            }
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    isReadyToShow = true
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                }

                override fun onPlayerError(error: PlaybackException) {
                }
            })
            prepare()
        }
    }

    val playerView = rememberVideoPlayerView(exoPlayer)

    LaunchedEffect(exoPlayer, isPlaying, shouldApplyVideoEffects, lifecycle) {
        if (isPlaying) {
            isReadyToShow = false
            delay(150)
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            if (exoPlayer.mediaItemCount == 0) {
                PLog.d("MotionPhotoPlayer", "Preparing Motion Photo player after PlayerView attach: ${photo.id}")
                exoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                exoPlayer.prepare()
            }
            exoPlayer.seekTo(0)
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        } else {
            isReadyToShow = false
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    AndroidView(
        factory = {
            playerView
        },
        update = {
            it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            it.setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            it.isVisible = true
            it.alpha = if (isPlaying && isReadyToShow) 1f else 0f
        },
        modifier = modifier.autoRotate(matchParentSize = true)
    )
}
