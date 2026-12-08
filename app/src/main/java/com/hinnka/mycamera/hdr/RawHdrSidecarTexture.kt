package com.hinnka.mycamera.hdr

import android.graphics.Bitmap
import android.graphics.ColorSpace
import com.hinnka.mycamera.raw.RawDemosaicProcessor
import java.nio.ByteBuffer

enum class RawHdrSidecarEncoding {
    LUMINANCE_F16,
    RGB_F16;

    internal fun packedWidth(width: Int): Int = when (this) {
        LUMINANCE_F16 -> width / 2 + width % 2
        RGB_F16 -> Math.multiplyExact(width, 2)
    }
}

/** A view of the RAW HDR grid owned by the RAW renderer's EGL context. */
class RawHdrSidecarTexture internal constructor(
    val width: Int,
    val height: Int,
    val sdrWidth: Int,
    val sdrHeight: Int,
    internal val textureId: Int,
    private val owner: RawDemosaicProcessor,
    val encoding: RawHdrSidecarEncoding = RawHdrSidecarEncoding.LUMINANCE_F16,
) {
    /** Runs [block] with the owner context current. The texture ID is valid only inside the block. */
    suspend fun <T> withTexture(block: (Int) -> T): T = owner.withHdrSidecarTexture(this, block)

    suspend fun readPixels(): RawHdrSidecarPixels? = owner.snapshotHdrSidecarPixels(this)

    suspend fun release() = owner.releaseHdrSidecarTexture(this)
}

/**
 * Packed RGBA8 rows in Bitmap order. Each texel stores two little-endian IEEE half floats.
 * The luma format stores two luminance samples per texel. The RGB format stores R/G and B/1
 * in successive texels, resulting in the exact row layout of an RGBA_F16 bitmap.
 */
data class RawHdrSidecarPixels(
    val width: Int,
    val height: Int,
    val sdrWidth: Int,
    val sdrHeight: Int,
    val bytes: ByteArray,
    val encoding: RawHdrSidecarEncoding = RawHdrSidecarEncoding.LUMINANCE_F16,
    val requiresExposureMatch: Boolean = false,
) {
    internal fun toRgbBitmap(): Bitmap? {
        if (encoding != RawHdrSidecarEncoding.RGB_F16 || width <= 0 || height <= 0 ||
            bytes.size.toLong() != width.toLong() * height * 8L
        ) return null
        val bitmap = Bitmap.createBitmap(
            width, height, Bitmap.Config.RGBA_F16, false,
            ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB),
        )
        try {
            val rowBytes = width * 8
            val pixels = if (bitmap.rowBytes == rowBytes) {
                ByteBuffer.wrap(bytes)
            } else {
                ByteBuffer.allocate(bitmap.byteCount).apply {
                    for (row in 0 until height) {
                        position(row * bitmap.rowBytes)
                        put(bytes, row * rowBytes, rowBytes)
                    }
                    rewind()
                }
            }
            bitmap.copyPixelsFromBuffer(pixels)
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }
}
