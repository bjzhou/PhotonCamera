package com.hinnka.mycamera.data

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import com.hinnka.mycamera.data.PreferenceKeys as K

internal class UltraHighResolutionPreferencesMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        K.ULTRA_HIGH_RESOLUTION_FRAME_COUNT !in currentData ||
            K.ULTRA_HIGH_RESOLUTION_NOISE_REDUCTION !in currentData ||
            K.ULTRA_HIGH_RESOLUTION_CHROMA_NOISE_REDUCTION !in currentData ||
            K.ULTRA_HIGH_RESOLUTION_SHARPENING !in currentData

    override suspend fun migrate(currentData: Preferences): Preferences {
        // Ultra HD previously used the effective RAW Max capture and processing settings.
        return UserPreferences(currentData).edited {
            if (K.ULTRA_HIGH_RESOLUTION_FRAME_COUNT !in currentData) {
                // The legacy mode capped the shared RAW Max frame count at five.
                ultraHighResolutionFrameCount = hdrPlusFrameCount.coerceAtMost(5)
            }
            if (K.ULTRA_HIGH_RESOLUTION_NOISE_REDUCTION !in currentData) {
                ultraHighResolutionNoiseReduction = rawMaxNoiseReduction
            }
            if (K.ULTRA_HIGH_RESOLUTION_CHROMA_NOISE_REDUCTION !in currentData) {
                ultraHighResolutionChromaNoiseReduction = rawMaxChromaNoiseReduction
            }
            if (K.ULTRA_HIGH_RESOLUTION_SHARPENING !in currentData) {
                ultraHighResolutionSharpening = rawMaxSharpening
            }
        }.raw
    }

    override suspend fun cleanUp() = Unit
}
