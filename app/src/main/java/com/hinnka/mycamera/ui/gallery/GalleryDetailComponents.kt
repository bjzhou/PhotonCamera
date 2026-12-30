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

@Composable
internal fun HdrStrengthPanel(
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

internal data class GalleryMoreAction(
    val text: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val iconText: String? = null,
    val enabled: Boolean = true,
    val contentColor: Color = GalleryToolbarContent,
    val isLoading: Boolean = false
)

@Composable
internal fun GalleryBottomActionBar(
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
internal fun GalleryCircleActionButton(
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
internal fun GalleryGroupedActionButton(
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
internal fun GalleryMoreActionCard(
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
internal fun InfoRow(label: String, value: String) {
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

internal data class ExportedFileInfo(
    val displayName: String? = null,
    val formattedSize: String? = null,
)

internal fun resolveExportedFileInfo(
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

internal fun formatExportedFileSize(sizeBytes: Long): String {
    return when {
        sizeBytes < 1024L -> "$sizeBytes B"
        sizeBytes < 1024L * 1024L -> "${sizeBytes / 1024L} KB"
        else -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
    }
}

internal fun Context.findActivity(): Activity? {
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
internal fun VideoDetailPlayer(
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
internal fun GalleryDetailImage(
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
