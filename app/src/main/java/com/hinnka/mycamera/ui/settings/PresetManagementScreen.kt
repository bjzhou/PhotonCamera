package com.hinnka.mycamera.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.ui.components.presetDisplayName
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.prefs.preferenceValue
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.LocalCameraUiStyle
import com.hinnka.mycamera.utils.PLog
import com.hinnka.mycamera.viewmodel.CameraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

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
    val matchedPresetId by viewModel.matchedPresetId.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var localPresets by remember { mutableStateOf(allPresets) }
    var presetOrderChanged by remember { mutableStateOf(false) }
    var deletingPreset by remember { mutableStateOf<CameraPreset?>(null) }
    var showRestoreDefaultsDialog by remember { mutableStateOf(false) }
    var showPresetHelpSheet by remember { mutableStateOf(false) }
    var showTopMoreMenu by remember { mutableStateOf(false) }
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
    val colorScheme = MaterialTheme.colorScheme
    val backgroundColor = if (isM3Style) colorScheme.surface else Color(0xFF151515)
    val contentColor = if (isM3Style) colorScheme.onSurface else Color.White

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
                    color = contentColor,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            navigationIcon = {
                IconButton(onClick = { saveOrderAndBack() }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = contentColor
                    )
                }
            },
            actions = {
                IconButton(onClick = { showPresetHelpSheet = true }) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = stringResource(R.string.preset_help_sheet_title),
                        tint = contentColor
                    )
                }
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
                        tint = contentColor
                    )
                }
                Box {
                    IconButton(
                        onClick = { showTopMoreMenu = true },
                        enabled = !isImporting,
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = contentColor,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.more_options),
                                tint = contentColor,
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = showTopMoreMenu,
                        onDismissRequest = { showTopMoreMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.preset_import)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            onClick = {
                                showTopMoreMenu = false
                                presetFilePicker.launch(arrayOf("*/*"))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.preset_restore_defaults)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.RestartAlt,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            },
                            onClick = {
                                showTopMoreMenu = false
                                showRestoreDefaultsDialog = true
                            },
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = backgroundColor)
        )

        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(localPresets, key = { _, preset -> preset.id }) { _, preset ->
                val displayName = presetDisplayName(preset)
                val selectable = preset.isAvailableInMode(isProfessionalMode)
                val isActive = selectable && matchedPresetId == preset.id
                ReorderableItem(reorderableLazyListState, key = preset.id) { isDragging ->
                    PresetManagementItem(
                        preset = preset,
                        displayName = displayName,
                        selectable = selectable,
                        isActive = isActive,
                        isDragging = isDragging,
                        isExporting = exportingPresetId == preset.id,
                        isM3Style = isM3Style,
                        dragModifier = Modifier.draggableHandle(),
                        onSelect = { viewModel.applyPreset(preset) },
                        onUpdateWithCurrent = {
                            viewModel.updatePresetWithCurrentSettings(preset)
                            Toast.makeText(
                                context,
                                context.getString(R.string.preset_updated_toast, displayName),
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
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

    if (showPresetHelpSheet) {
        PresetPackageHelpSheet(
            onDismiss = { showPresetHelpSheet = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetManagementItem(
    preset: CameraPreset,
    displayName: String,
    selectable: Boolean,
    isActive: Boolean,
    isDragging: Boolean,
    isExporting: Boolean,
    isM3Style: Boolean,
    dragModifier: Modifier,
    onSelect: () -> Unit,
    onUpdateWithCurrent: () -> Unit,
    onExport: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (isM3Style) colorScheme.primary else AccentColor
    val shape = RoundedCornerShape(if (isM3Style) 16.dp else 12.dp)
    val cardColor = when {
        isDragging -> if (isM3Style) colorScheme.surfaceContainerHighest else Color.White.copy(alpha = 0.14f)
        isActive -> if (isM3Style) colorScheme.secondaryContainer.copy(alpha = 0.55f) else accent.copy(alpha = 0.12f)
        else -> if (isM3Style) colorScheme.surfaceContainerLow else Color.White.copy(alpha = 0.055f)
    }
    val borderColor = when {
        isDragging -> accent.copy(alpha = 0.6f)
        isActive -> accent.copy(alpha = 0.7f)
        else -> if (isM3Style) colorScheme.outlineVariant.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.10f)
    }
    val primaryTextColor = when {
        isActive -> accent
        selectable -> if (isM3Style) colorScheme.onSurface else Color.White
        else -> if (isM3Style) colorScheme.onSurface.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.72f)
    }
    val secondaryIconTint = if (isM3Style) {
        colorScheme.onSurfaceVariant
    } else {
        Color.White.copy(alpha = 0.72f)
    }
    val dragTint = if (isM3Style) {
        colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    } else {
        Color.White.copy(alpha = 0.40f)
    }

    var showItemMenu by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(enabled = selectable, onClick = onSelect),
        shape = shape,
        color = cardColor,
        border = BorderStroke(if (isActive) 1.5.dp else 1.dp, borderColor),
        tonalElevation = if (isM3Style && isDragging) 4.dp else 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = dragModifier
                    .size(36.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.DragHandle,
                    contentDescription = null,
                    tint = dragTint,
                    modifier = Modifier.size(20.dp),
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = displayName,
                        color = primaryTextColor,
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isActive) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(accent.copy(alpha = 0.18f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(11.dp),
                            )
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PresetTagChip(
                        text = stringResource(
                            if (preset.isBuiltIn) R.string.preset_builtin_badge else R.string.preset_custom_badge
                        ),
                        tone = if (preset.isBuiltIn) PresetTagTone.Accent else PresetTagTone.Neutral,
                        isM3Style = isM3Style,
                    )
                    if (preset.professionalModeOnly) {
                        PresetTagChip(
                            text = stringResource(R.string.capture_mode_professional),
                            tone = PresetTagTone.Pro,
                            isM3Style = isM3Style,
                        )
                    }
                    val rawRenderingEngine = RawRenderingEngine.fromPersistedName(preset.rawRenderingEngine)
                    val engineTag = when (rawRenderingEngine) {
                        RawRenderingEngine.Spektrafilm,
                        RawRenderingEngine.Fotufilm -> "FILM"
                        RawRenderingEngine.Hncs -> "HNCS"
                        RawRenderingEngine.Leica -> "LEICA"
                        RawRenderingEngine.Lumix -> "LUMIX"
                        RawRenderingEngine.Canon -> "CANON"
                        RawRenderingEngine.OppoMaster -> "MASTER"
                        RawRenderingEngine.AgX -> "AgX"
                        RawRenderingEngine.DarktableSigmoid -> "SIGMOID"
                        RawRenderingEngine.DarktableFilmic -> "FILMIC"
                        RawRenderingEngine.Standard -> null
                    }
                    if (engineTag != null) {
                        PresetTagChip(text = engineTag, tone = PresetTagTone.Neutral, isM3Style = isM3Style)
                    }
                    if (preset.lutId != null) {
                        PresetTagChip(text = "LUT", tone = PresetTagTone.Neutral, isM3Style = isM3Style)
                    }
                    if (preset.frameId != null) {
                        PresetTagChip(
                            text = stringResource(R.string.frame),
                            tone = PresetTagTone.Neutral,
                            isM3Style = isM3Style,
                        )
                    }
                    if (preset.ultraHdrGainMapEnabled) {
                        PresetTagChip(
                            text = stringResource(R.string.settings_ultra_hdr_gain_map),
                            tone = PresetTagTone.Neutral,
                            isM3Style = isM3Style,
                        )
                    }
                    if (rawRenderingEngine == RawRenderingEngine.Standard && preset.hasRawDcpSelection()) {
                        PresetTagChip(
                            text = stringResource(R.string.raw_dcp_title),
                            tone = PresetTagTone.Neutral,
                            isM3Style = isM3Style,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(R.string.edit),
                        tint = secondaryIconTint,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Box {
                    IconButton(
                        onClick = { showItemMenu = true },
                        enabled = !isExporting,
                        modifier = Modifier.size(36.dp),
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = secondaryIconTint,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.more_options),
                                tint = secondaryIconTint,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showItemMenu,
                        onDismissRequest = { showItemMenu = false },
                    ) {
                        if (selectable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.preset_update_with_current)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    showItemMenu = false
                                    onUpdateWithCurrent()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.preset_export)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Output,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                showItemMenu = false
                                onExport()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.delete),
                                    color = colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                showItemMenu = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}

private enum class PresetTagTone {
    Accent,
    Pro,
    Neutral,
}

@Composable
private fun PresetTagChip(
    text: String,
    tone: PresetTagTone,
    isM3Style: Boolean,
) {
    val colorScheme = MaterialTheme.colorScheme
    val accent = if (isM3Style) colorScheme.primary else AccentColor
    val (bgColor, textColor) = when (tone) {
        PresetTagTone.Accent -> accent.copy(alpha = 0.14f) to accent
        PresetTagTone.Pro -> if (isM3Style) {
            colorScheme.tertiaryContainer.copy(alpha = 0.7f) to colorScheme.onTertiaryContainer
        } else {
            Color(0xFFFFB74D).copy(alpha = 0.16f) to Color(0xFFFFCC80)
        }
        PresetTagTone.Neutral -> if (isM3Style) {
            colorScheme.surfaceContainerHighest.copy(alpha = 0.75f) to colorScheme.onSurfaceVariant
        } else {
            Color.White.copy(alpha = 0.08f) to Color.White.copy(alpha = 0.62f)
        }
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
