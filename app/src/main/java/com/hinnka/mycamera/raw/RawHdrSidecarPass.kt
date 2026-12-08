package com.hinnka.mycamera.raw

import android.opengl.GLES30
import com.hinnka.mycamera.hdr.RawHdrSidecarEncoding

/** Transfers a 2x2 box average of finalized linear HDR RGB as byte-exact RGBA_F16. */
internal class RawHdrSidecarPass(private val quad: RawFullscreenQuad) {
    private var program = 0

    /** Returns an owned texture. [hdrTexture] is the finalized, Bitmap-oriented RGBA16F output. */
    fun pack(hdrTexture: Int, width: Int, height: Int): Int {
        if (program == 0) {
            program = quad.createProgram(FRAGMENT_SHADER, "RawHdrSidecar")
            if (program == 0) return 0
        }

        val packedWidth = RawHdrSidecarEncoding.RGB_F16.packedWidth(width)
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
        private val FRAGMENT_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;

            uniform highp sampler2D uHdrTexture;
            out vec4 fragColor;

            void main() {
                ivec2 packedPoint = ivec2(gl_FragCoord.xy);
                ivec2 start = ivec2(packedPoint.x / 2, packedPoint.y) * 2;
                ivec2 end = min(start + 2, textureSize(uHdrTexture, 0));
                vec3 sum = vec3(0.0);
                for (int y = start.y; y < end.y; ++y) {
                    for (int x = start.x; x < end.x; ++x) {
                        sum += texelFetch(uHdrTexture, ivec2(x, y), 0).rgb;
                    }
                }
                ivec2 extent = end - start;
                vec3 rgb = sum / float(extent.x * extent.y);
                uint bits = packHalf2x16((packedPoint.x & 1) == 0 ? rgb.rg : vec2(rgb.b, 1.0));
                uvec4 bytes = (uvec4(bits) >> uvec4(0u, 8u, 16u, 24u)) & 255u;
                fragColor = vec4(bytes) / 255.0;
            }
        """.trimIndent()
    }
}
