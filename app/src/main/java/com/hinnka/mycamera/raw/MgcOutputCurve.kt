package com.hinnka.mycamera.raw

/** MGC linear tone output → scene-referred input to the shared ACR3 curve (pure inverse ACR3). */
internal object MgcOutputCurve {
    private const val SAMPLE_COUNT = 65537
    private val preAcrSamples by lazy {
        FloatArray(SAMPLE_COUNT) { index ->
            val input = index.toFloat() / (SAMPLE_COUNT - 1)
            ACR3Curve.inputForOutput(input)
        }
    }

    fun samples(): FloatArray = preAcrSamples

    fun toPreAcr3(input: Float): Float {
        val samples = preAcrSamples
        val index = input.coerceIn(0f, 1f) * samples.lastIndex
        val lower = index.toInt().coerceAtMost(samples.lastIndex - 1)
        val fraction = index - lower
        return samples[lower] + (samples[lower + 1] - samples[lower]) * fraction
    }
}
