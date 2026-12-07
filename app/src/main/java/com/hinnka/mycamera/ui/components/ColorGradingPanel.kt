package com.hinnka.mycamera.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.model.ColorRecipeParams
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private enum class GradingRange {
    SHADOWS,
    MIDTONES,
    HIGHLIGHTS,
}

private data class GradingSelection(
    val hue: Float,
    val amount: Float,
    val luminance: Float,
)

private val GradingAccent = Color(0xFFB3E5FC)

@Composable
fun ColorGradingPanel(
    currentParams: ColorRecipeParams,
    onParamsChange: (ColorRecipeParams) -> Unit,
    modifier: Modifier = Modifier,
    onDragStateChange: (Boolean) -> Unit = {},
) {
    var selectedRange by remember { mutableStateOf(GradingRange.MIDTONES) }
    var isWheelDragging by remember { mutableStateOf(false) }
    var isSliderDragging by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val onDragStateChangeState by rememberUpdatedState(onDragStateChange)

    fun notifyDragging(wheel: Boolean, slider: Boolean) {
        isWheelDragging = wheel
        isSliderDragging = slider
        onDragStateChangeState(wheel || slider)
    }

    DisposableEffect(Unit) {
        onDispose {
            if (isWheelDragging || isSliderDragging) onDragStateChangeState(false)
        }
    }

    val rangeLabels = mapOf(
        GradingRange.SHADOWS to stringResource(R.string.recipe_param_shadows),
        GradingRange.MIDTONES to stringResource(R.string.recipe_grading_midtones),
        GradingRange.HIGHLIGHTS to stringResource(R.string.recipe_param_highlights),
    )
    val selected = currentParams.selectionFor(selectedRange)
    val selectedLabel = rangeLabels.getValue(selectedRange)
    val selectedColor = gradingColor(selected.hue, selected.amount)
    val hueDegrees = (selected.hue.coerceIn(0f, 1f) * 360f).roundToInt() % 360
    val satPercent = (selected.amount.coerceIn(0f, 1f) * 100f).roundToInt()

    val headerAlpha by animateFloatAsState(
        if (isWheelDragging || isSliderDragging) 0.14f else 1f,
        label = "gradingHeaderAlpha"
    )
    val wheelColumnAlpha by animateFloatAsState(
        if (isSliderDragging) 0.14f else 1f,
        label = "gradingWheelAlpha"
    )
    val slidersColumnAlpha by animateFloatAsState(
        if (isWheelDragging) 0.12f else 1f,
        label = "gradingSlidersAlpha"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 阴影 / 中间调 / 高光分段条（双击单段重置） + 底部三段色调预览
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(headerAlpha)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.045f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 3.dp, end = 3.dp, top = 3.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                GradingRange.entries.forEach { range ->
                    val selection = currentParams.selectionFor(range)
                    val isSelected = range == selectedRange
                    val isRangeModified = selection.amount > 0.005f || abs(selection.luminance) > 0.005f
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (isSelected) Color.White.copy(alpha = 0.14f) else Color.Transparent
                            )
                            .pointerInput(range, currentParams) {
                                detectTapGestures(
                                    onTap = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedRange = range
                                    },
                                    onDoubleTap = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onParamsChange(currentParams.resetRange(range))
                                    }
                                )
                            }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        selection.amount > 0.005f -> gradingColor(selection.hue, selection.amount)
                                        isRangeModified -> GradingAccent
                                        else -> Color.White.copy(alpha = 0.2f)
                                    }
                                )
                        )
                        Text(
                            text = rangeLabels.getValue(range),
                            color = if (isSelected) Color.White else Color.White.copy(alpha = 0.54f),
                            fontSize = 10.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(start = 5.dp),
                            maxLines = 1,
                        )
                    }
                }
            }

            GradingTonePreview(
                params = currentParams,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp),
            )
        }

        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wheelWidth = minOf(maxWidth * 0.42f, 152.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .width(wheelWidth)
                        .alpha(wheelColumnAlpha),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    GradingColorWheel(
                        hue = selected.hue,
                        amount = selected.amount,
                        contentDescription = selectedLabel,
                        onSelectionChange = { hue, amount ->
                            onParamsChange(currentParams.withSelection(selectedRange, hue, amount))
                        },
                        onReset = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onParamsChange(currentParams.withSelection(selectedRange, 0f, 0f))
                        },
                        onDragStateChange = { dragging ->
                            notifyDragging(wheel = dragging, slider = isSliderDragging)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f),
                    )

                    Text(
                        text = "H ${hueDegrees}° · S $satPercent",
                        color = if (satPercent > 0) selectedColor else Color.White.copy(alpha = 0.48f),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(slidersColumnAlpha),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val lumInt = (selected.luminance.coerceIn(-1f, 1f) * 100f).roundToInt()
                    val balInt = (currentParams.gradingBalance.coerceIn(-1f, 1f) * 100f).roundToInt()
                    val blendInt = (currentParams.gradingBlending.coerceIn(0f, 1f) * 100f).roundToInt()

                    RecipeSpectrumSlider(
                        label = stringResource(R.string.recipe_grading_luminance),
                        value = lumInt,
                        valueRange = -100..100,
                        defaultValue = 0,
                        valueText = formatSignedDisplayInt(lumInt, isSigned = true),
                        onValueChange = { next ->
                            onParamsChange(currentParams.withLuminance(selectedRange, (next / 100f).coerceIn(-1f, 1f)))
                        },
                        onReset = {
                            onParamsChange(currentParams.withLuminance(selectedRange, 0f))
                        },
                        accentColor = if (satPercent > 0) selectedColor else GradingAccent,
                        trackBrush = Brush.horizontalGradient(
                            colors = listOf(Color(0xFF1F2229), Color(0xFF6B707A), Color(0xFFE6E8EC))
                        ),
                        compact = true,
                        onDragStateChange = { dragging ->
                            notifyDragging(wheel = isWheelDragging, slider = dragging)
                        }
                    )

                    RecipeSpectrumSlider(
                        label = stringResource(R.string.recipe_grading_balance),
                        value = balInt,
                        valueRange = -100..100,
                        defaultValue = 0,
                        valueText = formatSignedDisplayInt(balInt, isSigned = true),
                        onValueChange = { next ->
                            onParamsChange(currentParams.copy(gradingBalance = (next / 100f).coerceIn(-1f, 1f)))
                        },
                        onReset = {
                            onParamsChange(currentParams.copy(gradingBalance = 0f))
                        },
                        accentColor = GradingAccent,
                        compact = true,
                        onDragStateChange = { dragging ->
                            notifyDragging(wheel = isWheelDragging, slider = dragging)
                        }
                    )

                    RecipeSpectrumSlider(
                        label = stringResource(R.string.recipe_grading_blending),
                        value = blendInt,
                        valueRange = 0..100,
                        defaultValue = 50,
                        valueText = "$blendInt",
                        onValueChange = { next ->
                            onParamsChange(currentParams.copy(gradingBlending = (next / 100f).coerceIn(0f, 1f)))
                        },
                        onReset = {
                            onParamsChange(currentParams.copy(gradingBlending = 0.5f))
                        },
                        accentColor = GradingAccent,
                        compact = true,
                        onDragStateChange = { dragging ->
                            notifyDragging(wheel = isWheelDragging, slider = dragging)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GradingColorWheel(
    hue: Float,
    amount: Float,
    contentDescription: String,
    onSelectionChange: (Float, Float) -> Unit,
    onReset: () -> Unit,
    onDragStateChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val currentHue by rememberUpdatedState(hue.coerceIn(0f, 1f))
    val currentAmount by rememberUpdatedState(amount.coerceIn(0f, 1f))
    val currentOnSelectionChange by rememberUpdatedState(onSelectionChange)
    val currentOnReset by rememberUpdatedState(onReset)
    val onDragStateChangeState by rememberUpdatedState(onDragStateChange)
    var isDragging by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            if (isDragging) onDragStateChangeState(false)
        }
    }

    fun emitSelection(rawHue: Float, rawAmount: Float) {
        val snappedSatInt = snapWithDetent(rawAmount.coerceIn(0f, 1f) * 100f, 0, 100)
        val prevSatInt = (currentAmount * 100f).roundToInt()
        if (snappedSatInt != prevSatInt) {
            when {
                snappedSatInt == 0 -> haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                Math.floorMod(snappedSatInt, DETENT_STEP) == 0 -> haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
        val snappedAmount = snappedSatInt / 100f
        val nextHue = if (snappedSatInt == 0) currentHue else rawHue.coerceIn(0f, 1f)
        currentOnSelectionChange(nextHue, snappedAmount)
    }

    Canvas(
        modifier = modifier
            .semantics {
                this.contentDescription = contentDescription
            }
            .pointerInput(Unit) {
                fun update(position: Offset) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = (minOf(size.width, size.height) / 2f - 8.dp.toPx()).coerceAtLeast(1f)
                    val markerAngle = currentHue * PI.toFloat() * 2f - PI.toFloat() / 2f
                    val markerCenter = Offset(
                        center.x + cos(markerAngle) * currentAmount * radius,
                        center.y + sin(markerAngle) * currentAmount * radius,
                    )
                    val markerHitRadius = minOf(22.dp.toPx(), minOf(size.width, size.height) * (22f / 184f))
                    if ((position - markerCenter).getDistance() <= markerHitRadius) {
                        return
                    }
                    val dx = position.x - center.x
                    val dy = position.y - center.y
                    val nextAmount = (sqrt(dx * dx + dy * dy) / radius).coerceIn(0f, 1f)
                    val rawAngle = atan2(dy, dx) + PI.toFloat() / 2f
                    val normalizedHue = (rawAngle / (PI.toFloat() * 2f) + 1f) % 1f
                    emitSelection(normalizedHue, nextAmount)
                }

                detectTapGestures(
                    onTap = ::update,
                    onDoubleTap = { currentOnReset() },
                )
            }
            .pointerInput(Unit) {
                var pointerStart = Offset.Zero
                var selectionStart = Offset.Zero
                detectDragGestures(
                    onDragStart = { position ->
                        isDragging = true
                        onDragStateChangeState(true)
                        pointerStart = position
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val radius = (minOf(size.width, size.height) / 2f - 8.dp.toPx()).coerceAtLeast(1f)
                        val angle = currentHue * PI.toFloat() * 2f - PI.toFloat() / 2f
                        val currentSelection = Offset(
                            cos(angle) * currentAmount * radius,
                            sin(angle) * currentAmount * radius,
                        )
                        val pointerSelection = position - center
                        val markerHitRadius = minOf(24.dp.toPx(), minOf(size.width, size.height) * (24f / 184f))
                        selectionStart = if ((pointerSelection - currentSelection).getDistance() <= markerHitRadius) {
                            currentSelection
                        } else {
                            pointerSelection
                        }
                    },
                    onDragEnd = {
                        isDragging = false
                        onDragStateChangeState(false)
                    },
                    onDragCancel = {
                        isDragging = false
                        onDragStateChangeState(false)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val radius = (minOf(size.width, size.height) / 2f - 8.dp.toPx()).coerceAtLeast(1f)
                        val pointerDelta = change.position - pointerStart
                        val nextVector = selectionStart + pointerDelta
                        val nextAmount = (sqrt(nextVector.x * nextVector.x + nextVector.y * nextVector.y) / radius).coerceIn(0f, 1f)
                        val rawAngle = atan2(nextVector.y, nextVector.x) + PI.toFloat() / 2f
                        val normalizedHue = (rawAngle / (PI.toFloat() * 2f) + 1f) % 1f
                        emitSelection(normalizedHue, nextAmount)
                    },
                )
            }
    ) {
        val inset = 8.dp.toPx()
        val diameter = minOf(size.width, size.height) - inset * 2f
        if (diameter <= 0f) return@Canvas
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = diameter / 2f
        val wheelTopLeft = Offset(center.x - radius, center.y - radius)
        val wheelSize = Size(diameter, diameter)
        val wheelAlpha = if (isDragging) 0.55f else 0.92f

        for (degree in 0 until 360 step 3) {
            drawArc(
                color = Color.hsv(degree.toFloat(), 0.78f, 1f).copy(alpha = wheelAlpha),
                startAngle = degree.toFloat() - 90f,
                sweepAngle = 4f,
                useCenter = true,
                topLeft = wheelTopLeft,
                size = wheelSize,
            )
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFE0E0E0).copy(alpha = wheelAlpha),
                    Color(0x00E0E0E0),
                ),
                center = center,
                radius = radius,
            ),
            radius = radius,
            center = center,
        )
        drawCircle(
            color = Color.Black.copy(alpha = 0.08f * wheelAlpha),
            radius = radius,
            center = center,
        )
        listOf(0.33f, 0.66f).forEach { fraction ->
            drawCircle(
                color = Color.White.copy(alpha = 0.16f),
                radius = radius * fraction,
                center = center,
                style = Stroke(width = 0.75.dp.toPx()),
            )
        }
        drawCircle(
            color = Color.White.copy(alpha = 0.36f),
            radius = radius,
            center = center,
            style = Stroke(width = 0.9.dp.toPx()),
        )

        val markerAngle = hue.coerceIn(0f, 1f) * PI.toFloat() * 2f - PI.toFloat() / 2f
        val markerRadius = amount.coerceIn(0f, 1f) * radius
        val markerCenter = Offset(
            center.x + cos(markerAngle) * markerRadius,
            center.y + sin(markerAngle) * markerRadius,
        )
        if (amount > 0.01f) {
            drawLine(
                color = Color.White.copy(alpha = 0.45f),
                start = center,
                end = markerCenter,
                strokeWidth = 1.dp.toPx()
            )
        }
        drawCircle(
            color = Color.Black.copy(alpha = 0.4f),
            radius = 10.5.dp.toPx(),
            center = markerCenter,
        )
        drawCircle(
            color = Color.White,
            radius = 8.dp.toPx(),
            center = markerCenter,
        )
        drawCircle(
            color = gradingColor(hue, amount),
            radius = 5.5.dp.toPx(),
            center = markerCenter,
        )
    }
}

@Composable
private fun GradingTonePreview(
    params: ColorRecipeParams,
    modifier: Modifier = Modifier,
) {
    val shadow = previewToneColor(
        hue = params.gradingShadowHue,
        amount = params.gradingShadowAmount,
        luminance = params.gradingShadowLuminance,
        neutral = 0.18f,
    )
    val midtone = previewToneColor(
        hue = params.gradingMidtoneHue,
        amount = params.gradingMidtoneAmount,
        luminance = params.gradingMidtoneLuminance,
        neutral = 0.50f,
    )
    val highlight = previewToneColor(
        hue = params.gradingHighlightHue,
        amount = params.gradingHighlightAmount,
        luminance = params.gradingHighlightLuminance,
        neutral = 0.84f,
    )
    val center = (0.5f - params.gradingBalance.coerceIn(-1f, 1f) * 0.22f)
        .coerceIn(0.28f, 0.72f)
    val transition = 0.025f + (0.18f - 0.025f) * params.gradingBlending.coerceIn(0f, 1f)
    val shadowEdge = center - 0.18f
    val highlightEdge = center + 0.18f
    val shadowBlendStart = (shadowEdge - transition).coerceIn(0f, 1f)
    val shadowBlendEnd = (shadowEdge + transition).coerceIn(0f, 1f)
    val highlightBlendStart = (highlightEdge - transition).coerceIn(0f, 1f)
    val highlightBlendEnd = (highlightEdge + transition).coerceIn(0f, 1f)

    Canvas(modifier = modifier.clip(RoundedCornerShape(4.dp))) {
        drawRoundRect(
            brush = Brush.horizontalGradient(
                colorStops = arrayOf(
                    0f to shadow,
                    shadowBlendStart to shadow,
                    shadowBlendEnd to midtone,
                    highlightBlendStart to midtone,
                    highlightBlendEnd to highlight,
                    1f to highlight,
                )
            ),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
        )
    }
}

private fun ColorRecipeParams.selectionFor(range: GradingRange): GradingSelection {
    return when (range) {
        GradingRange.SHADOWS -> GradingSelection(gradingShadowHue, gradingShadowAmount, gradingShadowLuminance)
        GradingRange.MIDTONES -> GradingSelection(gradingMidtoneHue, gradingMidtoneAmount, gradingMidtoneLuminance)
        GradingRange.HIGHLIGHTS -> GradingSelection(gradingHighlightHue, gradingHighlightAmount, gradingHighlightLuminance)
    }
}

private fun ColorRecipeParams.resetRange(range: GradingRange): ColorRecipeParams {
    return when (range) {
        GradingRange.SHADOWS -> copy(gradingShadowHue = 0f, gradingShadowAmount = 0f, gradingShadowLuminance = 0f)
        GradingRange.MIDTONES -> copy(gradingMidtoneHue = 0f, gradingMidtoneAmount = 0f, gradingMidtoneLuminance = 0f)
        GradingRange.HIGHLIGHTS -> copy(gradingHighlightHue = 0f, gradingHighlightAmount = 0f, gradingHighlightLuminance = 0f)
    }
}

private fun ColorRecipeParams.withSelection(
    range: GradingRange,
    hue: Float,
    amount: Float,
): ColorRecipeParams {
    val safeHue = hue.coerceIn(0f, 1f)
    val safeAmount = amount.coerceIn(0f, 1f)
    return when (range) {
        GradingRange.SHADOWS -> copy(gradingShadowHue = safeHue, gradingShadowAmount = safeAmount)
        GradingRange.MIDTONES -> copy(gradingMidtoneHue = safeHue, gradingMidtoneAmount = safeAmount)
        GradingRange.HIGHLIGHTS -> copy(gradingHighlightHue = safeHue, gradingHighlightAmount = safeAmount)
    }
}

private fun ColorRecipeParams.withLuminance(
    range: GradingRange,
    luminance: Float,
): ColorRecipeParams {
    val safeLuminance = luminance.coerceIn(-1f, 1f)
    return when (range) {
        GradingRange.SHADOWS -> copy(gradingShadowLuminance = safeLuminance)
        GradingRange.MIDTONES -> copy(gradingMidtoneLuminance = safeLuminance)
        GradingRange.HIGHLIGHTS -> copy(gradingHighlightLuminance = safeLuminance)
    }
}

private fun gradingColor(hue: Float, amount: Float): Color {
    return if (amount <= 0.001f) {
        Color.White
    } else {
        Color.hsv(
            hue = hue.coerceIn(0f, 1f) * 360f,
            saturation = (0.40f + amount.coerceIn(0f, 1f) * 0.45f),
            value = 1f,
        )
    }
}

private fun previewToneColor(
    hue: Float,
    amount: Float,
    luminance: Float,
    neutral: Float,
): Color {
    val base = Color(neutral, neutral, neutral, 1f)
    val tint = Color.hsv(hue.coerceIn(0f, 1f) * 360f, 0.72f, 1f)
    val safeAmount = amount.coerceIn(0f, 1f)
    val graded = lerp(base, tint, safeAmount * 0.55f)
    val luminanceShift = neutral * safeAmount * luminance.coerceIn(-1f, 1f) * GRADING_LUMINANCE_PREVIEW_STRENGTH
    return Color(
        red = (graded.red + luminanceShift).coerceIn(0f, 1f),
        green = (graded.green + luminanceShift).coerceIn(0f, 1f),
        blue = (graded.blue + luminanceShift).coerceIn(0f, 1f),
        alpha = 1f,
    )
}

private const val GRADING_LUMINANCE_PREVIEW_STRENGTH = 0.17f
