package com.hinnka.mycamera.ui.gallery

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.SystemAlbumItem
import com.hinnka.mycamera.gallery.SystemGalleryCatalog
import com.hinnka.mycamera.gallery.SystemGalleryFilter
import com.hinnka.mycamera.gallery.SystemGalleryViewMode
import com.hinnka.mycamera.gallery.SystemMediaKind
import com.hinnka.mycamera.gallery.SystemMediaTypeItem
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.viewmodel.GalleryViewModel

private const val DEFAULT_VISIBLE_OTHER_ALBUMS = 9

@Composable
fun systemGalleryFilterTitle(filter: SystemGalleryFilter): String {
    return when (filter) {
        SystemGalleryFilter.All -> stringResource(R.string.gallery_album_all)
        SystemGalleryFilter.Camera -> stringResource(R.string.gallery_album_camera)
        SystemGalleryFilter.Screenshots -> stringResource(R.string.gallery_album_screenshots)
        is SystemGalleryFilter.Album -> filter.displayName
        is SystemGalleryFilter.MediaKind -> systemMediaKindTitle(filter.kind)
    }
}

@Composable
private fun systemMediaKindTitle(kind: SystemMediaKind): String {
    return when (kind) {
        SystemMediaKind.VIDEO -> stringResource(R.string.gallery_type_video)
        SystemMediaKind.RAW -> stringResource(R.string.gallery_type_raw)
        SystemMediaKind.HEIC -> stringResource(R.string.gallery_type_heic)
        SystemMediaKind.JPEG -> stringResource(R.string.gallery_type_jpeg)
        SystemMediaKind.PNG -> stringResource(R.string.gallery_type_png)
        SystemMediaKind.WEBP -> stringResource(R.string.gallery_type_webp)
        SystemMediaKind.GIF -> stringResource(R.string.gallery_type_gif)
    }
}

@Composable
fun SystemAlbumsBrowser(
    catalog: SystemGalleryCatalog,
    viewModel: GalleryViewModel,
    bottomContentPadding: Dp,
    onFilterClick: (SystemGalleryFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val primaryTextColor = if (isM3Style) colorScheme.onSurface else Color.White
    val secondaryTextColor = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.56f)
    val cardPlaceholderColor = if (isM3Style) colorScheme.surfaceContainerHigh else Color(0xFF242424)
    val groupSurfaceColor = if (isM3Style) colorScheme.surfaceContainerLow else Color(0xFF1F1F1F)
    val dividerColor = if (isM3Style) colorScheme.outlineVariant.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.08f)
    val accentTint = if (isM3Style) colorScheme.primary else AccentColor

    var commonExpanded by rememberSaveable { mutableStateOf(true) }
    var otherExpanded by rememberSaveable { mutableStateOf(true) }
    var showAllOtherAlbums by rememberSaveable { mutableStateOf(false) }
    var typesExpanded by rememberSaveable { mutableStateOf(true) }

    val visibleOtherAlbums = remember(catalog.otherAlbums, showAllOtherAlbums) {
        if (showAllOtherAlbums || catalog.otherAlbums.size <= DEFAULT_VISIBLE_OTHER_ALBUMS) {
            catalog.otherAlbums
        } else {
            catalog.otherAlbums.take(DEFAULT_VISIBLE_OTHER_ALBUMS)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 8.dp,
            bottom = bottomContentPadding,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (catalog.commonAlbums.isNotEmpty()) {
            item(key = "section_common") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AlbumSectionHeader(
                        title = stringResource(R.string.gallery_section_common),
                        expanded = commonExpanded,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        onToggle = { commonExpanded = !commonExpanded },
                    )
                    AnimatedVisibility(
                        visible = commonExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        AlbumGridRows(
                            items = catalog.commonAlbums,
                            columns = 3,
                            horizontalSpacing = 10.dp,
                            verticalSpacing = 10.dp,
                        ) { album ->
                            CommonAlbumCard(
                                album = album,
                                viewModel = viewModel,
                                placeholderColor = cardPlaceholderColor,
                                onClick = { onFilterClick(album.filter) },
                            )
                        }
                    }
                }
            }
        }

        if (catalog.otherAlbums.isNotEmpty()) {
            item(key = "section_other_albums") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AlbumSectionHeader(
                        title = stringResource(R.string.gallery_section_other_albums),
                        expanded = otherExpanded,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        trailingAction = if (catalog.otherAlbums.size > DEFAULT_VISIBLE_OTHER_ALBUMS) {
                            {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            if (!otherExpanded) {
                                                otherExpanded = true
                                                showAllOtherAlbums = true
                                            } else {
                                                showAllOtherAlbums = !showAllOtherAlbums
                                            }
                                        }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (showAllOtherAlbums) {
                                                R.string.gallery_albums_less
                                            } else {
                                                R.string.gallery_albums_more
                                            }
                                        ),
                                        color = accentTint,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    if (!showAllOtherAlbums) {
                                        Icon(
                                            imageVector = AppIcons.ChevronRight,
                                            contentDescription = null,
                                            tint = accentTint,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        } else {
                            null
                        },
                        onToggle = { otherExpanded = !otherExpanded },
                    )
                    AnimatedVisibility(
                        visible = otherExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        AlbumGridRows(
                            items = visibleOtherAlbums,
                            columns = 3,
                            horizontalSpacing = 10.dp,
                            verticalSpacing = 14.dp,
                        ) { album ->
                            OtherAlbumCard(
                                album = album,
                                viewModel = viewModel,
                                placeholderColor = cardPlaceholderColor,
                                titleColor = primaryTextColor,
                                countColor = secondaryTextColor,
                                onClick = { onFilterClick(album.filter) },
                            )
                        }
                    }
                }
            }
        }

        if (catalog.mediaTypes.isNotEmpty()) {
            item(key = "section_media_types") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AlbumSectionHeader(
                        title = stringResource(R.string.gallery_section_media_types),
                        expanded = typesExpanded,
                        primaryTextColor = primaryTextColor,
                        secondaryTextColor = secondaryTextColor,
                        onToggle = { typesExpanded = !typesExpanded },
                    )
                    AnimatedVisibility(
                        visible = typesExpanded,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Surface(
                            color = groupSurfaceColor,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                catalog.mediaTypes.forEachIndexed { index, item ->
                                    MediaTypeRow(
                                        item = item,
                                        primaryTextColor = primaryTextColor,
                                        secondaryTextColor = secondaryTextColor,
                                        onClick = { onFilterClick(SystemGalleryFilter.MediaKind(item.kind)) },
                                    )
                                    if (index < catalog.mediaTypes.lastIndex) {
                                        HorizontalDivider(
                                            color = dividerColor,
                                            thickness = 0.5.dp,
                                            modifier = Modifier.padding(start = 54.dp, end = 16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumSectionHeader(
    title: String,
    expanded: Boolean,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    trailingAction: (@Composable () -> Unit)? = null,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggle)
                .padding(vertical = 2.dp, horizontal = 2.dp),
        ) {
            Text(
                text = title,
                color = primaryTextColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                contentDescription = null,
                tint = secondaryTextColor,
                modifier = Modifier.size(20.dp),
            )
        }
        trailingAction?.invoke()
    }
}

@Composable
private fun <T> AlbumGridRows(
    items: List<T>,
    columns: Int,
    horizontalSpacing: Dp,
    verticalSpacing: Dp,
    itemContent: @Composable (T) -> Unit,
) {
    val rows = remember(items, columns) { items.chunked(columns) }
    Column(verticalArrangement = Arrangement.spacedBy(verticalSpacing)) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            ) {
                rowItems.forEach { item ->
                    Box(modifier = Modifier.weight(1f)) {
                        itemContent(item)
                    }
                }
                repeat(columns - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CommonAlbumCard(
    album: SystemAlbumItem,
    viewModel: GalleryViewModel,
    placeholderColor: Color,
    onClick: () -> Unit,
) {
    val title = systemGalleryFilterTitle(album.filter)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(14.dp))
            .background(placeholderColor)
            .clickable(onClick = onClick),
    ) {
        AlbumCoverImage(
            coverPhoto = album.coverPhoto,
            viewModel = viewModel,
            placeholderColor = placeholderColor,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.55f)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.72f),
                        )
                    )
                )
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                text = album.count.toString(),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
                lineHeight = 14.sp,
                maxLines = 1,
            )
            Text(
                text = title,
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OtherAlbumCard(
    album: SystemAlbumItem,
    viewModel: GalleryViewModel,
    placeholderColor: Color,
    titleColor: Color,
    countColor: Color,
    onClick: () -> Unit,
) {
    val title = systemGalleryFilterTitle(album.filter)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        AlbumCoverImage(
            coverPhoto = album.coverPhoto,
            viewModel = viewModel,
            placeholderColor = placeholderColor,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp)),
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = title,
            color = titleColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = album.count.toString(),
            color = countColor,
            fontSize = 12.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun AlbumCoverImage(
    coverPhoto: MediaData,
    viewModel: GalleryViewModel,
    placeholderColor: Color,
    modifier: Modifier = Modifier,
) {
    val refreshKey = viewModel.photoRefreshKeys[coverPhoto.id] ?: 0L
    var bitmap by remember(coverPhoto.id, refreshKey) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(coverPhoto.id, refreshKey) {
        bitmap = viewModel.getGridThumbnailBitmap(coverPhoto)
    }

    Box(
        modifier = modifier.background(placeholderColor),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null && !loaded.isRecycled) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = coverPhoto.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun MediaTypeRow(
    item: SystemMediaTypeItem,
    primaryTextColor: Color,
    secondaryTextColor: Color,
    onClick: () -> Unit,
) {
    val (icon, tint) = mediaKindIconAndTint(item.kind)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = systemMediaKindTitle(item.kind),
            color = primaryTextColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = item.count.toString(),
            color = secondaryTextColor,
            fontSize = 14.sp,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = secondaryTextColor.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun mediaKindIconAndTint(kind: SystemMediaKind): Pair<ImageVector, Color> {
    return when (kind) {
        SystemMediaKind.VIDEO -> AppIcons.Videocam to Color(0xFFE85D3F)
        SystemMediaKind.RAW -> AppIcons.BurstMode to Color(0xFFF0A830)
        SystemMediaKind.HEIC -> AppIcons.Image to Color(0xFF4C9AFF)
        SystemMediaKind.JPEG -> AppIcons.Photo to Color(0xFF3F8CFF)
        SystemMediaKind.PNG -> AppIcons.Layers to Color(0xFF2EC4B6)
        SystemMediaKind.WEBP -> AppIcons.Image to Color(0xFF7E8CE0)
        SystemMediaKind.GIF -> AppIcons.FilterNone to Color(0xFFAB6CE8)
    }
}

@Composable
fun SystemGalleryModeSwitcher(
    selectedMode: SystemGalleryViewMode,
    onModeSelected: (SystemGalleryViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = if (isM3Style) {
        colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)
    } else {
        Color(0xE6222222)
    }
    val activePillColor = if (isM3Style) {
        colorScheme.secondaryContainer
    } else {
        Color(0xFF3A3A3A)
    }
    val activeContentColor = if (isM3Style) {
        colorScheme.onSecondaryContainer
    } else {
        Color.White
    }
    val inactiveContentColor = if (isM3Style) {
        colorScheme.onSurfaceVariant
    } else {
        Color.White.copy(alpha = 0.65f)
    }
    val borderStroke = if (isM3Style) {
        BorderStroke(0.5.dp, colorScheme.outlineVariant.copy(alpha = 0.6f))
    } else {
        BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f))
    }

    Surface(
        color = containerColor,
        shape = CircleShape,
        border = borderStroke,
        shadowElevation = 6.dp,
        tonalElevation = if (isM3Style) 4.dp else 0.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SystemGalleryModeChip(
                icon = AppIcons.Photo,
                label = stringResource(R.string.gallery_view_photos),
                selected = selectedMode == SystemGalleryViewMode.PHOTOS,
                activePillColor = activePillColor,
                activeContentColor = activeContentColor,
                inactiveContentColor = inactiveContentColor,
                onClick = { onModeSelected(SystemGalleryViewMode.PHOTOS) },
            )
            SystemGalleryModeChip(
                icon = AppIcons.PhotoLibrary,
                label = stringResource(R.string.gallery_view_albums),
                selected = selectedMode == SystemGalleryViewMode.ALBUMS,
                activePillColor = activePillColor,
                activeContentColor = activeContentColor,
                inactiveContentColor = inactiveContentColor,
                onClick = { onModeSelected(SystemGalleryViewMode.ALBUMS) },
            )
        }
    }
}

@Composable
private fun SystemGalleryModeChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    activePillColor: Color,
    activeContentColor: Color,
    inactiveContentColor: Color,
    onClick: () -> Unit,
) {
    val contentColor = if (selected) activeContentColor else inactiveContentColor
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) activePillColor else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = contentColor,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
