package com.hinnka.mycamera.lut

import android.content.Context
import android.graphics.RectF
import android.util.Size
import com.hinnka.mycamera.processor.PhotonExposureMeteringTuning
import com.hinnka.mycamera.raw.DngBaselineExposure
import com.hinnka.mycamera.raw.DngQualcommAdrcPgtm
import com.hinnka.mycamera.raw.PhotonPgtmSamplingArea
import com.hinnka.mycamera.raw.RawAdaptiveExposureMode
import com.hinnka.mycamera.raw.RawExposureMeteringPlan
import com.hinnka.mycamera.raw.RawForwardPreviewEngineGl
import com.hinnka.mycamera.raw.RawGoogleLtmDehazeOptions
import com.hinnka.mycamera.raw.RawGoogleLtmGl
import com.hinnka.mycamera.raw.RawHdrNetExposureGl
import com.hinnka.mycamera.raw.RawHdrNetGl
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.raw.RawSceneExposureMath
import com.hinnka.mycamera.utils.PLog

internal data class RawAdaptivePreviewSettings(
    val mode: RawAdaptiveExposureMode = RawAdaptiveExposureMode.DEFAULT,
    val autoExposureEnabled: Boolean = true,
    val maxHdrRatio: Float = RawSceneExposureMath.FAST_MOMENTS_MAX_HDR_RATIO,
    val meteringTuning: PhotonExposureMeteringTuning = PhotonExposureMeteringTuning(),
    val dehazeOptions: RawGoogleLtmDehazeOptions = RawGoogleLtmDehazeOptions.DEFAULT,
) {
    val usesMlExposure: Boolean
        get() = mode != RawAdaptiveExposureMode.OFF || autoExposureEnabled
}

/** Applies adaptive tone mapping on the GL context that owns the current RAW frame. */
internal class RawAdaptivePreviewGl(context: Context, private val timing: VideoRenderTiming? = null) {
    data class Output(
        val textureId: Int = 0,
        val autoExposureLongEv: Float? = null,
    ) {
        val isActive: Boolean
            get() = textureId != 0 || autoExposureLongEv != null
    }

    private data class Stream(
        val id: Long,
        val cameraId: String,
        val width: Int,
        val height: Int,
        val settings: RawAdaptivePreviewSettings,
    )

    private val context = context.applicationContext
    private val hdrNet = RawHdrNetGl(timing)
    private val googleLtmExposure = RawHdrNetExposureGl(this.context, timing = timing)
    private var googleLtm = RawGoogleLtmGl(timing)
    private val adrcExposure = RawHdrNetExposureGl(this.context, includePortrait = false, timing = timing)
    private val adrcStats = RawAdrcPreviewStatsGl(timing)
    private val adrcTmc = RawAdrcPreviewTmcGl(timing)
    private val adrcLtm = RawAdrcPreviewLtmGl(timing)
    private var stream: Stream? = null
    private var renderedTimestampNs = 0L
    private var renderedFrame: RawForwardPreviewEngineGl.PreparedFrame? = null
    private var renderedMeteringPlan: RawExposureMeteringPlan? = null
    private var renderedTexture = 0
    private var renderedAutoExposureLongEv: Float? = null

    var outputRevision = 0L
        private set

    /** Returns the tone-mapped RAW preview or scalar ML auto-exposure. The profile stores sensor rows bottom to top. */
    fun prepare(
        timestampNs: Long,
        frame: RawForwardPreviewEngineGl.PreparedFrame,
        width: Int,
        height: Int,
        metadata: RawMetadata,
        faceSamplingArea: PhotonPgtmSamplingArea?,
        streamId: Long,
        cameraId: String,
        settings: RawAdaptivePreviewSettings,
        meteringPlan: RawExposureMeteringPlan,
    ): Output {
        val mode = settings.mode
        if (!settings.usesMlExposure) {
            clearStream()
            return Output()
        }
        if (timestampNs <= 0L || frame.textureId == 0 || width <= 0 || height <= 0) return Output()
        val current = Stream(streamId, cameraId, width, height, settings)
        if (stream != current) {
            clearStream()
            stream = current
        }
        if (timestampNs == renderedTimestampNs && renderedFrame === frame && renderedMeteringPlan == meteringPlan) {
            return Output(renderedTexture, renderedAutoExposureLongEv)
        }

        val rendererBaselineGain = DngBaselineExposure.exactGain(frame.rendererBaselineExposureEv)
        val maxHdrRatio = settings.maxHdrRatio
        var outputTexture = 0
        var autoExposureLongEv: Float? = null
        when (mode) {
            RawAdaptiveExposureMode.QUALCOMM_ADRC -> outputTexture = timing.cpu("raw.adrc.total") {
                val sourceBaselineGain = DngBaselineExposure.exactGain(metadata.baselineExposure)
                val exposureTexture = adrcExposure.prepare(
                    frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                    flipSourceRows = true,
                )
                if (exposureTexture == 0) return@cpu 0
                val croppedFaces = faceSamplingArea?.let {
                    DngQualcommAdrcPgtm.facesInSamplingArea(metadata.faceRects, it)
                } ?: metadata.faceRects
                val faceRects = croppedFaces.map { RectF(it.left, 1f - it.bottom, it.right, 1f - it.top) }
                if (!adrcStats.prepare(
                        frame.textureId, width, height, rendererBaselineGain,
                        frame.profileToLinearSrgb, exposureTexture, faceRects,
                    ) || !adrcTmc.prepare(
                        adrcStats.statisticsBuffer, exposureTexture, rendererBaselineGain, sourceBaselineGain, metadata,
                    )
                ) return@cpu 0
                adrcLtm.render(
                    frame.textureId, width, height, adrcStats.profileTexture, adrcTmc.curveTexture, rendererBaselineGain,
                )
            }
            RawAdaptiveExposureMode.GOOGLE_LTM -> outputTexture = timing.cpu("raw.ltm.total") {
                val exposureTexture = googleLtmExposure.prepare(
                    frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                    flipSourceRows = true,
                )
                if (exposureTexture == 0) return@cpu 0
                googleLtm.render(
                    context, frame.textureId, width, height, frame.profileToLinearSrgb, exposureTexture,
                    rendererBaselineGain, previewGrid = GOOGLE_LTM_PREVIEW_GRID,
                    dehazeOptions = settings.dehazeOptions,
                )
            }
            RawAdaptiveExposureMode.HDR_NET -> outputTexture = timing.cpu("raw.hdrnet.total") {
                val solution = hdrNet.prepare(
                    context, frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                    flipSourceRows = true,
                ) ?: return@cpu 0
                hdrNet.render(solution, frame.textureId, width, height, rendererBaselineGain)
            }
            RawAdaptiveExposureMode.OFF -> autoExposureLongEv = timing.cpu("raw.ae.total") {
                val exposureTexture = googleLtmExposure.prepare(
                    frame.textureId, width, height, frame.profileToLinearSrgb, metadata, maxHdrRatio,
                    meteringPlan = meteringPlan,
                    flipSourceRows = true,
                )
                if (exposureTexture == 0) {
                    PLog.w(LONG_AE_TAG, "SKIP prepare=0 cam=$cameraId ts=$timestampNs iso=${metadata.iso} shutter=${metadata.shutterSpeed}")
                    return@cpu null
                }
                val mlResult = googleLtmExposure.readResult()
                if (mlResult == null) {
                    PLog.w(LONG_AE_TAG, "SKIP readResult=null cam=$cameraId ts=$timestampNs iso=${metadata.iso} shutter=${metadata.shutterSpeed}")
                    return@cpu null
                }
                mlResult.longExposureEv(metadata.baselineExposure)
            }
        }
        val result = Output(outputTexture, autoExposureLongEv)
        if (!result.isActive) return Output()
        val previousPlan = renderedMeteringPlan
        if (previousPlan == null || previousPlan.mode != meteringPlan.mode || previousPlan.target != meteringPlan.target ||
            (previousPlan.local == null) != (meteringPlan.local == null)
        ) {
            PLog.d(
                "RawAdaptivePreview",
                "RAW preview metering camera=$cameraId exposure=$mode autoExposure=${settings.autoExposureEnabled} " +
                    "mode=${meteringPlan.mode} target=${meteringPlan.target} " +
                    "center=${meteringPlan.local?.center} faces=${meteringPlan.faces.size}",
            )
        }
        renderedTimestampNs = timestampNs
        renderedFrame = frame
        renderedMeteringPlan = meteringPlan
        renderedTexture = outputTexture
        renderedAutoExposureLongEv = autoExposureLongEv
        outputRevision++
        return result
    }

    fun clearStream() {
        stream = null
        renderedTimestampNs = 0L
        renderedFrame = null
        renderedMeteringPlan = null
        renderedTexture = 0
        renderedAutoExposureLongEv = null
    }

    /** A new GL context owns a new set of names. */
    fun reset() {
        clearStream()
        hdrNet.reset()
        googleLtmExposure.reset()
        googleLtm = RawGoogleLtmGl(timing)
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
        const val LONG_AE_TAG = "RawPreviewLongAe"
        val GOOGLE_LTM_PREVIEW_GRID = Size(256, 192)
    }
}
