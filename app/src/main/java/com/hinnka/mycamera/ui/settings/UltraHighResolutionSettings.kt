package com.hinnka.mycamera.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.MultiFrameConfig
import com.hinnka.mycamera.data.RawTuningOverride
import com.hinnka.mycamera.data.RawTuningSettings
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.ui.components.RawDcpLensOption
import kotlin.math.roundToInt

@Composable
internal fun UltraHighResolutionSettings(
    lensOptions: List<RawDcpLensOption>,
    lensId: String?,
    onSelectLens: (String?) -> Unit,
    values: RawTuningSettings,
    resetValues: RawTuningSettings,
    currentOverride: RawTuningOverride?,
    onEdit: ((RawTuningOverride) -> RawTuningOverride) -> Unit,
    onResetCommon: () -> Unit,
) {
    val dividerColor = Color.White.copy(alpha = 0.1f)

    SettingsSection(
        title = stringResource(R.string.settings_section_ultra_high_resolution_mode),
        showTitle = false,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RawTuningScopeSelector(lensOptions, lensId, onSelectLens)
            TextButton(
                enabled = lensId == null || currentOverride?.let {
                    it.ultraHighResolutionFrameCount != null || it.ultraHighResolutionNoiseReduction != null ||
                        it.ultraHighResolutionChromaNoiseReduction != null || it.ultraHighResolutionSharpening != null
                } == true,
                onClick = {
                    if (lensId == null) {
                        onResetCommon()
                    } else {
                        onEdit {
                            it.copy(
                                ultraHighResolutionFrameCount = null,
                                ultraHighResolutionNoiseReduction = null,
                                ultraHighResolutionChromaNoiseReduction = null,
                                ultraHighResolutionSharpening = null,
                            )
                        }
                    }
                },
            ) {
                Text(stringResource(if (lensId == null) {
                    R.string.settings_raw_tuning_reset_common
                } else {
                    R.string.settings_raw_tuning_reset_camera
                }))
            }

            HorizontalDivider(color = dividerColor)

            RawTuningSlider(
                lensId = lensId,
                title = stringResource(R.string.settings_hdr_plus_frame_count),
                value = values.ultraHighResolutionFrameCount.toFloat(),
                valueRange = MultiFrameConfig.MIN_ULTRA_HIGH_RESOLUTION_FRAME_COUNT.toFloat()..
                    MultiFrameConfig.MAX_ULTRA_HIGH_RESOLUTION_FRAME_COUNT.toFloat(),
                resetValue = resetValues.ultraHighResolutionFrameCount.toFloat(),
                onCommit = { count -> onEdit { it.copy(ultraHighResolutionFrameCount = count?.roundToInt()) } },
                integerValue = true,
            )

            HorizontalDivider(color = dividerColor)

            RawTuningSlider(
                lensId = lensId,
                title = stringResource(R.string.settings_raw_max_default_luma_denoise),
                value = values.ultraHighResolutionNoiseReduction,
                valueRange = DenoiseStrength.valueRange,
                resetValue = resetValues.ultraHighResolutionNoiseReduction,
                onCommit = { strength -> onEdit { it.copy(ultraHighResolutionNoiseReduction = strength) } },
            )

            HorizontalDivider(color = dividerColor)

            RawTuningSlider(
                lensId = lensId,
                title = stringResource(R.string.settings_raw_max_default_chroma_denoise),
                value = values.ultraHighResolutionChromaNoiseReduction,
                valueRange = DenoiseStrength.valueRange,
                resetValue = resetValues.ultraHighResolutionChromaNoiseReduction,
                onCommit = { strength -> onEdit { it.copy(ultraHighResolutionChromaNoiseReduction = strength) } },
            )

            HorizontalDivider(color = dividerColor)

            RawTuningSlider(
                lensId = lensId,
                title = stringResource(R.string.settings_sharpening),
                value = values.ultraHighResolutionSharpening,
                valueRange = RawSharpeningDefaults.valueRange,
                resetValue = resetValues.ultraHighResolutionSharpening,
                onCommit = { strength -> onEdit { it.copy(ultraHighResolutionSharpening = strength) } },
            )
        }
    }
}
