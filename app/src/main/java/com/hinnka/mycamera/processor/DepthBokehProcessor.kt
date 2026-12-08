package com.hinnka.mycamera.processor

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.ml.DepthModel
import com.hinnka.mycamera.ml.RelativeDepthMap
import com.hinnka.mycamera.ml.RelativeDepthMapFile
import com.hinnka.mycamera.ml.SharedDepthEstimator
import com.hinnka.mycamera.ml.SharedPortraitMatteEstimator
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Handles the post-processing of the Depth Map for high-quality optical bokeh.
 * This class coordinates the GPU compute pipeline for edge refinement (Guided Filter)
 * and realistic bokeh convolution.
 */
class DepthBokehProcessor(context: Context) {
    companion object {
        private const val TAG = "DepthBokehProcessor"
    }

    private val appContext = context.applicationContext
    private val processor = OglBokehProcessor()
    private val mutex = Mutex()

    /**
     * Applies optical-grade computational bokeh to the high-res image.
     *
     * @param originalImage The high resolution RGB image (e.g. 12MP).
     * @param focusX The horizontal focus coordinate, normalized to the image.
     * @param focusY The vertical focus coordinate, normalized to the image. Focus is selected
     * from the detected portrait or the depth map when either coordinate is missing.
     * @param aperture The simulated f-number. Lower values increase blur.
     * @param bokehStyle The optical point-spread profile used for defocused highlights.
     * @param depthModel The depth model or portrait segmentation selected for this photo.
     * @param guideImage The co-registered image used for depth and matte estimation.
     * @return The rendered bitmap, or the input if bokeh is disabled or unavailable.
     */
    suspend fun applyHighQualityBokeh(
        context: Context,
        photoId: String?,
        originalImage: Bitmap,
        focusX: Float?,
        focusY: Float?,
        aperture: Float,
        bokehStyle: BokehStyle = BokehStyle.NATURAL,
        depthModel: DepthModel = DepthModel.DEPTH_ANYTHING_V3,
        guideImage: Bitmap = originalImage,
    ): Bitmap = mutex.withLock {
        require(guideImage.width == originalImage.width && guideImage.height == originalImage.height)
        if (!aperture.isFinite() || aperture > 16.0f || aperture <= 0f) {
            return originalImage
        }
        if (depthModel !is DepthModel.Estimator) {
            return@withLock applyPortraitBokeh(originalImage, guideImage, aperture, bokehStyle)
        }

        val startedAt = SystemClock.elapsedRealtime()
        var depthMap: RelativeDepthMap? = null
        val floatDepthFile = photoId?.let {
            GalleryManager.getFloatDepthFile(context, it, depthModel).takeIf { file -> file.parentFile?.isDirectory == true }
        }
        if (floatDepthFile != null && floatDepthFile.exists()) {
            depthMap = try {
                RelativeDepthMapFile.read(floatDepthFile, depthModel.modelId)
            } catch (error: Exception) {
                // Another depth model's or format's cache: replace it with this model's depth.
                PLog.w(TAG, "Discarding depth cache: ${error.message}")
                floatDepthFile.delete()
                null
            }
        }

        val depthFromCache = depthMap != null
        if (depthMap == null) {
            depthMap = SharedDepthEstimator.estimateDepth(appContext, guideImage, depthModel)

            if (depthMap != null && floatDepthFile != null) {
                try {
                    RelativeDepthMapFile.write(floatDepthFile, depthMap, depthModel.modelId)
                } catch (error: Exception) {
                    PLog.w(TAG, "Unable to write floating-point depth cache", error)
                }
            }
        }

        val baseDepth = depthMap ?: return@withLock originalImage
        val depthReadyAt = SystemClock.elapsedRealtime()
        val detection = DepthBokehSubject.detectWithPrior(baseDepth)
        val matte = SharedPortraitMatteEstimator.estimateMask(appContext, guideImage, detection.coarsePrior)
        val portrait = matte?.let {
            val fallbackDisparity = (detection.range.minDisparity + detection.range.maxDisparity) * 0.5f
            PortraitBokehDepth.fromMatte(baseDepth, it, fallbackDisparity)
        }
        val renderStartedAt = SystemClock.elapsedRealtime()
        val result = processor.applyBokeh(
            originalImage,
            baseDepth,
            focusX,
            focusY,
            aperture,
            bokehStyle,
            automaticSubject = detection.focusRange,
            portrait = portrait,
        )
        val finishedAt = SystemClock.elapsedRealtime()
        PLog.d(TAG, "Lens blur pipeline: model=$depthModel depthCache=$depthFromCache " +
            "depth=${depthReadyAt - startedAt}ms subjectAndMatte=${renderStartedAt - depthReadyAt}ms " +
            "renderAndRelease=${finishedAt - renderStartedAt}ms total=${finishedAt - startedAt}ms")
        result ?: originalImage
    }

    private suspend fun applyPortraitBokeh(
        originalImage: Bitmap,
        guideImage: Bitmap,
        aperture: Float,
        bokehStyle: BokehStyle,
    ): Bitmap {
        val startedAt = SystemClock.elapsedRealtime()
        val matte = SharedPortraitMatteEstimator.estimateMask(appContext, guideImage) ?: return originalImage
        val renderStartedAt = SystemClock.elapsedRealtime()
        val result = processor.applyBokeh(
            originalImage,
            lowResDepthMap = null,
            focusX = null,
            focusY = null,
            aperture = aperture,
            bokehStyle = bokehStyle,
            portrait = PortraitBokehDepth.fromSegmentation(matte),
        )
        PLog.d(TAG, "Lens blur pipeline: model=${DepthModel.PORTRAIT_MATTE} " +
            "portraitMatte=${renderStartedAt - startedAt}ms renderAndRelease=${SystemClock.elapsedRealtime() - renderStartedAt}ms")
        return result ?: originalImage
    }

    fun close() = Unit
}
