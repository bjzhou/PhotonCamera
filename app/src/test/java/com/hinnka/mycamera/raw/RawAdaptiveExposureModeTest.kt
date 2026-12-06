package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Test

class RawAdaptiveExposureModeTest {
    @Test
    fun resolveKeepsOffWhenAllAlgorithmsAreDisabled() {
        assertEquals(
            RawAdaptiveExposureMode.OFF,
            RawAdaptiveExposureMode.resolve(
                usePhotonHdr = false,
                useQualcommAdrc = false,
                useGoogleLtm = false,
            ),
        )
    }

    @Test
    fun resolveKeepsModesMutuallyExclusive() {
        assertEquals(
            RawAdaptiveExposureMode.GOOGLE_LTM,
            RawAdaptiveExposureMode.resolve(
                usePhotonHdr = true,
                useQualcommAdrc = true,
                useGoogleLtm = true,
            ),
        )
        assertEquals(
            RawAdaptiveExposureMode.QUALCOMM_ADRC,
            RawAdaptiveExposureMode.resolve(
                usePhotonHdr = true,
                useQualcommAdrc = true,
            ),
        )
    }

    @Test
    fun persistedModesRecognizeHdrNetAndOff() {
        val hdrNet = RawAdaptiveExposureMode.HDR_NET
        assertEquals("HDRNet", hdrNet.persistedValue)
        assertEquals(hdrNet, RawAdaptiveExposureMode.fromPersistedValue("HDRNet"))
        assertEquals(
            RawAdaptiveExposureMode.OFF,
            RawAdaptiveExposureMode.fromPersistedValue("OFF"),
        )
    }
}
