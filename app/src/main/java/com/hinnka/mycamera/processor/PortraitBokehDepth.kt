package com.hinnka.mycamera.processor

import com.hinnka.mycamera.ml.PortraitMatte
import com.hinnka.mycamera.ml.RelativeDepthMap
import kotlin.math.roundToInt

/** Combines a refined portrait matte with the corresponding DA3 depth map. */
internal object PortraitBokehDepth {
    data class Result(
        val matte: PortraitMatte,
        val representativeDisparity: Float,
    )

    private const val CORE_ALPHA = 0.5f
    private const val BINS = 256

    fun fromMatte(depth: RelativeDepthMap, matte: PortraitMatte, fallbackDisparity: Float): Result? {
        require(fallbackDisparity in 0f..1f) { "Fallback disparity must be normalized" }
        val base = matte.base
        val region = base.region
        val weights = DoubleArray(BINS)
        val disparitySums = DoubleArray(BINS)
        var totalWeight = 0.0
        var hasSubject = false

        // Count the base grid once, at its location in the original image.
        val depthX = FloatArray(base.width) { x ->
            val u = region.left + (x + 0.5f) / base.width * region.width
            (u * depth.width - 0.5f).coerceIn(0f, depth.width - 1f)
        }
        for (y in 0 until base.height) {
            val v = region.top + (y + 0.5f) / base.height * region.height
            val depthY = (v * depth.height - 0.5f).coerceIn(0f, depth.height - 1f)
            for (x in 0 until base.width) {
                val index = y * base.width + x
                val alpha = base.values[index]
                if (alpha == 0f) continue
                hasSubject = true
                if (alpha < CORE_ALPHA) continue

                val disparity = sampleDepth(depth, depthX[x], depthY)
                if (disparity !in 0f..1f) continue
                val bin = (disparity * (BINS - 1)).roundToInt()
                val weight = alpha.toDouble() * alpha
                weights[bin] += weight
                disparitySums[bin] += weight * disparity
                totalWeight += weight
            }
        }

        if (!hasSubject) return null
        var representative = fallbackDisparity
        if (totalWeight > 0.0) {
            var cumulative = 0.0
            for (bin in weights.indices) {
                cumulative += weights[bin]
                if (cumulative >= totalWeight * 0.5) {
                    representative = (disparitySums[bin] / weights[bin]).toFloat()
                    break
                }
            }
        }
        return Result(
            matte = matte,
            representativeDisparity = representative,
        )
    }

    private fun sampleDepth(depth: RelativeDepthMap, x: Float, y: Float): Float {
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = minOf(x0 + 1, depth.width - 1)
        val y1 = minOf(y0 + 1, depth.height - 1)
        val fx = x - x0
        val fy = y - y0
        val top = depth.values[y0 * depth.width + x0] * (1f - fx) + depth.values[y0 * depth.width + x1] * fx
        val bottom = depth.values[y1 * depth.width + x0] * (1f - fx) + depth.values[y1 * depth.width + x1] * fx
        return top * (1f - fy) + bottom * fy
    }
}
