package com.hinnka.mycamera.ui.camera.m3

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.camera.CameraParameter
import com.hinnka.mycamera.ui.camera.CameraParameterItem
import com.hinnka.mycamera.ui.camera.ParameterRulerTickSpacing
import com.hinnka.mycamera.ui.camera.cameraParameterItems
import com.hinnka.mycamera.ui.camera.closestScaleIndex
import com.hinnka.mycamera.ui.camera.formatHyperfocalDistance
import com.hinnka.mycamera.ui.camera.formatParameterValue
import com.hinnka.mycamera.ui.camera.getScaleValues
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.tabularNumerals
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal val M3ParameterBarHeight = 46.dp

/**
 * Material 3 Unified Parameter Telemetry Strip (`EV / Tv / Av / ISO / AF / AWB`).
 * Renders inside a single refined tonal bar (`surfaceContainerLow`) with generous top & side
 * breathing space instead of crowded individual blocks. The active parameter highlights with
 * a crisp embedded `primaryContainer` pill.
 */
@Composable
internal fun M3ParameterBar(
    state: CameraState,
    selectedParameter: CameraParameter?,
    onParameterClick: (CameraParameter) -> Unit,
    onWhiteBalanceLongClick: () -> Unit,
    horizontalInset: Dp = 16.dp,
    floatingOverPreview: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val items = cameraParameterItems(state)
    val isTitleOnly = items.all { it.value == null }
    val stripColor = if (floatingOverPreview) {
        colorScheme.surface.copy(alpha = 0.72f)
    } else {
        colorScheme.surfaceContainerLow
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                top = if (floatingOverPreview) 2.dp else 10.dp,
                bottom = 2.dp,
                start = horizontalInset,
                end = horizontalInset
            )
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = M3CameraShapeTokens.ParameterStripShape,
            color = stripColor
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isTitleOnly) 38.dp else M3ParameterBarHeight)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEach { item ->
                    M3ParameterSegment(
                        item = item,
                        isSelected = selectedParameter == item.parameter,
                        onClick = { onParameterClick(item.parameter) },
                        onWhiteBalanceLongClick = onWhiteBalanceLongClick,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
internal fun M3ParameterBarVertical(
    state: CameraState,
    selectedParameter: CameraParameter?,
    onParameterClick: (CameraParameter) -> Unit,
    onWhiteBalanceLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = M3CameraShapeTokens.ParameterStripShape,
        color = colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            cameraParameterItems(state).forEach { item ->
                M3ParameterSegment(
                    item = item,
                    isSelected = selectedParameter == item.parameter,
                    onClick = { onParameterClick(item.parameter) },
                    onWhiteBalanceLongClick = onWhiteBalanceLongClick,
                    vertical = true
                )
            }
        }
    }
}

@Composable
private fun M3ParameterSegment(
    item: CameraParameterItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    onWhiteBalanceLongClick: () -> Unit,
    vertical: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val onLongClick = onWhiteBalanceLongClick.takeIf { item.parameter == CameraParameter.WHITE_BALANCE }
    val shape = M3CameraShapeTokens.ParameterActivePillShape

    val containerColor by animateColorAsState(
        targetValue = when {
            !item.isEnabled -> androidx.compose.ui.graphics.Color.Transparent
            item.isWarning -> colorScheme.errorContainer
            isSelected -> colorScheme.primaryContainer
            else -> androidx.compose.ui.graphics.Color.Transparent
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ParamBg"
    )
    val valueColor by animateColorAsState(
        targetValue = when {
            !item.isEnabled -> colorScheme.onSurface.copy(alpha = 0.34f)
            item.isWarning -> colorScheme.onErrorContainer
            isSelected -> colorScheme.onPrimaryContainer
            else -> colorScheme.onSurface
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ParamValue"
    )
    val labelColor by animateColorAsState(
        targetValue = when {
            !item.isEnabled -> colorScheme.onSurface.copy(alpha = 0.30f)
            item.isWarning -> colorScheme.onErrorContainer.copy(alpha = 0.85f)
            isSelected -> colorScheme.onPrimaryContainer.copy(alpha = 0.86f)
            item.value == null -> colorScheme.onSurfaceVariant
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ParamLabel"
    )

    Box(
        modifier = modifier
            .then(
                if (vertical) Modifier.size(40.dp, 62.dp)
                else Modifier.fillMaxSize()
            )
            .clip(shape)
            .background(containerColor)
            .semantics { selected = isSelected }
            .combinedClickable(
                enabled = item.isEnabled,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClick?.let { stringResource(R.string.camera_white_balance_auto) }
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = if (vertical) {
                Modifier.requiredSize(62.dp, 40.dp).rotate(90f)
            } else {
                Modifier.fillMaxSize().padding(horizontal = 2.dp)
            },
            contentAlignment = Alignment.Center
        ) {
            if (item.value == null) {
                Text(
                    text = item.label,
                    color = labelColor,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = item.value,
                        color = valueColor,
                        style = MaterialTheme.typography.labelMedium.tabularNumerals().copy(
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                        ),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = item.label,
                        color = labelColor,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.5.sp,
                            lineHeight = 11.sp
                        ),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Borderless Material 3 Expressive Parameter Adjustment Card (used in Professional mode).
 */
@Composable
internal fun M3ParameterRulerCard(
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
    horizontalInset: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset, vertical = 4.dp),
        shape = M3CameraShapeTokens.ParameterRulerCardShape,
        color = colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)
    ) {
        M3ParameterControlBody(
            parameter = parameter,
            currentValue = currentValue,
            minValue = minValue,
            maxValue = maxValue,
            isAdjustable = isAdjustable,
            isAutoMode = isAutoMode,
            showAutoButton = showAutoButton,
            showScale = showScale,
            isAutoModeToggleEnabled = isAutoModeToggleEnabled,
            valueStep = valueStep,
            discreteValues = discreteValues,
            resetValue = resetValue,
            showHyperfocalButton = showHyperfocalButton,
            hyperfocalEnabled = hyperfocalEnabled,
            hyperfocalDistanceMeters = hyperfocalDistanceMeters,
            onHyperfocalToggle = onHyperfocalToggle,
            onValueChange = onValueChange,
            onAutoModeToggle = onAutoModeToggle,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}

/**
 * Reusable Material 3 Parameter Header + High-Precision Inertia Ruler.
 * Shared between Professional mode's floating card and non-Pro modes' controls sheet.
 */
@Composable
internal fun M3ParameterControlBody(
    parameter: CameraParameter,
    currentValue: Float,
    minValue: Float,
    maxValue: Float,
    isAdjustable: Boolean,
    isAutoMode: Boolean,
    showAutoButton: Boolean,
    showScale: Boolean = true,
    isAutoModeToggleEnabled: Boolean = true,
    isWarning: Boolean = false,
    valueStep: Float = 1f / 3f,
    discreteValues: List<Float>? = null,
    resetValue: Float? = null,
    showResetChip: Boolean = false,
    onResetClick: (() -> Unit)? = null,
    showHyperfocalButton: Boolean = false,
    hyperfocalEnabled: Boolean = false,
    hyperfocalDistanceMeters: Float = 0f,
    onHyperfocalToggle: ((Boolean) -> Unit)? = null,
    onValueChange: (Float) -> Unit,
    onAutoModeToggle: () -> Unit,
    rulerTrackColor: Color? = null,
    rulerHeight: Dp = 38.dp,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val effectiveRulerTrackColor = rulerTrackColor ?: if (isM3) {
        colorScheme.surfaceContainerLow
    } else {
        Color(0xFF141414)
    }
    val chipUnselectedBg = if (isM3) colorScheme.surfaceContainerHighest else Color.White.copy(alpha = 0.12f)
    val chipUnselectedFg = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.78f)
    val isWhiteBalance = parameter == CameraParameter.WHITE_BALANCE
    val scaleValues = remember(parameter, minValue, maxValue, valueStep, discreteValues) {
        discreteValues?.takeIf { it.isNotEmpty() } ?: getScaleValues(parameter, minValue, maxValue, valueStep)
    }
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
        if (changed || force || autoModeState || clamped != currentValueState) {
            onValueChangeState(clamped)
        }
    }

    fun moveRuler(index: Float) {
        val previousIndex = scrollIndex.roundToInt()
        scrollIndex = index.coerceIn(0f, scaleValues.lastIndex.toFloat())
        val nextIndex = scrollIndex.roundToInt()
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
    val parameterLabel = stringResource(
        when (parameter) {
            CameraParameter.EXPOSURE_COMPENSATION -> R.string.camera_parameter_exposure
            CameraParameter.SHUTTER_SPEED -> R.string.camera_parameter_shutter
            CameraParameter.APERTURE -> R.string.camera_parameter_aperture
            CameraParameter.ISO -> R.string.camera_parameter_iso
            CameraParameter.FOCUS -> R.string.camera_parameter_focus
            CameraParameter.WHITE_BALANCE -> R.string.camera_parameter_white_balance
        }
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = parameterLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = CircleShape,
                    color = when {
                        isWarning -> colorScheme.errorContainer
                        isAutoMode -> colorScheme.primaryContainer
                        else -> colorScheme.primary
                    },
                    contentColor = when {
                        isWarning -> colorScheme.onErrorContainer
                        isAutoMode -> colorScheme.onPrimaryContainer
                        else -> colorScheme.onPrimary
                    }
                ) {
                    Text(
                        text = displayedValueLabel,
                        style = MaterialTheme.typography.labelLarge.tabularNumerals(),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (showResetChip && onResetClick != null) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            stopMotion()
                            onResetClick()
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.crop_reset),
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = chipUnselectedBg,
                            labelColor = chipUnselectedFg
                        ),
                        shape = CircleShape,
                        modifier = Modifier.height(32.dp)
                    )
                }
                if (showHyperfocalButton && onHyperfocalToggle != null) {
                    val hypLabel = if (hyperfocalEnabled && hyperfocalDistanceMeters > 0f) {
                        "${stringResource(R.string.camera_hyperfocal_label)} ${formatHyperfocalDistance(hyperfocalDistanceMeters)}"
                    } else {
                        stringResource(R.string.camera_hyperfocal_label)
                    }
                    FilterChip(
                        selected = hyperfocalEnabled,
                        onClick = {
                            stopMotion()
                            onHyperfocalToggle(!hyperfocalEnabled)
                        },
                        label = {
                            Text(
                                text = hypLabel,
                                style = MaterialTheme.typography.labelMedium.tabularNumerals()
                            )
                        },
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = chipUnselectedBg,
                            labelColor = chipUnselectedFg,
                            selectedContainerColor = colorScheme.primaryContainer,
                            selectedLabelColor = colorScheme.onPrimaryContainer
                        ),
                        shape = CircleShape,
                        modifier = Modifier.height(32.dp)
                    )
                }
                if (showAutoButton) {
                    FilterChip(
                        selected = isAutoMode,
                        enabled = isAutoModeToggleEnabled,
                        onClick = {
                            stopMotion()
                            onAutoModeToggle()
                        },
                        label = {
                            Text(
                                text = stringResource(
                                    if (isWhiteBalance) R.string.camera_white_balance_auto
                                    else R.string.camera_focus_auto
                                ),
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        border = null,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = chipUnselectedBg,
                            labelColor = chipUnselectedFg,
                            selectedContainerColor = colorScheme.primaryContainer,
                            selectedLabelColor = colorScheme.onPrimaryContainer
                        ),
                        shape = CircleShape,
                        modifier = Modifier.height(32.dp)
                    )
                }
            }
        }

        if (showScale) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isWhiteBalance) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        Color(0xFF64B5F6),
                                        Color(0xFFFFF8E1),
                                        Color(0xFFFFB74D)
                                    )
                                )
                            )
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rulerHeight)
                        .clip(CircleShape)
                        .background(effectiveRulerTrackColor)
                        .clipToBounds()
                        .semantics {
                            stateDescription = displayedValueLabel
                            progressBarRangeInfo = ProgressBarRangeInfo(
                                closestScaleIndex(scaleValues, displayedValue).toFloat(),
                                0f..scaleValues.lastIndex.toFloat(),
                                (scaleValues.size - 2).coerceAtLeast(0)
                            )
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
                                    { resetValueState?.let { selectValue(it, force = true) } }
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
                            coroutineScope {
                                launch {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            if (flingJob?.isActive == true && event.changes.any { it.changedToDownIgnoreConsumed() }) {
                                                stopMotion()
                                            }
                                        }
                                    }
                                }
                                val velocityTracker = VelocityTracker()
                                detectDragGestures(
                                    onDragStart = {
                                        flingJob?.cancel()
                                        flingJob = null
                                        velocityTracker.resetTracking()
                                        isInteracting = true
                                    },
                                    onDragEnd = {
                                        val velocity = velocityTracker.calculateVelocity(
                                            Velocity(
                                                viewConfiguration.maximumFlingVelocity,
                                                viewConfiguration.maximumFlingVelocity
                                            )
                                        ).x
                                        if (abs(velocity) > viewConfiguration.minimumFlingVelocity) {
                                            flingJob = launch { animateFling(-velocity, spacing) }
                                        } else {
                                            settleRuler()
                                        }
                                    },
                                    onDragCancel = { settleRuler() },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        velocityTracker.addPointerInputChange(change)
                                        moveRuler(scrollIndex - dragAmount.x / spacing)
                                    }
                                )
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val centerX = size.width / 2f
                        val spacingPx = ParameterRulerTickSpacing.toPx()
                        val bottomY = size.height - 6.dp.toPx()

                        scaleValues.indices.forEach { index ->
                            val x = centerX + (index - scrollIndex) * spacingPx
                            if (x < -spacingPx || x > size.width + spacingPx) return@forEach
                            val edgeFade = (1f - abs(x - centerX) / (size.width * 0.52f)).coerceIn(0f, 1f)
                            val isMajor = index % 3 == 0 || index == 0 || index == scaleValues.lastIndex
                            val tickHeight = if (isMajor) 14.dp.toPx() else 8.dp.toPx()
                            val tickColor = if (isMajor) {
                                colorScheme.onSurface.copy(alpha = (if (isAdjustable) 0.78f else 0.3f) * edgeFade)
                            } else {
                                colorScheme.onSurfaceVariant.copy(alpha = (if (isAdjustable) 0.45f else 0.2f) * edgeFade)
                            }
                            drawLine(
                                color = tickColor,
                                start = Offset(x, bottomY - tickHeight),
                                end = Offset(x, bottomY),
                                strokeWidth = if (isMajor) 2.dp.toPx() else 1.25.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        drawLine(
                            color = if (isAdjustable) colorScheme.primary else colorScheme.outline,
                            start = Offset(centerX, 6.dp.toPx()),
                            end = Offset(centerX, size.height - 4.dp.toPx()),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }
    }
}
