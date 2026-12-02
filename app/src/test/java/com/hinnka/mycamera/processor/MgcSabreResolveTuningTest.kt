package com.hinnka.mycamera.processor

import org.junit.Assert.assertEquals
import org.junit.Test

class MgcSabreResolveTuningTest {
    @Test
    fun greenImbalanceRetentionUsesOriginalSnrCurveAndEndpointClamping() {
        assertEquals(0f, MgcSabreResolve.greenImbalanceRetention(0f), 0f)
        assertEquals(0f, MgcSabreResolve.greenImbalanceRetention(5f), 0f)
        assertEquals(0.25f, MgcSabreResolve.greenImbalanceRetention(12.5f), 1e-7f)
        assertEquals(0.5f, MgcSabreResolve.greenImbalanceRetention(20f), 0f)
        assertEquals(0.75f, MgcSabreResolve.greenImbalanceRetention(30f), 1e-7f)
        assertEquals(1f, MgcSabreResolve.greenImbalanceRetention(40f), 0f)
        assertEquals(1f, MgcSabreResolve.greenImbalanceRetention(80f), 0f)
    }

    @Test
    fun demosaicExposureRatioUsesOriginalFinalTetToActualTetRatio() {
        assertEquals(
            0.5f,
            MgcSabreResolve.demosaicExposureRatio(
                desiredExposureProduct = 100.0,
                actualExposureProduct = 200.0,
            ),
            0f,
        )
        assertEquals(
            1f,
            MgcSabreResolve.demosaicExposureRatio(
                desiredExposureProduct = 300.0,
                actualExposureProduct = 200.0,
            ),
            0f,
        )
    }

    @Test
    fun invalidAeInputUsesDefaultDemosaicExposureRatio() {
        assertEquals(1f, MgcSabreResolve.demosaicExposureRatio(null, 200.0), 0f)
        assertEquals(1f, MgcSabreResolve.demosaicExposureRatio(100.0, 0.0), 0f)
    }
}
