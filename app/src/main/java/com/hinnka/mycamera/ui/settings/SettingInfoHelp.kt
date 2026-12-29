package com.hinnka.mycamera.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.components.AppModalBottomSheet
import com.hinnka.mycamera.ui.components.rememberAppModalBottomSheetState
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.OnAccentColor

/**
 * Low-emphasis info icon button placed next to technical settings and section headers.
 * Tapping opens a frosted modal bottom sheet matching the active Classic or Material 3 theme.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingInfoButton(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var showSheet by remember { mutableStateOf(false) }
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val iconTint = if (isM3Style) {
        colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 0.78f else 0.35f)
    } else {
        Color.White.copy(alpha = if (enabled) 0.52f else 0.25f)
    }

    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = stringResource(R.string.settings_info_button_cd, title),
                onClick = { showSheet = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = stringResource(R.string.settings_info_button_cd, title),
            tint = iconTint,
            modifier = Modifier.size(17.dp),
        )
    }

    if (showSheet) {
        SettingInfoSheet(
            title = title,
            body = body,
            onDismiss = { showSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingInfoSheet(
    title: String,
    body: String,
    onDismiss: () -> Unit,
) {
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val titleColor = if (isM3Style) colorScheme.onSurface else Color.White
    val bodyColor = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.78f)
    val badgeBg = if (isM3Style) colorScheme.secondaryContainer else AccentColor.copy(alpha = 0.16f)
    val badgeTint = if (isM3Style) colorScheme.onSecondaryContainer else AccentColor

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberAppModalBottomSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(badgeBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = badgeTint,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = title,
                    color = titleColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = body,
                color = bodyColor,
                fontSize = 14.sp,
                lineHeight = 22.sp,
            )

            Spacer(modifier = Modifier.height(22.dp))

            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(if (isM3Style) 20.dp else 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isM3Style) colorScheme.secondaryContainer else Color.White.copy(alpha = 0.12f),
                    contentColor = if (isM3Style) colorScheme.onSecondaryContainer else Color.White,
                ),
            ) {
                Text(
                    text = stringResource(R.string.settings_info_got_it),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetPackageHelpSheet(
    onDismiss: () -> Unit,
) {
    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val titleColor = if (isM3Style) colorScheme.onSurface else Color.White
    val subtitleColor = if (isM3Style) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.72f)
    val cardColor = if (isM3Style) colorScheme.surfaceContainerHigh else Color.White.copy(alpha = 0.06f)
    val accentTint = if (isM3Style) colorScheme.primary else AccentColor

    val items = listOf(
        R.string.preset_help_what_title to R.string.preset_help_what_body,
        R.string.preset_help_import_title to R.string.preset_help_import_body,
        R.string.preset_help_export_title to R.string.preset_help_export_body,
        R.string.preset_help_modes_title to R.string.preset_help_modes_body,
    )

    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberAppModalBottomSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (isM3Style) colorScheme.secondaryContainer else AccentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = if (isM3Style) colorScheme.onSecondaryContainer else AccentColor,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.preset_help_sheet_title),
                        color = titleColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.preset_help_sheet_subtitle),
                        color = subtitleColor,
                        fontSize = 12.sp,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items.forEach { (headingRes, bodyRes) ->
                    Surface(
                        color = cardColor,
                        shape = RoundedCornerShape(if (isM3Style) 18.dp else 12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(
                                text = stringResource(headingRes),
                                color = accentTint,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(bodyRes),
                                color = subtitleColor,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(if (isM3Style) 20.dp else 12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isM3Style) colorScheme.primary else AccentColor,
                    contentColor = if (isM3Style) colorScheme.onPrimary else OnAccentColor,
                ),
            ) {
                Text(
                    text = stringResource(R.string.settings_info_got_it),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
