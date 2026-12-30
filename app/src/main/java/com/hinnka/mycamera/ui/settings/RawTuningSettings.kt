package com.hinnka.mycamera.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.hinnka.mycamera.data.RawTuningProfileInfo
import com.hinnka.mycamera.data.RawTuningProfileManager
import com.hinnka.mycamera.ui.components.AppModalBottomSheet
import com.hinnka.mycamera.ui.components.RawDcpLensOption
import com.hinnka.mycamera.ui.components.SliderSettingItem
import com.hinnka.mycamera.ui.icons.AppIcons
import com.hinnka.mycamera.ui.theme.AccentColor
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RawTuningProfileSelector(
    selectedProfileId: String,
    selectedProfileModified: Boolean,
    availableProfiles: List<RawTuningProfileInfo>,
    onSelectProfile: (profileId: String, onComplete: (Boolean) -> Unit) -> Unit,
    onImportProfiles: (
        uris: List<Uri>,
        onComplete: (importedProfiles: List<RawTuningProfileInfo>, failedCount: Int, hasMissingNoiseProfiles: Boolean) -> Unit,
    ) -> Unit,
    onRenameProfile: (profileId: String, newName: String, onComplete: (Boolean) -> Unit) -> Unit,
    onDeleteProfile: (profileId: String, onComplete: (Boolean) -> Unit) -> Unit,
    onExportProfile: (profileId: String, outputUri: Uri, onComplete: (Boolean) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val profiles = availableProfiles.ifEmpty { RawTuningProfileManager.BUILT_IN_PROFILES }
    val effectiveSelectedId = selectedProfileId
        .takeIf { id -> profiles.any { it.id == id } }
        ?: RawTuningProfileManager.DEFAULT_PROFILE_ID
    val selectedProfile = profiles.firstOrNull { it.id == effectiveSelectedId }
        ?: RawTuningProfileManager.BUILT_IN_DEFAULT_PROFILE
    val selectedName = rawTuningProfileDisplayName(selectedProfile)

    var showSheet by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pendingRenameProfile by remember { mutableStateOf<RawTuningProfileInfo?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<RawTuningProfileInfo?>(null) }
    var pendingExportProfile by remember { mutableStateOf<RawTuningProfileInfo?>(null) }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            busy = true
            onImportProfiles(uris) { importedProfiles, failedCount, hasMissingNoiseProfiles ->
                busy = false
                when {
                    importedProfiles.isEmpty() -> Toast.makeText(
                        context,
                        R.string.settings_raw_tuning_import_failed,
                        Toast.LENGTH_LONG,
                    ).show()
                    failedCount > 0 -> Toast.makeText(
                        context,
                        context.getString(
                            R.string.settings_raw_tuning_import_partial,
                            importedProfiles.size,
                            failedCount,
                        ),
                        Toast.LENGTH_LONG,
                    ).show()
                    hasMissingNoiseProfiles -> Toast.makeText(
                        context,
                        R.string.settings_raw_tuning_missing_profiles,
                        Toast.LENGTH_LONG,
                    ).show()
                    importedProfiles.size == 1 -> Toast.makeText(
                        context,
                        R.string.settings_raw_tuning_import_success,
                        Toast.LENGTH_SHORT,
                    ).show()
                    else -> Toast.makeText(
                        context,
                        context.getString(
                            R.string.settings_raw_tuning_import_success_count,
                            importedProfiles.size,
                        ),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    // A generic MIME type keeps the JSONC extension on providers that do not recognize it.
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val target = pendingExportProfile
        pendingExportProfile = null
        if (uri != null && target != null) {
            busy = true
            onExportProfile(target.id, uri) { success ->
                busy = false
                Toast.makeText(
                    context,
                    if (success) R.string.settings_raw_tuning_export_success
                    else R.string.settings_raw_tuning_export_failed,
                    if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    fun launchExport(profile: RawTuningProfileInfo) {
        if (busy) return
        pendingExportProfile = profile
        exportLauncher.launch(RawTuningProfileManager.suggestedExportFileName(profile))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_raw_tuning_title),
                color = Color.White,
                fontSize = 16.sp,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selectedName,
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (selectedProfileModified) {
                    Text(
                        text = stringResource(R.string.settings_raw_tuning_modified),
                        color = AccentColor,
                        fontSize = 13.sp,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f),
        )
    }

    if (showSheet) {
        AppModalBottomSheet(
            onDismissRequest = { if (!busy) showSheet = false },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.settings_raw_tuning_title),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                    ) {
                        Text(
                            text = stringResource(R.string.settings_raw_tuning_import),
                            color = if (busy) AccentColor.copy(alpha = 0.4f) else AccentColor,
                            fontSize = 14.sp,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(profiles, key = { it.id }) { profile ->
                        val isSelected = profile.id == effectiveSelectedId
                        val isModified = isSelected && selectedProfileModified
                        RawTuningProfileRow(
                            profile = profile,
                            displayName = rawTuningProfileDisplayName(profile),
                            isSelected = isSelected,
                            isModified = isModified,
                            enabled = !busy,
                            onSelect = {
                                if (busy) return@RawTuningProfileRow
                                if (isSelected && !isModified) {
                                    showSheet = false
                                    return@RawTuningProfileRow
                                }
                                busy = true
                                onSelectProfile(profile.id) { success ->
                                    busy = false
                                    if (success) {
                                        showSheet = false
                                    } else {
                                        Toast.makeText(
                                            context,
                                            R.string.settings_raw_tuning_select_failed,
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                            onExport = { launchExport(profile) },
                            onRename = if (!profile.isBuiltIn) {
                                { pendingRenameProfile = profile }
                            } else {
                                null
                            },
                            onDelete = if (!profile.isBuiltIn) {
                                { pendingDeleteProfile = profile }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
    }

    pendingRenameProfile?.let { profile ->
        var draftName by remember(profile.id) { mutableStateOf(profile.name) }
        val trimmed = draftName.trim()
        val canSave = trimmed.isNotEmpty() && trimmed != profile.name && !busy
        AlertDialog(
            onDismissRequest = { if (!busy) pendingRenameProfile = null },
            title = { Text(stringResource(R.string.settings_raw_tuning_rename_title)) },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_raw_tuning_name_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        busy = true
                        onRenameProfile(profile.id, trimmed) { success ->
                            busy = false
                            pendingRenameProfile = null
                            if (!success) {
                                Toast.makeText(
                                    context,
                                    R.string.settings_raw_tuning_rename_failed,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { pendingRenameProfile = null },
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    pendingDeleteProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { if (!busy) pendingDeleteProfile = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.settings_raw_tuning_delete_confirm_message,
                        profile.name,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        onDeleteProfile(profile.id) { success ->
                            busy = false
                            pendingDeleteProfile = null
                            Toast.makeText(
                                context,
                                if (success) R.string.settings_raw_tuning_delete_success
                                else R.string.settings_raw_tuning_delete_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { pendingDeleteProfile = null },
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun RawTuningProfileRow(
    profile: RawTuningProfileInfo,
    displayName: String,
    isSelected: Boolean,
    isModified: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onExport: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) AccentColor.copy(alpha = 0.15f)
                else Color.White.copy(alpha = 0.04f),
            )
            .then(if (isModified) Modifier else Modifier.clickable(enabled = enabled, onClick = onSelect))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayName,
                color = if (isSelected) AccentColor else Color.White,
                fontSize = 15.sp,
                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (profile.isBuiltIn) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.built_in),
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isModified) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.settings_raw_tuning_modified),
                    color = AccentColor,
                    fontSize = 12.sp,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isModified) {
                TextButton(
                    enabled = enabled,
                    onClick = onSelect,
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_raw_tuning_reapply),
                        color = AccentColor.copy(alpha = if (enabled) 1f else 0.4f),
                        fontSize = 13.sp,
                    )
                }
            } else if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = AccentColor,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            if (profile.isBuiltIn) {
                IconButton(
                    enabled = enabled,
                    onClick = onExport,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = AppIcons.Download,
                        contentDescription = stringResource(R.string.settings_raw_tuning_export),
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                Box {
                    IconButton(
                        enabled = enabled,
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = AppIcons.MoreHoriz,
                            contentDescription = stringResource(R.string.more_options),
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (onRename != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rename)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onRename()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.settings_raw_tuning_export)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onExport()
                            },
                        )
                        if (onDelete != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rawTuningProfileDisplayName(profile: RawTuningProfileInfo): String =
    profile.nameResId?.let { stringResource(it) }
        ?: if (profile.isBuiltIn) {
            stringResource(R.string.settings_raw_tuning_default_name)
        } else {
            profile.name
        }
