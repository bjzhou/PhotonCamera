package com.hinnka.mycamera.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.ContentRepository
import com.hinnka.mycamera.data.RawTuningConfiguration
import com.hinnka.mycamera.data.UserPreferencesRepository
import com.hinnka.mycamera.ui.components.RawDcpLensOption
import com.hinnka.mycamera.ui.components.SliderSettingItem
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun RawTuningScopeSelector(
    lensOptions: List<RawDcpLensOption>,
    selectedLensId: String?,
    onSelectLens: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val common = stringResource(R.string.settings_raw_tuning_common)
    val selectedLabel = if (selectedLensId == null) common else {
        lensOptions.firstOrNull { it.id == selectedLensId }?.label
            ?: stringResource(R.string.settings_raw_tuning_camera_id, selectedLensId)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.settings_raw_tuning_scope), color = Color.White, fontSize = 16.sp)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            TextButton(onClick = { expanded = true }) {
                Text(selectedLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text(common) }, onClick = {
                    onSelectLens(null)
                    expanded = false
                })
                lensOptions.forEach { lens ->
                    DropdownMenuItem(text = { Text(lens.label) }, onClick = {
                        onSelectLens(lens.id)
                        expanded = false
                    })
                }
            }
        }
    }
}

@Composable
internal fun RawTuningSlider(
    lensId: String?,
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    resetValue: Float,
    onCommit: (Float?) -> Unit,
    description: String? = null,
    integerValue: Boolean = false,
) {
    val effectiveValue = value.coerceIn(valueRange)
    var draft by remember(lensId, effectiveValue) { mutableFloatStateOf(effectiveValue) }
    SliderSettingItem(
        title = title,
        description = description,
        value = draft.coerceIn(valueRange),
        valueRange = valueRange,
        resetValue = resetValue.coerceIn(valueRange),
        onResetValue = { inherited ->
            draft = inherited
            onCommit(null)
        },
        onValueChange = { draft = if (integerValue) it.roundToInt().toFloat() else it },
        onValueChangeFinished = {
            if (draft != effectiveValue) onCommit(draft.coerceIn(valueRange))
        },
        valueTextFormatter = { if (integerValue) it.roundToInt().toString() else String.format("%.2f", it) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawTuningFileActions(preferencesRepository: UserPreferencesRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val (configuration, hasMissingProfiles) = withContext(Dispatchers.IO) {
                        val configuration = checkNotNull(context.contentResolver.openInputStream(uri)).use {
                            RawTuningConfiguration.read(it)
                        }
                        val availableIds = ContentRepository.getInstance(context.applicationContext)
                            .rawNoiseProfileManager.getAvailableProfiles().mapTo(mutableSetOf()) { it.id }
                        val requestedIds = listOf(configuration.settingsForLens(null).rawNoiseProfileId) +
                            configuration.lenses.values.mapNotNull { it.rawNoiseProfileId }
                        configuration to requestedIds.any { it !in availableIds }
                    }
                    preferencesRepository.update { rawTuningConfiguration = configuration }
                    Toast.makeText(
                        context,
                        if (hasMissingProfiles) R.string.settings_raw_tuning_missing_profiles
                        else R.string.settings_raw_tuning_import_success,
                        if (hasMissingProfiles) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
                    ).show()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    PLog.w("RawTuningSettings", "RAW tuning import failed", error)
                    Toast.makeText(context, R.string.settings_raw_tuning_import_failed, Toast.LENGTH_LONG).show()
                } finally {
                    busy = false
                }
            }
        }
    }
    // A generic MIME type keeps the JSONC extension on providers that do not recognize it.
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val document = preferencesRepository.latest().rawTuningConfiguration.toExportJson()
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use {
                            it.write(document)
                        }
                    }
                    Toast.makeText(context, R.string.settings_raw_tuning_export_success, Toast.LENGTH_SHORT).show()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    PLog.w("RawTuningSettings", "RAW tuning export failed", error)
                    Toast.makeText(context, R.string.settings_raw_tuning_export_failed, Toast.LENGTH_LONG).show()
                } finally {
                    busy = false
                }
            }
        }
    }
    FlowRow {
        TextButton(
            enabled = !busy,
            onClick = { importLauncher.launch(arrayOf("*/*")) },
        ) {
            Text(stringResource(R.string.settings_raw_tuning_import))
        }
        TextButton(enabled = !busy, onClick = { exportLauncher.launch("photon-raw-tuning.jsonc") }) {
            Text(stringResource(R.string.settings_raw_tuning_export))
        }
    }
}
