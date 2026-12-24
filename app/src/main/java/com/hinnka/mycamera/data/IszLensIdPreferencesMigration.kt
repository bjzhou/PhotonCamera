package com.hinnka.mycamera.data

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import com.hinnka.mycamera.data.PreferenceKeys as K
import com.hinnka.mycamera.model.CameraPreset

internal class IszLensIdPreferencesMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean = UserPreferences(currentData).run {
        iszLensConfigs.any { lens ->
            lens.assignedCameraId == null || iszLensIdAliases[lens.legacyCameraId] != lens.assignedCameraId
        }
    }

    override suspend fun migrate(currentData: Preferences): Preferences = UserPreferences(currentData).edited {
        val lenses = iszLensConfigs
        val assignedIds = iszLensIdAliases.toMutableMap()
        lenses.forEach { lens -> lens.assignedCameraId?.let { assignedIds[lens.legacyCameraId] = it } }
        // A plain lens already used the short ID. Give it precedence over vendor variants.
        val migrated = lenses.sortedBy { it.vendorCaptureProfileId != null }.associate { lens ->
            val assigned = lens.withAssignedCameraId(lenses, assignedIds)
            assignedIds[lens.legacyCameraId] = assigned.virtualCameraId
            lens.legacyCameraId to assigned
        }
        iszLensConfigs = lenses.map { migrated.getValue(it.legacyCameraId) }
        iszLensIdAliases = assignedIds
        val aliases = assignedIds.legacyIszIdRemaps()
        if (aliases.isNotEmpty()) migrateLensSettings(aliases)
    }.raw

    override suspend fun cleanUp() = Unit

    private fun UserPreferences.migrateLensSettings(aliases: Map<String, String>) {
        val tuning = rawTuningConfiguration
        val remappedTuning = tuning.remapLensIds(aliases)
        if (remappedTuning !== tuning) rawTuningConfiguration = remappedTuning
        rawDcpIdsByLens.remapIszLensKeys(aliases).let { if (it != rawDcpIdsByLens) rawDcpIdsByLens = it }
        rawCalibrationDcpIdsByLens.remapIszLensKeys(aliases).let {
            if (it != rawCalibrationDcpIdsByLens) rawCalibrationDcpIdsByLens = it
        }
        rawBlackLevelModes.remapIszLensKeys(aliases).let { if (it != rawBlackLevelModes) rawBlackLevelModes = it }
        rawCustomBlackLevels.remapIszLensKeys(aliases).let { if (it != rawCustomBlackLevels) rawCustomBlackLevels = it }
        rawWhiteLevelModes.remapIszLensKeys(aliases).let { if (it != rawWhiteLevelModes) rawWhiteLevelModes = it }
        rawCustomWhiteLevels.remapIszLensKeys(aliases).let { if (it != rawCustomWhiteLevels) rawCustomWhiteLevels = it }
        rawCfaCorrectionModes.remapIszLensKeys(aliases).let { if (it != rawCfaCorrectionModes) rawCfaCorrectionModes = it }
        cameraOrientationOffsets.remapIszLensKeys(aliases).let { if (it != cameraOrientationOffsets) cameraOrientationOffsets = it }
        photoPreviewResolutions.remapIszLensKeys(aliases).let { if (it != photoPreviewResolutions) photoPreviewResolutions = it }
        photoCaptureResolutions.remapIszLensKeys(aliases).let { if (it != photoCaptureResolutions) photoCaptureResolutions = it }
        val vendorSettings = vendorCaptureSettingsByLens
        val remappedVendorSettings = vendorSettings.settingsByLensId.remapIszLensKeys(aliases)
        if (remappedVendorSettings != vendorSettings.settingsByLensId) {
            vendorCaptureSettingsByLens = vendorSettings.copy(settingsByLensId = remappedVendorSettings)
        }
        val customVendorSettings = customVendorKeySettings
        val remappedCustomKeys = customVendorSettings.keys.map { key ->
            key.lensId?.let(aliases::get)?.let { key.copy(lensId = it) } ?: key
        }
        if (remappedCustomKeys != customVendorSettings.keys) {
            customVendorKeySettings = customVendorSettings.copy(keys = remappedCustomKeys)
        }
        val presets = CameraPreset.listFromJson(customPresetsJson)
        val remappedPresets = presets.map { it.remapIszPresetLensKeys(aliases) }
        if (remappedPresets != presets) customPresets = remappedPresets

        val blacklist = lensIdBlacklist.map { aliases[it] ?: it }.distinct()
        if (blacklist != lensIdBlacklist) lensIdBlacklist = blacklist
        preferredMainCameraId?.let(aliases::get)?.let { preferredMainCameraId = it }
        preferredMacroCameraId?.let(aliases::get)?.let { preferredMacroCameraId = it }

        // Old backups may carry this map even after the active noise scopes have moved to RAW tuning.
        raw[K.RAW_NOISE_PROFILE_IDS_BY_LENS_KEY]?.let { encoded ->
            val ids = parseNullableStringMap(encoded)
            val remapped = ids.remapIszLensKeys(aliases)
            if (remapped != ids) {
                mutablePreferences()[K.RAW_NOISE_PROFILE_IDS_BY_LENS_KEY] = serializeNullableStringMap(remapped)
            }
        }
    }
}

/** An old ID can share the spelling of a compact ID. A compact ID always resolves to itself. */
internal fun Map<String, String>.legacyIszIdRemaps(): Map<String, String> {
    val assignedIds = values.toSet()
    return filterKeys { it !in assignedIds }
}

/** Keep an explicit compact entry when both it and its legacy equivalent are present. */
internal fun <T> Map<String, T>.remapIszLensKeys(aliases: Map<String, String>): Map<String, T> =
    if (aliases.keys.none(::containsKey)) this else toMutableMap().apply {
        for ((from, to) in aliases) {
            if (!containsKey(from)) continue
            val value = getValue(from)
            remove(from)
            if (!containsKey(to)) put(to, value)
        }
    }

internal fun CameraPreset.remapIszPresetLensKeys(aliases: Map<String, String>): CameraPreset {
    val ids = rawDcpIdsByLens.remapIszLensKeys(aliases)
    val calibrationIds = rawCalibrationDcpIdsByLens.remapIszLensKeys(aliases)
    return if (ids == rawDcpIdsByLens && calibrationIds == rawCalibrationDcpIdsByLens) {
        this
    } else {
        copy(rawDcpIdsByLens = ids, rawCalibrationDcpIdsByLens = calibrationIds)
    }
}
