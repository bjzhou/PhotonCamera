package com.hinnka.mycamera.camera

import android.hardware.camera2.params.SessionConfiguration
import org.json.JSONArray
import org.json.JSONObject

/**
 * User-defined Camera2 session operating mode (Session ID) rule.
 *
 * A null [lensId] applies to every lens in [target]. Specific lens rules take
 * precedence over global rules so a lens can override or reset (0) a global value.
 */
data class CustomSessionModeRule(
    val target: CustomSessionModeTarget,
    val sessionMode: Int,
    val lensId: String? = null,
) {
    fun normalized(): CustomSessionModeRule = copy(
        lensId = lensId?.trim()?.takeIf { it.isNotEmpty() },
    )

    fun sameScope(target: CustomSessionModeTarget, lensId: String?): Boolean =
        this.target == target && this.lensId == lensId?.trim()?.takeIf { it.isNotEmpty() }

    fun sameScope(other: CustomSessionModeRule): Boolean = sameScope(other.target, other.lensId)

    internal fun toJsonObject(): JSONObject {
        val normalized = normalized()
        return JSONObject().apply {
            put(KEY_TARGET, normalized.target.name)
            put(KEY_SESSION_MODE, normalized.sessionMode)
            normalized.lensId?.let { put(KEY_LENS_ID, it) }
        }
    }

    companion object {
        const val SESSION_MODE_REGULAR = SessionConfiguration.SESSION_REGULAR
        const val VENDOR_SESSION_MODE_START = 0x8000

        private const val KEY_TARGET = "target"
        private const val KEY_SESSION_MODE = "session_mode"
        private const val KEY_LENS_ID = "lens_id"

        fun isValidSessionMode(mode: Int): Boolean =
            mode == SESSION_MODE_REGULAR || mode >= VENDOR_SESSION_MODE_START

        /**
         * Parses a decimal (e.g. "61456", "0") or hexadecimal (e.g. "0xF010") session ID.
         * Returns null if malformed or outside the valid Camera2 operating mode range.
         */
        fun parseSessionMode(raw: String): Int? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val parsed = if (trimmed.startsWith("0x", ignoreCase = true)) {
                val hex = trimmed.substring(2)
                if (hex.isEmpty() || hex.startsWith("-") || hex.startsWith("+")) return null
                hex.toIntOrNull(16)
            } else {
                trimmed.toIntOrNull(10)
            } ?: return null
            return parsed.takeIf(::isValidSessionMode)
        }

        fun formatHex(mode: Int): String = "0x${mode.toString(16).uppercase()}"

        fun formatDisplay(mode: Int): String = "$mode (${formatHex(mode)})"

        internal fun fromJsonObject(json: JSONObject): CustomSessionModeRule? {
            if (!json.has(KEY_SESSION_MODE)) return null
            val target = runCatching {
                CustomSessionModeTarget.valueOf(json.optString(KEY_TARGET))
            }.getOrNull() ?: return null
            val rawValue = json.opt(KEY_SESSION_MODE)
            val mode = when (rawValue) {
                is Int -> rawValue
                is Long -> rawValue.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
                is Number -> rawValue.toDouble().takeIf { it == it.toInt().toDouble() }?.toInt()
                else -> null
            } ?: return null
            if (!isValidSessionMode(mode)) return null
            val lensId = json.optString(KEY_LENS_ID)
                .trim()
                .takeIf {
                    json.has(KEY_LENS_ID) &&
                        !json.isNull(KEY_LENS_ID) &&
                        it.isNotEmpty()
                }
            return CustomSessionModeRule(
                target = target,
                sessionMode = mode,
                lensId = lensId,
            )
        }
    }
}

data class CustomSessionModeSettings(
    val rules: List<CustomSessionModeRule> = emptyList(),
) {
    val isEnabled: Boolean
        get() = rules.isNotEmpty()

    /**
     * Resolves the configured session ID for [target] and [cameraId].
     * Priority: exact [cameraId] match > [fallbackCameraId] (base camera for virtual ISZ lens) > global rule.
     */
    fun resolveSessionMode(
        target: CustomSessionModeTarget,
        cameraId: String,
        fallbackCameraId: String? = null,
    ): Int? {
        if (rules.isEmpty()) return null
        val normalizedCameraId = cameraId.trim().takeIf { it.isNotEmpty() }
        val normalizedFallbackId = fallbackCameraId?.trim()?.takeIf { it.isNotEmpty() && it != normalizedCameraId }
        if (normalizedCameraId != null) {
            rules.firstOrNull { it.target == target && it.lensId == normalizedCameraId }
                ?.let { return it.sessionMode }
        }
        if (normalizedFallbackId != null) {
            rules.firstOrNull { it.target == target && it.lensId == normalizedFallbackId }
                ?.let { return it.sessionMode }
        }
        return rules.firstOrNull { it.target == target && it.lensId == null }?.sessionMode
    }

    fun upsert(
        rule: CustomSessionModeRule,
        replacing: CustomSessionModeRule? = null,
    ): CustomSessionModeSettings {
        val normalized = rule.normalized()
        if (!CustomSessionModeRule.isValidSessionMode(normalized.sessionMode)) return this
        val normalizedReplacing = replacing?.normalized()
        val updated = rules.filterNot { existing ->
            existing.sameScope(normalized) ||
                (normalizedReplacing != null && existing.sameScope(normalizedReplacing))
        } + normalized
        return CustomSessionModeSettings(
            updated.sortedWith(
                compareBy<CustomSessionModeRule> { it.target.ordinal }
                    .thenBy { it.lensId != null }
                    .thenBy { it.lensId.orEmpty() }
            )
        )
    }

    fun remove(target: CustomSessionModeTarget, lensId: String?): CustomSessionModeSettings {
        return CustomSessionModeSettings(
            rules.filterNot { it.sameScope(target, lensId) }
        )
    }

    fun serialize(): String {
        return JSONArray().apply {
            rules.forEach { put(it.toJsonObject()) }
        }.toString()
    }

    companion object {
        val Empty = CustomSessionModeSettings()

        fun deserialize(value: String?): CustomSessionModeSettings {
            if (value.isNullOrBlank()) return Empty
            val array = runCatching { JSONArray(value) }.getOrNull() ?: return Empty
            val parsed = buildList<CustomSessionModeRule> {
                for (index in 0 until array.length()) {
                    val rule = array.optJSONObject(index)?.let(CustomSessionModeRule::fromJsonObject)
                        ?: continue
                    if (none { it.sameScope(rule) }) add(rule)
                }
            }
            return CustomSessionModeSettings(parsed)
        }
    }
}

enum class CustomSessionModeTarget {
    PHOTO,
    PROFESSIONAL,
    VIDEO,
}

data class CustomSessionModeFallback(
    val target: CustomSessionModeTarget,
    val sessionMode: Int,
    val cameraId: String,
)
