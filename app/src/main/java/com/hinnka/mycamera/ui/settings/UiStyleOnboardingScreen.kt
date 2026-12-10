package com.hinnka.mycamera.ui.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.model.AppAppearance
import com.hinnka.mycamera.ui.components.SwitchSettingItem
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.ui.theme.M3Motion
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.ui.theme.accentContentColor
import com.hinnka.mycamera.ui.theme.tabularNumerals
import java.util.Locale

private val OnboardingAccentPresets = listOf(
    AppAppearance.DEFAULT_ACCENT_COLOR,
    0xFFEAB308.toInt(), // Amber Gold
    0xFF34D399.toInt(), // Emerald
    0xFF14B8A6.toInt(), // Teal
    0xFF38BDF8.toInt(), // Glacier Blue
    0xFF6366F1.toInt(), // Indigo
    0xFFA855F7.toInt(), // Violet
    0xFFF43F5E.toInt(), // Rose
    0xFFD4D4D8.toInt(), // Titanium Silver
)

/**
 * First-launch interface style onboarding screen.
 * Lets the user choose between Classic UI and Material 3 UI, toggle Android 12+ Dynamic Color,
 * and pick an Accent / Seed Color with live theme preview before entering the camera.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UiStyleOnboardingScreen(
    currentStyle: CameraUiStyle,
    useDynamicColor: Boolean,
    accentColor: Int,
    onStyleSelected: (CameraUiStyle) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onAccentColorSelected: (Int) -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isM3Theme = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val topSafeInset = with(density) {
        maxOf(
            WindowInsets.statusBarsIgnoringVisibility.getTop(this).toDp(),
            WindowInsets.displayCutout.getTop(this).toDp(),
            20.dp
        )
    }

    val canvasColor = if (isM3Theme) colorScheme.surface else Color(0xFF0E0E0E)
    val cardColor = if (isM3Theme) colorScheme.surfaceContainerLow else Color(0xFF1A1A1A)
    val titleColor = if (isM3Theme) colorScheme.onSurface else Color.White
    val subtitleColor = if (isM3Theme) colorScheme.onSurfaceVariant else Color.White.copy(alpha = 0.65f)
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamicColorActive = currentStyle == CameraUiStyle.MATERIAL3 && supportsDynamicColor && useDynamicColor

    var showColorPicker by rememberSaveable { mutableStateOf(false) }

    fun selectAccentColor(color: Int) {
        // If user picks a specific accent color while M3 Dynamic Color is active,
        // automatically switch off Dynamic Color so the chosen color takes effect immediately.
        if (dynamicColorActive) {
            onDynamicColorChange(false)
        }
        onAccentColorSelected(color)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(canvasColor)
            .navigationBarsPadding()
            .padding(top = topSafeInset + 16.dp, start = 20.dp, end = 20.dp, bottom = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header
            Column(
                modifier = Modifier.padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.onboarding_ui_style_title),
                    color = titleColor,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.onboarding_ui_style_subtitle),
                    color = subtitleColor,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            // 1. Classic vs Material 3 UI Style cards
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                UiStyleOptionCard(
                    style = CameraUiStyle.CLASSIC,
                    title = stringResource(R.string.settings_ui_style_classic),
                    description = stringResource(R.string.settings_ui_style_classic_desc),
                    isSelected = currentStyle == CameraUiStyle.CLASSIC,
                    previewUseDynamicColor = useDynamicColor,
                    previewAccentColor = Color(accentColor),
                    onClick = { onStyleSelected(CameraUiStyle.CLASSIC) },
                    modifier = Modifier.weight(1f)
                )
                UiStyleOptionCard(
                    style = CameraUiStyle.MATERIAL3,
                    title = stringResource(R.string.settings_ui_style_material3),
                    description = stringResource(R.string.settings_ui_style_material3_desc),
                    isSelected = currentStyle == CameraUiStyle.MATERIAL3,
                    previewUseDynamicColor = useDynamicColor,
                    previewAccentColor = Color(accentColor),
                    onClick = { onStyleSelected(CameraUiStyle.MATERIAL3) },
                    modifier = Modifier.weight(1f)
                )
            }

            // 2. Material You Dynamic Color toggle (Android 12+ when Material 3 is selected)
            AnimatedVisibility(
                visible = currentStyle == CameraUiStyle.MATERIAL3 && supportsDynamicColor,
                enter = expandVertically(M3Motion.defaultSpatial()) + fadeIn(M3Motion.fastEffects()),
                exit = shrinkVertically(M3Motion.fastSpatial()) + fadeOut(M3Motion.fastEffects())
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = cardColor,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        SwitchSettingItem(
                            title = stringResource(R.string.settings_m3_dynamic_color),
                            description = stringResource(R.string.settings_m3_dynamic_color_description),
                            checked = useDynamicColor,
                            onCheckedChange = onDynamicColorChange
                        )
                    }
                }
            }

            // 3. Accent Color selection (preset swatches + custom color picker)
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cardColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_accent_color),
                                color = titleColor,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.settings_accent_color_description),
                                color = subtitleColor,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (!dynamicColorActive && accentColor != AppAppearance.DEFAULT_ACCENT_COLOR) {
                            TextButton(
                                onClick = { selectAccentColor(AppAppearance.DEFAULT_ACCENT_COLOR) }
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_accent_color_reset),
                                    color = if (isM3Theme) colorScheme.primary else AccentColor
                                )
                            }
                        }
                    }

                    // Swatch rows (4 presets per row + custom picker button at the end of row 2)
                    val swatchAlpha = if (dynamicColorActive) 0.58f else 1f
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(swatchAlpha),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val firstRow = OnboardingAccentPresets.take(5)
                        val secondRow = OnboardingAccentPresets.drop(5)
                        val isCustomColorSelected = !dynamicColorActive &&
                            OnboardingAccentPresets.none { (it and 0xFFFFFF) == (accentColor and 0xFFFFFF) }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            firstRow.forEach { preset ->
                                val isSelected = !dynamicColorActive &&
                                    (preset and 0xFFFFFF) == (accentColor and 0xFFFFFF)
                                OnboardingColorSwatch(
                                    color = Color(preset),
                                    isSelected = isSelected,
                                    onClick = { selectAccentColor(preset) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            secondRow.forEach { preset ->
                                val isSelected = !dynamicColorActive &&
                                    (preset and 0xFFFFFF) == (accentColor and 0xFFFFFF)
                                OnboardingColorSwatch(
                                    color = Color(preset),
                                    isSelected = isSelected,
                                    onClick = { selectAccentColor(preset) }
                                )
                            }

                            // Custom Color Picker Swatch
                            val customBg = if (isCustomColorSelected) {
                                Color(accentColor)
                            } else if (isM3Theme) {
                                colorScheme.surfaceContainerHighest
                            } else {
                                Color.White.copy(alpha = 0.12f)
                            }
                            val customTint = if (isCustomColorSelected) {
                                accentContentColor(Color(accentColor))
                            } else if (isM3Theme) {
                                colorScheme.onSurfaceVariant
                            } else {
                                Color.White.copy(alpha = 0.85f)
                            }
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(customBg)
                                    .border(
                                        width = if (isCustomColorSelected) 2.5.dp else 1.dp,
                                        color = if (isCustomColorSelected) {
                                            if (isM3Theme) colorScheme.onSurface else Color.White
                                        } else {
                                            if (isM3Theme) colorScheme.outlineVariant else Color.White.copy(alpha = 0.24f)
                                        },
                                        shape = CircleShape
                                    )
                                    .clickable(role = Role.Button) { showColorPicker = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.Palette,
                                    contentDescription = stringResource(R.string.settings_accent_color),
                                    tint = customTint,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = String.format(Locale.ROOT, "#%06X", accentColor and 0xFFFFFF),
                            color = subtitleColor,
                            style = MaterialTheme.typography.labelMedium.tabularNumerals()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }

        // Bottom primary CTA
        Button(
            onClick = onContinue,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isM3Theme) colorScheme.primary else AccentColor,
                contentColor = if (isM3Theme) colorScheme.onPrimary else OnAccentColor
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text(
                text = stringResource(R.string.onboarding_ui_style_continue),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }

    if (showColorPicker) {
        ColorPickerDialog(
            title = stringResource(R.string.settings_accent_color),
            initialColor = accentColor,
            onDismiss = { showColorPicker = false },
            onConfirm = { picked ->
                selectAccentColor(picked)
                showColorPicker = false
            },
            allowAlpha = false
        )
    }
}

@Composable
private fun OnboardingColorSwatch(
    color: Color,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val isM3Theme = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val ringColor = if (isM3Theme) MaterialTheme.colorScheme.onSurface else Color.White
    val checkColor = accentContentColor(color)

    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(color)
            .border(
                width = if (isSelected) 2.5.dp else 1.dp,
                color = if (isSelected) ringColor else Color.White.copy(alpha = 0.22f),
                shape = CircleShape
            )
            .semantics { selected = isSelected }
            .clickable(role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (isSelected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = checkColor,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
