package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.processor.photonSharpenContrastKnots

/**
 * Runs [GlesMgcSharpenShaders] (MGC V24 SharpenTo16Bit) from an encoded RGBA16F texture into an
 * RGBA16F target, entirely on the GPU. Scratch planes are kept across frames of equal size.
 */
internal class GlesMgcSharpen {
    private val quad = RawFullscreenQuad()
    private var lumaProgram = 0
    private var fusedOutputProgram = 0
    private val uniformCache = HashMap<Int, HashMap<String, Int>>()
    private var width = 0
    private var height = 0
    private var lumaTexture = 0
    private var lumaFramebuffer = 0

    fun render(source: Int, target: Int, width: Int, height: Int, uniforms: KernelUniforms) {
        require(width > 0 && height > 0 && source != 0 && target != 0)
        ensurePrograms()
        ensurePlanes(width, height)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, lumaFramebuffer)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(lumaProgram)
        quad.bindIdentityTextureMatrix(lumaProgram)
        bindTexture(lumaProgram, "uSource", 0, source)
        quad.draw(lumaProgram)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES31.glMemoryBarrier(
            GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_FRAMEBUFFER_BARRIER_BIT,
        )

        val program = fusedOutputProgram
        GLES31.glUseProgram(program)
        bindTexture(program, "uSource", 0, source)
        bindTexture(program, "uLuma", 1, lumaTexture)
        GLES31.glUniform2i(location(program, "uImageSize"), width, height)
        GLES31.glUniform2i(location(program, "uImageMax"), width - 1, height - 1)
        uniforms.bind(program) { name -> location(program, name) }
        GLES31.glBindImageTexture(0, target, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
        GLES31.glDispatchCompute(
            GlesComputeWorkGroup.groupCount(width, GlesMgcSharpenShaders.FUSED_WORKGROUP_X),
            GlesComputeWorkGroup.groupCount(height, GlesMgcSharpenShaders.FUSED_WORKGROUP_Y),
            1,
        )
        GLES31.glMemoryBarrier(
            GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                GLES31.GL_FRAMEBUFFER_BARRIER_BIT,
        )
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_RGBA16F)
        GLES30.glUseProgram(0)
        for (unit in 1 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "MGC sharpen GLES passes failed: 0x${Integer.toHexString(error)}" }
    }

    private fun location(program: Int, name: String): Int {
        val cache = uniformCache.getOrPut(program, ::HashMap)
        return cache.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }
    }

    private fun bindTexture(program: Int, name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(location(program, name), unit)
    }

    private fun ensurePrograms() {
        if (fusedOutputProgram != 0) return
        try {
            lumaProgram = quad.createProgram(GlesMgcSharpenShaders.lumaShader, "MgcSharpenLuma")
                .also { check(it != 0) { "Failed to link MgcSharpenLuma" } }
            fusedOutputProgram = RawGlesProgram.compileCompute(
                GlesMgcSharpenShaders.fusedOutputComputeShader,
                "MgcSharpenFusedOutput",
            ).also { check(it != 0) { "Failed to link MgcSharpenFusedOutput" } }
        } catch (error: Throwable) {
            releasePrograms()
            throw error
        }
    }

    private fun ensurePlanes(width: Int, height: Int) {
        if (width == this.width && height == this.height && lumaTexture != 0) return
        releaseBuffers()
        try {
            lumaTexture = MgcGlesSurfaces.texture(GLES30.GL_R16F, width, height, "MGC sharpen luma")
            lumaFramebuffer = MgcGlesSurfaces.framebuffer("MGC sharpen luma", lumaTexture)
            this.width = width
            this.height = height
        } catch (error: Throwable) {
            releaseBuffers()
            throw error
        }
    }

    fun releaseBuffers() {
        MgcGlesSurfaces.deleteFramebuffers(lumaFramebuffer)
        MgcGlesSurfaces.deleteTextures(lumaTexture)
        lumaFramebuffer = 0
        lumaTexture = 0
        width = 0; height = 0
    }

    private fun releasePrograms() {
        if (lumaProgram != 0) GLES30.glDeleteProgram(lumaProgram)
        if (fusedOutputProgram != 0) GLES31.glDeleteProgram(fusedOutputProgram)
        lumaProgram = 0; fusedOutputProgram = 0
        uniformCache.clear()
    }

    fun release() {
        releaseBuffers()
        releasePrograms()
    }

    /**
     * The input contrast knots, per-band corrections and overshoot scales of the kernel.
     */
    class KernelUniforms(curves: MgcSharpenCurveBuilder.Selection, attenuation: Float?) {
        private val inputs = FloatArray(3 * photonSharpenContrastKnots.size)
        private val deltas = FloatArray(inputs.size)
        private val slopes = FloatArray(3 * photonSharpenContrastKnots.lastIndex)
        private val limitsHalo = attenuation != null
        private val lowerScale = 1f - (attenuation ?: 0f)
        private val upperScale = 1f + (attenuation ?: 0f)

        init {
            require(attenuation == null || attenuation.isFinite() && attenuation >= 0f)
            val knotCount = photonSharpenContrastKnots.size
            require(curves.inputKnots.size == inputs.size && curves.contrastDeltas.size == deltas.size)
            for (point in 0 until knotCount) {
                for (band in 0..2) {
                    val index = band * knotCount + point
                    val packed = 3 * point + band
                    val input = curves.inputKnots[index]
                    val delta = curves.contrastDeltas[index]
                    inputs[packed] = input
                    deltas[packed] = delta
                    if (point + 1 < knotCount) {
                        val interval = curves.inputKnots[index + 1] - input
                        check(interval > 0f) { "Non-increasing sharpen curve at band=$band point=$point" }
                        slopes[packed] = (curves.contrastDeltas[index + 1] - delta) / interval
                    }
                }
            }
        }

        /** Sets the [GlesMgcSharpenShaders] kernel uniforms of the current [program]. */
        fun bind(
            program: Int,
            location: (String) -> Int = { name -> GLES30.glGetUniformLocation(program, name) },
        ) {
            GLES30.glUniform3fv(location("uSharpenInput[0]"), inputs.size / 3, inputs, 0)
            GLES30.glUniform3fv(location("uSharpenDelta[0]"), deltas.size / 3, deltas, 0)
            GLES30.glUniform3fv(location("uSharpenSlope[0]"), slopes.size / 3, slopes, 0)
            GLES30.glUniform1i(location("uLimitSharpenHalo"), if (limitsHalo) 1 else 0)
            GLES30.glUniform1f(location("uLowerScale"), lowerScale)
            GLES30.glUniform1f(location("uUpperScale"), upperScale)
        }
    }
}
