package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RawColorCalibrationPolicyTest {
    private val srgbCm1 = floatArrayOf(
        1.6860f, -0.7948f, -0.2569f,
        -0.9956f, 1.9269f, 0.0401f,
        0.0401f, -0.1525f, 0.8029f,
    )
    private val srgbCm2 = floatArrayOf(
        2.1018f, -1.4514f, -0.3697f,
        -0.9379f, 1.9101f, -0.0068f,
        0.0616f, -0.1438f, 1.2802f,
    )
    private val sensorCm1 = floatArrayOf(
        0.8295f, -0.3055f, -0.0624f,
        -0.4277f, 1.2820f, 0.1581f,
        -0.1698f, 0.3265f, 0.5168f,
    )
    private val sensorCm2 = floatArrayOf(
        0.9054f, -0.4137f, 0.0305f,
        -0.3584f, 1.1733f, 0.2087f,
        -0.0847f, 0.2213f, 0.5807f,
    )
    private val sensorFm1 = floatArrayOf(
        0.6484f, 0.2266f, 0.0898f,
        0.2578f, 0.7969f, -0.0547f,
        0.0234f, -0.1563f, 0.9570f,
    )
    private val sensorFm2 = floatArrayOf(
        0.6016f, 0.2813f, 0.0820f,
        0.2109f, 0.8828f, -0.0938f,
        0.0156f, -0.2422f, 1.0508f,
    )
    private val identity = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f,
    )

    @Test
    fun usableForwardMatricesTakePrecedenceOverColorMatrices() {
        val selection = select(srgbCm1, srgbCm2, sensorFm1, sensorFm2)

        assertTrue(selection.useForward)
        assertEquals(1, selection.firstSlot)
        assertTrue(selection.keepSlot2)
    }

    @Test
    fun nonIdentitySrgbColorMatricesAreRetainedWithoutForwardMatrices() {
        val selection = select(srgbCm1, srgbCm2, null, null)

        assertFalse(selection.useForward)
        assertEquals(1, selection.firstSlot)
        assertTrue(selection.keepSlot2)
    }

    @Test
    fun usableFirstForwardMatrixIsRetainedWhenSecondIsIdentity() {
        val selection = select(sensorCm1, sensorCm2, sensorFm1, identity)

        assertTrue(selection.useForward)
        assertEquals(1, selection.firstSlot)
        assertFalse(selection.keepSlot2)
    }

    @Test
    fun usableSecondForwardMatrixIsPromotedWhenFirstIsMissing() {
        val selection = select(sensorCm1, sensorCm2, null, sensorFm2)

        assertTrue(selection.useForward)
        assertEquals(2, selection.firstSlot)
        assertFalse(selection.keepSlot2)
    }

    @Test
    fun unusableForwardMatricesFallBackToColorMatrices() {
        val selection = select(sensorCm1, sensorCm2, identity, FloatArray(9))

        assertFalse(selection.useForward)
        assertEquals(1, selection.firstSlot)
        assertTrue(selection.keepSlot2)
    }

    @Test
    fun usableSecondColorMatrixIsPromotedWhenFirstIsMissing() {
        val selection = select(null, sensorCm2, null, null)

        assertFalse(selection.useForward)
        assertEquals(2, selection.firstSlot)
        assertFalse(selection.keepSlot2)
    }

    @Test
    fun missingOrInvalidMatricesHaveNoSourceSelection() {
        assertNull(RawColorCalibrationPolicy.select(identity, null, null, FloatArray(9)))
    }

    @Test
    fun srgbFallbackMapsD65WhiteToUnitCameraWhite() {
        val d65 = floatArrayOf(0.3127f / 0.3290f, 1f, (1f - 0.3127f - 0.3290f) / 0.3290f)
        val m = RawColorCalibrationPolicy.SRGB_D65_COLOR_MATRIX
        for (row in 0..2) {
            val value = (0..2).sumOf { m[row * 3 + it].toDouble() * d65[it] }
            assertEquals(1.0, value, 2e-3)
        }
    }

    @Test
    fun nonIdentitySrgbForwardMatrixPairIsRetained() {
        val srgbFm = floatArrayOf(
            56f / 128, 49f / 128, 18f / 128,
            28f / 128, 92f / 128, 8f / 128,
            2f / 128, 12f / 128, 91f / 128,
        )
        val selection = select(sensorCm1, sensorCm2, srgbFm, srgbFm)

        assertTrue(selection.useForward)
        assertEquals(1, selection.firstSlot)
        assertTrue(selection.keepSlot2)
    }

    private fun select(cm1: FloatArray?, cm2: FloatArray?, fm1: FloatArray?, fm2: FloatArray?) =
        requireNotNull(RawColorCalibrationPolicy.select(cm1, cm2, fm1, fm2))
}
