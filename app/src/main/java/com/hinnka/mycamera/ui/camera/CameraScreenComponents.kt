package com.hinnka.mycamera.ui.camera

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import kotlin.math.abs
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.offset
import com.hinnka.mycamera.ui.prefs.rememberUserPreferencesRepository
import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.ui.prefs.rememberPreference
import com.hinnka.mycamera.ui.prefs.preferenceValue
import android.app.Activity
import android.widget.Toast
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraMetadata
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.accentContentColor
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.camera.m3.M3CameraControlsSheet
import com.hinnka.mycamera.ui.camera.m3.M3CameraLayout
import com.hinnka.mycamera.ui.camera.m3.M3LivePhotoBadge
import com.hinnka.mycamera.ui.camera.m3.M3MultipleExposureOverlay
import com.hinnka.mycamera.ui.camera.m3.hasNonProManualAdjustments
import com.hinnka.mycamera.MyCameraApplication
import com.hinnka.mycamera.R
import com.hinnka.mycamera.lut.PresetThumbnailInput
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.FocusPointSource
import com.hinnka.mycamera.camera.LensType
import com.hinnka.mycamera.camera.MeteringMode
import com.hinnka.mycamera.camera.PhotoCaptureProgress
import com.hinnka.mycamera.data.CaptureButtonStyle
import com.hinnka.mycamera.data.DevelopAnimationStyle
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.model.LutSelectorMode
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.ui.components.*
import com.hinnka.mycamera.utils.OrientationObserver
import com.hinnka.mycamera.viewmodel.CameraViewModel
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VideoAspectRatio
import com.hinnka.mycamera.video.VideoFpsPreset
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.video.VideoResolutionPreset
import com.hinnka.mycamera.video.VideoStabilizationMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.*
import com.hinnka.mycamera.ui.icons.AppIcons

@Composable
fun MultipleExposureOverlay(
    state: com.hinnka.mycamera.viewmodel.MultipleExposureSessionState,
    onFinish: () -> Unit,
    onUndo: () -> Unit,
    onCancel: () -> Unit,
    onFrameOpacityChange: (Int, Float) -> Unit,
    onNextFrameOpacityChange: (Float) -> Unit,
    onResetOpacities: () -> Unit,
    modifier: Modifier = Modifier
) {
    var opacityPanelExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(state.enabled) {
        if (!state.enabled) {
            opacityPanelExpanded = false
        }
    }

    Box(modifier = modifier.padding(8.dp)) {
        Column(
            modifier = Modifier.align(Alignment.TopEnd),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                modifier = Modifier.wrapContentWidth(),
                color = Color.Transparent,
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier = Modifier
                        .background(
                            brush = Brush.horizontalGradient(
                                listOf(
                                    Color(0xD90D1117),
                                    Color(0xB8141B22)
                                )
                            ),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Layers,
                        contentDescription = null,
                        tint = AccentColor,
                        modifier = Modifier.size(16.dp)
                    )

                    Text(
                        text = "${state.capturedCount}/${state.targetCount}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge.copy(
                            shadow = ViewfinderTextShadow
                        )
                    )

                    IconButton(
                        onClick = { opacityPanelExpanded = !opacityPanelExpanded },
                        enabled = !state.isProcessing,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = stringResource(R.string.multiple_exposure_frame_opacity),
                            modifier = Modifier.size(16.dp),
                            tint = if (opacityPanelExpanded || state.hasCustomOpacity) AccentColor else Color.White
                        )
                    }

                    if (state.isSessionActive) {
                        IconButton(
                            onClick = onUndo,
                            enabled = state.capturedCount > 0 && !state.isProcessing,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                AppIcons.AutoMirroredOutlinedUndo,
                                contentDescription = stringResource(R.string.multiple_exposure_undo),
                                modifier = Modifier.size(16.dp),
                                tint = Color.White
                            )
                        }

                        IconButton(
                            onClick = onFinish,
                            enabled = state.canFinish,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = stringResource(R.string.multiple_exposure_finish),
                                modifier = Modifier.size(16.dp),
                                tint = AccentColor
                            )
                        }

                        IconButton(
                            onClick = onCancel,
                            enabled = !state.isProcessing,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.multiple_exposure_cancel),
                                modifier = Modifier.size(16.dp),
                                tint = Color.Red
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = opacityPanelExpanded,
                enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
                exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
            ) {
                Column(
                    modifier = Modifier
                        .width(236.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color(0xE60D1117),
                                    Color(0xCC141B22)
                                )
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                        .pointerInput(Unit) { detectTapGestures {} }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.multiple_exposure_frame_opacity),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                        IconButton(
                            onClick = onResetOpacities,
                            enabled = state.hasCustomOpacity && !state.isProcessing,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.RestartAlt,
                                contentDescription = stringResource(R.string.multiple_exposure_reset_opacity),
                                modifier = Modifier.size(16.dp),
                                tint = if (state.hasCustomOpacity) AccentColor else Color.White.copy(alpha = 0.35f)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        state.frames.forEach { frame ->
                            MultipleExposureOpacitySliderRow(
                                label = stringResource(R.string.multiple_exposure_frame_label, frame.index),
                                opacity = frame.opacity,
                                enabled = !state.isProcessing,
                                accentColor = AccentColor,
                                labelColor = Color.White.copy(alpha = 0.88f),
                                valueColor = Color.White,
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                onOpacityChange = { onFrameOpacityChange(frame.index, it) }
                            )
                        }
                        if (state.capturedCount < state.targetCount) {
                            MultipleExposureOpacitySliderRow(
                                label = stringResource(
                                    R.string.multiple_exposure_next_frame_label,
                                    state.capturedCount + 1
                                ),
                                opacity = state.nextFrameOpacity,
                                enabled = !state.isProcessing,
                                accentColor = AccentColor,
                                labelColor = AccentColor.copy(alpha = 0.95f),
                                valueColor = AccentColor,
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                onOpacityChange = onNextFrameOpacityChange
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MultipleExposureOpacitySliderRow(
    label: String,
    opacity: Float,
    enabled: Boolean,
    accentColor: Color,
    labelColor: Color,
    valueColor: Color,
    inactiveTrackColor: Color,
    onOpacityChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = label,
            color = labelColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.width(64.dp)
        )
        Slider(
            value = opacity.coerceIn(
                com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MIN_OPACITY,
                com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MAX_OPACITY
            ),
            onValueChange = onOpacityChange,
            valueRange = com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MIN_OPACITY..com.hinnka.mycamera.viewmodel.MULTIPLE_EXPOSURE_MAX_OPACITY,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
                inactiveTrackColor = inactiveTrackColor
            ),
            modifier = Modifier
                .weight(1f)
                .height(26.dp)
        )
        Text(
            text = "${kotlin.math.round(opacity * 100f).toInt()}%",
            color = valueColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.width(34.dp)
        )
    }
}

@Composable
internal fun Controls(
    state: CameraState,
    viewModel: CameraViewModel,
    galleryViewModel: GalleryViewModel?,
    latestPhoto: com.hinnka.mycamera.gallery.MediaData?,
    useMultipleExposure: Boolean,
    multipleExposureState: com.hinnka.mycamera.viewmodel.MultipleExposureSessionState,
    onGalleryThumbnailBoundsChanged: (Rect) -> Unit,
    onFilterClick: () -> Unit,
    isFilterPanelOpen: Boolean,
    filterPanelTransition: Transition<Boolean>,
    capturePlacement: CameraCapturePlacement,
    filterSelector: @Composable (Boolean) -> Unit,
    onCaptureModeSelected: (CameraShootingMode) -> Unit,
    modeSwitchEnabled: Boolean,
    onCaptureTap: () -> Unit,
    onGalleryClick: () -> Unit,
    sideControlInset: Dp?,
    shutterLift: Dp = 0.dp,
    modifier: Modifier = Modifier.fillMaxSize()
) {
    val captureButtonStyle by preferenceValue { it.captureButtonStyle }
    val captureButtonColor by preferenceValue { it.captureButtonColor }
    val captureButtonImagePath by preferenceValue { it.captureButtonImagePath }
    val captureProcessingState by viewModel.captureProcessingState.collectAsState()
    val capturedThumbnail by viewModel.capturedThumbnail.collectAsState()
    val mountPanel = filterPanelTransition.targetState
    val showOptions = filterPanelTransition.currentState
    var panelMounted by remember { mutableStateOf(false) }
    var optionsLoaded by remember { mutableStateOf(false) }
    if ((mountPanel && !panelMounted) || (showOptions && !optionsLoaded)) {
        SideEffect {
            if (mountPanel) panelMounted = true
            if (showOptions) optionsLoaded = true
        }
    }
    val focusManager = LocalFocusManager.current
    var modeHasFocus by remember { mutableStateOf(false) }
    var panelHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(mountPanel, showOptions) {
        if (if (mountPanel) modeHasFocus else panelHasFocus) focusManager.clearFocus(force = true)
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        CameraCaptureControlsLayout(
            transition = filterPanelTransition,
            placement = capturePlacement,
            shutterLift = shutterLift,
            modifier = Modifier.fillMaxWidth(),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (sideControlInset == null) Modifier.widthIn(max = 460.dp) else Modifier),
                contentAlignment = Alignment.Center
            ) {
                val isRecording = state.videoRecordingState.isRecording
                val isProcessing = state.videoRecordingState.isProcessing
                val recordingActionSize = 32.dp
                val recordingActionSpacing = 8.dp
                val centerControlsHalfWidth = CameraControlsLayoutDefaults.CaptureButtonSize / 2 +
                    if (isRecording) recordingActionSize + recordingActionSpacing else 0.dp
                val availableFilterWidth = (maxWidth / 2 - centerControlsHalfWidth - 16.dp)
                    .coerceAtLeast(0.dp)
                val filterWidth = minOf(CameraControlsLayoutDefaults.SideButtonSize, availableFilterWidth)
                val filterEndInset = minOf(sideControlInset ?: 40.dp, availableFilterWidth - filterWidth)

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = sideControlInset ?: 32.dp)
                        .onGloballyPositioned { coordinates ->
                            onGalleryThumbnailBoundsChanged(coordinates.boundsInRoot())
                        }
                        .autoRotate()
                ) {
                    GalleryThumbnail(
                        latestPhoto = latestPhoto,
                        viewModel = galleryViewModel,
                        capturedThumbnail = capturedThumbnail,
                        onCapturedThumbnailLoaded = viewModel::acknowledgeCapturedThumbnail,
                        onClick = onGalleryClick
                    )
                    key(capturedThumbnail?.captureId) {
                        GalleryProcessingOverlay(
                            pendingCount = if (capturedThumbnail == null || capturedThumbnail?.bitmap != null ||
                                capturedThumbnail?.finalThumbnailLoaded == true
                            ) {
                                captureProcessingState.pendingCount
                            } else {
                                0
                            },
                            completedCount = captureProcessingState.completedCount,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }

                CaptureButton(
                    captureMode = state.captureMode,
                    isProfessionalMode = state.isRawCaptureEnabled,
                    isCapturing = state.isCapturing,
                    photoCaptureProgress = state.photoCaptureProgress,
                    isBurstCapturing = state.burstCapturing,
                    isVideoRecording = state.videoRecordingState.isRecording,
                    isVideoProcessing = state.videoRecordingState.isProcessing,
                    isPaused = state.videoRecordingState.isPaused,
                    allowLongPress = state.captureMode.isPhoto &&
                        !useMultipleExposure && !state.ultraHighResolutionEnabled,
                    multipleExposureEnabled = useMultipleExposure && state.captureMode.isPhoto,
                    multipleExposureProgress = multipleExposureState.capturedCount.toFloat() /
                            multipleExposureState.targetCount.coerceAtLeast(1).toFloat(),
                    customStyle = captureButtonStyle,
                    customColor = captureButtonColor,
                    customImagePath = captureButtonImagePath,
                    onTap = onCaptureTap,
                    onLongPressStart = { viewModel.startContinuousCapture() },
                    onLongPressEnd = { viewModel.stopContinuousCapture() },
                )

                if (isRecording) {
                    // Both recording actions share the shutter's center and spacing.
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(recordingActionSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = {
                                if (state.videoRecordingState.isPaused) {
                                    viewModel.resumeVideoRecording()
                                } else {
                                    viewModel.pauseVideoRecording()
                                }
                            },
                            modifier = Modifier
                                .size(recordingActionSize)
                                .autoRotate()
                        ) {
                            Icon(
                                imageVector = if (state.videoRecordingState.isPaused) Icons.Default.PlayArrow else AppIcons.Pause,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(CameraControlsLayoutDefaults.CaptureButtonSize))

                        IconButton(
                            onClick = { viewModel.captureVideoFrame() },
                            modifier = Modifier
                                .size(recordingActionSize)
                                .autoRotate()
                        ) {
                            Icon(
                                imageVector = AppIcons.CameraAlt,
                                contentDescription = stringResource(R.string.take_photo),
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                PhysicalButton(
                    onClick = onFilterClick,
                    enabled = !isProcessing,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = filterEndInset)
                        .size(width = filterWidth, height = CameraControlsLayoutDefaults.SideButtonSize)
                        .autoRotate()
                        .semantics { selected = isFilterPanelOpen },
                    shape = CircleShape
                ) {
                    Icon(
                        imageVector = AppIcons.ColorFilters,
                        contentDescription = stringResource(R.string.filters_panel),
                        tint = (if (isFilterPanelOpen) AccentColor else Color.White).copy(
                            alpha = if (isProcessing) 0.35f else 1f
                        ),
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth()
                    .onFocusChanged { modeHasFocus = it.hasFocus }.focusGroup(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(CameraControlsLayoutDefaults.ModeSwitcherSpacing))
                val showUltraHighResolution = state.ultraHighResolutionSupported || state.ultraHighResolutionEnabled
                key(showUltraHighResolution) {
                    CaptureModeSwitcher(
                        shootingMode = when {
                            state.captureMode == CaptureMode.VIDEO -> CameraShootingMode.VIDEO
                            state.captureMode == CaptureMode.PORTRAIT && CaptureMode.PORTRAIT.isAvailable ->
                                CameraShootingMode.PORTRAIT
                            state.ultraHighResolutionEnabled -> CameraShootingMode.ULTRA_HIGH_RESOLUTION
                            state.isMonochromeMode -> CameraShootingMode.MONOCHROME
                            state.isProfessionalMode -> CameraShootingMode.PROFESSIONAL
                            else -> CameraShootingMode.PHOTO
                        },
                        professionalModeEnabled = state.isRawSupported,
                        showUltraHighResolution = showUltraHighResolution,
                        ultraHighResolutionModeEnabled = state.ultraHighResolutionSupported &&
                            state.canChangeUltraHighResolutionMode,
                        enabled = modeSwitchEnabled &&
                            !state.videoRecordingState.isRecording &&
                            !state.videoRecordingState.isProcessing &&
                            (!state.ultraHighResolutionEnabled || state.canChangeUltraHighResolutionMode),
                        onModeSelected = onCaptureModeSelected
                    )
                }
            }

            Box(Modifier.fillMaxWidth().onFocusChanged { panelHasFocus = it.hasFocus }.focusGroup()) {
                if (panelMounted || mountPanel) {
                    Column(Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(6.dp))
                        filterSelector(optionsLoaded || showOptions)
                    }
                }
            }
        }
    }
}

/** Keeps render progress independent of the shutter and the optional photo fly-in animation. */
@Composable
private fun GalleryProcessingOverlay(
    pendingCount: Int,
    completedCount: Long,
    modifier: Modifier = Modifier
) {
    val completionAlpha = remember { Animatable(0f) }
    var lastAcknowledgedCompletion by remember { mutableLongStateOf(completedCount) }
    val thumbnailShape = RoundedCornerShape(10.dp)

    LaunchedEffect(pendingCount, completedCount) {
        if (pendingCount > 0) {
            completionAlpha.snapTo(0f)
        } else if (completedCount != lastAcknowledgedCompletion) {
            lastAcknowledgedCompletion = completedCount
            // A neutral highlight acknowledges completion without implying success on failure.
            completionAlpha.snapTo(0f)
            completionAlpha.animateTo(0.75f, tween(durationMillis = 120))
            completionAlpha.animateTo(0f, tween(durationMillis = 700))
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AnimatedVisibility(
            visible = pendingCount > 0,
            enter = fadeIn(tween(durationMillis = 180)),
            exit = fadeOut(tween(durationMillis = 220)),
            modifier = Modifier.matchParentSize()
        ) {
            // Keep the photo visible beneath a soft diagonal reflection. The transition is
            // disposed after fade-out, so an idle thumbnail does not keep requesting frames.
            val transition = rememberInfiniteTransition(label = "thumbnailProcessing")
            val sweep = transition.animateFloat(
                initialValue = -1f,
                targetValue = 2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1800, delayMillis = 200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "thumbnailLightSweep"
            )
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(thumbnailShape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), thumbnailShape)
            ) {
                drawRect(Color.Black.copy(alpha = 0.08f))
                val centerX = size.width * sweep.value
                val bandWidth = size.width * 0.65f
                drawRect(
                    brush = Brush.linearGradient(
                        0f to Color.Transparent,
                        0.3f to Color.White.copy(alpha = 0.03f),
                        0.5f to Color.White.copy(alpha = 0.24f),
                        0.7f to Color.White.copy(alpha = 0.03f),
                        1f to Color.Transparent,
                        start = Offset(centerX - bandWidth, 0f),
                        end = Offset(centerX + bandWidth, size.height * 0.7f)
                    )
                )
            }
        }
        if (completionAlpha.value > 0f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(thumbnailShape)
                    .background(Color.White.copy(alpha = completionAlpha.value * 0.08f))
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = completionAlpha.value),
                        shape = thumbnailShape
                    )
            )
        }
    }
}

/**
 * 拍照按钮
 */
@Composable
fun CaptureButton(
    captureMode: CaptureMode,
    isProfessionalMode: Boolean,
    isCapturing: Boolean,
    photoCaptureProgress: PhotoCaptureProgress?,
    isBurstCapturing: Boolean,
    isVideoRecording: Boolean,
    isVideoProcessing: Boolean,
    isPaused: Boolean,
    allowLongPress: Boolean,
    multipleExposureEnabled: Boolean,
    multipleExposureProgress: Float,
    customStyle: CaptureButtonStyle,
    customColor: Int,
    customImagePath: String?,
    onTap: () -> Unit,
    onLongPressStart: () -> Unit,
    onLongPressEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progressColor = AccentColor
    val showMultipleExposureProgress = captureMode.isPhoto && multipleExposureEnabled
    val showCaptureProgress = captureMode.isPhoto && isCapturing
    val showVideoProcessingProgress = captureMode == CaptureMode.VIDEO && isVideoProcessing
    val showActivityProgress = showCaptureProgress || showVideoProcessingProgress
    val progressRingCount = (if (showMultipleExposureProgress) 1 else 0) +
        (if (showActivityProgress) 1 else 0)
    val infiniteTransition = rememberInfiniteTransition(label = "infinite transition")
    var isPressed by remember { mutableStateOf(false) }
    val customImage = remember(customImagePath) {
        customImagePath
            ?.let(::File)
            ?.takeIf(File::isFile)
    }

    val scale by animateFloatAsState(
        targetValue = if (isPressed || isCapturing || isVideoRecording || isVideoProcessing) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.5f),
        label = "captureScale"
    )

    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Reverse
        ),
        label = "videoPulse"
    )

    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "captureProgressRotation"
    )

    val captureProgress = rememberPhotoCaptureProgress(
        photoCaptureProgress.takeIf { isCapturing && captureMode.isPhoto }
    )

    val currentDisabled by rememberUpdatedState(
        isCapturing ||
            isVideoProcessing ||
            (captureMode == CaptureMode.VIDEO && isVideoRecording)
    )

    PhysicalButton(
        modifier = modifier
            .size(CameraControlsLayoutDefaults.CaptureButtonSize)
            .scale(scale)
            .pointerInput(allowLongPress) {
                var isLongPressStarted = false
                detectTapGestures(
                    onTap = {
                        if (!isCapturing && !isVideoProcessing) {
                            onTap()
                        }
                    },
                    onLongPress = if (allowLongPress) {
                        {
                            if (!currentDisabled) {
                                isLongPressStarted = true
                                onLongPressStart()
                            }
                        }
                    } else null,
                    onPress = {
                        isPressed = true
                        isLongPressStarted = false
                        try {
                            tryAwaitRelease()
                        } finally {
                            isPressed = false
                            if (isLongPressStarted) {
                                onLongPressEnd()
                            }
                        }
                    }
                )
            },
        shape = CircleShape,
        contentAlignment = Alignment.Center
    ) {
        val ringColor = when {
            captureMode == CaptureMode.VIDEO && isVideoProcessing ->
                Color.White.copy(alpha = 0.5f)
            captureMode == CaptureMode.VIDEO && isVideoRecording -> {
                if (isPaused) Color.White.copy(alpha = 0.8f)
                else Color.Red.copy(alpha = pulseAlpha)
            }
            else -> Color.White.copy(alpha = 0.32f)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(
                    width = 1.dp,
                    color = ringColor,
                    shape = CircleShape
                )
        )

        // Center shutter surface
        val centerPadding by animateDpAsState(
            targetValue = when {
                captureMode == CaptureMode.VIDEO && isVideoRecording -> 19.dp
                progressRingCount > 0 -> CaptureProgressRingDefaults.contentPadding(progressRingCount)
                else -> 2.dp
            },
            animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessLow),
            label = "centerPadding"
        )
        val centerCorner by animateDpAsState(
            targetValue = if (captureMode == CaptureMode.VIDEO && isVideoRecording) 8.dp else 36.dp,
            label = "centerCorner"
        )
        val defaultCenterBackground = when {
            captureMode == CaptureMode.VIDEO -> {
                Modifier.background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFFFF6668),
                            Color(0xFFE4383C)
                        )
                    )
                )
            }
            isProfessionalMode -> Modifier.background(AccentColor)
            else -> {
                Modifier.background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.White,
                            Color(0xFFD7D7D7)
                        )
                    )
                )
            }
        }
        val useCustomAppearance = captureMode != CaptureMode.VIDEO
        val centerBackgroundModifier = when {
            useCustomAppearance && customStyle == CaptureButtonStyle.COLOR ->
                Modifier.background(Color(customColor))
            else -> defaultCenterBackground
        }

        Box(
            modifier = Modifier
                .padding(centerPadding)
                .fillMaxSize()
                .clip(RoundedCornerShape(centerCorner))
                .then(centerBackgroundModifier)
        ) {
            if (
                useCustomAppearance &&
                customStyle == CaptureButtonStyle.IMAGE &&
                customImage != null
            ) {
                AsyncImage(
                    model = customImage,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .autoRotate(matchParentSize = true)
                )
            }
        }
        if (showMultipleExposureProgress) {
            CaptureProgressRing(
                color = progressColor,
                startAngle = -90f,
                sweepAngle = 360f * multipleExposureProgress.coerceIn(0f, 1f)
            )
        }
        if (showActivityProgress) {
            // The estimated capture duration can elapse before the capture actually finishes.
            val isWaitingForCapture = showCaptureProgress && !isBurstCapturing &&
                captureProgress.value >= 0.95f
            val isIndeterminate = isBurstCapturing || showVideoProcessingProgress ||
                isWaitingForCapture
            CaptureProgressRing(
                color = progressColor,
                startAngle = if (isIndeterminate) rotation - 90f else -90f,
                sweepAngle = when {
                    isWaitingForCapture -> 360f * 0.95f
                    isIndeterminate -> 90f
                    else -> 360f * captureProgress.value
                },
                inset = CaptureProgressRingDefaults.OuterInset +
                    if (showMultipleExposureProgress) CaptureProgressRingDefaults.RingSpacing else 0.dp,
                modifier = if (isIndeterminate) Modifier.progressSemantics()
                    else Modifier.progressSemantics(captureProgress.value)
            )
        }
    }
}

@Composable
internal fun rememberPhotoCaptureProgress(progress: PhotoCaptureProgress?): State<Float> {
    val fraction = remember(progress) {
        mutableFloatStateOf(progress?.fractionAt(SystemClock.elapsedRealtimeNanos()) ?: 0f)
    }
    LaunchedEffect(progress) {
        if (progress == null) return@LaunchedEffect
        while (isActive && fraction.floatValue < 1f) {
            withFrameNanos {
                fraction.floatValue = progress.fractionAt(SystemClock.elapsedRealtimeNanos())
            }
        }
    }
    return fraction
}

/**
 * Full-width scrolling mode switcher: the selected mode, drawn as a pill
 * in the accent color, is always scrolled to the horizontal centre. Tap a mode or drag the row;
 * a drag settles on the nearest selectable mode.
 */
@Composable
private fun CaptureModeSwitcher(
    shootingMode: CameraShootingMode,
    professionalModeEnabled: Boolean,
    showUltraHighResolution: Boolean,
    ultraHighResolutionModeEnabled: Boolean,
    enabled: Boolean,
    onModeSelected: (CameraShootingMode) -> Unit
) {
    val modes = remember(showUltraHighResolution) {
        CameraShootingMode.entries.filter { mode ->
            when (mode) {
                CameraShootingMode.PORTRAIT -> CaptureMode.PORTRAIT.isAvailable
                CameraShootingMode.ULTRA_HIGH_RESOLUTION -> showUltraHighResolution
                else -> true
            }
        }
    }
    val selectedIndex = modes.indexOf(shootingMode)
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnModeSelected by rememberUpdatedState(onModeSelected)
    val scope = rememberCoroutineScope()
    // Item centres in row coordinates, filled in by onPlaced.
    val itemCenters = remember { mutableStateListOf(*Array(modes.size) { Float.NaN }) }
    // Horizontal offset of the row inside the switcher, in px.
    val rowOffset = remember { Animatable(0f) }
    var positioned by remember { mutableStateOf(false) }

    fun isSelectable(mode: CameraShootingMode): Boolean = enabled && when (mode) {
        CameraShootingMode.PROFESSIONAL,
        CameraShootingMode.MONOCHROME -> professionalModeEnabled
        CameraShootingMode.ULTRA_HIGH_RESOLUTION -> ultraHighResolutionModeEnabled
        else -> true
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(CameraControlsLayoutDefaults.ModeSwitcherHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        val centerPx by rememberUpdatedState(constraints.maxWidth / 2f)
        fun offsetFor(index: Int): Float = centerPx - itemCenters[index]
        val measured = itemCenters.none { it.isNaN() }
        val selectedOffset = if (measured) offsetFor(selectedIndex) else null

        LaunchedEffect(selectedIndex, selectedOffset) {
            if (selectedOffset == null) return@LaunchedEffect
            if (positioned) {
                rowOffset.animateTo(selectedOffset, tween(durationMillis = 220))
            } else {
                rowOffset.snapTo(selectedOffset)
                positioned = true
            }
        }

        fun settleDrag() {
            if (!measured) return
            val targetIndex = modes.indices.filter { isSelectable(modes[it]) }
                .minByOrNull { abs(offsetFor(it) - rowOffset.value) }
            scope.launch {
                if (targetIndex == null || targetIndex == currentSelectedIndex) {
                    rowOffset.animateTo(offsetFor(currentSelectedIndex), tween(durationMillis = 220))
                    return@launch
                }
                currentOnModeSelected(modes[targetIndex])
                rowOffset.animateTo(offsetFor(targetIndex), tween(durationMillis = 220))
                // The selection can be refused (recording, unsupported RAW); fall back to the
                // mode actually in effect once the switch had time to apply.
                delay(ModeSwitcherSettleTimeoutMillis)
                if (currentSelectedIndex != targetIndex) {
                    rowOffset.animateTo(offsetFor(currentSelectedIndex), tween(durationMillis = 220))
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(enabled, professionalModeEnabled, ultraHighResolutionModeEnabled, measured) {
                    if (!enabled || !measured) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = { settleDrag() },
                        onDragCancel = { settleDrag() },
                    ) { change, dragAmount ->
                        change.consume()
                        val minOffset = centerPx - itemCenters.max()
                        val maxOffset = centerPx - itemCenters.min()
                        scope.launch {
                            rowOffset.snapTo((rowOffset.value + dragAmount).coerceIn(minOffset, maxOffset))
                        }
                    }
                }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to Color.Transparent,
                            0.1f to Color.Black,
                            0.9f to Color.Black,
                            1f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
                // Item centers and drag deltas both use physical x coordinates.
                .wrapContentWidth(align = AbsoluteAlignment.Left, unbounded = true)
                .absoluteOffset { IntOffset(rowOffset.value.roundToInt(), 0) }
                .graphicsLayer { alpha = if (positioned) 1f else 0f },
            horizontalArrangement = Arrangement.spacedBy(ModeSwitcherItemSpacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            modes.forEachIndexed { index, mode ->
                ModeSwitcherItem(
                    label = stringResource(mode.labelRes),
                    selected = mode == shootingMode,
                    enabled = isSelectable(mode),
                    onClick = { currentOnModeSelected(mode) },
                    modifier = Modifier.onPlaced { coordinates ->
                        itemCenters[index] =
                            coordinates.positionInParent().x + coordinates.size.width / 2f
                    }
                )
            }
        }
    }
}

private val ModeSwitcherItemSpacing = 8.dp
private const val ModeSwitcherSettleTimeoutMillis = 1500L

internal val CameraShootingMode.labelRes: Int
    get() = when (this) {
        CameraShootingMode.PROFESSIONAL -> R.string.capture_mode_professional
        CameraShootingMode.PHOTO -> R.string.capture_mode_photo
        CameraShootingMode.MONOCHROME -> R.string.capture_mode_monochrome
        CameraShootingMode.PORTRAIT -> R.string.capture_mode_portrait
        CameraShootingMode.ULTRA_HIGH_RESOLUTION -> R.string.capture_mode_ultra_high_resolution
        CameraShootingMode.VIDEO -> R.string.capture_mode_video
    }

@Composable
private fun ModeSwitcherItem(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The selected mode carries the capsule that used to frame the whole switcher.
    val capsuleBackground by animateColorAsState(
        targetValue = if (selected) Color.Black.copy(alpha = 0.28f) else Color.Transparent,
        animationSpec = tween(durationMillis = 220),
        label = "modeSwitcherCapsule"
    )
    val capsuleBorder by animateColorAsState(
        targetValue = if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent,
        animationSpec = tween(durationMillis = 220),
        label = "modeSwitcherCapsuleBorder"
    )
    val textColor by animateColorAsState(
        targetValue = when {
            selected -> AccentColor
            enabled -> Color.White.copy(alpha = 0.82f)
            else -> Color.White.copy(alpha = 0.3f)
        },
        animationSpec = tween(durationMillis = 220),
        label = "modeSwitcherText"
    )
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(18.dp))
            .background(capsuleBackground)
            .border(width = 0.5.dp, color = capsuleBorder, shape = RoundedCornerShape(18.dp))
            .semantics { this.selected = selected }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

internal fun cycleVideoResolution(state: CameraState): VideoResolutionPreset? {
    return nextOption(state.videoConfig.resolution, state.videoCapabilities.availableResolutions)
}

internal fun cycleVideoFps(state: CameraState): VideoFpsPreset? {
    return nextOption(state.videoConfig.fps, state.videoCapabilities.availableFps)
}

private fun cycleVideoAspectRatio(state: CameraState): VideoAspectRatio? {
    return nextOption(state.videoConfig.aspectRatio, state.videoCapabilities.availableAspectRatios)
}

private fun cycleVideoLogProfile(state: CameraState): VideoLogProfile? {
    return nextOption(state.videoConfig.logProfile, state.videoCapabilities.availableLogProfiles)
}

private fun <T> nextOption(current: T, options: List<T>): T? {
    if (options.isEmpty()) return null
    val currentIndex = options.indexOf(current)
    return if (currentIndex == -1) {
        options.firstOrNull()
    } else {
        options[(currentIndex + 1) % options.size]
    }
}

fun Modifier.autoRotate(
    dx: Dp = 0.dp,
    dy: Dp = 0.dp,
    matchParentSize: Boolean = false
): Modifier = composed {
    val rotationDegrees = OrientationObserver.uiRotationDegrees
    val targetDegrees = if (rotationDegrees != 0f) rotationDegrees - 180 else 0f

    val animatedDegrees by animateFloatAsState(
        targetValue = targetDegrees,
        animationSpec = tween(durationMillis = 300),
        label = "rotationAnimation"
    )

    layout { measurable, constraints ->
        val rad = Math.toRadians(animatedDegrees.toDouble())
        val cos = abs(cos(rad))
        val sin = abs(sin(rad))

        // 核心优化：匹配父布局大小时，如果旋转接近 90 度，交换约束，
        // 从而让子组件（如 AsyncImage）按旋转后的方向进行测量，实现“铺满”效果。
        val modifiedConstraints = if (matchParentSize && sin > 0.5f) {
            Constraints(
                minWidth = constraints.minHeight,
                maxWidth = constraints.maxHeight,
                minHeight = constraints.minWidth,
                maxHeight = constraints.maxWidth
            )
        } else {
            constraints
        }

        val placeable = measurable.measure(modifiedConstraints)
        val width = placeable.width
        val height = placeable.height

        if (matchParentSize) {
            val visualWidth = width * cos + height * sin
            val visualHeight = width * sin + height * cos

            val containerWidth = constraints.maxWidth.toFloat()
            val containerHeight = constraints.maxHeight.toFloat()

            // 计算缩放：确保即使在动画中，内容也能刚好填满或不超出边界
            val scale = min(
                if (visualWidth > 0) containerWidth / visualWidth else 1.0,
                if (visualHeight > 0) containerHeight / visualHeight else 1.0
            ).toFloat().coerceAtMost(1.0f)

            layout(constraints.maxWidth, constraints.maxHeight) {
                placeable.placeRelativeWithLayer(
                    (constraints.maxWidth - width) / 2,
                    (constraints.maxHeight - height) / 2
                ) {
                    rotationZ = animatedDegrees
                    scaleX = scale
                    scaleY = scale
                }
            }
        } else {
            val newWidth = (placeable.width * cos + placeable.height * sin).toInt()
            val newHeight = (placeable.width * sin + placeable.height * cos).toInt()

            val nDx = dx.toPx() * sin
            val nDy = dy.toPx() * sin

            layout(newWidth, newHeight) {
                placeable.placeRelativeWithLayer(
                    x = (newWidth - placeable.width) / 2 + nDx.toInt(),
                    y = (newHeight - placeable.height) / 2 + nDy.toInt()
                ) {
                    rotationZ = animatedDegrees
                }
            }
        }
    }
}

@Composable
internal fun CornerOverlay(
    modifier: Modifier = Modifier,
    radius: Dp,
    color: Color = Color.Black
) {
    Canvas(modifier = modifier) {
        val frame = Path().apply {
            addRect(Rect(0f, 0f, size.width, size.height))
        }
        val roundedContent = Path().apply {
            addRoundRect(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = CornerRadius(radius.toPx(), radius.toPx())
                )
            )
        }
        frame.op(frame, roundedContent, PathOperation.Difference)
        drawPath(frame, color)
    }
}

internal fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
