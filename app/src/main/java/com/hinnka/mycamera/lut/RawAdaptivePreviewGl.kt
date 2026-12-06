package com.hinnka.mycamera.lut

import android.content.Context
import android.util.Size
import com.hinnka.mycamera.raw.DngBaselineExposure
import com.hinnka.mycamera.raw.DngQualcommAdrcPgtm
import com.hinnka.mycamera.raw.PhotonPgtmSamplingArea
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawExposureMeteringPlan
import com.hinnka.mycamera.raw.RawForwardPreviewEngineGl
import com.hinnka.mycamera.raw.RawGoogleLtmGl
import com.hinnka.mycamera.raw.RawHdrNetExposureGl
import com.hinnka.mycamera.raw.RawHdrNetGl
import com.hinnka.mycamera.raw.RawMetadata

/** Applies adaptive tone mapping on the GL context that owns the current RAW frame. */
internal class RawAdaptivePreviewGl(context: Context) {
    private data class Stream(
        val id: Long,
        val cameraId: String,
        val mode: RawAdaptiveExposureMode,
        val maxHdrRatio: Float,
        val width: Int,
        val height: Int,
    )

    private val context = context.applicationContext
    private val hdrNet = RawHdrNetGl()
    private val googleLtmExposure = RawHdrNetExposureGl(this.context)
    private var googleLtm = RawGoogleLtmGl()
    private val adrcExposure = RawHdrNetExposureGl(this.context, includePortrait = false)
    private val adrcStats = RawAdrcPreviewStatsGl()
    private val adrcTmc = RawAdrcPreviewTmcGl()
    private val adrcLtm = RawAdrcPreviewLtmGl()
    private var stream: Stream? = null
    private var renderedTimestampNs = 0L
    private var renderedFrame: RawForwardPreviewEngineGl.PreparedFrame? = null
    private var renderedMeteringPlan: RawExposureMeteringPlan? = null
    private var renderedTexture = 0

    var outputRevision = 0L
        private set

    /** Returns the calibrated, tone-mapped profile texture for this exact input frame. */
    fun prepare(
        timestampNs: Long,
        frame: RawForwardPreviewEngineGl.PreparedFrame,
        width: Int,
        height: Int,
        metadata: RawMetadata,
        faceSamplingArea: PhotonPgtmSamplingArea?,
        mode: RawAdaptiveExposureMode,
        streamId: Long,
        cameraId: String,
        maxHdrRatio: Float,
        meteringPlan: RawExposureMeteringPlan,
    ): Int {
        if (mode == RawAdaptiveExposureMode.OFF) {
            clearStream()
            return 0
        }
        if (timestampNs <= 0L || frame.textureId == 0 || width <= 0 || height <= 0) return 0
        val current = Stream(streamId, cameraId, mode, maxHdrRatio, width, height)
        if (stream != current) {
            clearStream()
            stream = current
        }
        if (timestampNs == renderedTimestampNs && renderedFrame === frame && renderedMeteringPlan == meteringPlan) {
            return renderedTexture
        }

        val rendererBaselineGain = DngBaselineExposure.exactGain(frame.rendererBaselineExposureEv)
        val output = when (mode) {
            RawAdaptiveExposureMode.QUALCOMM_ADRC -> {
                val sourceBaselineGain = DngBaselineExposure.exactGain(metadata.baselineExposure)
                val exposureTexture = adrcExposure.prepare(
                    frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                )
                if (exposureTexture == 0) return 0
                val faceRects = faceSamplingArea?.let {
                    DngQualcommAdrcPgtm.facesInSamplingArea(metadata.faceRects, it)
                } ?: metadata.faceRects
                if (!adrcStats.prepare(
                        frame.textureId, width, height, rendererBaselineGain,
                        frame.profileToLinearSrgb, exposureTexture, faceRects,
                    ) || !adrcTmc.prepare(
                        adrcStats.statisticsBuffer, exposureTexture, rendererBaselineGain, sourceBaselineGain, metadata,
                    )
                ) return 0
                adrcLtm.render(
                    frame.textureId, width, height, adrcStats.profileTexture, adrcTmc.curveTexture, rendererBaselineGain,
                )
            }
            RawAdaptiveExposureMode.GOOGLE_LTM -> {
                val exposureTexture = googleLtmExposure.prepare(
                    frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                )
                if (exposureTexture == 0) return 0
                googleLtm.render(
                    context, frame.textureId, width, height, frame.profileToLinearSrgb, exposureTexture, rendererBaselineGain,
                    previewGrid = GOOGLE_LTM_PREVIEW_GRID,
                )
            }
            RawAdaptiveExposureMode.PHOTON_HDR -> {
                val solution = hdrNet.prepare(
                    context, frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                ) ?: return 0
                hdrNet.render(solution, frame.textureId, width, height, rendererBaselineGain)
            }
            RawAdaptiveExposureMode.OFF -> 0
        }
        if (output == 0) return 0
        renderedTimestampNs = timestampNs
        renderedFrame = frame
        renderedMeteringPlan = meteringPlan
        renderedTexture = output
        outputRevision++
        return output
    }

    fun clearStream() {
        stream = null
        renderedTimestampNs = 0L
        renderedFrame = null
        renderedMeteringPlan = null
        renderedTexture = 0
    }

    /** A new GL context owns a new set of names. */
    fun reset() {
        clearStream()
        hdrNet.reset()
        googleLtmExposure.reset()
        googleLtm = RawGoogleLtmGl()
        adrcExposure.reset()
        adrcStats.reset()
        adrcTmc.reset()
        adrcLtm.reset()
    }

    fun release() {
        clearStream()
        hdrNet.release()
        googleLtmExposure.release()
        googleLtm.release()
        adrcExposure.release()
        adrcStats.release()
        adrcTmc.release()
        adrcLtm.release()
    }

    private companion object {
        val GOOGLE_LTM_PREVIEW_GRID = Size(256, 192)
    }
}
