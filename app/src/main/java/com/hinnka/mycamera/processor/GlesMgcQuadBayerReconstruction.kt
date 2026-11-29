package com.hinnka.mycamera.processor

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.raw.RawCfaCorrection
import com.hinnka.mycamera.raw.RawGlesProgram
import com.hinnka.mycamera.raw.RawMetadata
import com.hinnka.mycamera.raw.RcdShaders
import java.nio.ByteBuffer

/** Native Quad Bayer reconstruction for both a captured mosaic and an aligned, merged mosaic. */
internal class GlesMgcQuadBayerReconstruction {
    private var greenProgram = 0
    private var chromaProgram = 0
    private var identityShadingTexture = 0
    private var maxTextureSize = 0

    fun initialize(): Boolean {
        if (greenProgram == 0) {
            greenProgram = RawGlesProgram.compileCompute(GlesMgcQuadBayerShaders.green, "SabreQuadGreen")
        }
        if (chromaProgram == 0) {
            chromaProgram = RawGlesProgram.compileCompute(GlesMgcQuadBayerShaders.chroma, "SabreQuadChroma")
        }
        return greenProgram != 0 && chromaProgram != 0
    }

    /**
     * Input is an integer texture with one RAW sample in `.r` per photosite. Output is
     * lens-shading-corrected camera RGB in a caller-owned immutable RGBA16F texture.
     */
    fun render(
        sourceTextureId: Int,
        outputTextureId: Int,
        width: Int,
        height: Int,
        cfaPattern: Int,
        blackLevels: FloatArray,
        whiteLevel: Float,
        calculationGains: FloatArray,
        globalOriginX: Int = 0,
        globalOriginY: Int = 0,
        highlightReconstructionEnabled: Boolean = true,
        bindLensShading: ((programId: Int, globalOriginX: Int, globalOriginY: Int) -> Unit)? = null,
    ) {
        require(sourceTextureId != 0 && outputTextureId != 0 && sourceTextureId != outputTextureId)
        require(RawMetadata.isQuadBayer(cfaPattern)) { "Sabre Quad reconstruction CFA $cfaPattern" }
        require(width > 0 && height > 0 && globalOriginX >= 0 && globalOriginY >= 0)
        require(whiteLevel.isFinite() && whiteLevel > 0f)
        require(blackLevels.size == 4 && blackLevels.all { it.isFinite() && it >= 0f && it < whiteLevel })
        require(calculationGains.size == 4 && calculationGains.all { it.isFinite() && it > 0f })
        check(initialize()) { "Unable to initialize Sabre Quad reconstruction" }
        val blockSize = RawCfaCorrection.expandedBayerBlockSize(cfaPattern)
        val phase = RawCfaCorrection.baseBayerPattern(cfaPattern)
        val scratchHeight = minOf(height, STRIP_ROWS + 2 * blockSize)
        if (maxTextureSize == 0) {
            val limit = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
            maxTextureSize = limit[0]
        }
        require(width <= maxTextureSize && height <= maxTextureSize) {
            "Sabre Quad input ${width}x$height exceeds GL_MAX_TEXTURE_SIZE=$maxTextureSize"
        }
        val scratch = IntArray(1)
        GLES30.glGenTextures(1, scratch, 0)
        check(scratch[0] != 0) { "Unable to allocate Sabre Quad strip texture" }
        try {
            bindTexture(0, scratch[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_R32UI, width, scratchHeight)
            setNearestSampling()
            checkGl("allocate strip")

            for (program in intArrayOf(greenProgram, chromaProgram)) {
                GLES31.glUseProgram(program)
                uniform2i(program, "uImageSize", width, height)
                uniform2i(program, "uGlobalOrigin", globalOriginX, globalOriginY)
                uniform1i(program, "uBlockSize", blockSize)
                uniform1i(program, "uBayerPhase", phase)
                uniform4f(program, "uCalculationGains", calculationGains)
                uniform1f(program, "uHighlightCeiling", RcdShaders.HIGHLIGHT_RECONSTRUCTION_CEILING)
            }
            GLES31.glUseProgram(greenProgram)
            uniform1i(greenProgram, "uRaw", 0)
            uniform1i(greenProgram, "uLensShadingMap", 1)
            uniform1i(greenProgram, "uLensShadingEnabled", 0)
            uniform1i(greenProgram, "uLensShadingUsesDngGrid", 0)
            uniform2i(greenProgram, "uFullImageSize", width, height)
            uniform4f(greenProgram, "uBlackLevels", blackLevels)
            uniform1f(greenProgram, "uWhiteLevel", whiteLevel)
            uniform1f(greenProgram, "uHighlightClipThreshold", RcdShaders.HIGHLIGHT_RECONSTRUCTION_THRESHOLD)
            uniform1i(greenProgram, "uHighlightReconstructionEnabled", if (highlightReconstructionEnabled) 1 else 0)
            bindShadingMap(bindLensShading, globalOriginX, globalOriginY)
            GLES31.glUseProgram(chromaProgram)
            uniform1i(chromaProgram, "uGreenTile", 0)
            val groupsX = GlesComputeWorkGroup.imageGroupCount(width)

            // A strip owns its destination rows. Its scratch overlap covers every native
            // chroma donor, and the green pass can still fetch support from the whole mosaic.
            var firstRow = 0
            while (firstRow < height) {
                val rows = minOf(STRIP_ROWS, height - firstRow)
                val firstGreenRow = maxOf(0, firstRow - blockSize)
                val greenRows = minOf(height, firstRow + rows + blockSize) - firstGreenRow

                GLES31.glUseProgram(greenProgram)
                bindTexture(0, sourceTextureId)
                uniform1i(greenProgram, "uFirstRow", firstGreenRow)
                uniform1i(greenProgram, "uRowCount", greenRows)
                GLES31.glBindImageTexture(0, scratch[0], 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32UI)
                GLES31.glDispatchCompute(groupsX, GlesComputeWorkGroup.imageGroupCount(greenRows), 1)
                GlesGpuScheduler.memoryBarrier()

                GLES31.glUseProgram(chromaProgram)
                bindTexture(0, scratch[0])
                uniform1i(chromaProgram, "uFirstRow", firstRow)
                uniform1i(chromaProgram, "uRowCount", rows)
                uniform1i(chromaProgram, "uFirstGreenRow", firstGreenRow)
                GLES31.glBindImageTexture(0, outputTextureId, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
                GLES31.glDispatchCompute(groupsX, GlesComputeWorkGroup.imageGroupCount(rows), 1)
                GlesGpuScheduler.memoryBarrier()
                firstRow += rows
            }
            checkGl("reconstruct ${width}x$height CFA=$cfaPattern")
        } finally {
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
            bindTexture(1, 0)
            bindTexture(0, 0)
            GLES30.glDeleteTextures(1, scratch, 0)
        }
    }

    fun release() {
        if (greenProgram != 0) GLES30.glDeleteProgram(greenProgram)
        if (chromaProgram != 0) GLES30.glDeleteProgram(chromaProgram)
        if (identityShadingTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(identityShadingTexture), 0)
        greenProgram = 0
        chromaProgram = 0
        identityShadingTexture = 0
        maxTextureSize = 0
    }

    private fun bindShadingMap(
        callback: ((programId: Int, globalOriginX: Int, globalOriginY: Int) -> Unit)?,
        originX: Int,
        originY: Int,
    ) {
        bindTexture(1, 0)
        callback?.invoke(greenProgram, originX, originY)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        val texture = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_TEXTURE_BINDING_2D, texture, 0)
        if (texture[0] != 0) return
        if (identityShadingTexture == 0) {
            GLES30.glGenTextures(1, texture, 0)
            check(texture[0] != 0) { "Unable to allocate Sabre Quad identity lens shading" }
            identityShadingTexture = texture[0]
            bindTexture(1, identityShadingTexture)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, 1, 1)
            setNearestSampling()
            val neutral = ByteBuffer.allocateDirect(4).putInt(-1).apply { rewind() }
            val unpackBuffer = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_PIXEL_UNPACK_BUFFER_BINDING, unpackBuffer, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            try {
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, neutral)
            } finally {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, unpackBuffer[0])
            }
            checkGl("allocate neutral shading")
        } else {
            bindTexture(1, identityShadingTexture)
        }
    }

    private fun uniform1i(program: Int, name: String, value: Int) =
        GLES31.glUniform1i(GLES31.glGetUniformLocation(program, name), value)

    private fun uniform2i(program: Int, name: String, x: Int, y: Int) =
        GLES31.glUniform2i(GLES31.glGetUniformLocation(program, name), x, y)

    private fun uniform1f(program: Int, name: String, value: Float) =
        GLES31.glUniform1f(GLES31.glGetUniformLocation(program, name), value)

    private fun uniform4f(program: Int, name: String, values: FloatArray) =
        GLES31.glUniform4fv(GLES31.glGetUniformLocation(program, name), 1, values, 0)

    private fun bindTexture(unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    }

    private fun setNearestSampling() {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun checkGl(label: String) {
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "Sabre Quad $label GL error 0x${error.toString(16)}" }
    }

    private companion object {
        const val STRIP_ROWS = 512
    }
}
