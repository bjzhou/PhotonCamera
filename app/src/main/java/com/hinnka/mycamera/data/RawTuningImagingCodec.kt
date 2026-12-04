package com.hinnka.mycamera.data

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.hinnka.mycamera.camera.MultiFrameConfig
import com.hinnka.mycamera.processor.PhotonCoreImagingTuning
import com.hinnka.mycamera.processor.PhotonDenoiseFrequencyResponse
import com.hinnka.mycamera.processor.PhotonDenoisePoint
import com.hinnka.mycamera.processor.PhotonDenoiseTuning
import com.hinnka.mycamera.processor.PhotonImagingProfile
import com.hinnka.mycamera.processor.PhotonNoiseModelTuning
import com.hinnka.mycamera.processor.PhotonRawMaxDenoiseTuning
import com.hinnka.mycamera.processor.PhotonSabreKernelTuning
import com.hinnka.mycamera.processor.PhotonSabreResolveCoverage
import com.hinnka.mycamera.processor.PhotonSabreResolveTuning
import com.hinnka.mycamera.processor.PhotonSharpenPoint
import com.hinnka.mycamera.processor.PhotonSharpenSnrNode
import com.hinnka.mycamera.processor.PhotonSharpenTuning
import com.hinnka.mycamera.processor.PhotonStackDenoiseNoiseSource
import com.hinnka.mycamera.processor.photonDetailSnrNodes
import com.hinnka.mycamera.processor.photonNativeSharpenBands
import com.hinnka.mycamera.processor.photonSharpenContrastKnots
import com.hinnka.mycamera.processor.photonSharpenTuning
import com.hinnka.mycamera.raw.MgcSharpenCurveBuilder
import com.hinnka.mycamera.raw.RawSharpeningDefaults
import java.util.TreeMap

/** Decodes the authored tuning fields, leaving derived shader tables to the normal builders. */
internal object RawTuningImagingCodec {
    private val nonnegative = 0f..Float.MAX_VALUE
    private val positive = Float.MIN_VALUE..Float.MAX_VALUE
    private val finite = -Float.MAX_VALUE..Float.MAX_VALUE
    private val unit = 0f..1f
    private val sections = arrayOf("sabre_kernel", "sabre_resolve", "noise_model", "denoise", "sharpen")
    private val coverageFields = arrayOf("full_demosaic_frame_coverage", "full_accumulated_rgb_frame_coverage")
    private val denoiseCurves = arrayOf("sabre_luma", "spatial_luma", "chroma")
    private val denoiseFields = arrayOf("strength", "revert_factor", "outlier_distance")
    private val sharpenBands = listOf("fine", "middle", "coarse")
    private val sharpenSourceNodes = listOf("2", "8", "16")
    private val sharpenGainFields = arrayOf("low_contrast_gain", "main_contrast_gain", "high_contrast_gain")
    private const val SHARPEN_DELTAS = "contrast_delta_by_reference_snr"

    fun parse(json: String): PhotonImagingProfile {
        val document = canonicalDenoiseSnrKeys(parseRawTuningObject(json))
        val saved = runCatching { decode(document) }.getOrNull()
        if (saved != null) return saved
        val defaults = RawTuningConfiguration.bundled.common.imaging?.let(::parseRawTuningObject) ?: JsonObject()
        return decode(merge(defaults, document))
    }

    fun merge(base: JsonObject, patch: JsonObject): JsonObject {
        val canonicalBase = canonicalDenoiseSnrKeys(withoutOverriddenSharpenDeltas(base, patch))
        val canonicalPatch = canonicalDenoiseSnrKeys(patch)
        val candidate = overlay(canonicalBase, canonicalPatch)
        if (accepts(candidate)) return candidate

        val baseIsValid = accepts(canonicalBase)
        val result = if (baseIsValid) canonicalBase.deepCopy() else JsonObject()
        if (!baseIsValid) {
            mergeFields(result, result, canonicalBase, emptyList(), PhotonCoreImagingTuning.defaultProfile.denoise.rawMax)
        }
        val inheritedDenoise = decode(result).denoise.rawMax
        mergeFields(result, result, canonicalPatch, emptyList(), inheritedDenoise)
        return result
    }

    private fun withoutOverriddenSharpenDeltas(base: JsonObject, patch: JsonObject): JsonObject {
        val sharpen = patch["sharpen"] as? JsonObject ?: return base
        // An imported source curve replaces the inherited sampled response for that band.
        val sourceBands = sharpenBands.filter { band ->
            (sharpen[band] as? JsonObject)?.entrySet()?.any { (snr, value) ->
                val row = value as? JsonObject
                if (snr !in sharpenSourceNodes || row == null) return@any false
                val low = runCatching { row.number("low_contrast_input", 0f..0.02f) }.getOrNull()
                (low != null && low < 0.02f) || sharpenGainFields.any { key ->
                    runCatching { row.number(key, nonnegative) }.getOrNull() != null
                }
            } == true
        }
        if (sourceBands.isEmpty()) return base
        return base.deepCopy().apply {
            val direct = (get("sharpen") as? JsonObject)?.get(SHARPEN_DELTAS) as? JsonObject
            direct?.entrySet()?.forEach { (_, value) ->
                val row = value as? JsonObject ?: return@forEach
                sourceBands.forEach(row::remove)
            }
        }
    }

    private fun canonicalDenoiseSnrKeys(document: JsonObject): JsonObject {
        val result = document.deepCopy()
        val denoise = result["denoise"] as? JsonObject ?: return result
        val rawMax = denoise["raw_max"] as? JsonObject ?: return result
        for (curve in denoiseCurves) {
            val rows = rawMax[curve] as? JsonObject ?: continue
            val canonical = JsonObject()
            for ((key, row) in rows.entrySet()) {
                val snr = denoiseSnr(key)
                val snrKey = when {
                    snr == null -> key
                    snr < Int.MAX_VALUE.toFloat() && snr == snr.toInt().toFloat() -> snr.toInt().toString()
                    else -> snr.toString()
                }
                val previous = canonical[snrKey]
                canonical.add(snrKey, if (previous is JsonObject && row is JsonObject) overlay(previous, row) else row)
            }
            rawMax.add(curve, canonical)
        }
        return result
    }

    private fun overlay(base: JsonObject, patch: JsonObject): JsonObject = base.deepCopy().apply {
        patch.entrySet().forEach { (key, value) ->
            val previous = get(key)
            add(key, if (previous is JsonObject && value is JsonObject) overlay(previous, value) else value.deepCopy())
        }
    }

    private fun accepts(document: JsonObject): Boolean = try {
        decode(document)
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun mergeFields(
        root: JsonObject,
        target: JsonObject,
        patch: JsonObject,
        path: List<String>,
        inheritedDenoise: PhotonRawMaxDenoiseTuning,
    ): Boolean {
        if (path.size > 4) return false
        val fields = patch.entrySet().filter { path.isNotEmpty() || it.key in sections }
        val deferred = fields.filterNot { (key, value) -> mergeField(root, target, key, value, path, inheritedDenoise) }
        if (deferred.size == fields.size) return false
        // Some values depend on a sibling, such as the maximum and missing exposure ratios.
        deferred.forEach { (key, value) -> mergeField(root, target, key, value, path, inheritedDenoise) }
        return true
    }

    private fun mergeField(
        root: JsonObject,
        target: JsonObject,
        key: String,
        value: JsonElement,
        path: List<String>,
        inheritedDenoise: PhotonRawMaxDenoiseTuning,
    ): Boolean {
        val previous = target[key]
        if (value == previous) return false
        val candidate = if (previous is JsonObject && value is JsonObject) overlay(previous, value) else value.deepCopy()
        if (install(root, target, key, candidate)) return true
        return when (value) {
            is JsonObject -> {
                // New coverage rows require both named endpoints together.
                if (key.toIntOrNull() != null && coverageFields.all(value::has)) {
                    val endpoints = JsonObject().apply { coverageFields.forEach { add(it, value[it].deepCopy()) } }
                    if (install(root, target, key, endpoints)) return true
                }
                val child = previous as? JsonObject ?: JsonObject().also { target.add(key, it) }
                mergeFields(root, child, value, path + key, inheritedDenoise).also { changed ->
                    if (!changed) restore(target, key, previous)
                }
            }
            is JsonArray -> {
                // Preserve valid bands even when another band in the authored row is malformed.
                var row = previous as? JsonArray ?: denoiseFallbackArray(inheritedDenoise, path, key) ?: return false
                var changed = false
                for (index in 0 until minOf(value.size(), row.size())) {
                    if (row[index] == value[index]) continue
                    val updated = row.deepCopy().apply { set(index, value[index].deepCopy()) }
                    if (install(root, target, key, updated)) {
                        row = updated
                        changed = true
                    }
                }
                changed
            }
            else -> false
        }
    }

    private fun denoiseFallbackArray(rawMax: PhotonRawMaxDenoiseTuning, path: List<String>, key: String): JsonArray? {
        if (path.size != 4 || path[0] != "denoise" || path[1] != "raw_max" || path[2] !in denoiseCurves) return null
        val snr = denoiseSnr(path[3]) ?: return null
        val curve = when (path[2]) {
            "sabre_luma" -> rawMax.sabreLuma
            "spatial_luma" -> rawMax.spatialLuma
            else -> rawMax.chroma
        }
        val bands = when (key) {
            "strength" -> PhotonDenoisePoint::strength
            "revert_factor" -> PhotonDenoisePoint::revertFactor
            "outlier_distance" -> PhotonDenoisePoint::outlierDistance
            else -> return null
        }
        val inherited = sampleDenoiseBands(curve.associateTo(TreeMap()) { it.snr to bands(it) }, snr)
        return JsonArray().apply { inherited.forEach { add(it) } }
    }

    private fun install(root: JsonObject, target: JsonObject, key: String, value: JsonElement): Boolean {
        val previous = target[key]
        if (value == previous) return false
        target.add(key, value)
        if (accepts(root)) return true
        restore(target, key, previous)
        return false
    }

    private fun restore(target: JsonObject, key: String, value: JsonElement?) {
        if (value == null) target.remove(key) else target.add(key, value)
    }

    fun decode(document: JsonObject): PhotonImagingProfile {
        document.requireKeys(*sections)
        val stock = PhotonCoreImagingTuning.defaultProfile
        return PhotonImagingProfile(
            sabreKernel = document.obj("sabre_kernel")?.let { decodeKernel(it, stock.sabreKernel) }
                ?: stock.sabreKernel,
            sabreResolve = document.obj("sabre_resolve")?.let { decodeResolve(it, stock.sabreResolve) }
                ?: stock.sabreResolve,
            noiseModel = document.obj("noise_model")?.let { decodeNoise(it, stock.noiseModel) }
                ?: stock.noiseModel,
            denoise = document.obj("denoise")?.let { decodeDenoise(it, stock.denoise) } ?: stock.denoise,
            sharpen = document.obj("sharpen")?.let(::decodeSharpen) ?: stock.sharpen,
        )
    }

    private fun decodeKernel(json: JsonObject, stock: PhotonSabreKernelTuning): PhotonSabreKernelTuning {
        json.requireKeys(
            "snr_reference_frame_count", "directional_scale_by_effective_snr",
            "isotropic_scale_by_effective_snr", "weak_texture_broadening_threshold",
            "weak_texture_broadening_threshold_by_effective_snr", "weak_texture_broadening_transition_by_effective_snr",
            "anisotropy_scale_by_effective_snr", "coherence_scale_by_effective_snr",
            "filtered_reference_guide_max_snr",
        )
        val threshold = json["weak_texture_broadening_threshold"]
        return stock.copy(
            snrReferenceFrameCount = json.number("snr_reference_frame_count", positive) ?: stock.snrReferenceFrameCount,
            directionalScaleByEffectiveSnr = json.curve("directional_scale_by_effective_snr", positive)
                ?: stock.directionalScaleByEffectiveSnr,
            isotropicScaleByEffectiveSnr = json.curve("isotropic_scale_by_effective_snr", positive)
                ?: stock.isotropicScaleByEffectiveSnr,
            weakTextureBroadeningThreshold = when {
                threshold == null -> stock.weakTextureBroadeningThreshold
                threshold.isJsonNull -> null // The adaptive threshold.
                else -> rawTuningNumber(threshold, -Float.MAX_VALUE..Float.MAX_VALUE)
            },
            weakTextureBroadeningThresholdByEffectiveSnr = json.curve(
                "weak_texture_broadening_threshold_by_effective_snr", nonnegative,
            ) ?: stock.weakTextureBroadeningThresholdByEffectiveSnr,
            weakTextureBroadeningTransitionByEffectiveSnr = json.curve(
                "weak_texture_broadening_transition_by_effective_snr", positive,
            ) ?: stock.weakTextureBroadeningTransitionByEffectiveSnr,
            anisotropyScaleByEffectiveSnr = json.curve("anisotropy_scale_by_effective_snr", positive)
                ?: stock.anisotropyScaleByEffectiveSnr,
            coherenceScaleByEffectiveSnr = json.curve("coherence_scale_by_effective_snr", nonnegative)
                ?: stock.coherenceScaleByEffectiveSnr,
            filteredReferenceGuideMaxSnr = json.number("filtered_reference_guide_max_snr", nonnegative)
                ?: stock.filteredReferenceGuideMaxSnr,
        )
    }

    private fun decodeResolve(json: JsonObject, stock: PhotonSabreResolveTuning): PhotonSabreResolveTuning {
        json.requireKeys("coverage_by_stack_frame_count", "maximum_demosaic_exposure_ratio", "missing_demosaic_exposure_ratio")
        val coverage = json.obj("coverage_by_stack_frame_count")?.entrySet()?.map { (key, value) ->
            val frameCount = canonicalInt(key)
            require(frameCount in 1..MultiFrameConfig.MAX_FRAME_COUNT)
            val point = value.asJsonObject
            point.requireKeys(*coverageFields)
            PhotonSabreResolveCoverage(
                frameCount,
                requireNotNull(point.number("full_demosaic_frame_coverage", nonnegative)),
                requireNotNull(point.number("full_accumulated_rgb_frame_coverage", positive)),
            )
        }?.sortedBy(PhotonSabreResolveCoverage::stackFrameCount)
        return stock.copy(
            coverageByStackFrameCount = coverage ?: stock.coverageByStackFrameCount,
            maximumDemosaicExposureRatio = json.number("maximum_demosaic_exposure_ratio", Float.MIN_VALUE..1f)
                ?: stock.maximumDemosaicExposureRatio,
            missingDemosaicExposureRatio = json.number("missing_demosaic_exposure_ratio", Float.MIN_VALUE..1f)
                ?: stock.missingDemosaicExposureRatio,
        )
    }

    private fun decodeNoise(json: JsonObject, stock: PhotonNoiseModelTuning): PhotonNoiseModelTuning {
        json.requireKeys(
            "stack_denoise_noise_source", "missing_reference_signal", "default_spectrum_seed",
            "sabre_correlation_spectrum_scale", "sabre_merged_variance_scale_by_reference_snr",
            "sabre_merged_variance_lower_node_weight",
        )
        return stock.copy(
            stackDenoiseNoiseSource = json.text("stack_denoise_noise_source")
                ?.let(PhotonStackDenoiseNoiseSource::valueOf) ?: stock.stackDenoiseNoiseSource,
            missingReferenceSignal = json.number("missing_reference_signal", unit) ?: stock.missingReferenceSignal,
            defaultSpectrumSeed = json.number("default_spectrum_seed", 0f..8f) ?: stock.defaultSpectrumSeed,
            sabreCorrelationSpectrumScale = json.number("sabre_correlation_spectrum_scale", 0f..8f)
                ?: stock.sabreCorrelationSpectrumScale,
            sabreMergedVarianceScaleByReferenceSnr = json.curve("sabre_merged_variance_scale_by_reference_snr", positive)
                ?: stock.sabreMergedVarianceScaleByReferenceSnr,
            sabreMergedVarianceLowerNodeWeight = json.number("sabre_merged_variance_lower_node_weight", 1f..Float.MAX_VALUE)
                ?: stock.sabreMergedVarianceLowerNodeWeight,
        )
    }

    private fun decodeDenoise(json: JsonObject, stock: PhotonDenoiseTuning): PhotonDenoiseTuning {
        json.requireKeys("raw_max", "frequency_response")
        val rawMax = json.obj("raw_max")?.let {
            it.requireKeys(
                *denoiseCurves, "filter_noise_variance_scale", "chroma_median_filter_type",
                "luma_strength_scale", "chroma_strength_scale",
            )
            val defaultRaw = stock.rawMax
            defaultRaw.copy(
                sabreLuma = it.denoiseCurve("sabre_luma", defaultRaw.sabreLuma),
                spatialLuma = it.denoiseCurve("spatial_luma", defaultRaw.spatialLuma),
                chroma = it.denoiseCurve("chroma", defaultRaw.chroma),
                filterNoiseVarianceScale = it.number("filter_noise_variance_scale", positive)
                    ?: defaultRaw.filterNoiseVarianceScale,
                chromaMedianFilterType = it.medianType() ?: defaultRaw.chromaMedianFilterType,
                lumaStrengthScale = it.number("luma_strength_scale", nonnegative) ?: defaultRaw.lumaStrengthScale,
                chromaStrengthScale = it.number("chroma_strength_scale", nonnegative) ?: defaultRaw.chromaStrengthScale,
            )
        }
        val response = json.obj("frequency_response")?.let {
            it.requireKeys("response_offset", "cosine_offset")
            PhotonDenoiseFrequencyResponse(
                responseOffset = it.number("response_offset", -32f..32f) ?: stock.frequencyResponse.responseOffset,
                cosineOffset = it.number("cosine_offset", -32f..32f) ?: stock.frequencyResponse.cosineOffset,
            )
        }
        return stock.copy(
            rawMax = rawMax ?: stock.rawMax,
            frequencyResponse = response ?: stock.frequencyResponse,
        )
    }

    private fun decodeSharpen(json: JsonObject): PhotonSharpenTuning {
        json.requireKeys(*sharpenBands.toTypedArray(), SHARPEN_DELTAS, "strength_scale")
        val sourceTuning = if (sharpenBands.any(json::has)) decodeSharpenSource(json)
        else PhotonCoreImagingTuning.defaultProfile.sharpen
        val strengthScale = json.number("strength_scale", nonnegative) ?: sourceTuning.strengthScale
        val direct = json.obj(SHARPEN_DELTAS)
        direct?.requireKeys(*photonDetailSnrNodes.map { it.toInt().toString() }.toTypedArray())
        val baseTuning = if (direct == null) sourceTuning else PhotonSharpenTuning(sourceTuning.nodes.map { stock ->
            val row = direct.obj(stock.snr.toInt().toString()) ?: return@map stock
            row.requireKeys(*sharpenBands.toTypedArray())
            val values = sharpenBands.mapIndexed { index, band ->
                val deltas = row[band]?.asJsonArray ?: return@mapIndexed stock[index]
                require(deltas.size() == photonSharpenContrastKnots.size)
                deltas.map { rawTuningNumber(it, finite) }
            }
            PhotonSharpenSnrNode(stock.snr, values[0], values[1], values[2])
        })
        val tuning = baseTuning.copy(strengthScale = strengthScale)
        for (snr in photonDetailSnrNodes) {
            MgcSharpenCurveBuilder.build(snr, tuning, RawSharpeningDefaults.valueRange.endInclusive)
        }
        return tuning
    }

    private fun decodeSharpenSource(json: JsonObject): PhotonSharpenTuning =
        photonSharpenTuning(sharpenBands.mapIndexed { bandIndex, band ->
            val source = json.obj(band)
            source?.requireKeys(*sharpenSourceNodes.toTypedArray())
            sharpenSourceNodes.mapIndexed { pointIndex, snr ->
                val stock = photonNativeSharpenBands[bandIndex][pointIndex]
                source?.obj(snr)?.let {
                    it.requireKeys("low_contrast_input", *sharpenGainFields)
                    PhotonSharpenPoint(
                        lowInput = it.number("low_contrast_input", 0f..0.02f)
                            ?.also { input -> require(input < 0.02f) } ?: stock.lowInput,
                        mainGain = it.number("main_contrast_gain", nonnegative) ?: stock.mainGain,
                        lowGain = it.number("low_contrast_gain", nonnegative),
                        highGain = it.number("high_contrast_gain", nonnegative),
                    )
                } ?: stock
            }
        })

    private fun JsonObject.curve(name: String, range: ClosedFloatingPointRange<Float>) =
        obj(name)?.entrySet()?.map { (key, value) ->
            val snr = key.toFloat()
            require(snr.isFinite() && snr >= 0f)
            snr to rawTuningNumber(value, range)
        }?.sortedBy { it.first }?.also { points ->
            require(points.isNotEmpty() && points.zipWithNext().all { (lo, hi) -> lo.first < hi.first })
        }

    private fun JsonObject.denoiseCurve(name: String, stock: List<PhotonDenoisePoint>): List<PhotonDenoisePoint> {
        val rows = obj(name)?.entrySet() ?: return stock
        val authored = rows.associate { (key, value) ->
            val snr = requireNotNull(denoiseSnr(key))
            snr to value.asJsonObject.apply { requireKeys(*denoiseFields) }
        }
        require(authored.size == rows.size)
        val strength = denoiseBands(stock, authored, "strength", nonnegative, PhotonDenoisePoint::strength)
        val revert = denoiseBands(stock, authored, "revert_factor", finite, PhotonDenoisePoint::revertFactor)
        val outlier = denoiseBands(stock, authored, "outlier_distance", finite, PhotonDenoisePoint::outlierDistance)
        return (stock.map(PhotonDenoisePoint::snr) + authored.keys).distinct().sorted().map { snr ->
            PhotonDenoisePoint(
                snr = snr,
                strength = sampleDenoiseBands(strength, snr),
                revertFactor = sampleDenoiseBands(revert, snr),
                outlierDistance = sampleDenoiseBands(outlier, snr),
            )
        }
    }

    private fun denoiseBands(
        stock: List<PhotonDenoisePoint>,
        authored: Map<Float, JsonObject>,
        key: String,
        range: ClosedFloatingPointRange<Float>,
        bands: (PhotonDenoisePoint) -> List<Float>,
    ): TreeMap<Float, List<Float>> = TreeMap<Float, List<Float>>().apply {
        stock.forEach { point -> put(point.snr, bands(point)) }
        for ((snr, row) in authored) {
            val values = row[key]?.asJsonArray ?: continue
            require(values.size() == 5)
            put(snr, values.map { rawTuningNumber(it, range) })
        }
    }

    // A partial row at a new knot inherits each omitted array from the surrounding knots for that field.
    private fun sampleDenoiseBands(curve: TreeMap<Float, List<Float>>, snr: Float): List<Float> {
        val lower = curve.floorEntry(snr) ?: return curve.entries.first().value
        val upper = curve.ceilingEntry(snr) ?: return lower.value
        if (lower.key == upper.key) return lower.value
        val fraction = (snr - lower.key) / (upper.key - lower.key)
        return lower.value.zip(upper.value) { low, high -> (1f - fraction) * low + fraction * high }
    }

    private fun denoiseSnr(key: String): Float? = key.toFloatOrNull()
        ?.takeIf { it.isFinite() && it >= 0f }
        ?.let { if (it == 0f) 0f else it }

    private fun JsonObject.medianType(): Int? = integer("chroma_median_filter_type")?.also {
        require(it in PhotonDenoiseTuning.CHROMA_MEDIAN_NONE..PhotonDenoiseTuning.CHROMA_MEDIAN_DUAL_3_POINT)
    }

    private fun canonicalInt(value: String): Int = value.toInt().also { require(it.toString() == value) }
}
