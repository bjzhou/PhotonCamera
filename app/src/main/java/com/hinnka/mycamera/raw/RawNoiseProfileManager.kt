package com.hinnka.mycamera.raw

import android.content.Context
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CustomImportManager
import com.hinnka.mycamera.processor.CalibratedRawNoiseProfile
import com.hinnka.mycamera.processor.PhotonCoreImagingTuning
import com.hinnka.mycamera.processor.RawNoiseProfileSelection
import com.hinnka.mycamera.utils.PLog
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class RawNoiseProfileInfo(
    val id: String,
    val nameMap: Map<String, String>,
    val filePath: String?,
    val isBuiltIn: Boolean,
    val nameResId: Int? = null,
) {
    fun getName(): String {
        val language = Locale.getDefault().language
        return nameMap[language] ?: nameMap["en"] ?: nameMap.values.firstOrNull() ?: id
    }
}

class RawNoiseProfileManager(context: Context) {
    private val appContext = context.applicationContext
    private val customImportManager = CustomImportManager(appContext)
    private val calibratedCache = ConcurrentHashMap<String, CalibratedRawNoiseProfile>()
    internal val systemCamera2Selection: RawNoiseProfileSelection.Camera2 by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
    ) {
        val fallbackInfo = checkNotNull(
            BUILT_IN_PROFILES.firstOrNull { it.id == LGV50_PROFILE_ID },
        ) { "Bundled RAW noise fallback is not registered" }
        val fallbackProfile = checkNotNull(loadCalibratedProfile(fallbackInfo)) {
            "Bundled RAW noise fallback could not be loaded"
        }
        RawNoiseProfileSelection.Camera2(fallbackProfile)
    }

    /** Calibrated profile used for a RAW whose source carries no usable noise model. */
    val fallbackProfile: CalibratedRawNoiseProfile
        get() = systemCamera2Selection.fallbackProfile

    fun getAvailableProfiles(): List<RawNoiseProfileInfo> =
        (BUILT_IN_PROFILES + customImportManager.getCustomRawNoiseProfiles())
            .distinctBy(RawNoiseProfileInfo::id)

    fun resolveSelection(
        requestedId: String?,
    ): RawNoiseProfileSelection {
        val id = requestedId?.takeIf { it.isNotBlank() } ?: DEFAULT_PROFILE_ID
        if (id == SYSTEM_PROFILE_ID) return systemCamera2Selection
        val info = getAvailableProfiles().firstOrNull { it.id == id }
        val calibrated = info?.let(::loadCalibratedProfile)
        if (calibrated != null) return RawNoiseProfileSelection.Calibrated(calibrated, id)

        PLog.w(
            TAG,
            "RAW noise profile unavailable: $id; using Camera2 system profile with " +
                "$LGV50_PROFILE_ID fallback",
        )
        return systemCamera2Selection
    }

    private fun loadCalibratedProfile(info: RawNoiseProfileInfo): CalibratedRawNoiseProfile? {
        if (info.id == PIXEL5_PROFILE_ID) return CalibratedRawNoiseProfile.AGC_GOOGLE_REDFIN_REAR
        calibratedCache[info.id]?.let { return it }
        val path = info.filePath ?: return null
        return runCatching {
            val profile = if (info.isBuiltIn) {
                appContext.assets.open(path).use { input ->
                    CalibratedRawNoiseProfile.parseGcamC(info.id, input)
                }
            } else {
                java.io.File(path).inputStream().use { input ->
                    CalibratedRawNoiseProfile.parseGcamC(info.id, input)
                }
            }
            calibratedCache.putIfAbsent(info.id, profile) ?: profile
        }.onFailure { error ->
            PLog.e(TAG, "Failed to load RAW noise profile: ${info.id}", error)
        }.getOrNull()
    }

    companion object {
        private const val TAG = "RawNoiseProfileManager"
        const val SYSTEM_PROFILE_ID = RawNoiseProfileSelection.SYSTEM_CAMERA2_ID
        const val AGC26_PROFILE_ID = "builtin_noise_agc26_gc02m1_lmipro"
        const val LGV50_PROFILE_ID = "builtin_noise_lgv50_imx363"
        const val GALAXY_M51_PROFILE_ID = "builtin_noise_galaxym51_gc5035_54"
        const val PIXEL5_PROFILE_ID = "builtin_noise_pixel5_agc"
        const val PIXEL8_PRO_PROFILE_ID = "builtin_noise_pixel8_pro"
        const val DEFAULT_PROFILE_ID = PhotonCoreImagingTuning.DEFAULT_CAPTURE_NOISE_PROFILE_ID

        private val BUILT_IN_PROFILES = listOf(
            RawNoiseProfileInfo(
                id = AGC26_PROFILE_ID,
                nameMap = emptyMap(),
                filePath = "noise_profiles/GC02M1_LMIPRO.c",
                isBuiltIn = true,
                nameResId = R.string.raw_noise_profile_agc26,
            ),
            RawNoiseProfileInfo(
                id = LGV50_PROFILE_ID,
                nameMap = emptyMap(),
                filePath = "noise_profiles/LGV50_IMX363.c",
                isBuiltIn = true,
                nameResId = R.string.raw_noise_profile_lgv50,
            ),
            RawNoiseProfileInfo(
                id = GALAXY_M51_PROFILE_ID,
                nameMap = emptyMap(),
                filePath = "noise_profiles/GalaxyM51_SLSI_GC5035_54.c",
                isBuiltIn = true,
                nameResId = R.string.raw_noise_profile_galaxy_m51,
            ),
            RawNoiseProfileInfo(
                id = SYSTEM_PROFILE_ID,
                nameMap = emptyMap(),
                filePath = null,
                isBuiltIn = true,
                nameResId = R.string.raw_noise_profile_system,
            ),
            RawNoiseProfileInfo(
                id = PIXEL5_PROFILE_ID,
                nameMap = emptyMap(),
                filePath = null,
                isBuiltIn = true,
                nameResId = R.string.raw_noise_profile_pixel5,
            ),
            RawNoiseProfileInfo(
                id = PIXEL8_PRO_PROFILE_ID,
                nameMap = emptyMap(),
                filePath = "noise_profiles/Pixel8Pro.c",
                isBuiltIn = true,
                nameResId = R.string.raw_noise_profile_pixel8_pro,
            ),
        )
    }
}
