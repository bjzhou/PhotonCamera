package com.hinnka.mycamera.data

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import com.hinnka.mycamera.data.PreferenceKeys as K

internal class UltraHighResolutionPreferencesMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        K.RAW_TUNING_CONFIGURATION !in currentData && (
            (K.ULTRA_HIGH_RESOLUTION_NOISE_REDUCTION !in currentData && K.RAW_MAX_NOISE_REDUCTION_KEY in currentData) ||
                (K.ULTRA_HIGH_RESOLUTION_CHROMA_NOISE_REDUCTION !in currentData && K.RAW_MAX_CHROMA_NOISE_REDUCTION_KEY in currentData) ||
                (K.ULTRA_HIGH_RESOLUTION_SHARPENING !in currentData && K.RAW_MAX_SHARPENING_KEY in currentData)
            )

    override suspend fun migrate(currentData: Preferences): Preferences {
        // Ultra HD previously used the effective RAW Max processing settings.
        val legacy = UserPreferences(currentData)
        return currentData.toMutablePreferences().apply {
            if (K.ULTRA_HIGH_RESOLUTION_NOISE_REDUCTION !in currentData && K.RAW_MAX_NOISE_REDUCTION_KEY in currentData) {
                this[K.ULTRA_HIGH_RESOLUTION_NOISE_REDUCTION] = legacy.rawMaxNoiseReduction
            }
            if (K.ULTRA_HIGH_RESOLUTION_CHROMA_NOISE_REDUCTION !in currentData && K.RAW_MAX_CHROMA_NOISE_REDUCTION_KEY in currentData) {
                this[K.ULTRA_HIGH_RESOLUTION_CHROMA_NOISE_REDUCTION] = legacy.rawMaxChromaNoiseReduction
            }
            if (K.ULTRA_HIGH_RESOLUTION_SHARPENING !in currentData && K.RAW_MAX_SHARPENING_KEY in currentData) {
                this[K.ULTRA_HIGH_RESOLUTION_SHARPENING] = legacy.rawMaxSharpening
            }
        }
    }

    override suspend fun cleanUp() = Unit
}

internal class RawTuningPreferencesMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        hasLegacyRawOutputTuningKeys(currentData) ||
            (K.RAW_TUNING_CONFIGURATION !in currentData && hasLegacyRawTuningKeys(currentData))

    override suspend fun migrate(currentData: Preferences): Preferences {
        val configuration = UserPreferences(currentData).rawTuningConfiguration
        return currentData.toMutablePreferences().apply {
            if (!configuration.isEmpty) {
                this[K.RAW_TUNING_CONFIGURATION] = configuration.toJson()
            }
            removeLegacyRawTuningKeys()
        }
    }

    override suspend fun cleanUp() = Unit
}
