package com.hinnka.mycamera.raw

import android.opengl.GLES30
import com.hinnka.mycamera.utils.PLog

internal class RawGlesTexture {
    var id = 0
        private set
    private var width = 0
    private var height = 0
    private var format = 0

    fun ensure(width: Int, height: Int, format: Int): Boolean {
        if (id != 0 && this.width == width && this.height == height && this.format == format) return true
        release()
        val name = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, name, 0)
        if (width > name[0] || height > name[0]) return false
        GLES30.glGenTextures(1, name, 0)
        id = name[0]
        if (id == 0) return false
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e("RawGlesTexture", "Texture allocation failed, GL error 0x${error.toString(16)}")
            release()
            return false
        }
        this.width = width
        this.height = height
        this.format = format
        return true
    }

    fun detach(): Int = id.also { id = 0 }

    fun release() {
        if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(detach()), 0)
    }
}
