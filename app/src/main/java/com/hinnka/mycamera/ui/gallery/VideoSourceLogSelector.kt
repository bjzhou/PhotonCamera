package com.hinnka.mycamera.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.video.VideoLogProfile

@Composable
internal fun VideoSourceLogSelector(
    profile: VideoLogProfile,
    detectedFromFile: Boolean,
    onProfileSelected: (VideoLogProfile) -> Unit,
) {
    val isM3 = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val offLabel = stringResource(R.string.video_log_off)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (isM3) 4.dp else 16.dp, vertical = if (isM3) 4.dp else 0.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.video_log_format),
            color = if (isM3) colorScheme.onSurfaceVariant else Color.White,
            style = if (isM3) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
        )
        Box {
            if (isM3) {
                FilledTonalButton(
                    onClick = { expanded = true },
                    enabled = !detectedFromFile,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colorScheme.surfaceContainerHigh,
                        contentColor = colorScheme.onSurface,
                        disabledContainerColor = colorScheme.surfaceContainerHigh.copy(alpha = 0.5f),
                        disabledContentColor = colorScheme.onSurface.copy(alpha = 0.38f)
                    ),
                    modifier = Modifier.heightIn(min = 36.dp)
                ) {
                    Text(
                        text = if (profile.isEnabled) profile.displayName else offLabel,
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (!detectedFromFile) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = AppIcons.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else {
                TextButton(onClick = { expanded = true }, enabled = !detectedFromFile) {
                    Text(if (profile.isEnabled) profile.displayName else offLabel, color = Color.White)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = if (isM3) colorScheme.surfaceContainerHigh else MenuDefaults.containerColor
            ) {
                VideoLogProfile.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(if (option.isEnabled) option.displayName else offLabel) },
                        onClick = {
                            expanded = false
                            onProfileSelected(option)
                        },
                    )
                }
            }
        }
    }
}
