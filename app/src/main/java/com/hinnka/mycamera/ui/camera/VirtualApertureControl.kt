package com.hinnka.mycamera.ui.camera

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal val VirtualApertureStops = listOf(
    1.0f, 1.2f, 1.4f, 1.8f, 2.0f, 2.8f, 3.5f, 4.0f, 5.6f, 8.0f, 11f, 16f
)

private val VirtualApertureDialHeight = 54.dp
private val VirtualApertureStopSpacing = 40.dp

internal fun formatVirtualApertureFStop(aperture: Float): String {
    val rounded = aperture.roundToInt()
    return if (abs(aperture - rounded) < 0.001f) {
        rounded.toString()
    } else {
        String.format(Locale.US, "%.1f", aperture)
    }
}

private fun closestVirtualApertureStopIndex(aperture: Float): Int =
    VirtualApertureStops.indices.minByOrNull { abs(VirtualApertureStops[it] - aperture) } ?: 0

@Composable
internal fun VirtualApertureControl(
    aperture: Float,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onApertureChange: (Float) -> Unit,
    onBadgeBoundsChanged: (Rect?) -> Unit,
    onPanelBoundsChanged: (Rect?) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val virtualApertureLabel = stringResource(R.string.virtual_aperture)
    val apertureText = stringResource(
        R.string.virtual_aperture_viewfinder_hint,
        formatVirtualApertureFStop(aperture)
    )

    val badgeContainerColor by animateColorAsState(
        targetValue = if (expanded) Color.Black.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.45f),
        animationSpec = tween(160),
        label = "virtualApertureBadgeBg"
    )
    val badgeBorderColor by animateColorAsState(
        targetValue = if (expanded) AccentColor.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.30f),
        animationSpec = tween(160),
        label = "virtualApertureBadgeBorder"
    )
    val badgeContentColor by animateColorAsState(
        targetValue = if (expanded) AccentColor else Color.White,
        animationSpec = tween(160),
        label = "virtualApertureBadgeContent"
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "virtualApertureChevronRotation"
    )

    DisposableEffect(Unit) {
        onDispose {
            onBadgeBoundsChanged(null)
            onPanelBoundsChanged(null)
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleExpanded()
            },
            shape = RoundedCornerShape(14.dp),
            color = badgeContainerColor,
            border = BorderStroke(1.dp, badgeBorderColor),
            modifier = Modifier
                .onGloballyPositioned { coordinates ->
                    onBadgeBoundsChanged(coordinates.boundsInRoot())
                }
                .semantics {
                    role = Role.Button
                    contentDescription = virtualApertureLabel
                    stateDescription = apertureText
                }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ApertureBladeIcon(
                    tint = badgeContentColor,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = apertureText,
                    color = badgeContentColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(shadow = ViewfinderTextShadow),
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = AppIcons.ExpandMore,
                    contentDescription = null,
                    tint = badgeContentColor.copy(alpha = if (expanded) 1f else 0.78f),
                    modifier = Modifier
                        .size(13.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(
                animationSpec = tween(200, easing = FastOutSlowInEasing),
                expandFrom = Alignment.Top
            ) + fadeIn(tween(150)),
            exit = shrinkVertically(
                animationSpec = tween(160, easing = FastOutSlowInEasing),
                shrinkTowards = Alignment.Top
            ) + fadeOut(tween(120))
        ) {
            DisposableEffect(Unit) {
                onDispose { onPanelBoundsChanged(null) }
            }
            VirtualApertureDial(
                aperture = aperture,
                onApertureChange = onApertureChange,
                contentDescription = virtualApertureLabel,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                        onPanelBoundsChanged(coordinates.boundsInRoot())
                    }
            )
        }
    }
}

@Composable
private fun VirtualApertureDial(
    aperture: Float,
    onApertureChange: (Float) -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val stops = VirtualApertureStops
    val density = LocalDensity.current
    val stopSpacingPx = with(density) { VirtualApertureStopSpacing.toPx() }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val flingDecay = rememberSplineBasedDecay<Float>()
    val accentColor = AccentColor

    val onApertureChangeState by rememberUpdatedState(onApertureChange)
    val initialIndex = remember { closestVirtualApertureStopIndex(aperture) }
    var scrollIndex by remember { mutableFloatStateOf(initialIndex.toFloat()) }
    var selectedIndex by remember { mutableIntStateOf(initialIndex) }
    var isInteracting by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var viewportWidthPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(aperture, isInteracting) {
        if (!isInteracting) {
            val syncedIndex = closestVirtualApertureStopIndex(aperture)
            selectedIndex = syncedIndex
            scrollIndex = syncedIndex.toFloat()
        }
    }

    fun selectStop(index: Int) {
        val clamped = index.coerceIn(0, stops.lastIndex)
        if (clamped != selectedIndex) {
            selectedIndex = clamped
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onApertureChangeState(stops[clamped])
        }
    }

    fun animateToStop(targetIndex: Int) {
        val clamped = targetIndex.coerceIn(0, stops.lastIndex)
        settleJob?.cancel()
        var launchedJob: Job? = null
        launchedJob = scope.launch {
            isInteracting = true
            try {
                val anim = Animatable(scrollIndex)
                anim.animateTo(
                    targetValue = clamped.toFloat(),
                    animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
                ) {
                    scrollIndex = value
                    selectStop(value.roundToInt())
                }
                scrollIndex = clamped.toFloat()
                selectStop(clamped)
            } finally {
                if (settleJob === launchedJob) {
                    isInteracting = false
                    settleJob = null
                }
            }
        }
        settleJob = launchedJob
    }

    val stateLabel = stringResource(
        R.string.virtual_aperture_viewfinder_hint,
        formatVirtualApertureFStop(stops[selectedIndex])
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.Black.copy(alpha = 0.74f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier
            .height(VirtualApertureDialHeight)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription = stateLabel
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = selectedIndex.toFloat(),
                    range = 0f..stops.lastIndex.toFloat(),
                    steps = (stops.size - 2).coerceAtLeast(0)
                )
                setProgress { target ->
                    val targetIdx = target.roundToInt().coerceIn(0, stops.lastIndex)
                    animateToStop(targetIdx)
                    true
                }
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { viewportWidthPx = it.width }
                .pointerInput(stopSpacingPx) {
                    detectTapGestures { offset ->
                        val offsetFromCenter = offset.x - size.width / 2f
                        val tappedIndex = (scrollIndex + offsetFromCenter / stopSpacingPx)
                            .roundToInt()
                            .coerceIn(0, stops.lastIndex)
                        animateToStop(tappedIndex)
                    }
                }
                .pointerInput(stopSpacingPx) {
                    var velocityTracker: VelocityTracker? = null
                    detectHorizontalDragGestures(
                        onDragStart = {
                            settleJob?.cancel()
                            settleJob = null
                            isInteracting = true
                            velocityTracker = VelocityTracker()
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            velocityTracker?.addPointerInputChange(change)
                            val nextScroll = (scrollIndex - dragAmount / stopSpacingPx)
                                .coerceIn(0f, stops.lastIndex.toFloat())
                            scrollIndex = nextScroll
                            selectStop(nextScroll.roundToInt())
                        },
                        onDragEnd = {
                            val velocityPxPerSec = velocityTracker?.calculateVelocity()?.x ?: 0f
                            velocityTracker = null
                            val indexVelocity = -velocityPxPerSec / stopSpacingPx
                            val projected = flingDecay.calculateTargetValue(scrollIndex, indexVelocity)
                            val targetIndex = projected.roundToInt().coerceIn(0, stops.lastIndex)
                            animateToStop(targetIndex)
                        },
                        onDragCancel = {
                            velocityTracker = null
                            animateToStop(scrollIndex.roundToInt())
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val centerX = size.width / 2f
                val halfVisibleStops = (centerX / stopSpacingPx).coerceAtLeast(1f)
                val tickBaseY = 23.dp.toPx()

                // Fixed top center pointer needle
                val needleWidth = 2.dp.toPx()
                val needleHeight = 7.dp.toPx()
                drawRoundRect(
                    color = accentColor,
                    topLeft = Offset(centerX - needleWidth / 2f, 5.dp.toPx()),
                    size = Size(needleWidth, needleHeight),
                    cornerRadius = CornerRadius(needleWidth / 2f, needleWidth / 2f)
                )

                stops.indices.forEach { index ->
                    val delta = index - scrollIndex
                    val x = centerX + delta * stopSpacingPx
                    if (x >= -stopSpacingPx && x <= size.width + stopSpacingPx) {
                        val edgeAlpha = ((halfVisibleStops - abs(delta)) / 0.8f).coerceIn(0f, 1f)
                        val isActive = index == selectedIndex
                        val tickHeight = if (isActive) 9.dp.toPx() else 6.dp.toPx()
                        val tickStroke = if (isActive) 1.6.dp.toPx() else 1.dp.toPx()
                        val tickColor = if (isActive) {
                            accentColor.copy(alpha = edgeAlpha)
                        } else {
                            Color.White.copy(alpha = 0.55f * edgeAlpha)
                        }
                        drawLine(
                            color = tickColor,
                            start = Offset(x, tickBaseY - tickHeight),
                            end = Offset(x, tickBaseY),
                            strokeWidth = tickStroke,
                            cap = StrokeCap.Round
                        )
                    }

                    // Minor midpoint tick between adjacent stops
                    if (index < stops.lastIndex) {
                        val midDelta = (index + 0.5f) - scrollIndex
                        val midX = centerX + midDelta * stopSpacingPx
                        if (midX >= 0f && midX <= size.width) {
                            val midEdgeAlpha = ((halfVisibleStops - abs(midDelta)) / 0.8f).coerceIn(0f, 1f)
                            drawLine(
                                color = Color.White.copy(alpha = 0.25f * midEdgeAlpha),
                                start = Offset(midX, tickBaseY - 3.5.dp.toPx()),
                                end = Offset(midX, tickBaseY),
                                strokeWidth = 1.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }

            val halfVisibleStops = if (viewportWidthPx > 0) {
                (viewportWidthPx / 2f / stopSpacingPx).coerceAtLeast(1f)
            } else {
                4f
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                stops.forEachIndexed { index, stop ->
                    val delta = index - scrollIndex
                    val edgeAlpha = ((halfVisibleStops - abs(delta)) / 0.8f).coerceIn(0f, 1f)
                    if (edgeAlpha > 0.01f) {
                        val isActive = index == selectedIndex
                        Text(
                            text = formatVirtualApertureFStop(stop),
                            color = if (isActive) accentColor else Color.White.copy(alpha = 0.82f),
                            fontSize = if (isActive) 12.sp else 11.sp,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.graphicsLayer {
                                translationX = delta * stopSpacingPx
                                alpha = edgeAlpha
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ApertureBladeIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = (size.minDimension * 0.11f).coerceAtLeast(1f)
        val outerRadius = size.minDimension * 0.44f
        val innerRadius = outerRadius * 0.40f
        val tangentOffsetRad = acos((innerRadius / outerRadius).toDouble())

        drawCircle(
            color = tint,
            radius = outerRadius,
            center = center,
            style = Stroke(width = stroke)
        )

        for (i in 0 until 6) {
            val angle = i * (PI / 3.0)
            val endAngle = angle + tangentOffsetRad
            val start = Offset(
                x = center.x + (innerRadius * cos(angle)).toFloat(),
                y = center.y + (innerRadius * sin(angle)).toFloat()
            )
            val end = Offset(
                x = center.x + (outerRadius * cos(endAngle)).toFloat(),
                y = center.y + (outerRadius * sin(endAngle)).toFloat()
            )
            drawLine(
                color = tint,
                start = start,
                end = end,
                strokeWidth = stroke * 0.85f,
                cap = StrokeCap.Round
            )
        }
    }
}
