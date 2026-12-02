package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonCoreImagingTuning
import com.hinnka.mycamera.processor.photonDetailSnrNodes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MgcFullResolutionDenoiseTest {
    // Historical fixture for the native interpolation. RAWmax now uses a different table.
    private fun p0Points() = listOf(
        MgcFullResolutionDenoise.TuningPoint(
            5f, MgcFullResolutionDenoise.Tuning(
                floatArrayOf(0.60f, 0.45f, 0.30f, 0.15f, 0.15f),
                floatArrayOf(-1f, -1f, -1f, 0f, 0f),
                floatArrayOf(0.05f, 0f, 0f, 0.05f, 0f),
            ),
        ),
        MgcFullResolutionDenoise.TuningPoint(
            20f, MgcFullResolutionDenoise.Tuning(
                floatArrayOf(0.35f, 0.20f, 0.10f, 0.50f, 0f),
                floatArrayOf(-1f, -1f, 0f, -1f, 0f),
                floatArrayOf(0.05f, -1f, 0f, 0f, -1f),
            ),
        ),
        MgcFullResolutionDenoise.TuningPoint(
            40f, MgcFullResolutionDenoise.Tuning(
                floatArrayOf(0.65f, 0.35f, 0.35f, 0.20f, 0.05f),
                FloatArray(5),
                floatArrayOf(0f, 0.05f, 0f, 0f, 0f),
            ),
        ),
    )

    @Test
    fun p0NodeLookupAndInterpolationMatchOriginalArm64Bits() {
        val rows = requireNotNull(javaClass.getResourceAsStream(
            "/noise_profiles/agc96_p0_luma_interpolation.csv",
        )).bufferedReader().use { it.readLines().drop(1) }
        assertEquals(180, rows.size)
        val points = p0Points()
        for (line in rows) {
            val row = line.split(',')
            val snr = Float.fromBits(row[0].toLong(16).toInt())
            val actual = MgcFullResolutionDenoise.interpolateTuning(snr, points)
            val values = when (row[1]) {
                "strength" -> actual.strength
                "revert" -> actual.revertFactor
                "outlier" -> actual.outlierDistance
                else -> error(line)
            }
            assertEquals(line, row[3].toLong(16).toInt(), values[row[2].toInt()].toRawBits())
        }
    }

    @Test
    fun p0OverridesAllSnrNodesAndPreservesSignedFieldsThroughScaling() {
        val expectedStrength = listOf(
            floatArrayOf(1.5f, 1.125f, 0.75f, 0.375f, 0.1875f),
            floatArrayOf(0.875f, 0.5f, 0.25f, 1.25f, 0f),
            floatArrayOf(1.625f, 0.875f, 0.875f, 0.5f, 0.0625f),
        )
        val expectedRevert = listOf(
            floatArrayOf(-2f, -2f, -2f, 0f, 0f),
            floatArrayOf(-2f, -2f, 0f, -2f, 0f),
            floatArrayOf(0f, 0f, 0f, 0f, 0f),
        )
        val expectedOutlier = listOf(
            floatArrayOf(0.0375f, 0f, 0f, 0.0375f, 0f),
            floatArrayOf(0.0375f, -0.75f, 0f, 0f, -0.75f),
            floatArrayOf(0f, 0.0375f, 0f, 0f, 0f),
        )
        p0Points().forEachIndexed { index, point ->
            val actual = scaleP0(point.tuning)
            assertArrayEquals(expectedStrength[index], actual.strength, 1e-7f)
            assertArrayEquals(expectedRevert[index], actual.revertFactor, 0f)
            assertArrayEquals(expectedOutlier[index], actual.outlierDistance, 1e-7f)
        }
    }

    @Test
    fun p0InterpolatesSignedFieldsBeforeMultipliersAndClampsOutsideSnrRange() {
        val points = p0Points()
        fun at(snr: Float) = scaleP0(MgcFullResolutionDenoise.interpolateTuning(snr, points))
        val lowMid = at(12.5f)
        assertArrayEquals(floatArrayOf(1.1875f, 0.8125f, 0.5f, 0.8125f, 0.09375f), lowMid.strength, 2e-7f)
        assertArrayEquals(floatArrayOf(-2f, -2f, -1f, -1f, 0f), lowMid.revertFactor, 0f)
        assertArrayEquals(floatArrayOf(0.0375f, -0.375f, 0f, 0.01875f, -0.375f), lowMid.outlierDistance, 1e-7f)
        val highMid = at(30f)
        assertArrayEquals(floatArrayOf(1.25f, 0.6875f, 0.5625f, 0.875f, 0.03125f), highMid.strength, 2e-7f)
        assertArrayEquals(floatArrayOf(-1f, -1f, 0f, -1f, 0f), highMid.revertFactor, 0f)
        assertArrayEquals(floatArrayOf(0.01875f, -0.35625f, 0f, 0f, -0.375f), highMid.outlierDistance, 1e-7f)
        assertArrayEquals(at(5f).strength, at(0f).strength, 0f)
        assertArrayEquals(at(40f).strength, at(60f).strength, 0f)
        // Interpolating cannot modify the stored nodes for the next frame.
        assertArrayEquals(floatArrayOf(-1f, -1f, -1f, 0f, 0f), points[0].tuning.revertFactor, 0f)
    }

    private fun scaleP0(tuning: MgcFullResolutionDenoise.Tuning): MgcFullResolutionDenoise.Tuning =
        MgcFullResolutionDenoise.applyCoreDenoiseScales(
            tuning = tuning,
            globalStrengthScale = 1f,
            strengthLevelScales = floatArrayOf(2.5f, 2.5f, 2.5f, 2.5f, 1.25f),
            revertLevelScales = FloatArray(5) { 2f },
            outlierLevelScales = FloatArray(5) { 0.75f },
        )

    @Test
    fun userAdjustmentNoiseModelMapsCamera2CfaPhasesToCanonicalRgb() {
        val metadata = metadata(
            cfaPattern = RawMetadata.CFA_BGGR,
            noiseProfileLayout = RawNoiseProfileLayout.CAMERA2_CFA,
            channelNoiseProfile = floatArrayOf(
                8f, 80f,
                4f, 40f,
                2f, 20f,
                1f, 10f,
            ),
        )

        val noise = requireNotNull(
            MgcFullResolutionDenoise.resolveUserAdjustmentCameraRgbNoise(metadata),
        )

        assertArrayEquals(floatArrayOf(10f, 30f, 80f), noise.read, 0f)
        assertArrayEquals(floatArrayOf(1f, 3f, 8f), noise.shot, 0f)
    }

    @Test
    fun userAdjustmentNoiseModelRejectsIncompleteCanonicalProfile() {
        val metadata = metadata(
            cfaPattern = RawMetadata.CFA_RGGB,
            noiseProfileLayout = RawNoiseProfileLayout.CANONICAL_BAYER,
            channelNoiseProfile = floatArrayOf(1f, 10f, 2f, 20f, 4f, 40f),
        )

        assertNull(MgcFullResolutionDenoise.resolveUserAdjustmentCameraRgbNoise(metadata))
    }

    @Test
    fun lumaStrengthScalesChangeOnlyFiveLevelStrengthFields() {
        val original = MgcFullResolutionDenoise.Tuning(
            strength = floatArrayOf(1f, 2f, 3f, 4f, 5f),
            revertFactor = floatArrayOf(6f, 7f, 8f, 9f, 10f),
            outlierDistance = floatArrayOf(11f, 12f, 13f, 14f, 15f),
        )

        val patched = MgcFullResolutionDenoise.applyLumaStrengthScales(
            tuning = original,
            globalScale = 0.5f,
            levelScales = floatArrayOf(2f, 2f, 2f, 2f, 3f),
        )

        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f, 7.5f), patched.strength, 0f)
        assertArrayEquals(original.revertFactor, patched.revertFactor, 0f)
        assertArrayEquals(original.outlierDistance, patched.outlierDistance, 0f)
    }

    @Test
    fun denoiseDomainsMultiplyTheirIndependentProtoFields() {
        val original = MgcFullResolutionDenoise.Tuning(
            strength = floatArrayOf(1f, 2f, 3f, 4f, 5f),
            revertFactor = floatArrayOf(2f, 3f, 4f, 5f, 6f),
            outlierDistance = floatArrayOf(3f, 4f, 5f, 6f, 7f),
        )

        val patched = MgcFullResolutionDenoise.applyCoreDenoiseScales(
            tuning = original,
            globalStrengthScale = 0.5f,
            strengthLevelScales = floatArrayOf(2f, 2f, 2f, 2f, 3f),
            revertLevelScales = floatArrayOf(0.25f, 0.25f, 0.25f, 0.25f, 0.5f),
            outlierLevelScales = floatArrayOf(4f, 4f, 4f, 4f, 5f),
        )

        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f, 7.5f), patched.strength, 0f)
        assertArrayEquals(floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 3f), patched.revertFactor, 0f)
        assertArrayEquals(floatArrayOf(12f, 16f, 20f, 24f, 35f), patched.outlierDistance, 0f)
    }

    private fun metadata(
        cfaPattern: Int,
        noiseProfileLayout: RawNoiseProfileLayout,
        channelNoiseProfile: FloatArray,
    ): RawMetadata = RawMetadata(
        width = 64,
        height = 64,
        cfaPattern = cfaPattern,
        blackLevel = FloatArray(4),
        whiteLevel = 65535f,
        whiteBalanceGains = FloatArray(4) { 1f },
        colorCorrectionMatrix = floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f,
        ),
        channelNoiseProfile = channelNoiseProfile,
        noiseProfileLayout = noiseProfileLayout,
    )
}
