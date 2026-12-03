package com.hinnka.mycamera.processor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotonCoreImagingTuningTest {
    @Test
    fun domainControlsKeepIndependentFixedLayouts() {
        val tuning = PhotonDenoiseTuning(
            rawMax = PhotonCoreImagingTuning.defaultProfile.denoise.rawMax,
            lumaStrengthScale = PhotonPyramidScales(1f, 2f, 3f, 4f, 5f),
            lumaReconstructionBlendScale = PhotonPyramidScales(6f, 7f, 8f, 9f, 10f),
            lumaOutlierDistanceScale = PhotonPyramidScales(2f, 3f, 4f, 5f, 6f),
            chromaStrengthScale = PhotonPyramidScales(5f, 4f, 3f, 2f, 1f),
        )

        assertArrayEquals(
            floatArrayOf(1f, 2f, 3f, 4f, 5f),
            tuning.lumaStrengthScale.toFloatArray(),
            0f,
        )
        assertArrayEquals(
            floatArrayOf(6f, 7f, 8f, 9f, 10f),
            tuning.lumaReconstructionBlendScale.toFloatArray(),
            0f,
        )
    }

    @Test
    fun normalizationKeepsControlsInsideOperationalRanges() {
        val noise = PhotonNoiseModelTuning(
            missingReferenceSignal = 2f,
            sabreCorrelationSpectrumScale = Float.NaN,
        ).normalized()
        val denoise = PhotonDenoiseTuning(
            rawMax = PhotonCoreImagingTuning.defaultProfile.denoise.rawMax,
            lumaStrengthScale = PhotonPyramidScales(-1f, 100f, 1f, 1f, 1f),
        ).normalized()

        assertEquals(1f, noise.missingReferenceSignal, 0f)
        assertEquals(1f, noise.sabreCorrelationSpectrumScale, 0f)
        assertArrayEquals(
            floatArrayOf(0f, 16f, 1f, 1f, 1f),
            denoise.lumaStrengthScale.toFloatArray(),
            0f,
        )
    }

    @Test
    fun dehazeNormalizationKeepsIndependentOperationalControls() {
        val normalized = PhotonDehazeTuning(
            enabled = true,
            strength = 9f,
            dynamicHighlightStrength = -1f,
        ).normalized()

        assertEquals(4f, normalized.strength, 0f)
        assertEquals(0f, normalized.dynamicHighlightStrength, 0f)
        assertEquals(true, normalized.isActive)
    }

    @Test
    fun missingReferenceSignalUsesPhotonFallbackDirectly() {
        assertEquals(0.12f, resolveFusionReferenceSignal(0.12f, 0.3f), 0f)
        assertEquals(0.3f, resolveFusionReferenceSignal(null, 0.3f), 0f)
        assertEquals(0.18f, resolveFusionReferenceSignal(null, Float.NaN), 0f)
    }
}
