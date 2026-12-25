package com.hinnka.mycamera.hdr

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer

class EstimatedSdrGainmapProducer : GainmapProducer {

    override suspend fun build(source: GainmapSourceSet, strength: Float): GainmapResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        if (source.sourceKind != SourceKind.SDR_BITMAP) return null

        val fullHdrRatio = (source.displayHdrSdrRatio.takeIf { it > 1f } ?: DEFAULT_FULL_HDR_RATIO)
            .coerceIn(MIN_FULL_HDR_RATIO, MAX_GAIN_RATIO)
        val effectivePeakRatio = HdrGainmapStrength.applyToRatio(
            ratio = fullHdrRatio,
            minGainRatio = MIN_GAIN_RATIO,
            maxGainRatio = MAX_GAIN_RATIO,
            strength = strength,
        ).coerceAtLeast(MIN_GAIN_RATIO + MIN_HEADROOM_DELTA)
        val gainmapBitmap = createGainmapBitmap(
            sdrBase = source.sdrBase,
            fullHdrRatio = fullHdrRatio,
            effectivePeakRatio = effectivePeakRatio,
            strength = strength,
        ) ?: return null
        val gainmap = Gainmap(gainmapBitmap).apply {
            setRatioMin(MIN_GAIN_RATIO, MIN_GAIN_RATIO, MIN_GAIN_RATIO)
            setRatioMax(effectivePeakRatio, effectivePeakRatio, effectivePeakRatio)
            setGamma(1.0f, 1.0f, 1.0f)
            setEpsilonSdr(EPSILON, EPSILON, EPSILON)
            setEpsilonHdr(EPSILON, EPSILON, EPSILON)
            setMinDisplayRatioForHdrTransition(MIN_DISPLAY_RATIO_FOR_HDR_TRANSITION)
            setDisplayRatioForFullHdr(effectivePeakRatio)
        }
        PLog.d(
            TAG,
            "SDR gainmap size=${gainmapBitmap.width}x${gainmapBitmap.height} " +
                "displayHdrSdrRatio=${source.displayHdrSdrRatio} fullHdrRatio=$fullHdrRatio " +
                "peakRatio=$effectivePeakRatio strength=$strength",
        )

        return GainmapResult(
            gainmap = gainmap,
            sourceKind = source.sourceKind,
            confidence = source.confidence
        )
    }

    private fun createGainmapBitmap(
        sdrBase: Bitmap,
        fullHdrRatio: Float,
        effectivePeakRatio: Float,
        strength: Float,
    ): Bitmap? {
        if (sdrBase.width <= 0 || sdrBase.height <= 0) return null

        val width = downsampleDimension(sdrBase.width)
        val height = downsampleDimension(sdrBase.height)
        val contents = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
        val pixels = ByteArray(width * height)
        val srcWidth = sdrBase.width
        val srcHeight = sdrBase.height
        val rowPixels = if (sdrBase.config == Bitmap.Config.ARGB_8888) IntArray(srcWidth) else null
        var lastSrcY = -1

        var index = 0
        for (y in 0 until height) {
            val srcY = ((y + 0.5f) * srcHeight / height).toInt().coerceIn(0, srcHeight - 1)
            if (rowPixels != null && srcY != lastSrcY) {
                sdrBase.getPixels(rowPixels, 0, srcWidth, 0, srcY, srcWidth, 1)
                lastSrcY = srcY
            }
            for (x in 0 until width) {
                val srcX = ((x + 0.5f) * srcWidth / width).toInt().coerceIn(0, srcWidth - 1)
                val encodedSrgbLuma = if (rowPixels != null) {
                    val argb = rowPixels[srcX]
                    EstimatedSdrGainmapMath.encodedSrgbLuma(
                        red = ((argb ushr 16) and 0xFF) * INV_255,
                        green = ((argb ushr 8) and 0xFF) * INV_255,
                        blue = (argb and 0xFF) * INV_255,
                    )
                } else {
                    val color = sdrBase.getColor(srcX, srcY)
                    EstimatedSdrGainmapMath.encodedSrgbLuma(
                        red = color.red(),
                        green = color.green(),
                        blue = color.blue(),
                    )
                }
                val ratio = EstimatedSdrGainmapMath.estimateGainRatio(
                    encodedSrgbLuma = encodedSrgbLuma,
                    fullHdrRatio = fullHdrRatio,
                    maxGainRatio = MAX_GAIN_RATIO
                ).let {
                    HdrGainmapStrength.applyToRatio(it, MIN_GAIN_RATIO, effectivePeakRatio, strength)
                }
                val encoded = EstimatedSdrGainmapMath.encodeRatio(ratio, MIN_GAIN_RATIO, effectivePeakRatio)
                pixels[index++] = encoded.toByte()
            }
        }

        contents.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
        return contents
    }

    private fun downsampleDimension(dimension: Int): Int =
        ((dimension + DOWNSAMPLE - 1) / DOWNSAMPLE).coerceAtLeast(1)

    companion object {
        private const val TAG = "EstimatedSdrGainmapProducer"
        private const val DOWNSAMPLE = RawGainmapMath.DOWNSAMPLE
        private const val INV_255 = 1.0f / 255.0f
        private const val MIN_GAIN_RATIO = 1.0f
        private const val MAX_GAIN_RATIO = 4.0f
        private const val EPSILON = 1e-4f
        private const val MIN_DISPLAY_RATIO_FOR_HDR_TRANSITION = 1.0f
        private const val MIN_HEADROOM_DELTA = 0.01f
        private const val MIN_FULL_HDR_RATIO = 2.0f
        private const val DEFAULT_FULL_HDR_RATIO = 2.2f
    }
}
