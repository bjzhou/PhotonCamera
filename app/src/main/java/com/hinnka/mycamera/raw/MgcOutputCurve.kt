package com.hinnka.mycamera.raw

import kotlin.math.pow

/**
 * Maps MGC linear tone outputs into the scene-referred pre-ACR3 linear space.
 *
 * - [samples] (HDRNet): pure inverse ACR3, since HDRNet already learns its global contrast.
 * - [ltmSamples] (Google LTM): applies a neutral, zero-midgray (0.18 -> 0.18, 0 EV) symmetric
 *   sRGB-domain pivot S-curve matching ACR3's midtone contrast (~1.30) before inverse ACR3,
 *   restoring fusion-flattened contrast without shifting midgray or injecting Google color bias.
 */
internal object MgcOutputCurve {
    private const val SAMPLE_COUNT = 65537
    private const val LTM_MIDGRAY_LINEAR = 0.18
    private const val LTM_CONTRAST = 1.30
    private val LTM_MIDGRAY_SRGB = encodeSrgb(LTM_MIDGRAY_LINEAR)

    private val preAcrSamples by lazy {
        FloatArray(SAMPLE_COUNT) { index ->
            val input = index.toFloat() / (SAMPLE_COUNT - 1)
            ACR3Curve.inputForOutput(input)
        }
    }

    private val ltmPreAcrSamples by lazy {
        FloatArray(SAMPLE_COUNT) { index ->
            val input = index.toDouble() / (SAMPLE_COUNT - 1)
            ACR3Curve.inputForOutput(decodeSrgb(neutralPivotS(input, LTM_CONTRAST)))
        }
    }

    fun samples(): FloatArray = preAcrSamples

    fun ltmSamples(): FloatArray = ltmPreAcrSamples

    fun toPreAcr3(input: Float): Float {
        val samples = preAcrSamples
        val index = input.coerceIn(0f, 1f) * samples.lastIndex
        val lower = index.toInt().coerceAtMost(samples.lastIndex - 1)
        val fraction = index - lower
        return samples[lower] + (samples[lower + 1] - samples[lower]) * fraction
    }

    private fun neutralPivotS(linearInput: Double, contrast: Double): Double {
        val u = encodeSrgb(linearInput.coerceIn(0.0, 1.0))
        val pivot = LTM_MIDGRAY_SRGB
        return if (u <= pivot) {
            pivot * (u / pivot).pow(contrast)
        } else {
            1.0 - (1.0 - pivot) * ((1.0 - u) / (1.0 - pivot)).pow(contrast)
        }
    }

    private fun encodeSrgb(linear: Double): Double = if (linear <= 0.0031308) {
        linear * 12.92
    } else {
        1.055 * linear.pow(1.0 / 2.4) - 0.055
    }

    private fun decodeSrgb(encoded: Double): Float = if (encoded <= 0.04045) {
        (encoded / 12.92).toFloat()
    } else {
        ((encoded + 0.055) / 1.055).pow(2.4).toFloat()
    }
}
