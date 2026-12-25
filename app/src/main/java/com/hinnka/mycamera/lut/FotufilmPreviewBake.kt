package com.hinnka.mycamera.lut

import android.opengl.GLES30
import com.hinnka.mycamera.raw.ColorSpace
import com.hinnka.mycamera.raw.FotufilmRenderRequest
import com.hinnka.mycamera.raw.RawEngineTonePass
import com.hinnka.mycamera.raw.RawFullscreenQuad
import com.hinnka.mycamera.raw.RawToneMappingGl
import com.hinnka.mycamera.raw.fotufilm.FotufilmDocument
import com.hinnka.mycamera.raw.fotufilm.FotufilmFrame
import com.hinnka.mycamera.raw.fotufilm.FotufilmRenderer
import com.hinnka.mycamera.raw.fotufilm.FotufilmRuntime
import com.hinnka.mycamera.utils.PLog

/**
 * Fotufilm's part of the viewfinder's engine atlas.
 *
 * The atlas holds a pointwise colour mapping, as it does for every engine. Fotufilm's pointwise
 * response is its flat-field response: on a uniform field the light stages (MTF, halation, veiling
 * glare, lens diffusion) return the direct light, the chemical fields (coupler diffusion,
 * adjacency) equal the pixel's own release, and only grain is texture. Developing the atlas with
 * those stages switched off and grain absent is therefore exactly the response a photograph's
 * smooth regions receive; captures and edits render the full graph.
 */
internal class FotufilmPreviewBake(private val quad: RawFullscreenQuad) {
    private val renderer = FotufilmRenderer(quad)
    private var program = 0
    private var sceneTexture = 0
    var sceneFramebuffer = 0
        private set
    private var printTexture = 0
    private var printFramebuffer = 0
    private var width = 0
    private var height = 0

    fun ensureTargets(width: Int, height: Int): Boolean {
        if (sceneTexture != 0 && this.width == width && this.height == height) return true
        releaseTargets()
        val scene = allocate(width, height) ?: return false
        sceneTexture = scene.first
        sceneFramebuffer = scene.second
        val print = allocate(width, height) ?: run { releaseTargets(); return false }
        printTexture = print.first
        printFramebuffer = print.second
        this.width = width
        this.height = height
        return true
    }

    /** Develops the scene atlas and writes the print, as linear sRGB, into [targetFramebuffer]. */
    fun bake(request: FotufilmRenderRequest, targetFramebuffer: Int, width: Int, height: Int): Boolean {
        val frame = request.flatPreviewFrame?.takeIf { it.frameWidth == width && it.frameHeight == height }
            ?: FotufilmRuntime.buildFlatPreviewFrame(request.context, request.document, width, height)
        val rendered = try {
            renderer.render(frame, sceneTexture, width, height, 0, 0, null, printFramebuffer, printTexture)
        } finally {
            renderer.trimScratch()
        }
        if (!rendered) return false
        if (program == 0) program = quad.createProgram(FINISH_SHADER, "fotufilmPreviewFinish")
        if (program == 0) return false
        GLES30.glUseProgram(program)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFramebuffer)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, printTexture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uPrint"), 0)
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(program, "uOutputTransform"), 1, false,
            RawToneMappingGl.transposeMatrix3x3(
                RawToneMappingGl.computeWorkingToOutputTransform(ColorSpace.DisplayP3, ColorSpace.SRGB),
            ),
            0,
        )
        quad.bindIdentityTextureMatrix(program)
        quad.draw(program)
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "Fotufilm preview finish failed: error=0x${error.toString(16)}")
            return false
        }
        return true
    }

    fun release() {
        renderer.release()
        if (program != 0) GLES30.glDeleteProgram(program)
        program = 0
        releaseTargets()
    }

    fun reset() {
        renderer.reset()
        program = 0
        sceneTexture = 0
        sceneFramebuffer = 0
        printTexture = 0
        printFramebuffer = 0
        width = 0
        height = 0
    }

    private fun releaseTargets() {
        if (sceneTexture != 0) GLES30.glDeleteTextures(2, intArrayOf(sceneTexture, printTexture), 0)
        if (sceneFramebuffer != 0) GLES30.glDeleteFramebuffers(2, intArrayOf(sceneFramebuffer, printFramebuffer), 0)
        sceneTexture = 0
        sceneFramebuffer = 0
        printTexture = 0
        printFramebuffer = 0
        width = 0
        height = 0
    }

    private fun allocate(width: Int, height: Int): Pair<Int, Int>? {
        val texture = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        val framebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE || GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "Fotufilm preview target ${width}x$height incomplete: status=$status")
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
            return null
        }
        return texture to framebuffer
    }

    private companion object {
        const val TAG = "FotufilmPreviewBake"

        val FINISH_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            precision highp sampler2D;
            out vec4 fragColor;
            uniform sampler2D uPrint;
            uniform mat3 uOutputTransform;
            void main() {
                vec4 print = texelFetch(uPrint, ivec2(gl_FragCoord.xy), 0);
                fragColor = vec4(uOutputTransform * print.rgb, print.a);
            }
        """.trimIndent()
    }
}

/**
 * Live RAW viewfinder Fotufilm pass.
 *
 * Bakes Fotufilm's flat-field pointwise response once per document into a scene-linear Rec.2020
 * 65³ RGBA16F atlas (0..1 in sRGB spacing plus 6 stops of logarithmic highlight headroom), then
 * evaluates each live RAW frame in one fragment pass outputting linear sRGB. Exposure, white
 * balance and adaptive tone mapping vary per frame without rebaking the atlas.
 */
internal class FotufilmForwardPreviewGl(private val quad: RawFullscreenQuad) {
    private val bake = FotufilmPreviewBake(quad)
    private var seedProgram = 0
    private var sampleProgram = 0
    private var atlasTexture = 0
    private var atlasFramebuffer = 0
    private var bakedDocument: FotufilmDocument? = null
    private var bakedFrame: FotufilmFrame? = null

    fun render(input: RawEngineTonePass.Input): RawEngineTonePass.Output? {
        val request = requireNotNull(input.fotufilm) { "Fotufilm preview request missing" }
        if (!ensureAtlas(request)) return null
        if (sampleProgram == 0) {
            sampleProgram = quad.createProgram(SAMPLE_SHADER, "fotufilmForwardPreviewSample")
        }
        if (sampleProgram == 0) return null

        GLES30.glUseProgram(sampleProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, input.targetFramebufferId)
        GLES30.glViewport(0, 0, input.width, input.height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(sampleProgram, "uInputTexture"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(sampleProgram, "uFotufilmAtlas"), 1)

        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(sampleProgram, "uProfileExposureLinearGain"),
            input.profileExposure.linearGain,
        )
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(sampleProgram, "uProfileToEngineTransform"),
            1, false, RawToneMappingGl.transposeMatrix3x3(input.profileToEngineTransform), 0,
        )
        quad.bindIdentityTextureMatrix(sampleProgram)
        quad.draw(sampleProgram)
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "Fotufilm forward preview draw failed: error=0x${error.toString(16)}")
            return null
        }
        return RawEngineTonePass.Output(input.targetTextureId, input.width, input.height)
    }

    private fun ensureAtlas(request: FotufilmRenderRequest): Boolean {
        val prebuilt = request.flatPreviewFrame
        if (atlasTexture != 0 && bakedDocument == request.document &&
            (prebuilt == null || bakedFrame === prebuilt)
        ) {
            return true
        }
        if (!ensureAtlasTarget()) return false
        if (!bake.ensureTargets(ATLAS_WIDTH, ATLAS_HEIGHT)) return false
        if (seedProgram == 0) {
            seedProgram = quad.createProgram(SEED_SHADER, "fotufilmForwardPreviewSeed")
        }
        if (seedProgram == 0) return false

        GLES30.glUseProgram(seedProgram)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bake.sceneFramebuffer)
        GLES30.glViewport(0, 0, ATLAS_WIDTH, ATLAS_HEIGHT)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        quad.bindIdentityTextureMatrix(seedProgram)
        quad.draw(seedProgram)
        val seedError = GLES30.glGetError()
        if (seedError != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "Fotufilm forward preview seed failed: error=0x${seedError.toString(16)}")
            bakedDocument = null
            bakedFrame = null
            return false
        }
        if (!bake.bake(request, atlasFramebuffer, ATLAS_WIDTH, ATLAS_HEIGHT)) {
            bakedDocument = null
            bakedFrame = null
            return false
        }
        bakedDocument = request.document
        bakedFrame = prebuilt
        return true
    }

    private fun ensureAtlasTarget(): Boolean {
        if (atlasTexture != 0 && atlasFramebuffer != 0) return true
        releaseAtlasTarget()
        val limit = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
        if (ATLAS_WIDTH !in 1..limit[0] || ATLAS_HEIGHT !in 1..limit[0]) {
            PLog.e(TAG, "Invalid Fotufilm forward atlas ${ATLAS_WIDTH}x$ATLAS_HEIGHT, limit=${limit[0]}")
            return false
        }
        atlasTexture = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        atlasFramebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, ATLAS_WIDTH, ATLAS_HEIGHT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, atlasFramebuffer)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, atlasTexture, 0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        val error = GLES30.glGetError()
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE || error != GLES30.GL_NO_ERROR) {
            PLog.e(TAG, "Fotufilm forward atlas incomplete: status=$status error=0x${error.toString(16)}")
            releaseAtlasTarget()
            return false
        }
        return true
    }

    private fun releaseAtlasTarget() {
        if (atlasTexture != 0) GLES30.glDeleteTextures(1, intArrayOf(atlasTexture), 0)
        if (atlasFramebuffer != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(atlasFramebuffer), 0)
        atlasTexture = 0
        atlasFramebuffer = 0
        bakedDocument = null
        bakedFrame = null
    }

    fun release() {
        bake.release()
        if (seedProgram != 0) GLES30.glDeleteProgram(seedProgram)
        if (sampleProgram != 0) GLES30.glDeleteProgram(sampleProgram)
        seedProgram = 0
        sampleProgram = 0
        releaseAtlasTarget()
    }

    private companion object {
        const val TAG = "FotufilmForwardPreview"
        const val GRID_SIZE = RawEnginePreviewGl.GRID_SIZE
        const val TILES_PER_ROW = RawEnginePreviewGl.TILES_PER_ROW
        const val ATLAS_WIDTH = RawEnginePreviewGl.ATLAS_WIDTH
        const val ATLAS_HEIGHT = RawEnginePreviewGl.ATLAS_HEIGHT
        // Pin nominal white at node 48; the remaining 16 intervals cover 6 EV of film highlight latitude.
        const val SCENE_WHITE_COORDINATE = 0.75
        const val SCENE_HIGHLIGHT_SCALE = (1.0 - SCENE_WHITE_COORDINATE) / 6.0

        val SEED_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            out vec4 fragColor;
            ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
            void main() {
                ivec2 pixel = ivec2(gl_FragCoord.xy);
                ivec2 tile = pixel / $GRID_SIZE;
                int blue = min(tile.y * $TILES_PER_ROW + tile.x, ${GRID_SIZE - 1});
                vec3 coord = vec3(pixel % $GRID_SIZE, blue) / ${GRID_SIZE - 1}.0;
                vec3 sdr = srgbToLinear(min(coord / $SCENE_WHITE_COORDINATE, 1.0));
                vec3 stops = max(coord - $SCENE_WHITE_COORDINATE, 0.0) / $SCENE_HIGHLIGHT_SCALE;
                vec3 scene = sdr + (exp2(stops) - 1.0);
                fragColor = vec4(scene, 1.0);
            }
        """.trimIndent()

        val SAMPLE_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            precision highp sampler2D;
            in vec2 vTexCoord;
            out vec4 fragColor;
            uniform sampler2D uInputTexture;
            uniform sampler2D uFotufilmAtlas;
            uniform float uProfileExposureLinearGain;
            uniform mat3 uProfileToEngineTransform;
            ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
            vec2 fotufilmAtlasCoordinate(vec2 rg, float blue) {
                vec2 tile = vec2(mod(blue, $TILES_PER_ROW.0), floor(blue / $TILES_PER_ROW.0));
                return (tile * $GRID_SIZE.0 + rg + 0.5) / vec2($ATLAS_WIDTH.0, $ATLAS_HEIGHT.0);
            }
            void main() {
                vec3 profileColor = texture(uInputTexture, vTexCoord).rgb;
                vec3 scene = max(uProfileToEngineTransform * (profileColor * uProfileExposureLinearGain), vec3(0.0));
                vec3 sdr = linearToSrgb(clamp(scene, 0.0, 1.0)) * $SCENE_WHITE_COORDINATE;
                vec3 highlights = log2(max(scene, vec3(1.0))) * $SCENE_HIGHLIGHT_SCALE;
                vec3 position = clamp(sdr + highlights, 0.0, 1.0) * ${GRID_SIZE - 1}.0;
                float lower = floor(position.b);
                float upper = min(lower + 1.0, ${GRID_SIZE - 1}.0);
                vec3 lo = texture(uFotufilmAtlas, fotufilmAtlasCoordinate(position.rg, lower)).rgb;
                vec3 hi = texture(uFotufilmAtlas, fotufilmAtlasCoordinate(position.rg, upper)).rgb;
                fragColor = vec4(mix(lo, hi, position.b - lower), 1.0);
            }
        """.trimIndent()
    }
}

