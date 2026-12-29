package com.hinnka.mycamera.ui.camera

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import com.hinnka.mycamera.raw.MonochromeToneStyle
import com.hinnka.mycamera.ui.components.CameraLookPanelSurface
import com.hinnka.mycamera.ui.components.CameraPanelGlassStyle
import com.hinnka.mycamera.ui.components.LiquidGlassBackdrop
import com.hinnka.mycamera.ui.components.RecipePrecisionRuler
import com.hinnka.mycamera.ui.components.liquidGlassBackground
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import kotlin.math.roundToInt

private val MonochromePanelCornerRadius = 16.dp
private val MonochromePanelShape = RoundedCornerShape(
    topStart = MonochromePanelCornerRadius,
    topEnd = MonochromePanelCornerRadius,
)
private val MonochromeDefaultClarityInt = (MonochromeConfig.DEFAULT_CLARITY * 100f).roundToInt()
private val MonochromeDefaultGrainInt = (MonochromeConfig.DEFAULT_GRAIN * 100f).roundToInt()

private enum class MonochromeScrubTarget {
    NONE,
    CLARITY,
    GRAIN,
}

internal fun MonochromeToneStyle.labelRes(): Int = when (this) {
    MonochromeToneStyle.STANDARD -> R.string.monochrome_curve_standard
    MonochromeToneStyle.HIGH_CONTRAST -> R.string.monochrome_curve_high_contrast
}

/**
 * Compact segmented tone-curve selector with miniature H&D curve icons (Standard vs High Contrast).
 */
@Composable
internal fun MonochromeToneStyleSelector(
    selectedStyle: MonochromeToneStyle,
    onStyleSelected: (MonochromeToneStyle) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showHeader: Boolean = false,
    useM3Theme: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val colorScheme = MaterialTheme.colorScheme
    val trackColor = if (useM3Theme) {
        colorScheme.surfaceContainerHigh
    } else {
        Color.Black.copy(alpha = 0.24f)
    }
    val trackBorderColor = if (useM3Theme) {
        colorScheme.outlineVariant.copy(alpha = 0.45f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val headerColor = if (useM3Theme) {
        colorScheme.onSurfaceVariant
    } else {
        Color.White.copy(alpha = 0.78f)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showHeader) {
            Text(
                text = stringResource(R.string.monochrome_tone_curve),
                color = headerColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(trackColor)
                .border(1.dp, trackBorderColor, RoundedCornerShape(10.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonochromeToneStyle.entries.forEach { style ->
                val selected = style == selectedStyle
                val pillBg by animateColorAsState(
                    targetValue = when {
                        selected && useM3Theme -> colorScheme.primaryContainer
                        selected -> AccentColor.copy(alpha = 0.24f)
                        else -> Color.Transparent
                    },
                    animationSpec = tween(150),
                    label = "monoCurvePillBg",
                )
                val pillBorder by animateColorAsState(
                    targetValue = when {
                        selected && useM3Theme -> colorScheme.primary.copy(alpha = 0.45f)
                        selected -> AccentColor.copy(alpha = 0.72f)
                        else -> Color.Transparent
                    },
                    animationSpec = tween(150),
                    label = "monoCurvePillBorder",
                )
                val contentColor by animateColorAsState(
                    targetValue = when {
                        selected && useM3Theme -> colorScheme.onPrimaryContainer
                        selected -> Color.White
                        useM3Theme -> colorScheme.onSurfaceVariant
                        else -> Color.White.copy(alpha = 0.68f)
                    },
                    animationSpec = tween(150),
                    label = "monoCurveContent",
                )
                val curveStrokeColor by animateColorAsState(
                    targetValue = when {
                        selected && useM3Theme -> colorScheme.primary
                        selected -> AccentColor
                        useM3Theme -> colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                        else -> Color.White.copy(alpha = 0.58f)
                    },
                    animationSpec = tween(150),
                    label = "monoCurveIcon",
                )

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(30.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(pillBg)
                        .border(1.dp, pillBorder, RoundedCornerShape(7.dp))
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onStyleSelected(style)
                            }
                        }
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Canvas(modifier = Modifier.size(15.dp)) {
                        val w = size.width
                        val h = size.height
                        val pad = 1.5.dp.toPx()
                        val left = pad
                        val right = w - pad
                        val top = pad
                        val bottom = h - pad
                        val spanW = right - left
                        val spanH = bottom - top

                        // Subtle linear reference diagonal
                        drawLine(
                            color = contentColor.copy(alpha = 0.22f),
                            start = Offset(left, bottom),
                            end = Offset(right, top),
                            strokeWidth = 0.9.dp.toPx(),
                        )

                        val path = Path().apply {
                            moveTo(left, bottom)
                            when (style) {
                                MonochromeToneStyle.STANDARD -> {
                                    cubicTo(
                                        left + spanW * 0.34f, bottom - spanH * 0.14f,
                                        left + spanW * 0.56f, top + spanH * 0.16f,
                                        right, top,
                                    )
                                }
                                MonochromeToneStyle.HIGH_CONTRAST -> {
                                    cubicTo(
                                        left + spanW * 0.48f, bottom + spanH * 0.02f,
                                        left + spanW * 0.44f, top - spanH * 0.02f,
                                        right, top,
                                    )
                                }
                            }
                        }
                        drawPath(
                            path = path,
                            color = curveStrokeColor,
                            style = Stroke(width = 1.65.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(style.labelRes()),
                        color = contentColor,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                    )
                }
            }
        }
    }
}

internal fun MonochromeOpticalFilter.labelRes(): Int = when (this) {
    MonochromeOpticalFilter.STANDARD -> R.string.monochrome_filter_standard
    MonochromeOpticalFilter.YELLOW -> R.string.monochrome_filter_yellow
    MonochromeOpticalFilter.ORANGE -> R.string.monochrome_filter_orange
    MonochromeOpticalFilter.RED -> R.string.monochrome_filter_red
    MonochromeOpticalFilter.GREEN -> R.string.monochrome_filter_green
}

private fun MonochromeOpticalFilter.glassColors(): Pair<Color, Color> = when (this) {
    MonochromeOpticalFilter.STANDARD -> Color(0xFFE5E7EB) to Color(0xFF8C929C)
    MonochromeOpticalFilter.YELLOW -> Color(0xFFFFE566) to Color(0xFFC99A18)
    MonochromeOpticalFilter.ORANGE -> Color(0xFFFFA544) to Color(0xFFD65E10)
    MonochromeOpticalFilter.RED -> Color(0xFFFF5A4E) to Color(0xFFA81D18)
    MonochromeOpticalFilter.GREEN -> Color(0xFF62D485) to Color(0xFF1E7E43)
}

/**
 * Optical glass filter disc selector styled after physical E39/E46 glass filters.
 * Reused across classic viewfinder, Material 3 look sheet, settings, and gallery RAW editor.
 */
@Composable
internal fun MonochromeOpticalFilterSelector(
    selectedFilter: MonochromeOpticalFilter,
    onFilterSelected: (MonochromeOpticalFilter) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showHeader: Boolean = true,
    useM3Theme: Boolean = false,
    applyViewfinderShadow: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (useM3Theme) colorScheme.primary else AccentColor
    val headerColor = if (useM3Theme) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.78f)
    val selectedTextColor = if (useM3Theme) colorScheme.onSurface else Color.White
    val unselectedTextColor = if (useM3Theme) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.68f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showHeader) {
            Text(
                text = stringResource(R.string.monochrome_optical_filter),
                color = headerColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                style = if (applyViewfinderShadow) {
                    LocalTextStyle.current.copy(shadow = ViewfinderTextShadow)
                } else {
                    LocalTextStyle.current
                },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonochromeOpticalFilter.entries.forEach { filter ->
                val selected = filter == selectedFilter
                val (glassTop, glassBottom) = filter.glassColors()
                val ringColor by animateColorAsState(
                    targetValue = if (selected) accent else Color.White.copy(alpha = if (useM3Theme) 0.22f else 0.26f),
                    animationSpec = tween(160),
                    label = "monoFilterRing",
                )
                val ringWidth by animateDpAsState(
                    targetValue = if (selected) 2.dp else 1.dp,
                    animationSpec = tween(160),
                    label = "monoFilterRingWidth",
                )
                val labelColor by animateColorAsState(
                    targetValue = if (selected) selectedTextColor else unselectedTextColor,
                    animationSpec = tween(160),
                    label = "monoFilterLabel",
                )
                val indicatorWidth by animateDpAsState(
                    targetValue = if (selected) 12.dp else 0.dp,
                    animationSpec = tween(180),
                    label = "monoFilterIndicator",
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onFilterSelected(filter)
                            }
                        }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    // Optical glass disc with metallic bezel + subtle top-left specular sheen
                    Box(
                        modifier = Modifier.size(34.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val outerRadius = size.minDimension / 2f
                            val strokePx = ringWidth.toPx()
                            val innerRadius = outerRadius - strokePx - 2.dp.toPx()

                            if (selected) {
                                drawCircle(
                                    color = accent.copy(alpha = 0.18f),
                                    radius = outerRadius,
                                )
                            }
                            drawCircle(
                                brush = Brush.linearGradient(
                                    colors = listOf(glassTop, glassBottom),
                                    start = Offset(0f, 0f),
                                    end = Offset(size.width, size.height),
                                ),
                                radius = innerRadius,
                            )
                            // Optical glass reflection highlight
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.42f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.36f, size.height * 0.32f),
                                    radius = innerRadius * 0.85f,
                                ),
                                radius = innerRadius,
                            )
                            // Bezel ring
                            drawCircle(
                                color = ringColor,
                                radius = outerRadius - strokePx * 0.5f,
                                style = Stroke(width = strokePx),
                            )
                        }
                    }

                    Text(
                        text = stringResource(filter.labelRes()),
                        color = labelColor,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = if (applyViewfinderShadow) {
                            LocalTextStyle.current.copy(shadow = ViewfinderTextShadow)
                        } else {
                            LocalTextStyle.current
                        },
                    )

                    Box(
                        modifier = Modifier
                            .height(2.dp)
                            .width(indicatorWidth)
                            .clip(CircleShape)
                            .background(if (selected) accent else Color.Transparent),
                    )
                }
            }
        }
    }
}

@Composable
private fun MonochromePrecisionParamRow(
    title: String,
    valueInt: Int,
    defaultInt: Int,
    valueRange: IntRange,
    signed: Boolean,
    accentColor: Color,
    titleColor: Color,
    mutedValueColor: Color,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
    onReset: () -> Unit,
    onDragStateChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val isModified = valueInt != defaultInt
    val formattedValue = if (signed && valueInt > 0) "+$valueInt" else "$valueInt"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(defaultInt, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onDoubleTap = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onReset()
                    },
                )
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(if (isModified) accentColor else titleColor.copy(alpha = 0.4f)),
                )
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AnimatedVisibility(
                    visible = isModified && enabled,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(120)),
                ) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.10f))
                            .clickable(enabled = enabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onReset()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.color_recipe_reset_all),
                            tint = titleColor.copy(alpha = 0.8f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
                Text(
                    text = formattedValue,
                    color = if (isModified) accentColor else mutedValueColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
                )
            }
        }

        RecipePrecisionRuler(
            value = valueInt,
            valueRange = valueRange,
            defaultValue = defaultInt,
            onValueChange = { if (enabled) onValueChange(it) },
            onReset = { if (enabled) onReset() },
            accentColor = accentColor,
            height = 32.dp,
            onDragStateChange = onDragStateChange,
        )
    }
}

/**
 * Classic LiquidGlass monochrome look panel aligned with [LutSelector] and [ColorRecipePanel].
 */
@Composable
internal fun MonochromeLookPanel(
    selectedFilter: MonochromeOpticalFilter,
    selectedToneStyle: MonochromeToneStyle,
    clarity: Float,
    grain: Float,
    onFilterSelected: (MonochromeOpticalFilter) -> Unit,
    onToneStyleSelected: (MonochromeToneStyle) -> Unit,
    onClarityChange: (Float) -> Unit,
    onGrainChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cameraBackdrop: LiquidGlassBackdrop? = null,
    cameraBackdropBottomLeft: Offset? = null,
) {
    val haptic = LocalHapticFeedback.current
    var scrubTarget by remember { mutableStateOf(MonochromeScrubTarget.NONE) }
    val isScrubbing = scrubTarget != MonochromeScrubTarget.NONE

    val clarityInt = (clarity * 100f).roundToInt().coerceIn(-100, 100)
    val grainInt = (grain * 100f).roundToInt().coerceIn(0, 100)
    val hasAnyModification = selectedFilter != MonochromeOpticalFilter.DEFAULT ||
        selectedToneStyle != MonochromeToneStyle.DEFAULT ||
        clarityInt != MonochromeDefaultClarityInt ||
        grainInt != MonochromeDefaultGrainInt

    val panelBgAlpha by animateFloatAsState(
        targetValue = if (isScrubbing) 0.14f else 1f,
        animationSpec = tween(140),
        label = "monoClassicBgAlpha",
    )
    val filterSectionAlpha by animateFloatAsState(
        targetValue = if (isScrubbing) 0.12f else 1f,
        animationSpec = tween(140),
        label = "monoClassicFilterAlpha",
    )
    val clarityRowAlpha by animateFloatAsState(
        targetValue = if (scrubTarget == MonochromeScrubTarget.GRAIN) 0.12f else 1f,
        animationSpec = tween(140),
        label = "monoClassicClarityAlpha",
    )
    val grainRowAlpha by animateFloatAsState(
        targetValue = if (scrubTarget == MonochromeScrubTarget.CLARITY) 0.12f else 1f,
        animationSpec = tween(140),
        label = "monoClassicGrainAlpha",
    )

    val backgroundModifier = if (cameraBackdrop != null) {
        Modifier.liquidGlassBackground(
            backdrop = cameraBackdrop,
            cornerRadius = MonochromePanelCornerRadius,
            openBottomEdge = true,
            style = CameraPanelGlassStyle,
            sampleBottomLeftInRoot = cameraBackdropBottomLeft,
        )
    } else {
        Modifier.background(CameraLookPanelSurface.copy(alpha = 0.92f))
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(MonochromePanelShape),
    ) {
        // LiquidGlass backdrop layer fades gracefully during precision scrubbing
        Box(
            modifier = Modifier
                .matchParentSize()
                .alpha(panelBgAlpha)
                .then(backgroundModifier),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Tone curve segmented selector + one-tap global reset
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(filterSectionAlpha),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MonochromeToneStyleSelector(
                    selectedStyle = selectedToneStyle,
                    onStyleSelected = onToneStyleSelected,
                    enabled = enabled,
                    showHeader = false,
                    useM3Theme = false,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(
                    visible = hasAnyModification && enabled,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(150)),
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.22f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                            .clickable(enabled = enabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onToneStyleSelected(MonochromeToneStyle.DEFAULT)
                                onFilterSelected(MonochromeOpticalFilter.DEFAULT)
                                onClarityChange(MonochromeConfig.DEFAULT_CLARITY)
                                onGrainChange(MonochromeConfig.DEFAULT_GRAIN)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.color_recipe_reset_all),
                            tint = Color.White.copy(alpha = 0.88f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            MonochromeOpticalFilterSelector(
                selectedFilter = selectedFilter,
                onFilterSelected = onFilterSelected,
                enabled = enabled,
                showHeader = false,
                useM3Theme = false,
                applyViewfinderShadow = true,
                modifier = Modifier.alpha(filterSectionAlpha),
            )

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.10f),
                modifier = Modifier.alpha(filterSectionAlpha),
            )

            MonochromePrecisionParamRow(
                title = stringResource(R.string.recipe_param_clarity),
                valueInt = clarityInt,
                defaultInt = MonochromeDefaultClarityInt,
                valueRange = -100..100,
                signed = true,
                accentColor = AccentColor,
                titleColor = Color.White.copy(alpha = 0.88f),
                mutedValueColor = Color.White.copy(alpha = 0.64f),
                enabled = enabled,
                onValueChange = { onClarityChange(it / 100f) },
                onReset = { onClarityChange(MonochromeConfig.DEFAULT_CLARITY) },
                onDragStateChange = { dragging ->
                    scrubTarget = if (dragging) MonochromeScrubTarget.CLARITY else MonochromeScrubTarget.NONE
                },
                modifier = Modifier.alpha(clarityRowAlpha),
            )

            MonochromePrecisionParamRow(
                title = stringResource(R.string.recipe_param_film_grain),
                valueInt = grainInt,
                defaultInt = MonochromeDefaultGrainInt,
                valueRange = 0..100,
                signed = false,
                accentColor = AccentColor,
                titleColor = Color.White.copy(alpha = 0.88f),
                mutedValueColor = Color.White.copy(alpha = 0.64f),
                enabled = enabled,
                onValueChange = { onGrainChange(it / 100f) },
                onReset = { onGrainChange(MonochromeConfig.DEFAULT_GRAIN) },
                onDragStateChange = { dragging ->
                    scrubTarget = if (dragging) MonochromeScrubTarget.GRAIN else MonochromeScrubTarget.NONE
                },
                modifier = Modifier.alpha(grainRowAlpha),
            )
        }
    }
}

/**
 * Material 3 Expressive monochrome look panel aligned with [M3LookPanel] and [ColorRecipePanel].
 */
@Composable
internal fun M3MonochromeLookPanel(
    selectedFilter: MonochromeOpticalFilter,
    selectedToneStyle: MonochromeToneStyle,
    clarity: Float,
    grain: Float,
    onFilterSelected: (MonochromeOpticalFilter) -> Unit,
    onToneStyleSelected: (MonochromeToneStyle) -> Unit,
    onClarityChange: (Float) -> Unit,
    onGrainChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val colorScheme = MaterialTheme.colorScheme
    var scrubTarget by remember { mutableStateOf(MonochromeScrubTarget.NONE) }
    val isScrubbing = scrubTarget != MonochromeScrubTarget.NONE

    val clarityInt = (clarity * 100f).roundToInt().coerceIn(-100, 100)
    val grainInt = (grain * 100f).roundToInt().coerceIn(0, 100)
    val hasAnyModification = selectedFilter != MonochromeOpticalFilter.DEFAULT ||
        selectedToneStyle != MonochromeToneStyle.DEFAULT ||
        clarityInt != MonochromeDefaultClarityInt ||
        grainInt != MonochromeDefaultGrainInt

    val surfaceAlpha by animateFloatAsState(
        targetValue = if (isScrubbing) 0.16f else 1f,
        animationSpec = tween(140),
        label = "monoM3SurfaceAlpha",
    )
    val filterSectionAlpha by animateFloatAsState(
        targetValue = if (isScrubbing) 0.12f else 1f,
        animationSpec = tween(140),
        label = "monoM3FilterAlpha",
    )
    val clarityRowAlpha by animateFloatAsState(
        targetValue = if (scrubTarget == MonochromeScrubTarget.GRAIN) 0.12f else 1f,
        animationSpec = tween(140),
        label = "monoM3ClarityAlpha",
    )
    val grainRowAlpha by animateFloatAsState(
        targetValue = if (scrubTarget == MonochromeScrubTarget.CLARITY) 0.12f else 1f,
        animationSpec = tween(140),
        label = "monoM3GrainAlpha",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = M3CameraShapeTokens.SheetTopShape,
        color = colorScheme.surfaceContainerLow.copy(alpha = surfaceAlpha),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(filterSectionAlpha),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MonochromeToneStyleSelector(
                    selectedStyle = selectedToneStyle,
                    onStyleSelected = onToneStyleSelected,
                    enabled = enabled,
                    showHeader = false,
                    useM3Theme = true,
                    modifier = Modifier.weight(1f),
                )
                AnimatedVisibility(
                    visible = hasAnyModification && enabled,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(150)),
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToneStyleSelected(MonochromeToneStyle.DEFAULT)
                            onFilterSelected(MonochromeOpticalFilter.DEFAULT)
                            onClarityChange(MonochromeConfig.DEFAULT_CLARITY)
                            onGrainChange(MonochromeConfig.DEFAULT_GRAIN)
                        },
                        enabled = enabled,
                        modifier = Modifier.size(32.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = colorScheme.surfaceContainerHigh,
                            contentColor = colorScheme.onSurfaceVariant,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.color_recipe_reset_all),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            MonochromeOpticalFilterSelector(
                selectedFilter = selectedFilter,
                onFilterSelected = onFilterSelected,
                enabled = enabled,
                showHeader = false,
                useM3Theme = true,
                applyViewfinderShadow = false,
                modifier = Modifier.alpha(filterSectionAlpha),
            )

            HorizontalDivider(
                color = colorScheme.outlineVariant.copy(alpha = 0.5f),
                modifier = Modifier.alpha(filterSectionAlpha),
            )

            MonochromePrecisionParamRow(
                title = stringResource(R.string.recipe_param_clarity),
                valueInt = clarityInt,
                defaultInt = MonochromeDefaultClarityInt,
                valueRange = -100..100,
                signed = true,
                accentColor = colorScheme.primary,
                titleColor = colorScheme.onSurface,
                mutedValueColor = colorScheme.onSurfaceVariant,
                enabled = enabled,
                onValueChange = { onClarityChange(it / 100f) },
                onReset = { onClarityChange(MonochromeConfig.DEFAULT_CLARITY) },
                onDragStateChange = { dragging ->
                    scrubTarget = if (dragging) MonochromeScrubTarget.CLARITY else MonochromeScrubTarget.NONE
                },
                modifier = Modifier.alpha(clarityRowAlpha),
            )

            MonochromePrecisionParamRow(
                title = stringResource(R.string.recipe_param_film_grain),
                valueInt = grainInt,
                defaultInt = MonochromeDefaultGrainInt,
                valueRange = 0..100,
                signed = false,
                accentColor = colorScheme.primary,
                titleColor = colorScheme.onSurface,
                mutedValueColor = colorScheme.onSurfaceVariant,
                enabled = enabled,
                onValueChange = { onGrainChange(it / 100f) },
                onReset = { onGrainChange(MonochromeConfig.DEFAULT_GRAIN) },
                onDragStateChange = { dragging ->
                    scrubTarget = if (dragging) MonochromeScrubTarget.GRAIN else MonochromeScrubTarget.NONE
                },
                modifier = Modifier.alpha(grainRowAlpha),
            )
        }
    }
}
