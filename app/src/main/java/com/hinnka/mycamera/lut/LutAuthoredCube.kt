package com.hinnka.mycamera.lut

import java.nio.ByteBuffer

/** Original Cube input bounds and unnormalized RGB samples for HDR rendering. */
data class LutAuthoredCube(val size: Int, val minimum: FloatArray, val maximum: FloatArray, val samples: FloatArray)

/** Optional tail after the legacy PLUT image and recipe payload. Older readers ignore it. */
internal object LutAuthoredCubeStorage {
    const val MAX_SIZE = 65
    private const val MAGIC = 0x31435248 // HRC1 in little endian
    private const val HEADER_SIZE = 8 + 6 * Float.SIZE_BYTES

    fun create(size: Int, minimum: FloatArray, maximum: FloatArray, samples: FloatArray?): LutAuthoredCube? {
        if (size !in 2..MAX_SIZE || samples == null || samples.size != size * size * size * 3 ||
            minimum.size != 3 || maximum.size != 3 ||
            (0..2).any { !minimum[it].isFinite() || !maximum[it].isFinite() || minimum[it] >= maximum[it] } ||
            samples.any { !it.isFinite() || kotlin.math.abs(it) > 65504f }
        ) return null
        return LutAuthoredCube(size, minimum, maximum, samples)
    }

    fun byteCount(cube: LutAuthoredCube?): Int = if (cube == null) 0 else HEADER_SIZE + cube.samples.size * Float.SIZE_BYTES

    fun write(buffer: ByteBuffer, cube: LutAuthoredCube?) {
        if (cube == null) return
        buffer.putInt(MAGIC)
        buffer.putInt(cube.size)
        cube.minimum.forEach { buffer.putFloat(it) }
        cube.maximum.forEach { buffer.putFloat(it) }
        cube.samples.forEach { buffer.putFloat(it) }
    }

    fun read(buffer: ByteBuffer, hasRecipe: Boolean): LutAuthoredCube? {
        if (hasRecipe) {
            if (buffer.remaining() < Int.SIZE_BYTES) return null
            val size = buffer.int
            if (size < 0 || size > buffer.remaining()) return null
            buffer.position(buffer.position() + size)
        }
        if (buffer.remaining() < HEADER_SIZE || buffer.int != MAGIC) return null
        val size = buffer.int
        if (size !in 2..MAX_SIZE) return null
        val count = size * size * size * 3
        if (buffer.remaining() != (6 + count) * Float.SIZE_BYTES) return null
        val minimum = FloatArray(3) { buffer.float }
        val maximum = FloatArray(3) { buffer.float }
        val samples = FloatArray(count) { buffer.float }
        return create(size, minimum, maximum, samples)
    }
}
