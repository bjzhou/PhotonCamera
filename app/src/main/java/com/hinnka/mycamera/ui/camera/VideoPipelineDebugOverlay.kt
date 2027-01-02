package com.hinnka.mycamera.ui.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.video.VideoPipelineDebugStats
import java.util.Locale

/**
 * Live video pipeline readout for the debug overlay; shown while recording when the
 * video pipeline debug setting is enabled. Values come from [VideoPipelineDebugStats],
 * refreshed about once per second from the recorder's sliding stats window.
 */
@Composable
internal fun VideoPipelineDebugOverlay(
    stats: VideoPipelineDebugStats,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(
            text = stringResource(R.string.video_pipeline_debug_title),
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = stringResource(
                R.string.video_pipeline_debug_rates,
                formatDebugValue(stats.incomingFps),
                formatDebugValue(stats.acceptedFps),
                formatDebugValue(stats.renderedFps),
                stats.requestedFps,
            ),
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = stringResource(
                R.string.video_pipeline_debug_timing,
                stats.pendingFrames,
                formatDebugValue(stats.avgRenderMs),
                formatDebugValue(stats.maxRenderMs),
            ),
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = stringResource(
                R.string.video_pipeline_debug_chain,
                stats.inputTransfer,
                stats.encoderSurface,
                stats.encoderProfile,
            ),
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private fun formatDebugValue(value: Float): String = String.format(Locale.US, "%.1f", value)