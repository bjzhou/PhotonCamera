package com.hinnka.mycamera.raw

import android.opengl.GLES30

/** Stores two downsampled linear HDR luminance values in each RGBA8 texel. */
internal class RawHdrSidecarPass(private val quad: RawFullscreenQuad) {
    private var program = 0

    /** Returns an owned texture. [hdrTexture] is the finalized, Bitmap-oriented RGBA16F output. */
    fun pack(hdrTexture: Int, width: Int, height: Int): Int {
        if (program == 0) {
            program = quad.createProgram(FRAGMENT_SHADER, "RawHdrSidecar")
            if (program == 0) return 0
        }

        val packedWidth = packedWidth(width)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val texture = MgcGlesSurfaces.texture(GLES30.GL_RGBA8, packedWidth, height, "RAW HDR luma sidecar")
        var framebuffer = 0
        var success = false
        try {
            framebuffer = MgcGlesSurfaces.framebuffer("RAW HDR luma sidecar", texture)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
            GLES30.glViewport(0, 0, packedWidth, height)
            GLES30.glUseProgram(program)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, hdrTexture)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHdrTexture"), 0)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(program, "uSize"), width, height)
            val ditherWasEnabled = GLES30.glIsEnabled(GLES30.GL_DITHER)
            GLES30.glDisable(GLES30.GL_DITHER)
            try {
                quad.draw(program)
            } finally {
                if (ditherWasEnabled) GLES30.glEnable(GLES30.GL_DITHER)
            }
            val error = GLES30.glGetError()
            check(error == GLES30.GL_NO_ERROR) { "RAW HDR luma sidecar draw failed: 0x${error.toString(16)}" }
            success = true
            return texture
        } finally {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            MgcGlesSurfaces.deleteFramebuffers(framebuffer)
            if (!success) MgcGlesSurfaces.deleteTextures(texture)
        }
    }

    fun release() {
        if (program == 0) return
        GLES30.glDeleteProgram(program)
        program = 0
    }

    companion object {
        fun packedWidth(width: Int): Int = width / 2 + width % 2

        private val FRAGMENT_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;

            uniform highp sampler2D uHdrTexture;
            uniform ivec2 uSize;
            out vec4 fragColor;

            float luminance(ivec2 p) {
                vec2 uv = (vec2(p) + 0.5) / vec2(uSize);
                vec3 linearRgb = max(texture(uHdrTexture, uv).rgb, vec3(0.0));
                return max(dot(linearRgb, vec3(0.2126, 0.7152, 0.0722)), 0.0);
            }

            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                p.x *= 2;
                float first = luminance(p);
                p.x += 1;
                float second = p.x < uSize.x ? luminance(p) : 0.0;
                uint bits = packHalf2x16(vec2(first, second));
                uvec4 bytes = (uvec4(bits) >> uvec4(0u, 8u, 16u, 24u)) & 255u;
                fragColor = vec4(bytes) / 255.0;
            }
        """.trimIndent()
    }
}
