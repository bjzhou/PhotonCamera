package com.hinnka.mycamera.ui.gallery

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.gallery.PostEditGeometry
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.tabularNumerals
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.Icons
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.hinnka.mycamera.ui.icons.AppIcons

/**
 * 裁剪比例选项
 */
sealed class CropAspectOption(
    val displayName: String,
    val widthRatio: Float,
    val heightRatio: Float
) {
    /** 自由裁剪 */
    data object Free : CropAspectOption("FREE", 0f, 0f)

    /** 原始比例 */
    data object Original : CropAspectOption("ORIGINAL", 0f, 0f)

    /** 来自 AspectRatio 枚举的预设比例 */
    data class FromAspectRatio(val ratio: AspectRatio) : CropAspectOption(
        ratio.getDisplayName(),
        ratio.widthRatio.toFloat(),
        ratio.heightRatio.toFloat()
    )

    /** 自定义比例 */
    data class Custom(val w: Float, val h: Float) : CropAspectOption(
        "${w.toInt()}:${h.toInt()}", w, h
    )

    val isFree get() = this is Free
    val isOriginal get() = this is Original
    val hasFixedRatio get() = !isFree && !isOriginal

    /**
     * 获取宽高比 (w/h)，根据图像方向自动调整
     */
    fun getAspectRatioValue(imageW: Int, imageH: Int): Float? {
        if (isFree) return null
        if (isOriginal) return imageW.toFloat() / imageH.toFloat()
        if (heightRatio == 0f) return null
        return widthRatio / heightRatio
    }
}

/**
 * 获取所有可用的裁剪选项列表
 */
fun getCropAspectOptions(allRatios: List<AspectRatio>): List<CropAspectOption> {
    val options = mutableListOf<CropAspectOption>()
    options.add(CropAspectOption.Free)
    options.add(CropAspectOption.Original)
    
    // Sort ratios to put common ones first if needed, but here we just take them all
    for (ratio in allRatios) {
        val option = CropAspectOption.FromAspectRatio(ratio)
        options.add(option)
        // Also add the inverted version (e.g., 3:4 for 4:3) if not square
        if (ratio.widthRatio != ratio.heightRatio) {
            options.add(CropAspectOption.Custom(ratio.heightRatio.toFloat(), ratio.widthRatio.toFloat()))
        }
    }
    return options
}

/**
 * 裁剪编辑面板
 */
@Composable
fun CropEditPanel(
    selectedOption: CropAspectOption,
    onOptionSelected: (CropAspectOption) -> Unit,
    straightenDegrees: Float,
    onStraightenDegreesChanged: (Float) -> Unit,
    isHorizontallyMirrored: Boolean,
    onRotate: () -> Unit,
    onMirrorHorizontal: () -> Unit,
    availableRatios: List<AspectRatio>,
    imageWidth: Int,
    imageHeight: Int,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val options = remember(availableRatios) {
        getCropAspectOptions(availableRatios)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        StraightenControl(
            degrees = straightenDegrees,
            onDegreesChanged = onStraightenDegreesChanged
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = onRotate,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp),
                colors = if (isM3) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = colorScheme.surfaceContainerHigh,
                        contentColor = colorScheme.onSurface
                    )
                } else {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = Color.White.copy(alpha = 0.05f),
                        contentColor = Color.White.copy(alpha = 0.6f)
                    )
                }
            ) {
                Icon(
                    imageVector = AppIcons.ScreenRotation,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.rotate), maxLines = 1)
            }
            FilledTonalButton(
                onClick = onMirrorHorizontal,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp),
                colors = if (isM3) {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (isHorizontallyMirrored) {
                            colorScheme.primaryContainer
                        } else {
                            colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (isHorizontallyMirrored) {
                            colorScheme.onPrimaryContainer
                        } else {
                            colorScheme.onSurface
                        }
                    )
                } else {
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (isHorizontallyMirrored) {
                            AccentColor.copy(alpha = 0.18f)
                        } else {
                            Color.White.copy(alpha = 0.05f)
                        },
                        contentColor = if (isHorizontallyMirrored) AccentColor else Color.White.copy(0.6f)
                    )
                }
            ) {
                Icon(
                    imageVector = AppIcons.SwapHoriz,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.flip_horizontal), maxLines = 1)
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // 比例选择标题
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.crop).uppercase(),
                color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.4f),
                style = if (isM3) {
                    MaterialTheme.typography.labelMedium
                } else {
                    LocalTextStyle.current.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
            )
            
            Text(
                text = when (selectedOption) {
                    is CropAspectOption.Free -> stringResource(R.string.crop_free)
                    is CropAspectOption.Original -> stringResource(R.string.crop_original)
                    else -> selectedOption.displayName
                },
                color = if (isM3) colorScheme.primary else AccentColor,
                style = if (isM3) {
                    MaterialTheme.typography.labelLarge.tabularNumerals()
                } else {
                    LocalTextStyle.current.copy(fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        LazyRow(
            contentPadding = PaddingValues(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(options) { option ->
                CropAspectOptionItem(
                    option = option,
                    isSelected = option.displayName == selectedOption.displayName && 
                                 option.widthRatio == selectedOption.widthRatio && 
                                 option.heightRatio == selectedOption.heightRatio,
                    onClick = { onOptionSelected(option) }
                )
            }
        }
    }
}

@Composable
private fun StraightenControl(
    degrees: Float,
    onDegreesChanged: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val currentOnDegreesChanged by rememberUpdatedState(onDegreesChanged)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.crop_straighten).uppercase(),
                color = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.4f),
                style = if (isM3) {
                    MaterialTheme.typography.labelMedium
                } else {
                    LocalTextStyle.current.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
            )
            Text(
                text = stringResource(R.string.crop_straighten_degrees, degrees),
                color = if (isM3) colorScheme.primary else AccentColor,
                style = if (isM3) {
                    MaterialTheme.typography.labelLarge.tabularNumerals()
                } else {
                    LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold)
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { currentOnDegreesChanged(0f) }
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        StraightenRuler(
            degrees = degrees,
            onDegreesChanged = currentOnDegreesChanged,
            onDoubleTap = { currentOnDegreesChanged(0f) }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            val rangeColor = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.35f)
            val rangeStyle = if (isM3) {
                MaterialTheme.typography.labelSmall.tabularNumerals()
            } else {
                LocalTextStyle.current.copy(fontSize = 9.sp)
            }
            Text(
                stringResource(R.string.crop_straighten_range_min),
                color = rangeColor,
                style = rangeStyle
            )
            Text(
                stringResource(R.string.crop_straighten_range_zero),
                color = rangeColor,
                style = rangeStyle
            )
            Text(
                stringResource(R.string.crop_straighten_range_max),
                color = rangeColor,
                style = rangeStyle
            )
        }
    }
}

@Composable
private fun StraightenRuler(
    degrees: Float,
    onDegreesChanged: (Float) -> Unit,
    onDoubleTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val accentColor = if (isM3) colorScheme.primary else AccentColor
    val majorTickColor = if (isM3) colorScheme.onSurfaceVariant.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.5f)
    val minorTickColor = if (isM3) colorScheme.onSurfaceVariant.copy(alpha = 0.32f) else Color.White.copy(alpha = 0.22f)
    val currentOnDegreesChanged by rememberUpdatedState(onDegreesChanged)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val trackInsetPx = with(LocalDensity.current) { 10.dp.toPx() }

    fun updateFromPosition(positionX: Float, width: Float) {
        val trackWidth = (width - trackInsetPx * 2f).coerceAtLeast(1f)
        val fraction = ((positionX - trackInsetPx) / trackWidth).coerceIn(0f, 1f)
        val value = -PostEditGeometry.MAX_STRAIGHTEN_DEGREES +
            fraction * PostEditGeometry.MAX_STRAIGHTEN_DEGREES * 2f
        currentOnDegreesChanged(if (abs(value) < 0.12f) 0f else value)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .straightenSliderDragInput(trackInsetPx) { positionX, width ->
                updateFromPosition(positionX, width)
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { currentOnDoubleTap() },
                    onTap = { position ->
                        updateFromPosition(position.x, size.width.toFloat())
                    }
                )
            }
    ) {
        val centerY = size.height / 2f
        val trackWidth = (size.width - trackInsetPx * 2f).coerceAtLeast(1f)
        for (tick in -45..45) {
            val x = trackInsetPx + (tick + 45f) / 90f * trackWidth
            val isMajor = tick % 5 == 0
            val tickHeight = if (isMajor) 12.dp.toPx() else 6.dp.toPx()
            drawLine(
                color = if (isMajor) majorTickColor else minorTickColor,
                start = Offset(x, centerY - tickHeight / 2f),
                end = Offset(x, centerY + tickHeight / 2f),
                strokeWidth = if (isMajor) 1.5.dp.toPx() else 1.dp.toPx()
            )
        }

        val normalizedValue = (
            PostEditGeometry.normalizeStraightenDegrees(degrees) +
                PostEditGeometry.MAX_STRAIGHTEN_DEGREES
            ) / (PostEditGeometry.MAX_STRAIGHTEN_DEGREES * 2f)
        val thumbWidth = 5.dp.toPx()
        val thumbHeight = 30.dp.toPx()
        val thumbX = trackInsetPx + normalizedValue * trackWidth
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(thumbX - thumbWidth / 2f, centerY - thumbHeight / 2f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                thumbWidth / 2f,
                thumbWidth / 2f
            )
        )
    }
}

private fun Modifier.straightenSliderDragInput(
    trackInsetPx: Float,
    onPositionChange: (positionX: Float, width: Float) -> Unit
): Modifier = pointerInput(trackInsetPx) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var totalX = 0f
        var totalY = 0f
        var dragging = false

        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break

            val delta = change.positionChange()
            if (!dragging) {
                totalX += delta.x
                totalY += delta.y
                if (abs(totalY) > viewConfiguration.touchSlop && abs(totalY) > abs(totalX)) {
                    break
                }
                if (abs(totalX) <= viewConfiguration.touchSlop || abs(totalX) <= abs(totalY)) {
                    continue
                }
                dragging = true
            }

            change.consume()
            onPositionChange(change.position.x, size.width.toFloat())
        }
    }
}

/**
 * 裁剪比例选项按钮
 */
@Composable
private fun CropAspectOptionItem(
    option: CropAspectOption,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val displayText = when (option) {
        is CropAspectOption.Free -> stringResource(R.string.crop_free)
        is CropAspectOption.Original -> stringResource(R.string.crop_original)
        else -> option.displayName
    }
    val previewShape = RoundedCornerShape(if (isM3) 12.dp else 10.dp)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Visual Preview
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(
                    if (isM3) {
                        if (isSelected) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh
                    } else {
                        if (isSelected) AccentColor.copy(alpha = 0.15f)
                        else Color.White.copy(alpha = 0.05f)
                    },
                    previewShape
                )
                .then(
                    if (isM3) {
                        if (isSelected) Modifier.border(1.5.dp, colorScheme.primary, previewShape) else Modifier
                    } else {
                        Modifier.border(
                            1.dp,
                            if (isSelected) AccentColor else Color.White.copy(alpha = 0.1f),
                            previewShape
                        )
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            val iconTint = if (isM3) {
                if (isSelected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant
            } else {
                if (isSelected) AccentColor else Color.White.copy(alpha = 0.5f)
            }
            when (option) {
                is CropAspectOption.Free -> {
                    Icon(
                        imageVector = AppIcons.FilterNone,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
                is CropAspectOption.Original -> {
                    Icon(
                        imageVector = AppIcons.Article,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp)
                    )
                }
                else -> {
                    val w = option.widthRatio
                    val h = option.heightRatio
                    val maxDim = 24.dp
                    val displayW: androidx.compose.ui.unit.Dp
                    val displayH: androidx.compose.ui.unit.Dp
                    
                    if (w > h) {
                        displayW = maxDim
                        displayH = maxDim * (h / w)
                    } else {
                        displayH = maxDim
                        displayW = maxDim * (w / h)
                    }
                    
                    Box(
                        modifier = Modifier
                            .size(displayW, displayH)
                            .background(
                                if (isM3) {
                                    if (isSelected) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                                } else {
                                    if (isSelected) AccentColor else Color.White.copy(alpha = 0.4f)
                                },
                                RoundedCornerShape(2.dp)
                            )
                    )
                }
            }
        }

        Text(
            text = displayText,
            color = if (isM3) {
                if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant
            } else {
                if (isSelected) AccentColor else Color.White.copy(alpha = 0.6f)
            },
            style = if (isM3) {
                MaterialTheme.typography.labelSmall.tabularNumerals()
            } else {
                LocalTextStyle.current.copy(
                    fontSize = 11.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                )
            },
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * 裁剪叠加层 - 在图片上方显示裁剪框
 */
@Composable
fun CropOverlay(
    bitmap: Bitmap?,
    cropRect: RectF,
    cropAspectRatio: Float? = null,
    straightenDegrees: Float = 0f,
    geometrySourceWidth: Int? = null,
    geometrySourceHeight: Int? = null,
    onCropRectChanged: (RectF) -> Unit,
    aspectOption: CropAspectOption,
    contentPadding: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    if (bitmap == null) return

    val sourceImageWidth = bitmap.width.toFloat()
    val sourceImageHeight = bitmap.height.toFloat()
    val cropSourceWidth = geometrySourceWidth?.takeIf { it > 0 } ?: bitmap.width
    val cropSourceHeight = geometrySourceHeight?.takeIf { it > 0 } ?: bitmap.height
    val normalizedStraightenDegrees = PostEditGeometry.normalizeStraightenDegrees(straightenDegrees)
    val straightenedImageSize = remember(bitmap.width, bitmap.height, normalizedStraightenDegrees) {
        PostEditGeometry.straightenedDimensions(
            bitmap.width,
            bitmap.height,
            normalizedStraightenDegrees
        )
    }
    val imageWidth = straightenedImageSize.first.toFloat()
    val imageHeight = straightenedImageSize.second.toFloat()
    val cropGeometrySize = remember(
        cropSourceWidth,
        cropSourceHeight,
        normalizedStraightenDegrees
    ) {
        PostEditGeometry.straightenedDimensions(
            cropSourceWidth,
            cropSourceHeight,
            normalizedStraightenDegrees
        )
    }
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val contentPaddingPx = with(density) { contentPadding.toPx() }
    val handleTouchSlopPx = with(density) { 24.dp.toPx() }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var dragHandle by remember { mutableStateOf<DragHandle?>(null) }

    val safeCropRect = remember(
        cropRect.left,
        cropRect.top,
        cropRect.right,
        cropRect.bottom
    ) {
        normalizeCropRect(cropRect, minSize = 0.001f)
    }
    val currentCropRect by rememberUpdatedState(safeCropRect)

    // 计算图片在容器中的实际显示区域
    val imageDisplayRect = remember(containerSize, imageWidth, imageHeight, contentPaddingPx) {
        if (containerSize.width == 0 || containerSize.height == 0) {
            Rect.Zero
        } else {
            calculateImageDisplayRect(
                containerSize.width.toFloat(),
                containerSize.height.toFloat(),
                imageWidth,
                imageHeight,
                contentPaddingPx
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
    ) {
        // 裁剪页持有未应用水平校正的底图。这里直接在绘制阶段旋转，滑杆的每次
        // value change 都能在下一帧显示，无需等待后台重新生成 Bitmap。
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (imageDisplayRect != Rect.Zero) {
                val pixelScale = min(
                    imageDisplayRect.width / imageWidth,
                    imageDisplayRect.height / imageHeight
                )
                val sourceDisplayWidth = (sourceImageWidth * pixelScale).roundToInt().coerceAtLeast(1)
                val sourceDisplayHeight = (sourceImageHeight * pixelScale).roundToInt().coerceAtLeast(1)
                val destinationOffset = IntOffset(
                    x = (imageDisplayRect.center.x - sourceDisplayWidth / 2f).roundToInt(),
                    y = (imageDisplayRect.center.y - sourceDisplayHeight / 2f).roundToInt()
                )
                rotate(
                    degrees = normalizedStraightenDegrees,
                    pivot = imageDisplayRect.center
                ) {
                    drawImage(
                        image = imageBitmap,
                        dstOffset = destinationOffset,
                        dstSize = IntSize(sourceDisplayWidth, sourceDisplayHeight),
                        filterQuality = FilterQuality.Medium
                    )
                }
            }
        }

        // 裁剪叠加层
        if (imageDisplayRect != Rect.Zero) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(
                        imageDisplayRect,
                        aspectOption,
                        cropAspectRatio,
                        normalizedStraightenDegrees,
                        cropSourceWidth,
                        cropSourceHeight,
                        handleTouchSlopPx
                    ) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                // 转换触摸坐标到归一化坐标
                                val normalizedX = (offset.x - imageDisplayRect.left) / imageDisplayRect.width
                                val normalizedY = (offset.y - imageDisplayRect.top) / imageDisplayRect.height

                                // 判断拖拽哪个手柄
                                dragHandle = detectDragHandle(
                                    x = normalizedX,
                                    y = normalizedY,
                                    rect = currentCropRect,
                                    horizontalSlop = handleTouchSlopPx / imageDisplayRect.width,
                                    verticalSlop = handleTouchSlopPx / imageDisplayRect.height
                                )
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val handle = dragHandle ?: return@detectDragGestures

                                val dx = dragAmount.x / imageDisplayRect.width
                                val dy = dragAmount.y / imageDisplayRect.height
                                val newRect = if (handle == DragHandle.CENTER) {
                                    PostEditGeometry.translateCropRectWithinStraightenedSource(
                                        rect = currentCropRect,
                                        deltaX = dx,
                                        deltaY = dy,
                                        width = cropSourceWidth,
                                        height = cropSourceHeight,
                                        straightenDegrees = normalizedStraightenDegrees
                                    )
                                } else {
                                    val proposedRect = moveCropRect(
                                        rect = currentCropRect,
                                        handle = handle,
                                        dx = dx,
                                        dy = dy,
                                        fixedAspect = cropAspectRatio
                                            ?: aspectOption.getAspectRatioValue(
                                                bitmap.width,
                                                bitmap.height
                                            ),
                                        imageAspect = cropGeometrySize.first.toFloat() /
                                            cropGeometrySize.second
                                    )
                                    PostEditGeometry.clampCropRectChangeToStraightenedSource(
                                        current = currentCropRect,
                                        proposed = proposedRect,
                                        width = cropSourceWidth,
                                        height = cropSourceHeight,
                                        straightenDegrees = normalizedStraightenDegrees
                                    )
                                }

                                onCropRectChanged(newRect)
                            },
                            onDragEnd = {
                                dragHandle = null
                            },
                            onDragCancel = {
                                dragHandle = null
                            }
                        )
                    }
            ) {
                drawCropOverlay(safeCropRect, imageDisplayRect)
            }
        }
    }
}

/**
 * 拖拽手柄类型
 */
private enum class DragHandle {
    TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
    TOP, BOTTOM, LEFT, RIGHT,
    CENTER
}

/**
 * 计算图片在容器中的适配显示区域（Fit 模式）
 */
private fun calculateImageDisplayRect(
    containerWidth: Float,
    containerHeight: Float,
    imageWidth: Float,
    imageHeight: Float,
    contentPadding: Float = 0f
): Rect {
    val horizontalPadding = min(contentPadding, containerWidth / 2f)
    val verticalPadding = min(contentPadding, containerHeight / 2f)
    val availableWidth = (containerWidth - horizontalPadding * 2f).coerceAtLeast(1f)
    val availableHeight = (containerHeight - verticalPadding * 2f).coerceAtLeast(1f)
    val imageAspect = imageWidth / imageHeight
    val containerAspect = availableWidth / availableHeight

    val displayWidth: Float
    val displayHeight: Float

    if (imageAspect > containerAspect) {
        displayWidth = availableWidth
        displayHeight = availableWidth / imageAspect
    } else {
        displayHeight = availableHeight
        displayWidth = availableHeight * imageAspect
    }

    val offsetX = horizontalPadding + (availableWidth - displayWidth) / 2f
    val offsetY = verticalPadding + (availableHeight - displayHeight) / 2f

    return Rect(offsetX, offsetY, offsetX + displayWidth, offsetY + displayHeight)
}

/**
 * 检测触摸点对应的拖拽手柄
 */
private fun detectDragHandle(
    x: Float, y: Float,
    rect: RectF,
    horizontalSlop: Float,
    verticalSlop: Float
): DragHandle? {
    // Keep a center region even for a small crop. Otherwise overlapping corner/edge hit targets
    // make it impossible to select the move gesture.
    val xThreshold = min(horizontalSlop, rect.width() / 3f)
    val yThreshold = min(verticalSlop, rect.height() / 3f)

    // 四角
    if (abs(x - rect.left) <= xThreshold && abs(y - rect.top) <= yThreshold)
        return DragHandle.TOP_LEFT
    if (abs(x - rect.right) <= xThreshold && abs(y - rect.top) <= yThreshold)
        return DragHandle.TOP_RIGHT
    if (abs(x - rect.left) <= xThreshold && abs(y - rect.bottom) <= yThreshold)
        return DragHandle.BOTTOM_LEFT
    if (abs(x - rect.right) <= xThreshold && abs(y - rect.bottom) <= yThreshold)
        return DragHandle.BOTTOM_RIGHT

    // 四边
    if (abs(y - rect.top) <= yThreshold && x > rect.left && x < rect.right)
        return DragHandle.TOP
    if (abs(y - rect.bottom) <= yThreshold && x > rect.left && x < rect.right)
        return DragHandle.BOTTOM
    if (abs(x - rect.left) <= xThreshold && y > rect.top && y < rect.bottom)
        return DragHandle.LEFT
    if (abs(x - rect.right) <= xThreshold && y > rect.top && y < rect.bottom)
        return DragHandle.RIGHT

    // 内部 → 平移
    if (x > rect.left && x < rect.right && y > rect.top && y < rect.bottom)
        return DragHandle.CENTER

    return null
}

/**
 * 根据拖拽更新裁剪矩形
 */
private fun moveCropRect(
    rect: RectF,
    handle: DragHandle,
    dx: Float, dy: Float,
    fixedAspect: Float?,
    imageAspect: Float
): RectF {
    val minSize = 0.1f // 最小裁剪区域为图片的 10%
    val result = normalizeCropRect(rect, minSize)

    when (handle) {
        DragHandle.CENTER -> {
            val w = result.width()
            val h = result.height()
            val maxLeft = (1f - w).coerceAtLeast(0f)
            val maxTop = (1f - h).coerceAtLeast(0f)
            val newLeft = (result.left + dx).coerceIn(0f, maxLeft)
            val newTop = (result.top + dy).coerceIn(0f, maxTop)
            result.set(newLeft, newTop, newLeft + w, newTop + h)
        }
        else -> {
            if (fixedAspect != null) {
                moveWithFixedAspect(result, handle, dx, dy, fixedAspect, imageAspect, minSize)
            } else {
                moveWithFreeAspect(result, handle, dx, dy, minSize)
            }
        }
    }

    // 确保在边界内
    result.left = result.left.coerceIn(0f, 1f)
    result.top = result.top.coerceIn(0f, 1f)
    result.right = result.right.coerceIn(0f, 1f)
    result.bottom = result.bottom.coerceIn(0f, 1f)

    // 确保最小尺寸
    if (result.width() < minSize || result.height() < minSize) {
        return normalizeCropRect(rect, minSize)
    }

    return result
}

private fun normalizeCropRect(rect: RectF, minSize: Float = 0.1f): RectF {
    val rawLeft = min(rect.left.safeCropValue(0f), rect.right.safeCropValue(1f))
    val rawTop = min(rect.top.safeCropValue(0f), rect.bottom.safeCropValue(1f))
    val rawRight = max(rect.left.safeCropValue(0f), rect.right.safeCropValue(1f))
    val rawBottom = max(rect.top.safeCropValue(0f), rect.bottom.safeCropValue(1f))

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

/**
 * 自由比例拖拽
 */
private fun moveWithFreeAspect(
    rect: RectF,
    handle: DragHandle,
    dx: Float, dy: Float,
    minSize: Float
) {
    when (handle) {
        DragHandle.TOP_LEFT -> {
            rect.left = min(rect.left + dx, rect.right - minSize)
            rect.top = min(rect.top + dy, rect.bottom - minSize)
        }
        DragHandle.TOP_RIGHT -> {
            rect.right = max(rect.right + dx, rect.left + minSize)
            rect.top = min(rect.top + dy, rect.bottom - minSize)
        }
        DragHandle.BOTTOM_LEFT -> {
            rect.left = min(rect.left + dx, rect.right - minSize)
            rect.bottom = max(rect.bottom + dy, rect.top + minSize)
        }
        DragHandle.BOTTOM_RIGHT -> {
            rect.right = max(rect.right + dx, rect.left + minSize)
            rect.bottom = max(rect.bottom + dy, rect.top + minSize)
        }
        DragHandle.TOP -> {
            rect.top = min(rect.top + dy, rect.bottom - minSize)
        }
        DragHandle.BOTTOM -> {
            rect.bottom = max(rect.bottom + dy, rect.top + minSize)
        }
        DragHandle.LEFT -> {
            rect.left = min(rect.left + dx, rect.right - minSize)
        }
        DragHandle.RIGHT -> {
            rect.right = max(rect.right + dx, rect.left + minSize)
        }
        else -> {}
    }
}

/**
 * 固定比例拖拽
 * aspectRatio = targetW_ratio / targetH_ratio (裁剪比例，如 4:3 → 4/3)
 * imageAspect = image_w / image_h (原图宽高比)
 *
 * 裁剪框的归一化坐标中，实际宽高比 = (rect.width * imageWidth) / (rect.height * imageHeight)
 * 为了让裁剪结果的像素比 = aspectRatio，需要：
 *   rect.width / rect.height = aspectRatio / imageAspect
 */
private fun moveWithFixedAspect(
    rect: RectF,
    handle: DragHandle,
    dx: Float, dy: Float,
    targetAspect: Float,
    imageAspect: Float,
    minSize: Float
) {
    // 在归一化坐标中，保持 w/h = targetAspect / imageAspect
    val normalizedAspect = targetAspect / imageAspect

    when (handle) {
        DragHandle.TOP_LEFT -> {
            val newLeft = min(rect.left + dx, rect.right - minSize)
            val newWidth = rect.right - newLeft
            val newHeight = newWidth / normalizedAspect
            val newTop = rect.bottom - newHeight
            if (newTop >= 0f && newWidth >= minSize && newHeight >= minSize) {
                rect.left = newLeft
                rect.top = newTop
            }
        }
        DragHandle.TOP_RIGHT -> {
            val newRight = max(rect.right + dx, rect.left + minSize)
            val newWidth = newRight - rect.left
            val newHeight = newWidth / normalizedAspect
            val newTop = rect.bottom - newHeight
            if (newTop >= 0f && newWidth >= minSize && newHeight >= minSize) {
                rect.right = newRight
                rect.top = newTop
            }
        }
        DragHandle.BOTTOM_LEFT -> {
            val newLeft = min(rect.left + dx, rect.right - minSize)
            val newWidth = rect.right - newLeft
            val newHeight = newWidth / normalizedAspect
            val newBottom = rect.top + newHeight
            if (newBottom <= 1f && newWidth >= minSize && newHeight >= minSize) {
                rect.left = newLeft
                rect.bottom = newBottom
            }
        }
        DragHandle.BOTTOM_RIGHT -> {
            val newRight = max(rect.right + dx, rect.left + minSize)
            val newWidth = newRight - rect.left
            val newHeight = newWidth / normalizedAspect
            val newBottom = rect.top + newHeight
            if (newBottom <= 1f && newWidth >= minSize && newHeight >= minSize) {
                rect.right = newRight
                rect.bottom = newBottom
            }
        }
        DragHandle.TOP, DragHandle.BOTTOM -> {
            val primaryDy = if (handle == DragHandle.TOP) dy else dy
            val newTop = if (handle == DragHandle.TOP) min(rect.top + primaryDy, rect.bottom - minSize) else rect.top
            val newBottom = if (handle == DragHandle.BOTTOM) max(rect.bottom + primaryDy, rect.top + minSize) else rect.bottom
            val newHeight = newBottom - newTop
            val newWidth = newHeight * normalizedAspect
            val centerX = (rect.left + rect.right) / 2f
            val newLeft = centerX - newWidth / 2f
            val newRight = centerX + newWidth / 2f
            if (newLeft >= 0f && newRight <= 1f && newWidth >= minSize && newHeight >= minSize) {
                rect.top = newTop
                rect.bottom = newBottom
                rect.left = newLeft
                rect.right = newRight
            }
        }
        DragHandle.LEFT, DragHandle.RIGHT -> {
            val newLeft = if (handle == DragHandle.LEFT) min(rect.left + dx, rect.right - minSize) else rect.left
            val newRight = if (handle == DragHandle.RIGHT) max(rect.right + dx, rect.left + minSize) else rect.right
            val newWidth = newRight - newLeft
            val newHeight = newWidth / normalizedAspect
            val centerY = (rect.top + rect.bottom) / 2f
            val newTop = centerY - newHeight / 2f
            val newBottom = centerY + newHeight / 2f
            if (newTop >= 0f && newBottom <= 1f && newWidth >= minSize && newHeight >= minSize) {
                rect.left = newLeft
                rect.right = newRight
                rect.top = newTop
                rect.bottom = newBottom
            }
        }
        else -> {}
    }
}

/**
 * 绘制裁剪叠加效果
 */
private fun DrawScope.drawCropOverlay(
    cropRect: RectF,
    imageDisplayRect: Rect
) {
    val left = imageDisplayRect.left + cropRect.left * imageDisplayRect.width
    val top = imageDisplayRect.top + cropRect.top * imageDisplayRect.height
    val right = imageDisplayRect.left + cropRect.right * imageDisplayRect.width
    val bottom = imageDisplayRect.top + cropRect.bottom * imageDisplayRect.height

    val dimColor = Color.Black.copy(alpha = 0.6f)

    // 上方遮罩
    drawRect(dimColor, Offset(0f, 0f), Size(size.width, top))
    // 下方遮罩
    drawRect(dimColor, Offset(0f, bottom), Size(size.width, size.height - bottom))
    // 左侧遮罩
    drawRect(dimColor, Offset(0f, top), Size(left, bottom - top))
    // 右侧遮罩
    drawRect(dimColor, Offset(right, top), Size(size.width - right, bottom - top))

    // 裁剪框边框
    val borderColor = Color.White
    drawRect(
        borderColor,
        Offset(left, top),
        Size(right - left, bottom - top),
        style = Stroke(width = 3f)
    )

    // 三等分网格线
    val thirdWidth = (right - left) / 3f
    val thirdHeight = (bottom - top) / 3f
    val gridColor = Color.White.copy(alpha = 0.3f)

    // 竖线
    for (i in 1..2) {
        val x = left + thirdWidth * i
        drawLine(gridColor, Offset(x, top), Offset(x, bottom), strokeWidth = 2f)
    }
    // 横线
    for (i in 1..2) {
        val y = top + thirdHeight * i
        drawLine(gridColor, Offset(left, y), Offset(right, y), strokeWidth = 2f)
    }

    // 四角手柄
    val handleLength = 64f
    val handleWidth = 10f
    val handleColor = Color.White

    // 左上
    drawLine(handleColor, Offset(left - 1, top), Offset(left + handleLength, top), strokeWidth = handleWidth)
    drawLine(handleColor, Offset(left, top - 1), Offset(left, top + handleLength), strokeWidth = handleWidth)

    // 右上
    drawLine(handleColor, Offset(right + 1, top), Offset(right - handleLength, top), strokeWidth = handleWidth)
    drawLine(handleColor, Offset(right, top - 1), Offset(right, top + handleLength), strokeWidth = handleWidth)

    // 左下
    drawLine(handleColor, Offset(left - 1, bottom), Offset(left + handleLength, bottom), strokeWidth = handleWidth)
    drawLine(handleColor, Offset(left, bottom + 1), Offset(left, bottom - handleLength), strokeWidth = handleWidth)

    // 右下
    drawLine(handleColor, Offset(right + 1, bottom), Offset(right - handleLength, bottom), strokeWidth = handleWidth)
    drawLine(handleColor, Offset(right, bottom + 1), Offset(right, bottom - handleLength), strokeWidth = handleWidth)
}

/**
 * 根据目标比例计算居中的初始裁剪区域（归一化坐标 0-1）
 */
fun calculateInitialCropRect(
    imageWidth: Int,
    imageHeight: Int,
    aspectOption: CropAspectOption,
    cropBounds: RectF = RectF(0f, 0f, 1f, 1f),
    originalAspectRatio: Float = imageWidth.toFloat() / imageHeight
): RectF {
    if (aspectOption.isFree) {
        return RectF(cropBounds)
    }

    val targetAspect = if (aspectOption.isOriginal) {
        originalAspectRatio
    } else {
        aspectOption.getAspectRatioValue(imageWidth, imageHeight)
    } ?: return RectF(cropBounds)
    val imageAspect = imageWidth.toFloat() / imageHeight.toFloat()

    // 裁剪框在归一化坐标中的比例 = targetAspect / imageAspect
    val normalizedAspect = targetAspect / imageAspect

    val cropW: Float
    val cropH: Float

    val boundsAspect = cropBounds.width() / cropBounds.height()
    if (normalizedAspect > boundsAspect) {
        cropW = cropBounds.width()
        cropH = cropW / normalizedAspect
    } else {
        cropH = cropBounds.height()
        cropW = normalizedAspect
            .times(cropH)
    }

    val left = cropBounds.centerX() - cropW / 2f
    val top = cropBounds.centerY() - cropH / 2f

    return RectF(left, top, left + cropW, top + cropH)
}
