package com.hinnka.mycamera.raw

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Shared math for Stage 1 DRO ShadowLevelMatching and deterministic 1D HDR curve extensions.
 */
object RawHdrReferenceMath {
    /** ITU-R BT.2408 HLG 1000-nit peak / 203-nit SDR diffuse white (+2.30 EV). */
    const val HDR_PEAK_RATIO = 1000f / 203f

    /** Sampling grid edge for whole-frame/tiled DRO ShadowLevelMatching. */
    const val SHADOW_MATCH_GRID_SIZE = 64

    /**
     * Shadow-only transition band in scene-linear units (after BaselineExposure).
     * Deep shadows below LOW stay anchored to LTM/HDRNet; every non-shadow pixel
     * at or above HIGH strictly receives the constant global linear gain.
     */
    const val SHADOW_ANCHOR_LOW = 0.02f
    const val SHADOW_ANCHOR_HIGH = 0.12f

    private const val MIN_RAW_SAMPLE = 1e-6f
    private const val MIN_MATCH_GAIN = 1f / 64f
    private const val MAX_MATCH_GAIN = 64f
    private const val GAMMA_ENCODE = 1.0 / 2.2
    private const val GAMMA_DECODE = 2.2
    private const val BRIGHT_BOOST_SCALE = 49806.5977 / 65535.0
    private const val SHOULDER_WINDOWS = 32
    private const val MIN_SHOULDER_SLOPE = 0.05f
    private const val SHOULDER_SLOWDOWN_RATIO = 0.96f
    private const val MIN_SHOULDER_EXCESS = 0.03f

    /**
     * Solves a global linear gain G_lin matching uncompressed linear RAW (R) to the post-LTM /
     * post-HDRNet anchor (A) using the same perceptual gamma-2.2 weighted shadow-level mask as
     * [RawGoogleLtmShadowGl].
     */
    internal class ShadowLevelMatcher(
        initialCapacity: Int = SHADOW_MATCH_GRID_SIZE * SHADOW_MATCH_GRID_SIZE,
    ) {
        private var anchorSamples = FloatArray(initialCapacity.coerceAtLeast(64))
        private var rawSamples = FloatArray(initialCapacity.coerceAtLeast(64))
        private var count = 0

        fun add(anchorScenePeak: Float, rawScenePeak: Float) {
            if (!anchorScenePeak.isFinite() || !rawScenePeak.isFinite()) return
            if (anchorScenePeak <= 0f || rawScenePeak <= MIN_RAW_SAMPLE) return
            if (count == anchorSamples.size) {
                val nextSize = anchorSamples.size * 2
                anchorSamples = anchorSamples.copyOf(nextSize)
                rawSamples = rawSamples.copyOf(nextSize)
            }
            anchorSamples[count] = anchorScenePeak
            rawSamples[count] = rawScenePeak
            count++
        }

        fun solve(): Float {
            if (count == 0) return 1f

            var targetSum = 0.0
            var baseWeightSum = 0.0
            val baseWeights = FloatArray(count)
            for (i in 0 until count) {
                val maskTarget = anchorSamples[i].coerceIn(0.01f, 1.0f)
                val encoded = maskTarget.pow(0.35f)
                val triangle = min((1.0f - abs(encoded + encoded - 1.0f)) * 1.25f, 1.0f).coerceAtLeast(0f)
                val smoothMask = triangle * triangle * (3.0f - 2.0f * triangle)
                val baseWeight = smoothMask.pow(2.85700011f).coerceIn(0f, 1f)
                baseWeights[i] = baseWeight
                targetSum += maskTarget
                baseWeightSum += baseWeight
            }

            val inverseArea = 1.0 / count
            val bright = ((targetSum * inverseArea - 0.7) / 0.3).coerceIn(0.0, 1.0)
            val brightSquared = bright * bright
            val boost = baseWeightSum * inverseArea * brightSquared * brightSquared * BRIGHT_BOOST_SCALE

            var anchorWeighted = 0.0
            var rawWeighted = 0.0
            var totalWeight = 0.0
            for (i in 0 until count) {
                val weight = min(baseWeights[i].toDouble() + boost, 1.0) + 1e-6
                anchorWeighted += weight * anchorSamples[i].toDouble().pow(GAMMA_ENCODE)
                rawWeighted += weight * rawSamples[i].toDouble().pow(GAMMA_ENCODE)
                totalWeight += weight
            }
            if (totalWeight <= 0.0 || anchorWeighted <= 0.0 || rawWeighted <= 0.0) return 1f

            val anchorLevel = (anchorWeighted / totalWeight).pow(GAMMA_DECODE)
            val rawLevel = (rawWeighted / totalWeight).pow(GAMMA_DECODE)
            if (rawLevel <= 0.0 || !anchorLevel.isFinite() || !rawLevel.isFinite()) return 1f
            val gain = (anchorLevel / rawLevel).toFloat()
            return if (gain.isFinite() && gain > 0f) {
                gain.coerceIn(MIN_MATCH_GAIN, MAX_MATCH_GAIN)
            } else {
                1f
            }
        }
    }

    /**
     * C1-continuous rational HDR shoulder joined onto a monotonic 1D linear-output SDR curve.
     * For x <= joinInput the original SDR curve is preserved verbatim; for x > joinInput:
     *   y(x) = joinOutput + H * (joinSlope * (x - joinInput)) / (H + joinSlope * (x - joinInput))
     * where H = max(HDR_PEAK_RATIO - joinOutput, 0.25).
     */
    data class LinearCurveExtension(
        val joinInput: Float,
        val joinOutput: Float,
        val joinSlope: Float,
    ) {
        fun evaluate(input: Float, sampleSdr: (Float) -> Float): Float {
            val x = if (input.isFinite()) input.coerceAtLeast(0f) else 0f
            if (x <= joinInput) return sampleSdr(x)
            val headroom = max(HDR_PEAK_RATIO - joinOutput, 0.25f)
            val delta = max(joinSlope, 0f) * (x - joinInput)
            return joinOutput + headroom * (delta / (headroom + delta))
        }
    }

    /**
     * Deterministically solves the shoulder join point of a monotonic 1D linear-output curve
     * uniformly sampled on [0, 1].
     */
    fun solveLinearCurveExtension(
        linearSamples: FloatArray,
        minJoinInput: Float = 0.18f,
        maxJoinInput: Float = 0.96f,
    ): LinearCurveExtension {
        require(linearSamples.size >= 8) { "1D HDR curve extension needs at least 8 samples" }
        val lastIndex = linearSamples.lastIndex
        val samples = FloatArray(linearSamples.size)
        var running = 0f
        for (i in linearSamples.indices) {
            val v = linearSamples[i]
            if (v.isFinite() && v >= running) running = v
            samples[i] = running
        }

        val span = (lastIndex / SHOULDER_WINDOWS).coerceAtLeast(2)
        val dx = span.toFloat() / lastIndex.toFloat()
        val startIndex = (minJoinInput * lastIndex).toInt().coerceIn(span, (lastIndex - 2 * span).coerceAtLeast(span))
        val endIndex = (maxJoinInput * lastIndex).toInt().coerceIn(startIndex, (lastIndex - 2 * span).coerceAtLeast(startIndex))
        val endValue = samples[lastIndex]

        for (index in startIndex..endIndex) {
            val incoming = (samples[index] - samples[index - span]) / dx
            val near = (samples[index + span] - samples[index]) / dx
            val far = (samples[index + 2 * span] - samples[index + span]) / dx
            if (incoming < MIN_SHOULDER_SLOPE) continue
            if (near >= incoming * SHOULDER_SLOWDOWN_RATIO) continue
            if (far >= near) continue

            val x = index.toFloat() / lastIndex.toFloat()
            val projectedAtOne = samples[index] + incoming * (1f - x)
            if (projectedAtOne > endValue + MIN_SHOULDER_EXCESS) {
                return LinearCurveExtension(
                    joinInput = x,
                    joinOutput = samples[index],
                    joinSlope = incoming,
                )
            }
        }

        val terminalSlope = ((samples[lastIndex] - samples[lastIndex - span]) / dx).coerceAtLeast(0f)
        return LinearCurveExtension(
            joinInput = 1f,
            joinOutput = endValue,
            joinSlope = terminalSlope,
        )
    }
}
