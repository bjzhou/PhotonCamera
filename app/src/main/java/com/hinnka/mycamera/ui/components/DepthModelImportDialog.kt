package com.hinnka.mycamera.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.hinnka.mycamera.R
import com.hinnka.mycamera.ml.DepthModel
import com.hinnka.mycamera.ml.DepthModelManager
import com.hinnka.mycamera.ml.DepthOutputType
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val DepthOutputType.labelResId: Int
    get() = when (this) {
        DepthOutputType.DEPTH -> R.string.depth_model_output_depth
        DepthOutputType.INVERSE_DEPTH -> R.string.depth_model_output_inverse_depth
    }

@Composable
internal fun DepthModelImportDialog(
    uri: Uri,
    onImported: (DepthModel.Imported) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var outputType by rememberSaveable(uri) { mutableStateOf<DepthOutputType?>(null) }
    var importing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!importing) onDismiss() },
        title = { Text(stringResource(R.string.depth_model_import_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.depth_model_import_requirements))
                Column(Modifier.selectableGroup()) {
                    DepthOutputType.entries.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = option == outputType,
                                    enabled = !importing,
                                    role = Role.RadioButton,
                                    onClick = {
                                        outputType = option
                                        failed = false
                                    },
                                ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == outputType, onClick = null, enabled = !importing)
                            Text(stringResource(option.labelResId))
                        }
                    }
                }
                if (importing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.depth_model_importing))
                } else if (failed) {
                    Text(
                        text = stringResource(R.string.depth_model_import_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = outputType != null && !importing,
                onClick = {
                    val selectedType = outputType ?: return@TextButton
                    importing = true
                    failed = false
                    scope.launch {
                        val importedModel = try {
                            DepthModelManager.importModel(context, uri, selectedType)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            PLog.w("DepthModelImportDialog", "Unable to import depth model", e)
                            failed = true
                            null
                        } finally {
                            importing = false
                        }
                        if (importedModel != null) onImported(importedModel)
                    }
                },
            ) {
                Text(stringResource(R.string.import_photo))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !importing) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
