package com.hinnka.mycamera.ui.components

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import coil.size.Size
import coil.transform.Transformation
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.lut.PresetThumbnailInput
import com.hinnka.mycamera.lut.PresetThumbnailRenderer
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException

@Composable
fun PresetsPanel(
    activePresetId: String?,
    allPresets: List<CameraPreset>,
    onPresetSelected: (CameraPreset?) -> Unit,
    onManagePresets: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
    thumbnail: Bitmap? = null,
    thumbnailInput: PresetThumbnailInput? = null,
    onEditPreset: ((String) -> Unit)? = null,
    onPresetLongClick: ((CameraPreset) -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val source = remember(thumbnailInput, thumbnail) { thumbnailInput ?: thumbnail?.let(::PresetThumbnailInput) }
    val renderer = remember(context) { PresetThumbnailRenderer(context.applicationContext) }
    val select: (CameraPreset) -> Unit = { preset ->
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onPresetSelected(preset)
    }
    LookOptionList(
        options = allPresets,
        key = { it.id },
        selectedIndex = allPresets.indexOfFirst { it.id == activePresetId },
        expanded = expanded,
        itemFooterHeight = lookThumbnailFooterHeight(),
        modifier = modifier
    ) { preset ->
        val selected = activePresetId == preset.id
        val name = presetDisplayName(preset)
        val request = remember(source, preset) {
            source?.let { snapshot ->
                val transformation = object : Transformation {
                    override val cacheKey = "preset-preview:${snapshot.cacheKey}:${preset.toJson()}"
                    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
                        try {
                            return renderer.render(preset, snapshot, input)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            PLog.e("PresetThumbnail", "Cannot render preset=${preset.id}, engine=${preset.rawRenderingEngine}", error)
                            throw error
                        }
                    }
                }
                ImageRequest.Builder(context).data(snapshot.bitmap)
                    .transformations(transformation).crossfade(true).build()
            }
        }
        LookThumbnailItem(
            name = name,
            selected = selected,
            onClick = { select(preset) },
            onEditClick = onEditPreset?.let { edit -> { edit(preset.id) } },
            editIcon = Icons.Default.Edit,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (onPresetLongClick != null) {
                    onPresetLongClick(preset)
                } else {
                    onManagePresets()
                }
            },
            modifier = if (expanded) Modifier.fillMaxWidth() else Modifier
        ) {
            SubcomposeAsyncImage(
                model = request,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { PresetThumbnailPlaceholder() },
                error = { PresetThumbnailPlaceholder() }
            )
        }
    }
}

@Composable
private fun PresetThumbnailPlaceholder() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(AppIcons.Image, null, tint = Color.White.copy(alpha = 0.3f), modifier = Modifier.size(20.dp))
    }
}

/**
 * 长按预设时弹出的操作面板（参考 Camera Raw 预设操作逻辑）：
 * 支持将当前设置直接更新到目标预设、进入预设编辑页或进入预设管理页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetActionSheet(
    preset: CameraPreset,
    onDismiss: () -> Unit,
    onUpdateWithCurrent: (CameraPreset) -> Unit,
    onEditPreset: (String) -> Unit,
    onManagePresets: () -> Unit,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val displayName = presetDisplayName(preset)
    val containerColor = if (isM3) colorScheme.surfaceContainerLow else Color(0xFF16181C)
    val titleColor = if (isM3) colorScheme.onSurface else Color.White
    val subtitleColor = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.62f)
    val accent = if (isM3) colorScheme.primary else AccentColor
    val dividerColor = if (isM3) colorScheme.outlineVariant.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = containerColor,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = displayName,
                color = titleColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            HorizontalDivider(
                color = dividerColor,
                modifier = Modifier.padding(vertical = 6.dp)
            )
            PresetActionSheetItem(
                icon = Icons.Default.Check,
                title = stringResource(R.string.preset_update_with_current),
                subtitle = stringResource(R.string.preset_update_with_current_description),
                iconTint = accent,
                titleColor = accent,
                subtitleColor = subtitleColor,
                onClick = {
                    onDismiss()
                    onUpdateWithCurrent(preset)
                },
            )
            PresetActionSheetItem(
                icon = Icons.Default.Edit,
                title = stringResource(R.string.preset_editor_title),
                iconTint = titleColor.copy(alpha = 0.85f),
                titleColor = titleColor,
                subtitleColor = subtitleColor,
                onClick = {
                    onDismiss()
                    onEditPreset(preset.id)
                },
            )
            PresetActionSheetItem(
                icon = Icons.Default.Settings,
                title = stringResource(R.string.settings_preset_management),
                iconTint = titleColor.copy(alpha = 0.85f),
                titleColor = titleColor,
                subtitleColor = subtitleColor,
                onClick = {
                    onDismiss()
                    onManagePresets()
                },
            )
        }
    }
}

@Composable
private fun PresetActionSheetItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    iconTint: Color,
    titleColor: Color,
    subtitleColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = subtitleColor,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}

/**
 * 点击保存 (`+`) 预设时弹出的面板：
 * 顶部支持使用当前参数新建预设，下方支持直接覆盖更新任意已有预设。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavePresetSheet(
    presets: List<CameraPreset>,
    activePresetId: String?,
    onDismiss: () -> Unit,
    onCreateNewPreset: () -> Unit,
    onUpdatePreset: (CameraPreset) -> Unit,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val containerColor = if (isM3) colorScheme.surfaceContainerLow else Color(0xFF16181C)
    val titleColor = if (isM3) colorScheme.onSurface else Color.White
    val subtitleColor = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.62f)
    val accent = if (isM3) colorScheme.primary else AccentColor
    val accentBg = if (isM3) colorScheme.primaryContainer else AccentColor.copy(alpha = 0.16f)
    val accentIconTint = if (isM3) colorScheme.onPrimaryContainer else AccentColor
    val dividerColor = if (isM3) colorScheme.outlineVariant.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.08f)
    val badgeBg = if (isM3) colorScheme.surfaceContainerHighest else Color.White.copy(alpha = 0.08f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = containerColor,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Text(
                text = stringResource(R.string.save_as_preset),
                color = titleColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onDismiss()
                        onCreateNewPreset()
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(accentBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = accentIconTint,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.preset_new),
                        color = accent,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.preset_new_from_current_description),
                        color = subtitleColor,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            }

            if (presets.isNotEmpty()) {
                HorizontalDivider(
                    color = dividerColor,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                Text(
                    text = stringResource(R.string.preset_update_existing),
                    color = subtitleColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    items(presets, key = { it.id }) { preset ->
                        val displayName = presetDisplayName(preset)
                        val isMatched = preset.id == activePresetId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    onUpdatePreset(preset)
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = displayName,
                                color = if (isMatched) accent else titleColor,
                                fontSize = 14.sp,
                                fontWeight = if (isMatched) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(badgeBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (preset.isBuiltIn) R.string.preset_builtin_badge else R.string.preset_custom_badge
                                    ),
                                    color = subtitleColor,
                                    fontSize = 10.sp,
                                    lineHeight = 13.sp,
                                )
                            }
                            if (isMatched) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun presetDisplayName(context: Context, preset: CameraPreset): String = preset.name

@Composable
internal fun presetDisplayName(preset: CameraPreset): String = preset.name
