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
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.launch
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
import kotlin.math.abs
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

internal val GalleryToolbarSurface = Color(0xFF0E0E0E)
internal val GalleryToolbarButton = Color(0xFF242424)
internal val GalleryToolbarContent = Color(0xFFF2F2F2)
private val GallerySheetSurface = Color(0xFF171717)
internal const val GALLERY_MAX_NATIVE_ZOOM = 10f

internal class VideoPreviewHandle {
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
    val retainInternalPhotos by viewModel.retainInternalPhotos.collectAsState()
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
    val infoSheetScope = rememberCoroutineScope()
    val infoSheetProgress = remember { Animatable(0f) }
    val infoSheetScrollState = rememberScrollState()
    var infoSheetHeightPx by remember { mutableIntStateOf(0) }
    var detailViewportHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val fallbackInfoSheetHeightPx = remember(density) { with(density) { 340.dp.toPx() } }
    val infoSheetSpring = remember {
        spring<Float>(
            dampingRatio = 0.86f,
            stiffness = Spring.StiffnessMediumLow,
        )
    }
    val isInfoSheetVisible = infoSheetProgress.value > 0.001f || infoSheetProgress.targetValue > 0.001f
    val isInfoSheetOpen = infoSheetProgress.value > 0.5f || infoSheetProgress.targetValue > 0.5f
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

    LaunchedEffect(selectedTab, retainInternalPhotos) {
        if (!retainInternalPhotos) {
            viewModel.selectTab(GalleryTab.SYSTEM)
        } else if (selectedTab != null) {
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
        if (!canViewCurrentPhoto) {
            infoSheetProgress.snapTo(0f)
        }
    }

    LaunchedEffect(isZoomed) {
        if (isZoomed && infoSheetProgress.value > 0f) {
            infoSheetProgress.animateTo(0f, infoSheetSpring)
        }
    }

    LaunchedEffect(currentPhoto?.id, isInfoSheetVisible) {
        if (!isInfoSheetVisible) {
            infoSheetScrollState.scrollTo(0)
        }
    }

    fun openInfoSheet() {
        if (!canViewCurrentPhoto) return
        showHdrStrengthPanel = false
        infoSheetScope.launch { infoSheetProgress.animateTo(1f, infoSheetSpring) }
    }

    fun closeInfoSheet() {
        infoSheetScope.launch { infoSheetProgress.animateTo(0f, infoSheetSpring) }
    }

    fun toggleInfoSheet() {
        if (isInfoSheetOpen) closeInfoSheet() else openInfoSheet()
    }

    fun snapInfoSheetProgress(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        infoSheetScope.launch { infoSheetProgress.snapTo(clamped) }
    }

    fun settleInfoSheet(velocityY: Float, startedOpen: Boolean) {
        val shouldOpen = when {
            velocityY < -250f -> true
            velocityY > 250f -> false
            startedOpen -> infoSheetProgress.value >= 0.78f
            else -> infoSheetProgress.value >= 0.22f
        }
        infoSheetScope.launch {
            infoSheetProgress.animateTo(if (shouldOpen) 1f else 0f, infoSheetSpring)
        }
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

    BackHandler(enabled = isInfoSheetOpen || !isExpanded) {
        if (isInfoSheetOpen) {
            closeInfoSheet()
        } else {
            leaveDetail(onBack)
        }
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
                    IconButton(onClick = { toggleInfoSheet() }, enabled = canViewCurrentPhoto, modifier = Modifier.autoRotate()) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = stringResource(if (currentPhoto?.isVideo == true) R.string.video_info else R.string.photo_info),
                            tint = when {
                                !canViewCurrentPhoto && isM3 -> colorScheme.onSurface.copy(alpha = 0.38f)
                                !canViewCurrentPhoto -> Color.White.copy(alpha = 0.38f)
                                isInfoSheetOpen && isM3 -> colorScheme.primary
                                isInfoSheetOpen -> AccentColor
                                isM3 -> colorScheme.onSurface
                                else -> Color.White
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
                    if (retainInternalPhotos) {
                        GalleryCircleActionButton(
                            icon = AppIcons.MoreHoriz,
                            contentDescription = stringResource(R.string.more_options),
                            enabled = currentPhoto != null && !isCurrentPhotoProcessing,
                            onClick = { showMoreSheet = true }
                        )
                    } else {
                        Spacer(modifier = Modifier.size(48.dp))
                    }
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
                .onSizeChanged { detailViewportHeightPx = it.height }
                .pointerInput(canViewCurrentPhoto, isZoomed) {
                    if (!canViewCurrentPhoto) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            if (isZoomed) continue
                            val pointerId = down.id
                            val startPos = down.position
                            val downTime = down.uptimeMillis
                            val startedProgress = infoSheetProgress.value
                            val startedOpen = startedProgress >= 0.5f
                            val sheetTopAtDown = if (infoSheetHeightPx > 0 && startedProgress > 0.01f) {
                                detailViewportHeightPx - infoSheetHeightPx * startedProgress
                            } else {
                                Float.MAX_VALUE
                            }
                            val startedOnSheet = startPos.y >= sheetTopAtDown
                            var trackingVertical = false
                            var movedBeyondSlop = false
                            var dragAnchorY = startPos.y
                            var dragAnchorProgress = startedProgress
                            val velocityTracker = VelocityTracker()
                            velocityTracker.addPosition(downTime, startPos)

                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.size > 1) {
                                    if (trackingVertical) {
                                        settleInfoSheet(0f, startedOpen)
                                    }
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    if (trackingVertical) {
                                        change.consume()
                                        val velocityY = velocityTracker.calculateVelocity().y
                                        settleInfoSheet(velocityY, startedOpen)
                                    } else if (
                                        !movedBeyondSlop &&
                                        startedOpen &&
                                        !startedOnSheet &&
                                        change.uptimeMillis - downTime < 300L
                                    ) {
                                        closeInfoSheet()
                                    }
                                    break
                                }

                                val currentPos = change.position
                                velocityTracker.addPosition(change.uptimeMillis, currentPos)
                                val totalDx = currentPos.x - startPos.x
                                val totalDy = currentPos.y - startPos.y
                                if (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop) {
                                    movedBeyondSlop = true
                                }

                                if (!trackingVertical) {
                                    if (abs(totalDx) > touchSlop && abs(totalDx) >= abs(totalDy)) {
                                        break
                                    }
                                    val isVerticalGesture = abs(totalDy) > touchSlop &&
                                        abs(totalDy) > abs(totalDx) * 1.25f
                                    if (isVerticalGesture) {
                                        val canScrollSheetContentUp = startedOnSheet &&
                                            startedProgress >= 0.99f &&
                                            totalDy < 0f &&
                                            infoSheetScrollState.maxValue > 0
                                        val canScrollSheetContentDown = startedOnSheet &&
                                            totalDy > 0f &&
                                            infoSheetScrollState.value > 0
                                        val wantsSheetDrag = when {
                                            canScrollSheetContentUp || canScrollSheetContentDown -> false
                                            totalDy < 0f -> startedProgress < 0.99f
                                            totalDy > 0f -> startedProgress > 0.01f
                                            else -> false
                                        }
                                        if (wantsSheetDrag) {
                                            trackingVertical = true
                                            showHdrStrengthPanel = false
                                            dragAnchorY = currentPos.y
                                            dragAnchorProgress = infoSheetProgress.value
                                            change.consume()
                                        } else if (canScrollSheetContentUp || canScrollSheetContentDown) {
                                            break
                                        }
                                    }
                                } else {
                                    val dragRange = (infoSheetHeightPx.takeIf { it > 0 }?.toFloat()
                                        ?: fallbackInfoSheetHeightPx).coerceAtLeast(1f)
                                    val nextProgress = dragAnchorProgress - (currentPos.y - dragAnchorY) / dragRange
                                    change.consume()
                                    snapInfoSheetProgress(nextProgress)
                                }
                            }
                        }
                    }
                }
        ) {
            val effectiveSheetHeightPx = infoSheetHeightPx.takeIf { it > 0 }?.toFloat()
                ?: fallbackInfoSheetHeightPx
            val currentInfoProgress = infoSheetProgress.value

            if (photos.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.no_photos),
                        color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f),
                        style = if (isM3) MaterialTheme.typography.bodyLarge else LocalTextStyle.current.copy(fontSize = 16.sp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationY = -effectiveSheetHeightPx * 0.5f * currentInfoProgress
                        }
                ) {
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
            }
            if (isInfoSheetVisible && currentPhoto != null && canViewCurrentPhoto) {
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
                LaunchedEffect(
                    currentPhoto.id,
                    infoPhoto.id,
                    viewModel.selectedTab,
                    viewModel.photoRefreshKeys[infoPhoto.id]
                ) {
                    val (latestMetadata, resolvedFileInfo) = withContext(Dispatchers.IO) {
                        val metadata = if (viewModel.selectedTab == GalleryTab.PHOTON || currentPhoto.relatedPhoto != null) {
                            GalleryManager.loadMetadata(context, infoPhoto.id) ?: fallbackMetadata
                        } else {
                            fallbackMetadata ?: MediaMetadata.fromUri(context, currentPhoto.uri)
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

                GalleryPhotoInfoSheet(
                    photo = currentPhoto,
                    metadata = resolvedInfoMetadata,
                    exportedFileInfo = exportedFileInfo,
                    isExportedFileInfoLoaded = isExportedFileInfoLoaded,
                    colorSpace = currentColorSpace.value,
                    selectedTab = viewModel.selectedTab,
                    isRawSource = currentPhoto.isImage &&
                        (currentProcessingPhoto?.isRawSource == true || viewModel.isRawMedia(currentPhoto)),
                    scrollState = infoSheetScrollState,
                    onHeightMeasured = { measured ->
                        if (measured > 0) infoSheetHeightPx = measured
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .graphicsLayer {
                            translationY = (1f - currentInfoProgress) * effectiveSheetHeightPx
                        }
                )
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
    if (showMoreSheet && retainInternalPhotos && currentPhoto != null && !isCurrentPhotoProcessing) {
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
