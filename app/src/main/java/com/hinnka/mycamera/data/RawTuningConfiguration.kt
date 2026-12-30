package com.hinnka.mycamera.data

import android.content.Context
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.hinnka.mycamera.camera.MultiFrameConfig
import com.hinnka.mycamera.processor.DenoiseStrength
import com.hinnka.mycamera.processor.PhotonImagingProfile
import com.hinnka.mycamera.processor.PhotonSensorSizeGroup
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.raw.RawOutputUpscaleMode
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.utils.PLog
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Missing values inherit from the common scope. Lens IDs are the app's exact camera IDs. */
internal data class RawTuningOverride(
    val rawNoiseProfileId: String? = null,
    val hdrPlusFrameCount: Int? = null,
    val rawMaxNoiseReduction: Float? = null,
    val rawMaxChromaNoiseReduction: Float? = null,
    val rawMaxSharpening: Float? = null,
    val ultraHighResolutionFrameCount: Int? = null,
    val ultraHighResolutionNoiseReduction: Float? = null,
    val ultraHighResolutionChromaNoiseReduction: Float? = null,
    val ultraHighResolutionSharpening: Float? = null,
    val rawOutputUpscaleMode: RawOutputUpscaleMode? = null,
    val rawMaxOutputScale: Float? = null,
    val imaging: String? = null,
    val rawAdaptiveExposureMode: RawAdaptiveExposureMode? = null,
)

internal data class RawTuningSettings(
    val rawNoiseProfileId: String,
    val hdrPlusFrameCount: Int,
    val rawMaxNoiseReduction: Float,
    val rawMaxChromaNoiseReduction: Float,
    val rawMaxSharpening: Float,
    val ultraHighResolutionFrameCount: Int,
    val ultraHighResolutionNoiseReduction: Float,
    val ultraHighResolutionChromaNoiseReduction: Float,
    val ultraHighResolutionSharpening: Float,
    val rawOutputUpscaleMode: RawOutputUpscaleMode,
    val requestedRawMaxOutputScale: Float,
    val rawAdaptiveExposureMode: RawAdaptiveExposureMode,
) {
    val rawMaxOutputScale: Float get() = rawOutputUpscaleMode.resolveOutputScale(requestedRawMaxOutputScale)
}

internal data class RawTuningImagingSnapshot(val profile: PhotonImagingProfile, val json: String)

internal class RawTuningConfiguration private constructor(
    val common: RawTuningOverride,
    val lenses: Map<String, RawTuningOverride>,
    private val document: RawTuningJsonc? = null,
) {
    private class ImagingCache {
        val snapshots = ConcurrentHashMap<Pair<String?, String?>, RawTuningImagingSnapshot>()
    }

    @Volatile
    private var cachedImaging: Pair<RawTuningConfiguration, ImagingCache>? = null

    private fun imagingCache(currentBundled: RawTuningConfiguration): ImagingCache {
        val cached = cachedImaging
        if (cached != null && cached.first === currentBundled) return cached.second
        return ImagingCache().also { cachedImaging = currentBundled to it }
    }

    fun settingsForLens(
        lensId: String?,
        sensorSizeGroup: PhotonSensorSizeGroup? = null,
    ): RawTuningSettings {
        val currentBundled = bundled
        val sensorSizeKey = sensorSizeGroup?.key?.takeIf { it != lensId }
        val values = listOfNotNull(
            lensId?.let(lenses::get),
            lensId?.let(currentBundled.lenses::get),
            sensorSizeKey?.let(lenses::get),
            sensorSizeKey?.let(currentBundled.lenses::get),
            common,
            currentBundled.common,
            fallback.common,
        )
        return RawTuningSettings(
            rawNoiseProfileId = values.firstNotNullOf { it.rawNoiseProfileId },
            hdrPlusFrameCount = values.firstNotNullOf { it.hdrPlusFrameCount },
            rawMaxNoiseReduction = values.firstNotNullOf { it.rawMaxNoiseReduction },
            rawMaxChromaNoiseReduction = values.firstNotNullOf { it.rawMaxChromaNoiseReduction },
            rawMaxSharpening = values.firstNotNullOf { it.rawMaxSharpening },
            ultraHighResolutionFrameCount = values.firstNotNullOf { it.ultraHighResolutionFrameCount },
            ultraHighResolutionNoiseReduction = values.firstNotNullOf { it.ultraHighResolutionNoiseReduction },
            ultraHighResolutionChromaNoiseReduction = values.firstNotNullOf { it.ultraHighResolutionChromaNoiseReduction },
            ultraHighResolutionSharpening = values.firstNotNullOf { it.ultraHighResolutionSharpening },
            rawOutputUpscaleMode = values.firstNotNullOf { it.rawOutputUpscaleMode },
            requestedRawMaxOutputScale = values.firstNotNullOf { it.rawMaxOutputScale },
            rawAdaptiveExposureMode = values.firstNotNullOf { it.rawAdaptiveExposureMode },
        )
    }

    val isEmpty: Boolean get() = common == RawTuningOverride() && lenses.isEmpty() && document == null

    internal fun hasSameEffectiveConfigurationAs(
        other: RawTuningConfiguration,
        adaptiveExposureModeOverride: RawAdaptiveExposureMode? = null,
    ): Boolean {
        val effectiveOverride = adaptiveExposureModeOverride?.takeUnless(RawAdaptiveExposureMode::usesQualcommAdrc)
        if (this === other && effectiveOverride == null) return true
        if (!hasSameEffectiveScope(other, lensId = null, sensorSizeGroup = null, adaptiveExposureModeOverride = effectiveOverride)) {
            return false
        }
        val sensorGroups = PhotonSensorSizeGroup.entries
        if (!sensorGroups.all { group ->
                hasSameEffectiveScope(other, lensId = null, sensorSizeGroup = group, adaptiveExposureModeOverride = effectiveOverride)
            }
        ) {
            return false
        }
        val sensorGroupKeys = sensorGroups.mapTo(HashSet()) { it.key }
        val lensKeys = buildSet {
            addAll(lenses.keys)
            addAll(other.lenses.keys)
            if (effectiveOverride != null) {
                addAll(bundled.lenses.keys)
            }
        } - sensorGroupKeys
        return lensKeys.all { lensId ->
            hasSameEffectiveScope(other, lensId = lensId, sensorSizeGroup = null, adaptiveExposureModeOverride = effectiveOverride) &&
                sensorGroups.all { group ->
                    hasSameEffectiveScope(other, lensId = lensId, sensorSizeGroup = group, adaptiveExposureModeOverride = effectiveOverride)
                }
        }
    }

    internal fun hasUniformEffectiveAdaptiveExposureMode(mode: RawAdaptiveExposureMode): Boolean {
        val target = mode.effectiveMode()
        if (settingsForLens(null).rawAdaptiveExposureMode.effectiveMode() != target) return false
        val sensorGroups = PhotonSensorSizeGroup.entries
        if (sensorGroups.any { settingsForLens(null, it).rawAdaptiveExposureMode.effectiveMode() != target }) {
            return false
        }
        val sensorGroupKeys = sensorGroups.mapTo(HashSet()) { it.key }
        val lensKeys = (lenses.keys + bundled.lenses.keys) - sensorGroupKeys
        return lensKeys.all { lensId ->
            settingsForLens(lensId, null).rawAdaptiveExposureMode.effectiveMode() == target &&
                sensorGroups.all { group ->
                    settingsForLens(lensId, group).rawAdaptiveExposureMode.effectiveMode() == target
                }
        }
    }

    private fun hasSameEffectiveScope(
        other: RawTuningConfiguration,
        lensId: String?,
        sensorSizeGroup: PhotonSensorSizeGroup?,
        adaptiveExposureModeOverride: RawAdaptiveExposureMode?,
    ): Boolean {
        val currentSettings = settingsForLens(lensId, sensorSizeGroup)
        val otherSettings = other.settingsForLens(lensId, sensorSizeGroup)
        val currentAdaptive = (adaptiveExposureModeOverride ?: currentSettings.rawAdaptiveExposureMode).effectiveMode()
        val otherAdaptive = otherSettings.rawAdaptiveExposureMode.effectiveMode()
        if (currentSettings.copy(rawAdaptiveExposureMode = currentAdaptive) !=
            otherSettings.copy(rawAdaptiveExposureMode = otherAdaptive)
        ) {
            return false
        }
        return imagingForLens(lensId, sensorSizeGroup).profile == other.imagingForLens(lensId, sensorSizeGroup).profile
    }

    fun imagingForLens(
        lensId: String?,
        sensorSizeGroup: PhotonSensorSizeGroup? = null,
    ): RawTuningImagingSnapshot {
        val currentBundled = bundled
        val activeSensorKey = sensorSizeGroup?.key?.takeIf { key ->
            key != lensId && (lenses[key]?.imaging != null || currentBundled.lenses[key]?.imaging != null)
        }
        val activeLensId = lensId?.takeIf { key ->
            lenses[key]?.imaging != null || currentBundled.lenses[key]?.imaging != null
        }
        val cache = imagingCache(currentBundled)
        return cache.snapshots.computeIfAbsent(activeLensId to activeSensorKey) { (id, sensorKey) ->
            resolveImaging(currentBundled, id, sensorKey)
        }
    }

    fun edit(lensId: String?, transform: (RawTuningOverride) -> RawTuningOverride): RawTuningConfiguration {
        if (lensId == null) {
            val updatedCommon = transform(common)
            return if (document == null && updatedCommon == RawTuningOverride() && lenses.isEmpty()) empty
            else RawTuningConfiguration(updatedCommon, lenses, document)
        }
        requireIdentifier(lensId)
        val scope = transform(lenses[lensId] ?: RawTuningOverride())
        val updatedLenses = if (scope == RawTuningOverride()) lenses - lensId else lenses + (lensId to scope)
        return if (document == null && common == RawTuningOverride() && updatedLenses.isEmpty()) empty
        else RawTuningConfiguration(common, updatedLenses, document)
    }

    internal fun remapLensIds(aliases: Map<String, String>): RawTuningConfiguration {
        val remapped = aliases.filter { (from, to) -> from != to && from in lenses }
        if (remapped.isEmpty()) return this
        val source = RawTuningJsonc.parse(toJson())
        // If both scopes exist, treat the compact scope as the more recent override.
        val collisions = remapped.filterValues { it in lenses }
        val renamed = source.renameKeys("lenses", remapped - collisions.keys, gson)
        if (collisions.isEmpty()) return parse(renamed.write(renamed.root, gson))

        val root = renamed.root.deepCopy()
        val scopes = requireNotNull(root.obj("lenses"))
        for ((from, to) in collisions) {
            val old = scopes.remove(from).asJsonObject
            val current = scopes.getAsJsonObject(to)
            mergeLensScope(old, current)
            scopes.add(to, old)
        }
        return parse(renamed.write(root, gson))
    }

    private fun mergeLensScope(destination: JsonObject, current: JsonObject) {
        for ((name, value) in current.entrySet()) {
            val previous = destination[name]
            if (previous is JsonObject && value is JsonObject) {
                mergeLensScope(previous, value)
            } else {
                destination.add(name, value.deepCopy())
            }
        }
    }

    fun toJson(): String {
        val root = document?.root?.deepCopy() ?: JsonObject()
        root.addProperty("format", FORMAT)
        if (readField { root.integer("version") }?.let { it > 0 } != true) {
            root.addProperty("version", VERSION)
        }

        val commonSource = readField { root.obj("common") }
        if (common != RawTuningOverride() || commonSource != null || document == null) {
            root.add("common", encodeScope(common, commonSource))
        }

        val lensSource = readField { root.obj("lenses") }
        if (lenses.isNotEmpty() || lensSource != null || document == null) {
            val output = JsonObject()
            for (id in (lensSource?.keySet().orEmpty() + lenses.keys).sorted()) {
                val source = readField { lensSource?.obj(id) }
                val override = lenses[id]
                val encoded = encodeScope(override ?: RawTuningOverride(), source)
                if (override != null || encoded.size() > 0) output.add(id, encoded)
            }
            root.add("lenses", output)
        }
        return (document?.write(root, gson) ?: gson.toJson(root)).also {
            require(it.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES) { "RAW tuning file is too large" }
        }
    }

    fun toExportJson(): String {
        val currentBundled = bundled
        val effective = settingsForLens(null)
        val exportedCommon = RawTuningOverride(
            rawNoiseProfileId = effective.rawNoiseProfileId,
            hdrPlusFrameCount = effective.hdrPlusFrameCount,
            rawMaxNoiseReduction = effective.rawMaxNoiseReduction,
            rawMaxChromaNoiseReduction = effective.rawMaxChromaNoiseReduction,
            rawMaxSharpening = effective.rawMaxSharpening,
            ultraHighResolutionFrameCount = effective.ultraHighResolutionFrameCount,
            ultraHighResolutionNoiseReduction = effective.ultraHighResolutionNoiseReduction,
            ultraHighResolutionChromaNoiseReduction = effective.ultraHighResolutionChromaNoiseReduction,
            ultraHighResolutionSharpening = effective.ultraHighResolutionSharpening,
            rawOutputUpscaleMode = effective.rawOutputUpscaleMode,
            rawMaxOutputScale = effective.requestedRawMaxOutputScale,
            imaging = imagingForLens(null).json,
            rawAdaptiveExposureMode = effective.rawAdaptiveExposureMode,
        )
        val exportedLenses = (currentBundled.lenses.keys + lenses.keys).associateWith { id ->
            mergeScope(currentBundled.lenses[id], lenses[id])
        }.filterValues { it != RawTuningOverride() }
        return RawTuningConfiguration(
            common = exportedCommon,
            lenses = exportedLenses,
            document = document ?: currentBundled.document,
        ).toJson()
    }

    private fun resolveImaging(
        currentBundled: RawTuningConfiguration,
        lensId: String?,
        sensorSizeKey: String?,
    ): RawTuningImagingSnapshot {
        val sources = if (this === currentBundled) {
            listOfNotNull(
                common.imaging,
                sensorSizeKey?.let { lenses[it]?.imaging },
                lensId?.let { lenses[it]?.imaging },
            )
        } else {
            listOfNotNull(
                currentBundled.common.imaging,
                common.imaging,
                sensorSizeKey?.let { currentBundled.lenses[it]?.imaging },
                sensorSizeKey?.let { lenses[it]?.imaging },
                lensId?.let { currentBundled.lenses[it]?.imaging },
                lensId?.let { lenses[it]?.imaging },
            )
        }
        return mergeImagingSources(sources)
    }

    private fun validateStandalone() {
        mergeImagingSources(listOfNotNull(common.imaging))
        for (scope in lenses.values) {
            if (scope.imaging != null) {
                mergeImagingSources(listOfNotNull(common.imaging, scope.imaging))
            }
        }
    }

    companion object {
        private const val FORMAT = "photon_raw_tuning"
        private const val VERSION = 1
        private const val MAX_FILE_BYTES = 1024 * 1024
        private const val ASSET = "raw_tuning.jsonc"
        private const val TAG = "RawTuningConfiguration"
        private const val RAW_ADAPTIVE_EXPOSURE_MODE = "raw_adaptive_exposure_mode"
        private val scopeFields = setOf(
            "raw_noise_profile_id", "hdr_plus_frame_count",
            "raw_max_noise_reduction", "raw_max_chroma_noise_reduction", "raw_max_sharpening",
            "raw_output_upscale_mode", "raw_max_output_scale",
            "ultra_high_resolution_frame_count", "ultra_high_resolution_noise_reduction",
            "ultra_high_resolution_chroma_noise_reduction", "ultra_high_resolution_sharpening", "imaging",
            RAW_ADAPTIVE_EXPOSURE_MODE,
        )
        private val gson = GsonBuilder().setPrettyPrinting().serializeNulls().create()
        private val fallback = RawTuningConfiguration(
            RawTuningOverride(
                RawNoiseProfileManager.DEFAULT_PROFILE_ID,
                MultiFrameConfig.DEFAULT_HDR_PLUS_FRAME_COUNT,
                RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
                RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
                RawSharpeningDefaults.DEFAULT_STRENGTH,
                MultiFrameConfig.DEFAULT_ULTRA_HIGH_RESOLUTION_FRAME_COUNT,
                RawDenoiseDefaults.RAW_MAX_LUMA_STRENGTH,
                RawDenoiseDefaults.RAW_MAX_CHROMA_STRENGTH,
                RawSharpeningDefaults.DEFAULT_STRENGTH,
                rawOutputUpscaleMode = RawOutputUpscaleMode.DEFAULT,
                rawMaxOutputScale = MultiFrameConfig.DEFAULT_SUPER_RESOLUTION_SCALE,
                rawAdaptiveExposureMode = RawAdaptiveExposureMode.DEFAULT,
            ),
            emptyMap(),
        )
        val empty = RawTuningConfiguration(RawTuningOverride(), emptyMap())
        @Volatile private var assetConfiguration: RawTuningConfiguration? = null
        val bundled: RawTuningConfiguration get() = assetConfiguration ?: fallback

        @Synchronized
        fun initialize(context: Context) {
            if (assetConfiguration != null) return
            assetConfiguration = loadBundled(context)
        }

        @Synchronized
        fun reloadBundled(context: Context): RawTuningConfiguration = loadBundled(context).also {
            assetConfiguration = it
        }

        private fun loadBundled(context: Context): RawTuningConfiguration =
            runCatching { context.assets.open(ASSET).use { read(it, standalone = true) } }
                .onFailure { PLog.w(TAG, "Invalid bundled RAW tuning configuration, using defaults", it) }
                .getOrDefault(fallback)

        fun read(input: InputStream): RawTuningConfiguration = read(input, standalone = false)

        private fun read(input: InputStream, standalone: Boolean): RawTuningConfiguration {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_FILE_BYTES) { "RAW tuning file is too large" }
                output.write(buffer, 0, count)
            }
            return parse(output.toString(Charsets.UTF_8.name()), standalone = standalone)
        }

        fun parse(json: String): RawTuningConfiguration = parse(json, standalone = false)

        private fun parse(json: String, standalone: Boolean): RawTuningConfiguration {
            require(json.length <= MAX_FILE_BYTES)
            val document = RawTuningJsonc.parse(json)
            val root = document.root
            val format = readField { root.text("format") }?.takeIf(String::isNotBlank)
            require(format == null || format == FORMAT) { "Unsupported RAW tuning format" }
            val common = readField { root.obj("common") }?.let(::decodeScope) ?: RawTuningOverride()
            val lenses = readField { root.obj("lenses") }?.entrySet()?.mapNotNull { (id, value) ->
                readField {
                    requireIdentifier(id)
                    id to decodeScope(value.asJsonObject)
                }
            }?.toMap().orEmpty()
            val configuration = RawTuningConfiguration(common, lenses, document)
            // Validate the merged operational values before accepting a file.
            if (standalone) {
                configuration.validateStandalone()
            } else {
                configuration.imagingForLens(null)
                lenses.keys.forEach { configuration.imagingForLens(it) }
            }
            return configuration
        }

        fun parseStored(json: String): RawTuningConfiguration? = runCatching { parse(json) }
            .onFailure { PLog.w(TAG, "Unreadable saved RAW tuning configuration, using defaults", it) }
            .getOrNull()

        fun hasLegacySingleFrameHdrPlusCount(raw: String?): Boolean {
            val text = raw?.takeIf(String::isNotBlank) ?: return false
            return runCatching {
                val root = JsonParser.parseString(text).asJsonObject
                val common = root.get("common")?.takeIf { it.isJsonObject }?.asJsonObject
                common?.get("hdr_plus_frame_count")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                    ?.asInt == 1
            }.getOrDefault(false)
        }

        private fun decodeScope(scope: JsonObject): RawTuningOverride {
            return RawTuningOverride(
                rawNoiseProfileId = readField { scope.text("raw_noise_profile_id")?.also(::requireIdentifier) },
                rawAdaptiveExposureMode = readField {
                    RawAdaptiveExposureMode.parsePersistedValue(scope.text(RAW_ADAPTIVE_EXPOSURE_MODE))
                },
                hdrPlusFrameCount = readField { scope.integer("hdr_plus_frame_count") }?.takeIf {
                    it in MultiFrameConfig.MIN_HDR_PLUS_FRAME_COUNT..MultiFrameConfig.MAX_FRAME_COUNT
                },
                rawMaxNoiseReduction = readField {
                    scope.number("raw_max_noise_reduction", DenoiseStrength.valueRange)
                },
                rawMaxChromaNoiseReduction = readField {
                    scope.number("raw_max_chroma_noise_reduction", DenoiseStrength.valueRange)
                },
                rawMaxSharpening = readField { scope.number("raw_max_sharpening", RawSharpeningDefaults.valueRange) },
                rawOutputUpscaleMode = readField {
                    val name = scope.text("raw_output_upscale_mode")
                    RawOutputUpscaleMode.entries.firstOrNull { it.name == name }
                },
                rawMaxOutputScale = readField {
                    scope.number("raw_max_output_scale", MultiFrameConfig.MIN_OUTPUT_SCALE..MultiFrameConfig.MAX_OUTPUT_SCALE)
                },
                ultraHighResolutionFrameCount = readField {
                    scope.integer("ultra_high_resolution_frame_count")
                }?.takeIf {
                    it in MultiFrameConfig.MIN_ULTRA_HIGH_RESOLUTION_FRAME_COUNT..MultiFrameConfig.MAX_ULTRA_HIGH_RESOLUTION_FRAME_COUNT
                },
                ultraHighResolutionNoiseReduction = readField {
                    scope.number("ultra_high_resolution_noise_reduction", DenoiseStrength.valueRange)
                },
                ultraHighResolutionChromaNoiseReduction = readField {
                    scope.number("ultra_high_resolution_chroma_noise_reduction", DenoiseStrength.valueRange)
                },
                ultraHighResolutionSharpening = readField {
                    scope.number("ultra_high_resolution_sharpening", RawSharpeningDefaults.valueRange)
                },
                imaging = readField { scope.obj("imaging") }?.deepCopy()?.apply {
                    val rawMax = readField { obj("denoise")?.obj("raw_max") }
                    rawMax?.remove("luma_strength_scales")
                    rawMax?.remove("chroma_strength_scales")
                    rawMax?.remove("spatial_luma")
                }?.toString(),
            )
        }

        private fun encodeScope(scope: RawTuningOverride, source: JsonObject?) = (source?.deepCopy() ?: JsonObject()).apply {
            // UI edits replace the known capture settings while leaving future fields in the document.
            scopeFields.forEach(::remove)
            scope.rawNoiseProfileId?.let { addProperty("raw_noise_profile_id", it) }
            scope.rawAdaptiveExposureMode?.let { addProperty(RAW_ADAPTIVE_EXPOSURE_MODE, it.persistedValue) }
            scope.hdrPlusFrameCount?.let { addProperty("hdr_plus_frame_count", it) }
            scope.rawMaxNoiseReduction?.let { addProperty("raw_max_noise_reduction", it) }
            scope.rawMaxChromaNoiseReduction?.let { addProperty("raw_max_chroma_noise_reduction", it) }
            scope.rawMaxSharpening?.let { addProperty("raw_max_sharpening", it) }
            scope.rawOutputUpscaleMode?.let { addProperty("raw_output_upscale_mode", it.name) }
            scope.rawMaxOutputScale?.let { addProperty("raw_max_output_scale", it) }
            scope.ultraHighResolutionFrameCount?.let { addProperty("ultra_high_resolution_frame_count", it) }
            scope.ultraHighResolutionNoiseReduction?.let { addProperty("ultra_high_resolution_noise_reduction", it) }
            scope.ultraHighResolutionChromaNoiseReduction?.let { addProperty("ultra_high_resolution_chroma_noise_reduction", it) }
            scope.ultraHighResolutionSharpening?.let { addProperty("ultra_high_resolution_sharpening", it) }
            scope.imaging?.let { add("imaging", parseRawTuningObject(it)) }
        }

        private inline fun <T> readField(read: () -> T?): T? = runCatching(read).getOrNull()

        private fun mergeImagingSources(sources: List<String>): RawTuningImagingSnapshot {
            var document = JsonObject()
            for (json in sources) {
                val patch = readField { parseRawTuningObject(json) } ?: continue
                document = RawTuningImagingCodec.merge(document, patch)
            }
            return RawTuningImagingSnapshot(RawTuningImagingCodec.decode(document), document.toString())
        }

        private fun mergeScope(base: RawTuningOverride?, override: RawTuningOverride?): RawTuningOverride {
            if (base == null) return override ?: RawTuningOverride()
            if (override == null) return base
            val mergedImaging = when {
                base.imaging == null -> override.imaging
                override.imaging == null -> base.imaging
                else -> RawTuningImagingCodec.merge(
                    parseRawTuningObject(base.imaging),
                    parseRawTuningObject(override.imaging),
                ).toString()
            }
            return RawTuningOverride(
                rawNoiseProfileId = override.rawNoiseProfileId ?: base.rawNoiseProfileId,
                hdrPlusFrameCount = override.hdrPlusFrameCount ?: base.hdrPlusFrameCount,
                rawMaxNoiseReduction = override.rawMaxNoiseReduction ?: base.rawMaxNoiseReduction,
                rawMaxChromaNoiseReduction = override.rawMaxChromaNoiseReduction ?: base.rawMaxChromaNoiseReduction,
                rawMaxSharpening = override.rawMaxSharpening ?: base.rawMaxSharpening,
                rawOutputUpscaleMode = override.rawOutputUpscaleMode ?: base.rawOutputUpscaleMode,
                rawMaxOutputScale = override.rawMaxOutputScale ?: base.rawMaxOutputScale,
                ultraHighResolutionFrameCount = override.ultraHighResolutionFrameCount ?: base.ultraHighResolutionFrameCount,
                ultraHighResolutionNoiseReduction = override.ultraHighResolutionNoiseReduction
                    ?: base.ultraHighResolutionNoiseReduction,
                ultraHighResolutionChromaNoiseReduction = override.ultraHighResolutionChromaNoiseReduction
                    ?: base.ultraHighResolutionChromaNoiseReduction,
                ultraHighResolutionSharpening = override.ultraHighResolutionSharpening ?: base.ultraHighResolutionSharpening,
                imaging = mergedImaging,
                rawAdaptiveExposureMode = override.rawAdaptiveExposureMode ?: base.rawAdaptiveExposureMode,
            )
        }
    }
}

private fun RawAdaptiveExposureMode.effectiveMode(): RawAdaptiveExposureMode =
    takeUnless(RawAdaptiveExposureMode::usesQualcommAdrc) ?: RawAdaptiveExposureMode.DEFAULT

internal fun parseRawTuningObject(json: String): JsonObject = JsonReader(json.reader()).use { reader ->
    reader.strictness = Strictness.STRICT
    JsonParser.parseReader(reader).asJsonObject.also { require(reader.peek() == JsonToken.END_DOCUMENT) }
}

internal fun JsonObject.requireKeys(vararg keys: String) {
    require(keySet().all { it in keys }) { "Unknown RAW tuning field: ${keySet().firstOrNull { it !in keys }}" }
}

internal fun JsonObject.text(name: String): String? = get(name)?.let {
    require(it.isJsonPrimitive && it.asJsonPrimitive.isString) { "$name must be text" }
    it.asString
}

internal fun JsonObject.integer(name: String): Int? = get(name)?.let {
    require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber) { "$name must be an integer" }
    it.asBigDecimal.intValueExact()
}

internal fun JsonObject.obj(name: String): JsonObject? = get(name)?.asJsonObject

internal fun JsonObject.number(name: String, range: ClosedFloatingPointRange<Float>): Float? =
    get(name)?.let { rawTuningNumber(it, range) }

internal fun rawTuningNumber(value: JsonElement, range: ClosedFloatingPointRange<Float>): Float {
    require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
    return value.asFloat.also { require(it.isFinite() && it in range) }
}

internal fun requireIdentifier(id: String) {
    require(id.isNotBlank() && id == id.trim() && id.none(Char::isISOControl)) { "Invalid RAW tuning identifier" }
}
