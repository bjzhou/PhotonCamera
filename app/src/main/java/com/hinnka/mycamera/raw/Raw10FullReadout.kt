package com.hinnka.mycamera.raw

import java.nio.ByteBuffer

/** Detects binned payloads delivered inside a full-size RAW10 buffer. */
internal object Raw10FullReadout {
    fun requireValid(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, blackLevel: Int) {
        val rowBytes = width / 4 * 5L
        require(width >= TILE && width % 4 == 0 && height >= TILE && rowStride >= rowBytes &&
            (height - 1L) * rowStride + rowBytes <= buffer.remaining()
        ) { "Invalid full-resolution RAW10 plane layout" }
        val offset = buffer.position()

        fun sample(x: Int, y: Int): Int {
            val group = offset + y * rowStride + x / 4 * 5
            val phase = x and 3
            val upper = buffer.get(group + phase).toInt() and 0xff
            val lower = (buffer.get(group + 4).toInt() shr (phase * 2)) and 3
            return (upper shl 2) or lower
        }

        val tilesX = width / TILE
        val tilesY = height / TILE
        var left = tilesX
        var top = tilesY
        var right = -1
        var bottom = -1
        val emptyLevel = (blackLevel / 2).coerceAtLeast(1)
        for (tileY in 0 until tilesY) {
            for (tileX in 0 until tilesX) {
                val x = tileX * TILE + 3
                val y = tileY * TILE + 3
                val first = sample(x, y)
                if (first < emptyLevel && (0..3).all { dy ->
                        (0..3).all { dx -> sample(x + 15 * dx, y + 15 * dy) == first }
                    }
                ) continue
                left = minOf(left, tileX)
                top = minOf(top, tileY)
                right = maxOf(right, tileX)
                bottom = maxOf(bottom, tileY)
            }
        }
        // A fully dark frame contains no spatial evidence either way.
        if (right < 0) return
        val activeWidth = if (right == tilesX - 1) width - left * TILE else (right + 1 - left) * TILE
        val activeHeight = if (bottom == tilesY - 1) height - top * TILE else (bottom + 1 - top) * TILE
        require(activeWidth.toLong() * activeHeight * 10 >= width.toLong() * height * 9) {
            "Only ${activeWidth}x$activeHeight of the ${width}x$height RAW10 buffer is populated"
        }

        val matchingSquares = IntArray(4)
        val differentNeighbors = IntArray(4)
        var samples = 0
        val startX = (width / 10) and -2
        val startY = (height / 10) and -2
        for (y in startY until height * 9 / 10 - 3 step 16) {
            for (x in startX until width * 9 / 10 - 3 step 16) {
                samples++
                for (phase in matchingSquares.indices) {
                    val sx = x + (phase and 1)
                    val sy = y + (phase shr 1)
                    val value = sample(sx, sy)
                    if (value == sample(sx + 1, sy) && value == sample(sx, sy + 1) &&
                        value == sample(sx + 1, sy + 1)
                    ) {
                        matchingSquares[phase]++
                        if (value != sample(sx + 2, sy)) differentNeighbors[phase]++
                    }
                }
            }
        }
        require(matchingSquares.indices.none { phase ->
            matchingSquares[phase] * 10 >= samples * 9 &&
                differentNeighbors[phase] * 20 >= matchingSquares[phase]
        }) { "Full-resolution RAW10 payload contains a binned frame with repeated 2x2 pixels" }
    }

    private const val TILE = 64
}
