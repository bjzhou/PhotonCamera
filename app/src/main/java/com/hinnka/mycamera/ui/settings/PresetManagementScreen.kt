package com.hinnka.mycamera.ui.settings

import com.hinnka.mycamera.ui.components.presetDisplayName
import com.hinnka.mycamera.ui.prefs.preferenceValue
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.R
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.hinnka.mycamera.ui.icons.AppIcons

private fun presetPackageFileName(displayName: String, presetId: String): String {
    val sanitized = displayName
        .trim()
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .trim('.', ' ')
        .take(80)
        .ifBlank { presetId }
    val baseName = if (sanitized.endsWith(".pp", ignoreCase = true)) {
        sanitized.dropLast(3)
    } else {
        sanitized
    }
    return "$baseName.pp"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetManagementScreen(
    viewModel: CameraViewModel,
    onBack: () -> Unit,
    onPresetEditClick: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val allPresets by viewModel.allPresets.collectAsState()
    val cameraState by viewModel.state.collectAsState()
    val isProfessionalMode by remember(viewModel) { derivedStateOf { cameraState.isProfessionalMode } }
    val activePresetId by preferenceValue { it.activePresetId }
    val activePresetModified by viewModel.isActivePresetModified.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var localPresets by remember { mutableStateOf(allPresets) }
    var presetOrderChanged by remember { mutableStateOf(false) }
    var deletingPreset by remember { mutableStateOf<CameraPreset?>(null) }
    var showRestoreDefaultsDialog by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var exportingPresetId by remember { mutableStateOf<String?>(null) }
    var pendingExportBytes by remember { mutableStateOf(ByteArray(0)) }
    val lazyListState = rememberLazyListState()

    val presetFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty() && !isImporting) {
            isImporting = true
            scope.launch {
                var successCount = 0
                uris.forEach { uri ->
                    if (viewModel.importPresetPackage(uri)) successCount++
                }
                val failedCount = uris.size - successCount
                isImporting = false
                val message = when {
                    failedCount == 0 -> context.getString(
                        R.string.preset_import_success,
                        successCount,
                    )
                    successCount == 0 -> context.getString(
                        R.string.preset_import_failed,
                        failedCount,
                    )
                    else -> context.getString(
                        R.string.preset_import_partial,
                        successCount,
                        failedCount,
                    )
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val success = withContext(Dispatchers.IO) {
                    try {
                        val output = context.contentResolver.openOutputStream(uri, "wt")
                            ?: error("Cannot open preset export destination")
                        output.use { it.write(pendingExportBytes) }
                        true
                    } catch (e: Exception) {
                        PLog.e("PresetManagementScreen", "Failed to write preset package", e)
                        false
                    }
                }
                Toast.makeText(
                    context,
                    context.getString(
                        if (success) R.string.preset_export_success else R.string.preset_export_failed
                    ),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    LaunchedEffect(allPresets, presetOrderChanged) {
        localPresets = if (presetOrderChanged) {
            val localIds = localPresets.map { it.id }.toSet()
            val byId = allPresets.associateBy { it.id }
            localPresets.mapNotNull { byId[it.id] } + allPresets.filter { it.id !in localIds }
        } else {
            allPresets
        }
    }

    fun saveOrderAndBack() {
        if (presetOrderChanged) viewModel.savePresetOrder(localPresets.map { it.id })
        onBack()
    }

    BackHandler {
        saveOrderAndBack()
    }

    val reorderableLazyListState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromId = from.key as? String ?: return@rememberReorderableLazyListState
        val toId = to.key as? String ?: return@rememberReorderableLazyListState
        val fromIndex = localPresets.indexOfFirst { it.id == fromId }
        val toIndex = localPresets.indexOfFirst { it.id == toId }
        if (fromIndex != -1 && toIndex != -1 && fromIndex != toIndex) {
            presetOrderChanged = true
            localPresets = localPresets.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
        }
    }

    val isM3Style = LocalCameraUiStyle.current == CameraUiStyle.MATERIAL3
    val backgroundColor = if (isM3Style) MaterialTheme.colorScheme.surface else Color(0xFF151515)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundColor)
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.settings_preset_management),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium
                )
            },
            navigationIcon = {
                IconButton(onClick = { saveOrderAndBack() }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = Color.White
                    )
                }
            },
            actions = {
                val defaultPresetName = stringResource(R.string.preset_new_preset_default)
                IconButton(
                    onClick = {
                        viewModel.prepareCurrentSettingsPresetDraft(defaultPresetName)
                        onPresetEditClick(null)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.preset_new),
                        tint = Color.White
                    )
                }
                IconButton(
                    onClick = { presetFilePicker.launch(arrayOf("*/*")) },
                    enabled = !isImporting,
                ) {
                    if (isImporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = AppIcons.Download,
                            contentDescription = stringResource(R.string.preset_import),
                            tint = Color.White,
                        )
                    }
                }
                IconButton(onClick = { showRestoreDefaultsDialog = true }) {
                    Icon(
                        imageVector = AppIcons.RestartAlt,
                        contentDescription = stringResource(R.string.preset_restore_defaults),
                        tint = Color.White.copy(alpha = 0.8f)
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = backgroundColor)
        )

        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(localPresets, key = { _, preset -> preset.id }) { _, preset ->
                val displayName = presetDisplayName(preset)
                val selectable = preset.isAvailableInMode(isProfessionalMode)
                val isActive = selectable && activePresetId == preset.id
                ReorderableItem(reorderableLazyListState, key = preset.id) { isDragging ->
                    PresetManagementItem(
                        preset = preset,
                        displayName = displayName,
                        selectable = selectable,
                        isActive = isActive,
                        isModified = isActive && activePresetModified,
                        isDragging = isDragging,
                        isExporting = exportingPresetId == preset.id,
                        dragModifier = Modifier.draggableHandle(),
                        onSelect = { viewModel.applyPreset(preset) },
                        onExport = {
                            if (exportingPresetId == null) {
                                exportingPresetId = preset.id
                                scope.launch {
                                    val bytes = viewModel.exportPresetPackage(preset, displayName)
                                    exportingPresetId = null
                                    if (bytes != null) {
                                        pendingExportBytes = bytes
                                        exportLauncher.launch(
                                            presetPackageFileName(displayName, preset.id)
                                        )
                                    } else {
                                        Toast.makeText(
                                            context,
                                            context.getString(R.string.preset_export_failed),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            }
                        },
                        onEdit = { onPresetEditClick(preset.id) },
                        onDelete = { deletingPreset = preset }
                    )
                }
            }
        }
    }

    deletingPreset?.let { preset ->
        AlertDialog(
            onDismissRequest = { deletingPreset = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.preset_delete_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        localPresets = localPresets.filterNot { it.id == preset.id }
                        viewModel.deletePreset(preset.id)
                        deletingPreset = null
                    }
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingPreset = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showRestoreDefaultsDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreDefaultsDialog = false },
            title = { Text(stringResource(R.string.preset_restore_defaults)) },
            text = { Text(stringResource(R.string.preset_restore_defaults_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        presetOrderChanged = false
                        viewModel.resetToDefaultPresets()
                        showRestoreDefaultsDialog = false
                    }
                ) {
                    Text(stringResource(R.string.preset_restore_defaults), color = AccentColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDefaultsDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun PresetManagementItem(
    preset: CameraPreset,
    displayName: String,
    selectable: Boolean,
    isActive: Boolean,
    isModified: Boolean,
    isDragging: Boolean,
    isExporting: Boolean,
    dragModifier: Modifier,
    onSelect: () -> Unit,
    onExport: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val cardColor = when {
        isDragging -> Color.White.copy(alpha = 0.14f)
        isActive -> AccentColor.copy(alpha = 0.10f)
        else -> Color.White.copy(alpha = 0.055f)
    }
    val borderColor = if (isActive) AccentColor.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.10f)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = selectable, onClick = onSelect)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp)),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = cardColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = AppIcons.DragHandle,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.45f),
                modifier = dragModifier.size(28.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (isModified) "$displayName*" else displayName,
                        color = if (isActive) AccentColor else Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    PresetBadge(
                        text = stringResource(if (preset.isBuiltIn) R.string.preset_builtin_badge else R.string.preset_custom_badge),
                        highlighted = preset.isBuiltIn
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val rawRenderingEngine = RawRenderingEngine.fromPersistedName(preset.rawRenderingEngine)
                    if (preset.professionalModeOnly) PresetFeatureText(stringResource(R.string.preset_professional_mode_only))
                    PresetFeatureText(preset.aspectRatio.removePrefix("RATIO_").replace("_", ":"))
                    if (rawRenderingEngine == RawRenderingEngine.Spektrafilm ||
                        rawRenderingEngine == RawRenderingEngine.Fotufilm
                    ) {
                        PresetFeatureText("FILM")
                    }
                    if (preset.lutId != null) PresetFeatureText("LUT")
                    if (rawRenderingEngine == RawRenderingEngine.Standard && preset.hasRawDcpSelection()) {
                        PresetFeatureText(stringResource(R.string.raw_dcp_title))
                    }
                }
            }

            IconButton(
                onClick = onExport,
                enabled = !isExporting,
                modifier = Modifier.size(38.dp),
            ) {
                if (isExporting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White.copy(alpha = 0.75f),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = AppIcons.Download,
                        contentDescription = stringResource(R.string.preset_export),
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = stringResource(R.string.edit),
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(38.dp)) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.delete),
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun PresetBadge(text: String, highlighted: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (highlighted) AccentColor.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.10f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = if (highlighted) AccentColor else Color.White.copy(alpha = 0.65f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun PresetFeatureText(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = Color.White.copy(alpha = 0.55f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
