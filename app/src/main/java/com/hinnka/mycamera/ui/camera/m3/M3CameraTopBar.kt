package com.hinnka.mycamera.ui.camera.m3

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ui.camera.autoRotate
import com.hinnka.mycamera.ui.camera.formatRecordingDuration
import com.hinnka.mycamera.ui.camera.videoStabilizationModeLabel
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.M3CameraShapeTokens
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.tabularNumerals
import com.hinnka.mycamera.video.CaptureMode
import com.hinnka.mycamera.video.VideoCapabilities
import com.hinnka.mycamera.video.VideoConfig
import com.hinnka.mycamera.video.VideoLogProfile
import com.hinnka.mycamera.video.VideoResolutionPreset
import com.hinnka.mycamera.video.VideoStabilizationMode

/**
 * Material 3 Expressive Camera Top Bar.
 * Uses individual borderless tonal circles and active pills (`surfaceContainerHigh` /
 * `primaryContainer`) with generous breathing room and zero outer wireframe chrome.
 */
@Composable
internal fun M3CameraTopBar(
    captureMode: CaptureMode,
    isRecording: Boolean,
    recordingElapsedMs: Long,
    flashMode: Int,
    onFlashToggle: () -> Unit,
    timerSeconds: Int,
    onTimerToggle: () -> Unit,
    cameraSwitchEnabled: Boolean,
    onSwitchCameraClick: () -> Unit,
    useLivePhoto: Boolean,
    livePhotoToggleEnabled: Boolean,
    onLivePhotoToggle: () -> Unit,
    isSettingsOpen: Boolean,
    videoConfig: VideoConfig,
    videoCapabilities: VideoCapabilities,
    onVideoTorchToggle: () -> Unit,
    onVideoStabilizationModeChange: (VideoStabilizationMode) -> Unit,
    onVideoResolutionClick: () -> Unit,
    onVideoFpsClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (captureMode == CaptureMode.VIDEO) {
        M3VideoTopBar(
            isRecording = isRecording,
            recordingElapsedMs = recordingElapsedMs,
            videoConfig = videoConfig,
            videoCapabilities = videoCapabilities,
            cameraSwitchEnabled = cameraSwitchEnabled,
            isSettingsOpen = isSettingsOpen,
            onSwitchCameraClick = onSwitchCameraClick,
            onVideoTorchToggle = onVideoTorchToggle,
            onVideoStabilizationModeChange = onVideoStabilizationModeChange,
            onVideoResolutionClick = onVideoResolutionClick,
            onVideoFpsClick = onVideoFpsClick,
            onSettingsClick = onSettingsClick,
            modifier = modifier
        )
        return
    }

    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: Unified Tonal Pill for capture toggles (Flash, Timer, Live Photo) — matches Video top bar
        Surface(
            color = colorScheme.surfaceContainerHigh,
            shape = CircleShape,
            modifier = Modifier.height(38.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                M3TopBarIconButton(
                    selected = flashMode != 0,
                    onClick = onFlashToggle,
                    contentDescription = stringResource(R.string.flash)
                ) { tint ->
                    Icon(
                        imageVector = when (flashMode) {
                            0 -> AppIcons.FlashOff
                            1 -> AppIcons.FlashOn
                            2 -> AppIcons.FlashlightOn
                            else -> AppIcons.FlashOff
                        },
                        contentDescription = stringResource(R.string.flash),
                        tint = tint,
                        modifier = Modifier.size(18.dp).autoRotate()
                    )
                }

                if (timerSeconds > 0) {
                    Surface(
                        onClick = onTimerToggle,
                        shape = CircleShape,
                        color = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .height(32.dp)
                            .semantics { selected = true }
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${timerSeconds}s",
                                color = colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.labelMedium.tabularNumerals(),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.autoRotate()
                            )
                        }
                    }
                } else {
                    M3TopBarIconButton(
                        selected = false,
                        onClick = onTimerToggle,
                        contentDescription = stringResource(R.string.timer)
                    ) { tint ->
                        Icon(
                            imageVector = AppIcons.Timer,
                            contentDescription = stringResource(R.string.timer),
                            tint = tint,
                            modifier = Modifier.size(18.dp).autoRotate()
                        )
                    }
                }

                M3TopBarIconButton(
                    selected = useLivePhoto && livePhotoToggleEnabled,
                    enabled = livePhotoToggleEnabled,
                    onClick = onLivePhotoToggle,
                    contentDescription = stringResource(R.string.settings_use_live_photo)
                ) { tint ->
                    Icon(
                        painter = painterResource(R.drawable.ic_live_photo),
                        contentDescription = stringResource(R.string.settings_use_live_photo),
                        tint = tint,
                        modifier = Modifier.size(18.dp).autoRotate()
                    )
                }
            }
        }

        // Right: Unified Tonal Action Pill (Switch Camera, Quick Settings) — aligns with Video top bar
        Surface(
            color = colorScheme.surfaceContainerHigh,
            shape = CircleShape,
            modifier = Modifier.height(38.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                M3TopBarIconButton(
                    selected = false,
                    enabled = cameraSwitchEnabled,
                    onClick = onSwitchCameraClick,
                    contentDescription = stringResource(R.string.switch_camera)
                ) { tint ->
                    Icon(
                        imageVector = AppIcons.Cameraswitch,
                        contentDescription = stringResource(R.string.switch_camera),
                        tint = tint,
                        modifier = Modifier.size(18.dp).autoRotate()
                    )
                }

                M3TopBarIconButton(
                    selected = isSettingsOpen,
                    onClick = onSettingsClick,
                    contentDescription = stringResource(R.string.settings)
                ) { tint ->
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = stringResource(R.string.settings),
                        tint = tint,
                        modifier = Modifier.size(18.dp).autoRotate()
                    )
                }
            }
        }
    }
}

@Composable
private fun M3VideoTopBar(
    isRecording: Boolean,
    recordingElapsedMs: Long,
    videoConfig: VideoConfig,
    videoCapabilities: VideoCapabilities,
    cameraSwitchEnabled: Boolean,
    isSettingsOpen: Boolean,
    onSwitchCameraClick: () -> Unit,
    onVideoTorchToggle: () -> Unit,
    onVideoStabilizationModeChange: (VideoStabilizationMode) -> Unit,
    onVideoResolutionClick: () -> Unit,
    onVideoFpsClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    var stabilizationMenuExpanded by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        if (isRecording) {
            M3RecordingStatusPill(
                elapsedMs = recordingElapsedMs,
                videoConfig = videoConfig,
                modifier = Modifier.align(Alignment.Center)
            )
            M3ExpressiveToolbarToggle(
                selected = videoConfig.torchEnabled,
                enabled = videoCapabilities.supportsTorch,
                onClick = onVideoTorchToggle,
                contentDescription = stringResource(R.string.video_torch_chip),
                selectedContainerColor = colorScheme.primaryContainer,
                selectedContentColor = colorScheme.onPrimaryContainer,
                unselectedContainerColor = colorScheme.surfaceContainerHigh,
                unselectedContentColor = colorScheme.onSurface,
                size = 38.dp,
                modifier = Modifier.align(Alignment.CenterEnd)
            ) { tint ->
                Icon(
                    imageVector = if (videoConfig.torchEnabled) AppIcons.FlashlightOn else AppIcons.FlashlightOff,
                    contentDescription = stringResource(R.string.video_torch_chip),
                    tint = tint,
                    modifier = Modifier.size(18.dp).autoRotate()
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left: Compact Resolution & FPS Tonal Pill (exact 38.dp height)
                Surface(
                    color = colorScheme.surfaceContainerHigh,
                    shape = CircleShape,
                    modifier = Modifier.height(38.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val resLabel = when (videoConfig.resolution) {
                            VideoResolutionPreset.MAX -> stringResource(R.string.video_resolution_max)
                            VideoResolutionPreset.UHD_2160P -> "4K"
                            VideoResolutionPreset.FHD_1080P -> "1080p"
                            VideoResolutionPreset.HD_720P -> "720p"
                        }
                        M3VideoChipSegment(
                            text = resLabel,
                            onClick = onVideoResolutionClick
                        )
                        VerticalDivider(
                            modifier = Modifier.height(14.dp),
                            color = colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                        )
                        M3VideoChipSegment(
                            text = "${videoConfig.fps.fps}fps",
                            onClick = onVideoFpsClick
                        )
                    }
                }

                // Right: Unified Tonal Action Pill (exact 38.dp height, clean spacing, zero crowding)
                Surface(
                    color = colorScheme.surfaceContainerHigh,
                    shape = CircleShape,
                    modifier = Modifier.height(38.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        M3TopBarIconButton(
                            selected = videoConfig.torchEnabled,
                            enabled = videoCapabilities.supportsTorch,
                            onClick = onVideoTorchToggle,
                            contentDescription = stringResource(R.string.video_torch_chip)
                        ) { tint ->
                            Icon(
                                imageVector = if (videoConfig.torchEnabled) AppIcons.FlashlightOn else AppIcons.FlashlightOff,
                                contentDescription = stringResource(R.string.video_torch_chip),
                                tint = tint,
                                modifier = Modifier.size(18.dp).autoRotate()
                            )
                        }

                        if (videoCapabilities.availableStabilizationModes.size > 1) {
                            Box {
                                M3TopBarIconButton(
                                    selected = videoConfig.stabilizationMode != VideoStabilizationMode.OFF,
                                    onClick = { stabilizationMenuExpanded = true },
                                    contentDescription = stringResource(R.string.settings_video_stabilization_default)
                                ) { tint ->
                                    Icon(
                                        imageVector = AppIcons.Stabilization,
                                        contentDescription = stringResource(R.string.settings_video_stabilization_default),
                                        tint = tint,
                                        modifier = Modifier.size(18.dp).autoRotate()
                                    )
                                }
                                DropdownMenu(
                                    expanded = stabilizationMenuExpanded,
                                    onDismissRequest = { stabilizationMenuExpanded = false },
                                    containerColor = colorScheme.surfaceContainerHigh,
                                    shape = MaterialTheme.shapes.large
                                ) {
                                    videoCapabilities.availableStabilizationModes.forEach { mode ->
                                        val isSelected = mode == videoConfig.stabilizationMode
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = videoStabilizationModeLabel(mode),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (isSelected) colorScheme.primary else colorScheme.onSurface
                                                )
                                            },
                                            onClick = {
                                                stabilizationMenuExpanded = false
                                                onVideoStabilizationModeChange(mode)
                                            },
                                            trailingIcon = if (isSelected) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = colorScheme.primary
                                                    )
                                                }
                                            } else null
                                        )
                                    }
                                }
                            }
                        }

                        M3TopBarIconButton(
                            selected = false,
                            enabled = cameraSwitchEnabled,
                            onClick = onSwitchCameraClick,
                            contentDescription = stringResource(R.string.switch_camera)
                        ) { tint ->
                            Icon(
                                imageVector = AppIcons.Cameraswitch,
                                contentDescription = stringResource(R.string.switch_camera),
                                tint = tint,
                                modifier = Modifier.size(18.dp).autoRotate()
                            )
                        }

                        M3TopBarIconButton(
                            selected = isSettingsOpen,
                            onClick = onSettingsClick,
                            contentDescription = stringResource(R.string.settings)
                        ) { tint ->
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.settings),
                                tint = tint,
                                modifier = Modifier.size(18.dp).autoRotate()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun M3TopBarIconButton(
    selected: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    enabled: Boolean = true,
    content: @Composable (Color) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val bgColor by animateColorAsState(
        targetValue = if (selected && enabled) colorScheme.primaryContainer else Color.Transparent,
        animationSpec = M3Motion.fastEffects(),
        label = "m3TopBarIconBg"
    )
    val tint by animateColorAsState(
        targetValue = when {
            !enabled -> colorScheme.onSurface.copy(alpha = 0.36f)
            selected -> colorScheme.onPrimaryContainer
            else -> colorScheme.onSurface
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3TopBarIconTint"
    )
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(bgColor)
            .semantics { this.selected = selected }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content(tint)
    }
}

@Composable
private fun M3VideoChipSegment(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.labelMedium.tabularNumerals(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun M3RecordingStatusPill(
    elapsedMs: Long,
    videoConfig: VideoConfig,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val infiniteTransition = rememberInfiniteTransition(label = "m3RecBlink")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "m3RecDotAlpha"
    )
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Surface(
            color = colorScheme.errorContainer,
            contentColor = colorScheme.onErrorContainer,
            shape = CircleShape
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colorScheme.error.copy(alpha = dotAlpha))
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatRecordingDuration(elapsedMs),
                    style = MaterialTheme.typography.titleSmall.tabularNumerals(),
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onErrorContainer
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val resText = if (videoConfig.resolution == VideoResolutionPreset.MAX) {
                stringResource(R.string.video_resolution_max)
            } else {
                videoConfig.resolution.displayName
            }
            Text(
                text = "$resText · ${videoConfig.fps.fps} FPS",
                style = MaterialTheme.typography.labelSmall.tabularNumerals(),
                color = colorScheme.onSurfaceVariant
            )
            if (videoConfig.logProfile != VideoLogProfile.OFF) {
                Text(
                    text = "LOG",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.primary
                )
            }
        }
    }
}

/**
 * Borderless M3 Expressive Icon Toggle Button: smoothly morphs corner radius from circular
 * (unselected) to soft squircle (selected) using M3 spatial spring physics.
 */
@Composable
internal fun M3ExpressiveToolbarToggle(
    selected: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 40.dp,
    selectedContainerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    selectedContentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    unselectedContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    unselectedContentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable (Color) -> Unit
) {
    val cornerRadius by animateDpAsState(
        targetValue = if (selected) M3CameraShapeTokens.SelectedIconToggleRadius
        else M3CameraShapeTokens.UnselectedIconToggleRadius,
        animationSpec = M3Motion.dpFastSpatial(),
        label = "m3ToolbarCorner"
    )
    val containerColor by animateColorAsState(
        targetValue = when {
            !enabled -> unselectedContainerColor.copy(alpha = 0.55f)
            selected -> selectedContainerColor
            else -> unselectedContainerColor
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ToolbarContainer"
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            selected -> selectedContentColor
            else -> unselectedContentColor
        },
        animationSpec = M3Motion.fastEffects(),
        label = "m3ToolbarContent"
    )
    Surface(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(size)
            .semantics { this.selected = selected },
        shape = RoundedCornerShape(cornerRadius),
        color = containerColor,
        contentColor = contentColor,
        enabled = enabled,
        onClick = onClick
    ) {
        Box(contentAlignment = Alignment.Center) {
            content(contentColor)
        }
    }
}
