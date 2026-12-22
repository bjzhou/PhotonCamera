package com.hinnka.mycamera.raw

import android.content.Context
import com.hinnka.mycamera.R
import com.hinnka.mycamera.data.CustomImportManager

class DcpManager(private val context: Context) {
    private val customImportManager = CustomImportManager(context)

    fun getAvailableDcps(): List<DcpInfo> {
        return (getBuiltInStandardProfiles() + customImportManager.getCustomDcps() + getBuiltInLegacyProfiles())
            .distinctBy { it.id }
    }

    fun getAvailableProfiles(): List<DcpInfo> {
        return getAvailableDcps().filter { it.role == DcpRole.PROFILE }
    }

    fun getAvailableCameraCalibrations(): List<DcpInfo> {
        return getAvailableDcps().filter { it.role == DcpRole.CAMERA_CALIBRATION }
    }

    private fun getBuiltInStandardProfiles(): List<DcpInfo> {
        return listOf(
            DcpInfo(
                id = BUILTIN_PROFILE_STANDARD,
                nameMap = localizedNames(
                    en = "Standard",
                    zh = "标准",
                    fallback = context.getString(R.string.settings_raw_profile_standard),
                ),
                filePath = "",
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
            DcpInfo(
                id = BUILTIN_PROFILE_COLOR,
                nameMap = localizedNames(
                    en = "Color",
                    zh = "颜色",
                    fallback = context.getString(R.string.settings_raw_profile_color),
                ),
                filePath = BUILTIN_COLOR_PROFILE_ASSET_PATH,
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
            DcpInfo(
                id = BUILTIN_PROFILE_MONOCHROME,
                nameMap = localizedNames(
                    en = "Monochrome",
                    zh = "黑白",
                    fallback = context.getString(R.string.settings_raw_profile_monochrome),
                ),
                filePath = BUILTIN_MONOCHROME_PROFILE_ASSET_PATH,
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
            DcpInfo(
                id = BUILTIN_PROFILE_LANDSCAPE,
                nameMap = localizedNames(
                    en = "Landscape",
                    zh = "风景",
                    fallback = context.getString(R.string.settings_raw_profile_landscape),
                ),
                filePath = BUILTIN_LANDSCAPE_PROFILE_ASSET_PATH,
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
            DcpInfo(
                id = BUILTIN_PROFILE_FILM,
                nameMap = localizedNames(
                    en = "Film",
                    zh = "胶片",
                    fallback = context.getString(R.string.settings_raw_profile_film),
                ),
                filePath = BUILTIN_FILM_PROFILE_ASSET_PATH,
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
            DcpInfo(
                id = BUILTIN_PROFILE_FILM2,
                nameMap = localizedNames(
                    en = "Film2",
                    zh = "胶片2",
                    fallback = context.getString(R.string.settings_raw_profile_film2),
                ),
                filePath = BUILTIN_FILM2_PROFILE_ASSET_PATH,
                isBuiltIn = true,
                group = DcpProfileGroup.BUILT_IN_STANDARD,
            ),
        )
    }

    private fun getBuiltInLegacyProfiles(): List<DcpInfo> {
        val calibrationFiles = runCatching {
            context.assets.list(BUILT_IN_DCP_CALIBRATION_DIR)?.toList().orEmpty()
        }.getOrDefault(emptyList())
        val calibrationDcps = buildList {
            val hncsName = context.getString(R.string.raw_camera_calibration_hncs)
            add(
                DcpInfo(
                    id = BUILTIN_CALIBRATION_HNCS,
                    nameMap = mapOf("en" to hncsName, "zh" to hncsName),
                    filePath = "",
                    isBuiltIn = true,
                    group = DcpProfileGroup.BUILT_IN_LEGACY,
                    role = DcpRole.CAMERA_CALIBRATION,
                    takesOverCameraCalibration = false,
                )
            )
            calibrationFiles
                .filter { it.endsWith(".dcp", ignoreCase = true) }
                .sorted()
                .mapTo(this) { fileName ->
                    val displayName = fileName.substringBeforeLast('.')
                    DcpInfo(
                        id = "builtin_dcp_$displayName",
                        nameMap = mapOf("en" to displayName, "zh" to displayName),
                        filePath = "$BUILT_IN_DCP_CALIBRATION_DIR/$fileName",
                        isBuiltIn = true,
                        group = DcpProfileGroup.BUILT_IN_LEGACY,
                        role = DcpRole.CAMERA_CALIBRATION,
                        takesOverCameraCalibration = false,
                    )
                }
        }
        val profileFiles = runCatching {
            context.assets.list(BUILT_IN_DCP_PROFILE_DIR)?.toList().orEmpty()
        }.getOrDefault(emptyList())
        val stylizedDcps = profileFiles
            .filter { it.endsWith(".dcp", ignoreCase = true) || it.endsWith(".xmp", ignoreCase = true) }
            .sorted()
            .map { fileName ->
                val displayName = fileName.substringBeforeLast('.')
                val isXmp = XmpProfileParser.isXmpFileName(fileName)
                DcpInfo(
                    id = "builtin_dcp_$displayName",
                    nameMap = mapOf("en" to displayName, "zh" to displayName),
                    filePath = "$BUILT_IN_DCP_PROFILE_DIR/$fileName",
                    isBuiltIn = true,
                    group = DcpProfileGroup.BUILT_IN_LEGACY,
                    role = DcpRole.PROFILE,
                    takesOverCameraCalibration = !isXmp,
                )
            }
        return calibrationDcps + stylizedDcps
    }

    private fun localizedNames(en: String, zh: String, fallback: String): Map<String, String> {
        val language = context.resources.configuration.locales[0]?.language ?: "en"
        return buildMap {
            put("en", en)
            put("zh", zh)
            if (fallback.isNotBlank()) {
                put(if (language == "zh") "zh" else "en", fallback)
            }
        }
    }

    companion object {
        private const val BUILT_IN_DCP_CALIBRATION_DIR = "dcp/calibration"
        private const val BUILT_IN_DCP_PROFILE_DIR = "dcp/profile"
        private const val BUILT_IN_PROFILES_DIR = "profiles"
        internal const val BUILTIN_COLOR_PROFILE_ASSET_PATH = "$BUILT_IN_PROFILES_DIR/Adobe Color.xmp"
        internal const val BUILTIN_MONOCHROME_PROFILE_ASSET_PATH = "$BUILT_IN_PROFILES_DIR/Adobe Monochrome.xmp"
        internal const val BUILTIN_LANDSCAPE_PROFILE_ASSET_PATH = "$BUILT_IN_PROFILES_DIR/Adobe Landscape.xmp"
        internal const val BUILTIN_FILM_PROFILE_ASSET_PATH = "$BUILT_IN_PROFILES_DIR/Photon Film.xmp"
        internal const val BUILTIN_FILM2_PROFILE_ASSET_PATH = "$BUILT_IN_PROFILES_DIR/Photon Film2.xmp"

        const val BUILTIN_CALIBRATION_HNCS = "builtin_calibration_hncs"
        const val BUILTIN_PROFILE_STANDARD = "builtin_profile_standard"
        const val BUILTIN_PROFILE_COLOR = "builtin_profile_color"
        const val BUILTIN_PROFILE_MONOCHROME = "builtin_profile_monochrome"
        const val BUILTIN_PROFILE_LANDSCAPE = "builtin_profile_landscape"
        const val BUILTIN_PROFILE_FILM = "builtin_profile_film"
        const val BUILTIN_PROFILE_FILM2 = "builtin_profile_film2"
        const val DEFAULT_PROFILE_ID = BUILTIN_PROFILE_COLOR

        fun isStandardBuiltInId(profileId: String?): Boolean =
            profileId == null || profileId == DEFAULT_PROFILE_ID

        /**
         * Resolves legacy separate tone-map flags (Film) into unified profile IDs
         * when no explicit profile ID was previously selected.
         */
        fun resolveEffectiveProfileId(
            selectedProfileId: String?,
            toneMappingParameters: RawToneMappingParameters,
        ): String? {
            if (selectedProfileId != null) return selectedProfileId
            return when (toneMappingParameters.profileToneMapMode) {
                RawProfileToneMapMode.Film -> BUILTIN_PROFILE_FILM
                RawProfileToneMapMode.Default -> DEFAULT_PROFILE_ID
                RawProfileToneMapMode.Profile -> null
            }
        }
    }
}
