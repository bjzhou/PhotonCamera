package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.round

class RawHdrReferenceMathTest {
    @Test
    fun followsSelectedBaseCurveThroughTheJoin() {
        val base = sampledCurve { x -> x * x * (3f - 2f * x) }
        val extension = RawHdrReferenceMath.solve(base)
        val belowJoin = extension.joinInput * 0.8f

        assertEquals(RawHdrReferenceMath.sampleCurve(base, belowJoin), extension.evaluate(belowJoin, base), 0.000001f)
        assertEquals(
            RawHdrReferenceMath.sampleCurve(base, extension.joinInput),
            extension.evaluate(extension.joinInput, base),
            0.000001f,
        )
    }

    @Test
    fun leavesTheShoulderAlongItsMeasuredTangent() {
        val base = sampledCurve { x ->
            if (x <= 0.55f) x else 0.55f + 0.15f * (1f - exp(-(x - 0.55f) / 0.15f))
        }
        val extension = RawHdrReferenceMath.solve(base)
        val epsilon = 0.001f
        val joinValue = extension.evaluate(extension.joinInput, base)
        val leftSlope = (joinValue - extension.evaluate(extension.joinInput - epsilon, base)) / epsilon
        val rightSlope = (extension.evaluate(extension.joinInput + epsilon, base) - joinValue) / epsilon

        assertEquals(extension.joinSlope, rightSlope, 0.0001f)
        assertEquals(leftSlope, rightSlope, 0.07f)
        assertTrue(extension.joinInput in 0.5f..0.63f)
    }

    @Test
    fun linearEngineKeepsItsMeasuredWhiteAndSlope() {
        val white = 0.82f
        val base = sampledCurve { x -> white * x }
        val extension = RawHdrReferenceMath.solve(base)

        assertEquals(1f, extension.joinInput, 0f)
        assertEquals(white, extension.evaluate(1f, base), 0.00001f)
        assertEquals(white * 1.4f, extension.evaluate(1.4f, base), 0.00001f)
    }

    @Test
    fun findsAShoulderBeyondUnitInputWhenTheEngineDoesNotClipAtOne() {
        val base = sampledCurve(4f) { x -> minOf(x * 0.5f, 1f) }
        val extension = RawHdrReferenceMath.solve(base, 4f)

        assertTrue(extension.joinInput in 1.85f..2.05f)
        assertEquals(0.5f, extension.joinSlope, 0.02f)
        assertEquals(1.6f, extension.evaluate(3.2f, base), 0.03f)
    }

    @Test
    fun sanitizesNonFiniteBaseSamplesWithoutBreakingTheCurve() {
        val base = sampledCurve { x -> x }
        base[200] = Float.NaN
        base[700] = Float.POSITIVE_INFINITY
        val samples = RawHdrReferenceMath.sanitizeCurve(base)
        val extension = RawHdrReferenceMath.solve(base)

        assertEquals(base[199], samples[200], 0f)
        assertEquals(base[699], samples[700], 0f)
        assertTrue(extension.joinOutput.isFinite())
        assertTrue(extension.evaluate(2f, samples).isFinite())
    }

    @Test
    fun preservesAuthoredDeclinesWithoutOpeningAFalseShoulder() {
        val base = sampledCurve { x -> if (x < 0.8f) x else 1.6f - x }
        val extension = RawHdrReferenceMath.solve(base)

        assertEquals(1f, extension.joinInput, 0f)
        assertEquals(RawHdrReferenceMath.sampleCurve(base, 0.9f), extension.evaluate(0.9f, base), 0f)
        assertEquals(0.6f, extension.evaluate(2f, base), 0.00001f)
    }

    @Test
    fun hdrNetReferenceUsesTheSourceToLongExposure() {
        val shortGain = 1.29072f
        val ratio = 1.4641135f
        assertEquals(shortGain * ratio, RawHdrReferenceMath.hdrNetSceneExposureGain(ratio, shortGain)!!, 0f)
    }

    @Test
    fun missingCaptureExposureDoesNotInventAnHdrNetReference() {
        assertNull(RawHdrReferenceMath.hdrNetSceneExposureGain(2f, null))
        assertNull(RawHdrReferenceMath.hdrNetSceneExposureGain(Float.NaN, 1f))
        assertNull(RawHdrReferenceMath.hdrNetSceneExposureGain(2f, Float.NaN))
        assertEquals(2f, RawHdrReferenceMath.hdrNetSceneExposureGain(2f, 1f)!!, 0f)
    }

    @Test
    fun convexEnginePreservesItsMeasuredResponseUntilTheEndOfTheCurve() {
        val base = sampledCurve { x -> x.pow(2.2f) }
        val extension = RawHdrReferenceMath.solve(base)

        assertEquals(1f, extension.joinInput, 0f)
        assertEquals(RawHdrReferenceMath.sampleCurve(base, 0.8f), extension.evaluate(0.8f, base), 0f)
        assertEquals(1f, extension.evaluate(1f, base), 0.00001f)
        assertEquals(2.2f, extension.joinSlope, 0.05f)
    }

    @Test
    fun halfFloatQuantizationDoesNotInventAShoulderOnAConvexCurve() {
        for (gamma in listOf(1f, 1.8f, 2.2f, 2.4f)) {
            val base = sampledCurve { x ->
                val value = x.pow(gamma)
                val step = maxOf(Math.ulp(value) * 8192f, 1f / 16_777_216f)
                round(value / step) * step
            }
            val extension = RawHdrReferenceMath.solve(base)

            assertEquals("gamma=$gamma", 1f, extension.joinInput, 0f)
            assertEquals(RawHdrReferenceMath.sampleCurve(base, 0.6f), extension.evaluate(0.6f, base), 0f)
        }
    }

    @Test
    fun hdrShaderSeparatesMeasuredSdrFromTheOpenLongResponse() {
        val shader = RawEngineTonePass.hdrReferenceFragmentShaderFor(RawRenderingEngine.AdobeCurve)

        assertTrue(shader.contains("applyProfileGainTableMap(profileColor)"))
        assertTrue(shader.contains("uHdrSceneExposureGain > 0.0"))
        assertTrue(shader.contains("applyHdrOpenCurve"))
        assertTrue(!shader.contains("applyProfileGainTableMapWithLinearHighlights"))
    }

    private fun sampledCurve(maxInput: Float = 1f, transform: (Float) -> Float): FloatArray {
        val count = RawHdrReferenceMath.BASE_CURVE_SAMPLE_COUNT
        return FloatArray(count) { index -> transform(RawHdrReferenceMath.sampleInput(index, count, maxInput)) }
    }
}
