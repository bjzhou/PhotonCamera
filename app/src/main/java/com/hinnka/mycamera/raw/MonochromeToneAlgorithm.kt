package com.hinnka.mycamera.raw

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Dedicated native-HLG monochrome tone shader independent of Pro-mode rendering engines.
 *
 * Encodes unclamped linear scene luminance (including > 1.0 highlights after global Auto Exposure)
 * into BT.2100 HLG, applies the dedicated monochrome master curve directly in HLG space, then
 * decodes via BT.2100 HLG inverse OETF + OOTF (gamma = 1.2) into one unified display-light master:
 * - HDR reference outputs the full BT.2408 display light (0..4.926x, 1000 nit / 203 nit).
 * - SDR outputs 1:1 identical light below k=0.55 and rolls highlights [0.55, 4.926] smoothly
 *   into [0.55, 1.0] via a C1 rational shoulder without hard-clipping > 1.0 highlights.
 *
 * Uses explicit highp texelFetch + manual linear interpolation on a GL_R32F 1D LUT so it does not
 * depend on OES_texture_float_linear across Adreno/Mali/PowerVR drivers.
 */
internal object MonochromeToneShader {
    private const val LAST_INDEX = MonochromeToneCurve.TABLE_SIZE - 1
    private const val HLG_A = MonochromeToneCurve.HLG_A
    private const val HLG_B = MonochromeToneCurve.HLG_B
    private const val HLG_C = MonochromeToneCurve.HLG_C
    private const val HLG_WHITE_SCALE = MonochromeToneCurve.HLG_SCENE_WHITE_SCALE
    private const val HLG_KNEE_E = MonochromeToneCurve.HLG_HIGHLIGHT_KNEE_E
    private const val SDR_KNEE = MonochromeToneCurve.SDR_SHOULDER_KNEE

    val DEFINITION = RawEngineToneShaderDefinition(
        engineUniforms = """
            uniform highp sampler2D uMonochromeCurveLut;
            uniform highp int uMonochromeCurveRow;
            uniform mat3 uMonochromeCamToSrgb;
            uniform vec3 uMonochromeFilterWeights;
            // x = filter active (0/1), y = selectivity power, z = short-wave blue absorption
            uniform vec3 uMonochromeFilterParams;
        """.trimIndent(),
        engineFunctions = """
            const float MONO_HDR_PEAK = ${RawHdrReferenceMath.HDR_PEAK_RATIO};
            const float MONO_HLG_A = $HLG_A;
            const float MONO_HLG_B = $HLG_B;
            const float MONO_HLG_C = $HLG_C;
            const float MONO_HLG_WHITE_SCALE = $HLG_WHITE_SCALE;
            const float MONO_HLG_KNEE_E = $HLG_KNEE_E;
            const float MONO_SDR_KNEE = $SDR_KNEE;
            const vec3 MONO_NATIVE_LUMA = vec3(0.24, 0.68, 0.08);
            const vec3 MONO_SRGB_LUMA = vec3(0.2126, 0.7152, 0.0722);

            float monochromeLinearToHlg(float linearY) {
                float y = max(linearY, 0.0);
                if (y <= 0.0) return 0.0;
                float eRaw = y * MONO_HLG_WHITE_SCALE;
                float headroom = 1.0 - MONO_HLG_KNEE_E;
                float e = eRaw <= MONO_HLG_KNEE_E
                    ? eRaw
                    : MONO_HLG_KNEE_E + headroom * ((eRaw - MONO_HLG_KNEE_E) / (headroom + (eRaw - MONO_HLG_KNEE_E)));
                if (e <= (1.0 / 12.0)) {
                    return sqrt(3.0 * e);
                }
                return clamp(MONO_HLG_A * log(max(12.0 * e - MONO_HLG_B, 1e-6)) + MONO_HLG_C, 0.0, 1.0);
            }

            float monochromeHlgCurveLookup(float h) {
                float clamped = clamp(h, 0.0, 1.0);
                float scaled = clamped * ${LAST_INDEX}.0;
                highp int i0 = clamp(int(floor(scaled)), 0, $LAST_INDEX);
                highp int i1 = min(i0 + 1, $LAST_INDEX);
                float frac = scaled - float(i0);
                float s0 = texelFetch(uMonochromeCurveLut, ivec2(i0, uMonochromeCurveRow), 0).r;
                float s1 = texelFetch(uMonochromeCurveLut, ivec2(i1, uMonochromeCurveRow), 0).r;
                return mix(s0, s1, frac);
            }

            float monochromeHlgToHdrLinear(float h) {
                float hc = clamp(h, 0.0, 1.0);
                if (hc <= 0.0) return 0.0;
                float sceneLight = hc <= 0.5
                    ? (hc * hc) / 3.0
                    : (exp((hc - MONO_HLG_C) / MONO_HLG_A) + MONO_HLG_B) / 12.0;
                // BT.2100 HLG OOTF (gamma = 1.2) scaled to SDR diffuse white = 1.0 (203 nit).
                float displayLight = pow(max(sceneLight, 0.0), 1.2);
                return displayLight * MONO_HDR_PEAK;
            }

            float monochromeHdrToSdrLinear(float hdrLinear) {
                if (hdrLinear <= MONO_SDR_KNEE) {
                    return max(hdrLinear, 0.0);
                }
                float h = 1.0 - MONO_SDR_KNEE;
                float d = max(MONO_HDR_PEAK - MONO_SDR_KNEE, h + 1e-4);
                float x = hdrLinear - MONO_SDR_KNEE;
                return clamp(MONO_SDR_KNEE + (h * x) / (h + x * (1.0 - h / d)), 0.0, 1.0);
            }

            float monochromeApplyOpticalFilter(vec3 wbCameraRgb) {
                vec3 cam = max(wbCameraRgb, vec3(0.0));
                // Pure no-CCM luminance foundation preserves native micro-contrast & low shadow noise.
                float yNative = max(dot(cam, MONO_NATIVE_LUMA), 0.0);
                if (uMonochromeFilterParams.x < 0.5 || yNative <= 1e-6) {
                    return yNative;
                }
                // Crosstalk-removed linear sRGB chromaticity drives physical glass filter selectivity.
                vec3 srgb = max(uMonochromeCamToSrgb * cam, vec3(0.0));
                float ySrgb = max(dot(srgb, MONO_SRGB_LUMA), 1e-6);
                float transmitted = dot(srgb, uMonochromeFilterWeights);
                float ratio = clamp(transmitted / ySrgb, 0.04, 3.0);
                // Taper filter modulation smoothly in deep shadows to prevent CCM noise amplification.
                float shadowGuard = smoothstep(0.0015, 0.015, ySrgb);
                float gain = clamp(pow(ratio, uMonochromeFilterParams.y * shadowGuard), 0.12, 2.4);
                if (uMonochromeFilterParams.z > 0.0) {
                    float blueExcess = clamp((srgb.b - max(srgb.r, srgb.g)) / ySrgb, 0.0, 2.0);
                    gain *= exp(-uMonochromeFilterParams.z * shadowGuard * blueExcess);
                }
                return yNative * gain;
            }

            float monochromeEvaluateHdrLinear(vec3 color) {
                float y = monochromeApplyOpticalFilter(color);
                float hIn = monochromeLinearToHlg(y);
                float hMaster = monochromeHlgCurveLookup(hIn);
                return monochromeHlgToHdrLinear(hMaster);
            }

            vec3 applyEngineTone(vec3 color) {
                // Input is unclamped white-balanced linear camera RGB after shared Auto Exposure.
                float hdrLinear = monochromeEvaluateHdrLinear(color);
                return vec3(monochromeHdrToSdrLinear(hdrLinear));
            }
        """.trimIndent(),
        hdrToneFunctions = """
            vec3 applyEngineHdrTone(vec3 color) {
                return vec3(monochromeEvaluateHdrLinear(color));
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
        val curveRow = input.toneMappingParameters.monochromeToneStyle.ordinal
            .coerceIn(0, MonochromeToneStyle.entries.lastIndex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uMonochromeCurveRow"), curveRow)
        val filter = input.toneMappingParameters.monochromeFilter
        val camToSrgb = input.monochromeCamToSrgb ?: IDENTITY_3X3
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(program, "uMonochromeCamToSrgb"),
            1,
            false,
            RawToneMappingGl.transposeMatrix3x3(camToSrgb),
            0,
        )
        GLES30.glUniform3f(
            GLES30.glGetUniformLocation(program, "uMonochromeFilterWeights"),
            filter.weightR,
            filter.weightG,
            filter.weightB,
        )
        GLES30.glUniform3f(
            GLES30.glGetUniformLocation(program, "uMonochromeFilterParams"),
            if (filter.isStandard) 0f else 1f,
            filter.selectivityPower,
            filter.blueAbsorption,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        RawGlesProgram.logErrors("MonochromeToneAlgorithm.bindEngineResources")
    }

    private fun ensureTexture() {
        if (curveTexture != 0) return
        val rowCount = MonochromeToneStyle.entries.size
        val lut = MonochromeToneCurve.packedHlgLuts
        require(lut.size == MonochromeToneCurve.TABLE_SIZE * rowCount)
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
                rowCount,
            )
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                0,
                0,
                MonochromeToneCurve.TABLE_SIZE,
                rowCount,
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
        val IDENTITY_3X3 = RawToneMappingGl.identityMatrix3x3()
    }
}
