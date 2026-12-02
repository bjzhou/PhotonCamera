package com.hinnka.mycamera.processor

import com.hinnka.mycamera.raw.RawNoiseProfileManager

internal val photonDetailSnrNodes = listOf(4f, 8f, 16f, 32f, 48f, 64f)

/** Source of truth for the RAW fusion, reconstruction, denoise and sharpening presets. */
object PhotonCoreImagingTuning {
    val currentApp = PhotonImagingProfile(
        sabreKernel = PhotonSabreKernelTuning(
            weakTextureBroadeningThreshold = -1f,
            coherenceScaleByEffectiveSnr = listOf(16f to 0.05f),
        ),
        sabreResolve = PhotonSabreResolveTuning(),
        noiseModel = PhotonNoiseModelTuning(
            stackDenoiseNoiseSource = PhotonStackDenoiseNoiseSource.PROPAGATED,
            sabreCorrelationSpectrumScale = 1f,
        ),
        denoise = PhotonDenoiseTuning(
            rawMax = photonRawMaxDenoise(),
            lumaStrengthScale = PhotonPyramidScales.uniform(0.3125f),
            lumaReconstructionBlendScale = PhotonPyramidScales.uniform(0.125f),
            lumaOutlierDistanceScale = PhotonPyramidScales.uniform(0.8125f),
            chromaStrengthScale = PhotonPyramidScales.uniform(0.125f),
            frequencyResponse = PhotonDenoiseFrequencyResponse(responseOffset = 6.5f),
        ),
        sharpen = photonSharpenTuning(),
    )

    val active = currentApp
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
    /** Null lets the capture use the noise profile selected in camera settings. */
    val fixedCaptureNoiseProfileId: String? = null,
    val stackDenoiseNoiseSource: PhotonStackDenoiseNoiseSource = PhotonStackDenoiseNoiseSource.OBSERVED,
    val missingReferenceSignal: Float = 0.18f,
    /** Seed for an unmeasured 128-bin noise spectrum. */
    val defaultSpectrumSeed: Float = 1f,
    /** Gain of the separable spectrum before normalization of Sabre's merged variance. */
    val sabreCorrelationSpectrumScale: Float = 1f,
    val sabreMergedVarianceScaleByReferenceSnr: List<Pair<Float, Float>> =
        listOf(0.5f to 0.8f, 4f to 1f, 10f to 0.7f),
) {
    init {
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

private fun photonRawMaxDenoise() = PhotonRawMaxDenoiseTuning(
    sabreLuma = listOf(
        PhotonLumaDenoiseLevels( // SNR 4
            strength = PhotonPyramidScales(0.25f, 0.6875f, 0.15625f, 0.515625f, 0.21875f),
            reconstructionBlend = PhotonPyramidScales(0.3125f, 0.3125f, 0.3125f, 0.3125f, 0.3125f),
            outlierDistance = PhotonPyramidScales(0.5151604f, 0.18844785f, 0.19883858f, 0.19362228f, 0.28216326f),
        ),
        PhotonLumaDenoiseLevels( // SNR 8
            strength = PhotonPyramidScales(0.24375f, 0.68125004f, 0.15f, 0.4625f, 0.1875f),
            reconstructionBlend = PhotonPyramidScales(0.3125f, 0.3125f, 0.3125f, 0.3125f, 0.3125f),
            outlierDistance = PhotonPyramidScales(0.49399844f, 0.2109969f, 0.21139964f, 0.23744334f, 0.32031026f),
        ),
        PhotonLumaDenoiseLevels( // SNR 16
            strength = PhotonPyramidScales(0.22708333f, 0.6645833f, 0.13333334f, 0.32083333f, 0.10416666f),
            reconstructionBlend = PhotonPyramidScales(0.3125f, 0.3125f, 0.3125f, 0.3125f, 0.3125f),
            outlierDistance = PhotonPyramidScales(0.43756643f, 0.2711277f, 0.24489574f, 0.35429952f, 0.42203552f),
        ),
        PhotonLumaDenoiseLevels( // SNR 32
            strength = PhotonPyramidScales(0.246875f, 0.33749998f, 0.10625f, 0.18568751f, 0.04375f),
            reconstructionBlend = PhotonPyramidScales(0.3125f, 0.3125f, 0.3125f, 0.3125f, 0.3125f),
            outlierDistance = PhotonPyramidScales(0.4771388f, 0.42619732f, 0.33501172f, 0.34204027f, 0.22706357f),
        ),
        PhotonLumaDenoiseLevels( // SNR 48
            strength = PhotonPyramidScales(0.303f, 0.125f, 0.09375f, 0.14281249f, 0.03125f),
            reconstructionBlend = PhotonPyramidScales(0.3125f, 0.3125f, 0.3125f, 0.3125f, 0.3125f),
            outlierDistance = PhotonPyramidScales(0.52233106f, 0.50953346f, 0.38392365f, 0.2949154f, 0.063173875f),
        ),
        PhotonLumaDenoiseLevels( // SNR 64
            strength = PhotonPyramidScales(0.303f, 0.125f, 0.09375f, 0.14281249f, 0.03125f),
            reconstructionBlend = PhotonPyramidScales(0.3125f, 0.3125f, 0.3125f, 0.3125f, 0.3125f),
            outlierDistance = PhotonPyramidScales(0.52233106f, 0.50953346f, 0.38392365f, 0.2949154f, 0.063173875f),
        ),
    ),
    spatialLuma = listOf(
        PhotonLumaDenoiseLevels( // SNR 4
            strength = PhotonPyramidScales(0.46875f, 0.41250002f, 0.221875f, 0.1875f, 0.25f),
            reconstructionBlend = PhotonPyramidScales(0.0125f, 0.0125f, 0.00625f, 0.00625f, 0f),
            outlierDistance = PhotonPyramidScales(0.5151604f, 0.18844785f, 0.19883858f, 0.19362228f, 0.28216326f),
        ),
        PhotonLumaDenoiseLevels( // SNR 8
            strength = PhotonPyramidScales(0.4325f, 0.38156253f, 0.22f, 0.18f, 0.23500001f),
            reconstructionBlend = PhotonPyramidScales(0.012500001f, 0.012500001f, 0.0075000003f, 0.0068750004f, 0f),
            outlierDistance = PhotonPyramidScales(0.49399844f, 0.2109969f, 0.21139964f, 0.23744334f, 0.32031026f),
        ),
        PhotonLumaDenoiseLevels( // SNR 16
            strength = PhotonPyramidScales(0.33583337f, 0.2990625f, 0.21499999f, 0.16f, 0.19500001f),
            reconstructionBlend = PhotonPyramidScales(0.0125f, 0.0125f, 0.010833334f, 0.008541667f, 0f),
            outlierDistance = PhotonPyramidScales(0.43756643f, 0.2711277f, 0.24489574f, 0.35429952f, 0.42203552f),
        ),
        PhotonLumaDenoiseLevels( // SNR 32
            strength = PhotonPyramidScales(0.38762504f, 0.27f, 0.1525f, 0.13499999f, 0.1225f),
            reconstructionBlend = PhotonPyramidScales(0.01625f, 0.0125f, 0.0125f, 0.01125f, 0f),
            outlierDistance = PhotonPyramidScales(0.4771388f, 0.42619732f, 0.33501172f, 0.34204027f, 0.22706357f),
        ),
        PhotonLumaDenoiseLevels( // SNR 48
            strength = PhotonPyramidScales(0.454375f, 0.278125f, 0.112500004f, 0.125f, 0.0875f),
            reconstructionBlend = PhotonPyramidScales(0.01875f, 0.0125f, 0.0125f, 0.0125f, 0f),
            outlierDistance = PhotonPyramidScales(0.52233106f, 0.50953346f, 0.38392365f, 0.2949154f, 0.063173875f),
        ),
        PhotonLumaDenoiseLevels( // SNR 64
            strength = PhotonPyramidScales(0.454375f, 0.278125f, 0.112500004f, 0.125f, 0.0875f),
            reconstructionBlend = PhotonPyramidScales(0.01875f, 0.0125f, 0.0125f, 0.0125f, 0f),
            outlierDistance = PhotonPyramidScales(0.52233106f, 0.50953346f, 0.38392365f, 0.2949154f, 0.063173875f),
        ),
    ),
    chroma = listOf(
        PhotonChromaDenoiseLevels( // SNR 4
            strength = PhotonPyramidScales(0.625f, 0.625f, 0.625f, 0.21875f, 0.3125f),
            outlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f),
        ),
        PhotonChromaDenoiseLevels( // SNR 8
            strength = PhotonPyramidScales(0.625f, 0.625f, 0.55f, 0.125f, 0.2125f),
            outlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f),
        ),
        PhotonChromaDenoiseLevels( // SNR 16
            strength = PhotonPyramidScales(0.625f, 0.55f, 0.5f, 0.11f, 0.15f),
            outlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f),
        ),
        PhotonChromaDenoiseLevels( // SNR 32
            strength = PhotonPyramidScales(0.625f, 0.5f, 0.5f, 0.1f, 0.125f),
            outlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f),
        ),
        PhotonChromaDenoiseLevels( // SNR 48
            strength = PhotonPyramidScales(0.625f, 0.5f, 0.5f, 0.1f, 0.125f),
            outlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f),
        ),
        PhotonChromaDenoiseLevels( // SNR 64
            strength = PhotonPyramidScales(0.625f, 0.5f, 0.5f, 0.1f, 0.125f),
            outlierThreshold = PhotonPyramidScales(0f, 5f, 5f, 4f, 4f),
        ),
    ),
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
 * Shared absolute input contrast knots for both sharpening profiles and all three bands.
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
private fun photonSharpenTuning(): PhotonSharpenTuning {
    val zeroDelta = List(photonSharpenContrastKnots.size) { 0f }
    val highSnr = PhotonSharpenSnrNode(
        snr = 16f,
        band0ContrastDelta = listOf(
            0f, 0.00035234375f, 0.0007046875f, 0.0017617188f, 0.0035234375f, 0.0052851564f, 0.015268218f,
            0.0281875f, 0.03100625f, 0.035234373f, 0.04932813f, 0.070468746f, 0.07201563f, 0.07433594f,
            0.07433594f, 0.07433594f, 0.07433594f, 0.07433594f,
        ),
        band1ContrastDelta = listOf(
            0f, -0.000030507812f, -0.000062958934f, -0.00016031231f, -0.00032256794f, -0.00048482354f, -0.0014042708f,
            -0.0025941466f, -0.0028537554f, -0.0032431688f, -0.004541214f, -0.006488281f, -0.004941406f, -0.002621094f,
            -0.002621094f, -0.002621094f, -0.002621094f, -0.002621094f,
        ),
        band2ContrastDelta = zeroDelta,
    )
    return PhotonSharpenTuning(
        nodes = listOf(
            PhotonSharpenSnrNode(
                snr = 4f,
                band0ContrastDelta = listOf(
                    0f, 0.00001289062f, 0.00002578124f, 0.00006445312f, 0.00012890623f, 0.00019335929f, 0.00055859314f,
                    0.003525266f, 0.0041725393f, 0.00514345f, 0.00837982f, 0.013234373f, 0.014781248f, 0.017101558f,
                    0.017101558f, 0.017101558f, 0.017101558f, 0.017101558f,
                ),
                band1ContrastDelta = listOf(
                    0f, 0.00001289062f, 0.00002578124f, 0.00006445312f, 0.00012890623f, 0.00019335936f, 0.0013614494f,
                    0.0028730987f, 0.0032029126f, 0.0036976333f, 0.0053467047f, 0.00782031f, 0.009367186f, 0.011687499f,
                    0.011687499f, 0.011687499f, 0.011687499f, 0.011687499f,
                ),
                band2ContrastDelta = zeroDelta,
            ),
            PhotonSharpenSnrNode(
                snr = 8f,
                band0ContrastDelta = listOf(
                    0f, 0.000012890626f, 0.000025781252f, 0.00006445314f, 0.00012890628f, 0.0005144942f, 0.0026994897f,
                    0.0055271373f, 0.0061440784f, 0.007069489f, 0.010154193f, 0.014781248f, 0.016328124f, 0.018648433f,
                    0.018648433f, 0.018648433f, 0.018648433f, 0.018648433f,
                ),
                band1ContrastDelta = listOf(
                    0f, 0.000012890626f, 0.000025781252f, 0.00006445314f, 0.0003029848f, 0.00054151635f, 0.0018931939f,
                    0.0036424284f, 0.0040240786f, 0.004596554f, 0.006504807f, 0.0093671875f, 0.010914061f, 0.013234373f,
                    0.013234373f, 0.013234373f, 0.013234373f, 0.013234373f,
                ),
                band2ContrastDelta = zeroDelta,
            ),
            highSnr,
            highSnr.copy(snr = 32f),
            highSnr.copy(snr = 48f),
            highSnr.copy(snr = 64f),
        ),
    )
}
