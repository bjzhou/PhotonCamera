package com.hinnka.mycamera.ui.camera

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraWhiteBalanceCalibration
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/** Parameters supported by the manual control ruler. */
enum class CameraParameter {
    EXPOSURE_COMPENSATION,
    SHUTTER_SPEED,
    APERTURE,
    ISO,
    FOCUS,
    WHITE_BALANCE
}

internal val CameraParameterRulerHeight = 64.dp
internal val ParameterRulerTickSpacing = 16.dp
private const val MIN_EXPOSURE_COMPENSATION_STEP_EV = 0.1f
private const val FOCUS_RULER_STEPS = 64
private const val MIN_FOCUS_RULER_STEP_METERS = 0.01

@Composable
fun ParameterRuler(
    parameter: CameraParameter,
    currentValue: Float,
    minValue: Float,
    maxValue: Float,
    isAdjustable: Boolean,
    isAutoMode: Boolean,
    showAutoButton: Boolean,
    showScale: Boolean = true,
    isAutoModeToggleEnabled: Boolean = true,
    valueStep: Float = 1f / 3f,
    discreteValues: List<Float>? = null,
    resetValue: Float? = null,
    showHyperfocalButton: Boolean = false,
    hyperfocalEnabled: Boolean = false,
    hyperfocalDistanceMeters: Float = 0f,
    onHyperfocalToggle: ((Boolean) -> Unit)? = null,
    onValueChange: (Float) -> Unit,
    onAutoModeToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isWhiteBalance = parameter == CameraParameter.WHITE_BALANCE
    val scaleValues = remember(parameter, minValue, maxValue, valueStep, discreteValues) {
        discreteValues?.takeIf { it.isNotEmpty() } ?: getScaleValues(parameter, minValue, maxValue, valueStep)
    }
    val accentColor = AccentColor
    var selectedValue by remember(parameter, scaleValues) { mutableFloatStateOf(currentValue) }
    var scrollIndex by remember(parameter, scaleValues) {
        mutableFloatStateOf(closestScaleIndex(scaleValues, currentValue).toFloat())
    }
    var isInteracting by remember(parameter, scaleValues) { mutableStateOf(false) }
    var flingJob by remember(parameter, scaleValues) { mutableStateOf<Job?>(null) }
    val currentValueState by rememberUpdatedState(currentValue)
    val canReset = resetValue != null
    val resetValueState by rememberUpdatedState(resetValue)
    val canAdjust = showScale && isAdjustable && scaleValues.size > 1
    val autoModeState by rememberUpdatedState(isAutoMode)
    val onValueChangeState by rememberUpdatedState(onValueChange)
    val haptic = LocalHapticFeedback.current
    val flingDecay = rememberSplineBasedDecay<Float>()

    LaunchedEffect(currentValue, isInteracting, parameter, scaleValues) {
        // The ruler owns the position through both the drag and the fling.
        if (!isInteracting) {
            selectedValue = currentValue
            scrollIndex = closestScaleIndex(scaleValues, currentValue).toFloat()
        }
    }

    fun selectValue(value: Float, force: Boolean = false) {
        val clamped = value.coerceIn(minValue, maxValue)
        val changed = clamped != selectedValue
        selectedValue = clamped
        if (changed) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        // Manual setters also leave auto mode, including when the selected value is unchanged.
        if (changed || force || autoModeState || clamped != currentValueState) {
            onValueChangeState(clamped)
        }
    }

    fun moveRuler(index: Float) {
        val previousIndex = scrollIndex.roundToInt()
        scrollIndex = index.coerceIn(0f, scaleValues.lastIndex.toFloat())
        val nextIndex = scrollIndex.roundToInt()
        // Keep the metered white balance until scrolling actually selects a Kelvin step.
        if (isWhiteBalance && previousIndex == nextIndex) return
        val value = scaleValues[nextIndex]
        if (value != selectedValue) selectValue(value)
    }

    fun settleRuler() {
        flingJob = null
        scrollIndex = scrollIndex.roundToInt().toFloat()
        isInteracting = false
    }

    fun stopMotion() {
        flingJob?.cancel()
        settleRuler()
    }

    suspend fun animateFling(velocity: Float, spacing: Float) {
        val position = Animatable(scrollIndex * spacing)
        position.updateBounds(0f, scaleValues.lastIndex * spacing)
        position.animateDecay(velocity, flingDecay) { moveRuler(value / spacing) }
        val target = scrollIndex.roundToInt() * spacing
        if (position.value != target) {
            position.animateTo(target) { moveRuler(value / spacing) }
        }
        settleRuler()
    }

    val displayedValue = if (isInteracting) selectedValue else currentValue
    val displayedValueLabel = formatParameterValue(parameter, displayedValue)
    Row(
        modifier = modifier.fillMaxWidth().height(CameraParameterRulerHeight)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (showAutoButton) {
            RulerModeButton(
                selected = isAutoMode,
                enabled = isAutoModeToggleEnabled,
                role = if (isWhiteBalance) Role.Button else Role.Switch,
                onClick = {
                    stopMotion()
                    onAutoModeToggle()
                }
            ) {
                Text(
                    text = stringResource(
                        if (isWhiteBalance) R.string.camera_white_balance_auto else R.string.camera_parameter_auto
                    ),
                    modifier = if (isWhiteBalance) Modifier.padding(horizontal = 8.dp) else Modifier,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        if (showHyperfocalButton && onHyperfocalToggle != null) {
            RulerModeButton(
                selected = hyperfocalEnabled,
                onClick = {
                    stopMotion()
                    onHyperfocalToggle(!hyperfocalEnabled)
                },
                modifier = Modifier.width(64.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.camera_hyperfocal_label),
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (hyperfocalEnabled && hyperfocalDistanceMeters > 0f) {
                        Text(
                            formatHyperfocalDistance(hyperfocalDistanceMeters),
                            fontSize = 9.sp,
                            lineHeight = 11.sp
                        )
                    }
                }
            }
        }
        Box(
            modifier = Modifier.weight(1f).fillMaxHeight().clipToBounds()
                .semantics {
                    stateDescription = displayedValueLabel
                    if (showScale) {
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            closestScaleIndex(scaleValues, displayedValue).toFloat(),
                            0f..scaleValues.lastIndex.toFloat(),
                            (scaleValues.size - 2).coerceAtLeast(0)
                        )
                    }
                    if (canAdjust) {
                        setProgress { index ->
                            stopMotion()
                            selectValue(scaleValues[index.roundToInt().coerceIn(scaleValues.indices)], force = true)
                            true
                        }
                    }
                }
                .pointerInput(parameter, scaleValues, canReset, canAdjust) {
                    if (!canAdjust) return@pointerInput
                    detectTapGestures(
                        onDoubleTap = if (canReset) {
                            {
                                resetValueState?.let { selectValue(it, force = true) }
                            }
                        } else null,
                        onTap = onTap@{ position ->
                            if (isInteracting) return@onTap
                            val index = (scrollIndex + (position.x - size.width / 2f) /
                                ParameterRulerTickSpacing.toPx()).roundToInt().coerceIn(scaleValues.indices)
                            selectValue(scaleValues[index], force = true)
                        }
                    )
                }
                .pointerInput(parameter, scaleValues, canAdjust, flingDecay) {
                    if (!canAdjust) return@pointerInput
                    val spacing = ParameterRulerTickSpacing.toPx()
                    val velocityTracker = VelocityTracker()
                    val maxSpeed = viewConfiguration.maximumFlingVelocity
                    val maxVelocity = Velocity(maxSpeed, maxSpeed)
                    try {
                        coroutineScope {
                            detectDragGestures(
                                orientationLock = Orientation.Horizontal,
                                shouldAwaitTouchSlop = { flingJob?.isActive != true },
                                onDragStart = { down, _, _ ->
                                    flingJob?.cancel()
                                    flingJob = null
                                    velocityTracker.addPointerInputChange(down)
                                    if (!isInteracting) {
                                        isInteracting = true
                                        scrollIndex = closestScaleIndex(scaleValues, currentValueState).toFloat()
                                        if (isWhiteBalance) {
                                            selectedValue = currentValueState
                                        } else {
                                            selectValue(scaleValues[scrollIndex.roundToInt()], force = true)
                                        }
                                    }
                                },
                                onDragEnd = onDragEnd@{ up ->
                                    if (!isInteracting) return@onDragEnd
                                    velocityTracker.addPointerInputChange(up)
                                    val velocity = -velocityTracker.calculateVelocity(maxVelocity).x
                                    if (abs(velocity) <= viewConfiguration.minimumFlingVelocity) {
                                        settleRuler()
                                    } else {
                                        flingJob = launch { animateFling(velocity, spacing) }
                                    }
                                },
                                onDragCancel = { stopMotion() },
                                onDrag = { change, delta ->
                                    if (!change.changedToDownIgnoreConsumed()) {
                                        velocityTracker.addPointerInputChange(change)
                                    }
                                    if (isInteracting) moveRuler(scrollIndex - delta.x / spacing)
                                },
                            )
                        }
                    } finally {
                        stopMotion()
                    }
                },
            contentAlignment = Alignment.TopCenter
        ) {
            Text(
                text = displayedValueLabel,
                modifier = Modifier.padding(top = 3.dp),
                color = AccentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(shadow = ViewfinderTextShadow),
                maxLines = 1,
                softWrap = false
            )
            if (showScale) Canvas(Modifier.fillMaxSize()) {
                val center = size.width / 2f
                val spacing = ParameterRulerTickSpacing.toPx()
                val baseline = size.height - 9.dp.toPx()
                drawLine(
                    Color.White.copy(alpha = 0.12f),
                    Offset(0f, baseline), Offset(size.width, baseline), 1.dp.toPx()
                )
                scaleValues.indices.forEach { index ->
                    val x = center + (index - scrollIndex) * spacing
                    if (x !in 0f..size.width) return@forEach
                    val edgeAlpha = (1f - abs(x - center) / center.coerceAtLeast(1f)).coerceIn(0f, 1f)
                    val major = index % 5 == 0 || index == scaleValues.lastIndex
                    drawLine(
                        color = Color.White.copy(alpha = (0.15f + 0.55f * edgeAlpha) * if (isAdjustable) 1f else 0.5f),
                        start = Offset(x, baseline - if (major) 17.dp.toPx() else 9.dp.toPx()),
                        end = Offset(x, baseline),
                        strokeWidth = 1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                drawLine(
                    accentColor,
                    Offset(center, baseline - 23.dp.toPx()), Offset(center, baseline + 2.dp.toPx()),
                    2.dp.toPx(), StrokeCap.Round
                )
            }
        }
    }
}

@Composable
private fun RulerModeButton(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Switch,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.defaultMinSize(minWidth = 44.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .then(
                if (role == Role.Button) {
                    Modifier.selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
                } else {
                    Modifier.toggleable(value = selected, enabled = enabled, role = role, onValueChange = { onClick() })
                }
            )
            .padding(horizontal = 6.dp, vertical = 10.dp)
            .border(1.dp, if (selected) AccentColor else Color.White.copy(alpha = 0.3f), CircleShape)
            .background(if (selected) AccentColor else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides when {
                !enabled -> Color.White.copy(alpha = 0.3f)
                selected -> OnAccentColor
                else -> Color.White
            },
            content = content
        )
    }
}

@Composable
internal fun formatHyperfocalDistance(distanceMeters: Float): String = if (distanceMeters >= 1f) {
    stringResource(R.string.camera_hyperfocal_distance_meters, distanceMeters)
} else {
    stringResource(R.string.camera_hyperfocal_distance_centimeters, (distanceMeters * 100).roundToInt())
}

internal fun closestScaleIndex(values: List<Float>, value: Float): Int =
    values.indices.minByOrNull { abs(values[it] - value) } ?: 0

@Composable
internal fun formatParameterValue(parameter: CameraParameter, value: Float): String = when (parameter) {
    CameraParameter.EXPOSURE_COMPENSATION -> when {
        abs(value) < 0.05f -> "0"
        value > 0f -> String.format("+%.1f", value)
        else -> String.format("%.1f", value)
    }
    CameraParameter.SHUTTER_SPEED -> formatShutterSpeedValue(value.toLong())
    CameraParameter.APERTURE -> if (value > 0f) formatPhysicalAperture(value) else stringResource(R.string.unknown)
    CameraParameter.ISO -> value.roundToInt().toString()
    CameraParameter.WHITE_BALANCE -> if (value > 0f) {
        stringResource(R.string.camera_white_balance_kelvin, value.roundToInt())
    } else {
        stringResource(R.string.camera_white_balance_auto)
    }
    CameraParameter.FOCUS -> formatFocusDistance(value)
}

internal fun getScaleValues(parameter: CameraParameter, minValue: Float, maxValue: Float, valueStep: Float): List<Float> {
    if (maxValue <= minValue) return listOf(minValue)
    return when (parameter) {
        CameraParameter.APERTURE -> listOf(minValue)

        CameraParameter.EXPOSURE_COMPENSATION -> {
            val minIndex = (minValue / valueStep).roundToInt()
            val maxIndex = (maxValue / valueStep).roundToInt()
            val stepsPerTick = ceil(MIN_EXPOSURE_COMPENSATION_STEP_EV / valueStep).toInt().coerceAtLeast(1)
            buildList {
                add(minValue)
                for (tick in minIndex / stepsPerTick..maxIndex / stepsPerTick) {
                    val index = tick * stepsPerTick
                    if (index <= minIndex || index >= maxIndex) continue
                    // Keep zero and both endpoints, skipping interior ticks too close to either end.
                    if (index != 0 && minOf(index - minIndex, maxIndex - index) < stepsPerTick) continue
                    add(index * valueStep)
                }
                add(maxValue)
            }
        }

        CameraParameter.SHUTTER_SPEED -> {
            // Common shutter speeds in log scale
            // Values are in nanoseconds, show as fractions
            listOf(
                minValue,
                1_000_000_000L / 12000,  // 1/12000
                1_000_000_000L / 8000,  // 1/8000
                1_000_000_000L / 4000,
                1_000_000_000L / 3200,
                1_000_000_000L / 2500,
                1_000_000_000L / 2000,
                1_000_000_000L / 1600,
                1_000_000_000L / 1250,
                1_000_000_000L / 1000,
                1_000_000_000L / 800,
                1_000_000_000L / 640,
                1_000_000_000L / 500,
                1_000_000_000L / 400,
                1_000_000_000L / 320,
                1_000_000_000L / 250,
                1_000_000_000L / 200,
                1_000_000_000L / 160,
                1_000_000_000L / 125,
                1_000_000_000L / 100,
                1_000_000_000L / 80,
                1_000_000_000L / 60,
                1_000_000_000L / 50,
                1_000_000_000L / 40,
                1_000_000_000L / 30,
                1_000_000_000L / 25,
                1_000_000_000L / 20,
                1_000_000_000L / 15,
                1_000_000_000L / 13,
                1_000_000_000L / 10,
                1_000_000_000L / 8,
                1_000_000_000L / 6,
                1_000_000_000L / 5,
                1_000_000_000L / 4,
                1_000_000_000L / 3,
                1_000_000_000L / 2,
                1_000_000_000L / 1,
                1_000_000_000L * 2,
                1_000_000_000L * 3,
                1_000_000_000L * 4,
                1_000_000_000L * 5,
                1_000_000_000L * 6,
                1_000_000_000L * 8,
                1_000_000_000L * 10,
                1_000_000_000L * 13,
                1_000_000_000L * 15,
                1_000_000_000L * 20,
                1_000_000_000L * 25,
                1_000_000_000L * 30,
                maxValue
            ).toSet().map { it.toFloat() }.filter { it in minValue..maxValue }
        }

        CameraParameter.ISO -> {
            // Standard ISO values
            listOf(
                minValue,
                50f,
                64f,
                80f,
                100f,
                125f,
                160f,
                200f,
                250f,
                320f,
                400f,
                500f,
                640f,
                800f,
                1000f,
                1250f,
                1600f,
                2000f,
                2500f,
                3200f,
                4000f,
                5000f,
                6400f,
                8000f,
                12800f,
                maxValue
            )
                .toSet()
                .map { it }
                .filter { it in minValue..maxValue }
        }

        CameraParameter.WHITE_BALANCE -> {
            val step = CameraWhiteBalanceCalibration.TEMPERATURE_STEP
            val firstStep = ceil(minValue / step) * step
            generateSequence(firstStep) { it + step }
                .takeWhile { it <= maxValue }
                .toList()
        }

        CameraParameter.FOCUS -> getFocusScaleValues(minValue, maxValue, FOCUS_RULER_STEPS)
    }.plus(listOf(minValue, maxValue)).filter { it in minValue..maxValue }.distinct().sorted()
}

private fun getFocusScaleValues(minDiopters: Float, maxDiopters: Float, steps: Int): List<Float> = buildList {
    if (steps <= 1) return@buildList

    // Bound the finite range using one linear diopter step, then space the ticks logarithmically.
    val farthestDiopters = maxOf(minDiopters, maxDiopters / steps, Math.nextUp(FOCUS_INFINITY_THRESHOLD_DIOPTERS))
    if (farthestDiopters >= maxDiopters) return@buildList

    val ratio = farthestDiopters.toDouble() / maxDiopters
    val farthestMeters = if (minDiopters > 0f) 1.0 / minDiopters else Double.POSITIVE_INFINITY
    var previousMeters = 1.0 / maxDiopters
    for (index in 1 until steps) {
        val fraction = index.toDouble() / (steps - 1)
        val diopters = (maxDiopters * ratio.pow(fraction)).toFloat()
        val meters = 1.0 / diopters
        if (farthestMeters - meters < MIN_FOCUS_RULER_STEP_METERS) break
        if (meters - previousMeters < MIN_FOCUS_RULER_STEP_METERS) continue
        add(diopters)
        previousMeters = meters
    }
}
