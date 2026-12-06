package com.hinnka.mycamera.processor

import com.hinnka.mycamera.raw.RawExposureTargetOverrides
import com.hinnka.mycamera.raw.RawNoiseProfileManager

internal val photonDetailSnrNodes = listOf(4f, 8f, 16f, 32f, 48f, 64f)

enum class PhotonSensorSizeGroup(val key: String) {
    SMALL("small"),
    MEDIUM("medium"),
    LARGE("large");

    companion object {
        // Rounded geometric midpoints between the 24.5, 62.94 and 128 mm² reference sensors.
        private const val MEDIUM_MIN_AREA_MM2 = 40f
        private const val LARGE_MIN_AREA_MM2 = 90f

        internal fun fromKey(key: String?): PhotonSensorSizeGroup? =
            entries.firstOrNull { it.key == key }

        internal fun fromPhysicalSize(widthMm: Float?, heightMm: Float?): PhotonSensorSizeGroup? {
            if (widthMm == null || heightMm == null || widthMm <= 0f || heightMm <= 0f) return null
            val area = widthMm * heightMm
            if (!area.isFinite() || area <= 0f) return null
            return when {
                area >= LARGE_MIN_AREA_MM2 -> LARGE
                area >= MEDIUM_MIN_AREA_MM2 -> MEDIUM
                else -> SMALL
            }
        }
    }
}

/** Source of truth for RAW exposure, fusion, reconstruction, denoise and sharpening presets. */
object PhotonCoreImagingTuning {
    const val DEFAULT_CAPTURE_NOISE_PROFILE_ID = RawNoiseProfileManager.LGV50_PROFILE_ID

    internal val defaultProfile by lazy {
        PhotonImagingProfile(
            sabreKernel = PhotonSabreKernelTuning(),
            sabreResolve = PhotonSabreResolveTuning(),
            noiseModel = PhotonNoiseModelTuning(stackDenoiseNoiseSource = PhotonStackDenoiseNoiseSource.PROPAGATED),
            denoise = PhotonDenoiseTuning(rawMax = photonRawMaxDenoise()),
            sharpen = photonV25SharpenTuning(),
        )
    }
}

data class PhotonImagingProfile(
    val sabreKernel: PhotonSabreKernelTuning,
    val sabreResolve: PhotonSabreResolveTuning,
    val noiseModel: PhotonNoiseModelTuning,
    val denoise: PhotonDenoiseTuning,
    val sharpen: PhotonSharpenTuning,
    val superResolution: PhotonSuperResolutionTuning = PhotonSuperResolutionTuning(),
    val exposureMetering: PhotonExposureMeteringTuning = PhotonExposureMeteringTuning(),
)

/** Metering weights and per-lens target offsets for RAW adaptive exposure. */
data class PhotonExposureMeteringTuning(
    val centerWeight: Float = 16f,
    val spotWeight: Float = 25f,
    val spotSizeFraction: Float = 0.1225f,
    val highlightWeight: Float = 2f,
    val highlightLumaStrength: Float = 0.9f,
    val faceShortFraction: Float = 0.35f,
    val faceLongFraction: Float = 0.35f,
    val shortExposureTargetEv: Float = 0f,
    val longExposureTargetEv: Float = 0f,
) {
    init {
        require(centerWeight in 1f..250f)
        require(spotWeight in 0f..250f)
        require(spotSizeFraction.isFinite() && spotSizeFraction > 0f && spotSizeFraction <= 1f)
        require(highlightWeight in 1f..250f)
        require(highlightLumaStrength in 0f..1f)
        require(faceShortFraction in 0f..1f)
        require(faceLongFraction in 0f..1f)
        require(shortExposureTargetEv in RawExposureTargetOverrides.EV_RANGE)
        require(longExposureTargetEv in RawExposureTargetOverrides.EV_RANGE)
    }
}

/** Final output upsampler tuning. RAISR uses the fixed V25 2x model. */
data class PhotonSuperResolutionTuning(
    val lanczosSharpenByZoom: List<Pair<Float, Float>> = listOf(1f to 0f, 2f to 0.02f, 4f to 0.06f),
    val raisrRefineStrengthAt2x: Float = 15f,
    val raisrPolysharpMaxStrength: Float = 1f,
) {
    init {
        requirePhotonResampleCurve(lanczosSharpenByZoom, 0f..0.2f)
        require(raisrRefineStrengthAt2x in 0f..120f)
        require(raisrPolysharpMaxStrength in 0f..1f)
    }
}

enum class PhotonStackDenoiseNoiseSource { OBSERVED, PROPAGATED }

data class PhotonNoiseModelTuning(
    val stackDenoiseNoiseSource: PhotonStackDenoiseNoiseSource = PhotonStackDenoiseNoiseSource.OBSERVED,
    val missingReferenceSignal: Float = 0.18f,
    /** Seed for an unmeasured 128-bin noise spectrum. */
    val defaultSpectrumSeed: Float = 1f,
    /** Gain of the separable spectrum before normalization of Sabre's merged variance. */
    val sabreCorrelationSpectrumScale: Float = 1f,
    val sabreMergedVarianceScaleByReferenceSnr: List<Pair<Float, Float>> =
        listOf(0.5f to 0.8f, 4f to 1f, 10f to 0.7f),
    /** Lower-node weight before subtracting the interpolation fraction in Sabre variance scaling. */
    val sabreMergedVarianceLowerNodeWeight: Float = 1f,
) {
    init {
        require(sabreMergedVarianceLowerNodeWeight.isFinite() && sabreMergedVarianceLowerNodeWeight >= 1f)
        require(sabreMergedVarianceScaleByReferenceSnr.isNotEmpty())
        require(sabreMergedVarianceScaleByReferenceSnr.all { (snr, scale) ->
            snr.isFinite() && snr >= 0f && scale.isFinite() && scale > 0f
        })
        require(sabreMergedVarianceScaleByReferenceSnr.zipWithNext().all { (low, high) ->
            low.first < high.first
        })
    }

    fun normalized(): PhotonNoiseModelTuning = copy(
        missingReferenceSignal = missingReferenceSignal.takeIf(Float::isFinite)
            ?.coerceIn(0f, 1f) ?: 0.18f,
        defaultSpectrumSeed = defaultSpectrumSeed.takeIf(Float::isFinite)
            ?.coerceIn(0f, 8f) ?: 1f,
        sabreCorrelationSpectrumScale = sabreCorrelationSpectrumScale.takeIf(Float::isFinite)
            ?.coerceIn(0f, 8f) ?: 1f,
    )
}

/** A native denoise curve sample with pyramid bands ordered from fine to coarse. */
data class PhotonDenoisePoint(
    val snr: Float,
    val strength: List<Float>,
    val revertFactor: List<Float>,
    val outlierDistance: List<Float>,
) {
    init {
        require(snr.isFinite() && snr >= 0f)
        require(listOf(strength, revertFactor, outlierDistance).all { bands ->
            bands.size == 5 && bands.all(Float::isFinite)
        })
        require(strength.all { it >= 0f })
    }
}

/** Direct RAWmax denoise curves, each ordered by its own SNR knots. */
data class PhotonRawMaxDenoiseTuning(
    val sabreLuma: List<PhotonDenoisePoint>,
    val spatialLuma: List<PhotonDenoisePoint>,
    val chroma: List<PhotonDenoisePoint>,
    /** Scales only FinishRaw filter variance, after the SNR used to select the curves. */
    val filterNoiseVarianceScale: Float,
    val chromaMedianFilterType: Int = PhotonDenoiseTuning.CHROMA_MEDIAN_NONE,
    val lumaStrengthScale: Float = 1f,
    val chromaStrengthScale: Float = 1f,
) {
    init {
        require(listOf(sabreLuma, spatialLuma, chroma).all { curve ->
            curve.isNotEmpty() && curve.zipWithNext().all { (low, high) -> low.snr < high.snr }
        })
        require(filterNoiseVarianceScale.isFinite() && filterNoiseVarianceScale > 0f)
        require(lumaStrengthScale.isFinite() && lumaStrengthScale >= 0f)
        require(chromaStrengthScale.isFinite() && chromaStrengthScale >= 0f)
    }
}

/** Fixed five-level pyramid multiplier with structural equality. */
data class PhotonPyramidScales(
    val level1: Float = 1f,
    val level2: Float = 1f,
    val level3: Float = 1f,
    val level4: Float = 1f,
    val level5: Float = 1f,
) {
    fun toFloatArray(): FloatArray = floatArrayOf(level1, level2, level3, level4, level5)

    fun normalized(): PhotonPyramidScales = map { value ->
        value.takeIf(Float::isFinite)?.coerceIn(0f, MAX_SCALE) ?: 1f
    }

    private fun map(transform: (Float) -> Float): PhotonPyramidScales = PhotonPyramidScales(
        transform(level1),
        transform(level2),
        transform(level3),
        transform(level4),
        transform(level5),
    )

    companion object {
        private const val MAX_SCALE = 16f
        val IDENTITY = PhotonPyramidScales()

        fun uniform(value: Float): PhotonPyramidScales = PhotonPyramidScales(
            level1 = value,
            level2 = value,
            level3 = value,
            level4 = value,
            level5 = value,
        ).normalized()
    }
}

/** Direct controls for the RAWmax full-resolution luma/chroma denoise stage. */
data class PhotonDenoiseTuning(
    val rawMax: PhotonRawMaxDenoiseTuning,
    val frequencyResponse: PhotonDenoiseFrequencyResponse = PhotonDenoiseFrequencyResponse.DEFAULT,
) {
    companion object {
        // GCam raw_finish_tuning chroma_median_filter_type for the low-frequency branch.
        const val CHROMA_MEDIAN_NONE = 0
        const val CHROMA_MEDIAN_DUAL_5_POINT = 1
        const val CHROMA_MEDIAN_DUAL_3_POINT = 2
    }
}

/** Constants in the denoise pyramid response `(responseOffset-cos²)+(cos+cosineOffset)²`. */
data class PhotonDenoiseFrequencyResponse(
    val responseOffset: Float = DEFAULT_RESPONSE_OFFSET,
    val cosineOffset: Float = -1f,
) {
    fun normalized(): PhotonDenoiseFrequencyResponse = copy(
        responseOffset = responseOffset.takeIf(Float::isFinite)?.coerceIn(-32f, 32f)
            ?: DEFAULT_RESPONSE_OFFSET,
        cosineOffset = cosineOffset.takeIf(Float::isFinite)?.coerceIn(-32f, 32f) ?: -1f,
    )

    companion object {
        const val DEFAULT_RESPONSE_OFFSET = 1f
        val DEFAULT = PhotonDenoiseFrequencyResponse()
    }
}

/** Classic Bayer Sabre covariance curves and packed precision-matrix ranges. */
data class PhotonSabreKernelTuning(
    val snrReferenceFrameCount: Float = 12f,
    val directionalScaleByEffectiveSnr: List<Pair<Float, Float>> = listOf(7.2f to 0.33f, 14.4f to 0.25f),
    val isotropicScaleByEffectiveSnr: List<Pair<Float, Float>> = listOf(5.4f to 4.2f, 11f to 4f, 27f to 3f),
    /** Null selects the adaptive threshold. A negative threshold suppresses weak-texture broadening. */
    val weakTextureBroadeningThreshold: Float? = null,
    val weakTextureBroadeningThresholdByEffectiveSnr: List<Pair<Float, Float>> = listOf(
        0.9f to 0.01f, 1f to 0.0012f, 3.6f to 0.0012f, 12.6f to 0.001f, 27f to 0.001f,
    ),
    val weakTextureBroadeningTransitionByEffectiveSnr: List<Pair<Float, Float>> = listOf(
        0.9f to 0.028f, 2.7f to 0.025f, 10.8f to 0.015f, 27f to 0.009f,
    ),
    val anisotropyScaleByEffectiveSnr: List<Pair<Float, Float>> = listOf(16f to 3f),
    val coherenceScaleByEffectiveSnr: List<Pair<Float, Float>> = listOf(16f to 1.5f),
    val filteredReferenceGuideMaxSnr: Float = 10f,
    val covarianceRedRange: ClosedFloatingPointRange<Float> = 0.3671880066f..24.8149185f,
    val covarianceGreenRange: ClosedFloatingPointRange<Float> = 0.3671880066f..26.0516777f,
    val covarianceBlueRange: ClosedFloatingPointRange<Float> = -6.9755706787f..7.0265216827f,
) {
    init {
        require(snrReferenceFrameCount.isFinite() && snrReferenceFrameCount > 0f)
        require(weakTextureBroadeningThreshold?.isFinite() != false)
        require(filteredReferenceGuideMaxSnr.isFinite())
        listOf(
            directionalScaleByEffectiveSnr, isotropicScaleByEffectiveSnr,
            weakTextureBroadeningThresholdByEffectiveSnr, weakTextureBroadeningTransitionByEffectiveSnr,
            anisotropyScaleByEffectiveSnr, coherenceScaleByEffectiveSnr,
        ).forEach(::requireSabreSnrCurve)
        require(
            listOf(
                directionalScaleByEffectiveSnr, isotropicScaleByEffectiveSnr,
                weakTextureBroadeningTransitionByEffectiveSnr, anisotropyScaleByEffectiveSnr,
            ).all { curve -> curve.all { it.second > 0f } },
        )
        require(listOf(covarianceRedRange, covarianceGreenRange, covarianceBlueRange).all {
            val width = it.endInclusive - it.start
            width.isFinite() && width > 0f
        })
    }
}

/** Green imbalance and coverage transition for Classic Bayer Resolve. */
data class PhotonSabreResolveTuning(
    val greenImbalanceRetentionByReferenceSnr: List<Pair<Float, Float>> = listOf(5f to 0f, 20f to 0.5f, 40f to 1f),
    val coverageByStackFrameCount: List<PhotonSabreResolveCoverage> = listOf(
        PhotonSabreResolveCoverage(1, 3f, 4f),
    ),
    val maximumDemosaicExposureRatio: Float = 1f,
    val missingDemosaicExposureRatio: Float = 1f,
) {
    init {
        requireSabreSnrCurve(greenImbalanceRetentionByReferenceSnr)
        require(greenImbalanceRetentionByReferenceSnr.all { it.second in 0f..1f })
        require(coverageByStackFrameCount.isNotEmpty())
        require(coverageByStackFrameCount.zipWithNext().all { (low, high) ->
            low.stackFrameCount < high.stackFrameCount
        })
        require(maximumDemosaicExposureRatio > 0f && maximumDemosaicExposureRatio <= 1f)
        require(missingDemosaicExposureRatio > 0f && missingDemosaicExposureRatio <= maximumDemosaicExposureRatio)
    }
}

/** Weighted frame coverage endpoints for blending demosaiced Bayer and accumulated RGB. */
data class PhotonSabreResolveCoverage(
    val stackFrameCount: Int,
    val fullDemosaicFrameCoverage: Float,
    val fullAccumulatedRgbFrameCoverage: Float,
) {
    init {
        require(stackFrameCount > 0)
        require(fullDemosaicFrameCoverage.isFinite() && fullDemosaicFrameCoverage >= 0f)
        require(fullAccumulatedRgbFrameCoverage.isFinite() && fullAccumulatedRgbFrameCoverage > fullDemosaicFrameCoverage)
    }
}

private fun requireSabreSnrCurve(points: List<Pair<Float, Float>>) {
    require(points.isNotEmpty() && points.all { (snr, value) -> snr.isFinite() && snr >= 0f && value.isFinite() })
    require(points.zipWithNext().all { (lower, upper) -> lower.first < upper.first })
}

/**
 * Shared absolute input contrast knots used by imported legacy sharpening profiles.
 * The GPU also uses this count for each native curve's knot buffer.
 */
internal val photonSharpenContrastKnots = listOf(
    0f, 0.0001f, 0.0002f, 0.0005f, 0.001f, 0.0015f, 0.00433333f, 0.008f,
    0.0088f, 0.01f, 0.014f, 0.02f, 0.024f, 0.03f, 1f, 1.405f,
    2f, 3f,
).also { knots ->
    require(knots.first() == 0f && knots.size >= 2)
    require(knots.zipWithNext().all { (low, high) -> high.isFinite() && low < high })
}

/** Sharpening defaults use FinishRaw SNR. Imported legacy responses use reference-frame SNR. */
data class PhotonSharpenTuning(
    val nodes: List<PhotonSharpenSnrNode>,
    val strengthScale: Float = 1f,
    val v25Nodes: List<PhotonV25SharpenSnrNode>? = null,
    val strengthScaleByResample: List<Pair<Float, Float>> = listOf(1f to 1f, 2f to 0.9f, 4f to 0.7f),
    val haloAttenuation: Float = 0.15f,
    val haloMaxResample: Float = 2f,
) {
    init {
        if (v25Nodes == null) {
            require(nodes.map(PhotonSharpenSnrNode::snr) == photonDetailSnrNodes) {
                "Legacy sharpen tuning must use the shared reference SNR nodes"
            }
        } else {
            require(nodes.isEmpty() && v25Nodes.map(PhotonV25SharpenSnrNode::snr) == photonV25SharpenSnrNodes)
        }
        require(strengthScale.isFinite() && strengthScale >= 0f)
        requirePhotonResampleCurve(strengthScaleByResample, 0f..1f)
        require(haloAttenuation in 0f..1f)
        require(haloMaxResample.isFinite() && haloMaxResample >= 1f)
    }
}

private fun requirePhotonResampleCurve(points: List<Pair<Float, Float>>, range: ClosedFloatingPointRange<Float>) {
    require(points.map { it.first } == listOf(1f, 2f, 4f) && points.all { it.second in range })
}

internal fun List<Pair<Float, Float>>.samplePhotonResampleCurve(scale: Float): Float {
    val upperIndex = indexOfFirst { it.first >= scale }
    if (upperIndex == 0) return first().second
    if (upperIndex < 0) return last().second
    val (lowerScale, lowerValue) = this[upperIndex - 1]
    val (upperScale, upperValue) = this[upperIndex]
    val fraction = (scale - lowerScale) / (upperScale - lowerScale)
    return lowerValue * (1f - fraction) + upperValue * fraction
}

/** Native V25 response at one FinishRaw SNR knot, ordered fine to coarse. */
data class PhotonV25SharpenSnrNode(val snr: Float, val bands: List<PhotonV25SharpenBand>) {
    init {
        require(snr.isFinite() && snr >= 0f)
        require(bands.size == 3)
    }
}

/** In sharpen_default.binarypb, the legibility knot is zero and the taper span and retention are 1. */
data class PhotonV25SharpenBand(val contrastGain: Float, val detailContrast: Float) {
    init {
        require(contrastGain.isFinite() && contrastGain >= 0f)
        require(detailContrast.isFinite() && detailContrast > 0f)
    }

    private val taperInput = detailContrast + 1f
    private val detailOutput = contrastGain * detailContrast
    private val taperOutput = detailOutput - detailContrast + taperInput

    // The two native (0, 0) knots coincide. The following four distinct knots preserve the response.
    internal val inputKnots = listOf(0f, detailContrast, taperInput, taperInput + 1f)
    internal val outputKnots = listOf(0f, detailOutput, taperOutput, taperOutput + 1f)
}

internal val photonV25SharpenSnrNodes = listOf(5f, 10f, 20f, 40f, 80f)

private fun photonV25SharpenTuning(): PhotonSharpenTuning {
    val fine = listOf(
        PhotonV25SharpenBand(1.6f, 0.05f),
        PhotonV25SharpenBand(2.5f, 0.05f),
        PhotonV25SharpenBand(3.2f, 0.05f),
        PhotonV25SharpenBand(5.2f, 0.02f),
        PhotonV25SharpenBand(4.7f, 0.02f),
    )
    val middle = listOf(
        PhotonV25SharpenBand(1.8f, 0.03f),
        PhotonV25SharpenBand(2.2f, 0.03f),
        PhotonV25SharpenBand(2.6f, 0.03f),
        PhotonV25SharpenBand(2.1f, 0.02f),
        PhotonV25SharpenBand(2.1f, 0.02f),
    )
    val coarse = listOf(
        PhotonV25SharpenBand(1.2f, 0.02f),
        PhotonV25SharpenBand(1.3f, 0.02f),
        PhotonV25SharpenBand(1.4f, 0.02f),
        PhotonV25SharpenBand(1.4f, 0.02f),
        PhotonV25SharpenBand(1.4f, 0.02f),
    )
    return PhotonSharpenTuning(
        nodes = emptyList(),
        v25Nodes = photonV25SharpenSnrNodes.mapIndexed { index, snr ->
            PhotonV25SharpenSnrNode(snr, listOf(fine[index], middle[index], coarse[index]))
        },
    )
}

/** Signed output minus input contrast for the three bands at each shared contrast knot. */
data class PhotonSharpenSnrNode(
    val snr: Float,
    val band0ContrastDelta: List<Float>,
    val band1ContrastDelta: List<Float>,
    val band2ContrastDelta: List<Float>,
) {
    init {
        for (band in listOf(band0ContrastDelta, band1ContrastDelta, band2ContrastDelta)) {
            require(band.size == photonSharpenContrastKnots.size)
            require(band.first() == 0f)
            require(band.indices.all {
                band[it].isFinite() && photonSharpenContrastKnots[it] + band[it] >= 0f
            })
        }
    }

    operator fun get(band: Int): List<Float> = when (band) {
        0 -> band0ContrastDelta
        1 -> band1ContrastDelta
        2 -> band2ContrastDelta
        else -> error("Invalid sharpening frequency index: $band")
    }
}

/** The previously bundled source curves used to complete partial imports of the old format. */
internal val photonLegacySharpenBands = listOf(
    listOf(
        PhotonSharpenPoint(lowInput = 0.006f, mainGain = 1.5f, lowGain = 2.5f, highGain = 3f),
        PhotonSharpenPoint(lowInput = 0.001f, mainGain = 1.6f, lowGain = 2.8f, highGain = 3.2f),
        PhotonSharpenPoint(lowInput = 0f, mainGain = 2.2f, lowGain = 2.2f, highGain = 3.5f),
    ),
    listOf(
        PhotonSharpenPoint(lowInput = 0.002f, mainGain = 1.2f, lowGain = 2f, highGain = 3f),
        PhotonSharpenPoint(lowInput = 0.0005f, mainGain = 1.4f, lowGain = 2.2f, highGain = 3f),
        PhotonSharpenPoint(lowInput = 0.0001f, mainGain = 0.6f, lowGain = 0.66f, highGain = 2.5f),
    ),
    listOf(
        PhotonSharpenPoint(lowInput = 0f, mainGain = 1f, lowGain = 1f, highGain = 1f),
        PhotonSharpenPoint(lowInput = 0f, mainGain = 1f, lowGain = 1f, highGain = 1f),
        PhotonSharpenPoint(lowInput = 0f, mainGain = 1f, lowGain = 1f, highGain = 1f),
    ),
)

internal fun photonLegacySharpenTuning(
    points: List<List<PhotonSharpenPoint>> = photonLegacySharpenBands,
): PhotonSharpenTuning {
    val (fineBand, middleBand, coarseBand) = points.map { (low, middle, high) ->
        PhotonSharpenBand(low, middle, high)
    }
    return PhotonSharpenTuning(photonDetailSnrNodes.map { snr ->
        PhotonSharpenSnrNode(
            snr = snr,
            band0ContrastDelta = fineBand.contrastDeltas(snr),
            band1ContrastDelta = middleBand.contrastDeltas(snr),
            band2ContrastDelta = coarseBand.contrastDeltas(snr),
        )
    })
}

/** Output-to-input contrast gains at the low, main and high knots of a source curve. */
internal data class PhotonSharpenPoint(
    val lowInput: Float,
    val mainGain: Float,
    val lowGain: Float? = null,
    val highGain: Float? = null,
)

private class PhotonSharpenBand(
    private val atSnr2: PhotonSharpenPoint,
    private val atSnr8: PhotonSharpenPoint,
    private val atSnr16: PhotonSharpenPoint,
) {
    fun contrastDeltas(snr: Float): List<Float> {
        // The first Sabre bank uses these fixed main/high contrast inputs.
        val mainInput = 0.02f
        val highInput = 0.03f
        val lower = if (snr <= 8f) atSnr2 else atSnr8
        val upper = if (snr <= 8f) atSnr8 else atSnr16
        val fraction = if (snr <= 8f) (snr - 2f) / 6f else ((snr - 8f) / 8f).coerceAtMost(1f)
        val lowInput = interpolate(lower.lowInput, upper.lowInput, fraction)
        val lowOutput = interpolate(
            lower.lowInput * (lower.lowGain ?: lowContrastGain(lower.mainGain)),
            upper.lowInput * (upper.lowGain ?: lowContrastGain(upper.mainGain)),
            fraction,
        )
        val lowerMainOutput = lower.mainGain * mainInput
        val upperMainOutput = upper.mainGain * mainInput
        val mainOutput = interpolate(lowerMainOutput, upperMainOutput, fraction)
        val highOutput = if (lower.highGain == null && upper.highGain == null) {
            mainOutput - mainInput + highInput
        } else {
            interpolate(
                lower.highGain?.times(highInput) ?: (lowerMainOutput - mainInput + highInput),
                upper.highGain?.times(highInput) ?: (upperMainOutput - mainInput + highInput),
                fraction,
            )
        }
        return photonSharpenContrastKnots.map { input ->
            when {
                input <= 0f -> 0f
                input < lowInput -> lowOutput * (input / lowInput) - input
                input < mainInput -> interpolate(
                    lowOutput, mainOutput, (input - lowInput) / (mainInput - lowInput),
                ) - input
                input < highInput -> interpolate(
                    mainOutput, highOutput, (input - mainInput) / (highInput - mainInput),
                ) - input
                else -> highOutput - highInput
            }
        }
    }

    private fun lowContrastGain(mainGain: Float): Float =
        if (mainGain < 1f) (2f * mainGain).coerceAtMost(1f) else (0.5f * mainGain).coerceAtLeast(1f)

    private fun interpolate(low: Float, high: Float, fraction: Float): Float =
        low * (1f - fraction) + high * fraction
}
