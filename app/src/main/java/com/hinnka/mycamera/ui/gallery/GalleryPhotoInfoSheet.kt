package com.hinnka.mycamera.ui.gallery

import android.graphics.ColorSpace
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.BuildConfig
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.gallery.GalleryRawSource
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.gallery.MediaMetadata
import com.hinnka.mycamera.raw.RawMgcTuningSnr
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.viewmodel.GalleryTab
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private data class TelemetryItem(
    val prefix: String? = null,
    val value: String,
    val suffix: String? = null,
)

private data class InfoDetailLine(
    val icon: ImageVector,
    val label: String,
    val value: String,
)

@Composable
internal fun GalleryPhotoInfoSheet(
    photo: MediaData,
    metadata: MediaMetadata?,
    exportedFileInfo: ExportedFileInfo,
    isExportedFileInfoLoaded: Boolean,
    colorSpace: ColorSpace?,
    selectedTab: GalleryTab,
    isRawSource: Boolean,
    scrollState: ScrollState,
    onHeightMeasured: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme

    val sheetSurfaceColor = if (isM3) colorScheme.surfaceContainerLow else Color(0xFF17171A)
    val cardSurfaceColor = if (isM3) colorScheme.surfaceContainer else Color(0xFF222226)
    val telemetryBarColor = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF2B2B30)
    val primaryTextColor = if (isM3) colorScheme.onSurface else Color.White
    val secondaryTextColor = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.58f)
    val subtleBorderColor = if (isM3) {
        colorScheme.outlineVariant.copy(alpha = 0.45f)
    } else {
        Color.White.copy(alpha = 0.08f)
    }
    val dividerColor = if (isM3) {
        colorScheme.outlineVariant.copy(alpha = 0.35f)
    } else {
        Color.White.copy(alpha = 0.07f)
    }
    val handleColor = if (isM3) {
        colorScheme.onSurfaceVariant.copy(alpha = 0.36f)
    } else {
        Color.White.copy(alpha = 0.24f)
    }
    val badgeBorderColor = if (isM3) {
        colorScheme.outline.copy(alpha = 0.5f)
    } else {
        Color.White.copy(alpha = 0.24f)
    }
    val accentTint = if (isM3) colorScheme.primary else AccentColor

    val displayedPhoto = photo.relatedPhoto ?: photo
    val resolvedWidth = metadata?.width?.takeIf { it > 0 }
        ?: displayedPhoto.metadata?.width?.takeIf { it > 0 }
        ?: displayedPhoto.width
    val resolvedHeight = metadata?.height?.takeIf { it > 0 }
        ?: displayedPhoto.metadata?.height?.takeIf { it > 0 }
        ?: displayedPhoto.height

    val dateMillis = metadata?.dateTaken?.takeIf { it > 0L } ?: photo.dateAdded
    val formattedDateTime = remember(dateMillis, context) {
        DateUtils.formatDateTime(
            context,
            dateMillis,
            DateUtils.FORMAT_SHOW_YEAR or
                DateUtils.FORMAT_SHOW_DATE or
                DateUtils.FORMAT_SHOW_TIME
        )
    }

    val fileName = exportedFileInfo.displayName?.takeIf { it.isNotBlank() }
        ?: photo.displayName.takeIf { it.isNotBlank() }
        ?: if (isExportedFileInfoLoaded) "N/A" else null

    val locationText = remember(metadata) {
        metadata?.resolvedLocationAddress?.let { addr ->
            addr.fallbackAddressLine?.takeIf { it.isNotBlank() }
                ?: listOfNotNull(addr.province, addr.city, addr.district, addr.commune)
                    .distinct()
                    .joinToString(", ")
                    .takeIf { it.isNotBlank() }
        } ?: metadata?.location?.takeIf { it.isNotBlank() }
    }

    val deviceTitle = remember(metadata, photo) {
        resolveDeviceTitle(metadata) ?: if (photo.isVideo) null else null
    }

    val formatBadge = remember(photo, metadata, isRawSource) {
        resolveFormatBadge(photo, metadata, isRawSource)
    }
    val shortColorSpace = remember(colorSpace) {
        colorSpace?.let(::resolveShortColorSpaceBadge)
    }

    val specsLine = remember(resolvedWidth, resolvedHeight, exportedFileInfo.formattedSize, photo.size, formatBadge) {
        buildList {
            if (resolvedWidth > 0 && resolvedHeight > 0) {
                if (!photo.isVideo) {
                    val mp = (resolvedWidth.toDouble() * resolvedHeight.toDouble()) / 1_000_000.0
                    val mpText = if (mp >= 10.0) {
                        "${mp.roundToInt()}MP"
                    } else if (mp >= 0.1) {
                        String.format(Locale.US, "%.1fMP", mp)
                    } else {
                        null
                    }
                    mpText?.let(::add)
                }
                add("${resolvedWidth} × ${resolvedHeight}")
            }
            val sizeText = exportedFileInfo.formattedSize?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: photo.size.takeIf { it > 0L }?.let(::formatExportedFileSize)
            sizeText?.let(::add)
            formatBadge?.let(::add)
        }.joinToString("  ")
    }

    val telemetryItems = remember(photo, metadata, context) {
        if (photo.isVideo) {
            buildList {
                add(TelemetryItem(value = photo.getFormattedDuration()))
                metadata?.frameRate?.takeIf { it > 0 }?.let {
                    add(TelemetryItem(value = it.toString(), suffix = "fps"))
                }
                metadata?.bitrate?.takeIf { it > 0L }?.let { bitrate ->
                    val mbps = bitrate / 1_000_000.0
                    val formatted = if (mbps >= 1.0) {
                        String.format(Locale.US, "%.1f", mbps) to "Mbps"
                    } else {
                        (bitrate / 1000L).toString() to "kbps"
                    }
                    add(TelemetryItem(value = formatted.first, suffix = formatted.second))
                }
                metadata?.hasAudio?.let { hasAudio ->
                    add(
                        TelemetryItem(
                            value = context.getString(if (hasAudio) R.string.yes else R.string.no),
                            prefix = context.getString(R.string.video_info_has_audio),
                        )
                    )
                }
            }
        } else {
            buildList {
                metadata?.iso?.takeIf { it > 0 }?.let { iso ->
                    add(TelemetryItem(prefix = "ISO", value = iso.toString()))
                }
                metadata?.exposureBias?.let { ev ->
                    val normalizedEv = if (abs(ev) < 0.05f) 0f else ev
                    val evStr = if (normalizedEv > 0f) {
                        String.format(Locale.US, "+%.1f", normalizedEv)
                    } else {
                        String.format(Locale.US, "%.1f", normalizedEv)
                    }
                    add(TelemetryItem(prefix = "EV", value = evStr))
                }
                metadata?.shutterSpeed?.takeIf { it.isNotBlank() }?.let { shutter ->
                    val clean = shutter.trim()
                    val hasUnit = clean.endsWith("s", ignoreCase = true) || clean.endsWith("\"")
                    add(TelemetryItem(value = clean, suffix = if (hasUnit) null else "s"))
                }
                metadata?.aperture?.takeIf { it.isNotBlank() }?.let { aperture ->
                    add(TelemetryItem(value = aperture.trim()))
                }
                val focal = metadata?.focalLength35mm?.takeIf { it.isNotBlank() }
                    ?: metadata?.focalLength?.takeIf { it.isNotBlank() }
                focal?.let { f ->
                    val clean = f.trim()
                    if (clean.endsWith("mm", ignoreCase = true)) {
                        add(TelemetryItem(value = clean.dropLast(2).trim(), suffix = "mm"))
                    } else {
                        add(TelemetryItem(value = clean))
                    }
                }
            }
        }
    }

    val storagePath = remember(photo, selectedTab, context) {
        val rawPath = photo.relativePath?.trim()?.takeIf { it.isNotEmpty() }
        when {
            rawPath != null -> rawPath.trimEnd('/') + "/"
            selectedTab == GalleryTab.PHOTON -> context.getString(R.string.gallery_photon)
            else -> null
        }
    }
    val albumName = remember(photo, selectedTab) {
        if (selectedTab == GalleryTab.SYSTEM) {
            photo.bucketDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }

    val detailLines = remember(
        photo,
        metadata,
        colorSpace,
        storagePath,
        albumName,
        context,
    ) {
        buildList {
            storagePath?.let { path ->
                add(
                    InfoDetailLine(
                        icon = AppIcons.PhotoLibrary,
                        label = context.getString(R.string.photo_info_storage),
                        value = path,
                    )
                )
            }
            albumName?.let { album ->
                add(
                    InfoDetailLine(
                        icon = AppIcons.Photo,
                        label = context.getString(R.string.photo_info_album),
                        value = album,
                    )
                )
            }
            if (photo.isVideo) {
                (metadata?.mimeType ?: photo.mimeType)?.takeIf { it.isNotBlank() }?.let { mime ->
                    add(
                        InfoDetailLine(
                            icon = AppIcons.Videocam,
                            label = context.getString(R.string.video_info_mime),
                            value = mime,
                        )
                    )
                }
                metadata?.rotationDegrees?.let { deg ->
                    add(
                        InfoDetailLine(
                            icon = AppIcons.ScreenRotation,
                            label = context.getString(R.string.video_info_rotation),
                            value = "${deg}°",
                        )
                    )
                }
            }
            colorSpace?.let { cs ->
                add(
                    InfoDetailLine(
                        icon = AppIcons.Palette,
                        label = context.getString(R.string.color_space),
                        value = cs.name,
                    )
                )
            }
            if (BuildConfig.DEBUG && !photo.isVideo && metadata != null) {
                RawMgcTuningSnr.readDenoiseSnr(metadata.customProperties)?.let { snr ->
                    add(
                        InfoDetailLine(
                            icon = AppIcons.Tune,
                            label = "SNR",
                            value = String.format(Locale.US, "%.2f", snr),
                        )
                    )
                }
            }
        }
    }

    Surface(
        color = sheetSurfaceColor,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        border = BorderStroke(0.5.dp, subtleBorderColor),
        shadowElevation = 16.dp,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .onSizeChanged { onHeightMeasured(it.height) },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(handleColor)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header: Date, File Name, Location
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = formattedDateTime,
                        color = primaryTextColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!fileName.isNullOrBlank()) {
                        Text(
                            text = fileName,
                            color = secondaryTextColor,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!locationText.isNullOrBlank()) {
                        Text(
                            text = locationText,
                            color = secondaryTextColor,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Primary Camera & EXIF Telemetry Card
                Surface(
                    color = cardSurfaceColor,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = deviceTitle
                                        ?: stringResource(
                                            if (photo.isVideo) R.string.video_info else R.string.photo_info
                                        ),
                                    color = primaryTextColor,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (specsLine.isNotBlank()) {
                                    Text(
                                        text = specsLine,
                                        color = secondaryTextColor,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (isRawSource || shortColorSpace != null) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 8.dp),
                                ) {
                                    if (isRawSource) {
                                        InfoBadgePill(
                                            text = "RAW",
                                            textColor = accentTint,
                                            borderColor = accentTint.copy(alpha = 0.5f),
                                        )
                                    }
                                    shortColorSpace?.let { csBadge ->
                                        InfoBadgePill(
                                            text = csBadge,
                                            textColor = secondaryTextColor,
                                            borderColor = badgeBorderColor,
                                        )
                                    }
                                }
                            }
                        }

                        if (telemetryItems.isNotEmpty()) {
                            Surface(
                                color = telemetryBarColor,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    telemetryItems.forEach { item ->
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            if (item.prefix != null) {
                                                Text(
                                                    text = item.prefix,
                                                    color = secondaryTextColor,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    modifier = Modifier.alignByBaseline(),
                                                )
                                            }
                                            Text(
                                                text = item.value,
                                                color = primaryTextColor,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                modifier = Modifier.alignByBaseline(),
                                            )
                                            if (item.suffix != null) {
                                                Text(
                                                    text = item.suffix,
                                                    color = secondaryTextColor,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Normal,
                                                    maxLines = 1,
                                                    modifier = Modifier.alignByBaseline(),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Secondary Storage & Details Card
                if (detailLines.isNotEmpty()) {
                    Surface(
                        color = cardSurfaceColor,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            detailLines.forEachIndexed { index, line ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = line.icon,
                                        contentDescription = null,
                                        tint = secondaryTextColor,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = line.label,
                                        color = secondaryTextColor,
                                        fontSize = 13.sp,
                                        maxLines = 1,
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = line.value,
                                        color = primaryTextColor,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                    )
                                }
                                if (index < detailLines.lastIndex) {
                                    HorizontalDivider(
                                        color = dividerColor,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = 44.dp, end = 14.dp),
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

@Composable
private fun InfoBadgePill(
    text: String,
    textColor: Color,
    borderColor: Color,
) {
    Surface(
        color = Color.Transparent,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(0.8.dp, borderColor),
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun resolveDeviceTitle(metadata: MediaMetadata?): String? {
    val model = metadata?.deviceModel?.trim()?.takeIf { it.isNotEmpty() }
    val brand = metadata?.brand?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        model != null && brand != null -> {
            if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model"
        }
        model != null -> model
        brand != null -> brand
        else -> null
    }
}

private fun resolveFormatBadge(
    photo: MediaData,
    metadata: MediaMetadata?,
    isRawSource: Boolean,
): String? {
    if (isRawSource || GalleryRawSource.isImportable(photo.displayName, photo.mimeType)) {
        val ext = photo.displayName.substringAfterLast('.', "").uppercase(Locale.ROOT)
        return when (ext) {
            "DNG", "ARW", "CR2", "CR3", "NEF", "RAF", "ORF", "RW2" -> ext
            else -> "RAW"
        }
    }
    val mime = (metadata?.mimeType ?: photo.mimeType)?.lowercase(Locale.ROOT)?.trim()
    when (mime) {
        "image/heic", "image/heif" -> return "HEIC"
        "image/jpeg", "image/jpg" -> return "JPEG"
        "image/png" -> return "PNG"
        "image/webp" -> return "WebP"
        "image/gif" -> return "GIF"
        "video/mp4" -> return "MP4"
        "video/quicktime" -> return "MOV"
        "video/x-matroska" -> return "MKV"
    }
    return photo.displayName.substringAfterLast('.', "")
        .takeIf { it.isNotBlank() && it.length <= 5 }
        ?.uppercase(Locale.ROOT)
}

private fun resolveShortColorSpaceBadge(colorSpace: ColorSpace): String? {
    val name = colorSpace.name.uppercase(Locale.ROOT)
    return when {
        "P3" in name -> "P3"
        "BT2020" in name || "BT.2020" in name -> "BT2020"
        "SRGB" in name -> "sRGB"
        else -> null
    }
}
