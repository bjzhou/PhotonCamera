package com.hinnka.mycamera.data

import android.content.Context
import android.net.Uri
import com.hinnka.mycamera.R
import com.hinnka.mycamera.utils.PLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

data class RawTuningProfileInfo(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean,
    val filePath: String? = null,
    val nameResId: Int? = null,
)

internal data class RawTuningProfileImportResult(
    val profile: RawTuningProfileInfo,
    val configuration: RawTuningConfiguration,
    val hasMissingNoiseProfiles: Boolean,
)

class RawTuningProfileManager(context: Context) {
    private val appContext = context.applicationContext

    private val customDir: File
        get() = File(appContext.filesDir, CUSTOM_RAW_TUNING_DIR).apply { mkdirs() }

    private val indexFile: File
        get() = File(appContext.filesDir, CUSTOM_RAW_TUNING_INDEX)

    fun getAvailableProfiles(): List<RawTuningProfileInfo> = synchronized(indexLock) {
        buildList {
            addAll(BUILT_IN_PROFILES)
            addAll(readCustomProfilesLocked())
        }
    }

    internal fun importProfile(
        uri: Uri,
        availableNoiseProfileIds: Set<String>,
    ): RawTuningProfileImportResult {
        val rawText = readUtf8WithinLimit(uri)
        val configuration = RawTuningConfiguration.parse(rawText)
        val requestedNoiseProfileIds = listOf(configuration.settingsForLens(null).rawNoiseProfileId) +
            configuration.lenses.values.mapNotNull { it.rawNoiseProfileId }
        val hasMissingProfiles = requestedNoiseProfileIds.any { it !in availableNoiseProfileIds }

        val id = "$CUSTOM_ID_PREFIX${UUID.randomUUID()}"
        val fileName = "$id.jsonc"
        val displayName = resolveDefaultDisplayName(uri)
        val targetFile = File(customDir, fileName)

        try {
            FileOutputStream(targetFile).bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(rawText)
            }
            synchronized(indexLock) {
                val entries = readIndexArrayLocked()
                entries.put(
                    JSONObject().apply {
                        put("id", id)
                        put("name", displayName)
                        put("fileName", fileName)
                    },
                )
                writeIndexArrayLocked(entries)
            }
            val profile = RawTuningProfileInfo(
                id = id,
                name = displayName,
                isBuiltIn = false,
                filePath = targetFile.absolutePath,
            )
            PLog.d(TAG, "RAW tuning profile imported: $id ($displayName)")
            return RawTuningProfileImportResult(
                profile = profile,
                configuration = configuration,
                hasMissingNoiseProfiles = hasMissingProfiles,
            )
        } catch (error: Exception) {
            targetFile.delete()
            throw error
        }
    }

    internal fun loadConfiguration(profileId: String): RawTuningConfiguration? {
        if (profileId == DEFAULT_PROFILE_ID) {
            return RawTuningConfiguration.empty
        }
        val builtInProfile = BUILT_IN_PROFILES.firstOrNull { it.id == profileId }
        if (builtInProfile != null) {
            val assetPath = builtInProfile.filePath ?: return null
            return runCatching {
                appContext.assets.open(assetPath).use(RawTuningConfiguration::read)
            }.onFailure { error ->
                PLog.w(TAG, "Failed to load built-in RAW tuning profile $profileId", error)
            }.getOrNull()
        }
        val profile = getAvailableProfiles().firstOrNull { it.id == profileId && !it.isBuiltIn }
            ?: return null
        val file = profile.filePath?.let(::File)?.takeIf(File::isFile) ?: return null
        return runCatching {
            file.inputStream().use(RawTuningConfiguration::read)
        }.onFailure { error ->
            PLog.w(TAG, "Failed to load RAW tuning profile $profileId", error)
        }.getOrNull()
    }

    internal fun buildExportJson(
        profileId: String,
        activeProfileId: String,
        activeConfiguration: RawTuningConfiguration,
    ): String? = when (profileId) {
        activeProfileId -> activeConfiguration.toExportJson()
        DEFAULT_PROFILE_ID -> RawTuningConfiguration.bundled.toExportJson()
        else -> loadConfiguration(profileId)?.toExportJson()
    }

    fun renameProfile(profileId: String, newName: String): Boolean {
        val trimmed = newName.trim()
        if (isBuiltInProfileId(profileId) || trimmed.isEmpty()) return false
        return synchronized(indexLock) {
            runCatching {
                val entries = readIndexArrayLocked()
                var updated = false
                for (index in 0 until entries.length()) {
                    val item = entries.getJSONObject(index)
                    if (item.optString("id") == profileId) {
                        item.put("name", trimmed)
                        updated = true
                        break
                    }
                }
                if (updated) {
                    writeIndexArrayLocked(entries)
                    PLog.d(TAG, "RAW tuning profile renamed: $profileId -> $trimmed")
                }
                updated
            }.onFailure { error ->
                PLog.e(TAG, "Failed to rename RAW tuning profile: $profileId", error)
            }.getOrDefault(false)
        }
    }

    fun deleteProfile(profileId: String): Boolean {
        if (isBuiltInProfileId(profileId)) return false
        return synchronized(indexLock) {
            runCatching {
                val entries = readIndexArrayLocked()
                val updated = JSONArray()
                var removedFileName: String? = null
                for (index in 0 until entries.length()) {
                    val item = entries.getJSONObject(index)
                    if (item.optString("id") == profileId) {
                        removedFileName = item.optString("fileName").takeIf(String::isNotBlank)
                    } else {
                        updated.put(item)
                    }
                }
                val fileName = removedFileName ?: return@runCatching false
                writeIndexArrayLocked(updated)
                File(customDir, fileName).delete()
                PLog.d(TAG, "RAW tuning profile deleted: $profileId")
                true
            }.onFailure { error ->
                PLog.e(TAG, "Failed to delete RAW tuning profile: $profileId", error)
            }.getOrDefault(false)
        }
    }

    private fun readCustomProfilesLocked(): List<RawTuningProfileInfo> {
        val entries = readIndexArrayLocked()
        val result = ArrayList<RawTuningProfileInfo>(entries.length())
        for (index in 0 until entries.length()) {
            val item = entries.optJSONObject(index) ?: continue
            val id = item.optString("id").takeIf(String::isNotBlank) ?: continue
            if (isBuiltInProfileId(id)) continue
            val fileName = item.optString("fileName").takeIf(String::isNotBlank) ?: continue
            val file = File(customDir, fileName)
            if (!file.isFile) continue
            val name = item.optString("name").trim().ifEmpty {
                fileName.removeSuffix(".jsonc").removeSuffix(".json")
            }
            result.add(
                RawTuningProfileInfo(
                    id = id,
                    name = name,
                    isBuiltIn = false,
                    filePath = file.absolutePath,
                ),
            )
        }
        return result
    }

    private fun readIndexArrayLocked(): JSONArray {
        val file = indexFile
        if (!file.isFile) return JSONArray()
        return runCatching {
            JSONArray(file.readText(Charsets.UTF_8))
        }.onFailure { error ->
            PLog.w(TAG, "Failed to read custom RAW tuning index", error)
        }.getOrDefault(JSONArray())
    }

    private fun writeIndexArrayLocked(entries: JSONArray) {
        val file = indexFile
        file.parentFile?.mkdirs()
        val temp = File.createTempFile(file.name, ".tmp", file.parentFile)
        try {
            temp.writeText(entries.toString(), Charsets.UTF_8)
            runCatching {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.recoverCatching {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.getOrThrow()
        } finally {
            temp.delete()
        }
    }

    private fun readUtf8WithinLimit(uri: Uri): String {
        val inputStream = if (uri.scheme == "file") {
            val path = requireNotNull(uri.path) { "Missing file path for URI: $uri" }
            FileInputStream(path)
        } else {
            requireNotNull(appContext.contentResolver.openInputStream(uri)) {
                "Cannot open input stream for URI: $uri"
            }
        }
        return inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_FILE_BYTES) { "RAW tuning file is too large" }
                output.write(buffer, 0, count)
            }
            output.toString(Charsets.UTF_8.name())
        }
    }

    private fun resolveDefaultDisplayName(uri: Uri): String {
        val rawName = CustomImportManager.resolveDisplayFileName(appContext, uri)
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        val stripped = stripTuningExtension(rawName).trim()
        return stripped.ifEmpty { "raw_tuning_${System.currentTimeMillis()}" }
    }

    private fun stripTuningExtension(fileName: String): String {
        val lower = fileName.lowercase(Locale.US)
        return when {
            lower.endsWith(".jsonc") -> fileName.dropLast(6)
            lower.endsWith(".json") -> fileName.dropLast(5)
            else -> fileName.substringBeforeLast('.', fileName)
        }
    }

    companion object {
        private const val TAG = "RawTuningProfileManager"
        private const val CUSTOM_ID_PREFIX = "custom_raw_tuning_"
        private const val MAX_FILE_BYTES = 1024 * 1024
        const val DEFAULT_PROFILE_ID = "builtin_default"
        const val CLEAN_DENOISE_PROFILE_ID = "builtin_clean_denoise"
        private const val CLEAN_DENOISE_ASSET_PATH = "raw_tuning_clean_denoise.jsonc"
        const val CUSTOM_RAW_TUNING_DIR = "custom_raw_tunings"
        const val CUSTOM_RAW_TUNING_INDEX = "custom_raw_tunings.json"

        private val indexLock = Any()

        val BUILT_IN_DEFAULT_PROFILE = RawTuningProfileInfo(
            id = DEFAULT_PROFILE_ID,
            name = "",
            isBuiltIn = true,
            filePath = null,
            nameResId = R.string.settings_raw_tuning_default_name,
        )

        val BUILT_IN_CLEAN_DENOISE_PROFILE = RawTuningProfileInfo(
            id = CLEAN_DENOISE_PROFILE_ID,
            name = "",
            isBuiltIn = true,
            filePath = CLEAN_DENOISE_ASSET_PATH,
            nameResId = R.string.settings_raw_tuning_clean_denoise_name,
        )

        val BUILT_IN_PROFILES = listOf(
            BUILT_IN_DEFAULT_PROFILE,
            BUILT_IN_CLEAN_DENOISE_PROFILE,
        )

        private val BUILT_IN_PROFILE_IDS = BUILT_IN_PROFILES.mapTo(HashSet()) { it.id }

        fun isBuiltInProfileId(profileId: String): Boolean = profileId in BUILT_IN_PROFILE_IDS

        fun suggestedExportFileName(profile: RawTuningProfileInfo): String {
            if (profile.isBuiltIn) {
                return when (profile.id) {
                    DEFAULT_PROFILE_ID -> "photon-raw-tuning-natural-detail.jsonc"
                    CLEAN_DENOISE_PROFILE_ID -> "photon-raw-tuning-clean-denoise.jsonc"
                    else -> "photon-raw-tuning-${profile.id}.jsonc"
                }
            }
            val sanitized = profile.name
                .trim()
                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "photon-raw-tuning" }
            return if (sanitized.lowercase(Locale.US).endsWith(".jsonc")) {
                sanitized
            } else {
                "$sanitized.jsonc"
            }
        }
    }
}
