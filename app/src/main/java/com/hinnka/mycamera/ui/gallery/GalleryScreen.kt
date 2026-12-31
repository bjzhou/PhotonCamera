package com.hinnka.mycamera.ui.gallery

import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.ui.prefs.rememberPreference
import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.utils.PLog
import android.graphics.Rect
import android.graphics.Bitmap
import android.widget.Toast
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.CheckBox
import android.widget.TextView
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import androidx.compose.ui.graphics.toArgb
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.hinnka.mycamera.R
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.gallery.GalleryRawSource
import com.hinnka.mycamera.gallery.ProcessingPhoto
import com.hinnka.mycamera.gallery.SystemGalleryFilter
import com.hinnka.mycamera.gallery.SystemGalleryViewMode
import com.hinnka.mycamera.ui.components.ProcessingPhotoShimmerView
import coil.load
import coil.dispose
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.utils.OrientationObserver
import com.hinnka.mycamera.viewmodel.GalleryBatchOperation
import com.hinnka.mycamera.viewmodel.GalleryTab
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.DiffUtil
import android.os.Parcelable
import kotlin.math.abs
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ml.AestheticModelManager
import com.hinnka.mycamera.ml.HfModelSource
import com.hinnka.mycamera.ml.HfModelState
import com.hinnka.mycamera.ui.components.HfModelDownloadDialog

/**
 * 相册浏览界面
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    onBack: () -> Unit,
    onPhotoClick: (GalleryTab, Int) -> Unit,
    onNavigateToEdit: (String?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val photos by viewModel.currentPhotos.collectAsState()
    val processingPhotos by viewModel.processingPhotos.collectAsState()
    var previousProcessingIds by remember { mutableStateOf(processingPhotos.keys.toSet()) }
    LaunchedEffect(processingPhotos.keys) {
        (previousProcessingIds - processingPhotos.keys).forEach(viewModel::invalidatePreviewCache)
        previousProcessingIds = processingPhotos.keys.toSet()
        viewModel.selectedPhotos.filter { it.id in processingPhotos }.forEach(viewModel::togglePhotoSelection)
    }
    val context = LocalContext.current
    val isLoading by viewModel.isLoading.collectAsState()
    val isSystemLoadingMore by viewModel.isSystemLoadingMore.collectAsState()
    val isPhotonLoadingMore by viewModel.isPhotonLoadingMore.collectAsState()
    val isSharing by viewModel.isSharing.collectAsState()
    val isExporting by viewModel.isExporting.collectAsState()
    val isPastingSettings by viewModel.isPastingSettings.collectAsState()
    val hasCopiedEditSettings by viewModel.hasCopiedEditSettings.collectAsState()
    val batchOperationProgress by viewModel.batchOperationProgress.collectAsState()
    val isSelectionMode = viewModel.isSelectionMode
    val selectedPhotos = viewModel.selectedPhotos
    val selectedImageCount = selectedPhotos.count { it.isImage }
    val retainInternalPhotos by viewModel.retainInternalPhotos.collectAsState()
    val selectedTab = viewModel.selectedTab
    val activeSystemFilter by viewModel.activeSystemFilter.collectAsState()
    val systemGalleryCatalog by viewModel.systemGalleryCatalog.collectAsState()
    val systemGalleryViewMode = viewModel.systemGalleryViewMode
    val isSystemTab = selectedTab == GalleryTab.SYSTEM
    val isViewingSystemAlbums = isSystemTab && systemGalleryViewMode == SystemGalleryViewMode.ALBUMS
    val isInSystemAlbumDetail = isSystemTab &&
        systemGalleryViewMode == SystemGalleryViewMode.PHOTOS &&
        activeSystemFilter != SystemGalleryFilter.All
    val hasPermission = viewModel.hasGalleryPermission
    val showSystemModeSwitcher = isSystemTab && hasPermission && !isSelectionMode && !isInSystemAlbumDetail
    val isBatchOperationRunning = isExporting || isPastingSettings
    val scope = rememberCoroutineScope()
    var shouldRenderGrid by rememberSaveable { mutableStateOf(false) }

    var showAestheticScores by rememberPreference(UserPreferences::showAestheticScores)
    val aestheticModelState by remember(context.applicationContext) {
        AestheticModelManager.observe(context)
    }.collectAsState()
    // Scores were switched on while the model is missing; they are shown once it is installed.
    var pendingShowAestheticScores by remember { mutableStateOf(false) }
    LaunchedEffect(aestheticModelState, pendingShowAestheticScores) {
        if (aestheticModelState is HfModelState.Ready && pendingShowAestheticScores) {
            pendingShowAestheticScores = false
            showAestheticScores = true
        }
    }
    val aestheticScores by viewModel.aestheticScores.collectAsState()
    val isAestheticScoreVisible = showAestheticScores && aestheticModelState is HfModelState.Ready

    BackHandler(enabled = isSelectionMode || isInSystemAlbumDetail) {
        if (isSelectionMode) {
            if (!isBatchOperationRunning) {
                viewModel.exitSelectionMode()
            }
        } else if (isInSystemAlbumDetail) {
            viewModel.exitSystemAlbum()
        }
    }

    fun importSelectedMedia(selection: SelectedVisualMedia) {
        val uris = selection.uris
        if (uris.isEmpty()) return
        val uniqueUris = uris.distinct().also { distinct ->
            if (distinct.size != uris.size) {
                PLog.d("GalleryScreen", "Ignoring ${uris.size - distinct.size} duplicate selected media URI(s)")
            }
        }
        val videoUris = uniqueUris.map { selection.pairedVideoUris[it] }
        viewModel.importPhotos(uniqueUris, videoUris) { importedIds ->
            val failedCount = uniqueUris.size - importedIds.size
            if (failedCount > 0) {
                Toast.makeText(context, context.getString(R.string.import_failed, failedCount), Toast.LENGTH_SHORT).show()
            }
            if (importedIds.size == 1) {
                val newPhotoId = importedIds.first()
                viewModel.setCurrentPhotoById(newPhotoId)
                viewModel.enterEditMode()
                onNavigateToEdit(newPhotoId)
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = PickMultipleVisualMediaWithLivePhoto()
    ) { selection ->
        PLog.d(
            "GalleryScreen",
            "Received photo picker result: ${selection.uris.size} media URI(s), ${selection.pairedVideoUris.size} Live Photo pair(s)"
        )
        importSelectedMedia(selection)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        importSelectedMedia(SelectedVisualMedia(uris))
    }
    var showImportSources by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) {
            viewModel.checkGalleryPermission()
        }
    }

    // Activity Result Launcher for batch delete confirmation
    val batchDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK || viewModel.selectedTab == GalleryTab.PHOTON) {
            // User confirmed deletion or we are in PHOTON tab (delete internal photos anyway)
            viewModel.deleteBatchPhotosAfterConfirmation()
        } else {
            // User cancelled deletion in SYSTEM tab
            viewModel.clearBatchDeleteRequest()
        }
    }

    // Monitor batchDeletePendingIntent and launch system delete dialog
    LaunchedEffect(viewModel.batchDeletePendingIntent) {
        viewModel.batchDeletePendingIntent?.let { pendingIntent ->
            try {
                batchDeleteLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            } catch (e: Exception) {
                // Failed to launch, clear the request
                viewModel.clearBatchDeleteRequest()
            }
        }
    }

    var showDeleteDialog by remember { mutableStateOf(false) }

    // 首次进入时先让导航过渡完成，再挂载重型网格，避免首屏动画和列表构建抢主线程。
    LaunchedEffect(Unit) {
        viewModel.checkGalleryPermission()
        viewModel.loadCurrentTabData()
        delay(300L)
        shouldRenderGrid = true
    }

    fun loadCurrentTabData() {
        scope.launch {
            viewModel.checkGalleryPermission()
            viewModel.loadCurrentTabData()
        }
    }

    // 监听生命周期，onResume 时刷新列表
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                loadCurrentTabData()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }



    Scaffold(
        topBar = {
            val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
            val colorScheme = MaterialTheme.colorScheme
            val barContainerColor = when {
                isM3Style && isSelectionMode -> colorScheme.surfaceContainerHigh
                isM3Style -> colorScheme.surface
                else -> Color(0xFF151515)
            }
            val barContentColor = if (isM3Style) colorScheme.onSurface else Color.White
            Column(modifier = Modifier.background(if (isM3Style) colorScheme.surface else Color(0xFF151515))) {
                TopAppBar(
                    modifier = Modifier,
                    title = {
                        if (isSelectionMode) {
                            Text(
                                text = stringResource(R.string.items_selected, selectedPhotos.size),
                                color = barContentColor,
                                style = if (isM3Style) MaterialTheme.typography.titleLarge else LocalTextStyle.current
                            )
                        } else if (isInSystemAlbumDetail) {
                            val albumTitle = systemGalleryFilterTitle(activeSystemFilter)
                            if (isM3Style) {
                                Text(
                                    text = albumTitle,
                                    color = barContentColor,
                                    style = MaterialTheme.typography.titleLarge
                                )
                            } else {
                                Text(
                                    text = albumTitle,
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else if (isM3Style) {
                            Text(
                                text = stringResource(R.string.gallery),
                                color = barContentColor,
                                style = MaterialTheme.typography.titleLarge
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.gallery),
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (isSelectionMode) {
                                    viewModel.exitSelectionMode()
                                } else if (isInSystemAlbumDetail) {
                                    viewModel.exitSystemAlbum()
                                } else {
                                    onBack()
                                }
                            },
                            enabled = !isBatchOperationRunning
                        ) {
                            Icon(
                                imageVector = if (isSelectionMode) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(
                                    if (isSelectionMode) R.string.close else R.string.back
                                ),
                                tint = if (isBatchOperationRunning) {
                                    barContentColor.copy(alpha = 0.38f)
                                } else {
                                    barContentColor
                                }
                            )
                        }
                    },
                    actions = {
                        if (isSelectionMode) {
                            IconButton(
                                onClick = {
                                    val selectable = photos.filterNot { it.id in processingPhotos }
                                    val allSelected = selectable.all { photo -> selectedPhotos.any { it.id == photo.id } }
                                    if (allSelected) {
                                        selectedPhotos.toList().forEach(viewModel::togglePhotoSelection)
                                    } else {
                                        selectable.filter { photo -> selectedPhotos.none { it.id == photo.id } }
                                            .forEach(viewModel::togglePhotoSelection)
                                    }
                                },
                                enabled = !isBatchOperationRunning
                            ) {
                                Icon(
                                    imageVector = AppIcons.SelectAll,
                                    contentDescription = stringResource(R.string.select_all),
                                    tint = if (isBatchOperationRunning) {
                                        barContentColor.copy(alpha = 0.38f)
                                    } else {
                                        barContentColor
                                    }
                                )
                            }
                        } else {
                            if (!isViewingSystemAlbums) {
                                IconButton(onClick = {
                                    when {
                                        showAestheticScores -> showAestheticScores = false
                                        AestheticModelManager.isInstalled(context) -> showAestheticScores = true
                                        else -> pendingShowAestheticScores = true
                                    }
                                }) {
                                    Icon(
                                        imageVector = AppIcons.AutoAwesome,
                                        contentDescription = stringResource(R.string.gallery_aesthetic_score),
                                        tint = if (isAestheticScoreVisible) {
                                            if (isM3Style) colorScheme.primary else AccentColor
                                        } else {
                                            barContentColor
                                        }
                                    )
                                }
                            }
                            if (retainInternalPhotos) {
                                Box {
                                    IconButton(onClick = { showImportSources = true }) {
                                        Icon(
                                            imageVector = AppIcons.AddPhotoAlternate,
                                            contentDescription = stringResource(R.string.import_photo),
                                            tint = barContentColor
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = showImportSources,
                                        onDismissRequest = { showImportSources = false },
                                        containerColor = if (isM3Style) colorScheme.surfaceContainerHigh else MenuDefaults.containerColor,
                                        shape = if (isM3Style) MaterialTheme.shapes.large else MenuDefaults.shape
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.import_from_photo_library)) },
                                            onClick = {
                                                showImportSources = false
                                                photoPickerLauncher.launch(
                                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                                )
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.import_from_files)) },
                                            onClick = {
                                                showImportSources = false
                                                filePickerLauncher.launch(
                                                    arrayOf("image/*", "video/*", "application/octet-stream")
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = barContainerColor,
                        scrolledContainerColor = if (isM3Style) colorScheme.surfaceContainer else barContainerColor
                    )
                )
                if (!isSelectionMode && retainInternalPhotos && !isInSystemAlbumDetail) {
                    GalleryTabRow(
                        selectedTab = selectedTab,
                        onTabSelected = { tab ->
                            scope.launch {
                                viewModel.selectTab(tab)
                            }
                        }
                    )
                }
            }
        },
        bottomBar = {
            val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
            val colorScheme = MaterialTheme.colorScheme
            // 多选模式下显示操作栏
            AnimatedVisibility(
                visible = isSelectionMode && selectedPhotos.isNotEmpty(),
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
            ) {
                val canPasteSettings = hasCopiedEditSettings &&
                    selectedImageCount > 0 &&
                    !isBatchOperationRunning
                val canExport = selectedImageCount > 0 && !isBatchOperationRunning
                val onPasteSettingsClick: () -> Unit = {
                    viewModel.pasteCopiedSettingsToSelectedPhotos { successCount, total ->
                        Toast.makeText(
                            context,
                            context.getString(R.string.paste_settings_complete, successCount, total),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                val onExportClick: () -> Unit = {
                    viewModel.exportSelectedPhotos { count ->
                        if (count > 0) {
                            Toast.makeText(context, R.string.export_complete, Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                if (isM3Style) {
                    // M3 Floating Tonal Selection Toolbar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = colorScheme.surfaceContainerHigh,
                            contentColor = colorScheme.onSurface,
                            shape = RoundedCornerShape(28.dp),
                            tonalElevation = 4.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                batchOperationProgress?.let { progress ->
                                    val progressLabel = when (progress.operation) {
                                        GalleryBatchOperation.PASTE_SETTINGS -> R.string.pasting_settings_progress
                                        GalleryBatchOperation.EXPORT -> R.string.exporting_progress
                                    }
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 20.dp, end = 20.dp, top = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = stringResource(progressLabel, progress.completed, progress.total),
                                            color = colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                        LinearProgressIndicator(
                                            progress = {
                                                progress.completed.toFloat() / progress.total.coerceAtLeast(1).toFloat()
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(CircleShape),
                                            color = colorScheme.primary,
                                            trackColor = colorScheme.surfaceContainerHighest
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    M3GallerySelectionAction(
                                        icon = Icons.Default.Delete,
                                        label = stringResource(R.string.delete),
                                        enabled = !isBatchOperationRunning,
                                        tint = colorScheme.error,
                                        onClick = { showDeleteDialog = true }
                                    )
                                    M3GallerySelectionAction(
                                        icon = Icons.Default.Share,
                                        label = stringResource(R.string.share),
                                        enabled = !isSharing && !isBatchOperationRunning,
                                        loading = isSharing,
                                        tint = colorScheme.onSurface,
                                        onClick = { viewModel.shareSelectedPhotos() }
                                    )
                                    if (retainInternalPhotos) {
                                        M3GallerySelectionAction(
                                            icon = AppIcons.ContentCopy,
                                            label = stringResource(R.string.paste_settings),
                                            enabled = canPasteSettings,
                                            tint = colorScheme.primary,
                                            onClick = onPasteSettingsClick
                                        )
                                    }
                                    if (viewModel.selectedTab == GalleryTab.PHOTON) {
                                        M3GallerySelectionAction(
                                            icon = AppIcons.Output,
                                            label = stringResource(R.string.export),
                                            enabled = canExport,
                                            tint = colorScheme.primary,
                                            onClick = onExportClick
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                Surface(
                    color = Color(0xFF1A1A1A),
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        batchOperationProgress?.let { progress ->
                            val progressLabel = when (progress.operation) {
                                GalleryBatchOperation.PASTE_SETTINGS ->
                                    R.string.pasting_settings_progress
                                GalleryBatchOperation.EXPORT ->
                                    R.string.exporting_progress
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        progressLabel,
                                        progress.completed,
                                        progress.total
                                    ),
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 12.sp
                                )
                                LinearProgressIndicator(
                                    progress = {
                                        progress.completed.toFloat() /
                                            progress.total.coerceAtLeast(1).toFloat()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp),
                                    color = AccentColor,
                                    trackColor = Color.White.copy(alpha = 0.15f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            // 删除按钮
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable(
                                    enabled = !isBatchOperationRunning
                                ) {
                                    showDeleteDialog = true
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.delete),
                                    tint = if (isBatchOperationRunning) {
                                        Color.White.copy(alpha = 0.38f)
                                    } else {
                                        Color.White
                                    },
                                    modifier = Modifier.size(28.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.delete),
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }

                            // 分享按钮
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable(
                                    enabled = !isSharing && !isBatchOperationRunning
                                ) {
                                    viewModel.shareSelectedPhotos()
                                }
                            ) {
                                if (isSharing) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        modifier = Modifier.size(28.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = stringResource(R.string.share),
                                        tint = if (isBatchOperationRunning) {
                                            Color.White.copy(alpha = 0.38f)
                                        } else {
                                            Color.White
                                        },
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.share),
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }

                            // 批量粘贴设置
                            if (retainInternalPhotos) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable(enabled = canPasteSettings, onClick = onPasteSettingsClick)
                                ) {
                                    Icon(
                                        imageVector = AppIcons.ContentCopy,
                                        contentDescription =
                                            stringResource(R.string.paste_settings),
                                        tint = if (canPasteSettings) {
                                            AccentColor
                                        } else {
                                            Color.White.copy(alpha = 0.38f)
                                        },
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.paste_settings),
                                        color = if (canPasteSettings) {
                                            Color.White
                                        } else {
                                            Color.White.copy(alpha = 0.38f)
                                        },
                                        fontSize = 12.sp
                                    )
                                }
                            }

                            // 批量导出
                            if (viewModel.selectedTab == GalleryTab.PHOTON) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable(enabled = canExport, onClick = onExportClick)
                                ) {
                                    Icon(
                                        imageVector = AppIcons.Output,
                                        contentDescription =
                                            stringResource(R.string.export),
                                        tint = if (canExport) {
                                            AccentColor
                                        } else {
                                            Color.White.copy(alpha = 0.38f)
                                        },
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(R.string.export),
                                        color = if (canExport) {
                                            Color.White
                                        } else {
                                            Color.White.copy(alpha = 0.38f)
                                        },
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
        },
        containerColor = if (LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3) {
            MaterialTheme.colorScheme.surface
        } else {
            Color(0xFF151515)
        },
        modifier = modifier
    ) { paddingValues ->
        PullToRefreshBox(
            isRefreshing = isLoading,
            onRefresh = {
                loadCurrentTabData()
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
            val colorScheme = MaterialTheme.colorScheme
            if (selectedTab == GalleryTab.SYSTEM && !hasPermission) {
                // 权限缺失提示
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.permission_required_gallery),
                        color = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f),
                        style = if (isM3Style) MaterialTheme.typography.bodyLarge else LocalTextStyle.current.copy(fontSize = 16.sp),
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = {
                            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                arrayOf(
                                    android.Manifest.permission.READ_MEDIA_IMAGES,
                                    android.Manifest.permission.READ_MEDIA_VIDEO
                                )
                            } else {
                                arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                            }
                            permissionLauncher.launch(permission)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isM3Style) colorScheme.primary else AccentColor,
                            contentColor = if (isM3Style) colorScheme.onPrimary else OnAccentColor
                        )
                    ) {
                        Text(stringResource(R.string.grant_permission))
                    }
                }
            } else if (isViewingSystemAlbums) {
                if (systemGalleryCatalog.isEmpty && isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = if (isM3Style) colorScheme.primary else AccentColor,
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.dp
                        )
                    }
                } else if (systemGalleryCatalog.isEmpty) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.no_photos),
                            color = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f),
                            style = if (isM3Style) MaterialTheme.typography.bodyLarge else LocalTextStyle.current.copy(fontSize = 16.sp),
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    SystemAlbumsBrowser(
                        catalog = systemGalleryCatalog,
                        viewModel = viewModel,
                        bottomContentPadding = 76.dp,
                        onFilterClick = { filter ->
                            viewModel.openSystemFilter(filter)
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else if (photos.isEmpty()) {
                // 空状态
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.no_photos),
                        color = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f),
                        style = if (isM3Style) MaterialTheme.typography.bodyLarge else LocalTextStyle.current.copy(fontSize = 16.sp),
                        textAlign = TextAlign.Center
                    )
                }
            } else if (!shouldRenderGrid) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = if (isM3Style) colorScheme.primary else AccentColor,
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.dp
                    )
                }
            } else {
                val currentPhotos = photos
                val gridEntries = remember(currentPhotos, context) {
                    buildGalleryGridEntries(
                        context = context,
                        photos = currentPhotos
                    )
                }
                val gridTheme = remember(isM3Style, colorScheme) {
                    if (isM3Style) {
                        GalleryGridTheme(
                            isM3 = true,
                            cardBackgroundArgb = colorScheme.surfaceContainerLow.toArgb(),
                            headerTextArgb = colorScheme.onSurface.toArgb(),
                            selectionAccentArgb = colorScheme.primary.toArgb(),
                            selectionOverlayArgb = colorScheme.primary.copy(alpha = 0.24f).toArgb(),
                            unselectedIconArgb = colorScheme.onSurfaceVariant.toArgb(),
                            scrollerThumbArgb = colorScheme.primary.toArgb(),
                            scrollerTrackArgb = colorScheme.onSurfaceVariant.copy(alpha = 0.18f).toArgb(),
                            scrollerBubbleArgb = colorScheme.primaryContainer.toArgb(),
                            scrollerBubbleTextArgb = colorScheme.onPrimaryContainer.toArgb()
                        )
                    } else {
                        GalleryGridTheme.Classic
                    }
                }
                val gridKey = if (selectedTab == GalleryTab.PHOTON) {
                    "photon"
                } else {
                    "system:${activeSystemFilter.key}"
                }
                GalleryRecyclerGrid(
                    entries = gridEntries,
                    selectedTab = selectedTab,
                    gridKey = gridKey,
                    bottomExtraPaddingDp = if (showSystemModeSwitcher) 72 else 0,
                    viewModel = viewModel,
                    selectedPhotos = selectedPhotos,
                    processingPhotos = processingPhotos,
                    isSelectionMode = isSelectionMode,
                    isSelectionEnabled = !isBatchOperationRunning,
                    aestheticScores = if (isAestheticScoreVisible) aestheticScores else null,
                    isLoadingMore = (selectedTab == GalleryTab.SYSTEM && isSystemLoadingMore) ||
                            (selectedTab == GalleryTab.PHOTON && isPhotonLoadingMore),
                    gridTheme = gridTheme,
                    onPhotoClick = onPhotoClick,
                    onLoadMore = { scope.launch { viewModel.loadCurrentTabMore() } },
                    modifier = Modifier.fillMaxSize()
                )
            }

            AnimatedVisibility(
                visible = showSystemModeSwitcher,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
            ) {
                SystemGalleryModeSwitcher(
                    selectedMode = systemGalleryViewMode,
                    onModeSelected = { mode ->
                        viewModel.selectSystemViewMode(mode)
                    }
                )
            }
        }
    }

    var deleteExportedPref by rememberPreference(UserPreferences::deleteExported)

    if (pendingShowAestheticScores) {
        var aestheticModelSource by remember { mutableStateOf(HfModelSource.preferred(context)) }
        HfModelDownloadDialog(
            title = stringResource(R.string.aesthetic_model_title),
            description = stringResource(R.string.aesthetic_model_description),
            state = aestheticModelState,
            source = aestheticModelSource,
            onSourceChange = { aestheticModelSource = it },
            onDownload = { AestheticModelManager.download(context, aestheticModelSource) },
            onDismiss = { pendingShowAestheticScores = false }
        )
    }

    // 删除确认对话框
    if (showDeleteDialog) {
        val exportedPhotosCount = remember(selectedPhotos) {
            selectedPhotos.sumOf { photo ->
                val baseCount = photo.metadata?.exportedUris?.size ?: 0
                val sourceUri = photo.metadata?.sourceUri
                val isVideoAndCaptured = photo.isVideo &&
                        photo.metadata?.isImported != true &&
                        !sourceUri.isNullOrBlank()
                baseCount + (if (isVideoAndCaptured) 1 else 0)
            }
        }
        val selectedOnlyVideos = remember(selectedPhotos) {
            selectedPhotos.isNotEmpty() && selectedPhotos.all { it.isVideo }
        }
        var deleteExportedState by remember(showDeleteDialog) { mutableStateOf(deleteExportedPref) }

        val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
        val colorScheme = MaterialTheme.colorScheme
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.delete)) },
            text = {
                Column {
                    Text(
                        text = stringResource(R.string.delete_multiple_confirm, selectedPhotos.size)
                    )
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
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = if (isM3Style) colorScheme.primary else AccentColor,
                                        checkmarkColor = if (isM3Style) colorScheme.onPrimary else OnAccentColor,
                                        uncheckedColor = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f)
                                    )
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (selectedOnlyVideos) {
                                        stringResource(R.string.delete_exported_videos_count, exportedPhotosCount)
                                    } else {
                                        stringResource(R.string.delete_exported_photos_count, exportedPhotosCount)
                                    },
                                    color = if (isM3Style) colorScheme.onSurface else Color.White,
                                    style = if (isM3Style) MaterialTheme.typography.bodyMedium else LocalTextStyle.current.copy(fontSize = 14.sp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val finalDeleteExported = if (viewModel.selectedTab == GalleryTab.PHOTON && exportedPhotosCount > 0) deleteExportedState else true
                        if (viewModel.selectedTab == GalleryTab.PHOTON && exportedPhotosCount > 0) {
                            deleteExportedPref = deleteExportedState
                        }
                        viewModel.deleteSelectedPhotos(finalDeleteExported)
                        showDeleteDialog = false
                    }
                ) {
                    Text(
                        text = stringResource(R.string.delete),
                        color = if (isM3Style) colorScheme.error else Color.Red
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
            containerColor = if (isM3Style) colorScheme.surfaceContainerHigh else Color(0xFF2D2D2D),
            titleContentColor = if (isM3Style) colorScheme.onSurface else Color.White,
            textContentColor = if (isM3Style) colorScheme.onSurfaceVariant else Color.White
        )
    }
}

@Composable
private fun M3GallerySelectionAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color,
    loading: Boolean = false,
    onClick: () -> Unit
) {
    val contentColor = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                color = contentColor,
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryTabRow(
    selectedTab: GalleryTab,
    onTabSelected: (GalleryTab) -> Unit
) {
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    if (isM3Style) {
        val colorScheme = MaterialTheme.colorScheme
        val tabs = listOf(
            GalleryTab.PHOTON to stringResource(R.string.gallery_photon),
            GalleryTab.SYSTEM to stringResource(R.string.gallery_system)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                tabs.forEachIndexed { index, (tab, title) ->
                    SegmentedButton(
                        selected = selectedTab == tab,
                        onClick = { onTabSelected(tab) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = colorScheme.secondaryContainer,
                            activeContentColor = colorScheme.onSecondaryContainer,
                            inactiveContainerColor = colorScheme.surfaceContainerLow,
                            inactiveContentColor = colorScheme.onSurfaceVariant,
                            activeBorderColor = colorScheme.outlineVariant,
                            inactiveBorderColor = colorScheme.outlineVariant
                        )
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
        return
    }

    val selectedTabIndex = selectedTab.ordinal
    SecondaryTabRow(
        selectedTabIndex = selectedTabIndex,
        containerColor = Color(0xFF151515),
        contentColor = Color.White,
        indicator = {
            TabRowDefaults.SecondaryIndicator(
                modifier = Modifier.tabIndicatorOffset(selectedTabIndex),
                color = AccentColor
            )
        }
    ) {
        Tab(
            selected = selectedTab == GalleryTab.PHOTON,
            onClick = { onTabSelected(GalleryTab.PHOTON) },
            text = { Text(stringResource(R.string.gallery_photon)) }
        )
        Tab(
            selected = selectedTab == GalleryTab.SYSTEM,
            onClick = { onTabSelected(GalleryTab.SYSTEM) },
            text = { Text(stringResource(R.string.gallery_system)) }
        )
    }
}

private data class GalleryGridTheme(
    val isM3: Boolean,
    val cardBackgroundArgb: Int,
    val headerTextArgb: Int,
    val selectionAccentArgb: Int,
    val selectionOverlayArgb: Int,
    val unselectedIconArgb: Int,
    val scrollerThumbArgb: Int,
    val scrollerTrackArgb: Int,
    val scrollerBubbleArgb: Int,
    val scrollerBubbleTextArgb: Int
) {
    companion object {
        val Classic = GalleryGridTheme(
            isM3 = false,
            cardBackgroundArgb = 0xFF1A1A1A.toInt(),
            headerTextArgb = 0xE6FFFFFF.toInt(),
            selectionAccentArgb = 0xFFFF6B35.toInt(),
            selectionOverlayArgb = 0x4DFF6B35.toInt(),
            unselectedIconArgb = 0xB3FFFFFF.toInt(),
            scrollerThumbArgb = 0xE6FF5722.toInt(),
            scrollerTrackArgb = 0x29FFFFFF.toInt(),
            scrollerBubbleArgb = android.graphics.Color.WHITE,
            scrollerBubbleTextArgb = android.graphics.Color.BLACK
        )
    }
}

@Composable
private fun GalleryRecyclerGrid(
    entries: List<GalleryGridEntry>,
    selectedTab: GalleryTab,
    gridKey: String,
    bottomExtraPaddingDp: Int,
    viewModel: GalleryViewModel,
    selectedPhotos: List<MediaData>,
    processingPhotos: Map<String, ProcessingPhoto>,
    isSelectionMode: Boolean,
    isSelectionEnabled: Boolean,
    aestheticScores: Map<String, Float>?,
    isLoadingMore: Boolean,
    gridTheme: GalleryGridTheme,
    onPhotoClick: (GalleryTab, Int) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedPhotoIds = selectedPhotos.map { it.id }.toSet()
    val adapter = remember {
        GalleryRecyclerAdapter()
    }

    // Preserve scroll state for each tab / album separately
    val scrollStates = remember { mutableMapOf<String, Parcelable>() }
    val currentScrollState = scrollStates[gridKey]

    key(gridKey) {
        val activeGridKey = gridKey
        val rvHolder = remember { arrayOfNulls<RecyclerView>(1) }
        DisposableEffect(Unit) {
            onDispose {
                val state = rvHolder[0]?.layoutManager?.onSaveInstanceState()
                if (state != null) {
                    scrollStates[activeGridKey] = state
                }
            }
        }

        AndroidView(
            modifier = modifier,
            factory = { context ->
                val container = FrameLayout(context)
                val density = context.resources.displayMetrics.density
                val spacingPx = (4f * density).toInt().coerceAtLeast(1)
                val bottomPaddingPx = spacingPx / 2 + (bottomExtraPaddingDp * density).toInt()
                val recyclerView = RecyclerView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    layoutManager = StaggeredGridLayoutManager(3, RecyclerView.VERTICAL).apply {
                        gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
                        // Restore state for this specific tab / album
                        currentScrollState?.let { onRestoreInstanceState(it) }
                    }
                    setPadding(spacingPx / 2, spacingPx / 2, spacingPx / 2, bottomPaddingPx)
                    clipToPadding = false
                    overScrollMode = RecyclerView.OVER_SCROLL_NEVER
                    isVerticalScrollBarEnabled = false
                    itemAnimator = null
                    setHasFixedSize(false)
                    addItemDecoration(GalleryGridSpacingDecoration(spacingPx))
                    this.adapter = adapter
                    rvHolder[0] = this

                    // Save state when scrolling stops
                    addOnScrollListener(object : RecyclerView.OnScrollListener() {
                        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                                layoutManager?.onSaveInstanceState()?.let { state ->
                                    scrollStates[activeGridKey] = state
                                }
                            }
                        }
                    })
                }
                container.addView(recyclerView)

                val fastScroller = GalleryFastScrollerView(context, recyclerView).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                container.addView(fastScroller)

                container
            },
            update = { container ->
                val recyclerView = container.getChildAt(0) as RecyclerView
                val fastScroller = container.getChildAt(1) as GalleryFastScrollerView
                val density = container.resources.displayMetrics.density
                val spacingPx = (4f * density).toInt().coerceAtLeast(1)
                val bottomPaddingPx = spacingPx / 2 + (bottomExtraPaddingDp * density).toInt()
                if (recyclerView.paddingBottom != bottomPaddingPx) {
                    recyclerView.setPadding(spacingPx / 2, spacingPx / 2, spacingPx / 2, bottomPaddingPx)
                }
                val spanCount = 3 // Keep 3 columns as requested
                val layoutManager = recyclerView.layoutManager as? StaggeredGridLayoutManager
                if (layoutManager != null && layoutManager.spanCount != spanCount) {
                    layoutManager.spanCount = spanCount
                }

                fastScroller.onScrollEnd = {
                    recyclerView.layoutManager?.onSaveInstanceState()?.let { state ->
                        scrollStates[activeGridKey] = state
                    }
                }

                adapter.bindState(
                    entries = entries,
                    selectedTab = selectedTab,
                    viewModel = viewModel,
                    selectedPhotoIds = selectedPhotoIds,
                    processingPhotos = processingPhotos,
                    isSelectionMode = isSelectionMode,
                    isSelectionEnabled = isSelectionEnabled,
                    aestheticScores = aestheticScores,
                    isLoadingMore = isLoadingMore,
                    gridTheme = gridTheme,
                    isLandscape = OrientationObserver.isUiLandscape,
                    rotationDegrees = OrientationObserver.uiRotationDegrees,
                    onPhotoClick = { tab, index ->
                        recyclerView.layoutManager?.onSaveInstanceState()?.let { state ->
                            scrollStates[activeGridKey] = state
                        }
                        onPhotoClick(tab, index)
                    },
                    onLoadMore = onLoadMore
                )
                if (recyclerView.adapter == null) {
                    recyclerView.adapter = adapter
                }
                // Ensure layout is recalculated if entries changed to prevent gaps
                (recyclerView.layoutManager as? StaggeredGridLayoutManager)?.invalidateSpanAssignments()

                fastScroller.applyTheme(gridTheme)
                fastScroller.setEntries(entries)

                // 详情页传回照片 ID；日期标题和全宽照片使网格位置不同于照片索引。
                val scrollTarget = viewModel.galleryScrollTarget
                if (layoutManager != null && scrollTarget?.tab == selectedTab) {
                    val targetPosition = entries.indexOfFirst {
                        it is GalleryGridEntry.Photo && it.photo.id == scrollTarget.photoId
                    }
                    if (targetPosition >= 0) {
                        layoutManager.scrollToPositionWithOffset(targetPosition, 0)
                        PLog.d("GalleryScreen", "Located ${scrollTarget.photoId} at grid position $targetPosition")
                        viewModel.consumeGalleryScrollTarget(scrollTarget)
                    }
                }
            }
        )
    }
}

private class GalleryFastScrollerView(
    context: Context,
    private val recyclerView: RecyclerView
) : View(context) {
    var onScrollEnd: (() -> Unit)? = null
    private val density = context.resources.displayMetrics.density
    private val thumbWidth = (4 * density).toInt()
    private val thumbHeight = (56 * density).toInt()
    private val trackWidth = (6 * density).toInt()
    private val touchAreaWidth = (24 * density).toInt()
    private val bubbleMargin = (48 * density).toInt()

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FF5722.toInt() // Selection overlay annotation
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x29FFFFFF.toInt() // White with 0.16 alpha
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        textSize = 13 * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    fun applyTheme(theme: GalleryGridTheme) {
        if (thumbPaint.color != theme.scrollerThumbArgb ||
            trackPaint.color != theme.scrollerTrackArgb ||
            bubblePaint.color != theme.scrollerBubbleArgb ||
            textPaint.color != theme.scrollerBubbleTextArgb
        ) {
            thumbPaint.color = theme.scrollerThumbArgb
            trackPaint.color = theme.scrollerTrackArgb
            bubblePaint.color = theme.scrollerBubbleArgb
            textPaint.color = theme.scrollerBubbleTextArgb
            invalidate()
        }
    }

    private var entries: List<GalleryGridEntry> = emptyList()
    private var isDragging = false
    private var lastTouchY = 0f
    private var thumbAlpha = 0f
    private var dragLabel: String? = null

    private val hideRunnable = Runnable {
        animateThumb(0f)
    }

    init {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (!isDragging) {
                    showThumb()
                    invalidate()
                }
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE && !isDragging) {
                    postDelayed(hideRunnable, 900)
                } else {
                    removeCallbacks(hideRunnable)
                    showThumb()
                }
            }
        })
    }

    fun setEntries(entries: List<GalleryGridEntry>) {
        this.entries = entries
        invalidate()
    }

    private fun showThumb() {
        removeCallbacks(hideRunnable)
        if (thumbAlpha < 1f) {
            animateThumb(1f)
        }
    }

    private fun animateThumb(targetAlpha: Float) {
        animate().alpha(targetAlpha).setDuration(180).start()
        thumbAlpha = targetAlpha
    }

    override fun onDraw(canvas: Canvas) {
        if (entries.isEmpty() || thumbAlpha == 0f && !isDragging) return

        val range = recyclerView.computeVerticalScrollRange()
        val extent = recyclerView.computeVerticalScrollExtent()
        val offset = recyclerView.computeVerticalScrollOffset()

        if (range <= extent) return

        val usableHeight = height - thumbHeight
        val progress = offset.toFloat() / (range - extent).toFloat()
        val thumbTop = (progress * usableHeight).coerceIn(0f, usableHeight.toFloat())

        // Draw track
        val trackLeft = width - trackWidth.toFloat()
        canvas.drawRoundRect(trackLeft, 0f, width.toFloat(), height.toFloat(), 999f, 999f, trackPaint)

        // Draw thumb
        val thumbLeft = width - thumbWidth.toFloat() - (1 * density)
        canvas.drawRoundRect(thumbLeft, thumbTop, width.toFloat() - (1 * density), thumbTop + thumbHeight, 999f, 999f, thumbPaint)

        // Draw bubble
        if (isDragging && dragLabel != null) {
            val label = dragLabel!!
            val textBounds = Rect()
            textPaint.getTextBounds(label, 0, label.length, textBounds)
            val bubblePaddingH = 16 * density
            val bubblePaddingV = 10 * density
            val bubbleWidth = textBounds.width() + bubblePaddingH * 2
            val bubbleHeight = textBounds.height() + bubblePaddingV * 2
            val bubbleRight = width - bubbleMargin.toFloat()
            val bubbleLeft = bubbleRight - bubbleWidth
            val bubbleCenterY = thumbTop + thumbHeight / 2f
            val bubbleTop = (bubbleCenterY - bubbleHeight / 2f).coerceIn(0f, height - bubbleHeight)
            val bubbleBottom = bubbleTop + bubbleHeight

            canvas.drawRoundRect(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom, 999f, 999f, bubblePaint)
            canvas.drawText(label, bubbleLeft + bubbleWidth / 2f, bubbleTop + bubblePaddingV + textBounds.height(), textPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y

        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (x < width - touchAreaWidth) return false
                isDragging = true
                showThumb()
                scrollTo(y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    scrollTo(y)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    dragLabel = null
                    onScrollEnd?.invoke()
                    postDelayed(hideRunnable, 900)
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun scrollTo(y: Float) {
        val usableHeight = height - thumbHeight
        val progress = ((y - thumbHeight / 2f) / usableHeight).coerceIn(0f, 1f)
        val itemCount = recyclerView.adapter?.itemCount ?: 0
        if (itemCount > 0) {
            val targetPos = (progress * (itemCount - 1)).toInt()
            recyclerView.scrollToPosition(targetPos)
            dragLabel = entries.getOrNull(targetPos)?.toFastScrollDateLabel(context)
            invalidate()
        }
    }

    private fun GalleryGridEntry.toFastScrollDateLabel(context: Context): String {
        return when (this) {
            is GalleryGridEntry.Header -> title
            is GalleryGridEntry.Photo -> {
                val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                sdf.format(java.util.Date(photo.dateAdded))
            }
        }
    }
}

private class GalleryGridSpacingDecoration(
    private val spacingPx: Int
) : RecyclerView.ItemDecoration() {
    private val halfSpacingPx = spacingPx / 2

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State
    ) {
        outRect.set(halfSpacingPx, halfSpacingPx, halfSpacingPx, halfSpacingPx)
    }
}

private class GalleryRecyclerAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var entries: List<GalleryGridEntry> = emptyList()
    private var selectedTab: GalleryTab = GalleryTab.PHOTON
    private var viewModel: GalleryViewModel? = null
    private var selectedPhotoIds: Set<String> = emptySet()
    private var processingPhotos: Map<String, ProcessingPhoto> = emptyMap()
    private var thumbnailRefreshKeys: Map<String, Long> = emptyMap()
    private var isSelectionMode: Boolean = false
    private var isSelectionEnabled: Boolean = true
    private var aestheticScores: Map<String, Float>? = null
    private var isLoadingMore: Boolean = false
    private var gridTheme: GalleryGridTheme = GalleryGridTheme.Classic
    private var isLandscape: Boolean = false
    private var rotationDegrees: Float = 0f
    private var onPhotoClick: (GalleryTab, Int) -> Unit = { _, _ -> }
    private var onLoadMore: () -> Unit = {}

    init {
        setHasStableIds(true)
    }

    fun bindState(
        entries: List<GalleryGridEntry>,
        selectedTab: GalleryTab,
        viewModel: GalleryViewModel,
        selectedPhotoIds: Set<String>,
        processingPhotos: Map<String, ProcessingPhoto>,
        isSelectionMode: Boolean,
        isSelectionEnabled: Boolean,
        aestheticScores: Map<String, Float>?,
        isLoadingMore: Boolean,
        gridTheme: GalleryGridTheme,
        isLandscape: Boolean,
        rotationDegrees: Float,
        onPhotoClick: (GalleryTab, Int) -> Unit,
        onLoadMore: () -> Unit
    ) {
        val oldEntries = this.entries
        val oldLoadingMore = this.isLoadingMore
        val oldSelectedPhotoIds = this.selectedPhotoIds
        val oldProcessingPhotos = this.processingPhotos
        val oldThumbnailRefreshKeys = this.thumbnailRefreshKeys
        val oldIsSelectionMode = this.isSelectionMode
        val oldIsSelectionEnabled = this.isSelectionEnabled
        val oldAestheticScores = this.aestheticScores
        val oldGridTheme = this.gridTheme
        val oldIsLandscape = this.isLandscape
        val oldRotationDegrees = this.rotationDegrees

        this.entries = entries
        this.selectedTab = selectedTab
        this.viewModel = viewModel
        this.selectedPhotoIds = selectedPhotoIds
        this.processingPhotos = processingPhotos
        // The final thumbnail can replace the placeholder while the capture remains read-only.
        val thumbnailRefreshKeys = viewModel.photoRefreshKeys.toMap()
        this.thumbnailRefreshKeys = thumbnailRefreshKeys
        this.isSelectionMode = isSelectionMode
        this.isSelectionEnabled = isSelectionEnabled
        this.aestheticScores = aestheticScores
        this.isLoadingMore = isLoadingMore
        this.gridTheme = gridTheme
        this.isLandscape = isLandscape
        this.rotationDegrees = rotationDegrees
        this.onPhotoClick = onPhotoClick
        this.onLoadMore = onLoadMore

        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldEntries.size + if (oldLoadingMore) 1 else 0
            override fun getNewListSize(): Int = entries.size + if (isLoadingMore) 1 else 0

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldIsLoading = oldItemPosition >= oldEntries.size
                val newIsLoading = newItemPosition >= entries.size
                if (oldIsLoading && newIsLoading) return true
                if (oldIsLoading || newIsLoading) return false

                val oldEntry = oldEntries[oldItemPosition]
                val newEntry = entries[newItemPosition]
                return when {
                    oldEntry is GalleryGridEntry.Header && newEntry is GalleryGridEntry.Header -> oldEntry.key == newEntry.key
                    oldEntry is GalleryGridEntry.Photo && newEntry is GalleryGridEntry.Photo -> oldEntry.photo.id == newEntry.photo.id
                    else -> false
                }
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (oldItemPosition >= oldEntries.size || newItemPosition >= entries.size) return true

                val oldEntry = oldEntries[oldItemPosition]
                val newEntry = entries[newItemPosition]

                // If anything about the UI state changed, we should rebind
                if (oldIsSelectionMode != isSelectionMode || oldIsLandscape != isLandscape || oldRotationDegrees != rotationDegrees || oldGridTheme != gridTheme) return false

                return when {
                    oldEntry is GalleryGridEntry.Header && newEntry is GalleryGridEntry.Header ->
                        oldEntry == newEntry && oldIsSelectionEnabled == isSelectionEnabled &&
                            oldSelectedPhotoIds == selectedPhotoIds &&
                            oldProcessingPhotos.keys == processingPhotos.keys
                    oldEntry is GalleryGridEntry.Photo && newEntry is GalleryGridEntry.Photo -> {
                        val id = oldEntry.photo.id
                        val wasSelected = id in oldSelectedPhotoIds
                        val isSelected = id in selectedPhotoIds
                        val scoreKey = viewModel.aestheticScoreKey(newEntry.photo)
                        wasSelected == isSelected && oldEntry.photo == newEntry.photo &&
                            oldProcessingPhotos[id] == processingPhotos[id] &&
                            (processingPhotos[id]?.isDisplayReady != true ||
                                oldThumbnailRefreshKeys[id] == thumbnailRefreshKeys[id]) &&
                            (oldAestheticScores == null) == (aestheticScores == null) &&
                            oldAestheticScores?.get(scoreKey) == aestheticScores?.get(scoreKey)
                    }

                    else -> false
                }
            }
        })
        diffResult.dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = entries.size + if (isLoadingMore) 1 else 0

    override fun getItemId(position: Int): Long {
        if (position >= entries.size) return "loading_more".hashCode().toLong()
        return when (val entry = entries[position]) {
            is GalleryGridEntry.Header -> entry.key.hashCode().toLong()
            is GalleryGridEntry.Photo -> entry.photo.id.hashCode().toLong()
        }
    }

    override fun getItemViewType(position: Int): Int {
        if (position >= entries.size) return VIEW_TYPE_LOADING
        return when (entries[position]) {
            is GalleryGridEntry.Header -> VIEW_TYPE_HEADER
            is GalleryGridEntry.Photo -> VIEW_TYPE_PHOTO
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.item_gallery_header, parent, false)
            )

            VIEW_TYPE_LOADING -> LoadingHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.item_gallery_loading, parent, false)
            )

            else -> PhotoHolder(GalleryPhotoItemView(parent.context))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val params = (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)
            ?: StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        params.isFullSpan = position >= entries.size || entries[position].isFullSpan()
        holder.itemView.layoutParams = params

        if (position >= entries.size) {
            return
        }

        when (val entry = entries[position]) {
            is GalleryGridEntry.Header -> {
                val selectable = entry.photos.filterNot { it.id in processingPhotos }
                (holder as HeaderHolder).bind(
                    title = entry.title,
                    isSelectionMode = isSelectionMode,
                    isEnabled = isSelectionEnabled && selectable.isNotEmpty(),
                    isChecked = selectable.isNotEmpty() && selectable.all { it.id in selectedPhotoIds },
                    gridTheme = gridTheme,
                    onClick = { viewModel?.togglePhotoGroupSelection(entry.photos) }
                )
            }

            is GalleryGridEntry.Photo -> {
                val photo = entry.photo
                val model = viewModel ?: return
                if (position == entries.lastIndex) {
                    onLoadMore()
                }
                (holder as PhotoHolder).bind(
                    photo = photo,
                    processingPhoto = processingPhotos[photo.id],
                    viewModel = model,
                    isSelected = photo.id in selectedPhotoIds,
                    isSelectionMode = isSelectionMode,
                    aestheticScores = aestheticScores,
                    gridTheme = gridTheme,
                    isLandscape = isLandscape,
                    rotationDegrees = rotationDegrees,
                    scope = scope,
                    onClick = {
                        if (isSelectionMode) {
                            if (photo.id !in processingPhotos) model.togglePhotoSelection(photo)
                        } else {
                            model.setCurrentPhoto(entry.index)
                            onPhotoClick(selectedTab, entry.index)
                        }
                    },
                    onLongClick = {
                        if (photo.id !in processingPhotos) {
                            if (!isSelectionMode) {
                                model.enterSelectionMode()
                            }
                            model.togglePhotoSelection(photo)
                        }
                    }
                )
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is PhotoHolder) {
            holder.recycle()
        }
        super.onViewRecycled(holder)
    }

    private fun GalleryGridEntry.isFullSpan(): Boolean =
        this is GalleryGridEntry.Header ||
                (this is GalleryGridEntry.Photo && photo.shouldUseFullLineSpan())

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val titleView = view.findViewById<TextView>(R.id.gallery_header_title)
        private val selection = view.findViewById<CheckBox>(R.id.gallery_header_selection)

        fun bind(
            title: String,
            isSelectionMode: Boolean,
            isEnabled: Boolean,
            isChecked: Boolean,
            gridTheme: GalleryGridTheme,
            onClick: () -> Unit
        ) {
            titleView.text = title
            titleView.setTextColor(gridTheme.headerTextArgb)
            selection.contentDescription = title
            selection.visibility = if (isSelectionMode) View.VISIBLE else View.GONE
            selection.isEnabled = isEnabled
            selection.alpha = if (isEnabled) 1f else 0.38f
            selection.isChecked = isChecked
            selection.setButtonDrawable(
                if (isChecked) R.drawable.ic_gallery_check_circle else R.drawable.ic_gallery_radio_unchecked
            )
            selection.buttonTintList = if (gridTheme.isM3) {
                ColorStateList.valueOf(if (isChecked) gridTheme.selectionAccentArgb else gridTheme.unselectedIconArgb)
            } else {
                null
            }
            selection.setOnClickListener { onClick() }
        }
    }
    private class LoadingHolder(view: View) : RecyclerView.ViewHolder(view)
    private class PhotoHolder(
        private val view: GalleryPhotoItemView
    ) : RecyclerView.ViewHolder(view) {
        private var job: Job? = null
        private var processingPhotoId: String? = null
        // The photo queued for aesthetic scoring by this cell, with the view model that queued it.
        private var scoringRequest: Pair<MediaData, GalleryViewModel>? = null

        fun bind(
            photo: MediaData,
            processingPhoto: ProcessingPhoto?,
            viewModel: GalleryViewModel,
            isSelected: Boolean,
            isSelectionMode: Boolean,
            aestheticScores: Map<String, Float>?,
            gridTheme: GalleryGridTheme,
            isLandscape: Boolean,
            rotationDegrees: Float,
            scope: CoroutineScope,
            onClick: () -> Unit,
            onLongClick: () -> Unit
        ) {
            job?.cancel()
            cancelScoring()
            if (processingPhoto == null && processingPhotoId == photo.id) {
                viewModel.invalidatePreviewCache(photo.id)
            }
            processingPhotoId = processingPhoto?.photo?.id
            val previewPlaceholder = processingPhoto?.takeUnless { it.isDisplayReady }
            view.bindStatic(
                photo = photo,
                viewModel = viewModel,
                isSelected = isSelected,
                isSelectionMode = isSelectionMode && processingPhoto == null,
                gridTheme = gridTheme,
                isLandscape = isLandscape,
                rotationDegrees = rotationDegrees,
                processingPhoto = processingPhoto,
                onClick = onClick,
                onLongClick = onLongClick
            )
            view.bindProcessingPreview(previewPlaceholder)
            val isScored = aestheticScores != null && photo.isImage && processingPhoto == null
            view.bindAestheticScore(
                if (isScored) aestheticScores?.get(viewModel.aestheticScoreKey(photo)) else null
            )
            if (isScored) {
                viewModel.requestAestheticScore(photo)
                scoringRequest = photo to viewModel
            }
            if (previewPlaceholder == null) {
                view.bindThumbnail(photo.id, processingPhoto?.thumbnail)
                job = scope.launch {
                    val bitmap = viewModel.getGridThumbnailBitmap(photo)
                    view.bindThumbnail(photo.id, bitmap)
                }
            }
        }

        private fun cancelScoring() {
            scoringRequest?.let { (photo, viewModel) -> viewModel.cancelAestheticScore(photo) }
            scoringRequest = null
        }

        fun recycle() {
            job?.cancel()
            job = null
            cancelScoring()
            processingPhotoId = null
            view.clearThumbnail()
        }
    }

    private companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_PHOTO = 1
        const val VIEW_TYPE_LOADING = 2
    }
}

private fun MediaData.shouldUseFullLineSpan(): Boolean {
    if (!isImage) return false
    val width = width.takeIf { it > 0 } ?: return false
    val height = height.takeIf { it > 0 } ?: return false
    return width.toFloat() / height.toFloat() >= 2.2f
}

private class GalleryPhotoItemView(context: Context) : FrameLayout(context) {
    private val contentLayer: FrameLayout
    private val imageView: ImageView
    private val selectionOverlay: View
    private val selectionIcon: ImageView
    private val videoBadge: LinearLayout
    private val videoDuration: TextView
    private val motionIcon: ImageView
    private val burstIcon: ImageView
    private val rawBadge: TextView
    private val importedBadge: TextView
    private val relatedBadge: View
    private val scoreBadge: TextView
    private var aspectRatio: Float = 1f
    private var boundPhotoId: String? = null
    private val processingShimmer = ProcessingPhotoShimmerView(context)

    init {
        LayoutInflater.from(context).inflate(R.layout.item_gallery_photo, this, true)
        clipToOutline = true
        background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_gallery_photo_item)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        contentLayer = findViewById(R.id.gallery_photo_content)
        imageView = findViewById(R.id.gallery_photo_image)
        selectionOverlay = findViewById(R.id.gallery_photo_selection_overlay)
        selectionIcon = findViewById(R.id.gallery_photo_selection_icon)
        videoBadge = findViewById(R.id.gallery_photo_video_badge)
        videoDuration = findViewById(R.id.gallery_photo_video_duration)
        motionIcon = findViewById(R.id.gallery_photo_motion_icon)
        burstIcon = findViewById(R.id.gallery_photo_burst_icon)
        rawBadge = findViewById(R.id.gallery_photo_raw_badge)
        importedBadge = findViewById(R.id.gallery_photo_imported_badge)
        relatedBadge = findViewById(R.id.gallery_photo_related_badge)
        scoreBadge = findViewById(R.id.gallery_photo_score_badge)
        contentLayer.addView(processingShimmer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        processingShimmer.visibility = GONE
        clipChildren = false
        clipToPadding = false
    }

    private var appliedTheme: GalleryGridTheme? = null

    private fun applyGridTheme(theme: GalleryGridTheme) {
        if (appliedTheme == theme) return
        appliedTheme = theme
        if (theme.isM3) {
            val radiusPx = 12f * resources.displayMetrics.density
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(theme.cardBackgroundArgb)
            }
            selectionOverlay.setBackgroundColor(theme.selectionOverlayArgb)
        } else {
            background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.bg_gallery_photo_item)
            selectionOverlay.setBackgroundColor(0x4DFF6B35)
        }
    }

    fun bindStatic(
        photo: MediaData,
        viewModel: GalleryViewModel,
        isSelected: Boolean,
        isSelectionMode: Boolean,
        gridTheme: GalleryGridTheme,
        isLandscape: Boolean,
        rotationDegrees: Float,
        processingPhoto: ProcessingPhoto?,
        onClick: () -> Unit,
        onLongClick: () -> Unit
    ) {
        applyGridTheme(gridTheme)
        boundPhotoId = photo.id
        aspectRatio = photo.galleryAspectRatio(isLandscape)
        imageView.dispose()
        imageView.setImageDrawable(null)
        selectionOverlay.visibility = if (isSelectionMode && isSelected) VISIBLE else GONE
        selectionIcon.visibility = if (isSelectionMode) VISIBLE else GONE
        selectionIcon.setImageResource(
            if (isSelected) R.drawable.ic_gallery_check_circle else R.drawable.ic_gallery_radio_unchecked
        )
        selectionIcon.imageTintList = if (gridTheme.isM3) {
            ColorStateList.valueOf(if (isSelected) gridTheme.selectionAccentArgb else gridTheme.unselectedIconArgb)
        } else {
            null
        }

        videoBadge.visibility = if (photo.isVideo) VISIBLE else GONE
        videoDuration.text = photo.getFormattedDuration()
        motionIcon.visibility = if (photo.isMotionPhoto) VISIBLE else GONE
        burstIcon.visibility = if (photo.isBurstPhoto) VISIBLE else GONE
        val isRawPhoto = if (processingPhoto != null) {
            processingPhoto.isDisplayReady && processingPhoto.isRawSource
        } else {
            when (viewModel.selectedTab) {
                GalleryTab.PHOTON -> viewModel.isRawInGallery(photo.id)
                GalleryTab.SYSTEM -> photo.isSystemRawImage()
            }
        }
        rawBadge.visibility = if (photo.isImage && isRawPhoto) VISIBLE else GONE
        rawBadge.text = context.getString(R.string.gallery_raw_badge)
        importedBadge.visibility =
            if (viewModel.selectedTab == GalleryTab.PHOTON && photo.sourceUri != null) VISIBLE else GONE
        importedBadge.text = context.getString(R.string.imported)
        relatedBadge.visibility =
            if (viewModel.selectedTab == GalleryTab.SYSTEM && photo.relatedPhoto != null) VISIBLE else GONE

        setOnClickListener { onClick() }
        setOnLongClickListener {
            onLongClick()
            true
        }

        val targetDegrees = if (rotationDegrees != 0f) rotationDegrees - 180f else 0f
        if (contentLayer.rotation != targetDegrees) {
            contentLayer.animate()
                .rotation(targetDegrees)
                .setDuration(300)
                .start()
        }
        requestLayout()
    }

    fun bindThumbnail(photoId: String, bitmap: Bitmap?) {
        if (boundPhotoId != photoId || bitmap == null || bitmap.isRecycled) return
        val bitmapAspectRatio = bitmap.galleryBitmapAspectRatio()
        if (abs(aspectRatio - bitmapAspectRatio) > 0.01f) {
            aspectRatio = bitmapAspectRatio
            requestLayout()
        }
        imageView.setImageBitmap(bitmap)
    }

    /** Shows [score] tinted by its tier; hidden when null. */
    fun bindAestheticScore(score: Float?) {
        if (score == null) {
            scoreBadge.visibility = GONE
            return
        }
        scoreBadge.text = formatAestheticScore(score)
        scoreBadge.setTextColor(AestheticTier.of(score).argb)
        scoreBadge.contentDescription = context.getString(R.string.gallery_aesthetic_score) + " " + scoreBadge.text
        scoreBadge.visibility = VISIBLE
    }

    fun bindProcessingPreview(processingPhoto: ProcessingPhoto?) {
        processingShimmer.visibility = if (processingPhoto == null) GONE else VISIBLE
        processingShimmer.contentDescription = if (processingPhoto == null) null
            else context.getString(R.string.gallery_photo_processing)
        if (processingPhoto == null) return
        val thumbnail = processingPhoto.thumbnail?.takeUnless { it.isRecycled }
        if (thumbnail != null) {
            bindThumbnail(processingPhoto.photo.id, thumbnail)
        } else {
            imageView.load(processingPhoto.photo.thumbnailUri)
        }
        processingShimmer.invalidate()
    }

    fun clearThumbnail() {
        boundPhotoId = null
        processingShimmer.visibility = GONE
        imageView.dispose()
        imageView.setImageDrawable(null)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val height = (width / aspectRatio.coerceAtLeast(0.1f)).toInt().coerceAtLeast(1)

        setMeasuredDimension(width, height)

        val isRotated = OrientationObserver.isUiLandscape
        val childWidth: Int
        val childHeight: Int

        if (isRotated) {
            childWidth = height
            childHeight = width
        } else {
            childWidth = width
            childHeight = height
        }

        val childWidthSpec = MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY)

        // Measure contentLayer and other potential children
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) {
                child.measure(childWidthSpec, childHeightSpec)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != GONE) {
                val childWidth = child.measuredWidth
                val childHeight = child.measuredHeight
                val childLeft = (width - childWidth) / 2
                val childTop = (height - childHeight) / 2
                child.layout(childLeft, childTop, childLeft + childWidth, childTop + childHeight)
            }
        }
    }
}

private fun Bitmap.galleryBitmapAspectRatio(): Float {
    val resolvedWidth = width.takeIf { it > 0 } ?: return 1f
    val resolvedHeight = height.takeIf { it > 0 } ?: return 1f
    return if (OrientationObserver.isUiLandscape) {
        resolvedHeight.toFloat() / resolvedWidth.toFloat()
    } else {
        resolvedWidth.toFloat() / resolvedHeight.toFloat()
    }
}

private fun MediaData.isSystemRawImage(): Boolean {
    if (!isImage) return false
    if (GalleryRawSource.isImportable(displayName, mimeType)) return true
    return displayName.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .let { extension ->
            extension in setOf("cr2", "nrw", "orf", "pef", "raf", "srw")
        }
}

private fun MediaData.galleryAspectRatio(isLandscape: Boolean): Float {
    val rawWidth = if (isVideo) {
        width
    } else {
        width
    }
    val rawHeight = if (isVideo) {
        height
    } else {
        height
    }
    val rotationDegrees = if (isVideo) metadata?.rotationDegrees ?: 0 else 0
    val shouldSwapDimensions = rotationDegrees == 90 || rotationDegrees == 270
    val resolvedWidth = if (shouldSwapDimensions) rawHeight else rawWidth
    val resolvedHeight = if (shouldSwapDimensions) rawWidth else rawHeight
    return if (resolvedWidth > 0 && resolvedHeight > 0) {
        if (isLandscape) {
            resolvedHeight.toFloat() / resolvedWidth.toFloat()
        } else {
            resolvedWidth.toFloat() / resolvedHeight.toFloat()
        }
    } else {
        1f
    }
}
