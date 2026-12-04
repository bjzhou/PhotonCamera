package com.hinnka.mycamera.processor

/** Native binarypb values used when an authored curve or Android assets are unavailable. */
internal fun photonRawMaxDenoise() = PhotonRawMaxDenoiseTuning(
    sabreLuma = listOf(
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
    spatialLuma = listOf(
        PhotonDenoisePoint(
            snr = 5f,
            strength = listOf(1.5f, 1.32f, 0.71f, 0.6f, 0.8f),
            revertFactor = listOf(0.1f, 0.1f, 0.05f, 0.05f, 0f),
            outlierDistance = listOf(0.6340436f, 0.23193581f, 0.24472441f, 0.23830435f, 0.34727788f),
        ),
        PhotonDenoisePoint(
            snr = 20f,
            strength = listOf(0.92f, 0.825f, 0.68f, 0.48f, 0.56f),
            revertFactor = listOf(0.1f, 0.1f, 0.1f, 0.075f, 0f),
            outlierDistance = listOf(0.5038159f, 0.3706992f, 0.32202312f, 0.5079724f, 0.58202845f),
        ),
        PhotonDenoisePoint(
            snr = 40f,
            strength = listOf(1.454f, 0.89f, 0.36f, 0.4f, 0.28f),
            revertFactor = listOf(0.15f, 0.1f, 0.1f, 0.1f, 0f),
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
)

private fun nativeChromaPoint(snr: Float, strength: List<Float>) = PhotonDenoisePoint(
    snr = snr,
    strength = strength,
    revertFactor = listOf(0f, 0f, 0f, 0f, 0f),
    outlierDistance = listOf(0f, 5f, 5f, 4f, 4f),
)
