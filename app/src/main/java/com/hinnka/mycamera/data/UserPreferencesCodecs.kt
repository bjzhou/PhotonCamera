package com.hinnka.mycamera.data

import android.util.Size
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hinnka.mycamera.MyCameraApplication
import com.hinnka.mycamera.R
import com.hinnka.mycamera.camera.AspectRatio
import com.hinnka.mycamera.color.TransferCurve
import com.hinnka.mycamera.lut.withDefaultBuiltInLutCategoryOrder
import com.hinnka.mycamera.model.CameraPreset
import com.hinnka.mycamera.raw.SpectralFilmTuning
import org.json.JSONArray
import org.json.JSONObject

// UserPreferences 字段的解析 / 序列化函数，Repository 的写入方法与 UserPreferences 的读取共用。

// 使用数组保存首次加入顺序，避免依赖 JSON 对象键的顺序。
internal fun parseFrequentLutUsage(value: String?): Map<String, Long>? {
    if (value == null) return null
    val entries = JSONArray(value)
    return buildMap {
        for (index in 0 until entries.length()) {
            val entry = entries.getJSONObject(index)
            put(entry.getString("id"), entry.getLong("count"))
        }
    }
}

internal fun serializeFrequentLutUsage(usage: Map<String, Long>): String = JSONArray().apply {
    usage.forEach { (id, count) ->
        put(JSONObject().put("id", id).put("count", count))
    }
}.toString()

/**
 * 解析摄像头方向偏移字符串
 * 格式：cameraId1:offset1,cameraId2:offset2
 */
internal fun parseCameraOrientationOffsets(value: String?): Map<String, Int> {
    if (value.isNullOrEmpty()) return emptyMap()
    return value.split(",")
        .mapNotNull { entry ->
            val separatorIndex = entry.lastIndexOf(":")
            if (separatorIndex <= 0 || separatorIndex == entry.lastIndex) return@mapNotNull null
            val cameraId = entry.substring(0, separatorIndex)
            val offset = entry.substring(separatorIndex + 1).toIntOrNull()
            if (offset != null && offset in listOf(0, 90, 180, 270)) {
                cameraId to offset
            } else null
        }
        .toMap()
}

/**
 * 序列化摄像头方向偏移为字符串
 */
internal fun serializeCameraOrientationOffsets(offsets: Map<String, Int>): String {
    return offsets.entries
        .filter { it.value in listOf(0, 90, 180, 270) }
        .joinToString(",") { "${it.key}:${it.value}" }
}

/**
 * 解析按镜头存储的分辨率覆盖表
 * 格式：cameraId1:1280x960,cameraId2:4096x3072
 */
internal fun parseCameraResolutionMap(value: String?): Map<String, Size> {
    if (value.isNullOrEmpty()) return emptyMap()
    return value.split(",")
        .mapNotNull { entry ->
            val separatorIndex = entry.lastIndexOf(":")
            if (separatorIndex <= 0 || separatorIndex == entry.lastIndex) return@mapNotNull null
            val cameraId = entry.substring(0, separatorIndex)
            val dimensions = entry.substring(separatorIndex + 1).split("x")
            if (dimensions.size != 2) return@mapNotNull null
            val width = dimensions[0].toIntOrNull() ?: return@mapNotNull null
            val height = dimensions[1].toIntOrNull() ?: return@mapNotNull null
            if (width > 0 && height > 0) cameraId to Size(width, height) else null
        }
        .toMap()
}

internal fun serializeCameraResolutionMap(resolutions: Map<String, Size>): String {
    return resolutions.entries
        .filter { it.key.isNotEmpty() && it.value.width > 0 && it.value.height > 0 }
        .joinToString(",") { "${it.key}:${it.value.width}x${it.value.height}" }
}

internal fun parseMapString(value: String?): Map<String, String> {
    if (value.isNullOrEmpty()) return emptyMap()
    return value.split(",")
        .mapNotNull { entry ->
            val separatorIndex = entry.lastIndexOf(":")
            if (separatorIndex <= 0 || separatorIndex == entry.lastIndex) return@mapNotNull null
            entry.substring(0, separatorIndex) to entry.substring(separatorIndex + 1)
        }
        .toMap()
}

internal fun serializeMapString(map: Map<String, String>): String {
    return map.entries.joinToString(",") { "${it.key}:${it.value}" }
}

internal fun parseNullableStringMap(value: String?): Map<String, String?> {
    if (value.isNullOrEmpty()) return emptyMap()
    return runCatching {
        val root = JSONObject(value)
        buildMap {
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key.isBlank()) continue
                val rawValue = if (root.isNull(key)) null else root.optString(key)
                put(key, rawValue?.takeIf { it.isNotBlank() })
            }
        }
    }.map { CameraPreset.normalizeRawDcpIdsByLens(it) }.getOrDefault(emptyMap())
}

internal fun serializeNullableStringMap(map: Map<String, String?>): String {
    val root = JSONObject()
    CameraPreset.normalizeRawDcpIdsByLens(map).forEach { (key, value) ->
        root.put(key, value ?: JSONObject.NULL)
    }
    return root.toString()
}

internal fun parseMapFloat(value: String?): Map<String, Float> {
    if (value.isNullOrEmpty()) return emptyMap()
    return value.split(",")
        .mapNotNull { entry ->
            val separatorIndex = entry.lastIndexOf(":")
            if (separatorIndex <= 0 || separatorIndex == entry.lastIndex) return@mapNotNull null
            val key = entry.substring(0, separatorIndex)
            val floatValue = entry.substring(separatorIndex + 1).toFloatOrNull()
            if (floatValue != null) key to floatValue else null
        }
        .toMap()
}

internal fun serializeMapFloat(map: Map<String, Float>): String {
    return map.entries.joinToString(",") { "${it.key}:${it.value}" }
}

internal fun parseSpectralFilmTunings(value: String?): Map<String, SpectralFilmTuning> {
    if (value.isNullOrEmpty()) return emptyMap()
    val stocks = runCatching { JSONObject(value) }.getOrNull() ?: return emptyMap()
    return buildMap {
        for (stock in stocks.keys()) {
            val parameters = stocks.optJSONObject(stock)?.optString("parameters")?.takeIf { it.isNotEmpty() }
            val tuning = SpectralFilmTuning.decodeParameters(parameters)
            if (tuning != SpectralFilmTuning.DEFAULT) put(stock, tuning)
        }
    }
}

internal fun serializeSpectralFilmTunings(map: Map<String, SpectralFilmTuning>): String = JSONObject().apply {
    map.forEach { (stock, tuning) ->
        val parameters = tuning.encodeParameters() ?: return@forEach
        put(stock, JSONObject().put("parameters", parameters))
    }
}.toString()

internal fun parseLensIds(value: String?): List<String> {
    if (value.isNullOrBlank()) return emptyList()
    return value.split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}

internal fun parseLogicalCameraBindingWhitelist(value: String?): List<String> {
    if (value.isNullOrBlank()) return emptyList()
    return normalizeLogicalCameraBindingWhitelist(value.split(","))
}

internal fun normalizeLogicalCameraBindingWhitelist(values: Iterable<String>): List<String> {
    val normalizedBindings = mutableListOf<Pair<String, String>>()
    values.forEach { value ->
        val parts = value.trim().split("/", limit = 2)
        if (parts.size != 2) return@forEach

        val logicalCameraId = parts[0].trim()
        val physicalCameraId = parts[1].trim()
        if (logicalCameraId.isEmpty() || physicalCameraId.isEmpty()) {
            return@forEach
        }

        val existingIndex = normalizedBindings.indexOfFirst { it.second == physicalCameraId }
        if (existingIndex >= 0) {
            normalizedBindings.removeAt(existingIndex)
        }
        normalizedBindings.add(logicalCameraId to physicalCameraId)
    }
    return normalizedBindings.map { (logicalCameraId, physicalCameraId) ->
        "$logicalCameraId/$physicalCameraId"
    }
}

internal fun parseRawLuts(preferences: Preferences): Map<String, String> {
    val result = mutableMapOf<String, String>()
    TransferCurve.entries.forEach { entry ->
        val default = when (entry) {
            TransferCurve.FLOG2 -> "PROVIA.plut"
            TransferCurve.SRGB -> "none"
            TransferCurve.LINEAR -> "none"
            else -> "sRGB.plut"
        }
        val value = preferences[stringPreferencesKey("${entry.name}_raw_lut")] ?: default
        result[entry.name] = value
    }
    return result
}

internal fun parseCustomAspectRatios(value: String?): List<AspectRatio> {
    if (value.isNullOrBlank()) {
        return emptyList()
    }
    return AspectRatio.sanitizeCustomRatios(
        value.split(",")
            .mapNotNull { name -> AspectRatio.valueOfOrNull(name) }
    )
}

internal fun parseTopSheetAspectRatios(
    value: String?,
    availableAspectRatios: List<AspectRatio>
): List<AspectRatio> {
    if (value.isNullOrBlank()) {
        return AspectRatio.defaultTopSheetRatios
    }
    val availableByName = availableAspectRatios.associateBy { it.name }
    val ratios = value.split(",")
        .mapNotNull { name ->
            availableByName[name] ?: AspectRatio.valueOfOrNull(name)
        }
    return AspectRatio.sanitizeTopSheetRatios(ratios)
}

internal fun readCategoryOrder(preferences: Preferences): List<String> {
    val array = preferences[PreferenceKeys.CATEGORY_ORDER_JSON]?.let { JSONArray(it) }
    val legacyBuiltInLabel = MyCameraApplication.instance.getString(R.string.built_in)
    val order = if (array != null) {
        (0 until array.length()).mapNotNull { array.opt(it) as? String }
    } else {
        preferences[PreferenceKeys.CATEGORY_ORDER]?.split(",").orEmpty()
    }
    val isLegacyOrder = array == null ||
        (0 until array.length()).any { array.optJSONObject(it)?.optString("type") == "built_in" }
    return withDefaultBuiltInLutCategoryOrder(
        order.filter { it.isNotBlank() && it != legacyBuiltInLabel }.distinct(),
        isLegacyOrder = isLegacyOrder,
    )
}

internal fun serializeCategoryOrder(order: List<String>): String =
    JSONArray(order.filter { it.isNotBlank() }.distinct()).toString()
