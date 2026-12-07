package com.hinnka.mycamera.lut

import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.GLES30
import java.nio.ByteBuffer

/** One in-flight eye sample, mapped only after its pixel transfer has completed. */
internal class PreviewEyeFocusReadbackGl(private val timing: VideoRenderTiming?) {
    private data class Sample(
        val width: Int,
        val height: Int,
        val fence: Long,
        val isCurrent: () -> Boolean,
        val onBitmap: (Bitmap) -> Unit,
    )

    private var bufferId = 0
    private var capacity = 0
    private var pending: Sample? = null
    val inFlight: Boolean get() = pending != null

    fun submit(width: Int, height: Int, isCurrent: () -> Boolean, onBitmap: (Bitmap) -> Unit) {
        check(!inFlight)
        try {
            timing.cpu("raw.eyeFocus.read.submit") {
                if (bufferId == 0) {
                    val names = IntArray(1)
                    GLES30.glGenBuffers(1, names, 0)
                    bufferId = names[0]
                    check(bufferId != 0) { "Eye focus pixel pack buffer allocation failed" }
                }
                val bytes = width * height * 4
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, bufferId)
                if (capacity != bytes) {
                    GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, bytes, null, GLES30.GL_STREAM_READ)
                    capacity = bytes
                }
                GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
                val error = GLES30.glGetError()
                check(error == GLES30.GL_NO_ERROR) { "Eye focus pixel transfer failed: $error" }
                val fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                check(fence != 0L) { "Eye focus pixel transfer fence allocation failed" }
                pending = Sample(width, height, fence, isCurrent, onBitmap)
            }
        } catch (failure: RuntimeException) {
            release()
            throw failure
        } finally {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }
    }

    fun poll() {
        val sample = pending ?: return
        if (!sample.isCurrent()) {
            release()
            return
        }
        when (val status = GLES30.glClientWaitSync(sample.fence, 0, 0)) {
            GLES30.GL_TIMEOUT_EXPIRED -> return
            GLES30.GL_ALREADY_SIGNALED, GLES30.GL_CONDITION_SATISFIED -> Unit
            else -> {
                release()
                error("Eye focus pixel transfer fence failed: $status")
            }
        }
        GLES30.glDeleteSync(sample.fence)
        pending = null
        val bitmap = timing.cpu("raw.eyeFocus.read.map") {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, bufferId)
            try {
                mapPreviewPixelPackBitmap(sample.width, sample.height)
            } finally {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            }
        }
        if (bitmap != null) sample.onBitmap(bitmap)
    }

    fun resetAfterContextLoss() {
        bufferId = 0
        capacity = 0
        pending = null
    }

    fun release() {
        pending?.let { GLES30.glDeleteSync(it.fence) }
        if (bufferId != 0) GLES30.glDeleteBuffers(1, intArrayOf(bufferId), 0)
        resetAfterContextLoss()
    }
}

/** Maps the bound pixel pack buffer and returns the top-left-oriented preview image. */
internal fun mapPreviewPixelPackBitmap(width: Int, height: Int): Bitmap? {
    val mapped = GLES30.glMapBufferRange(
        GLES30.GL_PIXEL_PACK_BUFFER, 0, width * height * 4, GLES30.GL_MAP_READ_BIT,
    ) as? ByteBuffer ?: return null
    val bitmap = try {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            try {
                it.copyPixelsFromBuffer(mapped)
            } catch (failure: RuntimeException) {
                it.recycle()
                throw failure
            }
        }
    } finally {
        GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
    }
    val matrix = Matrix().apply { preScale(1f, -1f) }
    val flipped = try {
        Bitmap.createBitmap(bitmap, 0, 0, width, height, matrix, false)
    } catch (failure: RuntimeException) {
        bitmap.recycle()
        throw failure
    }
    if (flipped !== bitmap) bitmap.recycle()
    return flipped
}
