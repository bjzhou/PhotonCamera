package com.hinnka.mycamera.ui.camera.m3

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.ui.camera.MeteringModeButton
import com.hinnka.mycamera.ui.camera.ZoomDisplayMode
import com.hinnka.mycamera.ui.camera.ZoomStopItem
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.camera.buildZoomStopItems
import com.hinnka.mycamera.ui.camera.formatZoomRatioLabel
import com.hinnka.mycamera.ui.camera.frontDisplayZoomBase
import com.hinnka.mycamera.ui.camera.frontDisplayZoomRange
import com.hinnka.mycamera.ui.camera.includeCurrentZoomStop
import com.hinnka.mycamera.ui.camera.settleContinuousZoomStop
import com.hinnka.mycamera.ui.camera.zoomRatioToFocalLength
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.prefs.preferenceValue
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.tabularNumerals
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

internal val M3ZoomBarHeight = 36.dp

/**
 * Material 3 Horizontal Zoom Control Bar.
 * Left button, center discrete zoom pill, and right metering button all share the exact
 * same `36.dp` height, and all focal labels share a single crisp vertical baseline.
 */
@Composable
internal fun M3ZoomControlBar(
    viewModel: CameraViewModel,
    zoomRatio: Float,
    availableCameras: List<CameraInfo>,
    currentCameraId: String,
    onZoomChange: (Float) -> Unit,
    onZoomStopClick: (Float) -> Unit,
    onLensSwitch: (String) -> Unit,
    onMeteringModeChange: (MeteringMode) -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
    horizontalInset: Dp = 24.dp,
    floatingOverPreview: Boolean = true,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val displayMode by viewModel.zoomDisplayMode.collectAsState()
    val currentCameraIdState by rememberUpdatedState(currentCameraId)
    val currentCamera = availableCameras.find { it.cameraId == currentCameraId }
    val isCameraReady = currentCamera != null
    val frontCamera = currentCamera?.takeIf { it.lensType == LensType.FRONT }
    val mainCamera = frontCamera ?: availableCameras.find { it.lensType == LensType.BACK_MAIN }

    val customFocalLengths by preferenceValue { it.customFocalLengths }
    val hiddenFocalLengths by preferenceValue { it.hiddenFocalLengths }
    val lensZoomStops = viewModel.calculateLensZoomStops(availableCameras, currentCamera)
    val zoomStops = viewModel.allZoomStops(lensZoomStops, mainCamera, currentCamera, customFocalLengths, hiddenFocalLengths)
    val macroCameras = remember(availableCameras) {
        availableCameras.filter { it.lensType == LensType.BACK_MACRO }
    }

    val cameraState by viewModel.state.collectAsState()
    val frontZoomRatio = frontCamera?.let { cameraState.zoomRatio * it.frontDisplayZoomBase() }
    val frontZoomRange = frontCamera?.frontDisplayZoomRange()
    val minZoom = remember(cameraState.availableCameras, frontCamera) {
        frontZoomRange?.start ?: cameraState.availableCameras.filter { it.lensType != LensType.FRONT }
            .minOfOrNull { it.minZoom * it.displayIntrinsicZoomRatio } ?: 1f
    }
    val maxZoom = remember(cameraState.availableCameras, frontCamera) {
        frontZoomRange?.endInclusive ?: cameraState.availableCameras.filter { it.lensType != LensType.FRONT }
            .maxOfOrNull { it.maxZoom * it.displayIntrinsicZoomRatio } ?: 20f
    }

    var isContinuousZooming by remember { mutableStateOf(false) }
    var lastInteractionTime by remember { mutableLongStateOf(0L) }
    var internalZoomRatio by remember { mutableFloatStateOf(zoomRatio) }
    var isDragging by remember { mutableStateOf(false) }
    var customZoomStop by remember { mutableStateOf<Float?>(null) }
    var replacedStopIndex by remember { mutableIntStateOf(-1) }
    var originalStopRatio by remember { mutableFloatStateOf(0f) }

    fun closeContinuousZoomBar() {
        if (!isContinuousZooming) return
        isContinuousZooming = false
        val settlement = settleContinuousZoomStop(zoomStops = zoomStops, zoomRatio = internalZoomRatio)
        customZoomStop = settlement.customZoomStop.takeIf { frontCamera == null }
        replacedStopIndex = settlement.replacedStopIndex
        originalStopRatio = settlement.originalStopRatio
        settlement.snapZoomStop?.let(onZoomChange)
    }

    val currentZoomRatio = frontZoomRatio ?: zoomRatio
    LaunchedEffect(currentZoomRatio, isDragging, isContinuousZooming, viewModel.isZooming) {
        val keepCustomZoomStop = frontCamera == null && customZoomStop != null
        if (viewModel.isZooming || (!isDragging && !isContinuousZooming && !keepCustomZoomStop)) {
            internalZoomRatio = currentZoomRatio
        }
    }
    LaunchedEffect(viewModel.isZooming) {
        if (viewModel.isZooming) {
            isContinuousZooming = true
            customZoomStop = null
            replacedStopIndex = -1
        }
        lastInteractionTime = System.currentTimeMillis()
    }
    LaunchedEffect(zoomStops, customZoomStop, replacedStopIndex) {
        if (customZoomStop != null && replacedStopIndex !in zoomStops.indices) {
            customZoomStop = null
            replacedStopIndex = -1
        }
    }
    LaunchedEffect(isContinuousZooming, lastInteractionTime, isDragging, viewModel.isZooming) {
        if (isContinuousZooming && !isDragging && !viewModel.isZooming) {
            delay(2000)
            if (isContinuousZooming && !isDragging && !viewModel.isZooming) {
                closeContinuousZoomBar()
            }
        }
    }

    val pillSurfaceColor = if (floatingOverPreview) {
        colorScheme.surface.copy(alpha = 0.72f)
    } else {
        colorScheme.surfaceContainerLow
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset)
            .height(M3ZoomBarHeight)
            .pointerInput(isCameraReady, minZoom, maxZoom, zoomStops, frontCamera?.cameraId) {
                if (!isCameraReady) return@pointerInput
                var dragAccumulated = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragAccumulated = 0f
                        isDragging = true
                        customZoomStop = null
                        replacedStopIndex = -1
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (!isContinuousZooming) {
                            dragAccumulated += dragAmount
                            if (abs(dragAccumulated) > 10.dp.toPx()) {
                                isContinuousZooming = true
                            }
                        }
                        if (isContinuousZooming) {
                            change.consume()
                            lastInteractionTime = System.currentTimeMillis()
                            val sensitivity = 0.002f
                            val newZoom = (internalZoomRatio * exp(-dragAmount.toDouble() * sensitivity).toFloat())
                                .coerceIn(minZoom, maxZoom)
                            internalZoomRatio = newZoom
                            onZoomChange(newZoom)
                        }
                    },
                    onDragEnd = {
                        val shouldClose = isContinuousZooming && !viewModel.isZooming
                        isDragging = false
                        dragAccumulated = 0f
                        lastInteractionTime = System.currentTimeMillis()
                        if (shouldClose) closeContinuousZoomBar()
                    },
                    onDragCancel = {
                        val shouldClose = isContinuousZooming && !viewModel.isZooming
                        isDragging = false
                        dragAccumulated = 0f
                        lastInteractionTime = System.currentTimeMillis()
                        if (shouldClose) closeContinuousZoomBar()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AnimatedVisibility(
            visible = !isContinuousZooming,
            enter = fadeIn(M3Motion.fastEffects()) + expandHorizontally(),
            exit = fadeOut(M3Motion.fastEffects()) + shrinkHorizontally(),
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            Surface(
                onClick = { viewModel.saveZoomDisplayMode(displayMode.next()) },
                shape = CircleShape,
                color = pillSurfaceColor,
                contentColor = colorScheme.onSurface,
                modifier = Modifier.size(M3ZoomBarHeight)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = AppIcons.SwapHoriz,
                        contentDescription = stringResource(R.string.toggle_display_mode),
                        modifier = Modifier.size(17.dp).autoRotate()
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !isContinuousZooming,
            enter = fadeIn(M3Motion.fastEffects()) + expandHorizontally(),
            exit = fadeOut(M3Motion.fastEffects()) + shrinkHorizontally(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            if (trailingAction != null) {
                trailingAction()
            } else {
                Surface(
                    shape = CircleShape,
                    color = pillSurfaceColor,
                    modifier = Modifier.size(M3ZoomBarHeight)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MeteringModeButton(
                            mode = cameraState.meteringMode,
                            onModeChange = onMeteringModeChange,
                            enabled = !cameraState.videoRecordingState.isRecording &&
                                !cameraState.videoRecordingState.isProcessing
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = if (isContinuousZooming) 0.dp else 44.dp)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            if (!isCameraReady) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = colorScheme.primary,
                    strokeWidth = 2.dp
                )
            } else if (isContinuousZooming) {
                M3ContinuousZoomRuler(
                    zoomRatio = frontZoomRatio ?: internalZoomRatio,
                    minZoom = minZoom,
                    maxZoom = maxZoom,
                    mainCamera = mainCamera,
                    displayMode = displayMode,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val effectiveStops = remember(zoomStops, customZoomStop, replacedStopIndex, frontZoomRatio) {
                    if (frontZoomRatio != null) {
                        includeCurrentZoomStop(zoomStops, frontZoomRatio)
                    } else {
                        buildM3EffectiveZoomStops(zoomStops, customZoomStop, replacedStopIndex)
                    }
                }
                val stopItems = remember(effectiveStops, availableCameras, currentCamera) {
                    buildZoomStopItems(
                        stops = effectiveStops,
                        availableCameras = availableCameras,
                        currentCamera = currentCamera
                    )
                }
                M3DiscreteZoomPill(
                    zoomRatio = frontZoomRatio ?: internalZoomRatio,
                    stopItems = stopItems,
                    macroCameras = macroCameras,
                    currentCameraId = currentCameraIdState,
                    mainCamera = mainCamera,
                    displayMode = displayMode,
                    containerColor = pillSurfaceColor,
                    onZoomChange = { stop ->
                        if (frontZoomRatio == null || abs(stop - frontZoomRatio) > 0.01f) {
                            val targetStop = if (customZoomStop != null && stop == customZoomStop) originalStopRatio else stop
                            onZoomStopClick(targetStop)
                        }
                        customZoomStop = null
                        replacedStopIndex = -1
                    },
                    onLensSwitch = onLensSwitch
                )
            }
        }
    }
}

@Composable
private fun M3DiscreteZoomPill(
    zoomRatio: Float,
    stopItems: List<ZoomStopItem>,
    macroCameras: List<CameraInfo>,
    currentCameraId: String,
    mainCamera: CameraInfo?,
    displayMode: ZoomDisplayMode,
    containerColor: Color,
    onZoomChange: (Float) -> Unit,
    onLensSwitch: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val showCurrentFrontZoom = mainCamera?.lensType == LensType.FRONT
    val totalCount = stopItems.size + macroCameras.size
    val compact = totalCount > 5
    val scrollState = rememberScrollState()

    // Exact 36.dp height matching both flanking action circles
    Surface(
        modifier = modifier.height(M3ZoomBarHeight),
        shape = CircleShape,
        color = containerColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .then(if (compact) Modifier.horizontalScroll(scrollState) else Modifier)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val isCurrentMacro = macroCameras.any { it.cameraId == currentCameraId }
            val selectedStopIndex = if (isCurrentMacro) -1 else stopItems.indices.minByOrNull {
                val item = stopItems[it]
                if (item.containsCamera(currentCameraId) && abs(item.zoomRatio - zoomRatio) <= 0.01f) {
                    -1f
                } else {
                    abs(item.zoomRatio - zoomRatio)
                }
            }

            stopItems.forEachIndexed { index, item ->
                val stop = item.zoomRatio
                val isSelected = index == selectedStopIndex && abs(stop - zoomRatio) <= 0.01f
                val displayedZoomRatio = if (showCurrentFrontZoom && isSelected) zoomRatio else stop
                val label = when (displayMode) {
                    ZoomDisplayMode.ZOOM_RATIO -> formatZoomRatioLabel(displayedZoomRatio)
                    ZoomDisplayMode.FOCAL_LENGTH -> zoomRatioToFocalLength(displayedZoomRatio, mainCamera)
                } + if (item.isCustomLensStop) "*" else ""

                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) colorScheme.primary else Color.Transparent,
                    animationSpec = M3Motion.fastEffects(),
                    label = "m3ZoomStopBg"
                )
                val fgColor by animateColorAsState(
                    targetValue = if (isSelected) colorScheme.onPrimary else colorScheme.onSurface.copy(alpha = 0.86f),
                    animationSpec = M3Motion.fastEffects(),
                    label = "m3ZoomStopFg"
                )
                val horizontalPad by animateDpAsState(
                    targetValue = if (isSelected) 10.dp else 7.dp,
                    animationSpec = M3Motion.dpFastSpatial(),
                    label = "m3ZoomStopPad"
                )

                // Uniform 28.dp height + single-line Box overlay keeps every digit on the exact same baseline
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(bgColor)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.Button) {
                            val cameraId = item.targetCameraId(currentCameraId)
                            if (cameraId != null && cameraId != currentCameraId) {
                                onLensSwitch(cameraId)
                            } else {
                                onZoomChange(stop)
                            }
                        }
                        .padding(horizontal = horizontalPad)
                        .autoRotate(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = fgColor,
                        style = MaterialTheme.typography.labelMedium.tabularNumerals().copy(
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip
                    )
                    if (item.isLensStop && !isSelected) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 2.dp)
                                .size(2.5.dp)
                                .clip(CircleShape)
                                .background(colorScheme.onSurfaceVariant.copy(alpha = 0.65f))
                        )
                    }
                }
            }

            if (macroCameras.isNotEmpty()) {
                if (stopItems.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(12.dp)
                            .background(colorScheme.onSurfaceVariant.copy(alpha = 0.28f))
                    )
                }
                macroCameras.forEach { macroCam ->
                    val isSelected = macroCam.cameraId == currentCameraId
                    val bgColor by animateColorAsState(
                        targetValue = if (isSelected) colorScheme.primary else Color.Transparent,
                        animationSpec = M3Motion.fastEffects(),
                        label = "m3MacroBg"
                    )
                    val tint by animateColorAsState(
                        targetValue = if (isSelected) colorScheme.onPrimary else colorScheme.onSurface.copy(alpha = 0.86f),
                        animationSpec = M3Motion.fastEffects(),
                        label = "m3MacroTint"
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(30.dp)
                            .clip(CircleShape)
                            .background(bgColor)
                            .semantics { selected = isSelected }
                            .clickable(role = Role.Button) { onLensSwitch(macroCam.cameraId) }
                            .autoRotate(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = AppIcons.FilterVintage,
                            contentDescription = stringResource(R.string.m3_camera_macro),
                            tint = tint,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun M3ContinuousZoomRuler(
    zoomRatio: Float,
    minZoom: Float,
    maxZoom: Float,
    mainCamera: CameraInfo?,
    displayMode: ZoomDisplayMode,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val displayLabel = when (displayMode) {
        ZoomDisplayMode.ZOOM_RATIO -> formatZoomRatioLabel(zoomRatio)
        ZoomDisplayMode.FOCAL_LENGTH -> zoomRatioToFocalLength(zoomRatio, mainCamera)
    }

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 5.dp)
            ) {
                val centerX = size.width / 2f
                val bottomY = size.height
                val currentLog = ln(zoomRatio.coerceAtLeast(0.1f))
                val minLog = ln(minZoom.coerceAtLeast(0.1f))
                val maxLog = ln(maxZoom.coerceAtLeast(minZoom + 0.01f))
                val pixelsPerLogUnit = size.width * 0.55f
                val stepLog = 0.045f

                val startStep = ((minLog - currentLog) / stepLog).toInt()
                val endStep = ((maxLog - currentLog) / stepLog).toInt()
                for (step in startStep..endStep) {
                    val tickLog = (currentLog / stepLog).toInt() * stepLog + step * stepLog
                    if (tickLog < minLog - 0.001f || tickLog > maxLog + 0.001f) continue
                    val x = centerX + (tickLog - currentLog) * pixelsPerLogUnit
                    if (x < 0f || x > size.width) continue
                    val edgeFade = (1f - abs(x - centerX) / (size.width * 0.52f)).coerceIn(0f, 1f)
                    val tickIndex = (tickLog / stepLog).toInt()
                    val isMajor = tickIndex % 5 == 0
                    val tickHeight = if (isMajor) size.height * 0.55f else size.height * 0.30f
                    val tickColor = if (isMajor) {
                        colorScheme.onSurface.copy(alpha = 0.72f * edgeFade)
                    } else {
                        colorScheme.onSurfaceVariant.copy(alpha = 0.45f * edgeFade)
                    }
                    drawLine(
                        color = tickColor,
                        start = Offset(x, bottomY - tickHeight),
                        end = Offset(x, bottomY),
                        strokeWidth = if (isMajor) 2.dp.toPx() else 1.2.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }

                drawLine(
                    color = colorScheme.primary,
                    start = Offset(centerX, 2.dp.toPx()),
                    end = Offset(centerX, bottomY),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            Surface(
                shape = CircleShape,
                color = colorScheme.primary,
                contentColor = colorScheme.onPrimary
            ) {
                Text(
                    text = displayLabel,
                    style = MaterialTheme.typography.labelMedium.tabularNumerals(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                )
            }
        }
    }
}

/**
 * Material 3 Borderless Vertical Zoom Rail for XPAN viewfinder side controls.
 */
@Composable
internal fun M3ZoomControlBarVertical(
    viewModel: CameraViewModel,
    zoomRatio: Float,
    availableCameras: List<CameraInfo>,
    currentCameraId: String,
    onZoomChange: (Float) -> Unit,
    onZoomStopClick: (Float) -> Unit,
    onLensSwitch: (String) -> Unit,
    onMeteringModeChange: (MeteringMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val displayMode by viewModel.zoomDisplayMode.collectAsState()
    val currentCamera = availableCameras.find { it.cameraId == currentCameraId }
    val frontCamera = currentCamera?.takeIf { it.lensType == LensType.FRONT }
    val mainCamera = frontCamera ?: availableCameras.find { it.lensType == LensType.BACK_MAIN }
    val customFocalLengths by preferenceValue { it.customFocalLengths }
    val hiddenFocalLengths by preferenceValue { it.hiddenFocalLengths }
    val lensZoomStops = viewModel.calculateLensZoomStops(availableCameras, currentCamera)
    val zoomStops = viewModel.allZoomStops(lensZoomStops, mainCamera, currentCamera, customFocalLengths, hiddenFocalLengths)
    val macroCameras = remember(availableCameras) {
        availableCameras.filter { it.lensType == LensType.BACK_MACRO }
    }
    val cameraState by viewModel.state.collectAsState()
    val frontZoomRatio = frontCamera?.let { cameraState.zoomRatio * it.frontDisplayZoomBase() }
    val frontZoomRange = frontCamera?.frontDisplayZoomRange()
    val minZoom = remember(cameraState.availableCameras, frontCamera) {
        frontZoomRange?.start ?: cameraState.availableCameras.filter { it.lensType != LensType.FRONT }
            .minOfOrNull { it.minZoom * it.displayIntrinsicZoomRatio } ?: 1f
    }
    val maxZoom = remember(cameraState.availableCameras, frontCamera) {
        frontZoomRange?.endInclusive ?: cameraState.availableCameras.filter { it.lensType != LensType.FRONT }
            .maxOfOrNull { it.maxZoom * it.displayIntrinsicZoomRatio } ?: 20f
    }
    var internalZoomRatio by remember { mutableFloatStateOf(zoomRatio) }
    LaunchedEffect(frontZoomRatio ?: zoomRatio) {
        internalZoomRatio = frontZoomRatio ?: zoomRatio
    }

    val effectiveStops = remember(zoomStops, frontZoomRatio) {
        if (frontZoomRatio != null) includeCurrentZoomStop(zoomStops, frontZoomRatio) else zoomStops
    }
    val stopItems = remember(effectiveStops, availableCameras, currentCamera) {
        buildZoomStopItems(effectiveStops, availableCameras, currentCamera)
    }

    Surface(
        modifier = modifier
            .pointerInput(minZoom, maxZoom) {
                detectVerticalDragGestures { change, dragAmount ->
                    change.consume()
                    val newZoom = (internalZoomRatio * exp(-dragAmount.toDouble() * 0.0025).toFloat())
                        .coerceIn(minZoom, maxZoom)
                    internalZoomRatio = newZoom
                    onZoomChange(newZoom)
                }
            },
        shape = RoundedCornerShape(22.dp),
        color = colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { viewModel.saveZoomDisplayMode(displayMode.next()) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.SwapHoriz,
                    contentDescription = stringResource(R.string.toggle_display_mode),
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp).autoRotate()
                )
            }

            val isCurrentMacro = macroCameras.any { it.cameraId == currentCameraId }
            val currentZoom = frontZoomRatio ?: internalZoomRatio
            val selectedIndex = if (isCurrentMacro) -1 else stopItems.indices.minByOrNull {
                abs(stopItems[it].zoomRatio - currentZoom)
            }

            stopItems.forEachIndexed { index, item ->
                val isSelected = index == selectedIndex && abs(item.zoomRatio - currentZoom) <= 0.01f
                val label = when (displayMode) {
                    ZoomDisplayMode.ZOOM_RATIO -> formatZoomRatioLabel(item.zoomRatio)
                    ZoomDisplayMode.FOCAL_LENGTH -> zoomRatioToFocalLength(item.zoomRatio, mainCamera)
                }
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 28.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) colorScheme.primary else Color.Transparent)
                        .clickable(role = Role.Button) {
                            val cameraId = item.targetCameraId(currentCameraId)
                            if (cameraId != null && cameraId != currentCameraId) {
                                onLensSwitch(cameraId)
                            } else {
                                onZoomStopClick(item.zoomRatio)
                            }
                        }
                        .autoRotate(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) colorScheme.onPrimary else colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall.tabularNumerals(),
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }

            MeteringModeButton(
                mode = cameraState.meteringMode,
                onModeChange = onMeteringModeChange,
                enabled = !cameraState.videoRecordingState.isRecording &&
                    !cameraState.videoRecordingState.isProcessing
            )
        }
    }
}

private fun buildM3EffectiveZoomStops(
    zoomStops: List<Float>,
    customZoomStop: Float?,
    replacedStopIndex: Int
): List<Float> {
    if (customZoomStop == null || replacedStopIndex !in zoomStops.indices) {
        return zoomStops
    }
    return zoomStops.toMutableList().apply {
        this[replacedStopIndex] = customZoomStop
    }
}
