package com.hinnka.mycamera.raw

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/** CPU-generated V25 Lanczos phase coefficients for both unrotated output axes. */
internal class RawLanczosCoefficients(geometry: RawOutputGeometry) {
    private val outputWidth = if (geometry.rotation % 180 == 0) geometry.width else geometry.height
    private val outputHeight = if (geometry.rotation % 180 == 0) geometry.height else geometry.width
    val width = minOf(outputWidth + outputHeight, MAX_TEXTURE_WIDTH)
    val height = (outputWidth + outputHeight + width - 1) / width
    val texels: IntBuffer = ByteBuffer.allocateDirect(width * height * 4 * Int.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asIntBuffer()

    init {
        writeAxis(outputWidth, geometry.sourceBounds.width, geometry.lanczosSharpenStrength)
        writeAxis(outputHeight, geometry.sourceBounds.height, geometry.lanczosSharpenStrength)
        texels.position(0)
    }

    private fun writeAxis(targetSize: Int, sourceSize: Int, strength: Float) {
        val scale = targetSize.toFloat() / sourceSize
        val tapCount = if (strength > 0f) 8 else 6
        val offset = if (strength > 0f) 3 else 2
        val coefficients = FloatArray(tapCount)
        val packedWeights = IntArray(tapCount)
        for (destination in 0 until targetSize) {
            val position = (destination + 0.5f) / scale - 0.5f
            val firstTap = floor(position).toInt() - offset
            val first = maxOf(0, -firstTap)
            val last = minOf(tapCount - 1, sourceSize - 1 - firstTap)
            var sum = 0f
            for (i in first..last) {
                val distance = firstTap + i - position
                val coefficient = if (strength == 0f) lanczos(distance) else {
                    (1f + 2f * strength) * lanczos(distance) -
                        strength * lanczos(distance - 1f) - strength * lanczos(distance + 1f)
                }
                coefficients[i] = coefficient
                sum += coefficient
            }

            packedWeights.fill(0)
            val fixedScale = 64f / sum
            var fixedSum = 0
            var strongest = first
            for (i in first..last) {
                val scaled = coefficients[i] * fixedScale
                val rounded = if (scaled >= 0f) (scaled + 0.5f).toInt() else (scaled - 0.5f).toInt()
                val weight = rounded.coerceIn(-128, 127)
                packedWeights[i] = weight
                fixedSum += weight
                if (abs(weight) > abs(packedWeights[strongest])) strongest = i
            }
            // V25 corrects the largest quantized tap so every phase has unit DC gain.
            packedWeights[strongest] += 64 - fixedSum

            var even = 0
            var odd = 0
            for (i in 0 until tapCount step 2) {
                even = even or ((packedWeights[i] and 0xff) shl (i * 4))
                odd = odd or ((packedWeights[i + 1] and 0xff) shl (i * 4))
            }
            texels.put(firstTap).put(even).put(odd).put(0)
        }
    }

    private fun lanczos(distance: Float): Float {
        val x = abs(distance)
        if (x < 1e-6f) return 1f
        if (x >= 3f) return 0f
        val phase = PI.toFloat() * x
        val windowPhase = phase / 3f
        return (sin(phase) / phase) * (sin(windowPhase) / windowPhase)
    }

    companion object {
        // The table may describe a tiled output wider than any individual render target.
        private const val MAX_TEXTURE_WIDTH = 2048
    }
}
