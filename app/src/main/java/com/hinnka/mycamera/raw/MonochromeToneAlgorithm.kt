package com.hinnka.mycamera.raw

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Dedicated monochrome tone shader independent of Pro-mode rendering engines.
 *
 * Uses explicit highp texelFetch + manual linear interpolation on a GL_R32F 1D LUT so it does not
 * depend on OES_texture_float_linear across Adreno/Mali/PowerVR drivers.
 */
internal object MonochromeToneShader {
    private const val LAST_INDEX = MonochromeToneCurve.TABLE_SIZE - 1

    val DEFINITION = RawEngineToneShaderDefinition(
        engineUniforms = """
            uniform highp sampler2D uMonochromeCurveLut;
        """.trimIndent(),
        engineFunctions = """
            float monochromeSrgbToLinear(float v) {
                float c = clamp(v, 0.0, 1.0);
                return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4);
            }

            float monochromeCurveLookup(float linearY) {
                float clamped = clamp(linearY, 0.0, 1.0);
                float scaled = clamped * ${LAST_INDEX}.0;
                int i0 = clamp(int(floor(scaled)), 0, $LAST_INDEX);
                int i1 = min(i0 + 1, $LAST_INDEX);
                float frac = scaled - float(i0);
                float s0 = texelFetch(uMonochromeCurveLut, ivec2(i0, 0), 0).r;
                float s1 = texelFetch(uMonochromeCurveLut, ivec2(i1, 0), 0).r;
                return mix(s0, s1, frac);
            }

            vec3 applyEngineTone(vec3 color) {
                // Input is already equal-channel monochrome linear luminance (Y, Y, Y) after
                // WB + optical filter projection + constrained DRO + shared exposure.
                float y = max((color.r + color.g + color.b) * (1.0 / 3.0), 0.0);
                float encodedSrgb = monochromeCurveLookup(y);
                float linearOut = monochromeSrgbToLinear(encodedSrgb);
                return vec3(linearOut);
            }
        """.trimIndent(),
        hdrEngineUniforms = """
            uniform vec3 uMonochromeHdrCurveJoin;
        """.trimIndent(),
        hdrToneFunctions = """
            const float MONOCHROME_HDR_PEAK = ${RawHdrReferenceMath.HDR_PEAK_RATIO};

            float monochromeHdrEvaluate(float linearY) {
                float y = max(linearY, 0.0);
                if (y <= uMonochromeHdrCurveJoin.x) {
                    return monochromeSrgbToLinear(monochromeCurveLookup(y));
                }
                float headroom = max(MONOCHROME_HDR_PEAK - uMonochromeHdrCurveJoin.y, 0.25);
                float delta = max(uMonochromeHdrCurveJoin.z, 0.0) * (y - uMonochromeHdrCurveJoin.x);
                return uMonochromeHdrCurveJoin.y + headroom * (delta / (headroom + delta));
            }

            vec3 applyEngineHdrTone(vec3 color) {
                float y = max((color.r + color.g + color.b) * (1.0 / 3.0), 0.0);
                return vec3(monochromeHdrEvaluate(y));
            }
        """.trimIndent(),
    )
}

internal class MonochromeToneAlgorithm(quad: RawFullscreenQuad) :
    RawRenderingEngineToneAlgorithm(quad, MonochromeToneShader.DEFINITION) {

    private var curveTexture = 0

    override fun bindEngineResources(program: Int, input: RawEngineColorResources) {
        super.bindEngineResources(program, input)
        ensureTexture()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + TEXTURE_UNIT)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curveTexture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uMonochromeCurveLut"), TEXTURE_UNIT)
        val hdrJoinLoc = GLES30.glGetUniformLocation(program, "uMonochromeHdrCurveJoin")
        if (hdrJoinLoc >= 0) {
            val ext = MonochromeToneCurve.hdrCurveExtension
            GLES30.glUniform3f(hdrJoinLoc, ext.joinInput, ext.joinOutput, ext.joinSlope)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        RawGlesProgram.logErrors("MonochromeToneAlgorithm.bindEngineResources")
    }

    private fun ensureTexture() {
        if (curveTexture != 0) return
        val lut = MonochromeToneCurve.srgbLut
        require(lut.size == MonochromeToneCurve.TABLE_SIZE)
        val unpackAlignment = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_UNPACK_ALIGNMENT, unpackAlignment, 0)
        try {
            val names = IntArray(1)
            GLES30.glGenTextures(1, names, 0)
            curveTexture = names[0]
            check(curveTexture != 0) { "Unable to allocate Monochrome curve texture" }
            val buffer = ByteBuffer.allocateDirect(lut.size * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            buffer.put(lut).position(0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + TEXTURE_UNIT)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curveTexture)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexStorage2D(
                GLES30.GL_TEXTURE_2D,
                1,
                GLES30.GL_R32F,
                MonochromeToneCurve.TABLE_SIZE,
                1,
            )
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                0,
                0,
                MonochromeToneCurve.TABLE_SIZE,
                1,
                GLES30.GL_RED,
                GLES30.GL_FLOAT,
                buffer,
            )
            RawGlesProgram.logErrors("MonochromeToneAlgorithm.ensureTexture")
        } finally {
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, unpackAlignment[0])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
    }

    override fun releaseEngineResources() {
        if (curveTexture != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(curveTexture), 0)
            curveTexture = 0
        }
    }

    private companion object {
        // Avoids unit 0 (input), unit 2 (HDR coordinate), unit 4 (preview inverse ACR3), and unit 7 (PGTM).
        const val TEXTURE_UNIT = 5
    }
}
