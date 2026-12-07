package com.hinnka.mycamera.lut

import android.content.Context
import android.graphics.RectF
import android.util.Size
import com.hinnka.mycamera.raw.DngBaselineExposure
import com.hinnka.mycamera.raw.DngQualcommAdrcPgtm
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawExposureMeterGl
import com.hinnka.mycamera.raw.RawExposureMeteringPlan
import com.hinnka.mycamera.raw.RawForwardPreviewEngineGl
import com.hinnka.mycamera.raw.RawGoogleLtmGl
import com.hinnka.mycamera.raw.RawHdrNetGl
import com.hinnka.mycamera.raw.RawPreviewDemosaicGl
import com.hinnka.mycamera.utils.PLog

/** Applies adaptive tone mapping on the GL context that owns the current RAW frame. */
internal class RawAdaptivePreviewGl(context: Context, private val timing: VideoRenderTiming? = null) {
    private data class Stream(
        val id: Long,
        val cameraId: String,
        val mode: RawAdaptiveExposureMode,
        val maxHdrRatio: Float,
        val width: Int,
        val height: Int,
    )

    private val context = context.applicationContext
    private val hdrNet = RawHdrNetGl(timing)
    private var googleLtm = RawGoogleLtmGl(timing)
    private val adrcStats = RawAdrcPreviewStatsGl(timing)
    private val adrcTmc = RawAdrcPreviewTmcGl(timing)
    private val adrcLtm = RawAdrcPreviewLtmGl(timing)
    private val exposureMeter = RawExposureMeterGl(this.context, timing)
    private var stream: Stream? = null
    private var renderedTimestampNs = 0L
    private var renderedFrame: RawForwardPreviewEngineGl.PreparedFrame? = null
    private var renderedMeteringPlan: RawExposureMeteringPlan? = null
    private var renderedTexture = 0

    var outputRevision = 0L
        private set

    /** Returns the tone-mapped RAW preview using the gain measured from its Bayer frame. */
    fun prepare(
        timestampNs: Long,
        frame: RawForwardPreviewEngineGl.PreparedFrame,
        source: RawPreviewDemosaicGl.Frame,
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
        val width = source.width
        val height = source.height
        val metadata = source.metadata
        if (timestampNs <= 0L || frame.textureId == 0 || width <= 0 || height <= 0) return 0
        val current = Stream(streamId, cameraId, mode, maxHdrRatio, width, height)
        if (stream != current) {
            if (stream?.id != streamId || stream?.cameraId != cameraId) clearStream()
            renderedTimestampNs = 0L
            stream = current
        }
        if (timestampNs == renderedTimestampNs && renderedFrame === frame && renderedMeteringPlan == meteringPlan) {
            return renderedTexture
        }

        val rendererBaselineGain = DngBaselineExposure.exactGain(frame.rendererBaselineExposureEv)
        val sourceBaselineGain = DngBaselineExposure.exactGain(metadata.baselineExposure)
        val exposureTexture = exposureMeter.prepare(source, meteringPlan, maxHdrRatio, timestampNs)
        if (exposureTexture == 0) return 0
        val output = when (mode) {
            RawAdaptiveExposureMode.QUALCOMM_ADRC -> timing.cpu("raw.adrc.total") {
                val croppedFaces = source.faceSamplingArea?.let {
                    DngQualcommAdrcPgtm.facesInSamplingArea(metadata.faceRects, it)
                } ?: metadata.faceRects
                val faceRects = croppedFaces.map { RectF(it.left, 1f - it.bottom, it.right, 1f - it.top) }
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
            RawAdaptiveExposureMode.GOOGLE_LTM -> timing.cpu("raw.ltm.total") {
                googleLtm.render(
                    context, frame.textureId, width, height, frame.profileToLinearSrgb, exposureTexture,
                    rendererBaselineGain, previewGrid = GOOGLE_LTM_PREVIEW_GRID,
                )
            }
            RawAdaptiveExposureMode.HDR_NET -> timing.cpu("raw.hdrnet.total") {
                val solution = hdrNet.prepare(context, frame.textureId, width, height, exposureTexture) ?: return 0
                hdrNet.render(solution, frame.textureId, width, height, rendererBaselineGain)
            }
            RawAdaptiveExposureMode.OFF -> 0
        }
        if (output == 0) return 0
        val previousPlan = renderedMeteringPlan
        if (previousPlan == null || previousPlan.mode != meteringPlan.mode || previousPlan.target != meteringPlan.target ||
            (previousPlan.local == null) != (meteringPlan.local == null)
        ) {
            PLog.d(
                "RawAdaptivePreview",
                "RAW preview metering camera=$cameraId exposure=$mode mode=${meteringPlan.mode} " +
                    "target=${meteringPlan.target} center=${meteringPlan.local?.center} faces=${meteringPlan.faces.size}",
            )
        }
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
        exposureMeter.clearHistory()
    }

    /** A new GL context owns a new set of names. */
    fun reset() {
        clearStream()
        hdrNet.reset()
        googleLtm = RawGoogleLtmGl(timing)
        adrcStats.reset()
        adrcTmc.reset()
        adrcLtm.reset()
        exposureMeter.reset()
    }

    fun release() {
        clearStream()
        hdrNet.release()
        googleLtm.release()
        adrcStats.release()
        adrcTmc.release()
        adrcLtm.release()
        exposureMeter.release()
    }

    private companion object {
        val GOOGLE_LTM_PREVIEW_GRID = Size(256, 192)
    }
}
