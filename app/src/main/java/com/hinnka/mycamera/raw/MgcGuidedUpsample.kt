package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog

/**
 * MGC V25 guided finish on the GPU ([GlesMgcGuidedUpsampleShaders]).
 *
 * [prepare] keeps the full-resolution guide and the box-downsampled guide, and renders the
 * low-resolution linear colour ([cameraTexture]) that the colour pipeline processes at
 * [lowWidth] x [lowHeight] into [profileTexture]. [render] then reconstructs and sharpens the
 * full-resolution result from that low-resolution output. Scratch textures and framebuffers are
 * pooled across frames of equal size until dimensions change or [releaseBuffers]/[release].
 */
internal class MgcGuidedUpsample {
    private var fullWidth = 0
    private var fullHeight = 0
    private var paddedWidth = 0
    private var paddedHeight = 0
    private var log2Scale = 0
    var lowWidth = 0; private set
    var lowHeight = 0; private set
    var cameraTexture = 0; private set
    var profileTexture = 0; private set
    var profileFramebuffer = 0; private set
    private var guideTexture = 0
    private var guideFramebuffer = 0
    private var lowGuideTexture = 0
    private var lowFramebuffer = 0

    // Pooled render-stage scratch surfaces for (fullWidth, fullHeight, log2Scale).
    private var renderSurfacesReady = false
    private var cell0Texture = 0
    private var cell1Texture = 0
    private var cellFramebuffer = 0
    private var row0Texture = 0
    private var row1Texture = 0
    private var rowFramebuffer = 0
    private var guidedTexture = 0
    private var guidedFramebuffer = 0

    private var prepared = false
    val isPrepared get() = prepared
    val globalWidth get() = lowWidth shl log2Scale
    val globalHeight get() = lowHeight shl log2Scale
    private val quad = RawFullscreenQuad()
    private val programs = HashMap<String, Int>()
    private var fusedOutputProgram = 0
    private val uniformCache = HashMap<Int, HashMap<String, Int>>()

    fun prepare(texture: Int, width: Int, height: Int, gains: FloatArray,
                resolution: MgcFinishResolution) {
        require(resolution.needsGuidedUpsample && width > 0 && height > 0 && texture != 0)
        val requestedLog2Scale = resolution.log2Downsample
        val samePool = guideTexture != 0 &&
            fullWidth == width &&
            fullHeight == height &&
            log2Scale == requestedLog2Scale
        if (!samePool) {
            releaseBuffers()
            log2Scale = requestedLog2Scale
            fullWidth = width; fullHeight = height
            paddedWidth = (width + 127) and -128
            paddedHeight = (height + 15) and -16
            lowWidth = paddedWidth shr log2Scale
            lowHeight = paddedHeight shr log2Scale
            try {
                guideTexture = MgcGlesSurfaces.texture(GLES30.GL_R16I, paddedWidth, paddedHeight, "MGC guide")
                guideFramebuffer = MgcGlesSurfaces.framebuffer("MGC guide", guideTexture)
                lowGuideTexture = MgcGlesSurfaces.texture(GLES30.GL_R16I, lowWidth, lowHeight, "MGC low guide")
                cameraTexture = MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, lowWidth, lowHeight,
                    "MGC low colour", GLES30.GL_LINEAR)
                lowFramebuffer = MgcGlesSurfaces.framebuffer("MGC low guide and colour", lowGuideTexture,
                    cameraTexture)
                profileTexture = MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, lowWidth, lowHeight,
                    "MGC low profile", GLES30.GL_LINEAR)
                profileFramebuffer = MgcGlesSurfaces.framebuffer("MGC low profile", profileTexture)
            } catch (error: Throwable) {
                releaseBuffers()
                throw error
            }
        }
        prepared = false
        val whiteBalance = normalizedRgbWhiteBalance(gains)
        try {
            val sourceSetup: (Int) -> Unit = { program ->
                bindTexture(program, "uSource", 0, texture)
                GLES30.glUniform2i(location(program, "uSourceMax"), width - 1, height - 1)
                GLES30.glUniform3fv(location(program, "uWhiteBalance"), 1, whiteBalance, 0)
                GLES30.glUniform1i(location(program, "uLog2Scale"), log2Scale)
            }
            draw("guide", guideFramebuffer, paddedWidth, paddedHeight, sourceSetup)
            draw("low", lowFramebuffer, lowWidth, lowHeight, sourceSetup)
            finishPasses("prepare")
            prepared = true
        } catch (error: Throwable) {
            prepared = false
            throw error
        }
    }

    /** Filmic reconstructs highlights in full-resolution engine RGB before tone mapping.
     * Preserve that color stage, while retaining the independent camera-domain guides. */
    fun downsampleReconstructedColor(texture: Int) {
        check(isPrepared)
        val program = programs.getOrPut("filmicColor") {
            quad.createProgram(BOX_COLOR, "GuidedFilmicColor").also { check(it != 0) }
        }
        GLES30.glUseProgram(program)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, profileFramebuffer)
        GLES30.glViewport(0, 0, lowWidth, lowHeight)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(location(program, "uInput"), 0)
        GLES30.glUniform1i(location(program, "uScale"), 1 shl log2Scale)
        quad.bindIdentityTextureMatrix(program)
        quad.draw(program)
        check(GLES30.glGetError() == GLES30.GL_NO_ERROR)
    }

    /** Reconstructs [width] x [height] into the RGBA16F [target] from the low-resolution [source]. */
    fun render(source: Int, target: Int, width: Int, height: Int, kernel: GlesMgcSharpen.KernelUniforms) {
        check(isPrepared && width == fullWidth && height == fullHeight)
        require(source != 0 && target != 0)
        val startNs = System.nanoTime()
        val padding = GlesMgcGuidedUpsampleShaders.GUIDED_PADDING
        val scale = 1 shl log2Scale
        val cellStep = 32768 / scale
        fun cellOf(x: Int) = ((2 * x + 1) * cellStep - 65536) shr 17
        val cellX0 = cellOf(-padding)
        val cellY0 = cellOf(-padding)
        val cellColumns = cellOf(width - 1 + padding) + 1 - cellX0 + 1
        val cellRows = cellOf(height - 1 + padding) + 1 - cellY0 + 1
        val guidedWidth = width + 2 * padding
        val guidedHeight = height + 2 * padding

        val poolReused = renderSurfacesReady
        if (!renderSurfacesReady) {
            try {
                cell0Texture = MgcGlesSurfaces.texture(GLES30.GL_RGBA32UI, cellColumns, cellRows, "MGC cells 0")
                cell1Texture = MgcGlesSurfaces.texture(GLES30.GL_RG32UI, cellColumns, cellRows, "MGC cells 1")
                cellFramebuffer = MgcGlesSurfaces.framebuffer("MGC cells", cell0Texture, cell1Texture)
                row0Texture = MgcGlesSurfaces.texture(GLES30.GL_RGBA32UI, guidedWidth, cellRows, "MGC rows 0")
                row1Texture = MgcGlesSurfaces.texture(GLES30.GL_RG32UI, guidedWidth, cellRows, "MGC rows 1")
                rowFramebuffer = MgcGlesSurfaces.framebuffer("MGC rows", row0Texture, row1Texture)
                guidedTexture = MgcGlesSurfaces.texture(GLES30.GL_R16F, guidedWidth, guidedHeight, "MGC guided luma")
                guidedFramebuffer = MgcGlesSurfaces.framebuffer("MGC guided luma", guidedTexture)
                renderSurfacesReady = true
            } catch (error: Throwable) {
                releaseRenderSurfaces()
                throw error
            }
        }

        try {
            draw("cellFit", cellFramebuffer, cellColumns, cellRows) { program ->
                bindTexture(program, "uLowGuide", 0, lowGuideTexture)
                bindTexture(program, "uLowSource", 1, source)
                GLES30.glUniform2i(location(program, "uLowMax"), lowWidth - 1, lowHeight - 1)
                GLES30.glUniform2i(location(program, "uCellOrigin"), cellX0, cellY0)
            }
            draw("horizontal", rowFramebuffer, guidedWidth, cellRows) { program ->
                bindTexture(program, "uCell0", 0, cell0Texture)
                bindTexture(program, "uCell1", 1, cell1Texture)
                GLES30.glUniform2i(location(program, "uCellOrigin"), cellX0, cellY0)
                GLES30.glUniform1i(location(program, "uCellStep"), cellStep)
            }
            draw("guidedY", guidedFramebuffer, guidedWidth, guidedHeight) { program ->
                bindTexture(program, "uRow0", 0, row0Texture)
                bindTexture(program, "uRow1", 1, row1Texture)
                bindTexture(program, "uGuide", 2, guideTexture)
                GLES30.glUniform2i(location(program, "uGuideMax"), paddedWidth - 1, paddedHeight - 1)
                GLES30.glUniform1i(location(program, "uCellOriginY"), cellY0)
                GLES30.glUniform1i(location(program, "uCellStep"), cellStep)
            }

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES31.glMemoryBarrier(
                GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_FRAMEBUFFER_BARRIER_BIT,
            )

            val computeProgram = ensureFusedOutputProgram()
            GLES31.glUseProgram(computeProgram)
            bindTexture(computeProgram, "uLuma", 0, guidedTexture)
            bindTexture(computeProgram, "uLowSource", 1, source)
            GLES31.glUniform2i(location(computeProgram, "uImageSize"), width, height)
            GLES31.glUniform2i(location(computeProgram, "uLumaMax"), guidedWidth - 1, guidedHeight - 1)
            GLES31.glUniform2i(location(computeProgram, "uLowMax"), lowWidth - 1, lowHeight - 1)
            GLES31.glUniform1i(location(computeProgram, "uCellStep"), cellStep)
            kernel.bind(computeProgram) { name -> location(computeProgram, name) }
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
            finishPasses("render")
            PLog.d(
                TAG,
                "MGC guided sharpen size=${width}x$height scale=$scale " +
                    "pool=${if (poolReused) "reused" else "allocated"} " +
                    "submitMs=${(System.nanoTime() - startNs) / 1_000_000}",
            )
        } finally {
            GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_RGBA16F)
            GLES30.glUseProgram(0)
            prepared = false
        }
    }

    private fun draw(pass: String, framebuffer: Int, width: Int, height: Int, setup: (Int) -> Unit) {
        val program = program(pass)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(program)
        quad.bindIdentityTextureMatrix(program)
        setup(program)
        quad.draw(program)
    }

    private fun finishPasses(stage: String) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        for (unit in 3 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "MGC guided $stage passes failed: 0x${Integer.toHexString(error)}" }
    }

    private fun program(pass: String): Int = programs.getOrPut(pass) {
        val source = with(GlesMgcGuidedUpsampleShaders) {
            when (pass) {
                "guide" -> guideShader
                "low" -> lowShader
                "cellFit" -> cellFitShader
                "horizontal" -> horizontalShader
                "guidedY" -> guidedYShader
                else -> error("Unknown MGC guided pass $pass")
            }
        }
        quad.createProgram(source, "MgcGuided_$pass").also { check(it != 0) { "Failed to link MGC guided $pass" } }
    }

    private fun ensureFusedOutputProgram(): Int {
        if (fusedOutputProgram == 0) {
            fusedOutputProgram = RawGlesProgram.compileCompute(
                GlesMgcGuidedUpsampleShaders.fusedOutputComputeShader,
                "MgcGuided_fusedOutput",
            ).also { check(it != 0) { "Failed to link MGC guided fusedOutput" } }
        }
        return fusedOutputProgram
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

    /** Marks the current prepared guides consumed while retaining pooled textures and FBOs. */
    fun resetPrepared() {
        prepared = false
    }

    private fun releaseRenderSurfaces() {
        MgcGlesSurfaces.deleteFramebuffers(cellFramebuffer, rowFramebuffer, guidedFramebuffer)
        MgcGlesSurfaces.deleteTextures(cell0Texture, cell1Texture, row0Texture, row1Texture, guidedTexture)
        cellFramebuffer = 0; rowFramebuffer = 0; guidedFramebuffer = 0
        cell0Texture = 0; cell1Texture = 0; row0Texture = 0; row1Texture = 0; guidedTexture = 0
        renderSurfacesReady = false
    }

    /** Drops all pooled guides, low-resolution and render-stage surfaces; programs are kept. */
    fun releaseBuffers() {
        prepared = false
        releaseRenderSurfaces()
        MgcGlesSurfaces.deleteFramebuffers(guideFramebuffer, lowFramebuffer, profileFramebuffer)
        MgcGlesSurfaces.deleteTextures(cameraTexture, profileTexture, guideTexture, lowGuideTexture)
        guideFramebuffer = 0; lowFramebuffer = 0; profileFramebuffer = 0
        cameraTexture = 0; profileTexture = 0
        guideTexture = 0; lowGuideTexture = 0
        fullWidth = 0; fullHeight = 0; paddedWidth = 0; paddedHeight = 0
        lowWidth = 0; lowHeight = 0; log2Scale = 0
    }

    fun release() {
        releaseBuffers()
        programs.values.forEach { GLES30.glDeleteProgram(it) }
        programs.clear()
        if (fusedOutputProgram != 0) {
            GLES31.glDeleteProgram(fusedOutputProgram)
            fusedOutputProgram = 0
        }
        uniformCache.clear()
    }

    private companion object {
        const val TAG = "MgcGuidedUpsample"

        val BOX_COLOR = """
            #version 300 es
            precision highp float;
            precision highp int;
            uniform highp sampler2D uInput;
            uniform int uScale;
            out vec4 fragColor;
            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy) * uScale;
                ivec2 hi = textureSize(uInput, 0) - 1;
                vec4 sum = vec4(0.0);
                for (int y = 0; y < uScale; ++y)
                    for (int x = 0; x < uScale; ++x)
                        sum += texelFetch(uInput, min(p + ivec2(x, y), hi), 0);
                fragColor = sum / float(uScale * uScale);
            }
        """.trimIndent()
    }
}

/**
 * The guide applies channel gains normalized to the green mean before clamping; the low colour
 * pass removes them again from the box means.
 */
private fun normalizedRgbWhiteBalance(gains: FloatArray): FloatArray {
    fun safeGain(index: Int, fallback: Float): Float {
        val value = gains.getOrElse(index) { fallback }
        return value.takeIf { it.isFinite() && it > 0f } ?: fallback
    }
    val greenEven = safeGain(1, 1f)
    val greenOdd = safeGain(2, greenEven)
    val green = (0.5f * (greenEven + greenOdd))
        .takeIf { it.isFinite() && it > 0f }
        ?: 1f
    return floatArrayOf(
        (safeGain(0, green) / green).coerceIn(1e-3f, 64f),
        1f,
        (safeGain(3, green) / green).coerceIn(1e-3f, 64f),
    )
}
