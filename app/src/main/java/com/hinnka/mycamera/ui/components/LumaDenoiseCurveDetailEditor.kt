package com.hinnka.mycamera.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.LumaDenoiseStrengthCurve
import com.hinnka.mycamera.data.RawLumaDenoiseCurve
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import java.util.Locale

/**
 * Collapsible 5/20/40 SNR × 5-level luma denoise strength curve editor shared by Pro Mode settings
 * and the Gallery RAW Detail editor.
 */
@Composable
internal fun LumaDenoiseCurveDetailEditor(
    curve: LumaDenoiseStrengthCurve,
    defaultCurve: LumaDenoiseStrengthCurve,
    onCommitCurve: (LumaDenoiseStrengthCurve) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeSnr: Float? = null,
    stateKey: Any? = null,
) {
    var expanded by remember(stateKey) { mutableStateOf(false) }
    var selectedSnr by remember(stateKey) {
        mutableIntStateOf(RawLumaDenoiseCurve.nearestSnrNode(activeSnr))
    }
    var draftCurve by remember(stateKey, curve) { mutableStateOf(curve) }

    LaunchedEffect(activeSnr, stateKey) {
        if (activeSnr != null && activeSnr.isFinite() && activeSnr >= 0f && !expanded) {
            selectedSnr = RawLumaDenoiseCurve.nearestSnrNode(activeSnr)
        }
    }

    val isCustomized = !draftCurve.matches(defaultCurve)
    val levelLabels = listOf(
        stringResource(R.string.luma_denoise_curve_level_1),
        stringResource(R.string.luma_denoise_curve_level_2),
        stringResource(R.string.luma_denoise_curve_level_3),
        stringResource(R.string.luma_denoise_curve_level_4),
        stringResource(R.string.luma_denoise_curve_level_5),
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = enabled) { expanded = !expanded }
                .padding(vertical = 6.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.luma_denoise_curve_details),
                color = Color.White.copy(alpha = if (enabled) 0.78f else 0.35f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )

            if (activeSnr != null && activeSnr.isFinite() && activeSnr >= 0f) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.White.copy(alpha = 0.1f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.luma_denoise_curve_current_snr, activeSnr),
                        color = Color.White.copy(alpha = if (enabled) 0.75f else 0.35f),
                        fontSize = 11.sp,
                    )
                }
            }

            if (isCustomized) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(AccentColor.copy(alpha = if (enabled) 0.2f else 0.1f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.luma_denoise_curve_customized),
                        color = AccentColor.copy(alpha = if (enabled) 1f else 0.45f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Icon(
                imageVector = if (expanded) {
                    Icons.Default.KeyboardArrowUp
                } else {
                    Icons.Default.KeyboardArrowDown
                },
                contentDescription = null,
                tint = Color.White.copy(alpha = if (enabled) 0.65f else 0.3f),
                modifier = Modifier.size(18.dp),
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val activeNode = activeSnr?.let(RawLumaDenoiseCurve::nearestSnrNode)
                        RawLumaDenoiseCurve.SNR_NODES.forEach { snr ->
                            val selected = snr == selectedSnr
                            val snrModified = !draftCurve.matchesSnr(snr, defaultCurve)
                            val isPhotoActive = activeNode == snr
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when {
                                            selected -> AccentColor.copy(alpha = if (enabled) 1f else 0.35f)
                                            isPhotoActive -> Color.White.copy(alpha = 0.12f)
                                            else -> Color.White.copy(alpha = 0.06f)
                                        },
                                    )
                                    .clickable(enabled = enabled) { selectedSnr = snr }
                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = stringResource(R.string.luma_denoise_curve_snr_label, snr),
                                        color = if (selected) {
                                            OnAccentColor.copy(alpha = if (enabled) 1f else 0.5f)
                                        } else {
                                            Color.White.copy(alpha = if (enabled) 0.85f else 0.35f)
                                        },
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    if (snrModified) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (selected) OnAccentColor else AccentColor,
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.luma_denoise_curve_reset),
                        color = if (enabled && isCustomized) {
                            AccentColor
                        } else {
                            Color.White.copy(alpha = 0.3f)
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = enabled && isCustomized) {
                                draftCurve = defaultCurve
                                onCommitCurve(defaultCurve)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                val currentLevels = draftCurve.levelsFor(selectedSnr)
                val defaultLevels = defaultCurve.levelsFor(selectedSnr)
                levelLabels.forEachIndexed { index, label ->
                    val levelValue = currentLevels[index]
                    val defaultLevelValue = defaultLevels[index]
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = label,
                                color = Color.White.copy(alpha = if (enabled) 0.85f else 0.35f),
                                fontSize = 12.sp,
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = String.format(Locale.US, "%.2f", levelValue),
                                color = Color.White.copy(alpha = if (enabled) 0.8f else 0.35f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        CustomSlider(
                            value = levelValue.coerceIn(RawLumaDenoiseCurve.STRENGTH_RANGE),
                            onValueChange = { updated ->
                                draftCurve = draftCurve.withLevel(selectedSnr, index, updated)
                            },
                            onValueChangeFinished = {
                                if (!draftCurve.matches(curve, tolerance = 1e-4f)) {
                                    onCommitCurve(draftCurve)
                                }
                            },
                            enabled = enabled,
                            valueRange = RawLumaDenoiseCurve.STRENGTH_RANGE,
                            thumbColor = Color.White.copy(alpha = if (enabled) 1f else 0.35f),
                            activeTrackColor = AccentColor.copy(alpha = if (enabled) 1f else 0.35f),
                            inactiveTrackColor = Color.White.copy(alpha = if (enabled) 0.2f else 0.12f),
                            onDoubleTap = {
                                if (enabled) {
                                    val reset = draftCurve.withLevel(selectedSnr, index, defaultLevelValue)
                                    draftCurve = reset
                                    if (!reset.matches(curve, tolerance = 1e-4f)) {
                                        onCommitCurve(reset)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
