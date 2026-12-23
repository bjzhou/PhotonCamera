package com.hinnka.mycamera.data

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.hinnka.mycamera.processor.PhotonImagingProfile
import com.hinnka.mycamera.processor.PhotonSensorSizeGroup
import com.hinnka.mycamera.raw.MgcFullResolutionDenoise
import kotlin.math.abs
import kotlin.math.roundToInt

/** Target RAW luma denoise curve scope inside `imaging.denoise`. */
internal enum class LumaDenoiseScope(val jsonKey: String) {
    RAW_MAX("raw_max"),
    SINGLE_FRAME("single_frame"),
}

/**
 * Editable 5-level luma denoise strength curve across the three canonical SNR nodes (5 / 20 / 40).
 */
internal data class LumaDenoiseStrengthCurve(
    val snr5: List<Float>,
    val snr20: List<Float>,
    val snr40: List<Float>,
) {
    init {
        require(snr5.size == RawLumaDenoiseCurve.LEVEL_COUNT)
        require(snr20.size == RawLumaDenoiseCurve.LEVEL_COUNT)
        require(snr40.size == RawLumaDenoiseCurve.LEVEL_COUNT)
    }

    fun levelsFor(snr: Int): List<Float> = when (snr) {
        5 -> snr5
        20 -> snr20
        40 -> snr40
        else -> error("Unsupported luma denoise SNR node: $snr")
    }

    fun withLevel(snr: Int, levelIndex: Int, value: Float): LumaDenoiseStrengthCurve {
        require(levelIndex in 0 until RawLumaDenoiseCurve.LEVEL_COUNT)
        val clamped = RawLumaDenoiseCurve.quantize(value)
        val updated = levelsFor(snr).toMutableList().apply { this[levelIndex] = clamped }
        return withSnrLevels(snr, updated)
    }

    fun withSnrLevels(snr: Int, levels: List<Float>): LumaDenoiseStrengthCurve {
        require(levels.size == RawLumaDenoiseCurve.LEVEL_COUNT)
        val copy = levels.map { RawLumaDenoiseCurve.clamp(it) }
        return when (snr) {
            5 -> copy(snr5 = copy)
            20 -> copy(snr20 = copy)
            40 -> copy(snr40 = copy)
            else -> error("Unsupported luma denoise SNR node: $snr")
        }
    }

    fun matches(other: LumaDenoiseStrengthCurve, tolerance: Float = 1e-3f): Boolean =
        RawLumaDenoiseCurve.SNR_NODES.all { snr ->
            levelsMatch(levelsFor(snr), other.levelsFor(snr), tolerance)
        }

    fun matchesSnr(snr: Int, other: LumaDenoiseStrengthCurve, tolerance: Float = 1e-3f): Boolean =
        levelsMatch(levelsFor(snr), other.levelsFor(snr), tolerance)

    private fun levelsMatch(a: List<Float>, b: List<Float>, tolerance: Float): Boolean =
        a.size == b.size && a.indices.all { abs(a[it] - b[it]) <= tolerance }
}

internal object RawLumaDenoiseCurve {
    val SNR_NODES = listOf(5, 20, 40)
    const val LEVEL_COUNT = 5
    val STRENGTH_RANGE: ClosedFloatingPointRange<Float> = 0f..2f

    private val compactGson = Gson()

    fun clamp(value: Float): Float =
        if (value.isFinite()) value.coerceIn(STRENGTH_RANGE.start, STRENGTH_RANGE.endInclusive) else 0f

    fun quantize(value: Float): Float =
        ((clamp(value) * 100f).roundToInt() / 100f).coerceIn(STRENGTH_RANGE.start, STRENGTH_RANGE.endInclusive)

    /** Picks the SNR node (5, 20, or 40) closest to [snr], defaulting to 20 when unknown. */
    fun nearestSnrNode(snr: Float?): Int {
        val valid = snr?.takeIf { it.isFinite() && it >= 0f } ?: return 20
        return when {
            valid <= 12.5f -> 5
            valid <= 30f -> 20
            else -> 40
        }
    }

    fun fromProfile(
        profile: PhotonImagingProfile,
        scope: LumaDenoiseScope,
    ): LumaDenoiseStrengthCurve {
        val points = when (scope) {
            LumaDenoiseScope.RAW_MAX -> profile.denoise.rawMax.luma
            LumaDenoiseScope.SINGLE_FRAME -> profile.denoise.singleFrame.luma
        }
        fun sample(snr: Int): List<Float> =
            MgcFullResolutionDenoise.interpolateTuning(snr.toFloat(), points).strength.map(::clamp)
        return LumaDenoiseStrengthCurve(
            snr5 = sample(5),
            snr20 = sample(20),
            snr40 = sample(40),
        )
    }

    /**
     * Patches the user's `common.imaging` JSON override for [scope].
     *
     * Any SNR node whose 5-level strength array matches [defaultCurve] is stripped so resetting
     * back to defaults clears the override cleanly without leaving spurious diffs.
     */
    fun patchCommonImagingOverride(
        currentOverrideJson: String?,
        scope: LumaDenoiseScope,
        updatedCurve: LumaDenoiseStrengthCurve,
        defaultCurve: LumaDenoiseStrengthCurve,
    ): String? {
        val root = currentOverrideJson?.takeIf(String::isNotBlank)?.let {
            runCatching { JsonParser.parseString(it).asJsonObject.deepCopy() }.getOrNull()
        } ?: JsonObject()

        val denoise = root.getAsJsonObject("denoise")
        val scopeObj = denoise?.getAsJsonObject(scope.jsonKey)
        if (scope == LumaDenoiseScope.RAW_MAX && scopeObj != null) {
            scopeObj.remove("spatial_luma")
            val legacy = scopeObj.remove("sabre_luma")
            if (legacy != null && !scopeObj.has("luma")) {
                scopeObj.add("luma", legacy)
            }
        }

        for (snr in SNR_NODES) {
            val key = snr.toString()
            if (updatedCurve.matchesSnr(snr, defaultCurve)) {
                val luma = root.getAsJsonObject("denoise")
                    ?.getAsJsonObject(scope.jsonKey)
                    ?.getAsJsonObject("luma")
                val row = luma?.getAsJsonObject(key)
                row?.remove("strength")
                if (row != null && row.size() == 0) luma.remove(key)
            } else {
                val denoiseNode = root.getOrCreateObject("denoise")
                val scopeNode = denoiseNode.getOrCreateObject(scope.jsonKey)
                val lumaNode = scopeNode.getOrCreateObject("luma")
                val rowNode = lumaNode.getOrCreateObject(key)
                rowNode.add("strength", floatArrayJson(updatedCurve.levelsFor(snr)))
            }
        }

        pruneEmpty(root, scope)
        return if (root.size() == 0) null else compactGson.toJson(root)
    }

    /**
     * Patches a photo's `photonRawImagingTuning` JSON snapshot (creating one from bundled defaults
     * when the photo had no prior snapshot) with the updated 5/20/40 luma strength curve.
     */
    fun patchPhotoImagingSnapshot(
        currentSnapshotJson: String?,
        sensorSizeGroup: PhotonSensorSizeGroup?,
        scope: LumaDenoiseScope,
        updatedCurve: LumaDenoiseStrengthCurve,
    ): String {
        val baseJson = currentSnapshotJson?.takeIf(String::isNotBlank)
            ?: RawTuningConfiguration.bundled.imagingForLens(null, sensorSizeGroup).json
        val root = runCatching { JsonParser.parseString(baseJson).asJsonObject.deepCopy() }
            .getOrElse {
                JsonParser.parseString(
                    RawTuningConfiguration.bundled.imagingForLens(null, sensorSizeGroup).json,
                ).asJsonObject.deepCopy()
            }

        val denoiseNode = root.getOrCreateObject("denoise")
        val scopeNode = denoiseNode.getOrCreateObject(scope.jsonKey)
        if (scope == LumaDenoiseScope.RAW_MAX) {
            scopeNode.remove("spatial_luma")
            val legacy = scopeNode.remove("sabre_luma")
            if (legacy != null && !scopeNode.has("luma")) {
                scopeNode.add("luma", legacy)
            }
        }
        val lumaNode = scopeNode.getOrCreateObject("luma")
        for (snr in SNR_NODES) {
            val rowNode = lumaNode.getOrCreateObject(snr.toString())
            rowNode.add("strength", floatArrayJson(updatedCurve.levelsFor(snr)))
        }
        val serialized = compactGson.toJson(root)
        // Validate via the canonical codec to guarantee downstream RAW render compatibility.
        RawTuningImagingCodec.parse(serialized)
        return serialized
    }

    private fun JsonObject.getOrCreateObject(key: String): JsonObject {
        val existing = get(key) as? JsonObject
        if (existing != null) return existing
        return JsonObject().also { add(key, it) }
    }

    private fun floatArrayJson(values: List<Float>): JsonArray = JsonArray().apply {
        values.forEach { add(clamp(it)) }
    }

    private fun pruneEmpty(root: JsonObject, scope: LumaDenoiseScope) {
        val denoise = root.getAsJsonObject("denoise") ?: return
        val scopeNode = denoise.getAsJsonObject(scope.jsonKey)
        val lumaNode = scopeNode?.getAsJsonObject("luma")
        if (lumaNode != null && lumaNode.size() == 0) {
            scopeNode.remove("luma")
        }
        if (scopeNode != null && scopeNode.size() == 0) {
            denoise.remove(scope.jsonKey)
        }
        if (denoise.size() == 0) {
            root.remove("denoise")
        }
    }
}
