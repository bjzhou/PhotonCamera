package com.hinnka.mycamera.ui.camera.m3

import android.hardware.camera2.CameraMetadata
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.camera.CameraParameter
import com.hinnka.mycamera.ui.camera.MeteringModeIcon
import com.hinnka.mycamera.ui.camera.defaultResetValue
import com.hinnka.mycamera.ui.camera.labelRes
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.tabularNumerals
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlin.math.abs
import kotlin.math.roundToInt

private val QuickKelvinPresets = listOf(3200, 4200, 5500, 6500)

internal fun CameraState.hasNonProManualAdjustments(): Boolean =
    exposureCompensation != 0 ||
        !isShutterSpeedAuto ||
        !isIsoAuto ||
        (isApertureAdjustable && !isApertureAuto) ||
        !isAutoFocus ||
        awbMode != CameraMetadata.CONTROL_AWB_MODE_AUTO ||
        meteringMode != MeteringMode.SYSTEM_DEFAULT

private fun CameraState.isParameterManuallyModified(parameter: CameraParameter): Boolean =
    when (parameter) {
        CameraParameter.EXPOSURE_COMPENSATION ->
            exposureCompensation != 0 || meteringMode != MeteringMode.SYSTEM_DEFAULT
        CameraParameter.SHUTTER_SPEED -> !isShutterSpeedAuto
        CameraParameter.APERTURE -> isApertureAdjustable && !isApertureAuto
        CameraParameter.ISO -> !isIsoAuto
        CameraParameter.FOCUS -> !isAutoFocus
        CameraParameter.WHITE_BALANCE -> awbMode != CameraMetadata.CONTROL_AWB_MODE_AUTO
    }

/**
 * Non-modal Material 3 Camera Controls Bottom Sheet for non-Pro modes
 * (Photo, Video, Portrait, Ultra High-Res).
 *
 * Keeps the viewfinder completely unobstructed and undimmed so exposure, shutter,
 * focus, and white balance adjustments are judged live on the preview.
 * Defaults to EV exposure compensation (with metering mode selector) and allows
 * seamless switching to Tv, Av, ISO, AF, and AWB.
 */
@Composable
internal fun M3CameraControlsSheet(
    visible: Boolean,
    state: CameraState,
    viewModel: CameraViewModel,
    selectedParameter: CameraParameter,
    onSelectParameter: (CameraParameter) -> Unit,
    onMeteringModeChange: (MeteringMode) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val sheetSurfaceColor = if (isM3) colorScheme.surfaceContainerLow.copy(alpha = 0.96f) else Color(0xFF141414).copy(alpha = 0.95f)
    val cardSurfaceColor = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF202020)
    val rulerTrackColor = if (isM3) colorScheme.surfaceContainerLow else Color(0xFF141414)
    val dragHandleColor = if (isM3) colorScheme.outlineVariant else Color.White.copy(alpha = 0.24f)

    val availableParameters = remember(
        state.isApertureAdjustable,
        state.minimumFocusDistance,
        state.canAdjustWhiteBalance,
        state.actualAwbTemperature
    ) {
        buildList {
            add(CameraParameter.EXPOSURE_COMPENSATION)
            add(CameraParameter.SHUTTER_SPEED)
            if (state.isApertureAdjustable) add(CameraParameter.APERTURE)
            add(CameraParameter.ISO)
            if (state.minimumFocusDistance > 0f) add(CameraParameter.FOCUS)
            if (state.canAdjustWhiteBalance || state.actualAwbTemperature != null) {
                add(CameraParameter.WHITE_BALANCE)
            }
        }
    }

    LaunchedEffect(availableParameters, selectedParameter) {
        if (selectedParameter !in availableParameters) {
            onSelectParameter(CameraParameter.EXPOSURE_COMPENSATION)
        }
    }

    val activeParameter = if (selectedParameter in availableParameters) {
        selectedParameter
    } else {
        CameraParameter.EXPOSURE_COMPENSATION
    }
    val hasManualAdjustments = state.hasNonProManualAdjustments()
    val meteringEnabled = !state.videoRecordingState.isRecording &&
        !state.videoRecordingState.isProcessing

    fun resetAllParameters() {
        if (state.exposureCompensation != 0) viewModel.setExposureCompensation(0)
        if (!state.isShutterSpeedAuto) viewModel.setShutterSpeedAuto(true)
        if (!state.isIsoAuto) viewModel.setIsoAuto(true)
        if (state.isApertureAdjustable && !state.isApertureAuto) viewModel.setPhysicalApertureAuto(true)
        if (!state.isAutoFocus) viewModel.setAutoFocus(true)
        if (state.awbMode != CameraMetadata.CONTROL_AWB_MODE_AUTO) {
            viewModel.setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
        }
        if (meteringEnabled && state.meteringMode != MeteringMode.SYSTEM_DEFAULT) {
            onMeteringModeChange(MeteringMode.SYSTEM_DEFAULT)
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            animationSpec = M3Motion.defaultSpatial(),
            initialOffsetY = { it }
        ) + fadeIn(M3Motion.fastEffects()),
        exit = slideOutVertically(
            animationSpec = M3Motion.fastSpatial(),
            targetOffsetY = { it }
        ) + fadeOut(M3Motion.fastEffects()),
        modifier = modifier
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { } }
                .pointerInput(onDismiss) {
                    var dragTotal = 0f
                    detectVerticalDragGestures(
                        onDragStart = { dragTotal = 0f },
                        onVerticalDrag = { _, dragAmount -> dragTotal += dragAmount },
                        onDragEnd = {
                            if (dragTotal > 56.dp.toPx()) onDismiss()
                        }
                    )
                },
            shape = RoundedCornerShape(topStart = if (isM3) 28.dp else 24.dp, topEnd = if (isM3) 28.dp else 24.dp),
            color = sheetSurfaceColor,
            tonalElevation = if (isM3) 3.dp else 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Drag Handle
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(dragHandleColor)
                    )
                }

                // Top Option Tabs + Reset
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 16.dp,
                            end = if (hasManualAdjustments) 8.dp else 16.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        availableParameters.forEach { param ->
                            M3ControlsTabPill(
                                parameter = param,
                                selected = activeParameter == param,
                                isModified = state.isParameterManuallyModified(param),
                                isWarning = param == CameraParameter.SHUTTER_SPEED &&
                                    state.isPreviewExposureLimited(),
                                onClick = { onSelectParameter(param) }
                            )
                        }
                    }

                    if (hasManualAdjustments) {
                        IconButton(
                            onClick = ::resetAllParameters,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.color_recipe_reset_all),
                                tint = colorScheme.primary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }

                // Active Parameter Control Body
                AnimatedContent(
                    targetState = activeParameter,
                    transitionSpec = {
                        fadeIn(M3Motion.fastEffects()) togetherWith fadeOut(M3Motion.fastEffects())
                    },
                    label = "m3ControlsSheetParameter"
                ) { parameter ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        key(state.currentCameraId, parameter) {
                            val cameraId = state.currentCameraId
                            val whiteBalanceSelected = parameter == CameraParameter.WHITE_BALANCE
                            val isWhiteBalanceAuto = state.awbMode == CameraMetadata.CONTROL_AWB_MODE_AUTO
                            val whiteBalanceCurrentValue = if (isWhiteBalanceAuto) {
                                state.actualAwbTemperature?.toFloat() ?: 0f
                            } else {
                                state.awbTemperature.toFloat()
                            }
                            val apertureValue = state.requestedPhysicalAperture
                                ?: state.physicalAperture
                                ?: state.availableApertures.firstOrNull() ?: 0f
                            val apertureSelected = parameter == CameraParameter.APERTURE
                            val evRange = state.getExposureCompensationRange()
                            val evStep = state.getExposureCompensationStep()
                            val isEvLockedByManualExposure =
                                parameter == CameraParameter.EXPOSURE_COMPENSATION && !state.isAutoExposure

                            Surface(
                                shape = RoundedCornerShape(if (isM3) 20.dp else 16.dp),
                                color = cardSurfaceColor,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                M3ParameterControlBody(
                                    parameter = parameter,
                                    currentValue = when (parameter) {
                                        CameraParameter.EXPOSURE_COMPENSATION -> state.exposureCompensation * evStep
                                        CameraParameter.SHUTTER_SPEED -> state.shutterSpeed.toFloat()
                                        CameraParameter.APERTURE -> apertureValue
                                        CameraParameter.ISO -> state.iso.toFloat()
                                        CameraParameter.FOCUS -> state.focusDistance
                                        CameraParameter.WHITE_BALANCE -> whiteBalanceCurrentValue
                                    },
                                    minValue = when (parameter) {
                                        CameraParameter.EXPOSURE_COMPENSATION -> evRange.lower * evStep
                                        CameraParameter.SHUTTER_SPEED -> state.getManualShutterSpeedRange().lower.toFloat()
                                        CameraParameter.APERTURE -> state.availableApertures.firstOrNull() ?: apertureValue
                                        CameraParameter.ISO -> state.getIsoRange().lower.toFloat()
                                        CameraParameter.FOCUS -> 0f
                                        CameraParameter.WHITE_BALANCE -> state.awbTemperatureMin.toFloat()
                                    },
                                    maxValue = when (parameter) {
                                        CameraParameter.EXPOSURE_COMPENSATION -> evRange.upper * evStep
                                        CameraParameter.SHUTTER_SPEED -> state.getManualShutterSpeedRange().upper.toFloat()
                                        CameraParameter.APERTURE -> state.availableApertures.lastOrNull() ?: apertureValue
                                        CameraParameter.ISO -> state.getIsoRange().upper.toFloat()
                                        CameraParameter.FOCUS -> state.minimumFocusDistance
                                        CameraParameter.WHITE_BALANCE -> state.awbTemperatureMax.toFloat()
                                    },
                                    isAdjustable = visible && when (parameter) {
                                        CameraParameter.EXPOSURE_COMPENSATION ->
                                            state.isAutoExposure && evRange.lower < evRange.upper
                                        CameraParameter.SHUTTER_SPEED, CameraParameter.ISO -> true
                                        CameraParameter.APERTURE -> state.isApertureAdjustable
                                        CameraParameter.FOCUS -> state.minimumFocusDistance > 0f
                                        CameraParameter.WHITE_BALANCE -> state.canAdjustWhiteBalance
                                    },
                                    isAutoMode = when (parameter) {
                                        CameraParameter.SHUTTER_SPEED -> state.isShutterSpeedAuto
                                        CameraParameter.APERTURE -> state.isApertureAuto
                                        CameraParameter.ISO -> state.isIsoAuto
                                        CameraParameter.FOCUS -> state.isAutoFocus
                                        CameraParameter.WHITE_BALANCE -> isWhiteBalanceAuto
                                        CameraParameter.EXPOSURE_COMPENSATION -> state.exposureCompensation == 0 && state.isAutoExposure
                                    },
                                    showAutoButton = when (parameter) {
                                        CameraParameter.EXPOSURE_COMPENSATION -> isEvLockedByManualExposure
                                        CameraParameter.WHITE_BALANCE -> state.canAdjustWhiteBalance
                                        else -> true
                                    },
                                    showScale = !whiteBalanceSelected || state.canAdjustWhiteBalance,
                                    isAutoModeToggleEnabled = when (parameter) {
                                        CameraParameter.FOCUS -> state.minimumFocusDistance > 0f
                                        CameraParameter.APERTURE -> state.isApertureAdjustable
                                        else -> true
                                    },
                                    isWarning = parameter == CameraParameter.SHUTTER_SPEED &&
                                        state.isPreviewExposureLimited(),
                                    valueStep = evStep,
                                    discreteValues = state.availableApertures.takeIf { apertureSelected },
                                    resetValue = parameter.defaultResetValue(),
                                    showResetChip = parameter == CameraParameter.EXPOSURE_COMPENSATION &&
                                        state.isAutoExposure &&
                                        state.exposureCompensation != 0,
                                    onResetClick = { viewModel.setExposureCompensation(0) },
                                    showHyperfocalButton = parameter == CameraParameter.FOCUS &&
                                        state.minimumFocusDistance > 0f,
                                    hyperfocalEnabled = state.isHyperfocalFocusEnabled,
                                    hyperfocalDistanceMeters = state.hyperfocalDistanceMeters,
                                    onHyperfocalToggle = { enabled -> viewModel.setHyperfocalFocusEnabled(enabled) },
                                    onValueChange = onValueChange@{ value ->
                                        if (!visible || cameraId != state.currentCameraId) {
                                            return@onValueChange
                                        }
                                        when (parameter) {
                                            CameraParameter.EXPOSURE_COMPENSATION ->
                                                viewModel.setExposureCompensation((value / evStep).roundToInt())
                                            CameraParameter.SHUTTER_SPEED -> viewModel.setShutterSpeed(value.toLong())
                                            CameraParameter.APERTURE -> viewModel.setPhysicalAperture(value)
                                            CameraParameter.ISO -> viewModel.setIso(value.toInt())
                                            CameraParameter.FOCUS -> viewModel.setFocusDistance(value)
                                            CameraParameter.WHITE_BALANCE -> viewModel.setAwbTemperature(value.toInt())
                                        }
                                    },
                                    onAutoModeToggle = {
                                        when (parameter) {
                                            CameraParameter.EXPOSURE_COMPENSATION -> {
                                                if (!state.isShutterSpeedAuto) viewModel.setShutterSpeedAuto(true)
                                                if (!state.isIsoAuto) viewModel.setIsoAuto(true)
                                            }
                                            CameraParameter.SHUTTER_SPEED ->
                                                viewModel.setShutterSpeedAuto(!state.isShutterSpeedAuto)
                                            CameraParameter.APERTURE ->
                                                viewModel.setPhysicalApertureAuto(!state.isApertureAuto)
                                            CameraParameter.ISO -> viewModel.setIsoAuto(!state.isIsoAuto)
                                            CameraParameter.WHITE_BALANCE -> {
                                                if (visible && cameraId == state.currentCameraId) {
                                                    viewModel.setAwbMode(CameraMetadata.CONTROL_AWB_MODE_AUTO)
                                                }
                                            }
                                            CameraParameter.FOCUS -> viewModel.setAutoFocus(!state.isAutoFocus)
                                        }
                                    },
                                    rulerTrackColor = rulerTrackColor,
                                    rulerHeight = 42.dp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                                )
                            }
                        }

                        // Contextual secondary row: Metering Mode under EV; Kelvin Presets under AWB
                        when (parameter) {
                            CameraParameter.EXPOSURE_COMPENSATION -> {
                                M3MeteringModeSelector(
                                    selectedMode = state.meteringMode,
                                    enabled = meteringEnabled,
                                    onModeSelected = onMeteringModeChange
                                )
                            }
                            CameraParameter.WHITE_BALANCE -> {
                                if (state.canAdjustWhiteBalance) {
                                    M3WhiteBalanceKelvinPresets(
                                        isAuto = state.awbMode == CameraMetadata.CONTROL_AWB_MODE_AUTO,
                                        currentKelvin = state.awbTemperature,
                                        minKelvin = state.awbTemperatureMin,
                                        maxKelvin = state.awbTemperatureMax,
                                        onSelectKelvin = { viewModel.setAwbTemperature(it) }
                                    )
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun M3ControlsTabPill(
    parameter: CameraParameter,
    selected: Boolean,
    isModified: Boolean,
    isWarning: Boolean,
    onClick: () -> Unit
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val label = stringResource(
        when (parameter) {
            CameraParameter.EXPOSURE_COMPENSATION -> R.string.camera_parameter_exposure
            CameraParameter.SHUTTER_SPEED -> R.string.camera_parameter_shutter
            CameraParameter.APERTURE -> R.string.camera_parameter_aperture
            CameraParameter.ISO -> R.string.camera_parameter_iso
            CameraParameter.FOCUS -> R.string.camera_parameter_focus
            CameraParameter.WHITE_BALANCE -> R.string.camera_parameter_white_balance
        }
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            isWarning -> colorScheme.errorContainer
            selected -> colorScheme.secondaryContainer
            isM3 -> colorScheme.surfaceContainerHigh
            else -> Color(0xFF222222)
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ControlsTabBg"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            isWarning -> colorScheme.onErrorContainer
            selected -> colorScheme.onSecondaryContainer
            isM3 -> colorScheme.onSurfaceVariant
            else -> Color.White.copy(alpha = 0.72f)
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ControlsTabFg"
    )

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .heightIn(min = 34.dp)
            .semantics { this.selected = selected }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
            if (isModified) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(
                            if (isWarning) colorScheme.error else colorScheme.primary
                        )
                )
            }
        }
    }
}

@Composable
private fun M3MeteringModeSelector(
    selectedMode: MeteringMode,
    enabled: Boolean,
    onModeSelected: (MeteringMode) -> Unit
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val unselectedBg = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF202020)
    val unselectedFg = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.72f)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.metering_mode),
                style = MaterialTheme.typography.labelMedium,
                color = unselectedFg
            )
            Text(
                text = stringResource(selectedMode.labelRes),
                style = MaterialTheme.typography.labelMedium,
                color = colorScheme.primary,
                fontWeight = FontWeight.Medium
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MeteringMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        colorScheme.primaryContainer
                    } else {
                        unselectedBg
                    },
                    animationSpec = M3Motion.fastEffects(),
                    label = "m3MeteringBg"
                )
                val fgColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        colorScheme.onPrimaryContainer
                    } else {
                        unselectedFg
                    },
                    animationSpec = M3Motion.fastEffects(),
                    label = "m3MeteringFg"
                )
                val alpha = if (enabled) 1f else 0.38f

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(bgColor.copy(alpha = alpha))
                        .semantics { selected = isSelected }
                        .clickable(
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { onModeSelected(mode) }
                        )
                        .padding(horizontal = 4.dp, vertical = 9.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    MeteringModeIcon(
                        mode = mode,
                        tint = fgColor.copy(alpha = alpha),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(mode.labelRes),
                        color = fgColor.copy(alpha = alpha),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            lineHeight = 12.sp
                        ),
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun M3WhiteBalanceKelvinPresets(
    isAuto: Boolean,
    currentKelvin: Int,
    minKelvin: Int,
    maxKelvin: Int,
    onSelectKelvin: (Int) -> Unit
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val unselectedBg = if (isM3) colorScheme.surfaceContainerHigh else Color(0xFF202020)
    val unselectedFg = if (isM3) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.72f)
    val presets = remember(minKelvin, maxKelvin) {
        QuickKelvinPresets.filter { it in minKelvin..maxKelvin }
    }
    if (presets.isEmpty()) return

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        presets.forEach { kelvin ->
            val isSelected = !isAuto && abs(currentKelvin - kelvin) <= 150
            Surface(
                onClick = { onSelectKelvin(kelvin) },
                shape = CircleShape,
                color = if (isSelected) colorScheme.primaryContainer else unselectedBg,
                contentColor = if (isSelected) colorScheme.onPrimaryContainer else unselectedFg,
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.camera_white_balance_kelvin, kelvin),
                        style = MaterialTheme.typography.labelMedium.tabularNumerals(),
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
