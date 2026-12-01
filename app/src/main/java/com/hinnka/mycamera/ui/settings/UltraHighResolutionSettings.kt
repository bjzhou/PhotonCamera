package com.hinnka.mycamera.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.MultiFrameConfig
import com.hinnka.mycamera.data.UserPreferences
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.ui.components.SliderSettingItem
import com.hinnka.mycamera.ui.prefs.rememberPreference
import kotlin.math.roundToInt

@Composable
internal fun UltraHighResolutionSettings() {
    var frameCount by rememberPreference(UserPreferences::ultraHighResolutionFrameCount)
    var lumaDenoise by rememberPreference(UserPreferences::ultraHighResolutionNoiseReduction)
    var chromaDenoise by rememberPreference(UserPreferences::ultraHighResolutionChromaNoiseReduction)
    var sharpening by rememberPreference(UserPreferences::ultraHighResolutionSharpening)

    var frameCountUi by remember(frameCount) { mutableFloatStateOf(frameCount.toFloat()) }
    var lumaDenoiseUi by remember(lumaDenoise) { mutableFloatStateOf(lumaDenoise) }
    var chromaDenoiseUi by remember(chromaDenoise) { mutableFloatStateOf(chromaDenoise) }
    var sharpeningUi by remember(sharpening) { mutableFloatStateOf(sharpening) }
    val dividerColor = Color.White.copy(alpha = 0.1f)

    SettingsSection(
        title = stringResource(R.string.settings_section_ultra_high_resolution_mode),
        showTitle = false,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SliderSettingItem(
                title = stringResource(R.string.settings_hdr_plus_frame_count),
                value = frameCountUi,
                valueRange = MultiFrameConfig.MIN_ULTRA_HIGH_RESOLUTION_FRAME_COUNT.toFloat()..
                    MultiFrameConfig.MAX_ULTRA_HIGH_RESOLUTION_FRAME_COUNT.toFloat(),
                resetValue = MultiFrameConfig.DEFAULT_ULTRA_HIGH_RESOLUTION_FRAME_COUNT.toFloat(),
                onValueChange = { frameCountUi = it.roundToInt().toFloat() },
                onValueChangeFinished = { frameCount = frameCountUi.roundToInt() },
                valueTextFormatter = { it.roundToInt().toString() },
            )

            HorizontalDivider(color = dividerColor)

            SliderSettingItem(
                title = stringResource(R.string.settings_raw_max_default_luma_denoise),
                value = lumaDenoiseUi,
                valueRange = DenoiseStrength.valueRange,
                resetValue = RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
                onValueChange = { lumaDenoiseUi = it },
                onValueChangeFinished = { lumaDenoise = lumaDenoiseUi },
            )

            HorizontalDivider(color = dividerColor)

            SliderSettingItem(
                title = stringResource(R.string.settings_raw_max_default_chroma_denoise),
                value = chromaDenoiseUi,
                valueRange = DenoiseStrength.valueRange,
                resetValue = RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
                onValueChange = { chromaDenoiseUi = it },
                onValueChangeFinished = { chromaDenoise = chromaDenoiseUi },
            )

            HorizontalDivider(color = dividerColor)

            SliderSettingItem(
                title = stringResource(R.string.settings_sharpening),
                value = sharpeningUi,
                valueRange = RawSharpeningDefaults.valueRange,
                resetValue = RawSharpeningDefaults.DEFAULT_STRENGTH,
                onValueChange = { sharpeningUi = it },
                onValueChangeFinished = { sharpening = sharpeningUi },
            )
        }
    }
}
