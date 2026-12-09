package com.hinnka.mycamera.processor

import android.graphics.Rect
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.utils.PLog

/**
 * Entry point for the MGC RAW fusion pipelines.
 *
 * MGC selects a non-ultrashort base frame before SpatialMergeProcessor::Run. Photon preserves that
 * contract with MGC's RAW-content sharpness objective: reference candidacy and merge admission are
 * separate, so choosing a base never removes another normal frame from the stack. Long frames
 * must exceed the selected reference's TET, and a single short frame must have the lowest TET.
 */
internal class GlesMgcRawFusion(
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private val sourceBounds: Rect,
    private val cfaPattern: Int,
    private val blackLevel: FloatArray,
    private val whiteLevel: Int,
    private val whiteBalanceGains: FloatArray,
    private val cameraWhite: FloatArray,
    private val noiseProfileSelection: RawNoiseProfileSelection,
    private val imagingTuning: PhotonImagingProfile,
    private val lensShading: FloatArray?,
    private val lensShadingWidth: Int,
    private val lensShadingHeight: Int,
    private val outputMode: MgcSpatialOutputMode,
    private val mergeMethod: MgcMergeMethod,
    private val useCurrentGlContext: Boolean,
    private val exportGpuLinearRgbSource: Boolean,
    private val gpuLinearRgbStorage: GpuLinearRgbStorage,
    private val prepareBaseFrame: ((RawStackFrame) -> Boolean)? = null,
) {
    private val width = sourceBounds.width()
    private val height = sourceBounds.height()
    private val mergeLabel =
        if (mergeMethod == MgcMergeMethod.SABRE) "Sabre" else "Spatial ${outputMode.name}"

    fun processFrames(frames: List<RawStackFrame>): RawStackResult? {
        if (frames.isEmpty()) return null
        if (RawMetadata.isQuadBayer(cfaPattern)) {
            if (mergeMethod != MgcMergeMethod.SABRE || outputMode != MgcSpatialOutputMode.RGB) {
                PLog.e(TAG, "Quad Bayer burst capture requires Sabre linear RGB output")
                frames.forEach { it.image.close() }
                return null
            }
            val base = frames.firstOrNull { it.role == RawBurstFrameRole.NORMAL }
            if (base != null && !prepareSelectedBase(frames, base)) return null
            return processSabre(frames)
        }
        if (cfaPattern !in 0..3) {
            PLog.e(
                TAG,
                "MGC $mergeLabel merge only supports the four 2x2 Bayer layouts; " +
                    "cfaPattern=$cfaPattern",
            )
            frames.forEach { it.image.close() }
            return null
        }
        val normalIndicesBeforeSelection = frames.indices.filter { index ->
            frames[index].role == RawBurstFrameRole.NORMAL
        }
        if (normalIndicesBeforeSelection.isEmpty()) {
            PLog.e(TAG, "MGC $mergeLabel merge has no NORMAL reference candidate")
            frames.forEach { it.image.close() }
            return null
        }
        val canReuseSpatialReferenceUpload =
            normalIndicesBeforeSelection.size == 1 &&
                mergeMethod != MgcMergeMethod.SABRE &&
                width >= 8 && height >= 8
        val baseFrameSelection = if (canReuseSpatialReferenceUpload) {
            GlesMgcRawBaseFrameSelection(
                referenceIndex = normalIndicesBeforeSelection.single(),
                candidateIndices = normalIndicesBeforeSelection.toIntArray(),
                prunedLatestIndex = null,
                measurements = emptyMap(),
            )
        } else {
            GlesMgcRawBaseFrameSelector(
                width = width,
                height = height,
                sourceBounds = sourceBounds,
                cfaPattern = cfaPattern,
                canonicalBlackLevel = blackLevel,
                whiteLevel = whiteLevel,
                noiseProfileSelection = noiseProfileSelection,
                useCurrentGlContext = useCurrentGlContext,
            ).select(
                frames = frames,
            )
        }
        if (baseFrameSelection == null) {
            PLog.e(TAG, "MGC $mergeLabel RAW-content base-frame selection failed")
            frames.forEach { it.image.close() }
            return null
        }
        return processSelectedFrames(frames, normalIndicesBeforeSelection, baseFrameSelection)
    }

    private fun processSelectedFrames(
        frames: List<RawStackFrame>,
        normalIndicesBeforeSelection: List<Int>,
        baseFrameSelection: GlesMgcRawBaseFrameSelection,
    ): RawStackResult? {
        val selectedBaseIndex = baseFrameSelection.referenceIndex
        val selectedBaseFrame = frames[selectedBaseIndex]
        val referenceFirstFrames = if (selectedBaseIndex == 0) {
            frames
        } else {
            buildList(frames.size) {
                add(frames[selectedBaseIndex])
                frames.indices.forEach { index ->
                    if (index != selectedBaseIndex) add(frames[index])
                }
            }
        }
        PLog.i(
            TAG,
            "MGC $mergeLabel baseFrame=" +
                "${selectedBaseFrame.frameNumber} inputIndex=$selectedBaseIndex source=" +
                if (normalIndicesBeforeSelection.size == 1) {
                    "single_normal"
                } else {
                    "gles_raw_sharpness"
                },
        )
        if (!prepareSelectedBase(frames, selectedBaseFrame)) return null
        val baseIndex = referenceFirstFrames.indexOfFirst { it.role == RawBurstFrameRole.NORMAL }
        if (baseIndex < 0) {
            PLog.e(TAG, "MGC $mergeLabel merge has no NORMAL base frame")
            referenceFirstFrames.forEach { it.image.close() }
            return null
        }
        val baseExposure = strictExposureProduct(referenceFirstFrames[baseIndex])
        val normalIndices = referenceFirstFrames.indices.filter { index ->
            referenceFirstFrames[index].role == RawBurstFrameRole.NORMAL
        }
        val longIndices = referenceFirstFrames.indices.filter { index ->
            val frame = referenceFirstFrames[index]
            frame.role == RawBurstFrameRole.SHADOW_LONG &&
                baseExposure != null &&
                strictExposureProduct(frame)?.let { longExposure ->
                    val scale = (baseExposure / longExposure).toFloat()
                    scale > 0f && scale < 1f
                } == true
        }
        val taggedShortIndices = referenceFirstFrames.indices.filter { index ->
            referenceFirstFrames[index].role == RawBurstFrameRole.HIGHLIGHT_SHORT
        }
        val shortIndex = taggedShortIndices.singleOrNull()?.takeIf { index ->
            val referenceExposure = baseExposure ?: return@takeIf false
            val shortExposure = strictExposureProduct(referenceFirstFrames[index])
                ?: return@takeIf false
            val ratio = (referenceExposure / shortExposure).toFloat()
            if (!ratio.isFinite() || ratio <= 1f) return@takeIf false
            val comparisonIndices = normalIndices + longIndices
            comparisonIndices.all { otherIndex ->
                strictExposureProduct(referenceFirstFrames[otherIndex])
                    ?.let { shortExposure < it } == true
            }
        }

        val acceptedIndices = buildList {
            add(baseIndex)
            normalIndices.filterTo(this) { it != baseIndex }
            addAll(longIndices)
            shortIndex?.let(::add)
        }
        val acceptedIndexSet = acceptedIndices.toSet()
        val excludedIndices = referenceFirstFrames.indices.filterNot(acceptedIndexSet::contains)
        excludedIndices.forEach { referenceFirstFrames[it].image.close() }

        if (taggedShortIndices.isNotEmpty() && shortIndex == null) {
            PLog.w(
                TAG,
                "Bento disabled: expected exactly one HIGHLIGHT_SHORT frame whose TET is lower " +
                    "than every accepted merge frame; tagged=${taggedShortIndices.size}",
            )
        }
        val invalidLongCount = referenceFirstFrames.indices.count { index ->
            referenceFirstFrames[index].role == RawBurstFrameRole.SHADOW_LONG && index !in longIndices
        }
        if (invalidLongCount > 0) {
            PLog.w(
                TAG,
                "Excluded $invalidLongCount SHADOW_LONG frame(s): MGC bracketed normalization " +
                    "requires referenceTET/longTET < 1.0",
            )
        }
        val scheduledFrames = acceptedIndices.map(referenceFirstFrames::get)
        val shortRatio = shortIndex?.let { index ->
            val shortExposure = checkNotNull(strictExposureProduct(referenceFirstFrames[index]))
            checkNotNull(baseExposure) / shortExposure
        }
        PLog.i(
            TAG,
            "MGC $mergeLabel schedule " +
                "baseFrame=${referenceFirstFrames[baseIndex].frameNumber} " +
                "normal=${normalIndices.size} long=${longIndices.size} " +
                "ultrashort=${if (shortIndex != null) 1 else 0} " +
                "shortRatio=${shortRatio ?: "none"} excluded=${excludedIndices.size} " +
                "AI alignment=disabled",
        )
        if (mergeMethod == MgcMergeMethod.SABRE) {
            return processSabre(scheduledFrames)
        }
        return GlesMgcRawSpatialStacker(
            width = width,
            height = height,
            sourceBounds = sourceBounds,
            cfaPattern = cfaPattern,
            blackLevel = blackLevel,
            whiteLevel = whiteLevel,
            whiteBalanceGains = whiteBalanceGains,
            cameraWhite = cameraWhite,
            noiseProfileSelection = noiseProfileSelection,
            imagingTuning = imagingTuning,
            lensShading = lensShading,
            lensShadingWidth = lensShadingWidth,
            lensShadingHeight = lensShadingHeight,
            outputMode = outputMode,
            mergeMethod = mergeMethod,
            useCurrentGlContext = useCurrentGlContext,
            exportGpuLinearRgbSource = exportGpuLinearRgbSource,
            gpuLinearRgbStorage = gpuLinearRgbStorage,
        ).processFrames(scheduledFrames)
    }

    private fun processSabre(frames: List<RawStackFrame>): RawStackResult? =
        GlesMgcRawSabreProcessor(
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
            useCurrentGlContext = useCurrentGlContext,
            exportGpuLinearRgbSource = exportGpuLinearRgbSource,
            gpuLinearRgbStorage = gpuLinearRgbStorage,
        ).processFrames(frames)

    private fun strictExposureProduct(frame: RawStackFrame): Double? =
        frame.exposureProduct.takeIf { it.isFinite() && it > 0.0 }

    private fun prepareSelectedBase(frames: List<RawStackFrame>, selected: RawStackFrame): Boolean {
        val prepared = try {
            prepareBaseFrame?.invoke(selected) != false
        } catch (error: Throwable) {
            frames.forEach { it.image.close() }
            throw error
        }
        if (prepared) return true
        PLog.e(TAG, "Unable to prepare CFA metering from base frame ${selected.frameNumber}")
        frames.forEach { it.image.close() }
        return false
    }

    private companion object {
        const val TAG = "GlesMgcRawFusion"
    }
}
