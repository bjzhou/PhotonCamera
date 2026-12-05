package com.hinnka.mycamera.raw

import com.hinnka.mycamera.processor.PhotonCoreImagingTuning
import com.hinnka.mycamera.processor.PhotonSharpenTuning
import com.hinnka.mycamera.processor.photonDetailSnrNodes
import com.hinnka.mycamera.processor.photonLegacySharpenTuning
import com.hinnka.mycamera.processor.photonSharpenContrastKnots
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MgcSharpenCurveBuilderTest {
    private val tuning = photonLegacySharpenTuning()
    private val knotCount = photonSharpenContrastKnots.size

    @Test
    fun legacySharpenUsesItsResponsesAtSharedSnrNodes() {
        assertEquals(photonDetailSnrNodes, tuning.nodes.map { it.snr })
        for (node in tuning.nodes) {
            val expected = FloatArray(3 * knotCount) { index ->
                node[index / knotCount][index % knotCount]
            }
            val actual = MgcSharpenCurveBuilder.build(node.snr, tuning)
            assertArrayEquals(expected, actual.contrastDeltas, 0f)
        }
    }

    @Test
    fun v25SnrInterpolationBlendsNativeKnotCoordinates() {
        val stock = PhotonCoreImagingTuning.defaultProfile.sharpen
        val selected = MgcSharpenCurveBuilder.build(34.16904f, stock, .9475336f)
        assertEquals(20f, selected.lowerSnr, 0f)
        assertEquals(40f, selected.upperSnr, 0f)
        assertEquals(.028746437f, selected.inputKnots[1], 1e-7f)
        assertEquals(.022915479f, selected.inputKnots[knotCount + 1], 1e-7f)
        assertEquals(.02f, selected.inputKnots[2 * knotCount + 1], 1e-7f)
        assertEquals(.11552179f, output(selected, 0, 1), 1e-7f)
        assertEquals(.050943755f, output(selected, 1, 1), 1e-7f)
        assertEquals(.027580269f, output(selected, 2, 1), 1e-7f)
    }

    @Test
    fun editingEffectiveContrastDeltaChangesOnlyItsSharedKnotAndBand() {
        val anchor = tuning.nodes.first()
        val changedKnot = photonSharpenContrastKnots.indexOf(.02f)
        val deltas = anchor.band0ContrastDelta.toMutableList().apply { this[changedKnot] = .002f }
        val changed = tuning.copy(nodes = listOf(anchor.copy(band0ContrastDelta = deltas)) + tuning.nodes.drop(1))
        val original = MgcSharpenCurveBuilder.build(4f, tuning)
        val actual = MgcSharpenCurveBuilder.build(4f, changed)
        val expected = original.contrastDeltas.copyOf().apply { this[changedKnot] = .002f }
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

    private fun output(selection: MgcSharpenCurveBuilder.Selection, band: Int, point: Int): Float {
        val index = band * knotCount + point
        return selection.inputKnots[index] + selection.contrastDeltas[index]
    }
}
