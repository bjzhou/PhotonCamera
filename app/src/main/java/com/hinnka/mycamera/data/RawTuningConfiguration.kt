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
import com.hinnka.mycamera.raw.RawDenoiseDefaults
import com.hinnka.mycamera.raw.RawNoiseProfileManager
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import com.hinnka.mycamera.utils.PLog
import java.io.ByteArrayOutputStream
import java.io.InputStream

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
    val imaging: String? = null,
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
)

internal data class RawTuningImagingSnapshot(val profile: PhotonImagingProfile, val json: String)

internal class RawTuningConfiguration private constructor(
    val common: RawTuningOverride,
    val lenses: Map<String, RawTuningOverride>,
    private val document: RawTuningJsonc? = null,
) {
    private val commonImaging by lazy { resolveImaging(null) }
    private val lensImaging by lazy {
        lenses.filterValues { it.imaging != null }.mapValues { (_, scope) -> resolveImaging(scope.imaging) }
    }

    fun settingsForLens(lensId: String?): RawTuningSettings {
        val values = listOfNotNull(lensId?.let(lenses::get), common, bundled.common, fallback.common)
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
        )
    }

    fun imagingForLens(lensId: String?): RawTuningImagingSnapshot =
        lensId?.let(lensImaging::get) ?: commonImaging

    fun edit(lensId: String?, transform: (RawTuningOverride) -> RawTuningOverride): RawTuningConfiguration {
        if (lensId == null) return RawTuningConfiguration(transform(common), lenses, document)
        requireIdentifier(lensId)
        val scope = transform(lenses[lensId] ?: RawTuningOverride())
        return RawTuningConfiguration(
            common,
            if (scope == RawTuningOverride()) lenses - lensId else lenses + (lensId to scope),
            document,
        )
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
        val resolved = parseRawTuningObject(commonImaging.json)
        val sharedImaging = common.imaging?.let(::parseRawTuningObject) ?: JsonObject()
        for (section in listOf("denoise", "sharpen")) {
            resolved.obj(section)?.let { sharedImaging.add(section, it) }
        }
        return RawTuningConfiguration(common.copy(imaging = sharedImaging.toString()), lenses, document).toJson()
    }

    private fun resolveImaging(lens: String?): RawTuningImagingSnapshot {
        var document = JsonObject()
        for (json in listOfNotNull(bundled.common.imaging, common.imaging, lens)) {
            val patch = readField { parseRawTuningObject(json) } ?: continue
            document = RawTuningImagingCodec.merge(document, patch)
        }
        return RawTuningImagingSnapshot(RawTuningImagingCodec.decode(document), document.toString())
    }

    companion object {
        private const val FORMAT = "photon_raw_tuning"
        private const val VERSION = 1
        private const val MAX_FILE_BYTES = 1024 * 1024
        private const val ASSET = "raw_tuning.jsonc"
        private const val TAG = "RawTuningConfiguration"
        private val scopeFields = setOf(
            "raw_noise_profile_id", "hdr_plus_frame_count",
            "raw_max_noise_reduction", "raw_max_chroma_noise_reduction", "raw_max_sharpening",
            "ultra_high_resolution_frame_count", "ultra_high_resolution_noise_reduction",
            "ultra_high_resolution_chroma_noise_reduction", "ultra_high_resolution_sharpening", "imaging",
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
            ),
            emptyMap(),
        )
        @Volatile private var assetConfiguration: RawTuningConfiguration? = null
        val bundled: RawTuningConfiguration get() = assetConfiguration ?: fallback

        @Synchronized
        fun initialize(context: Context) {
            if (assetConfiguration != null) return
            assetConfiguration = runCatching { context.assets.open(ASSET).use(::read) }
                .onFailure { PLog.w(TAG, "Invalid bundled RAW tuning configuration, using defaults", it) }
                .getOrDefault(fallback)
        }

        fun read(input: InputStream): RawTuningConfiguration {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= MAX_FILE_BYTES) { "RAW tuning file is too large" }
                output.write(buffer, 0, count)
            }
            return parse(output.toString(Charsets.UTF_8.name()))
        }

        fun parse(json: String): RawTuningConfiguration {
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
            configuration.imagingForLens(null)
            lenses.keys.forEach(configuration::imagingForLens)
            return configuration
        }

        fun parseStored(json: String): RawTuningConfiguration? = runCatching { parse(json) }
            .onFailure { PLog.w(TAG, "Unreadable saved RAW tuning configuration, using defaults", it) }
            .getOrNull()

        private fun decodeScope(scope: JsonObject): RawTuningOverride {
            return RawTuningOverride(
                rawNoiseProfileId = readField { scope.text("raw_noise_profile_id")?.also(::requireIdentifier) },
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
                    (rawMax?.get("spatial_luma") as? JsonObject)?.entrySet()?.forEach { (_, point) ->
                        (point as? JsonObject)?.apply {
                            remove("field_3")
                            remove("field_4")
                        }
                    }
                }?.toString(),
            )
        }

        private fun encodeScope(scope: RawTuningOverride, source: JsonObject?) = (source?.deepCopy() ?: JsonObject()).apply {
            // UI edits replace the known capture settings while leaving future fields in the document.
            scopeFields.forEach(::remove)
            scope.rawNoiseProfileId?.let { addProperty("raw_noise_profile_id", it) }
            scope.hdrPlusFrameCount?.let { addProperty("hdr_plus_frame_count", it) }
            scope.rawMaxNoiseReduction?.let { addProperty("raw_max_noise_reduction", it) }
            scope.rawMaxChromaNoiseReduction?.let { addProperty("raw_max_chroma_noise_reduction", it) }
            scope.rawMaxSharpening?.let { addProperty("raw_max_sharpening", it) }
            scope.ultraHighResolutionFrameCount?.let { addProperty("ultra_high_resolution_frame_count", it) }
            scope.ultraHighResolutionNoiseReduction?.let { addProperty("ultra_high_resolution_noise_reduction", it) }
            scope.ultraHighResolutionChromaNoiseReduction?.let { addProperty("ultra_high_resolution_chroma_noise_reduction", it) }
            scope.ultraHighResolutionSharpening?.let { addProperty("ultra_high_resolution_sharpening", it) }
            scope.imaging?.let { add("imaging", parseRawTuningObject(it)) }
        }

        private inline fun <T> readField(read: () -> T?): T? = runCatching(read).getOrNull()
    }
}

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
