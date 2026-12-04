package com.hinnka.mycamera.processor

import android.content.Context
import android.graphics.Bitmap
import com.hinnka.mycamera.gallery.GalleryManager
import com.hinnka.mycamera.ml.DepthModelManager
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
     * @return The rendered bitmap, or the input if bokeh is disabled or unavailable.
     */
    suspend fun applyHighQualityBokeh(
        context: Context,
        photoId: String?,
        originalImage: Bitmap,
        focusX: Float?,
        focusY: Float?,
        aperture: Float,
        bokehStyle: BokehStyle = BokehStyle.DEFAULT,
    ): Bitmap = mutex.withLock {
        if (!aperture.isFinite() || aperture > 16.0f || aperture <= 0f) {
            return originalImage
        }

        var depthMap: RelativeDepthMap? = null
        val floatDepthFile = photoId?.let {
            GalleryManager.getFloatDepthFile(context, it).takeIf { file -> file.parentFile?.isDirectory == true }
        }
        if (floatDepthFile != null && floatDepthFile.exists()) {
            depthMap = try {
                RelativeDepthMapFile.read(floatDepthFile, DepthModelManager.OFFICIAL_MODEL_ID)
            } catch (error: Exception) {
                // Another depth model's or format's cache: replace it with this model's depth.
                PLog.w(TAG, "Discarding depth cache: ${error.message}")
                floatDepthFile.delete()
                null
            }
        }

        if (depthMap == null) {
            depthMap = SharedDepthEstimator.estimateDepth(appContext, originalImage)

            if (depthMap != null && floatDepthFile != null) {
                try {
                    RelativeDepthMapFile.write(floatDepthFile, depthMap, DepthModelManager.OFFICIAL_MODEL_ID)
                } catch (error: Exception) {
                    PLog.w(TAG, "Unable to write floating-point depth cache", error)
                }
            }
        }

        val baseDepth = depthMap ?: return@withLock originalImage
        val detection = DepthBokehSubject.detectWithPrior(baseDepth)
        val matte = SharedPortraitMatteEstimator.estimateMask(appContext, originalImage, detection.coarsePrior)
        val portrait = matte?.let {
            val fallbackDisparity = (detection.range.minDisparity + detection.range.maxDisparity) * 0.5f
            PortraitBokehDepth.fromMatte(baseDepth, it, fallbackDisparity)
        }
        processor.applyBokeh(
            originalImage,
            baseDepth,
            focusX,
            focusY,
            aperture,
            bokehStyle,
            automaticSubject = detection.range,
            portrait = portrait,
        ) ?: originalImage
    }

    fun close() = Unit
}
