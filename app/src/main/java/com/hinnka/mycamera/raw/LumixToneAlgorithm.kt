package com.hinnka.mycamera.raw

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow

internal object LumixToneShader {
    // The original S9 Standard-to-style exposure transition before the cube lookup.
    fun inputGain(style: LumixPhotoStyle): Float = 2.0.pow(
        when (style) {
            LumixPhotoStyle.CinelikeD2, LumixPhotoStyle.CinelikeV2 -> -7.0 / 6.0
            LumixPhotoStyle.VLog -> -8.0 / 3.0
            else -> 0.0
        },
    ).toFloat()

    val DEFINITION = RawEngineToneShaderDefinition(
        engineUniforms = """
            uniform highp sampler2D uLumixCurve;
            uniform highp sampler3D uLumixLow;
            uniform highp sampler3D uLumixHigh;
            uniform float uLumixHighWeight;
            uniform float uLumixStyleGain;
            uniform float uLumixOutputClip;
        """.trimIndent(),
        engineFunctions = """
            float lumixShape(float value) {
                float position = clamp(value, 0.0, 1.0) * 2047.0;
                int lower = min(int(floor(position)), 2046);
                return mix(texelFetch(uLumixCurve, ivec2(lower, 0), 0).r,
                           texelFetch(uLumixCurve, ivec2(lower + 1, 0), 0).r,
                           position - float(lower));
            }

            vec3 lumixCube(highp sampler3D lut, vec3 value) {
                vec3 position = clamp(value, 0.0, 1.0) * 32.0;
                ivec3 p = min(ivec3(floor(position)), ivec3(31));
                vec3 f = position - vec3(p);
                // PSL1 uses red-fast RGB nodes. Match cnvOnlyProcess's eight-corner
                // trilinear interpolation explicitly, including the last grid node.
                vec3 c00 = mix(texelFetch(lut, p, 0).rgb,
                               texelFetch(lut, p + ivec3(1,0,0), 0).rgb, f.r);
                vec3 c10 = mix(texelFetch(lut, p + ivec3(0,1,0), 0).rgb,
                               texelFetch(lut, p + ivec3(1,1,0), 0).rgb, f.r);
                vec3 c01 = mix(texelFetch(lut, p + ivec3(0,0,1), 0).rgb,
                               texelFetch(lut, p + ivec3(1,0,1), 0).rgb, f.r);
                vec3 c11 = mix(texelFetch(lut, p + ivec3(0,1,1), 0).rgb,
                               texelFetch(lut, p + ivec3(1,1,1), 0).rgb, f.r);
                return mix(mix(c00, c10, f.g), mix(c01, c11, f.g), f.b);
            }

            vec3 lumixSrgbToLinear(vec3 encoded) {
                return mix(encoded / 12.92, pow((encoded + 0.055) / 1.055, vec3(2.4)),
                           step(vec3(0.04045), encoded));
            }

            vec3 lumixSampleLinear(vec3 camera, bool quantize12Bit) {
                vec3 c = clamp(camera, 0.0, 1.0);
                vec3 shaped = vec3(lumixShape(c.r), lumixShape(c.g), lumixShape(c.b));
                vec3 encoded = clamp(mix(lumixCube(uLumixLow, shaped),
                                         lumixCube(uLumixHigh, shaped), uLumixHighWeight), 0.0, uLumixOutputClip);
                if (quantize12Bit) {
                    encoded = floor(encoded * 4095.0) / 4095.0;
                }
                return lumixSrgbToLinear(encoded);
            }

            vec3 applyEngineTone(vec3 color) {
                // PhotoStyle already produces output code values. The shared pipeline expects
                // linear sRGB and encodes once in RawSrgbPass. Decode here so neutral editing
                // preserves those code values, including a deliberately flat V-Log preview.
                return lumixSampleLinear(color * uLumixStyleGain, true);
            }
        """.trimIndent(),
        hdrToneFunctions = """
            // Follow HdrLutRenderPass.extendAuthored: exact LUT in [0, 1]^3, then C1-continuous
            // inward-tangent to global-slope knee preserving boundary chromaticity, rolling off
            // smoothly toward ITU-R BT.2408 HDR peak.
            const float LUMIX_HDR_PEAK = ${RawHdrReferenceMath.HDR_PEAK_RATIO};
            const vec3 LUMIX_SRGB_Y = vec3(0.2126, 0.7152, 0.0722);

            vec3 applyEngineHdrTone(vec3 color) {
                vec3 inputRgb = max(color * uLumixStyleGain, vec3(0.0));
                float exposure = max(inputRgb.r, max(inputRgb.g, inputRgb.b));
                if (exposure <= 1.0) {
                    return lumixSampleLinear(inputRgb, true);
                }
                vec3 edge = inputRgb / exposure;
                vec3 atEdge = lumixSampleLinear(edge, false);
                float edgeY = dot(atEdge, LUMIX_SRGB_Y);
                if (edgeY <= 1e-6) return atEdge;
                vec3 edgeChromaticity = atEdge / edgeY;
                const float inward = 0.005;
                float tangent = max(
                    dot(atEdge - lumixSampleLinear(edge * (1.0 - inward), false), LUMIX_SRGB_Y) / inward,
                    0.0
                );
                float blackY = dot(lumixSampleLinear(vec3(0.0), false), LUMIX_SRGB_Y);
                float continuation = max(edgeY - blackY, 0.0);
                float extra = exposure - 1.0;
                const float kneeWidth = 0.25;
                float knee = kneeWidth * (1.0 - exp(-extra / kneeWidth));
                float rawDeltaY = max(continuation * extra + (tangent - continuation) * knee, 0.0);
                float headroom = max(LUMIX_HDR_PEAK - edgeY, 0.25);
                float rolledDeltaY = headroom * (rawDeltaY / (rawDeltaY + headroom));
                return atEdge + edgeChromaticity * rolledDeltaY;
            }
        """.trimIndent(),
    )
}

internal class LumixToneAlgorithm(quad: RawFullscreenQuad) :
    RawRenderingEngineToneAlgorithm(quad, LumixToneShader.DEFINITION) {
    private val textures = IntArray(3)
    private var uploadedTables: LumixPhotoStyleTables? = null

    override fun bindEngineResources(program: Int, input: RawEngineColorResources) {
        super.bindEngineResources(program, input)
        val plan = requireNotNull(input.lumixRenderPlan) { "Lumix requires an S9 render plan" }
        ensureTextures(plan.tables)
        val units = intArrayOf(2, 3, 6)
        val names = arrayOf("uLumixCurve", "uLumixLow", "uLumixHigh")
        for (index in textures.indices) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + units[index])
            GLES30.glBindTexture(if (index == 0) GLES30.GL_TEXTURE_2D else GLES30.GL_TEXTURE_3D, textures[index])
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, names[index]), units[index])
        }
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLumixHighWeight"), plan.highWeight)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLumixOutputClip"), plan.outputClip)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLumixStyleGain"), LumixToneShader.inputGain(plan.tables.style))
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        RawGlesProgram.logErrors("LumixToneAlgorithm.bindEngineResources")
    }

    override fun releaseEngineResources() {
        releaseStyleTextures()
    }

    private fun releaseStyleTextures() {
        GLES30.glDeleteTextures(textures.size, textures, 0)
        textures.fill(0)
        uploadedTables = null
    }

    private fun ensureTextures(tables: LumixPhotoStyleTables) {
        if (uploadedTables === tables && textures.all { it != 0 }) return
        releaseStyleTextures()
        GLES30.glGenTextures(textures.size, textures, 0)
        try {
            require(textures.all { it != 0 }) { "Unable to allocate S9 LUT textures" }
            // Unpack state belongs to the caller/context, not to a texture object.
            val unpack = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_UNPACK_ALIGNMENT, unpack, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            try {
                upload(0, tables.curve)
                upload(1, tables.low)
                upload(2, tables.high)
            } finally {
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, unpack[0])
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }
            uploadedTables = tables
        } catch (error: Throwable) {
            releaseEngineResources()
            throw error
        }
    }

    private fun upload(index: Int, values: FloatArray) {
        val target = if (index == 0) GLES30.GL_TEXTURE_2D else GLES30.GL_TEXTURE_3D
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + intArrayOf(2, 3, 6)[index])
        GLES30.glBindTexture(target, textures[index])
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val data = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(values).position(0)
        if (index == 0) {
            GLES30.glTexImage2D(target, 0, GLES30.GL_R32F, 2048, 1, 0, GLES30.GL_RED, GLES30.GL_FLOAT, data)
        } else {
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage3D(target, 0, GLES30.GL_RGB32F, 33, 33, 33, 0, GLES30.GL_RGB, GLES30.GL_FLOAT, data)
        }
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "S9 LUT upload failed: texture=$index GL error=$error" }
    }
}
