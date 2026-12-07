package com.hinnka.mycamera.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.model.RecipeParam
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val DETENT_STEP = 5
private const val DETENT_PLATEAU_HALF = 0.22f

/**
 * 将连续值映射到整数精度，同时在每 [step] 档位提供平滑的磁吸停留区。
 * 所有整数值均可精确到达，不会跳过任何整数。
 */
internal fun snapWithDetent(
    continuous: Float,
    minValue: Int,
    maxValue: Int,
    step: Int = DETENT_STEP,
): Int {
    val clamped = continuous.coerceIn(minValue.toFloat(), maxValue.toFloat())
    if (clamped >= maxValue.toFloat()) return maxValue
    if (clamped <= minValue.toFloat()) return minValue

    val stepF = step.toFloat()
    val cellStart = floor(clamped / stepF).toInt() * step
    val t = ((clamped - cellStart) / stepF).coerceIn(0f, 1f)
    val interiorCount = (step - 1).coerceAtLeast(1)

    val mapped = when {
        t < DETENT_PLATEAU_HALF -> cellStart
        t >= 1f - DETENT_PLATEAU_HALF -> cellStart + step
        else -> {
            val innerSpan = 1f - 2f * DETENT_PLATEAU_HALF
            val innerFraction = ((t - DETENT_PLATEAU_HALF) / innerSpan).coerceIn(0f, 0.9999f)
            val interiorOffset = (innerFraction * interiorCount).toInt().coerceIn(0, interiorCount - 1) + 1
            cellStart + interiorOffset
        }
    }
    return mapped.coerceIn(minValue, maxValue)
}

/**
 * 计算整数值在磁吸连续坐标系中的中心位置，保证起拖瞬间无跳变。
 */
internal fun detentCenterFor(
    value: Int,
    step: Int = DETENT_STEP,
): Float {
    val rem = Math.floorMod(value, step)
    if (rem == 0) return value.toFloat()
    val cellStart = value - rem
    val interiorCount = (step - 1).coerceAtLeast(1)
    val innerSpan = 1f - 2f * DETENT_PLATEAU_HALF
    val t = DETENT_PLATEAU_HALF + ((rem - 0.5f) / interiorCount.toFloat()) * innerSpan
    return cellStart + t * step
}

internal fun RecipeParam.usesSignedDisplayScale(): Boolean =
    (minValue < 0f && maxValue > 0f) ||
        (defaultValue > minValue && defaultValue < maxValue)

internal fun RecipeParam.displayIntRange(): IntRange = when {
    this == RecipeParam.EXPOSURE -> -20..20
    this == RecipeParam.LUT_INTENSITY -> 0..200
    usesSignedDisplayScale() -> -100..100
    else -> 0..100
}

internal fun RecipeParam.displayDefaultInt(): Int = when {
    this == RecipeParam.EXPOSURE -> 0
    this == RecipeParam.LUT_INTENSITY -> 100
    else -> 0
}

internal fun RecipeParam.toDisplayInt(rawValue: Float): Int {
    val value = clamp(rawValue)
    return when {
        this == RecipeParam.EXPOSURE -> (value * 10f).roundToInt().coerceIn(-20, 20)
        this == RecipeParam.LUT_INTENSITY -> (value * 100f).roundToInt().coerceIn(0, 200)
        !usesSignedDisplayScale() -> {
            val span = (maxValue - minValue).coerceAtLeast(0.0001f)
            ((value - minValue) / span * 100f).roundToInt().coerceIn(0, 100)
        }
        value >= defaultValue -> {
            val positiveSpan = (maxValue - defaultValue).coerceAtLeast(0.0001f)
            ((value - defaultValue) / positiveSpan * 100f).roundToInt().coerceIn(0, 100)
        }
        else -> {
            val negativeSpan = (defaultValue - minValue).coerceAtLeast(0.0001f)
            ((value - defaultValue) / negativeSpan * 100f).roundToInt().coerceIn(-100, 0)
        }
    }
}

internal fun RecipeParam.fromDisplayInt(displayValue: Int): Float {
    val range = displayIntRange()
    val clamped = displayValue.coerceIn(range.first, range.last)
    return when {
        this == RecipeParam.EXPOSURE -> clamp(clamped / 10f)
        this == RecipeParam.LUT_INTENSITY -> clamp(clamped / 100f)
        !usesSignedDisplayScale() -> {
            val fraction = (clamped / 100f).coerceIn(0f, 1f)
            clamp(minValue + (maxValue - minValue) * fraction)
        }
        clamped >= 0 -> {
            val fraction = (clamped / 100f).coerceIn(0f, 1f)
            clamp(defaultValue + fraction * (maxValue - defaultValue))
        }
        else -> {
            val fraction = (clamped / 100f).coerceIn(-1f, 0f)
            clamp(defaultValue + fraction * (defaultValue - minValue))
        }
    }
}

internal fun RecipeParam.formatDisplayInt(displayValue: Int): String = when (this) {
    RecipeParam.EXPOSURE -> {
        val ev = displayValue / 10f
        if (abs(ev) < 0.04f) "0.0" else String.format(Locale.getDefault(), "%+.1f", ev)
    }
    RecipeParam.LUT_INTENSITY -> "$displayValue%"
    else -> formatSignedDisplayInt(displayValue, isSigned = usesSignedDisplayScale())
}

internal fun formatSignedDisplayInt(value: Int, isSigned: Boolean): String =
    if (isSigned && value > 0) "+$value" else "$value"

internal fun RecipeParam.isModified(rawValue: Float): Boolean =
    toDisplayInt(rawValue) != displayDefaultInt()

/**
 * 无反相机精密刻度标尺：
 * - 100 级精度，每 5 档磁吸并触发触觉反馈
 * - 单击定位（带每 5 档磁吸），水平拖动平滑相对微调，双击归零
 * - 拖动时通过 [onDragStateChange] 触发全局透视模式
 */
@Composable
internal fun RecipePrecisionRuler(
    value: Int,
    valueRange: IntRange,
    defaultValue: Int = 0,
    onValueChange: (Int) -> Unit,
    onReset: () -> Unit,
    accentColor: Color,
    modifier: Modifier = Modifier,
    tickStep: Int = DETENT_STEP,
    majorTickStep: Int = 25,
    height: Dp = 36.dp,
    onDragStateChange: (Boolean) -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val paddingPx = with(density) { 14.dp.toPx() }

    val currentValState by rememberUpdatedState(value)
    val onValueChangeState by rememberUpdatedState(onValueChange)
    val onResetState by rememberUpdatedState(onReset)
    val onDragStateChangeState by rememberUpdatedState(onDragStateChange)

    var isDragging by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isDragging) onDragStateChangeState(false)
        }
    }

    val span = (valueRange.last - valueRange.first).coerceAtLeast(1)

    fun emitIfChanged(target: Int) {
        if (target != currentValState) {
            val feedback = when {
                target == defaultValue -> HapticFeedbackType.LongPress
                Math.floorMod(target, tickStep) == 0 -> HapticFeedbackType.TextHandleMove
                else -> null
            }
            feedback?.let { haptic.performHapticFeedback(it) }
            onValueChangeState(target)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .pointerInput(valueRange, defaultValue, tickStep) {
                detectTapGestures(
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onResetState()
                    },
                    onTap = { offset ->
                        val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
                        val fraction = ((offset.x - paddingPx) / innerWidth).coerceIn(0f, 1f)
                        val continuous = valueRange.first + fraction * span
                        val target = snapWithDetent(continuous, valueRange.first, valueRange.last, tickStep)
                        emitIfChanged(target)
                    }
                )
            }
            .pointerInput(valueRange, defaultValue, tickStep) {
                var accumulated = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        accumulated = detentCenterFor(currentValState, tickStep)
                        isDragging = true
                        onDragStateChangeState(true)
                    },
                    onDragEnd = {
                        isDragging = false
                        onDragStateChangeState(false)
                    },
                    onDragCancel = {
                        isDragging = false
                        onDragStateChangeState(false)
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
                        val deltaUnits = (dragAmount / innerWidth) * span
                        accumulated = (accumulated + deltaUnits)
                            .coerceIn(valueRange.first.toFloat(), valueRange.last.toFloat())
                        val target = snapWithDetent(accumulated, valueRange.first, valueRange.last, tickStep)
                        emitIfChanged(target)
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
            val centerY = size.height * 0.56f

            fun xFor(v: Float): Float =
                paddingPx + ((v - valueRange.first) / span.toFloat()).coerceIn(0f, 1f) * innerWidth

            val currentX = xFor(value.toFloat())
            val anchorX = xFor(defaultValue.toFloat())

            // 基准底线
            drawLine(
                color = Color.White.copy(alpha = 0.12f),
                start = Offset(paddingPx, centerY),
                end = Offset(size.width - paddingPx, centerY),
                strokeWidth = 1.dp.toPx(),
                cap = StrokeCap.Round
            )

            // 偏移高亮线段
            if (value != defaultValue) {
                drawLine(
                    color = accentColor.copy(alpha = 0.85f),
                    start = Offset(anchorX, centerY),
                    end = Offset(currentX, centerY),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // 每 5 档刻度线
            var tick = valueRange.first
            while (tick <= valueRange.last) {
                val x = xFor(tick.toFloat())
                val isAnchor = tick == defaultValue
                val isMajor = (tick - defaultValue) % majorTickStep == 0
                val isActiveRegion = if (value >= defaultValue) {
                    tick in defaultValue..value
                } else {
                    tick in value..defaultValue
                }

                val tickHeight = when {
                    isAnchor -> 13.dp.toPx()
                    isMajor -> 9.dp.toPx()
                    else -> 5.dp.toPx()
                }
                val tickWidth = when {
                    isAnchor -> 1.5.dp.toPx()
                    isMajor -> 1.15.dp.toPx()
                    else -> 0.85.dp.toPx()
                }
                val tickColor = when {
                    isAnchor -> Color.White.copy(alpha = 0.82f)
                    isActiveRegion -> accentColor.copy(alpha = if (isMajor) 0.72f else 0.42f)
                    isMajor -> Color.White.copy(alpha = 0.38f)
                    else -> Color.White.copy(alpha = 0.18f)
                }

                drawLine(
                    color = tickColor,
                    start = Offset(x, centerY - tickHeight / 2f),
                    end = Offset(x, centerY + tickHeight / 2f),
                    strokeWidth = tickWidth,
                    cap = StrokeCap.Round
                )
                tick += tickStep
            }

            // 零点/基准点顶部微小三角标
            val markerY = centerY - 11.dp.toPx()
            drawCircle(
                color = if (value == defaultValue) accentColor else Color.White.copy(alpha = 0.45f),
                radius = 1.6.dp.toPx(),
                center = Offset(anchorX, markerY)
            )

            // 当前游标指示针（精密纤细）
            val cursorHeight = if (isDragging) 20.dp.toPx() else 17.dp.toPx()
            val cursorWidth = if (isDragging) 3.dp.toPx() else 2.5.dp.toPx()
            drawLine(
                color = accentColor,
                start = Offset(currentX, centerY - cursorHeight / 2f),
                end = Offset(currentX, centerY + cursorHeight / 2f),
                strokeWidth = cursorWidth,
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * 去卡片化的光谱/精密滑轨：
 * - 用于 LCH、RGB 校准、色彩分级、滤镜强度
 * - 支持自定义彩色光谱渐变轨 [trackBrush]，视觉直觉明确
 * - 100 级精度 + 每 5 档磁吸 + 双击复位 + 拖动透视
 */
@Composable
internal fun RecipeSpectrumSlider(
    label: String,
    value: Int,
    valueRange: IntRange,
    valueText: String,
    onValueChange: (Int) -> Unit,
    onReset: () -> Unit,
    accentColor: Color,
    modifier: Modifier = Modifier,
    defaultValue: Int = 0,
    trackBrush: Brush? = null,
    tickStep: Int = DETENT_STEP,
    compact: Boolean = false,
    onDragStateChange: (Boolean) -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val paddingPx = with(density) { 8.dp.toPx() }

    val currentValState by rememberUpdatedState(value)
    val onValueChangeState by rememberUpdatedState(onValueChange)
    val onResetState by rememberUpdatedState(onReset)
    val onDragStateChangeState by rememberUpdatedState(onDragStateChange)

    var isDragging by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isDragging) onDragStateChangeState(false)
        }
    }

    val span = (valueRange.last - valueRange.first).coerceAtLeast(1)
    val isModified = value != defaultValue

    fun emitIfChanged(target: Int) {
        if (target != currentValState) {
            val feedback = when {
                target == defaultValue -> HapticFeedbackType.LongPress
                Math.floorMod(target, tickStep) == 0 -> HapticFeedbackType.TextHandleMove
                else -> null
            }
            feedback?.let { haptic.performHapticFeedback(it) }
            onValueChangeState(target)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(defaultValue) {
                detectTapGestures(
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onResetState()
                    }
                )
            },
        verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 3.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                color = if (isDragging || isModified) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.62f),
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = if (isDragging) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = valueText,
                color = if (isModified || isDragging) accentColor else Color.White.copy(alpha = 0.45f),
                fontSize = if (compact) 11.sp else 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 22.dp else 26.dp)
                .pointerInput(valueRange, defaultValue, tickStep) {
                    detectTapGestures(
                        onDoubleTap = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onResetState()
                        },
                        onTap = { offset ->
                            val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
                            val fraction = ((offset.x - paddingPx) / innerWidth).coerceIn(0f, 1f)
                            val continuous = valueRange.first + fraction * span
                            val target = snapWithDetent(continuous, valueRange.first, valueRange.last, tickStep)
                            emitIfChanged(target)
                        }
                    )
                }
                .pointerInput(valueRange, defaultValue, tickStep) {
                    var accumulated = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
                            val thumbX = paddingPx + ((currentValState - valueRange.first) / span.toFloat()) * innerWidth
                            val hitRadius = 22.dp.toPx()
                            accumulated = if (abs(startOffset.x - thumbX) <= hitRadius) {
                                detentCenterFor(currentValState, tickStep)
                            } else {
                                val fraction = ((startOffset.x - paddingPx) / innerWidth).coerceIn(0f, 1f)
                                valueRange.first + fraction * span
                            }
                            isDragging = true
                            onDragStateChangeState(true)
                            val target = snapWithDetent(accumulated, valueRange.first, valueRange.last, tickStep)
                            emitIfChanged(target)
                        },
                        onDragEnd = {
                            isDragging = false
                            onDragStateChangeState(false)
                        },
                        onDragCancel = {
                            isDragging = false
                            onDragStateChangeState(false)
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
                            accumulated = (accumulated + (dragAmount / innerWidth) * span)
                                .coerceIn(valueRange.first.toFloat(), valueRange.last.toFloat())
                            val target = snapWithDetent(accumulated, valueRange.first, valueRange.last, tickStep)
                            emitIfChanged(target)
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val innerWidth = (size.width - 2f * paddingPx).coerceAtLeast(1f)
                val centerY = size.height / 2f
                val trackHeight = if (trackBrush != null) 4.dp.toPx() else 2.5.dp.toPx()

                fun xFor(v: Float): Float =
                    paddingPx + ((v - valueRange.first) / span.toFloat()).coerceIn(0f, 1f) * innerWidth

                val currentX = xFor(value.toFloat())
                val anchorX = xFor(defaultValue.toFloat())

                if (trackBrush != null) {
                    drawRoundRect(
                        brush = trackBrush,
                        topLeft = Offset(paddingPx, centerY - trackHeight / 2f),
                        size = Size(innerWidth, trackHeight),
                        cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                    )
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.14f),
                        topLeft = Offset(paddingPx, centerY - trackHeight / 2f),
                        size = Size(innerWidth, trackHeight),
                        cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f),
                        style = Stroke(width = 0.6.dp.toPx())
                    )
                } else {
                    drawLine(
                        color = Color.White.copy(alpha = 0.16f),
                        start = Offset(paddingPx, centerY),
                        end = Offset(size.width - paddingPx, centerY),
                        strokeWidth = trackHeight,
                        cap = StrokeCap.Round
                    )
                    if (value != defaultValue) {
                        drawLine(
                            color = accentColor.copy(alpha = 0.9f),
                            start = Offset(anchorX, centerY),
                            end = Offset(currentX, centerY),
                            strokeWidth = trackHeight + 0.5.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }

                // 基准零点刻度记号
                val anchorTickH = 8.dp.toPx()
                drawLine(
                    color = Color.White.copy(alpha = 0.72f),
                    start = Offset(anchorX, centerY - anchorTickH / 2f),
                    end = Offset(anchorX, centerY + anchorTickH / 2f),
                    strokeWidth = 1.2.dp.toPx(),
                    cap = StrokeCap.Round
                )

                // 精密圆形滑块（带微妙暗描边保证在任意光谱上清晰可读）
                val thumbRadius = if (isDragging) 7.5.dp.toPx() else 6.dp.toPx()
                drawCircle(
                    color = Color.Black.copy(alpha = 0.45f),
                    radius = thumbRadius + 1.2.dp.toPx(),
                    center = Offset(currentX, centerY)
                )
                drawCircle(
                    color = Color.White,
                    radius = thumbRadius,
                    center = Offset(currentX, centerY)
                )
                if (isModified || isDragging) {
                    drawCircle(
                        color = accentColor,
                        radius = thumbRadius * 0.44f,
                        center = Offset(currentX, centerY)
                    )
                }
            }
        }
    }
}

internal data class RecipeDialEntry<T>(
    val id: T,
    val label: String,
    val valueText: String,
    val normalizedOffset: Float, // -1f..1f (双向) 或 0f..1f (单向)
    val isSigned: Boolean,
    val isModified: Boolean,
    val accentColor: Color,
    val dividerBefore: Boolean = false,
)

/**
 * 无反相机单行横滑环形表盘带：
 * - 外圈双向弧形进度直观呈现每个参数的偏移方向与幅度
 * - 圆心直读数值，底部 10sp 名称，单手横滑且高度极致收敛
 */
@Composable
internal fun <T> RecipeDialStrip(
    entries: List<RecipeDialEntry<T>>,
    selectedId: T,
    onSelect: (T) -> Unit,
    onReset: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        entries.forEach { entry ->
            if (entry.dividerBefore) {
                Box(
                    modifier = Modifier
                        .padding(horizontal = 3.dp)
                        .width(0.8.dp)
                        .height(26.dp)
                        .background(Color.White.copy(alpha = 0.12f))
                )
            }
            RecipeDialItem(
                entry = entry,
                isSelected = entry.id == selectedId,
                onClick = { onSelect(entry.id) },
                onDoubleClick = { onReset(entry.id) }
            )
        }
    }
}

@Composable
private fun <T> RecipeDialItem(
    entry: RecipeDialEntry<T>,
    isSelected: Boolean,
    onClick: () -> Unit,
    onDoubleClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val accent = entry.accentColor
    // 固定直径表盘内的数值采用按 dp 折算的字号，避免系统超大字号时撑破圆环
    val ringValueFontSize = with(density) { 10.5.dp.toSp() }

    Column(
        modifier = Modifier
            .widthIn(min = 50.dp)
            .pointerInput(entry.id) {
                detectTapGestures(
                    onTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDoubleClick()
                    }
                )
            }
            .padding(horizontal = 2.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier.size(42.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeWidth = if (isSelected) 2.2.dp.toPx() else 1.5.dp.toPx()
                val inset = strokeWidth / 2f + 1.dp.toPx()
                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                val topLeft = Offset(inset, inset)

                // 选中态极淡柔光底
                if (isSelected) {
                    drawCircle(
                        color = accent.copy(alpha = 0.12f),
                        radius = size.minDimension / 2f - 1.dp.toPx(),
                        center = center
                    )
                }

                // 底环
                drawArc(
                    color = Color.White.copy(alpha = if (isSelected) 0.24f else 0.12f),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth)
                )

                // 偏移进度弧（从顶部 12 点方向向正/负延伸）
                val sweep = if (entry.isSigned) {
                    entry.normalizedOffset.coerceIn(-1f, 1f) * 180f
                } else {
                    entry.normalizedOffset.coerceIn(0f, 1f) * 360f
                }
                if (abs(sweep) > 0.5f) {
                    drawArc(
                        color = if (isSelected) accent else accent.copy(alpha = 0.78f),
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                }
            }

            Text(
                text = entry.valueText,
                color = when {
                    isSelected -> accent
                    entry.isModified -> Color.White.copy(alpha = 0.94f)
                    else -> Color.White.copy(alpha = 0.55f)
                },
                style = TextStyle(
                    fontSize = ringValueFontSize,
                    lineHeight = ringValueFontSize,
                    fontWeight = if (isSelected || entry.isModified) FontWeight.SemiBold else FontWeight.Normal,
                    fontFamily = FontFamily.Monospace,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                maxLines = 1,
                softWrap = false,
            )
        }

        Text(
            text = entry.label,
            color = when {
                isSelected -> Color.White
                entry.isModified -> Color.White.copy(alpha = 0.72f)
                else -> Color.White.copy(alpha = 0.48f)
            },
            style = TextStyle(
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center,
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal enum class RecipeDockIcon {
    PALETTE,
    BASIC,
    CURVE,
    GRADING,
    LCH,
    CALIBRATION,
    STYLE_FX,
    REMARKS,
}

/**
 * 极简无反相机仪器风矢量图标（纯 Canvas 绘制，线宽统一 1.4dp）
 */
@Composable
internal fun RecipeToolVectorIcon(
    icon: RecipeDockIcon,
    tint: Color,
    modifier: Modifier = Modifier.size(18.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = 1.4.dp.toPx()
        val strokeStyle = Stroke(width = stroke, cap = StrokeCap.Round)

        when (icon) {
            RecipeDockIcon.PALETTE -> {
                val pad = w * 0.14f
                val boxSize = w - pad * 2f
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(pad, pad),
                    size = Size(boxSize, boxSize),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = strokeStyle
                )
                drawLine(tint.copy(alpha = 0.45f), Offset(w / 2f, pad + 2.dp.toPx()), Offset(w / 2f, h - pad - 2.dp.toPx()), stroke * 0.7f)
                drawLine(tint.copy(alpha = 0.45f), Offset(pad + 2.dp.toPx(), h / 2f), Offset(w - pad - 2.dp.toPx(), h / 2f), stroke * 0.7f)
                drawCircle(tint, radius = 2.dp.toPx(), center = Offset(w * 0.62f, h * 0.38f))
            }
            RecipeDockIcon.BASIC -> {
                val y1 = h * 0.28f
                val y2 = h * 0.50f
                val y3 = h * 0.72f
                val pad = w * 0.12f
                listOf(y1 to 0.35f, y2 to 0.68f, y3 to 0.46f).forEach { (y, ratio) ->
                    drawLine(tint, Offset(pad, y), Offset(w - pad, y), stroke, StrokeCap.Round)
                    val cx = pad + (w - pad * 2f) * ratio
                    drawCircle(tint, radius = 2.1.dp.toPx(), center = Offset(cx, y))
                }
            }
            RecipeDockIcon.CURVE -> {
                val pad = w * 0.14f
                drawLine(tint.copy(alpha = 0.3f), Offset(pad, h - pad), Offset(w - pad, pad), stroke * 0.8f, StrokeCap.Round)
                val path = Path().apply {
                    moveTo(pad, h - pad)
                    cubicTo(w * 0.34f, h * 0.85f, w * 0.62f, h * 0.15f, w - pad, pad)
                }
                drawPath(path, color = tint, style = strokeStyle)
                drawCircle(tint, radius = 1.6.dp.toPx(), center = Offset(pad, h - pad))
                drawCircle(tint, radius = 1.6.dp.toPx(), center = Offset(w - pad, pad))
            }
            RecipeDockIcon.GRADING -> {
                val r = w * 0.21f
                val offset = w * 0.17f
                val c = Offset(w / 2f, h * 0.54f)
                drawCircle(tint, r, Offset(c.x, c.y - offset * 1.05f), style = strokeStyle)
                drawCircle(tint, r, Offset(c.x - offset * 0.92f, c.y + offset * 0.55f), style = strokeStyle)
                drawCircle(tint, r, Offset(c.x + offset * 0.92f, c.y + offset * 0.55f), style = strokeStyle)
            }
            RecipeDockIcon.LCH -> {
                val r = w * 0.34f
                val center = Offset(w / 2f, h / 2f)
                for (i in 0 until 6) {
                    val angle = (i * 60.0) * PI / 180.0
                    val dotCenter = Offset(
                        center.x + (cos(angle) * r).toFloat(),
                        center.y + (sin(angle) * r).toFloat()
                    )
                    drawCircle(tint, radius = 1.7.dp.toPx(), center = dotCenter)
                }
                drawCircle(tint.copy(alpha = 0.6f), radius = 1.6.dp.toPx(), center = center)
            }
            RecipeDockIcon.CALIBRATION -> {
                val pad = w * 0.16f
                val cx = w / 2f
                val path = Path().apply {
                    moveTo(cx, pad)
                    lineTo(w - pad, h - pad)
                    lineTo(pad, h - pad)
                    close()
                }
                drawPath(path, color = tint, style = strokeStyle)
                drawCircle(tint, radius = 1.6.dp.toPx(), center = Offset(cx, h * 0.62f))
            }
            RecipeDockIcon.STYLE_FX -> {
                val cx = w / 2f
                val cy = h / 2f
                val rOut = w * 0.38f
                val rIn = w * 0.12f
                val path = Path().apply {
                    moveTo(cx, cy - rOut)
                    quadraticTo(cx + rIn, cy - rIn, cx + rOut, cy)
                    quadraticTo(cx + rIn, cy + rIn, cx, cy + rOut)
                    quadraticTo(cx - rIn, cy + rIn, cx - rOut, cy)
                    quadraticTo(cx - rIn, cy - rIn, cx, cy - rOut)
                    close()
                }
                drawPath(path, color = tint, style = strokeStyle)
            }
            RecipeDockIcon.REMARKS -> {
                val pad = w * 0.16f
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(pad, pad),
                    size = Size(w - pad * 2f, h - pad * 2f),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = strokeStyle
                )
                drawLine(tint, Offset(w * 0.30f, h * 0.40f), Offset(w * 0.70f, h * 0.40f), stroke * 0.9f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.30f, h * 0.60f), Offset(w * 0.58f, h * 0.60f), stroke * 0.9f, StrokeCap.Round)
            }
        }
    }
}
