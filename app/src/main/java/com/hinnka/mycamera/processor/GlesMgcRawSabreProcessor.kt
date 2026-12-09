package com.hinnka.mycamera.processor

import android.graphics.Rect
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.utils.PLog

/**
 * Native MGC SabreProcessor entry point.
 *
 * Standard Bayer uses the shared exposure schedule with Sabre merge and resolve. The dedicated
 * Quad Bayer reconstruction takes same-exposure frames.
 */
internal class GlesMgcRawSabreProcessor(
    private val width: Int,
    private val height: Int,
    private val sourceBounds: Rect,
    private val cfaPattern: Int,
    private val blackLevel: FloatArray,
    private val whiteLevel: Int,
    private val whiteBalanceGains: FloatArray,
    private val noiseProfileSelection: RawNoiseProfileSelection,
    private val imagingTuning: PhotonImagingProfile,
    private val lensShading: FloatArray?,
    private val lensShadingWidth: Int,
    private val lensShadingHeight: Int,
    private val useCurrentGlContext: Boolean,
    private val exportGpuLinearRgbSource: Boolean,
    private val gpuLinearRgbStorage: GpuLinearRgbStorage,
) {
    fun processFrames(frames: List<RawStackFrame>): RawStackResult? {
        if (frames.isEmpty()) return null
        val admitted = if (RawMetadata.isQuadBayer(cfaPattern)) {
            val (sameExposure, bracketed) = frames.partition { it.role == RawBurstFrameRole.NORMAL }
            bracketed.forEach { it.image.close() }
            if (bracketed.isNotEmpty()) {
                PLog.i(TAG, "MGC Quad Bayer excluded ${bracketed.size} bracketed frame(s)")
            }
            sameExposure
        } else {
            frames
        }
        if (admitted.firstOrNull()?.role != RawBurstFrameRole.NORMAL) {
            PLog.e(TAG, "MGC Sabre has no NORMAL base frame")
            admitted.forEach { it.image.close() }
            return null
        }
        return GlesMgcRawSpatialStacker(
            width = width,
            height = height,
            sourceBounds = sourceBounds,
            cfaPattern = cfaPattern,
            blackLevel = blackLevel,
            whiteLevel = whiteLevel,
            whiteBalanceGains = whiteBalanceGains,
            noiseProfileSelection = noiseProfileSelection,
            imagingTuning = imagingTuning,
            lensShading = lensShading,
            lensShadingWidth = lensShadingWidth,
            lensShadingHeight = lensShadingHeight,
            outputMode = MgcSpatialOutputMode.RGB,
            mergeMethod = MgcMergeMethod.SABRE,
            useCurrentGlContext = useCurrentGlContext,
            exportGpuLinearRgbSource = exportGpuLinearRgbSource,
            gpuLinearRgbStorage = gpuLinearRgbStorage,
            processorPipeline = MgcRawProcessorPipeline.SABRE,
        ).processFrames(admitted)
    }

    private companion object {
        const val TAG = "GlesMgcRawSabre"
    }
}
