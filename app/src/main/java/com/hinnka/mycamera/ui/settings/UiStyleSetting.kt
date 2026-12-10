package com.hinnka.mycamera.ui.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.components.SwitchSettingItem
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.buildM3DarkColorScheme
import com.hinnka.mycamera.ui.theme.expressiveVividAccent

/**
 * Interface Style selector allowing users to switch freely between the Classic camera UI
 * and the strict Material 3 UI framework, plus optional Material You Dynamic Color (Android 12+).
 */
@Composable
fun UiStyleSetting(
    currentStyle: CameraUiStyle,
    useDynamicColor: Boolean,
    onStyleSelected: (CameraUiStyle) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3Theme = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val titleColor = if (isM3Theme) colorScheme.onSurface else Color.White
    val descColor = if (isM3Theme) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.6f)

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.settings_ui_style),
            color = titleColor,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.settings_ui_style_description),
            color = descColor,
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            UiStyleOptionCard(
                style = CameraUiStyle.CLASSIC,
                title = stringResource(R.string.settings_ui_style_classic),
                description = stringResource(R.string.settings_ui_style_classic_desc),
                isSelected = currentStyle == CameraUiStyle.CLASSIC,
                previewUseDynamicColor = useDynamicColor,
                onClick = { onStyleSelected(CameraUiStyle.CLASSIC) },
                modifier = Modifier.weight(1f)
            )
            UiStyleOptionCard(
                style = CameraUiStyle.MATERIAL3,
                title = stringResource(R.string.settings_ui_style_material3),
                description = stringResource(R.string.settings_ui_style_material3_desc),
                isSelected = currentStyle == CameraUiStyle.MATERIAL3,
                previewUseDynamicColor = useDynamicColor,
                onClick = { onStyleSelected(CameraUiStyle.MATERIAL3) },
                modifier = Modifier.weight(1f)
            )
        }

        AnimatedVisibility(
            visible = currentStyle == CameraUiStyle.MATERIAL3 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    color = if (isM3Theme) colorScheme.outlineVariant.copy(alpha = 0.6f)
                    else Color.White.copy(alpha = 0.1f),
                    modifier = Modifier.padding(vertical = 12.dp)
                )
                SwitchSettingItem(
                    title = stringResource(R.string.settings_m3_dynamic_color),
                    description = stringResource(R.string.settings_m3_dynamic_color_description),
                    checked = useDynamicColor,
                    onCheckedChange = onDynamicColorChange
                )
            }
        }
    }
}

@Composable
internal fun UiStyleOptionCard(
    style: CameraUiStyle,
    title: String,
    description: String,
    isSelected: Boolean,
    previewUseDynamicColor: Boolean = true,
    previewAccentColor: Color = AccentColor,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3Theme = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)

    val containerColor by animateColorAsState(
        targetValue = when {
            isM3Theme && isSelected -> colorScheme.primaryContainer.copy(alpha = 0.55f)
            isM3Theme -> colorScheme.surfaceContainerHigh
            isSelected -> AccentColor.copy(alpha = 0.14f)
            else -> Color.White.copy(alpha = 0.06f)
        },
        animationSpec = M3Motion.fastEffects(),
        label = "uiStyleCardBg"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isM3Theme && isSelected -> colorScheme.primary
            isM3Theme -> colorScheme.outlineVariant
            isSelected -> AccentColor
            else -> Color.White.copy(alpha = 0.14f)
        },
        animationSpec = M3Motion.fastEffects(),
        label = "uiStyleCardBorder"
    )

    Surface(
        modifier = modifier
            .clip(shape)
            .semantics { selected = isSelected }
            .clickable(role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = containerColor,
        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Miniature visual preview illustrating the UI architecture
            UiStyleMiniPreview(
                style = style,
                previewUseDynamicColor = previewUseDynamicColor,
                previewAccentColor = previewAccentColor
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = if (isM3Theme) colorScheme.onSurface else Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = if (isM3Theme) colorScheme.primary else AccentColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Text(
                text = description,
                color = if (isM3Theme) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.62f),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun UiStyleMiniPreview(
    style: CameraUiStyle,
    previewUseDynamicColor: Boolean,
    previewAccentColor: Color
) {
    val context = LocalContext.current
    val isM3 = style == CameraUiStyle.MATERIAL3
    val m3Scheme = androidx.compose.runtime.remember(context, previewAccentColor, previewUseDynamicColor) {
        buildM3DarkColorScheme(
            context = context,
            seedColor = previewAccentColor,
            useDynamicColor = previewUseDynamicColor
        )
    }
    val canvasColor = if (isM3) m3Scheme.surface else Color(0xFF1B1917)
    val viewfinderColor = if (isM3) m3Scheme.surfaceContainerHigh else Color(0xFF2B2825)
    val accent = if (isM3) m3Scheme.primary else previewAccentColor

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(canvasColor)
            .padding(6.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (isM3) {
                // M3 Unified Left & Right Top Bar Pills
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(26.dp, 8.dp).clip(CircleShape).background(m3Scheme.surfaceContainerHigh))
                    Box(Modifier.size(18.dp, 8.dp).clip(CircleShape).background(m3Scheme.surfaceContainerHigh))
                }
            } else {
                // Classic Top Circular Physical Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    repeat(4) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.6f))
                                .border(0.5.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                        )
                    }
                }
            }

            // Viewfinder Frame
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(if (isM3) 10.dp else 2.dp))
                    .background(viewfinderColor),
                contentAlignment = Alignment.BottomCenter
            ) {
                Row(
                    modifier = Modifier
                        .padding(bottom = 3.dp)
                        .clip(CircleShape)
                        .background(canvasColor.copy(alpha = 0.8f))
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(Modifier.size(9.dp, 4.dp).clip(CircleShape).background(accent))
                    Box(Modifier.size(5.dp, 4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.4f)))
                    Box(Modifier.size(5.dp, 4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.4f)))
                }
            }

            // Bottom Shutter Row
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(11.dp)
                        .clip(RoundedCornerShape(if (isM3) 4.dp else 3.dp))
                        .background(if (isM3) m3Scheme.surfaceContainerHigh else Color.White.copy(alpha = 0.28f))
                )
                if (isM3) {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .border(1.3.dp, m3Scheme.primary, CircleShape)
                            .padding(2.5.dp)
                            .clip(CircleShape)
                            .background(m3Scheme.expressiveVividAccent)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .border(1.5.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                            .padding(3.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                    )
                }
                Box(
                    Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(if (isM3) m3Scheme.surfaceContainerHigh else Color.White.copy(alpha = 0.25f))
                )
            }
        }
    }
}
