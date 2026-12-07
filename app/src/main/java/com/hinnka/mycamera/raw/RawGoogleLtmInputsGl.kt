package com.hinnka.mycamera.raw

import android.graphics.Rect
import android.opengl.GLES30
import android.opengl.GLES31
import android.util.Size
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.compute
import com.hinnka.mycamera.lut.cpu
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog

/** Prepares the low-frequency linear source, short exposure and shadow-match inputs. */
internal class RawGoogleLtmInputsGl(private val timing: VideoRenderTiming? = null) {
    data class Prepared(
        val width: Int,
        val height: Int,
        val sourceLumaTexture: Int,
        val shortTexture: Int,
        val ltm0Texture: Int,
        val shortLinearTexture: Int,
    )

    private var program = 0
    private var prepared: Prepared? = null
    private val textures = IntArray(FORMATS.size)
    private val uniforms = IntArray(5)
    private var initialized = false
    private var maxTextureSize = 0

    fun prepare(
        sourceTexture: Int,
        bounds: Rect,
        toLinearSrgb: FloatArray,
        exposureTexture: Int,
        previewGrid: Size? = null,
    ): Prepared? {
        if (sourceTexture == 0 || bounds.isEmpty || exposureTexture == 0 ||
            (previewGrid != null && (previewGrid.width <= 0 || previewGrid.height <= 0)) ||
            toLinearSrgb.size != 9 || !toLinearSrgb.all(Float::isFinite) || !initialize()
        ) return null
        val width = previewGrid?.width ?: (bounds.width() + DOWNSAMPLE - 1) / DOWNSAMPLE
        val height = previewGrid?.height ?: (bounds.height() + DOWNSAMPLE - 1) / DOWNSAMPLE
        val targets = ensureTargets(width, height) ?: return null

        GLES31.glUseProgram(program)
        bindSampler(0, sourceTexture, uniforms[0])
        bindSampler(1, exposureTexture, uniforms[1])
        GLES31.glUniform4i(uniforms[2], bounds.left, bounds.top, bounds.right, bounds.bottom)
        GLES31.glUniform2i(uniforms[3], width, height)
        GLES31.glUniformMatrix3fv(uniforms[4], 1, false, RawToneMappingGl.transposeMatrix3x3(toLinearSrgb), 0)
        for (unit in FORMATS.indices) {
            GLES31.glBindImageTexture(unit, textures[unit], 0, false, 0, GLES31.GL_WRITE_ONLY, FORMATS[unit])
        }
        timing.compute("raw.ltm.inputs") {
            GLES31.glDispatchCompute(
                GlesComputeWorkGroup.imageGroupCount(width), GlesComputeWorkGroup.imageGroupCount(height), 1,
            )
            GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                GLES31.GL_FRAMEBUFFER_BARRIER_BIT)
        }
        for (unit in FORMATS.indices) {
            GLES31.glBindImageTexture(unit, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, FORMATS[unit])
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return targets.takeIf { checkGl("input dispatch") }
    }

    fun release() {
        if (program != 0) GLES31.glDeleteProgram(program)
        program = 0
        initialized = false
        releaseTargets()
    }

    private fun initialize(): Boolean {
        if (initialized) return program != 0
        initialized = true
        val limit = IntArray(1)
        GLES31.glGetIntegerv(GLES31.GL_MAX_IMAGE_UNITS, limit, 0)
        if (limit[0] < FORMATS.size) return false
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, limit, 0)
        if (limit[0] < FORMATS.size) return false
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
        maxTextureSize = limit[0]
        program = timing.cpu("raw.ltm.inputs.init") {
            RawGlesProgram.compileCompute(INPUT_SHADER, "GoogleLtmInputs")
        }
        if (program == 0) return false
        UNIFORM_NAMES.forEachIndexed { index, name -> uniforms[index] = GLES31.glGetUniformLocation(program, name) }
        return true
    }

    private fun ensureTargets(width: Int, height: Int): Prepared? {
        prepared?.let { if (it.width == width && it.height == height) return it }
        if (width > maxTextureSize || height > maxTextureSize) return null
        releaseTargets()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return try {
            for (index in FORMATS.indices) {
                textures[index] = MgcGlesSurfaces.texture(FORMATS[index], width, height, "Google LTM input $index")
            }
            Prepared(width, height, textures[0], textures[1], textures[2], textures[3]).also { prepared = it }
        } catch (error: IllegalStateException) {
            releaseTargets()
            PLog.e(TAG, "Google LTM input allocation failed", error)
            null
        }
    }

    private fun releaseTargets() {
        MgcGlesSurfaces.deleteTextures(*textures)
        textures.fill(0)
        prepared = null
    }

    private companion object {
        const val TAG = "RawGoogleLtmInputsGl"
        const val DOWNSAMPLE = 4
        const val TILE = GlesComputeWorkGroup.IMAGE_TILE_SIZE
        val FORMATS = intArrayOf(GLES30.GL_R32F, GLES30.GL_RGBA16F, GLES30.GL_RGBA32F, GLES30.GL_RGBA32F)
        val UNIFORM_NAMES = arrayOf("uSource", "uExposure", "uBounds", "uSize", "uToLinearSrgb")

        fun bindSampler(unit: Int, texture: Int, uniform: Int) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glBindSampler(unit, 0)
            GLES31.glUniform1i(uniform, unit)
        }

        fun checkGl(stage: String): Boolean {
            val error = GLES30.glGetError()
            if (error == GLES30.GL_NO_ERROR) return true
            PLog.e(TAG, "Google LTM $stage failed, GL error 0x${error.toString(16)}")
            return false
        }

        val INPUT_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(r32f, binding=0) writeonly uniform highp image2D uLinearLuma;
            layout(rgba16f, binding=1) writeonly uniform highp image2D uShort;
            layout(rgba32f, binding=2) writeonly uniform highp image2D uLtm0;
            layout(rgba32f, binding=3) writeonly uniform highp image2D uShortLinear;
            uniform highp sampler2D uSource;
            uniform highp sampler2D uExposure;
            uniform ivec4 uBounds;
            uniform ivec2 uSize;
            uniform mat3 uToLinearSrgb;
            ${RawGoogleLtmExposureShader.GLSL}
            ${RawGoogleLtmShortCodeShader.GLSL}

            uint roundShiftEven(uint value, uint shift) {
                uint halfStep = 1u << (shift - 1u);
                return (value + halfStep - 1u + ((value >> shift) & 1u)) >> shift;
            }

            // Match the native _Float16 cast, including subnormals and halfway cases.
            float roundShortToHalf(float value) {
                uint bits = floatBitsToUint(value);
                uint exponent = (bits >> 23u) & 255u;
                if (exponent < 102u) return 0.0;
                uint mantissa = bits & 0x7fffffu;
                uint halfBits = exponent < 113u
                    ? roundShiftEven(0x800000u | mantissa, 126u - exponent)
                    : ((exponent - 112u) << 10u) + roundShiftEven(mantissa, 13u);
                return unpackHalf2x16(halfBits).x;
            }

            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(p, uSize))) return;
                ivec2 extent = uBounds.zw - uBounds.xy;
                ivec2 first = uBounds.xy + (p * extent) / uSize;
                // A preview grid axis larger than the source repeats the texel of an empty bin.
                ivec2 end = min(uBounds.zw, max(first + 1, uBounds.xy + ((p + 1) * extent) / uSize));
                vec3 sum = vec3(0.0);
                for (int y = first.y; y < end.y; ++y) {
                    for (int x = first.x; x < end.x; ++x) {
                        sum += texelFetch(uSource, ivec2(x, y), 0).rgb;
                    }
                }
                ivec2 count = end - first;
                vec3 linear = max(uToLinearSrgb * (sum / float(count.x * count.y)), vec3(0.0));
                vec4 exposure = texelFetch(uExposure, ivec2(0), 0);
                bool validExposure = ltmExposureRatio(exposure.rb) > 0.0;
                vec3 shortRgb = validExposure ? clamp(linear * exposure.r, 0.0, 1.0) : vec3(0.0);
                vec3 q12 = shortRgb * 4095.0;
                ivec3 code = ivec3(q12) + ivec3(greaterThanEqual(fract(q12), vec3(0.5)));
                ivec3 flex = ivec3(encodeFlexilinear(code.r), encodeFlexilinear(code.g), encodeFlexilinear(code.b));
                ivec3 ltm0 = ivec3(decodeLtm0(flex.r), decodeLtm0(flex.g), decodeLtm0(flex.b));
                ivec3 shortLinear = ivec3(decodeShort(flex.r), decodeShort(flex.g), decodeShort(flex.b));
                int peakCode = max(code.r, max(code.g, code.b));
                int peakFlex = max(flex.r, max(flex.g, flex.b));
                int shortIndex = peakCode <= ${RawGoogleLtmShortCodeShader.DIRECT_INDEX_LAST}
                    ? peakCode : peakFlex - ${RawGoogleLtmShortCodeShader.FLEX_INDEX_OFFSET};
                float linearLuma = dot(linear, vec3(0.2126, 0.7152, 0.0722));
                imageStore(uLinearLuma, p, vec4(linearLuma, 0.0, 0.0, 1.0));
                imageStore(uShort, p, vec4(roundShortToHalf(shortRgb.r), roundShortToHalf(shortRgb.g),
                    roundShortToHalf(shortRgb.b), 1.0));
                imageStore(uLtm0, p, vec4(vec3(ltm0), 1.0));
                imageStore(uShortLinear, p, vec4(vec3(shortLinear), float(shortIndex)));
            }
        """.trimIndent()
    }
}

/** The exact Q12 inverse produces 1281 distinct unsigned Q14 short codes through flexilinear. */
internal object RawGoogleLtmShortCodeShader {
    // Up to Q12 512 the inverse can skip flex codes. Above it the reachable flex codes
    // are contiguous, so storing the offset flex code gives a dense, reversible index.
    const val DIRECT_INDEX_LAST = 512
    const val FLEX_INDEX_OFFSET = 1792
    const val INDEX_LAST = 3072 - FLEX_INDEX_OFFSET

    val GLSL = """
        int decodeLtm0(int flexilinear) {
            if (flexilinear <= 256) return (flexilinear + 64) >> 7;
            int unit = 1 << (flexilinear >> 8);
            return unit + ((unit * (flexilinear & 255) + 128) >> 8);
        }

        // First nearest inverse of BuildLtm0 on the nonnegative Q12 input domain.
        int encodeFlexilinear(int code) {
            if (code <= 2) return max(0, (code << 7) - 64);
            int exponent = findMSB(code | 1);
            int unit = 1 << exponent;
            int segmentStart = exponent << 8;
            int upper = code == unit
                ? segmentStart - (256 >> exponent)
                : segmentStart + (((code - unit) * 256 + unit - 129) >> exponent);
            int lower = upper - 1;
            return code - decodeLtm0(lower) <= decodeLtm0(upper) - code ? lower : upper;
        }

        // PrepForShadowLevelMatching decodes the same flexilinear input to unsigned Q14.
        int decodeShort(int flexilinear) {
            if (flexilinear <= 256) return (flexilinear + 16) >> 5;
            int unit = 1 << ((flexilinear + 512) >> 8);
            return unit + ((unit * (flexilinear & 255) + 128) >> 8);
        }
    """.trimIndent()
}
