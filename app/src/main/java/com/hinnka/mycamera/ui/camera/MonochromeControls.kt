package com.hinnka.mycamera.ui.camera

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.raw.MonochromeConfig
import com.hinnka.mycamera.raw.MonochromeOpticalFilter
import com.hinnka.mycamera.ui.theme.AccentColor
import kotlin.math.roundToInt

internal fun MonochromeOpticalFilter.labelRes(): Int = when (this) {
    MonochromeOpticalFilter.STANDARD -> R.string.monochrome_filter_standard
    MonochromeOpticalFilter.YELLOW -> R.string.monochrome_filter_yellow
    MonochromeOpticalFilter.ORANGE -> R.string.monochrome_filter_orange
    MonochromeOpticalFilter.RED -> R.string.monochrome_filter_red
    MonochromeOpticalFilter.GREEN -> R.string.monochrome_filter_green
}

internal fun MonochromeOpticalFilter.swatchColor(): Color = when (this) {
    MonochromeOpticalFilter.STANDARD -> Color(0xFFD8D8D8)
    MonochromeOpticalFilter.YELLOW -> Color(0xFFF3D24F)
    MonochromeOpticalFilter.ORANGE -> Color(0xFFF08A24)
    MonochromeOpticalFilter.RED -> Color(0xFFE0483E)
    MonochromeOpticalFilter.GREEN -> Color(0xFF4CAF6A)
}

@Composable
internal fun MonochromeOpticalFilterSelector(
    selectedFilter: MonochromeOpticalFilter,
    onFilterSelected: (MonochromeOpticalFilter) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showHeader: Boolean = true,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showHeader) {
            Text(
                text = stringResource(R.string.monochrome_optical_filter),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonochromeOpticalFilter.entries.forEach { filter ->
                val selected = filter == selectedFilter
                val borderColor = if (selected) AccentColor else Color.White.copy(alpha = 0.16f)
                val bgColor = if (selected) {
                    AccentColor.copy(alpha = 0.2f)
                } else {
                    Color.White.copy(alpha = 0.08f)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bgColor)
                        .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                        .clickable(enabled = enabled) { onFilterSelected(filter) }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(filter.swatchColor())
                            .border(
                                width = if (selected) 1.5.dp else 0.75.dp,
                                color = if (selected) Color.White else Color.Black.copy(alpha = 0.35f),
                                shape = CircleShape,
                            ),
                    )
                    Text(
                        text = stringResource(filter.labelRes()),
                        color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun MonochromeFrameCountControl(
    frameCount: Int,
    onFrameCountChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val normalized = MonochromeConfig.normalizeFrameCount(frameCount)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_monochrome_frame_count),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.settings_frame_count_value, normalized),
                color = AccentColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = normalized.toFloat(),
            onValueChange = { value ->
                val snapped = MonochromeConfig.normalizeFrameCount(value.roundToInt())
                if (snapped != normalized) {
                    onFrameCountChange(snapped)
                }
            },
            valueRange = MonochromeConfig.MIN_FRAME_COUNT.toFloat()..MonochromeConfig.MAX_FRAME_COUNT.toFloat(),
            steps = MonochromeConfig.MAX_FRAME_COUNT - MonochromeConfig.MIN_FRAME_COUNT - 1,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = AccentColor,
                activeTrackColor = AccentColor,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
            ),
        )
        Text(
            text = stringResource(R.string.monochrome_dedicated_curve_summary),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.55f),
        )
    }
}

@Composable
internal fun MonochromeLookPanel(
    selectedFilter: MonochromeOpticalFilter,
    frameCount: Int,
    onFilterSelected: (MonochromeOpticalFilter) -> Unit,
    onFrameCountChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        MonochromeOpticalFilterSelector(
            selectedFilter = selectedFilter,
            onFilterSelected = onFilterSelected,
            enabled = enabled,
            showHeader = true,
        )
        Spacer(modifier = Modifier.height(12.dp))
        MonochromeFrameCountControl(
            frameCount = frameCount,
            onFrameCountChange = onFrameCountChange,
            enabled = enabled,
        )
    }
}
