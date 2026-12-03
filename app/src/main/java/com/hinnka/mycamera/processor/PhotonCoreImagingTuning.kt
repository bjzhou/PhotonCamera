package com.hinnka.mycamera.processor

import com.hinnka.mycamera.raw.RawNoiseProfileManager

internal val photonDetailSnrNodes = listOf(4f, 8f, 16f, 32f, 48f, 64f)

enum class PhotonSensorSizeGroup {
    SMALL, MEDIUM, LARGE;

    companion object {
        // Rounded geometric midpoints between the 24.5, 62.94 and 128 mm² reference sensors.
        private const val MEDIUM_MIN_AREA_MM2 = 40f
        private const val LARGE_MIN_AREA_MM2 = 90f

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

/** Source of truth for the RAW fusion, reconstruction, denoise and sharpening presets. */
object PhotonCoreImagingTuning {
    const val DEFAULT_CAPTURE_NOISE_PROFILE_ID = RawNoiseProfileManager.LGV50_PROFILE_ID
    internal val defaultSensorSizeGroup = PhotonSensorSizeGroup.MEDIUM
    internal val defaultProfile: PhotonImagingProfile
        get() = forSensorSizeGroup(defaultSensorSizeGroup)
    internal val singleImageDenoiseFrequencyResponse = PhotonDenoiseFrequencyResponse()

    // main (slot 0), ultrawide (slot 1), telephoto (slots 2 and 3).
    private val largeSensor by lazy {
        photonDetailProfile(
            coherenceScale = 3f,
            correlationSpectrumScale = 0.5f,
            lumaStrengthScale = 0.15625f,
            fineChromaStrengthScale = 2f,
            coarseChromaStrengthScale = 0.75f,
            sharpenMainGainScale = 0.875f,
            sharpenContrastAmount = 0.453125f,
            middleBandHighSnrMainGain = 0.15f,
        )
    }
    private val mediumSensor by lazy {
        photonDetailProfile(
            coherenceScale = 3f,
            correlationSpectrumScale = 1.125f,
            lumaStrengthScale = 0.203125f,
            fineChromaStrengthScale = 8f,
            coarseChromaStrengthScale = 3f,
            sharpenMainGainScale = 1.125f,
            sharpenContrastAmount = 0.40625f,
            middleBandHighSnrMainGain = 0.25f,
        )
    }
    private val smallSensor by lazy {
        photonDetailProfile(
            coherenceScale = 0.05f,
            correlationSpectrumScale = 1f,
            lumaStrengthScale = 0.203125f,
            fineChromaStrengthScale = 3f,
            coarseChromaStrengthScale = 1f,
            sharpenMainGainScale = 1.375f,
            sharpenContrastAmount = 0.453125f,
            middleBandHighSnrMainGain = 0.20f,
        )
    }

    internal fun forSensorSizeGroup(group: PhotonSensorSizeGroup?): PhotonImagingProfile = when (group ?: defaultSensorSizeGroup) {
        PhotonSensorSizeGroup.LARGE -> largeSensor
        PhotonSensorSizeGroup.MEDIUM -> mediumSensor
        PhotonSensorSizeGroup.SMALL -> smallSensor
    }

    private fun photonDetailProfile(
        coherenceScale: Float,
        correlationSpectrumScale: Float,
        lumaStrengthScale: Float,
        fineChromaStrengthScale: Float,
        coarseChromaStrengthScale: Float,
        sharpenMainGainScale: Float,
        sharpenContrastAmount: Float,
        middleBandHighSnrMainGain: Float,
    ): PhotonImagingProfile = PhotonImagingProfile(
        sabreKernel = PhotonSabreKernelTuning(
            weakTextureBroadeningThreshold = -31f,
            // The source patches the value of a single-node curve, so its SNR has no effect.
            coherenceScaleByEffectiveSnr = listOf(16f to coherenceScale),
        ),
        sabreResolve = PhotonSabreResolveTuning(),
        noiseModel = PhotonNoiseModelTuning(
            stackDenoiseNoiseSource = PhotonStackDenoiseNoiseSource.PROPAGATED,
            sabreCorrelationSpectrumScale = correlationSpectrumScale,
            sabreMergedVarianceLowerNodeWeight = 2f,
        ),
        denoise = PhotonDenoiseTuning(
            rawMax = photonRawMaxDenoise(lumaStrengthScale, fineChromaStrengthScale, coarseChromaStrengthScale),
            lumaStrengthScale = PhotonPyramidScales.uniform(0.3125f),
            lumaReconstructionBlendScale = PhotonPyramidScales.uniform(0.125f),
            lumaOutlierDistanceScale = PhotonPyramidScales.uniform(0.8125f),
            chromaStrengthScale = PhotonPyramidScales.uniform(0.125f),
            frequencyResponse = PhotonDenoiseFrequencyResponse(responseOffset = 0f),
        ),
        sharpen = photonSharpenTuning(sharpenMainGainScale, sharpenContrastAmount, middleBandHighSnrMainGain),
    )
}

data class PhotonImagingProfile(
    val sabreKernel: PhotonSabreKernelTuning,
    val sabreResolve: PhotonSabreResolveTuning,
    val noiseModel: PhotonNoiseModelTuning,
    val denoise: PhotonDenoiseTuning,
    val sharpen: PhotonSharpenTuning,
)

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

/** Absolute kernel parameters ordered by [photonDetailSnrNodes], fine to coarse within each row. */
data class PhotonRawMaxDenoiseTuning(
    val sabreLuma: List<PhotonLumaDenoiseLevels>,
    val spatialLuma: List<PhotonLumaDenoiseLevels>,
    val chroma: List<PhotonChromaDenoiseLevels>,
) {
    init {
        require(listOf(sabreLuma, spatialLuma, chroma).all { it.size == photonDetailSnrNodes.size })
    }
}

data class PhotonLumaDenoiseLevels(
    val strength: PhotonPyramidScales,
    val reconstructionBlend: PhotonPyramidScales,
    val outlierDistance: PhotonPyramidScales,
)

data class PhotonChromaDenoiseLevels(
    val strength: PhotonPyramidScales,
    val outlierThreshold: PhotonPyramidScales,
)

private fun photonRawMaxDenoise(
    lumaStrengthScale: Float,
    fineChromaStrengthScale: Float,
    coarseChromaStrengthScale: Float,
): PhotonRawMaxDenoiseTuning {
    // Sabre luma at SNR 5 / 20 / 40, resampled onto photonDetailSnrNodes.
    val lowSabreStrength = PhotonPyramidScales.uniform(0.05f)
    val sabreStrength = listOf(
        lowSabreStrength,
        PhotonPyramidScales(0.54f, 0.44f, 0.46f, 0.78f, 0.61f),
        PhotonPyramidScales(1.8466667f, 1.48f, 1.5533333f, 2.7266667f, 2.1033332f),
        PhotonPyramidScales(1.03f, 0.83f, 0.87f, 1.51f, 1.17f),
        lowSabreStrength,
        lowSabreStrength,
    )
    // Default spatial luma resampled onto the same six nodes.
    val highSpatialStrength = PhotonPyramidScales(1.454f, 0.89f, 0.36f, 0.4f, 0.28f)
    val spatialStrength = listOf(
        PhotonPyramidScales(1.5f, 1.32f, 0.71f, 0.6f, 0.8f),
        PhotonPyramidScales(1.384f, 1.221f, 0.704f, 0.576f, 0.752f),
        PhotonPyramidScales(1.0746667f, 0.957f, 0.688f, 0.512f, 0.624f),
        PhotonPyramidScales(1.2404f, 0.864f, 0.488f, 0.432f, 0.392f),
        highSpatialStrength,
        highSpatialStrength,
    )
    val highChromaStrength = PhotonPyramidScales(5f, 2f, 2f, 0f, 0f)
    val chromaStrength = listOf(
        PhotonPyramidScales(5f, 5f, 5f, 1.75f, 2.5f),
        PhotonPyramidScales(5f, 3.2f, 3.2f, 0.7f, 1.1f),
        PhotonPyramidScales(5f, 2f, 2f, 0.2f, 0.2f),
        highChromaStrength,
        highChromaStrength,
        highChromaStrength,
    )
    val zeroLumaReconstructionBlend = PhotonPyramidScales.uniform(0f)
    val zeroLumaOutlierDistance = PhotonPyramidScales.uniform(0f)
    val chromaOutlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f)
    fun lumaLevels(strength: PhotonPyramidScales) = PhotonLumaDenoiseLevels(
        strength = strength.scale(lumaStrengthScale, lumaStrengthScale),
        reconstructionBlend = zeroLumaReconstructionBlend,
        outlierDistance = zeroLumaOutlierDistance,
    )
    return PhotonRawMaxDenoiseTuning(
        sabreLuma = sabreStrength.map(::lumaLevels),
        spatialLuma = spatialStrength.map(::lumaLevels),
        chroma = chromaStrength.map { strength ->
            PhotonChromaDenoiseLevels(
                strength = strength.scale(fineChromaStrengthScale, coarseChromaStrengthScale),
                outlierThreshold = chromaOutlierThreshold,
            )
        },
    )
}

private fun PhotonPyramidScales.scale(fine: Float, coarse: Float) = PhotonPyramidScales(
    level1 * fine, level2 * fine, level3 * fine, level4 * fine, level5 * coarse,
)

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

/** Direct controls for the full-resolution luma/chroma denoise stage. */
data class PhotonDenoiseTuning(
    val rawMax: PhotonRawMaxDenoiseTuning,
    // Single-image controls are applied to the shared default assets.
    val lumaStrengthScale: PhotonPyramidScales = PhotonPyramidScales.IDENTITY,
    /** Scales the blend of reconstructed luma into the filtered result at each level. */
    val lumaReconstructionBlendScale: PhotonPyramidScales = PhotonPyramidScales.IDENTITY,
    val lumaOutlierDistanceScale: PhotonPyramidScales = PhotonPyramidScales.IDENTITY,
    val chromaStrengthScale: PhotonPyramidScales = PhotonPyramidScales.IDENTITY,
    val frequencyResponse: PhotonDenoiseFrequencyResponse = PhotonDenoiseFrequencyResponse.DEFAULT,
    /**
     * GCam raw_finish_tuning chroma_median_filter_type of the low-frequency branch:
     * 0 none (GCam's default), 1 dual_5_point, 2 dual_3_point (the type GCam's sensor
     * tunings enable most often).
     */
    val chromaMedianFilterType: Int = CHROMA_MEDIAN_DUAL_3_POINT,
) {
    fun normalized(): PhotonDenoiseTuning = copy(
        lumaStrengthScale = lumaStrengthScale.normalized(),
        lumaReconstructionBlendScale = lumaReconstructionBlendScale.normalized(),
        lumaOutlierDistanceScale = lumaOutlierDistanceScale.normalized(),
        chromaStrengthScale = chromaStrengthScale.normalized(),
        frequencyResponse = frequencyResponse.normalized(),
        chromaMedianFilterType = chromaMedianFilterType.coerceIn(
            CHROMA_MEDIAN_NONE,
            CHROMA_MEDIAN_DUAL_3_POINT,
        ),
    )

    companion object {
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
 * Shared absolute input contrast knots for every sharpening profile and all three bands.
 * This is the union of the resampled source breakpoints. The GPU extrapolates with slope 1
 * beyond the last response point.
 */
internal val photonSharpenContrastKnots = listOf(
    0f, 0.0001f, 0.0002f, 0.0005f, 0.001f, 0.0015f, 0.00433333f, 0.008f,
    0.0088f, 0.01f, 0.014f, 0.02f, 0.024f, 0.03f, 1f, 1.405f,
    2f, 3f,
).also { knots ->
    require(knots.first() == 0f && knots.size >= 2)
    require(knots.zipWithNext().all { (low, high) -> high.isFinite() && low < high })
}

/** Effective sharpening response at the shared linear reference-frame SNR nodes. */
data class PhotonSharpenTuning(val nodes: List<PhotonSharpenSnrNode>) {
    init {
        require(nodes.map(PhotonSharpenSnrNode::snr) == photonDetailSnrNodes) {
            "Sharpen tuning must use the shared reference SNR nodes"
        }
    }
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

private fun photonSharpenTuning(
    mainGainScale: Float,
    contrastAmount: Float,
    middleBandHighSnrMainGain: Float,
): PhotonSharpenTuning {
    val fineBand = PhotonSharpenBand(
        PhotonSharpenPoint(0.006f, 2.5f),
        PhotonSharpenPoint(0.001f, 2.8f),
        PhotonSharpenPoint(0f, 4f),
    )
    val middleBand = PhotonSharpenBand(
        PhotonSharpenPoint(0.002f, 1.8f),
        PhotonSharpenPoint(0.0005f, 2.1f),
        PhotonSharpenPoint(0.0001f, middleBandHighSnrMainGain),
    )
    val zeroDelta = List(photonSharpenContrastKnots.size) { 0f }
    return PhotonSharpenTuning(photonDetailSnrNodes.map { snr ->
        PhotonSharpenSnrNode(
            snr = snr,
            band0ContrastDelta = fineBand.contrastDeltas(snr, mainGainScale, contrastAmount),
            band1ContrastDelta = middleBand.contrastDeltas(snr, mainGainScale, contrastAmount),
            band2ContrastDelta = zeroDelta,
        )
    })
}

private data class PhotonSharpenPoint(val lowInput: Float, val mainGain: Float)

private class PhotonSharpenBand(
    private val atSnr2: PhotonSharpenPoint,
    private val atSnr8: PhotonSharpenPoint,
    private val atSnr16: PhotonSharpenPoint,
) {
    fun contrastDeltas(snr: Float, mainGainScale: Float, contrastAmount: Float): List<Float> {
        val lowContrastGainLimit = 5f
        // The first Sabre bank uses these fixed main/high contrast inputs.
        val mainInput = 0.02f
        val highInput = 0.03f
        val lower = if (snr <= 8f) atSnr2 else atSnr8
        val upper = if (snr <= 8f) atSnr8 else atSnr16
        val fraction = if (snr <= 8f) (snr - 2f) / 6f else ((snr - 8f) / 8f).coerceAtMost(1f)
        val lowerMainGain = lower.mainGain * mainGainScale
        val upperMainGain = upper.mainGain * mainGainScale
        val lowInput = interpolate(lower.lowInput, upper.lowInput, fraction)
        val lowOutput = interpolate(
            lower.lowInput * (2f * lowerMainGain).coerceAtMost(lowContrastGainLimit),
            upper.lowInput * (2f * upperMainGain).coerceAtMost(lowContrastGainLimit),
            fraction,
        )
        val mainOutput = interpolate(lowerMainGain * mainInput, upperMainGain * mainInput, fraction)
        val highOutput = mainOutput - mainInput + highInput * lowContrastGainLimit
        return photonSharpenContrastKnots.map { input ->
            val delta = when {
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
            contrastAmount * delta
        }
    }

    private fun interpolate(low: Float, high: Float, fraction: Float): Float =
        low * (1f - fraction) + high * fraction
}
