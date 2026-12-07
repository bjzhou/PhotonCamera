package com.hinnka.mycamera.processor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lens Blur focal range: the ramped `cr_1d_range` [r0, r1, r2, r3] over
 * normalized depth where smaller values are nearer. [r1, r2] is in focus,
 * the defocus ramps linearly to full blur at r0 / r3.
 */
internal data class LensBlurFocalRange(
    val lowerNone: Float,
    val lowerFull: Float,
    val upperFull: Float,
    val upperNone: Float,
) {
    companion object {
        private const val RAMP_SIZE = 0.8f
        private const val SAMPLE_MIN_SIZE = 0.2f
        internal const val MAX_FOCUS_WIDTH = 0.5f
        private const val SAMPLE_EDGE_SNAP = 0.1f
        private const val HISTOGRAM_BINS = 256
        private const val LOW_PERCENTILE = 0.01f
        private const val HIGH_PERCENTILE = 0.99f
        private const val SUBJECT_LOW_PERCENTILE = 0.02
        private const val SUBJECT_HIGH_PERCENTILE = 0.98

        /**
         * `GetAreaDepthRangeFromNegative` takes p1 / p99 of the base depth inside
         * the picker rectangle. The input samples are normalized DA3 disparities.
         */
        fun forPointSamples(samples: FloatArray): LensBlurFocalRange {
            require(samples.isNotEmpty()) { "The focus rectangle must contain at least one sample" }
            val histogram = IntArray(HISTOGRAM_BINS)
            for (disparity in samples) {
                histogram[depthCode(disparity)]++
            }
            val (lo, hi) = percentileRange(histogram, samples.size)
            return fromSample(lo, hi)
        }

        /** Covers the surface's 8-bit render depths, quantized outward to whole percentages. */
        fun forSubject(minDisparity: Float, maxDisparity: Float): LensBlurFocalRange {
            val nearPercent = depthCode(maxDisparity) * 100.0 / (HISTOGRAM_BINS - 1)
            val farPercent = depthCode(minDisparity) * 100.0 / (HISTOGRAM_BINS - 1)
            val lo = (floor(nearPercent) / 100.0).toFloat()
            val hi = (ceil(farPercent) / 100.0).toFloat()
            return LensBlurFocalRange(lo - RAMP_SIZE, lo, hi, hi + RAMP_SIZE)
        }

        /**
         * `GetDepthRangeFromMaskAndDepth` brackets the alpha-weighted P2/P98 depth
         * samples and clips an overly wide interval at the far end.
         */
        fun forSubjectDepthHistogram(weights: DoubleArray): LensBlurFocalRange? {
            require(weights.size == HISTOGRAM_BINS)
            val total = weights.sum()
            if (total <= 0.0) return null

            val lowWeight = total * SUBJECT_LOW_PERCENTILE
            val highWeight = total * SUBJECT_HIGH_PERCENTILE
            var cumulative = 0.0
            var nearBin = -1
            for (index in weights.indices) {
                cumulative += weights[index]
                if (nearBin < 0 && cumulative > lowWeight) nearBin = index
                if (cumulative > highWeight) {
                    val near = nearBin / (HISTOGRAM_BINS - 1f)
                    val far = min(index / (HISTOGRAM_BINS - 1f), near + MAX_FOCUS_WIDTH)
                    return forSubject(1f - far, 1f - near)
                }
            }
            return null
        }

        /** The renderer's relative disparity is nearer-is-larger; Lens Blur depth is nearer-is-smaller. */
        fun lensDepth(disparity: Float): Float = 1f - disparity.coerceIn(0f, 1f)

        /** The lens blur base depth texture stores one unsigned normalized byte per pixel. */
        fun depthCode(disparity: Float): Int = (lensDepth(disparity) * (HISTOGRAM_BINS - 1)).roundToInt()

        private fun percentileRange(histogram: IntArray, total: Int): Pair<Float, Float> {
            var cumulative = 0f
            var lo = 0f
            var hi = 0f
            var foundLo = false
            var foundHi = false
            for (index in histogram.indices) {
                cumulative += histogram[index].toFloat() / total
                if (!foundLo && cumulative > LOW_PERCENTILE) {
                    foundLo = true
                    lo = index / (HISTOGRAM_BINS - 1f)
                }
                if (!foundHi && cumulative > HIGH_PERCENTILE) {
                    foundHi = true
                    hi = index / (HISTOGRAM_BINS - 1f)
                }
            }
            return lo to hi
        }

        private fun fromSample(sampleA: Float, sampleB: Float): LensBlurFocalRange {
            val lo = min(sampleA, sampleB).coerceIn(0f, 1f)
            val hi = max(sampleA, sampleB).coerceIn(0f, 1f)
            var r0 = lo - RAMP_SIZE
            var r1 = lo
            var r2 = hi
            var r3 = hi + RAMP_SIZE
            if (lo < SAMPLE_EDGE_SNAP) {
                r0 -= lo
                r1 = 0f
            }
            if (hi > 1f - SAMPLE_EDGE_SNAP) {
                r2 = 1f
                r3 += 1f - hi
            }
            return LensBlurFocalRange(r0, r1, r2, r3)
                .limitSize(SAMPLE_MIN_SIZE, MAX_FOCUS_WIDTH)
                .rounded()
        }
    }

    /** `cr_1d_range::LimitSize`: keeps the in-focus width within [minSize, maxSize] inside [0, 1]. */
    private fun limitSize(minSize: Float, maxSize: Float): LensBlurFocalRange {
        var r0 = lowerNone
        var r1 = lowerFull
        var r2 = upperFull
        var r3 = upperNone
        val width = r2 - r1
        if (width in minSize..maxSize) return this
        if (width < minSize) {
            val grow = (minSize - width) * 0.5f
            r0 -= grow
            r1 -= grow
            r2 += grow
            r3 += grow
        }
        if (r1 > 1f - minSize) {
            val lowerShift = 1f - minSize - r1
            val upperShift = 1f - r2
            r0 += lowerShift
            r1 += lowerShift
            r2 += upperShift
            r3 += upperShift
        }
        if (r2 < minSize) {
            val upperShift = minSize - r2
            val lowerShift = -r1
            r2 += upperShift
            r3 += upperShift
            r0 += lowerShift
            r1 += lowerShift
        }
        if (r2 - r1 > maxSize) {
            val shrink = (r2 - r1 - maxSize) * 0.5f
            r0 += shrink
            r1 += shrink
            r2 -= shrink
            r3 -= shrink
        }
        return LensBlurFocalRange(r0, r1, r2, r3)
    }

    /** `cr_1d_range::Rounded`: Camera Raw stores the range as whole percentages. */
    private fun rounded(): LensBlurFocalRange = LensBlurFocalRange(
        roundPercent(lowerNone),
        roundPercent(lowerFull),
        roundPercent(upperFull),
        roundPercent(upperNone),
    )

    private fun roundPercent(value: Float): Float {
        val percentage = value.toDouble() * 100.0
        val offset = if (percentage > 0.0) 0.5 else -0.5
        return ((percentage + offset).toInt() * 0.01).toFloat()
    }
}
