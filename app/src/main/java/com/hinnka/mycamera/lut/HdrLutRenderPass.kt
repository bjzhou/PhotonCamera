package com.hinnka.mycamera.lut

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.opengl.GLES30
import android.util.Half
import com.hinnka.mycamera.color.TransferCurve
import com.hinnka.mycamera.hdr.isEncodedSrgbFamily
import com.hinnka.mycamera.model.ColorRecipeParams
import com.hinnka.mycamera.raw.MgcGlesSurfaces
import com.hinnka.mycamera.raw.RawFullscreenQuad
import com.hinnka.mycamera.utils.LargeDirectBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp

/** All textures and programs are used on LutImageProcessor's EGL thread. */
internal class HdrLutRenderPass {
    private class Target(val texture: Int, val framebuffer: Int) {
        fun close() {
            MgcGlesSurfaces.deleteFramebuffers(framebuffer)
            MgcGlesSurfaces.deleteTextures(texture)
        }
    }

    private data class Cube(val config: LutConfig, val texture: Int)

    private val quad = RawFullscreenQuad()
    private val cubes = mutableListOf<Cube>()
    private var bakeProgram = 0
    private var anchorProgram = 0
    private var applyProgram = 0
    private var reduceProgram = 0
    private var compressProgram = 0

    fun upload(bitmap: Bitmap): Int {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val texture = MgcGlesSurfaces.texture(
            GLES30.GL_RGBA16F, bitmap.width, bitmap.height, "HDR LUT input", GLES30.GL_LINEAR,
        )
        var success = false
        try {
            val pixels = checkNotNull(LargeDirectBuffer.allocate(bitmap.byteCount.toLong(), "HDR LUT upload"))
            try {
                bitmap.copyPixelsToBuffer(pixels)
                pixels.position(0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, bitmap.rowBytes / BYTES_PER_PIXEL)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
                GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, 0)
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0, bitmap.width, bitmap.height,
                    GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, pixels,
                )
                checkError("upload HDR LUT input")
                success = true
                return texture
            } finally {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
                LargeDirectBuffer.free(pixels)
            }
        } finally {
            if (!success) MgcGlesSurfaces.deleteTextures(texture)
        }
    }

    fun read(texture: Int, width: Int, height: Int, colorSpace: ColorSpace): Bitmap {
        val framebuffer = MgcGlesSurfaces.framebuffer("HDR LUT readback", texture)
        try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGBA_F16, true, colorSpace)
            var success = false
            try {
                val pixels = checkNotNull(LargeDirectBuffer.allocate(bitmap.byteCount.toLong(), "HDR LUT readback"))
                try {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
                    GLES30.glReadBuffer(GLES30.GL_COLOR_ATTACHMENT0)
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
                    GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, bitmap.rowBytes / BYTES_PER_PIXEL)
                    GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_ROWS, 0)
                    GLES30.glPixelStorei(GLES30.GL_PACK_SKIP_PIXELS, 0)
                    GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, pixels)
                    checkError("read HDR LUT output")
                    pixels.position(0)
                    bitmap.copyPixelsFromBuffer(pixels)
                    success = true
                    return bitmap
                } finally {
                    GLES30.glPixelStorei(GLES30.GL_PACK_ROW_LENGTH, 0)
                    LargeDirectBuffer.free(pixels)
                }
            } finally {
                if (!success) bitmap.recycle()
            }
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            MgcGlesSurfaces.deleteFramebuffers(framebuffer)
        }
    }

    /** A one-texel reduction, with RGB-channel and linear-luminance peaks in R and G. */
    fun reducePeak(texture: Int, width: Int, height: Int): Int {
        if (reduceProgram == 0) reduceProgram = program(REDUCE_SHADER, "HDR LUT peak reduction")
        var input = texture
        var inputWidth = width
        var inputHeight = height
        try {
            do {
                val outputWidth = (inputWidth + 3) / 4
                val outputHeight = (inputHeight + 3) / 4
                val target = target(outputWidth, outputHeight, "HDR LUT peak")
                var success = false
                try {
                    begin(reduceProgram, target.framebuffer, outputWidth, outputHeight)
                    bindTexture(reduceProgram, "uImage", input, 0)
                    GLES30.glUniform1i(uniform(reduceProgram, "uStart"), if (input == texture) 1 else 0)
                    draw(reduceProgram, "reduce HDR LUT peak")
                    success = true
                } finally {
                    if (success) MgcGlesSurfaces.deleteFramebuffers(target.framebuffer) else target.close()
                }
                if (input != texture) MgcGlesSurfaces.deleteTextures(input)
                input = target.texture
                inputWidth = outputWidth
                inputHeight = outputHeight
            } while (inputWidth > 1 || inputHeight > 1)
            return input.also { input = texture }
        } finally {
            if (input != texture) MgcGlesSurfaces.deleteTextures(input)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** Compresses chroma against the per-photo extended sRGB volume, leaving linear Y fixed. */
    fun compressChroma(texture: Int, sourcePeak: Int, width: Int, height: Int): Int {
        if (compressProgram == 0) compressProgram = program(COMPRESS_SHADER, "HDR LUT output gamut")
        val resultPeak = reducePeak(texture, width, height)
        try {
            val target = target(width, height, "HDR LUT output gamut")
            var success = false
            try {
                begin(compressProgram, target.framebuffer, width, height)
                bindTexture(compressProgram, "uImage", texture, 0)
                bindTexture(compressProgram, "uSourcePeak", sourcePeak, 1)
                bindTexture(compressProgram, "uResultPeak", resultPeak, 2)
                draw(compressProgram, "compress HDR LUT chroma")
                success = true
                return target.texture
            } finally {
                if (success) MgcGlesSurfaces.deleteFramebuffers(target.framebuffer) else target.close()
            }
        } finally {
            MgcGlesSurfaces.deleteTextures(resultPeak)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /** Returns a new owned linear texture. [renderRecipe] returns its own borrowed display texture. */
    fun render(
        source: Int,
        width: Int,
        height: Int,
        layer: LutRenderLayer,
        bindLut: (LutConfig) -> Int,
        renderRecipe: (Int, ColorRecipeParams) -> Int,
    ): Int {
        val recipe = layer.colorRecipeParams ?: ColorRecipeParams.DEFAULT
        // Exposure acts on the HDR signal before the recipe's display-referred anchor.
        val anchorRecipe = recipe.copy(exposure = 0f, lutIntensity = 1f)
        val useRecipe = !anchorRecipe.isDefault()
        val intensity = recipe.lutIntensity.coerceIn(0f, 2f)
        val lut = layer.lutConfig?.takeIf { intensity > 0f }
        val cube = lut?.let { bake(it, bindLut) }
        val anchor = if (useRecipe) target(width, height, "HDR look anchor") else null
        try {
            val renderedAnchor = if (anchor != null) {
                if (anchorProgram == 0) anchorProgram = program(ANCHOR_SHADER, "HDR look anchor")
                begin(anchorProgram, anchor.framebuffer, width, height)
                bindTexture(anchorProgram, "uImage", source, 0)
                GLES30.glUniform1f(uniform(anchorProgram, "uExposure"), recipe.exposure)
                draw(anchorProgram, "draw HDR look anchor")
                renderRecipe(anchor.texture, anchorRecipe)
            } else source

            if (applyProgram == 0) applyProgram = program(APPLY_SHADER, "HDR HLG LUT")
            val output = target(width, height, "HDR LUT output")
            var success = false
            try {
                begin(applyProgram, output.framebuffer, width, height)
                bindTexture(applyProgram, "uImage", source, 0)
                bindTexture(applyProgram, "uAnchor", renderedAnchor, 1)
                bindTexture(applyProgram, "uAtlas", cube ?: source, 2)
                GLES30.glUniform1i(uniform(applyProgram, "uUseRecipe"), if (useRecipe) 1 else 0)
                GLES30.glUniform1i(uniform(applyProgram, "uUseLut"), if (cube != null) 1 else 0)
                GLES30.glUniform1f(uniform(applyProgram, "uIntensity"), intensity)
                GLES30.glUniform1f(uniform(applyProgram, "uExposure"), recipe.exposure)
                GLES30.glUniform1f(uniform(applyProgram, "uLowRes"), recipe.lowRes)
                GLES30.glUniform1f(uniform(applyProgram, "uChromaticAberration"), recipe.chromaticAberration)
                GLES30.glUniform1f(uniform(applyProgram, "uAspectRatio"), width.toFloat() / height)
                draw(applyProgram, "apply HDR HLG LUT")
                success = true
                return output.texture
            } finally {
                if (success) MgcGlesSurfaces.deleteFramebuffers(output.framebuffer) else output.close()
            }
        } finally {
            anchor?.close()
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    private fun bake(lut: LutConfig, bindLut: (LutConfig) -> Int): Int {
        val cached = cubes.indexOfFirst { it.config === lut }
        if (cached >= 0) {
            val cube = cubes.removeAt(cached)
            cubes.add(cube)
            return cube.texture
        }
        require(lut.isValid()) { "Invalid HDR source LUT" }
        if (bakeProgram == 0) bakeProgram = program(BAKE_SHADER, "Bake HDR HLG LUT")
        val size = HDR_CUBE_SIZE
        val atlas = target(size * size, size, "HDR HLG LUT atlas")
        var originalTexture = 0
        var success = false
        try {
            begin(bakeProgram, atlas.framebuffer, size * size, size)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            val authored = lut.authoredCube
            val lutTexture = if (authored == null) bindLut(lut) else uploadAuthoredCube(authored).also {
                originalTexture = it
            }
            val minimum = authored?.minimum ?: floatArrayOf(0f, 0f, 0f)
            val maximum = authored?.maximum ?: floatArrayOf(1f, 1f, 1f)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTexture)
            GLES30.glUniform1i(uniform(bakeProgram, "uSourceLut"), 0)
            GLES30.glUniform1f(uniform(bakeProgram, "uLutSize"), (authored?.size ?: lut.size).toFloat())
            GLES30.glUniform1i(uniform(bakeProgram, "uInputCurve"), LutShaderMappings.transferCurveId(lut.curve))
            GLES30.glUniform1i(uniform(bakeProgram, "uInputGamut"), LutShaderMappings.colorSpaceId(lut.colorSpace))
            GLES30.glUniform3fv(uniform(bakeProgram, "uDomainMin"), 1, minimum, 0)
            GLES30.glUniform3fv(uniform(bakeProgram, "uDomainMax"), 1, maximum, 0)
            val limit = FloatArray(3) { inputLimit(lut.curve, maximum[it]) }
            GLES30.glUniform3fv(uniform(bakeProgram, "uInputLimit"), 1, limit, 0)
            val transferTexture = bindOutputProfile(bakeProgram, lut.outputColorSpace)
            try {
                draw(bakeProgram, "bake HDR HLG LUT")
            } finally {
                MgcGlesSurfaces.deleteTextures(transferTexture)
            }
            if (cubes.size == 2) MgcGlesSurfaces.deleteTextures(cubes.removeAt(0).texture)
            cubes.add(Cube(lut, atlas.texture))
            success = true
            return atlas.texture
        } finally {
            MgcGlesSurfaces.deleteTextures(originalTexture)
            if (success) MgcGlesSurfaces.deleteFramebuffers(atlas.framebuffer) else atlas.close()
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    private fun inputLimit(curve: TransferCurve, code: Float): Float {
        if (curve != TransferCurve.HLG) return curve.logToLinear(code).coerceAtLeast(1e-6f)
        val v = abs(code)
        val linear = if (v <= 0.5f) v * v / 3f else (exp((v - 0.55991073f) / 0.17883277f) + 0.28466892f) / 12f
        return (linear * HLG_PEAK_AT_ONE).coerceAtLeast(1e-6f)
    }

    private fun uploadAuthoredCube(cube: LutAuthoredCube): Int {
        val bytes = checkNotNull(LargeDirectBuffer.allocate(cube.samples.size * 2L, "Authored HDR cube"))
        val names = IntArray(1)
        try {
            val halves = bytes.order(ByteOrder.nativeOrder()).asShortBuffer()
            cube.samples.forEach { halves.put(Half.toHalf(it)) }
            halves.flip()
            GLES30.glGenTextures(1, names, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, names[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_IMAGE_HEIGHT, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_IMAGES, 0)
            GLES30.glTexStorage3D(GLES30.GL_TEXTURE_3D, 1, GLES30.GL_RGB16F, cube.size, cube.size, cube.size)
            GLES30.glTexSubImage3D(
                GLES30.GL_TEXTURE_3D, 0, 0, 0, 0, cube.size, cube.size, cube.size,
                GLES30.GL_RGB, GLES30.GL_HALF_FLOAT, halves,
            )
            checkError("upload original HDR cube")
            return names[0]
        } catch (failure: Throwable) {
            MgcGlesSurfaces.deleteTextures(names[0])
            throw failure
        } finally {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            LargeDirectBuffer.free(bytes)
        }
    }

    private fun bindOutputProfile(program: Int, output: ColorSpace): Int {
        val profile = requireNotNull(output as? ColorSpace.Rgb) { "HDR LUT output profile must be RGB" }
        val linearSrgb = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        val connector = ColorSpace.connect(profile, linearSrgb)
        val black = profile.oetf.applyAsDouble(0.0).toFloat()
        val white = profile.oetf.applyAsDouble(1.0).toFloat()
        val origin = connector.transform(black, black, black)
        val matrix = FloatArray(9)
        for (column in 0..2) {
            val rgb = FloatArray(3) { if (it == column) white else black }
            connector.transform(rgb)
            for (row in 0..2) matrix[column * 3 + row] = rgb[row] - origin[row]
        }
        GLES30.glUniformMatrix3fv(uniform(program, "uOutputToSrgb"), 1, false, matrix, 0)
        val srgbTransfer = output.isEncodedSrgbFamily() || output.id == ColorSpace.get(ColorSpace.Named.DISPLAY_P3).id
        GLES30.glUniform1i(uniform(program, "uOutputSrgbTransfer"), if (srgbTransfer) 1 else 0)
        val samples = ByteBuffer.allocateDirect(2 * TRANSFER_SAMPLES).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (index in 0 until TRANSFER_SAMPLES) {
            val code = index.toDouble() / (TRANSFER_SAMPLES - 1)
            samples.put(Half.toHalf(profile.eotf.applyAsDouble(code).toFloat()))
        }
        samples.flip()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        val texture = MgcGlesSurfaces.texture(GLES30.GL_R16F, TRANSFER_SAMPLES, 1, "HDR source LUT transfer")
        try {
            bindTexture(program, "uOutputTransfer", texture, 1)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, 0)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0, TRANSFER_SAMPLES, 1,
                GLES30.GL_RED, GLES30.GL_HALF_FLOAT, samples,
            )
            checkError("upload HDR source LUT transfer")
            return texture
        } catch (failure: Throwable) {
            MgcGlesSurfaces.deleteTextures(texture)
            throw failure
        }
    }

    fun release() {
        cubes.forEach { MgcGlesSurfaces.deleteTextures(it.texture) }
        cubes.clear()
        for (program in intArrayOf(bakeProgram, anchorProgram, applyProgram, reduceProgram, compressProgram)) {
            if (program != 0) GLES30.glDeleteProgram(program)
        }
        bakeProgram = 0
        anchorProgram = 0
        applyProgram = 0
        reduceProgram = 0
        compressProgram = 0
    }

    private fun target(width: Int, height: Int, name: String): Target {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val texture = MgcGlesSurfaces.texture(GLES30.GL_RGBA16F, width, height, name, GLES30.GL_LINEAR)
        try {
            return Target(texture, MgcGlesSurfaces.framebuffer(name, texture))
        } catch (failure: Throwable) {
            MgcGlesSurfaces.deleteTextures(texture)
            throw failure
        }
    }

    private fun begin(program: Int, framebuffer: Int, width: Int, height: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(program)
        quad.bindIdentityTextureMatrix(program)
    }

    private fun bindTexture(program: Int, name: String, texture: Int, unit: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindSampler(unit, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(uniform(program, name), unit)
    }

    private fun draw(program: Int, label: String) {
        quad.draw(program)
        checkError(label)
    }

    private fun uniform(program: Int, name: String): Int = GLES30.glGetUniformLocation(program, name)

    private fun program(shader: String, label: String): Int =
        quad.createProgram(shader, label).also { check(it != 0) { "$label program unavailable" } }

    private fun checkError(label: String) {
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "$label failed: GL 0x${error.toString(16)}" }
    }

    companion object {
        private const val BYTES_PER_PIXEL = 8
        private const val HDR_CUBE_SIZE = 41
        private const val HLG_PEAK_AT_ONE = 3.774118f
        private const val TRANSFER_SAMPLES = 2048

        fun hasEffect(layer: LutRenderLayer): Boolean {
            val recipe = layer.colorRecipeParams ?: ColorRecipeParams.DEFAULT
            return (layer.lutConfig != null && recipe.lutIntensity > 0f) || !recipe.copy(lutIntensity = 1f).isDefault()
        }

        // An internal signed HLG-shaped lookup coordinate. No BT.2100 signal is emitted.
        private val HLG_SHAPER = """
            const int CUBE_SIZE = $HDR_CUBE_SIZE;
            const float SHAPER_BLACK = -0.125;
            const float SHAPER_PEAK = 1.125;
            const float HLG_A = 0.17883277;
            const float HLG_B = 0.28466892;
            const float HLG_C = 0.55991073;
            // The inverse OETF at code 0.75 defines the linear diffuse-white anchor.
            const float HLG_WHITE = 0.26496256;

            float hlgDecode(float signal) {
                float v = abs(signal);
                float linear = v <= 0.5 ? v * v / 3.0 : (exp((v - HLG_C) / HLG_A) + HLG_B) / 12.0;
                return sign(signal) * linear / HLG_WHITE;
            }

            float hlgEncode(float linear) {
                float v = abs(linear) * HLG_WHITE;
                return sign(linear) * (v <= 1.0 / 12.0 ? sqrt(3.0 * v) : HLG_A * log(12.0 * v - HLG_B) + HLG_C);
            }

            vec3 hlgDecode(vec3 signal) {
                return vec3(hlgDecode(signal.r), hlgDecode(signal.g), hlgDecode(signal.b));
            }

            vec3 hlgEncode(vec3 linear) {
                return vec3(hlgEncode(linear.r), hlgEncode(linear.g), hlgEncode(linear.b));
            }

            float maxComponent(vec3 value) {
                return max(value.r, max(value.g, value.b));
            }

            const vec3 SRGB_Y = vec3(0.2126, 0.7152, 0.0722);
        """.trimIndent()

        private val TETRAHEDRAL_SAMPLING = """
            struct LutTetrahedron {
                ivec3 base;
                ivec3 firstEdge;
                ivec3 secondEdge;
                vec3 fraction;
            };

            LutTetrahedron lutTetrahedron(vec3 position, int size) {
                ivec3 base = min(ivec3(floor(position)), ivec3(size - 2));
                vec3 f = position - vec3(base);
                const ivec3 r = ivec3(1, 0, 0);
                const ivec3 g = ivec3(0, 1, 0);
                const ivec3 b = ivec3(0, 0, 1);
                if (f.r >= f.g) {
                    if (f.g >= f.b) return LutTetrahedron(base, r, r + g, f.rgb);
                    if (f.r >= f.b) return LutTetrahedron(base, r, r + b, f.rbg);
                    return LutTetrahedron(base, b, b + r, f.brg);
                }
                if (f.r >= f.b) return LutTetrahedron(base, g, g + r, f.grb);
                if (f.g >= f.b) return LutTetrahedron(base, g, g + b, f.gbr);
                return LutTetrahedron(base, b, b + g, f.bgr);
            }

            vec3 interpolateTetrahedron(vec3 f, vec3 origin, vec3 first, vec3 second, vec3 opposite) {
                // Equal RGB fractions give weight only to the two neutral diagonal knots.
                return (1.0 - f.x) * origin + (f.x - f.y) * first +
                    (f.y - f.z) * second + f.z * opposite;
            }
        """.trimIndent()

        private val BAKE_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            out vec4 fragColor;
            uniform highp sampler3D uSourceLut;
            uniform float uLutSize;
            uniform int uInputCurve;
            uniform int uInputGamut;
            uniform vec3 uDomainMin;
            uniform vec3 uDomainMax;
            uniform vec3 uInputLimit;
            uniform highp sampler2D uOutputTransfer;
            uniform bool uOutputSrgbTransfer;
            uniform mat3 uOutputToSrgb;
            $HLG_SHAPER
            $TETRAHEDRAL_SAMPLING
            ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
            ${PreviewColorShaderModules.EXTENDED_LUT_CURVES}
            ${PreviewColorShaderModules.LUT_COLOR_SPACE}

            float decodeOutput(float signal) {
                int last = textureSize(uOutputTransfer, 0).x - 1;
                float index = signal * float(last);
                int low = int(clamp(index, 0.0, float(last - 1)));
                int high = low + 1;
                return mix(texelFetch(uOutputTransfer, ivec2(low, 0), 0).r,
                    texelFetch(uOutputTransfer, ivec2(high, 0), 0).r, index - float(low));
            }

            vec3 sampleAuthored(vec3 inputRgb) {
                vec3 rgb = max(inputRgb, vec3(0.0));
                vec3 signal = uInputCurve == 7 ? hlgEncode(rgb) : applyLutCurve(rgb, uInputCurve);
                vec3 domain = (signal - uDomainMin) / (uDomainMax - uDomainMin);
                vec3 position = clamp(domain, 0.0, 1.0) * (uLutSize - 1.0);
                LutTetrahedron cell = lutTetrahedron(position, int(uLutSize));
                vec3 outCode = interpolateTetrahedron(
                    cell.fraction,
                    texelFetch(uSourceLut, cell.base, 0).rgb,
                    texelFetch(uSourceLut, cell.base + cell.firstEdge, 0).rgb,
                    texelFetch(uSourceLut, cell.base + cell.secondEdge, 0).rgb,
                    texelFetch(uSourceLut, cell.base + ivec3(1), 0).rgb
                );
                vec3 outputLinear = uOutputSrgbTransfer ? srgbToLinear(outCode) :
                    vec3(decodeOutput(outCode.r), decodeOutput(outCode.g), decodeOutput(outCode.b));
                return uOutputToSrgb * outputLinear;
            }

            vec3 extendAuthored(vec3 rgb) {
                vec3 inputRgb = applyLutColorSpace(rgb, uInputGamut);
                // Limit unrepresentable input chroma along the neutral axis without dropping luminance.
                float belowBlack = max(-min(inputRgb.r, min(inputRgb.g, inputRgb.b)), 0.0);
                if (belowBlack > 0.0) {
                    float y = max(dot(rgb, SRGB_Y), 0.0);
                    inputRgb = mix(vec3(y), inputRgb, y / (y + belowBlack));
                }
                float exposure = maxComponent(inputRgb / uInputLimit);
                if (exposure <= 1.0) return sampleAuthored(inputRgb);

                vec3 edge = inputRgb / exposure;
                vec3 atEdge = sampleAuthored(edge);
                float edgeY = dot(atEdge, SRGB_Y);
                if (edgeY <= 1e-6) return atEdge;
                vec3 edgeChromaticity = atEdge / edgeY;
                const float inward = 0.001;
                float tangent = dot(atEdge - sampleAuthored(edge * (1.0 - inward)), SRGB_Y) / inward;
                float continuation = edgeY - dot(sampleAuthored(vec3(0.0)), SRGB_Y);
                float extra = exposure - 1.0;
                const float kneeWidth = 0.25;
                float knee = kneeWidth * (1.0 - exp(-extra / kneeWidth));
                // Match the inward brightness derivative and keep the authored edge chromaticity.
                return atEdge + edgeChromaticity * (continuation * extra + (tangent - continuation) * knee);
            }

            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                vec3 grid = vec3(p.x % CUBE_SIZE, p.y, p.x / CUBE_SIZE) / float(CUBE_SIZE - 1);
                vec3 inputRgb = hlgDecode(mix(vec3(SHAPER_BLACK), vec3(SHAPER_PEAK), grid));
                fragColor = vec4(hlgEncode(extendAuthored(inputRgb)), 1.0);
            }
        """.trimIndent()

        private val ANCHOR_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            in vec2 vTexCoord;
            out vec4 fragColor;
            uniform highp sampler2D uImage;
            uniform float uExposure;
            ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}
            void main() {
                vec4 sampleColor = texture(uImage, vTexCoord);
                vec3 rgb = sampleColor.rgb * exp2(uExposure);
                float peak = max(1.0, max(rgb.r, max(rgb.g, rgb.b)));
                fragColor = vec4(linearToSrgb(rgb / peak), sampleColor.a);
            }
        """.trimIndent()

        private val REDUCE_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            out vec4 fragColor;
            uniform highp sampler2D uImage;
            uniform bool uStart;

            void main() {
                ivec2 origin = ivec2(gl_FragCoord.xy) * 4;
                ivec2 limit = textureSize(uImage, 0) - ivec2(1);
                vec2 peak = vec2(0.0);
                for (int y = 0; y < 4; ++y) {
                    for (int x = 0; x < 4; ++x) {
                        vec3 v = texelFetch(uImage, min(origin + ivec2(x,y), limit), 0).rgb;
                        if (uStart) {
                            float channel = max(v.r, max(v.g, v.b));
                            float luma = dot(v, vec3(0.2126, 0.7152, 0.0722));
                            peak = max(peak, vec2(channel, luma));
                        } else {
                            peak = max(peak, v.rg);
                        }
                    }
                }
                fragColor = vec4(peak, 0.0, 1.0);
            }
        """.trimIndent()

        private val COMPRESS_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            out vec4 fragColor;
            uniform highp sampler2D uImage;
            uniform highp sampler2D uSourcePeak;
            uniform highp sampler2D uResultPeak;

            void main() {
                vec4 pixel = texelFetch(uImage, ivec2(gl_FragCoord.xy), 0);
                float y = dot(pixel.rgb, vec3(0.2126, 0.7152, 0.0722));
                if (!(y > 0.0)) {
                    fragColor = vec4(vec3(0.0), pixel.a);
                    return;
                }
                // Include the brightest output Y so a neutral RGB at that luminance is legal.
                // The small margin covers FP16 rounding in the one-texel reduction.
                float headroom = max(1.0, max(texelFetch(uSourcePeak, ivec2(0), 0).r,
                    texelFetch(uResultPeak, ivec2(0), 0).g)) * 1.001;
                vec3 chroma = pixel.rgb - y;
                float positive = max(chroma.r, max(chroma.g, chroma.b));
                float negative = -min(chroma.r, min(chroma.g, chroma.b));
                float allowedPositive = max(headroom - y, 0.0);
                float upper = 1.0;
                if (positive > 0.0) {
                    const float start = 0.9;
                    float knee = start * allowedPositive;
                    float width = (1.0 - start) * allowedPositive;
                    if (positive > knee) {
                        float compressed = width <= 0.0 ? 0.0 :
                            knee + width * (1.0 - exp(-(positive - knee) / width));
                        upper = compressed / positive;
                    }
                }
                // A legal saturated primary can lie on zero in a channel. Leave it alone.
                float lower = negative > y ? y / negative : 1.0;
                fragColor = vec4(y + chroma * min(upper, lower), pixel.a);
            }
        """.trimIndent()

        private val APPLY_SHADER = """
            #version 300 es
            precision highp float;
            precision highp int;
            in vec2 vTexCoord;
            out vec4 fragColor;
            uniform highp sampler2D uImage;
            uniform highp sampler2D uAnchor;
            uniform highp sampler2D uAtlas;
            uniform bool uUseRecipe;
            uniform bool uUseLut;
            uniform float uIntensity;
            uniform float uExposure;
            uniform float uLowRes;
            uniform float uChromaticAberration;
            uniform float uAspectRatio;
            $HLG_SHAPER
            $TETRAHEDRAL_SAMPLING
            ${PreviewColorShaderModules.COLOR_TRANSFER_CORE}

            vec3 atlasKnot(ivec3 p) {
                return texelFetch(uAtlas, ivec2(p.r + p.b * CUBE_SIZE, p.g), 0).rgb;
            }

            vec3 sampleAtlas(vec3 rgb) {
                float scale = max(1.0, max(maxComponent(rgb) / hlgDecode(SHAPER_PEAK),
                    maxComponent(-rgb) / -hlgDecode(SHAPER_BLACK)));
                vec3 code = hlgEncode(rgb / scale);
                vec3 grid = clamp((code - SHAPER_BLACK) / (SHAPER_PEAK - SHAPER_BLACK), 0.0, 1.0)
                    * float(CUBE_SIZE - 1);
                LutTetrahedron cell = lutTetrahedron(grid, CUBE_SIZE);
                vec3 encoded = interpolateTetrahedron(
                    cell.fraction,
                    atlasKnot(cell.base),
                    atlasKnot(cell.base + cell.firstEdge),
                    atlasKnot(cell.base + cell.secondEdge),
                    atlasKnot(cell.base + ivec3(1))
                );
                return hlgDecode(encoded) * scale;
            }

            vec3 sampleRecipeSource(vec2 uv) {
                if (uLowRes > 0.005) {
                    float blocks = mix(512.0, 32.0, uLowRes);
                    vec2 grid = vec2(1.0 / blocks, uAspectRatio / blocks);
                    uv = mix(uv, (floor(uv / grid) + 0.5) * grid, 0.95);
                }
                vec3 center = texture(uImage, uv).rgb;
                if (uChromaticAberration <= 0.0) return center;
                vec2 ray = uv - vec2(0.5);
                vec2 offset = ray * pow(length(ray), 1.5) * uChromaticAberration * 0.08;
                return vec3(texture(uImage, uv + offset).r, center.g, texture(uImage, uv - offset).b);
            }

            void main() {
                vec4 original = texture(uImage, vTexCoord);
                vec3 linear = original.rgb * exp2(uExposure);
                if (uUseRecipe) {
                    vec3 matching = sampleRecipeSource(vTexCoord) * exp2(uExposure);
                    float peak = max(1.0, maxComponent(matching));
                    linear = srgbToLinear(texture(uAnchor, vTexCoord).rgb) * peak;
                }
                if (uUseLut) {
                    vec3 looked = sampleAtlas(linear);
                    // Retain the existing LUT-strength semantics in extended encoded sRGB.
                    linear = srgbToLinear(mix(linearToSrgb(linear), linearToSrgb(looked), uIntensity));
                }
                fragColor = vec4(linear, original.a);
            }
        """.trimIndent()
    }
}
