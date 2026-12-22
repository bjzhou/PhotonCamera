package com.hinnka.mycamera.raw

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Validates and encodes large PGTM gain arrays outside Kotlin's per-element hot loop. */
internal object DngProfileGainTableValidation {
    private val nativeAvailable = runCatching {
        System.loadLibrary("my-native-lib")
    }.isSuccess

    fun validate(gains: FloatArray, minimum: Float, maximum: Float): Boolean {
        if (gains.isEmpty() || !minimum.isFinite() || !maximum.isFinite() || maximum < minimum) {
            return false
        }
        if (nativeAvailable) {
            val nativeResult = runCatching {
                validateGainsNative(gains, minimum, maximum)
            }.getOrNull()
            if (nativeResult != null) return nativeResult
        }
        // Local JVM tests do not load the Android native library. Keep an allocation-free
        // reference fallback; production reaches the OpenMP implementation above.
        for (index in gains.indices) {
            val value = gains[index]
            if (!value.isFinite() || value < minimum || value > maximum) return false
        }
        return true
    }

    /**
     * Single-pass min/max computation plus bulk float32 serialization into [outBytes] starting at
     * [byteOffset]. Returns `(clampedMin, clampedMax)` via [outMinMax].
     */
    fun encodeFloat32Gains(
        gains: FloatArray,
        outBytes: ByteArray,
        byteOffset: Int,
        byteOrder: ByteOrder,
        minimum: Float,
        maximum: Float,
        outMinMax: FloatArray,
    ): Boolean {
        if (gains.isEmpty() || outMinMax.size < 2) return false
        if (nativeAvailable) {
            val ok = runCatching {
                encodeFloat32GainsNative(
                    gains = gains,
                    outBytes = outBytes,
                    byteOffset = byteOffset,
                    littleEndian = byteOrder == ByteOrder.LITTLE_ENDIAN,
                    minimum = minimum,
                    maximum = maximum,
                    outMinMax = outMinMax,
                )
            }.getOrDefault(false)
            if (ok) return true
        }
        var gainMin = gains[0]
        var gainMax = gains[0]
        for (index in 1 until gains.size) {
            val v = gains[index]
            if (v < gainMin) gainMin = v
            if (v > gainMax) gainMax = v
        }
        val clampedMin = gainMin.coerceIn(minimum, maximum)
        val clampedMax = gainMax.coerceIn(clampedMin, maximum)
        outMinMax[0] = clampedMin
        outMinMax[1] = clampedMax
        ByteBuffer.wrap(outBytes, byteOffset, gains.size * Float.SIZE_BYTES)
            .order(byteOrder)
            .asFloatBuffer()
            .put(gains)
        return true
    }

    private external fun validateGainsNative(
        gains: FloatArray,
        minimum: Float,
        maximum: Float,
    ): Boolean

    private external fun encodeFloat32GainsNative(
        gains: FloatArray,
        outBytes: ByteArray,
        byteOffset: Int,
        littleEndian: Boolean,
        minimum: Float,
        maximum: Float,
        outMinMax: FloatArray,
    ): Boolean
}
