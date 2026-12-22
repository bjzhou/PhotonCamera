package com.hinnka.mycamera.processor

/** Native fallback curves used when an authored curve or Android assets are unavailable. */
internal fun photonRawMaxDenoise() = PhotonRawDenoiseTuning(
    luma = listOf(
        PhotonDenoisePoint(
            snr = 5f,
            strength = listOf(1.2f, 1.1f, 1.2f, 1.1f, 1f),
            revertFactor = listOf(0.15f, 0.1f, 0.08f, 0.12f, 0f),
            outlierDistance = listOf(0.6340436f, 0.23193581f, 0.24472441f, 0.23830435f, 0.34727788f),
        ),
        PhotonDenoisePoint(
            snr = 20f,
            strength = listOf(1.2f, 1f, 1f, 0.7f, 0.1f),
            revertFactor = listOf(0.15f, 0.1f, 0.1f, 0.14f, 0f),
            outlierDistance = listOf(0.5038159f, 0.3706992f, 0.32202312f, 0.5079724f, 0.58202845f),
        ),
        PhotonDenoisePoint(
            snr = 40f,
            strength = listOf(1.2f, 0.7f, 0.4012414f, 0.55654716f, 0.3794141f),
            revertFactor = listOf(0.2f, 0.1f, 0.1f, 0.1f, 0f),
            outlierDistance = listOf(0.642869f, 0.6271181f, 0.47252142f, 0.36297283f, 0.07775246f),
        ),
    ),
    chroma = listOf(
        nativeChromaPoint(1f, listOf(5f, 5f, 5f, 4f, 4f)),
        nativeChromaPoint(5f, listOf(5f, 5f, 5f, 1f, 2f)),
        nativeChromaPoint(10f, listOf(5f, 5f, 4f, 1f, 1.5f)),
        nativeChromaPoint(20f, listOf(5f, 4f, 4f, 0.8f, 1f)),
    ),
    filterNoiseVarianceScale = 1f,
    chromaMedianFilterType = PhotonDenoiseTuning.CHROMA_MEDIAN_NONE,
)

/** Native per-SNR, 5-level pyramid denoise curves for single-frame RAW and bitmap denoise. */
internal fun photonSingleFrameDenoise() = PhotonRawDenoiseTuning(
    luma = listOf(
        PhotonDenoisePoint(
            snr = 5f,
            strength = listOf(0.46875f, 0.4125f, 0.221875f, 0.1875f, 0.25f),
            revertFactor = listOf(0.0125f, 0.0125f, 0.00625f, 0.00625f, 0f),
            outlierDistance = listOf(0.5151604f, 0.18844785f, 0.19883858f, 0.19362229f, 0.28216326f),
        ),
        PhotonDenoisePoint(
            snr = 20f,
            strength = listOf(0.2875f, 0.2578125f, 0.2125f, 0.15f, 0.175f),
            revertFactor = listOf(0.0125f, 0.0125f, 0.0125f, 0.009375f, 0f),
            outlierDistance = listOf(0.40935042f, 0.3011931f, 0.26164377f, 0.41272756f, 0.47289813f),
        ),
        PhotonDenoisePoint(
            snr = 40f,
            strength = listOf(0.454375f, 0.278125f, 0.1125f, 0.125f, 0.0875f),
            revertFactor = listOf(0.01875f, 0.0125f, 0.0125f, 0.0125f, 0f),
            outlierDistance = listOf(0.52233106f, 0.50953346f, 0.38392365f, 0.29491544f, 0.063173875f),
        ),
    ),
    chroma = listOf(
        nativeChromaPoint(1f, listOf(0.625f, 0.625f, 0.625f, 0.5f, 0.5f)),
        nativeChromaPoint(5f, listOf(0.625f, 0.625f, 0.625f, 0.125f, 0.25f)),
        nativeChromaPoint(10f, listOf(0.625f, 0.625f, 0.5f, 0.125f, 0.1875f)),
        nativeChromaPoint(20f, listOf(0.625f, 0.5f, 0.5f, 0.1f, 0.125f)),
    ),
    filterNoiseVarianceScale = 1f,
    chromaMedianFilterType = PhotonDenoiseTuning.CHROMA_MEDIAN_DUAL_3_POINT,
)

private fun nativeChromaPoint(snr: Float, strength: List<Float>) = PhotonDenoisePoint(
    snr = snr,
    strength = strength,
    revertFactor = listOf(0f, 0f, 0f, 0f, 0f),
    outlierDistance = listOf(0f, 5f, 5f, 4f, 4f),
)
