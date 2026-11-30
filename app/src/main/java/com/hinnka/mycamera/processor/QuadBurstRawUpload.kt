package com.hinnka.mycamera.processor

import android.graphics.ImageFormat
import android.graphics.Rect
import android.opengl.GLES30
import com.hinnka.mycamera.model.SafeImage
import com.hinnka.mycamera.raw.RawPackedUnpacker
import com.hinnka.mycamera.utils.LargeDirectBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Keeps packed camera frames readable until their last strip has been submitted. */
internal class QuadBurstRawUpload(private val crop: Rect) : AutoCloseable {
    class Plane internal constructor(image: SafeImage) {
        val format = image.sourceFormat
        val height = image.height
        val rowStride: Int
        val buffer: ByteBuffer

        init {
            image.validateBufferLayout()
            val plane = image.image.planes.single()
            rowStride = plane.rowStride
            buffer = plane.buffer.duplicate().order(ByteOrder.nativeOrder())
            val minimumRowBytes = when (format) {
                ImageFormat.RAW_SENSOR -> {
                    require(plane.pixelStride == Short.SIZE_BYTES && rowStride % Short.SIZE_BYTES == 0)
                    image.width.toLong() * Short.SIZE_BYTES
                }
                ImageFormat.RAW10, ImageFormat.RAW12 -> {
                    require(image.width % 4 == 0 && height % 2 == 0)
                    image.width.toLong() / 4 * if (format == ImageFormat.RAW10) 5 else 6
                }
                else -> error("Unsupported Quad Bayer RAW format $format")
            }
            require(rowStride >= minimumRowBytes && (height - 1L) * rowStride + minimumRowBytes <= buffer.remaining()) {
                "Quad Bayer RAW plane cannot address ${image.width}x$height at stride $rowStride"
            }
        }
    }

    private var staging: ByteBuffer? = null

    fun upload(
        source: Plane,
        texture: Int,
        firstRow: Int,
        rows: Int,
        destinationRow: Int = 0,
        inspect: ((ByteBuffer, Int) -> Unit)? = null,
    ) {
        require(firstRow >= 0 && rows > 0 && firstRow + rows <= crop.height())
        val width = crop.width()
        val sourceY = crop.top + firstRow
        val pixels: ByteBuffer
        val stride: Int
        if (source.format == ImageFormat.RAW_SENSOR) {
            stride = source.rowStride / Short.SIZE_BYTES
            pixels = source.buffer.duplicate().order(ByteOrder.nativeOrder())
            pixels.position(pixels.position() + sourceY * source.rowStride + crop.left * Short.SIZE_BYTES)
        } else {
            // Native decoding works on entire packing groups and even row counts.
            // These expanded input bounds stay within the validated camera plane.
            val left = crop.left and -4
            val top = sourceY and -2
            val bottom = (sourceY + rows + 1) and -2
            stride = ((crop.right + 3) and -4) - left
            val input = source.buffer.duplicate()
            val bytesPerGroup = if (source.format == ImageFormat.RAW10) 5 else 6
            input.position(input.position() + top * source.rowStride + left / 4 * bytesPerGroup)
            val unpacked = stagingBuffer(stride.toLong() * (bottom - top) * Short.SIZE_BYTES)
            RawPackedUnpacker.unpackInto(
                source.format, input.slice(), stride, bottom - top, source.rowStride, unpacked,
            )
            pixels = unpacked.duplicate().order(ByteOrder.nativeOrder())
            pixels.position(((sourceY - top) * stride + crop.left - left) * Short.SIZE_BYTES)
        }
        inspect?.invoke(pixels, stride)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, Short.SIZE_BYTES)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, stride)
        try {
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, destinationRow, width, rows,
                GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, pixels,
            )
        } finally {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private fun stagingBuffer(bytes: Long): ByteBuffer {
        staging?.let { if (it.capacity() >= bytes) return it }
        close()
        return checkNotNull(LargeDirectBuffer.allocate(bytes, "Quad Bayer RAW strip")).also { staging = it }
    }

    override fun close() {
        LargeDirectBuffer.free(staging)
        staging = null
    }
}
