package com.hinnka.mycamera.data

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.hinnka.mycamera.data.PreferenceKeys as K

/** Restore Camera2 black levels once for OPPO, OnePlus and realme devices. */
internal class OplusRawBlackLevelMigration(private val isOplusFamily: Boolean) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        isOplusFamily && currentData[RESET_APPLIED] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        if (!shouldMigrate(currentData)) return currentData
        return currentData.toMutablePreferences().apply {
            remove(K.RAW_BLACK_LEVEL_MODES_KEY)
            remove(K.RAW_CUSTOM_BLACK_LEVELS_KEY)
            this[RESET_APPLIED] = true
        }
    }

    override suspend fun cleanUp() = Unit

    companion object {
        const val RESET_APPLIED_KEY_NAME = "oplus_raw_black_level_reset_v1"
        private val RESET_APPLIED = booleanPreferencesKey(RESET_APPLIED_KEY_NAME)
    }
}
