package com.hinnka.mycamera.ui.camera.m3

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraState
import com.hinnka.mycamera.camera.PhotoCaptureProgress
import com.hinnka.mycamera.data.CaptureButtonStyle
import com.hinnka.mycamera.gallery.MediaData
import com.hinnka.mycamera.ui.camera.CameraCaptureControlsLayout
import com.hinnka.mycamera.ui.camera.CameraCapturePlacement
import com.hinnka.mycamera.ui.camera.CameraShootingMode
import com.hinnka.mycamera.ui.camera.CaptureProgressRing
import com.hinnka.mycamera.ui.camera.CaptureProgressRingDefaults
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.camera.canChangeUltraHighResolutionMode
import com.hinnka.mycamera.ui.camera.labelRes
import com.hinnka.mycamera.ui.camera.rememberPhotoCaptureProgress
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.prefs.preferenceValue
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.expressiveVividAccent
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.viewmodel.CameraViewModel
import com.hinnka.mycamera.viewmodel.CapturedThumbnail
import com.hinnka.mycamera.viewmodel.GalleryViewModel
import com.hinnka.mycamera.viewmodel.MultipleExposureSessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val M3ShutterSize = 72.dp
private val M3SideActionSize = 52.dp
private val M3ModeSwitcherHeight = 36.dp
internal val M3ModeSwitcherTopSpacing = 20.dp
internal val M3ModeAreaHeight = M3ModeSwitcherHeight + 8.dp
internal val M3CaptureDockCollapsedHeight = M3ShutterSize + M3ModeSwitcherTopSpacing + M3ModeAreaHeight
private val M3VideoRecordRed = Color(0xFFEF5350)

/**
 * Material 3 Bottom Capture Dock:
 * Borderless squircle gallery button, clean concentric M3 camera shutter,
 * morphing look toggle button, and open scrollable M3 mode strip with centered active pill.
 */
@Composable
internal fun M3CaptureDock(
    state: CameraState,
    viewModel: CameraViewModel,
    galleryViewModel: GalleryViewModel?,
    latestPhoto: MediaData?,
    useMultipleExposure: Boolean,
    multipleExposureState: MultipleExposureSessionState,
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
    modifier: Modifier = Modifier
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

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        CameraCaptureControlsLayout(
            transition = filterPanelTransition,
            placement = capturePlacement,
            shutterLift = shutterLift,
            modifier = Modifier.fillMaxWidth()
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (sideControlInset == null) Modifier.widthIn(max = 460.dp) else Modifier),
                contentAlignment = Alignment.Center
            ) {
                val isRecording = state.videoRecordingState.isRecording
                val isProcessing = state.videoRecordingState.isProcessing
                val recordingActionSize = 40.dp
                val recordingActionSpacing = 10.dp
                val centerHalfWidth = M3ShutterSize / 2 +
                    if (isRecording) recordingActionSize + recordingActionSpacing else 0.dp
                val availableSideWidth = (maxWidth / 2 - centerHalfWidth - 16.dp).coerceAtLeast(0.dp)
                val sideWidth = minOf(M3SideActionSize, availableSideWidth)
                val sideInset = minOf(sideControlInset ?: 32.dp, (availableSideWidth - sideWidth).coerceAtLeast(0.dp))

                // Left: Borderless M3 Squircle Gallery Button
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = sideInset)
                        .onGloballyPositioned { coordinates ->
                            onGalleryThumbnailBoundsChanged(coordinates.boundsInRoot())
                        }
                        .autoRotate()
                ) {
                    M3GalleryButton(
                        latestPhoto = latestPhoto,
                        viewModel = galleryViewModel,
                        capturedThumbnail = capturedThumbnail,
                        pendingCount = if (capturedThumbnail == null || capturedThumbnail?.bitmap != null ||
                            capturedThumbnail?.finalThumbnailLoaded == true
                        ) {
                            captureProcessingState.pendingCount
                        } else {
                            0
                        },
                        onCapturedThumbnailLoaded = viewModel::acknowledgeCapturedThumbnail,
                        onClick = onGalleryClick,
                        size = sideWidth
                    )
                }

                // Center: Refined Concentric M3 Camera Shutter
                M3CaptureButton(
                    captureMode = state.captureMode,
                    isProfessionalMode = state.isRawCaptureEnabled,
                    isCapturing = state.isCapturing,
                    photoCaptureProgress = state.photoCaptureProgress,
                    isBurstCapturing = state.burstCapturing,
                    isVideoRecording = isRecording,
                    isVideoProcessing = isProcessing,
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
                    onLongPressEnd = { viewModel.stopContinuousCapture() }
                )

                // Recording Flanking Tonal Actions
                if (isRecording) {
                    val colorScheme = MaterialTheme.colorScheme
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(recordingActionSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalIconButton(
                            onClick = {
                                if (state.videoRecordingState.isPaused) {
                                    viewModel.resumeVideoRecording()
                                } else {
                                    viewModel.pauseVideoRecording()
                                }
                            },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = colorScheme.surfaceContainerHigh,
                                contentColor = colorScheme.onSurface
                            ),
                            modifier = Modifier
                                .size(recordingActionSize)
                                .autoRotate()
                        ) {
                            Icon(
                                imageVector = if (state.videoRecordingState.isPaused) Icons.Default.PlayArrow else AppIcons.Pause,
                                contentDescription = stringResource(
                                    if (state.videoRecordingState.isPaused) R.string.m3_camera_resume_recording
                                    else R.string.m3_camera_pause_recording
                                ),
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(M3ShutterSize))

                        FilledTonalIconButton(
                            onClick = { viewModel.captureVideoFrame() },
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = colorScheme.surfaceContainerHigh,
                                contentColor = colorScheme.onSurface
                            ),
                            modifier = Modifier
                                .size(recordingActionSize)
                                .autoRotate()
                        ) {
                            Icon(
                                imageVector = AppIcons.CameraAlt,
                                contentDescription = stringResource(R.string.take_photo),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Right: Borderless M3 Morphing Look Toggle
                M3LookToggleButton(
                    isOpen = isFilterPanelOpen,
                    enabled = !isProcessing,
                    onClick = onFilterClick,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = sideInset)
                        .size(width = sideWidth, height = M3SideActionSize)
                        .autoRotate()
                )
            }

            // Footer Slot 1: Open Scrollable M3 Mode Switcher (matches multi-mode scroll interaction)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { modeHasFocus = it.hasFocus }
                    .focusGroup(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(M3ModeSwitcherTopSpacing))
                val showUltraHighResolution = state.ultraHighResolutionSupported || state.ultraHighResolutionEnabled
                key(showUltraHighResolution) {
                    M3CaptureModeSwitcher(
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

            // Footer Slot 2: Expandable M3 Look Panel
            Box(
                Modifier
                    .fillMaxWidth()
                    .onFocusChanged { panelHasFocus = it.hasFocus }
                    .focusGroup()
            ) {
                if (panelMounted || mountPanel) {
                    Column(Modifier.fillMaxWidth()) {
                        Spacer(Modifier.height(8.dp))
                        filterSelector(optionsLoaded || showOptions)
                    }
                }
            }
        }
    }
}

@Composable
private fun M3GalleryButton(
    latestPhoto: MediaData?,
    viewModel: GalleryViewModel?,
    capturedThumbnail: CapturedThumbnail?,
    pendingCount: Int,
    onCapturedThumbnailLoaded: (Long) -> Unit,
    onClick: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val refreshKey = latestPhoto?.id?.let { viewModel?.getPreparedPhotoThumbnailRefreshKey(it) } ?: 0L
    var finalThumbnailLoaded by remember(capturedThumbnail?.captureId) { mutableStateOf(false) }
    val finalCaptureId = capturedThumbnail?.takeIf {
        it.processingFinished && it.savedPhotoId == latestPhoto?.id
    }?.captureId
    val capturePreview = capturedThumbnail?.bitmap?.takeUnless { finalThumbnailLoaded || it.isRecycled }
    val shape = M3CameraShapeTokens.GalleryThumbShape

    Surface(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = shape,
        color = colorScheme.surfaceContainerHigh
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (latestPhoto != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(latestPhoto.thumbnailUri)
                        .memoryCacheKey(
                            "gallery_thumbnail_${latestPhoto.id}_${latestPhoto.thumbnailUri}_${refreshKey}_${finalCaptureId}"
                        )
                        .crossfade(capturePreview == null)
                        .build(),
                    onSuccess = {
                        if (finalCaptureId != null) {
                            finalThumbnailLoaded = true
                            onCapturedThumbnailLoaded(finalCaptureId)
                        }
                    },
                    contentDescription = stringResource(R.string.gallery_photon),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (latestPhoto.isVideo) {
                    Surface(
                        shape = CircleShape,
                        color = colorScheme.scrim.copy(alpha = 0.55f),
                        modifier = Modifier.size(22.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            } else {
                Icon(
                    imageVector = AppIcons.PhotoLibrary,
                    contentDescription = stringResource(R.string.gallery_photon),
                    tint = colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }

            if (capturePreview != null) {
                Image(
                    bitmap = capturePreview.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            AnimatedVisibility(
                visible = pendingCount > 0,
                enter = fadeIn(M3Motion.fastEffects()),
                exit = fadeOut(M3Motion.fastEffects()),
                modifier = Modifier.matchParentSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colorScheme.scrim.copy(alpha = 0.42f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = colorScheme.primary,
                        trackColor = colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun M3LookToggleButton(
    isOpen: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val cornerRadius by animateDpAsState(
        targetValue = if (isOpen) 16.dp else 26.dp,
        animationSpec = M3Motion.dpFastSpatial(),
        label = "m3LookToggleCorner"
    )
    val containerColor by animateColorAsState(
        targetValue = if (isOpen) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh,
        animationSpec = M3Motion.fastEffects(),
        label = "m3LookToggleBg"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            !enabled -> colorScheme.onSurface.copy(alpha = 0.38f)
            isOpen -> colorScheme.onPrimaryContainer
            else -> colorScheme.onSurface
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3LookToggleContent"
    )

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { selected = isOpen },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.ColorFilters,
                contentDescription = stringResource(R.string.filters_panel),
                tint = contentColor,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

/**
 * Signature Material 3 Expressive "Photon" Orbital Shutter Button.
 *
 * Inspired by optical precision instruments and the Photon (光子) name without clichés:
 * - Outer track: two symmetric luminous optical arcs broken along the diagonal axis, with a pair
 *   of crisp Photon nodes suspended cleanly inside the open gaps—leaving a wide transparent
 *   breathing gap around the pure circular core.
 * - Kinetic capture feedback: pressing springs inward while the twin arcs & Photon nodes sweep
 *   +60° along the orbit; during video recording the orbit glides continuously while the core
 *   morphs into a rounded stop square.
 * - Progress morphing: when capture or multi-exposure progress rings appear, the gaps seamlessly
 *   close into a full 360° ring to frame the progress arc cleanly.
 */
@Composable
internal fun M3CaptureButton(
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
    val colorScheme = MaterialTheme.colorScheme
    val progressColor = colorScheme.primary
    val showMultipleExposureProgress = captureMode.isPhoto && multipleExposureEnabled
    val showCaptureProgress = captureMode.isPhoto && isCapturing
    val showVideoProcessingProgress = captureMode == CaptureMode.VIDEO && isVideoProcessing
    val showActivityProgress = showCaptureProgress || showVideoProcessingProgress
    val progressRingCount = (if (showMultipleExposureProgress) 1 else 0) +
        (if (showActivityProgress) 1 else 0)

    val infiniteTransition = rememberInfiniteTransition(label = "m3ShutterInfinite")
    var isPressed by remember { mutableStateOf(false) }
    val customImage = remember(customImagePath) {
        customImagePath?.let(::File)?.takeIf(File::isFile)
    }

    val scale by animateFloatAsState(
        targetValue = if (isPressed || isCapturing || isVideoProcessing) 0.92f else 1f,
        animationSpec = M3Motion.fastSpatial(),
        label = "m3ShutterScale"
    )
    // Orbital sweep on shutter press; seamless 180° loop while video recording
    val pressOrbitSweep by animateFloatAsState(
        targetValue = if (isPressed || isCapturing) 60f else 0f,
        animationSpec = M3Motion.fastSpatial(),
        label = "m3PhotonOrbitSweep"
    )
    val orbitGapDegrees by animateFloatAsState(
        targetValue = if (progressRingCount > 0) 0f else 26f,
        animationSpec = M3Motion.defaultSpatial(),
        label = "m3PhotonOrbitGap"
    )
    val photonNodeAlpha by animateFloatAsState(
        targetValue = if (progressRingCount > 0) 0f else 1f,
        animationSpec = M3Motion.fastEffects(),
        label = "m3PhotonNodeAlpha"
    )
    val recordingOrbitRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 180f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "m3VideoOrbitSpin"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000),
            repeatMode = RepeatMode.Reverse
        ),
        label = "m3VideoPulse"
    )
    val rotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
        label = "m3ProgressRotation"
    )
    val captureProgress = rememberPhotoCaptureProgress(
        photoCaptureProgress.takeIf { isCapturing && captureMode.isPhoto }
    )
    val currentDisabled by rememberUpdatedState(
        isCapturing || isVideoProcessing || (captureMode == CaptureMode.VIDEO && isVideoRecording)
    )

    // Balanced 3-tier M3 chroma hierarchy across both Photo and Video modes:
    // 1. Shutter core: high-chroma focal accent (`expressiveVividAccent` / `M3VideoRecordRed`)
    // 2. Shutter outer Photon orbit: medium-chroma Tone 80 luminous ring (`primary` / `error`)
    // 3. Bottom mode active pill: low-chroma grounded `secondaryContainer`
    val outerRingColor by animateColorAsState(
        targetValue = when {
            captureMode == CaptureMode.VIDEO && isVideoRecording -> {
                if (isPaused) colorScheme.onSurfaceVariant else colorScheme.error.copy(alpha = pulseAlpha)
            }
            captureMode == CaptureMode.VIDEO -> colorScheme.error
            else -> colorScheme.primary
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3OuterRingColor"
    )

    val centerPadding by animateDpAsState(
        targetValue = when {
            captureMode == CaptureMode.VIDEO && isVideoRecording -> 20.dp
            progressRingCount > 0 -> CaptureProgressRingDefaults.contentPadding(progressRingCount) + 2.dp
            else -> 5.5.dp
        },
        animationSpec = M3Motion.dpFastSpatial(),
        label = "m3CenterPadding"
    )
    val centerCorner by animateDpAsState(
        targetValue = if (captureMode == CaptureMode.VIDEO && isVideoRecording) 10.dp else 36.dp,
        animationSpec = M3Motion.dpFastSpatial(),
        label = "m3CenterCorner"
    )

    val useCustomAppearance = captureMode != CaptureMode.VIDEO
    val hasCustomImage = useCustomAppearance && customStyle == CaptureButtonStyle.IMAGE && customImage != null
    val innerColor by animateColorAsState(
        targetValue = when {
            captureMode == CaptureMode.VIDEO -> M3VideoRecordRed
            useCustomAppearance && customStyle == CaptureButtonStyle.COLOR -> Color(customColor)
            else -> colorScheme.expressiveVividAccent
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3InnerColor"
    )

    // Base -45° places the twin Photon nodes on the top-right / bottom-left optical diagonal
    val orbitAngleDegrees = -45f + pressOrbitSweep +
        if (captureMode == CaptureMode.VIDEO && isVideoRecording && !isPaused) recordingOrbitRotation else 0f

    // Clean transparent breathing gap between the orbital ring and the pure circular core
    Box(
        modifier = modifier
            .size(M3ShutterSize)
            .scale(scale)
            .pointerInput(allowLongPress) {
                var isLongPressStarted = false
                detectTapGestures(
                    onTap = {
                        if (!isCapturing && !isVideoProcessing) onTap()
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
                            if (isLongPressStarted) onLongPressEnd()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 2.dp.toPx()
            val orbitDiameter = size.minDimension - strokePx
            val orbitRadius = orbitDiameter / 2f
            val arcTopLeft = Offset(
                x = (size.width - orbitDiameter) / 2f,
                y = (size.height - orbitDiameter) / 2f
            )
            val arcSize = Size(orbitDiameter, orbitDiameter)
            val stroke = Stroke(width = strokePx, cap = StrokeCap.Round)

            if (orbitGapDegrees <= 0.5f) {
                drawArc(
                    color = outerRingColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = stroke
                )
            } else {
                val halfGap = orbitGapDegrees / 2f
                val arcSweep = 180f - orbitGapDegrees
                // Two symmetric optical orbit arcs
                drawArc(
                    color = outerRingColor,
                    startAngle = orbitAngleDegrees + halfGap,
                    sweepAngle = arcSweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = stroke
                )
                drawArc(
                    color = outerRingColor,
                    startAngle = orbitAngleDegrees + 180f + halfGap,
                    sweepAngle = arcSweep,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = stroke
                )

                // Twin Photon nodes suspended cleanly in the center of each gap
                if (photonNodeAlpha > 0.01f) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val nodeRadius = 1.8.dp.toPx()
                    val nodeColor = outerRingColor.copy(alpha = outerRingColor.alpha * photonNodeAlpha)
                    val angle1Rad = orbitAngleDegrees * (PI / 180.0)
                    val angle2Rad = (orbitAngleDegrees + 180f) * (PI / 180.0)

                    drawCircle(
                        color = nodeColor,
                        radius = nodeRadius,
                        center = Offset(
                            x = cx + (orbitRadius * cos(angle1Rad)).toFloat(),
                            y = cy + (orbitRadius * sin(angle1Rad)).toFloat()
                        )
                    )
                    drawCircle(
                        color = nodeColor,
                        radius = nodeRadius,
                        center = Offset(
                            x = cx + (orbitRadius * cos(angle2Rad)).toFloat(),
                            y = cy + (orbitRadius * sin(angle2Rad)).toFloat()
                        )
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .padding(centerPadding)
                .fillMaxSize()
                .clip(RoundedCornerShape(centerCorner))
                .background(innerColor),
            contentAlignment = Alignment.Center
        ) {
            if (hasCustomImage) {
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
                color = colorScheme.tertiary,
                startAngle = -90f,
                sweepAngle = 360f * multipleExposureProgress.coerceIn(0f, 1f)
            )
        }
        if (showActivityProgress) {
            val isWaitingForCapture = showCaptureProgress && !isBurstCapturing &&
                captureProgress.value >= 0.95f
            val isIndeterminate = isBurstCapturing || showVideoProcessingProgress || isWaitingForCapture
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

/**
 * Open Scrollable M3 Mode Switcher.
 * No enclosed outer pill frame—honestly communicates continuous horizontal scrolling across
 * 3–5 shooting modes while highlighting the centered active mode with a tonal M3 pill.
 */
@Composable
private fun M3CaptureModeSwitcher(
    shootingMode: CameraShootingMode,
    professionalModeEnabled: Boolean,
    showUltraHighResolution: Boolean,
    ultraHighResolutionModeEnabled: Boolean,
    enabled: Boolean,
    onModeSelected: (CameraShootingMode) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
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
    val itemCenters = remember { mutableStateListOf(*Array(modes.size) { Float.NaN }) }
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
            .height(M3ModeSwitcherHeight),
        contentAlignment = Alignment.CenterStart
    ) {
        val centerPx by rememberUpdatedState(constraints.maxWidth / 2f)
        fun offsetFor(index: Int): Float = centerPx - itemCenters[index]
        val measured = itemCenters.none { it.isNaN() }
        val selectedOffset = if (measured) offsetFor(selectedIndex) else null

        LaunchedEffect(selectedIndex, selectedOffset) {
            if (selectedOffset == null) return@LaunchedEffect
            if (positioned) {
                rowOffset.animateTo(selectedOffset, M3Motion.defaultSpatial())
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
                    rowOffset.animateTo(offsetFor(currentSelectedIndex), M3Motion.defaultSpatial())
                    return@launch
                }
                currentOnModeSelected(modes[targetIndex])
                rowOffset.animateTo(offsetFor(targetIndex), M3Motion.defaultSpatial())
                delay(1500L)
                if (currentSelectedIndex != targetIndex) {
                    rowOffset.animateTo(offsetFor(currentSelectedIndex), M3Motion.defaultSpatial())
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
                        onDragCancel = { settleDrag() }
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
                            0.14f to Color.Black,
                            0.86f to Color.Black,
                            1f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
                .wrapContentWidth(align = AbsoluteAlignment.Left, unbounded = true)
                .absoluteOffset { IntOffset(rowOffset.value.roundToInt(), 0) }
                .graphicsLayer { alpha = if (positioned) 1f else 0f },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            modes.forEachIndexed { index, mode ->
                val isSelected = mode == shootingMode
                val itemEnabled = isSelectable(mode)
                val pillBg by animateColorAsState(
                    targetValue = if (isSelected) colorScheme.secondaryContainer else Color.Transparent,
                    animationSpec = M3Motion.fastEffects(),
                    label = "m3ModePillBg"
                )
                val pillFg by animateColorAsState(
                    targetValue = when {
                        isSelected -> colorScheme.onSecondaryContainer
                        itemEnabled -> colorScheme.onSurfaceVariant
                        else -> colorScheme.onSurface.copy(alpha = 0.34f)
                    },
                    animationSpec = M3Motion.fastEffects(),
                    label = "m3ModePillFg"
                )

                Box(
                    modifier = Modifier
                        .onPlaced { coordinates ->
                            itemCenters[index] =
                                coordinates.positionInParent().x + coordinates.size.width / 2f
                        }
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(pillBg)
                        .semantics { this.selected = isSelected }
                        .clickable(enabled = itemEnabled, role = Role.Tab) {
                            currentOnModeSelected(mode)
                        }
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(mode.labelRes),
                        color = pillFg,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
