package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonCoreImagingTuning
import com.hinnka.mycamera.processor.PhotonSensorSizeGroup
import com.hinnka.mycamera.processor.PhotonSharpenTuning
import com.hinnka.mycamera.processor.photonDetailSnrNodes
import com.hinnka.mycamera.processor.photonSharpenContrastKnots
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MgcSharpenCurveBuilderTest {
    private val tuning = PhotonCoreImagingTuning.defaultProfile.sharpen

    @Test
    fun lmv2ProfilesUseTheirOwnResponsesAtSharedSnrNodes() {
        for (group in PhotonSensorSizeGroup.entries) {
            val profileTuning = PhotonCoreImagingTuning.forSensorSizeGroup(group).sharpen
            assertEquals(photonDetailSnrNodes, profileTuning.nodes.map { it.snr })
            for (node in profileTuning.nodes) {
                val expected = FloatArray(3 * photonSharpenContrastKnots.size) { index ->
                    node[index % 3][index / 3]
                }
                val actual = MgcSharpenCurveBuilder.build(node.snr, profileTuning)
                assertArrayEquals(expected, actual.contrastDeltas, 0f)
            }
        }
    }

    @Test
    fun snrInterpolationBlendsResponsesAtFixedContrastKnots() {
        val selected = MgcSharpenCurveBuilder.build(12f, tuning)
        val lower = MgcSharpenCurveBuilder.build(8f, tuning)
        val upper = MgcSharpenCurveBuilder.build(16f, tuning)
        assertEquals(8f, selected.lowerSnr, 0f)
        assertEquals(16f, selected.upperSnr, 0f)
        assertEquals(.5f, selected.interpolation, 0f)
        assertEquals(.5f * (output(lower, 1, .03f) + output(upper, 1, .03f)), output(selected, 1, .03f), 1e-7f)
        assertEquals(.5f * (output(lower, 0, 1f) + output(upper, 0, 1f)), output(selected, 0, 1f), 1e-6f)
    }

    @Test
    fun editingEffectiveContrastDeltaChangesOnlyItsSharedKnotAndBand() {
        val anchor = tuning.nodes.first()
        val changedKnot = photonSharpenContrastKnots.indexOf(.02f)
        val deltas = anchor.band0ContrastDelta.toMutableList().apply { this[changedKnot] = .002f }
        val changed = tuning.copy(nodes = listOf(anchor.copy(band0ContrastDelta = deltas)) + tuning.nodes.drop(1))
        val original = MgcSharpenCurveBuilder.build(4f, tuning)
        val actual = MgcSharpenCurveBuilder.build(4f, changed)
        val expected = original.contrastDeltas.copyOf().apply { this[3 * changedKnot] = .002f }
        assertArrayEquals(expected, actual.contrastDeltas, 0f)
    }

    @Test
    fun invalidLocalTuningIsRejectedRatherThanSilentlyClamped() {
        assertThrows(IllegalArgumentException::class.java) { PhotonSharpenTuning(emptyList()) }
        val anchor = tuning.nodes.first()
        assertThrows(IllegalArgumentException::class.java) { PhotonSharpenTuning(listOf(anchor, anchor)) }
        assertThrows(IllegalArgumentException::class.java) { MgcSharpenCurveBuilder.build(-1f, tuning) }
        assertThrows(IllegalArgumentException::class.java) { anchor.copy(band0ContrastDelta = listOf(Float.NaN)) }
        val suppress = photonSharpenContrastKnots.map { x -> -.75f * x }
        val invalidExtrapolation = tuning.copy(
            nodes = listOf(anchor.copy(band0ContrastDelta = suppress)) + tuning.nodes.drop(1),
        )
        assertThrows(IllegalArgumentException::class.java) { MgcSharpenCurveBuilder.build(4f, invalidExtrapolation, 2f) }
    }

    private fun output(selection: MgcSharpenCurveBuilder.Selection, band: Int, contrast: Float): Float {
        val point = photonSharpenContrastKnots.indexOf(contrast)
        check(point >= 0)
        return contrast + selection.contrastDeltas[3 * point + band]
    }
}
