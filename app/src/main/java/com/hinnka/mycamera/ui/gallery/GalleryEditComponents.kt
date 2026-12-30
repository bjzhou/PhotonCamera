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

@Composable
internal fun DepthModelSelector(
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
internal fun BokehStyleSelector(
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
internal fun CompactToggleChip(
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
internal fun EditLookModeBar(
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
internal fun EditLookActionIconButton(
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
internal fun EditLookActionChipButton(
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
internal fun EditPanelBottomDock(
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
internal fun FrameOption(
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
internal fun ZoomableEditImage(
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
internal fun VideoEditPlayer(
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
internal fun AiColorMatchRow(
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

