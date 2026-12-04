package com.hinnka.mycamera.processor

import com.hinnka.mycamera.raw.SingleImageDenoiseTuning
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotonCoreImagingTuningTest {
    @Test
    fun singleImageControlsUseFixedFiveLevelScales() {
        assertArrayEquals(
            FloatArray(5) { 0.3125f },
            SingleImageDenoiseTuning.lumaStrengthScale.toFloatArray(),
            0f,
        )
        assertArrayEquals(
            FloatArray(5) { 0.125f },
            SingleImageDenoiseTuning.lumaReconstructionBlendScale.toFloatArray(),
            0f,
        )
        assertArrayEquals(
            FloatArray(5) { 0.8125f },
            SingleImageDenoiseTuning.lumaOutlierDistanceScale.toFloatArray(),
            0f,
        )
        assertArrayEquals(
            FloatArray(5) { 0.125f },
            SingleImageDenoiseTuning.chromaStrengthScale.toFloatArray(),
            0f,
        )
    }

    @Test
    fun normalizationKeepsControlsInsideOperationalRanges() {
        val noise = PhotonNoiseModelTuning(
            missingReferenceSignal = 2f,
            sabreCorrelationSpectrumScale = Float.NaN,
        ).normalized()
        val scales = PhotonPyramidScales(-1f, 100f, 1f, 1f, 1f).normalized()

        assertEquals(1f, noise.missingReferenceSignal, 0f)
        assertEquals(1f, noise.sabreCorrelationSpectrumScale, 0f)
        assertArrayEquals(
            floatArrayOf(0f, 16f, 1f, 1f, 1f),
            scales.toFloatArray(),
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
