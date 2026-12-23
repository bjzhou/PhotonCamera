package com.hinnka.mycamera.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.model.ColorPaletteMapper
import com.hinnka.mycamera.model.ColorPaletteState
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.EffectParams
import com.hinnka.mycamera.model.RecipeParam
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.accentContentColor
import kotlin.math.roundToInt

private val PaletteHorizontalInset = 14.dp
private val PaletteVerticalInset = 12.dp
private const val PaletteReferenceStepCount = 9

private enum class PaletteQuickParam(
    val titleRes: Int,
    val recipeParam: RecipeParam,
    val effectType: EffectType? = null,
    val accent: Color,
) {
    EXPOSURE(R.string.recipe_param_exposure, RecipeParam.EXPOSURE, null, Color(0xFFFFD45C)),
    VIGNETTE(R.string.recipe_param_vignette, RecipeParam.VIGNETTE, EffectType.VIGNETTE, Color(0xFFC18CFF)),
    FILM_GRAIN(R.string.recipe_param_film_grain, RecipeParam.FILM_GRAIN, EffectType.FILM_GRAIN, Color(0xFFB7B7B7)),
    BLOOM(R.string.recipe_param_bloom, RecipeParam.BLOOM, EffectType.BLOOM, Color(0xFFFFB86C)),
    CONTRAST(R.string.recipe_param_contrast, RecipeParam.CONTRAST, null, Color(0xFFC18CFF)),
    TEMPERATURE(R.string.recipe_param_temperature, RecipeParam.TEMPERATURE, null, Color(0xFFFF9D57)),
    HIGHLIGHTS(R.string.recipe_param_highlights, RecipeParam.HIGHLIGHTS, null, Color(0xFFFF8D74)),
}

@Composable
fun ColorRecipePalettePanel(
    currentParams: ColorRecipeParams,
    onParamsChange: (ColorRecipeParams) -> Unit,
    modifier: Modifier = Modifier,
    onParamChange: ((RecipeParam, Float) -> Unit)? = null,
    showEffects: Boolean = true,
    currentEffects: EffectParams? = null,
    onEffectsChange: ((EffectParams) -> Unit)? = null,
    onDragStateChange: (Boolean) -> Unit = {},
) {
    val paletteState = ColorPaletteMapper.deriveFromParams(currentParams).normalized()
    val satInt = RecipeParam.SATURATION.toDisplayInt(currentParams.saturation)
    val toneInt = RecipeParam.TONALITY.toDisplayInt(currentParams.tonality)
    val accentColor = AccentColor
    val haptic = LocalHapticFeedback.current

    var isPadDragging by remember { mutableStateOf(false) }
    var isQuickDragging by remember { mutableStateOf(false) }

    val quickOptions = remember(showEffects) {
        if (showEffects) {
            listOf(
                PaletteQuickParam.EXPOSURE,
                PaletteQuickParam.VIGNETTE,
                PaletteQuickParam.FILM_GRAIN,
                PaletteQuickParam.BLOOM,
            )
        } else {
            listOf(
                PaletteQuickParam.EXPOSURE,
                PaletteQuickParam.CONTRAST,
                PaletteQuickParam.TEMPERATURE,
                PaletteQuickParam.HIGHLIGHTS,
            )
        }
    }
    var selectedQuick by remember(quickOptions) { mutableStateOf(quickOptions.first()) }
    if (selectedQuick !in quickOptions) {
        selectedQuick = quickOptions.first()
    }

    val currentParamsState by rememberUpdatedState(currentParams)
    val onParamsChangeState by rememberUpdatedState(onParamsChange)
    val onDragStateChangeState by rememberUpdatedState(onDragStateChange)
    val satIntState by rememberUpdatedState(satInt)
    val toneIntState by rememberUpdatedState(toneInt)

    fun notifyDragging(pad: Boolean, quick: Boolean) {
        isPadDragging = pad
        isQuickDragging = quick
        onDragStateChangeState(pad || quick)
    }

    DisposableEffect(Unit) {
        onDispose {
            if (isPadDragging || isQuickDragging) onDragStateChangeState(false)
        }
    }

    fun applyPaletteInts(nextSat: Int, nextTone: Int) {
        if (nextSat == satIntState && nextTone == toneIntState) return
        val hitZero = (nextSat == 0 && satIntState != 0) || (nextTone == 0 && toneIntState != 0)
        val hitDetent = (nextSat != satIntState && Math.floorMod(nextSat, DETENT_STEP) == 0) ||
            (nextTone != toneIntState && Math.floorMod(nextTone, DETENT_STEP) == 0)
        when {
            hitZero -> haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            hitDetent -> haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        val nextX = (nextSat + 100) / 200f
        val nextY = (100 - nextTone) / 200f
        onParamsChangeState(
            ColorPaletteMapper.updatePaletteState(
                currentParamsState,
                ColorPaletteState(x = nextX, y = nextY).normalized()
            )
        )
    }

    fun resetPalette() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        onParamsChangeState(
            ColorPaletteMapper.updatePaletteState(currentParamsState, ColorPaletteState.DEFAULT)
        )
    }

    fun quickRawValue(option: PaletteQuickParam): Float {
        option.effectType?.let { effect ->
            return currentEffects?.let(effect::getValue) ?: effect.recipeParam.getValue(currentParams)
        }
        return option.recipeParam.getValue(currentParams)
    }

    fun setQuickRawValue(option: PaletteQuickParam, raw: Float) {
        option.effectType?.let { effect ->
            if (currentEffects != null && onEffectsChange != null) {
                onEffectsChange(effect.setValue(currentEffects, raw))
                return
            }
        }
        if (onParamChange != null) {
            onParamChange(option.recipeParam, raw)
        } else {
            onParamsChange(option.recipeParam.setValue(currentParams, raw))
        }
    }

    val toneLabel = stringResource(R.string.recipe_palette_tone)
    val saturationLabel = stringResource(R.string.recipe_param_saturation)
    val padAlpha by animateFloatAsState(if (isQuickDragging) 0.12f else 1f, label = "palettePadAlpha")
    val quickAlpha by animateFloatAsState(if (isPadDragging) 0.08f else 1f, label = "paletteQuickAlpha")
    val padBgAlpha by animateFloatAsState(if (isPadDragging) 0.28f else 0.92f, label = "palettePadBgAlpha")

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 全宽直觉调色触控板（无多余外圈坐标文字）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2.25f)
                .alpha(padAlpha)
                .semantics {
                    contentDescription =
                        "$toneLabel ${formatSignedDisplayInt(toneInt, true)}, " +
                        "$saturationLabel ${formatSignedDisplayInt(satInt, true)}"
                }
                .pointerInput(Unit) {
                    fun intsAt(position: Offset): Pair<Int, Int> {
                        val left = PaletteHorizontalInset.toPx()
                        val right = size.width - left
                        val top = PaletteVerticalInset.toPx()
                        val bottom = size.height - top
                        val xFrac = ((position.x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val yFrac = ((position.y - top) / (bottom - top).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val rawSat = -100f + xFrac * 200f
                        val rawTone = 100f - yFrac * 200f
                        return snapWithDetent(rawSat, -100, 100) to snapWithDetent(rawTone, -100, 100)
                    }

                    detectTapGestures(
                        onDoubleTap = { resetPalette() },
                        onTap = { position ->
                            val (nextSat, nextTone) = intsAt(position)
                            applyPaletteInts(nextSat, nextTone)
                        }
                    )
                }
                .pointerInput(Unit) {
                    var accSat = 0f
                    var accTone = 0f
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val left = PaletteHorizontalInset.toPx()
                            val right = size.width - left
                            val top = PaletteVerticalInset.toPx()
                            val bottom = size.height - top
                            val gridW = (right - left).coerceAtLeast(1f)
                            val gridH = (bottom - top).coerceAtLeast(1f)
                            val thumbX = left + ((satIntState + 100) / 200f) * gridW
                            val thumbY = top + ((100 - toneIntState) / 200f) * gridH
                            val hitR = 28.dp.toPx()
                            val nearThumb = (startOffset - Offset(thumbX, thumbY)).getDistance() <= hitR
                            if (nearThumb) {
                                accSat = detentCenterFor(satIntState)
                                accTone = detentCenterFor(toneIntState)
                            } else {
                                val xFrac = ((startOffset.x - left) / gridW).coerceIn(0f, 1f)
                                val yFrac = ((startOffset.y - top) / gridH).coerceIn(0f, 1f)
                                accSat = -100f + xFrac * 200f
                                accTone = 100f - yFrac * 200f
                            }
                            notifyDragging(pad = true, quick = false)
                            applyPaletteInts(
                                snapWithDetent(accSat, -100, 100),
                                snapWithDetent(accTone, -100, 100)
                            )
                        },
                        onDragEnd = { notifyDragging(pad = false, quick = isQuickDragging) },
                        onDragCancel = { notifyDragging(pad = false, quick = isQuickDragging) },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val left = PaletteHorizontalInset.toPx()
                            val top = PaletteVerticalInset.toPx()
                            val gridW = (size.width - left * 2f).coerceAtLeast(1f)
                            val gridH = (size.height - top * 2f).coerceAtLeast(1f)
                            accSat = (accSat + (dragAmount.x / gridW) * 200f).coerceIn(-100f, 100f)
                            accTone = (accTone - (dragAmount.y / gridH) * 200f).coerceIn(-100f, 100f)
                            applyPaletteInts(
                                snapWithDetent(accSat, -100, 100),
                                snapWithDetent(accTone, -100, 100)
                            )
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawTactilePalette(
                    x = paletteState.x,
                    y = paletteState.y,
                    accentColor = accentColor,
                    surfaceAlpha = padBgAlpha,
                    isDragging = isPadDragging,
                )
            }

            // 极简悬浮 HUD 读数（点击即可归零）
            val isPaletteModified = satInt != 0 || toneInt != 0
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 8.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = if (isPadDragging) 0.56f else 0.36f))
                    .clickable(enabled = isPaletteModified) { resetPalette() }
                    .padding(horizontal = 9.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PaletteHudPair(
                    label = toneLabel,
                    value = formatSignedDisplayInt(toneInt, true),
                    modified = toneInt != 0,
                    accentColor = accentColor
                )
                Box(
                    modifier = Modifier
                        .width(0.8.dp)
                        .height(10.dp)
                        .background(Color.White.copy(alpha = 0.22f))
                )
                PaletteHudPair(
                    label = saturationLabel,
                    value = formatSignedDisplayInt(satInt, true),
                    modified = satInt != 0,
                    accentColor = accentColor
                )
            }
        }

        // 一屏出片快捷微调条（曝光 / 晕影 / 颗粒 / 泛光）
        val activeQuickParam = selectedQuick.recipeParam
        val activeQuickInt = activeQuickParam.toDisplayInt(quickRawValue(selectedQuick))
        val activeQuickDefault = activeQuickParam.displayDefaultInt()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(quickAlpha),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickOptions.forEach { option ->
                        val isSelected = option == selectedQuick
                        val isOptModified = option.recipeParam.isModified(quickRawValue(option))
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) Color.White.copy(alpha = 0.14f)
                                    else Color.Transparent
                                )
                                .pointerInput(option) {
                                    detectTapGestures(
                                        onTap = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            selectedQuick = option
                                        },
                                        onDoubleTap = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            setQuickRawValue(option, option.recipeParam.defaultValue)
                                        }
                                    )
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isOptModified) {
                                Box(
                                    modifier = Modifier
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(option.accent)
                                )
                            }
                            Text(
                                text = stringResource(option.titleRes),
                                color = if (isSelected) Color.White else Color.White.copy(alpha = 0.52f),
                                fontSize = 10.5.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1
                            )
                        }
                    }
                }

                Text(
                    text = activeQuickParam.formatDisplayInt(activeQuickInt),
                    color = if (activeQuickInt != activeQuickDefault || isQuickDragging) {
                        selectedQuick.accent
                    } else {
                        Color.White.copy(alpha = 0.5f)
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1
                )
            }

            RecipePrecisionRuler(
                value = activeQuickInt,
                valueRange = activeQuickParam.displayIntRange(),
                defaultValue = activeQuickDefault,
                onValueChange = { nextInt ->
                    setQuickRawValue(selectedQuick, activeQuickParam.fromDisplayInt(nextInt))
                },
                onReset = {
                    setQuickRawValue(selectedQuick, activeQuickParam.defaultValue)
                },
                accentColor = selectedQuick.accent,
                tickStep = DETENT_STEP,
                majorTickStep = if (activeQuickParam == RecipeParam.EXPOSURE) 10 else 25,
                height = 30.dp,
                onDragStateChange = { dragging ->
                    notifyDragging(pad = isPadDragging, quick = dragging)
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun PaletteHudPair(
    label: String,
    value: String,
    modified: Boolean,
    accentColor: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.72f),
            fontSize = 10.sp,
            maxLines = 1
        )
        Text(
            text = value,
            color = if (modified) accentColor else Color.White.copy(alpha = 0.85f),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTactilePalette(
    x: Float,
    y: Float,
    accentColor: Color,
    surfaceAlpha: Float,
    isDragging: Boolean,
) {
    val corner = CornerRadius(12.dp.toPx(), 12.dp.toPx())
    val horizontalInset = PaletteHorizontalInset.toPx()
    val verticalInset = PaletteVerticalInset.toPx()
    val grid = Rect(
        left = horizontalInset,
        top = verticalInset,
        right = size.width - horizontalInset,
        bottom = size.height - verticalInset
    )

    // 主色调底图（拖动时淡隐便于透视下方实拍画面）
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(
                Color(0xFF6B7074).copy(alpha = surfaceAlpha),
                Color(0xFF8F7B70).copy(alpha = surfaceAlpha),
                Color(0xFFD9644A).copy(alpha = surfaceAlpha)
            )
        ),
        size = size,
        cornerRadius = corner
    )
    drawRoundRect(
        brush = Brush.verticalGradient(
            colorStops = arrayOf(
                0f to Color.White.copy(alpha = 0.36f * surfaceAlpha),
                0.48f to Color.Transparent,
                1f to Color(0xFF0A1014).copy(alpha = 0.74f * surfaceAlpha)
            )
        ),
        size = size,
        cornerRadius = corner
    )
    drawRoundRect(
        color = Color.White.copy(alpha = if (isDragging) 0.24f else 0.12f),
        size = size,
        cornerRadius = corner,
        style = Stroke(width = 0.8.dp.toPx())
    )

    val centerX = grid.left + grid.width * 0.5f
    val centerY = grid.top + grid.height * 0.5f

    // 中心基准十字线
    drawLine(
        color = Color.White.copy(alpha = 0.24f),
        start = Offset(centerX, grid.top),
        end = Offset(centerX, grid.bottom),
        strokeWidth = 0.9.dp.toPx()
    )
    drawLine(
        color = Color.White.copy(alpha = 0.24f),
        start = Offset(grid.left, centerY),
        end = Offset(grid.right, centerY),
        strokeWidth = 0.9.dp.toPx()
    )

    // 9x9 极细参考点阵
    for (row in 0 until PaletteReferenceStepCount) {
        for (column in 0 until PaletteReferenceStepCount) {
            val dotX = grid.left + grid.width * column / (PaletteReferenceStepCount - 1)
            val dotY = grid.top + grid.height * row / (PaletteReferenceStepCount - 1)
            val isOrigin = row == 4 && column == 4
            drawCircle(
                color = Color.White.copy(alpha = if (isOrigin) 0.76f else 0.34f),
                radius = if (isOrigin) 2.2.dp.toPx() else 1.15.dp.toPx(),
                center = Offset(dotX, dotY)
            )
        }
    }

    val selectedX = grid.left + grid.width * x.coerceIn(0f, 1f)
    val selectedY = grid.top + grid.height * y.coerceIn(0f, 1f)
    val thumbCenter = Offset(selectedX, selectedY)

    // 动态准星引导线
    drawLine(
        color = accentColor.copy(alpha = if (isDragging) 0.55f else 0.28f),
        start = Offset(selectedX, grid.top),
        end = Offset(selectedX, grid.bottom),
        strokeWidth = 0.9.dp.toPx()
    )
    drawLine(
        color = accentColor.copy(alpha = if (isDragging) 0.55f else 0.28f),
        start = Offset(grid.left, selectedY),
        end = Offset(grid.right, selectedY),
        strokeWidth = 0.9.dp.toPx()
    )

    // 触控点柔和光环 + 精密游标
    drawCircle(
        color = accentColor.copy(alpha = if (isDragging) 0.26f else 0.14f),
        radius = if (isDragging) 18.dp.toPx() else 14.dp.toPx(),
        center = thumbCenter
    )
    drawCircle(
        color = Color.Black.copy(alpha = 0.38f),
        radius = 10.5.dp.toPx(),
        center = thumbCenter
    )
    drawCircle(
        color = accentColor,
        radius = 8.5.dp.toPx(),
        center = thumbCenter
    )
    drawCircle(
        color = accentContentColor(accentColor).copy(alpha = 0.95f),
        radius = 3.5.dp.toPx(),
        center = thumbCenter
    )
}
