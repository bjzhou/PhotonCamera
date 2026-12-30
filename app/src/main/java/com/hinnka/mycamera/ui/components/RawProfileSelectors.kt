package com.hinnka.mycamera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import android.graphics.Bitmap
import com.hinnka.mycamera.camera.MeteringMode
import android.hardware.camera2.CameraCharacteristics
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.hinnka.mycamera.ui.theme.AccentColor
import com.hinnka.mycamera.ui.theme.OnAccentColor
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.CameraInfo
import com.hinnka.mycamera.lut.LutInfo
import com.hinnka.mycamera.raw.DcpInfo
import com.hinnka.mycamera.raw.DcpManager
import com.hinnka.mycamera.raw.DcpProfileGroup
import com.hinnka.mycamera.raw.DcpRole
import com.hinnka.mycamera.raw.HncsFilmCurveMode
import com.hinnka.mycamera.ui.camera.MonochromeOpticalFilterSelector
import com.hinnka.mycamera.ui.camera.MonochromeToneStyleSelector
import com.hinnka.mycamera.raw.MeteringSystem
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawProcessingPreferences.DROMode
import com.hinnka.mycamera.raw.RawProfileToneMapMode
import com.hinnka.mycamera.raw.LumixPhotoStyle
import com.hinnka.mycamera.raw.CanonPictureStyle
import com.hinnka.mycamera.raw.RawRenderingEngine
import com.hinnka.mycamera.raw.RawToneMappingParameters
import com.hinnka.mycamera.raw.RawWhiteLevelCorrection
import com.hinnka.mycamera.raw.RawNoiseProfileInfo
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.raw.SpectralFilmSelection
import com.hinnka.mycamera.raw.SpectralFilmUiInfo
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import kotlin.math.roundToInt
import com.hinnka.mycamera.ui.icons.AppIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawCameraCalibrationSelector(
    selectedCalibrationDcpId: String?,
    rawCalibrationDcpIdsByLens: Map<String, String?> = emptyMap(),
    lensOptions: List<RawDcpLensOption> = emptyList(),
    availableDcps: List<DcpInfo>,
    isTakenOverByProfile: Boolean = false,
    onSelectCalibrationDcp: (String?) -> Unit,
    onRawCalibrationDcpIdsByLensChange: ((Map<String, String?>) -> Unit)? = null,
    onImportDcp: (() -> Unit)? = null,
    onDeleteDcp: ((DcpInfo) -> Unit)? = null,
) {
    var showSheet by remember { mutableStateOf(false) }
    var pendingDeleteDcp by remember { mutableStateOf<DcpInfo?>(null) }
    var selectingUnified by remember { mutableStateOf(false) }
    var selectingLensId by remember { mutableStateOf<String?>(null) }
    val supportsLensConfiguration = lensOptions.isNotEmpty() && onRawCalibrationDcpIdsByLensChange != null
    val calibrationDcps = remember(availableDcps) {
        availableDcps.filter { it.isCameraCalibration }
    }
    val customCalibrations = remember(calibrationDcps) {
        calibrationDcps.filter { !it.isBuiltIn }
    }
    val builtInCalibrations = remember(calibrationDcps) {
        calibrationDcps.filter { it.isBuiltIn }
    }
    val unifiedCalibrationName = calibrationDisplayName(selectedCalibrationDcpId, calibrationDcps)
    val scopeName = when {
        supportsLensConfiguration && rawCalibrationDcpIdsByLens.isNotEmpty() -> {
            stringResource(R.string.raw_calibration_summary_with_overrides, rawCalibrationDcpIdsByLens.size)
        }
        supportsLensConfiguration -> stringResource(R.string.raw_dcp_scope_all_lenses)
        else -> null
    }

    fun setLensCalibration(lensId: String, dcpId: String?) {
        val updated = rawCalibrationDcpIdsByLens.toMutableMap()
        updated[lensId] = dcpId
        onRawCalibrationDcpIdsByLensChange?.invoke(updated.toMap())
    }

    fun clearLensCalibration(lensId: String) {
        val updated = rawCalibrationDcpIdsByLens.toMutableMap()
        updated.remove(lensId)
        onRawCalibrationDcpIdsByLensChange?.invoke(updated.toMap())
    }

    fun closePicker() {
        selectingUnified = false
        selectingLensId = null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.raw_camera_calibration_title),
                color = Color.White.copy(alpha = if (isTakenOverByProfile) 0.6f else 1f),
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = unifiedCalibrationName,
                color = Color.White.copy(alpha = if (isTakenOverByProfile) 0.42f else 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (isTakenOverByProfile) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.raw_camera_calibration_taken_over_hint),
                    color = AccentColor.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            } else if (scopeName != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = scopeName,
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f)
        )
    }

    if (showSheet) {
        val selectedLens = lensOptions.firstOrNull { it.id == selectingLensId }
        val isSelectingTarget = selectingUnified || selectedLens != null
        AppModalBottomSheet(
            onDismissRequest = {
                closePicker()
                showSheet = false
            },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        if (isSelectingTarget) {
                            IconButton(
                                onClick = { closePicker() },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.back),
                                    tint = Color.White.copy(alpha = 0.8f)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            text = when {
                                selectingUnified -> stringResource(R.string.raw_calibration_unified_title)
                                selectedLens != null -> selectedLens.label
                                else -> stringResource(R.string.raw_camera_calibration_title)
                            },
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (!isSelectingTarget && onImportDcp != null) {
                        TextButton(onClick = {
                            showSheet = false
                            onImportDcp()
                        }) {
                            Text(
                                text = stringResource(R.string.raw_dcp_import),
                                color = AccentColor,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (supportsLensConfiguration && !isSelectingTarget) {
                        item {
                            DcpTargetItem(
                                name = stringResource(R.string.raw_calibration_unified_title),
                                description = unifiedCalibrationName,
                                onClick = { selectingUnified = true }
                            )
                        }
                        items(lensOptions.size, key = { lensOptions[it].id }) { index ->
                            val lens = lensOptions[index]
                            val hasOverride = rawCalibrationDcpIdsByLens.containsKey(lens.id)
                            val lensCalibrationId = rawCalibrationDcpIdsByLens[lens.id]
                            DcpTargetItem(
                                name = lens.label,
                                description = if (hasOverride) {
                                    stringResource(
                                        R.string.raw_calibration_lens_override_value,
                                        calibrationDisplayName(lensCalibrationId, calibrationDcps)
                                    )
                                } else {
                                    stringResource(R.string.raw_calibration_lens_uses_unified, unifiedCalibrationName)
                                },
                                isSelected = hasOverride,
                                onClick = { selectingLensId = lens.id }
                            )
                        }
                    } else {
                        val targetLens = selectedLens
                        if (targetLens != null) {
                            item(key = "use_unified") {
                                DcpItem(
                                    name = stringResource(R.string.raw_calibration_use_unified, unifiedCalibrationName),
                                    isSelected = !rawCalibrationDcpIdsByLens.containsKey(targetLens.id),
                                    onClick = {
                                        clearLensCalibration(targetLens.id)
                                        closePicker()
                                    }
                                )
                            }
                        }
                        val hasLensOverride = targetLens?.let { rawCalibrationDcpIdsByLens.containsKey(it.id) } == true
                        val currentId = targetLens?.let { rawCalibrationDcpIdsByLens[it.id] } ?: selectedCalibrationDcpId

                        fun isItemSelected(id: String?): Boolean {
                            return if (targetLens != null) {
                                hasLensOverride && currentId == id
                            } else {
                                currentId == id
                            }
                        }

                        fun onItemClick(id: String?) {
                            if (targetLens != null) {
                                setLensCalibration(targetLens.id, id)
                                closePicker()
                            } else {
                                onSelectCalibrationDcp(id)
                                if (supportsLensConfiguration) closePicker() else showSheet = false
                            }
                        }

                        item(key = "default_raw_calibration") {
                            DcpItem(
                                name = stringResource(R.string.raw_camera_calibration_default),
                                isSelected = isItemSelected(null),
                                onClick = { onItemClick(null) },
                            )
                        }

                        if (customCalibrations.isNotEmpty()) {
                            item(key = "header_custom_calibration") {
                                ProfileGroupHeader(stringResource(R.string.raw_profile_group_custom))
                            }
                            items(customCalibrations.size, key = { customCalibrations[it].id }) { index ->
                                val dcp = customCalibrations[index]
                                DcpItem(
                                    name = dcp.getName(),
                                    isSelected = isItemSelected(dcp.id),
                                    onClick = { onItemClick(dcp.id) },
                                    isCustom = onDeleteDcp != null,
                                    onDelete = if (onDeleteDcp != null) {
                                        { pendingDeleteDcp = dcp }
                                    } else {
                                        null
                                    }
                                )
                            }
                        }

                        if (builtInCalibrations.isNotEmpty()) {
                            item(key = "header_builtin_calibration") {
                                ProfileGroupHeader(stringResource(R.string.raw_camera_calibration_group_built_in))
                            }
                            items(builtInCalibrations.size, key = { builtInCalibrations[it].id }) { index ->
                                val dcp = builtInCalibrations[index]
                                DcpItem(
                                    name = dcp.getName(),
                                    isSelected = isItemSelected(dcp.id),
                                    onClick = { onItemClick(dcp.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDeleteDcp?.let { dcp ->
        AlertDialog(
            onDismissRequest = { pendingDeleteDcp = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_dcp_confirm_message, dcp.getName())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteDcp?.invoke(dcp)
                        pendingDeleteDcp = null
                    }
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteDcp = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawDcpSelector(
    selectedDcpId: String?,
    availableDcps: List<DcpInfo>,
    onSelectDcp: (String?) -> Unit,
    onImportDcp: (() -> Unit)? = null,
    onDeleteDcp: ((DcpInfo) -> Unit)? = null,
    embeddedDngProfiles: List<RawEmbeddedDngProfileOption> = emptyList(),
    selectedEmbeddedDngProfileId: String? = null,
    onSelectEmbeddedDngProfile: ((RawEmbeddedDngProfileOption) -> Unit)? = null,
    toneMappingParameters: RawToneMappingParameters = RawToneMappingParameters.DEFAULT,
    onToneMappingParametersChange: ((RawToneMappingParameters) -> Unit)? = null,
    onAdjustmentEnd: (() -> Unit)? = null,
) {
    var showSheet by remember { mutableStateOf(false) }
    var pendingDeleteDcp by remember { mutableStateOf<DcpInfo?>(null) }
    val profileDcps = remember(availableDcps) {
        availableDcps.filter { !it.isCameraCalibration }
    }
    val activeEmbeddedProfile = if (selectedDcpId == null &&
        toneMappingParameters.profileToneMapMode == RawProfileToneMapMode.Profile
    ) {
        embeddedDngProfiles.firstOrNull { it.id == selectedEmbeddedDngProfileId }
    } else {
        null
    }
    val effectiveSelectedProfileId = if (activeEmbeddedProfile != null) {
        null
    } else {
        DcpManager.resolveEffectiveProfileId(selectedDcpId, toneMappingParameters)
            ?: DcpManager.DEFAULT_PROFILE_ID
    }
    val selectedProfileInfo = remember(effectiveSelectedProfileId, availableDcps) {
        effectiveSelectedProfileId?.let { id -> availableDcps.firstOrNull { it.id == id } }
    }
    val selectedName = activeEmbeddedProfile?.name
        ?: dcpDisplayName(effectiveSelectedProfileId, availableDcps)
    val takesOverCalibration = selectedProfileInfo?.takesOverCameraCalibration == true

    val builtInStandardProfiles = remember(profileDcps) {
        profileDcps.filter { it.group == DcpProfileGroup.BUILT_IN_STANDARD }
    }
    val customProfiles = remember(profileDcps) {
        profileDcps.filter { it.group == DcpProfileGroup.CUSTOM }
    }
    val builtInLegacyProfiles = remember(profileDcps) {
        profileDcps.filter { it.group == DcpProfileGroup.BUILT_IN_LEGACY }
    }

    fun selectDcp(dcpId: String?) {
        if (toneMappingParameters.profileToneMapMode != RawProfileToneMapMode.Profile) {
            onToneMappingParametersChange?.invoke(
                toneMappingParameters.withProfileToneMapMode(RawProfileToneMapMode.Profile)
            )
        }
        onSelectDcp(dcpId)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.raw_dcp_title),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = selectedName,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (takesOverCalibration) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.raw_profile_takes_over_calibration_hint),
                    color = AccentColor.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f)
        )
    }

    if (showSheet) {
        AppModalBottomSheet(
            onDismissRequest = { showSheet = false },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.raw_dcp_title),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (onImportDcp != null) {
                        TextButton(onClick = {
                            showSheet = false
                            onImportDcp()
                        }) {
                            Text(
                                text = stringResource(R.string.raw_dcp_import),
                                color = AccentColor,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    fun isProfileItemSelected(profileId: String): Boolean {
                        return activeEmbeddedProfile == null && effectiveSelectedProfileId == profileId
                    }

                    fun onProfileItemClick(profileId: String) {
                        selectDcp(profileId)
                        showSheet = false
                    }

                    if (embeddedDngProfiles.isNotEmpty()) {
                        item(key = "header_embedded") {
                            ProfileGroupHeader(stringResource(R.string.raw_profile_group_embedded))
                        }
                        items(embeddedDngProfiles.size, key = { "embedded_${embeddedDngProfiles[it].id}" }) { index ->
                            val embedded = embeddedDngProfiles[index]
                            DcpItem(
                                name = embedded.name,
                                isSelected = activeEmbeddedProfile?.id == embedded.id,
                                onClick = {
                                    if (onSelectEmbeddedDngProfile != null) {
                                        onSelectEmbeddedDngProfile(embedded)
                                        onAdjustmentEnd?.invoke()
                                    } else {
                                        selectDcp(null)
                                    }
                                    showSheet = false
                                }
                            )
                        }
                    }

                    if (builtInStandardProfiles.isNotEmpty()) {
                        item(key = "header_built_in") {
                            ProfileGroupHeader(stringResource(R.string.raw_profile_group_built_in))
                        }
                        items(builtInStandardProfiles.size, key = { builtInStandardProfiles[it].id }) { index ->
                            val profile = builtInStandardProfiles[index]
                            DcpItem(
                                name = profile.getName(),
                                isSelected = isProfileItemSelected(profile.id),
                                onClick = { onProfileItemClick(profile.id) },
                            )
                        }
                    }

                    if (customProfiles.isNotEmpty()) {
                        item(key = "header_custom") {
                            ProfileGroupHeader(stringResource(R.string.raw_profile_group_custom))
                        }
                        items(customProfiles.size, key = { customProfiles[it].id }) { index ->
                            val profile = customProfiles[index]
                            DcpItem(
                                name = profile.getName(),
                                subtitle = if (profile.takesOverCameraCalibration) {
                                    stringResource(R.string.raw_profile_takes_over_calibration_badge)
                                } else {
                                    null
                                },
                                isSelected = isProfileItemSelected(profile.id),
                                onClick = { onProfileItemClick(profile.id) },
                                isCustom = onDeleteDcp != null,
                                onDelete = if (onDeleteDcp != null) {
                                    { pendingDeleteDcp = profile }
                                } else {
                                    null
                                }
                            )
                        }
                    }

                    if (builtInLegacyProfiles.isNotEmpty()) {
                        item(key = "header_camera") {
                            ProfileGroupHeader(stringResource(R.string.raw_profile_group_camera))
                        }
                        items(builtInLegacyProfiles.size, key = { builtInLegacyProfiles[it].id }) { index ->
                            val profile = builtInLegacyProfiles[index]
                            DcpItem(
                                name = profile.getName(),
                                subtitle = if (profile.takesOverCameraCalibration) {
                                    stringResource(R.string.raw_profile_takes_over_calibration_badge)
                                } else {
                                    null
                                },
                                isSelected = isProfileItemSelected(profile.id),
                                onClick = { onProfileItemClick(profile.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDeleteDcp?.let { dcp ->
        AlertDialog(
            onDismissRequest = { pendingDeleteDcp = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_dcp_confirm_message, dcp.getName())) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteDcp?.invoke(dcp)
                        pendingDeleteDcp = null
                    }
                ) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteDcp = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawNoiseProfileSelector(
    selectedProfileId: String,
    profileIdsByLens: Map<String, String>,
    inheritedProfileIdsByLens: Map<String, String>,
    lensOptions: List<RawDcpLensOption>,
    availableProfiles: List<RawNoiseProfileInfo>,
    onSelectProfile: (String) -> Unit,
    onSelectLensProfile: (lensId: String, profileId: String?) -> Unit,
    onImportProfile: (() -> Unit)? = null,
    onDeleteProfile: ((RawNoiseProfileInfo) -> Unit)? = null,
) {
    var showSheet by remember { mutableStateOf(false) }
    var pendingDeleteProfile by remember { mutableStateOf<RawNoiseProfileInfo?>(null) }
    var selectingUnifiedProfile by remember { mutableStateOf(false) }
    var selectingLensId by remember { mutableStateOf<String?>(null) }
    val supportsLensConfiguration = lensOptions.isNotEmpty()
    val unifiedName = rawNoiseProfileDisplayName(selectedProfileId, availableProfiles)
    val scopeName = when {
        supportsLensConfiguration && profileIdsByLens.isNotEmpty() -> stringResource(
            R.string.raw_noise_profile_summary_with_overrides,
            profileIdsByLens.size,
        )
        supportsLensConfiguration -> stringResource(R.string.raw_dcp_scope_all_lenses)
        else -> null
    }

    fun closePicker() {
        selectingUnifiedProfile = false
        selectingLensId = null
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
                text = stringResource(R.string.raw_noise_profile_title),
                color = Color.White,
                fontSize = 16.sp,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = unifiedName,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            scopeName?.let { scope ->
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = scope,
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
        val selectedLens = lensOptions.firstOrNull { it.id == selectingLensId }
        val isSelectingTarget = selectingUnifiedProfile || selectedLens != null
        AppModalBottomSheet(
            onDismissRequest = {
                closePicker()
                showSheet = false
            },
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
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        if (isSelectingTarget) {
                            IconButton(onClick = { closePicker() }, modifier = Modifier.size(40.dp)) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.back),
                                    tint = Color.White.copy(alpha = 0.8f),
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            text = when {
                                selectingUnifiedProfile -> stringResource(
                                    R.string.raw_noise_profile_unified_title,
                                )
                                selectedLens != null -> selectedLens.label
                                else -> stringResource(R.string.raw_noise_profile_title)
                            },
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (!isSelectingTarget && onImportProfile != null) {
                        TextButton(
                            onClick = {
                                showSheet = false
                                onImportProfile()
                            },
                        ) {
                            Text(
                                text = stringResource(R.string.raw_noise_profile_import),
                                color = AccentColor,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (supportsLensConfiguration && !isSelectingTarget) {
                        item {
                            DcpTargetItem(
                                name = stringResource(R.string.raw_noise_profile_unified_title),
                                description = unifiedName,
                                onClick = { selectingUnifiedProfile = true },
                            )
                        }
                        items(lensOptions.size, key = { lensOptions[it].id }) { index ->
                            val lens = lensOptions[index]
                            val overrideId = profileIdsByLens[lens.id]
                            val inheritedId = inheritedProfileIdsByLens[lens.id] ?: selectedProfileId
                            DcpTargetItem(
                                name = lens.label,
                                description = when {
                                    overrideId != null -> stringResource(
                                        R.string.raw_noise_profile_lens_override_value,
                                        rawNoiseProfileDisplayName(overrideId, availableProfiles),
                                    )
                                    inheritedId == selectedProfileId -> stringResource(
                                        R.string.raw_noise_profile_lens_uses_unified,
                                        unifiedName,
                                    )
                                    else -> stringResource(
                                        R.string.settings_raw_tuning_inherit_noise_profile,
                                        rawNoiseProfileDisplayName(inheritedId, availableProfiles),
                                    )
                                },
                                isSelected = overrideId != null,
                                onClick = { selectingLensId = lens.id },
                            )
                        }
                    } else {
                        val currentId = if (selectedLens == null) {
                            selectedProfileId
                        } else {
                            profileIdsByLens[selectedLens.id]
                        }
                        if (selectedLens != null) {
                            val inheritedId = inheritedProfileIdsByLens[selectedLens.id] ?: selectedProfileId
                            val effectiveId = currentId ?: inheritedId
                            if (availableProfiles.none { it.id == effectiveId }) {
                                item {
                                    Text(
                                        text = stringResource(R.string.settings_raw_tuning_profile_unavailable, effectiveId),
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                            }
                            item {
                                val labelRes = if (inheritedId == selectedProfileId) {
                                    R.string.raw_noise_profile_use_unified
                                } else {
                                    R.string.settings_raw_tuning_inherit_noise_profile
                                }
                                DcpItem(
                                    name = stringResource(
                                        labelRes,
                                        rawNoiseProfileDisplayName(inheritedId, availableProfiles),
                                    ),
                                    isSelected = currentId == null,
                                    onClick = {
                                        onSelectLensProfile(selectedLens.id, null)
                                        closePicker()
                                    },
                                )
                            }
                        }
                        items(availableProfiles.size, key = { availableProfiles[it].id }) { index ->
                            val profile = availableProfiles[index]
                            DcpItem(
                                name = rawNoiseProfileDisplayName(profile.id, availableProfiles),
                                isSelected = currentId == profile.id,
                                onClick = {
                                    if (selectedLens != null) {
                                        onSelectLensProfile(selectedLens.id, profile.id)
                                        closePicker()
                                    } else {
                                        onSelectProfile(profile.id)
                                        if (supportsLensConfiguration) closePicker() else showSheet = false
                                    }
                                },
                                isCustom = !profile.isBuiltIn && onDeleteProfile != null,
                                onDelete = if (!profile.isBuiltIn && onDeleteProfile != null) {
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
    }

    pendingDeleteProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.delete_raw_noise_profile_confirm_message,
                        rawNoiseProfileDisplayName(profile.id, availableProfiles),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProfile?.invoke(profile)
                        pendingDeleteProfile = null
                    },
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun rawNoiseProfileDisplayName(
    profileId: String,
    availableProfiles: List<RawNoiseProfileInfo>,
): String {
    val profile = availableProfiles.firstOrNull { it.id == profileId }
        ?: availableProfiles.firstOrNull { it.id == RawNoiseProfileManager.DEFAULT_PROFILE_ID }
    return profile?.nameResId?.let { stringResource(it) }
        ?: profile?.getName()
        ?: stringResource(R.string.raw_noise_profile_system)
}

@Composable
private fun ProfileGroupHeader(title: String) {
    Text(
        text = title,
        color = Color.White.copy(alpha = 0.5f),
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun dcpDisplayName(dcpId: String?, availableDcps: List<DcpInfo>): String {
    val resolvedId = dcpId ?: DcpManager.DEFAULT_PROFILE_ID
    return availableDcps.firstOrNull { it.id == resolvedId }?.getName()
        ?: stringResource(R.string.settings_raw_profile_color)
}

@Composable
private fun calibrationDisplayName(calibrationDcpId: String?, calibrationDcps: List<DcpInfo>): String {
    if (calibrationDcpId == null) return stringResource(R.string.raw_camera_calibration_default)
    return calibrationDcps.firstOrNull { it.id == calibrationDcpId }?.getName()
        ?: stringResource(R.string.raw_camera_calibration_default)
}

@Composable
private fun DcpTargetItem(
    name: String,
    description: String,
    onClick: () -> Unit,
    isSelected: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) AccentColor.copy(alpha = 0.12f) else Color.Transparent)
            .clickable { onClick() }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                color = if (isSelected) AccentColor else Color.White.copy(alpha = 0.58f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.45f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun DcpItem(
    name: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    isCustom: Boolean = false,
    onDelete: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) AccentColor.copy(alpha = 0.15f) else Color.Transparent)
            .clickable { onClick() }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                color = if (isSelected) AccentColor else Color.White,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isSelected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = AccentColor,
                modifier = Modifier.size(20.dp)
            )
        }
        if (isCustom && onDelete != null) {
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.delete),
                    tint = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawBaselineColorCorrectionSelector(
    selectedLutId: String?,
    availableLuts: List<LutInfo>,
    thumbnail: Bitmap?,
    onSelectLut: (String?) -> Unit,
    title: String = stringResource(R.string.settings_baseline_raw_title),
    onEditRecipe: ((String) -> Unit)? = null,
    onOpenSheet: (() -> Unit)? = null
) {
    var showSheet by remember { mutableStateOf(false) }
    val selectedLut = availableLuts.find { it.id == selectedLutId }
    val selectedName = selectedLut?.getName() ?: stringResource(R.string.none)

    fun openSheet() {
        if (onOpenSheet != null) {
            onOpenSheet()
        } else {
            showSheet = true
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable { openSheet() }
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = selectedName,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = AppIcons.ChevronRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.clickable { openSheet() }
            )
        }
    }

    if (showSheet) {
        RawBaselineColorCorrectionBottomSheet(
            selectedLutId = selectedLutId,
            availableLuts = availableLuts,
            thumbnail = thumbnail,
            title = title,
            onSelectLut = onSelectLut,
            onEditRecipe = onEditRecipe,
            onDismiss = { showSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawBaselineColorCorrectionBottomSheet(
    selectedLutId: String?,
    availableLuts: List<LutInfo>,
    thumbnail: Bitmap?,
    title: String = stringResource(R.string.settings_baseline_raw_title),
    onSelectLut: (String?) -> Unit,
    onEditRecipe: ((String) -> Unit)? = null,
    onSheetHeightChanged: ((Int) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    AppModalBottomSheet(
        style = AppSheetStyle.Translucent,
        onDismissRequest = onDismiss,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) },
        onSheetHeightChanged = onSheetHeightChanged,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = Color.White.copy(alpha = 0.8f)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_baseline_dialog_description),
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            LutSelector(
                availableLuts = availableLuts,
                currentLutId = selectedLutId,
                thumbnail = thumbnail,
                onLutSelected = { selected ->
                    onSelectLut(selected)
                }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = {
                        onSelectLut(null)
                    }
                ) {
                    Text(stringResource(R.string.settings_baseline_clear))
                }
                if (onEditRecipe != null) {
                    TextButton(
                        onClick = {
                            if (selectedLutId != null) {
                                onDismiss()
                                onEditRecipe(selectedLutId)
                            }
                        },
                        enabled = selectedLutId != null
                    ) {
                        Text(stringResource(R.string.settings_baseline_edit_recipe))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawSpectralFilmSelector(
    selectedFilm: String?,
    onSelectFilm: (String?) -> Unit
) {
    var showSheet by remember { mutableStateOf(false) }
    val displayFilm = selectedFilm?.let { SpectralFilmUiInfo.getFilmDisplayName(it) }
        ?: stringResource(R.string.none)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_negative_film),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displayFilm,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f)
        )
    }

    if (showSheet) {
        AppModalBottomSheet(
            onDismissRequest = { showSheet = false },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_negative_film),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SpectralFilmUiInfo.availableFilms.size, key = { SpectralFilmUiInfo.availableFilms[it] }) { index ->
                        val film = SpectralFilmUiInfo.availableFilms[index]
                        val isSelected = selectedFilm == film
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) AccentColor.copy(alpha = 0.15f) else Color.Transparent)
                                .clickable {
                                    showSheet = false
                                    if (!isSelected) onSelectFilm(film)
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = SpectralFilmUiInfo.getFilmDisplayName(film),
                                color = if (isSelected) AccentColor else Color.White,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = AccentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RawSpectralPrintSelector(
    selectedPrint: String?,
    onSelectPrint: (String?) -> Unit
) {
    var showSheet by remember { mutableStateOf(false) }
    val displayPrint = selectedPrint?.let { SpectralFilmUiInfo.getPrintDisplayName(it) }
        ?: stringResource(R.string.none)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showSheet = true }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_print_paper),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displayPrint,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f)
        )
    }

    if (showSheet) {
        AppModalBottomSheet(
            onDismissRequest = { showSheet = false },
            dragHandle = { BottomSheetDefaults.DragHandle(color = Color.White.copy(alpha = 0.2f)) }
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.settings_print_paper),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SpectralFilmUiInfo.availablePrints.size, key = { SpectralFilmUiInfo.availablePrints[it] }) { index ->
                        val print = SpectralFilmUiInfo.availablePrints[index]
                        val isSelected = selectedPrint == print
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) AccentColor.copy(alpha = 0.15f) else Color.Transparent)
                                .clickable {
                                    showSheet = false
                                    if (!isSelected) onSelectPrint(print)
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = SpectralFilmUiInfo.getPrintDisplayName(print),
                                color = if (isSelected) AccentColor else Color.White,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = AccentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
