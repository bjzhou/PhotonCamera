package com.hinnka.mycamera.raw

import android.opengl.GLES30.*
import com.hinnka.mycamera.MyCameraApplication
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Full-frame UV sub-rectangle for tiled/full-frame OPPO Master vignette sampling. */
internal data class OppoMasterVignetteRect(
    val originX: Float,
    val originY: Float,
    val scaleX: Float,
    val scaleY: Float,
    val swapAxes: Boolean,
)

/** One selection per photograph. The HDR reference and every export tile share it. */
internal class OppoMasterFrame {
    var scene: OppoMasterScene? = null
}

internal data class OppoMasterScene(val column: Int, val columnMix: Float, val rowMix: Float) {
    companion object {
        const val METER_EDGE = 256

        // A preview cube has no image statistics. Use the middle contrast of the low-luma row.
        val PREVIEW = OppoMasterScene(1, 0f, 0f)

        fun measure(image: FotufilmMeteringImage): OppoMasterScene {
            val rgb = image.buffer.asFloatBuffer()
            val luma = FloatArray(image.width * image.height)
            for (i in luma.indices) {
                val p = 4 * i
                // Display P3 linear Y. Approximate the three proprietary frame statistics
                // with a whole-frame mean and the means of the two decile tails.
                luma[i] = (0.228975f * rgb[p] + 0.691739f * rgb[p + 1] + 0.079286f * rgb[p + 2])
                    .coerceIn(0f, 1f) * 100f
            }
            luma.sort()
            val count = (luma.size / 10).coerceAtLeast(1)
            var dark = 0.0
            var bright = 0.0
            for (i in 0 until count) {
                dark += luma[i]
                bright += luma[luma.lastIndex - i]
            }
            val a = (10 * luma.average()).roundToInt()
            val b = (10 * bright / (dark + 0.0001 * count)).roundToInt()
            val column = if (b < 500) 0 else 1
            val mix = if (column == 0) (b - 50) / 200f else (b - 500) / 200f
            return OppoMasterScene(column, mix.coerceIn(0f, 1f), ((a - 195) / 355f).coerceIn(0f, 1f))
        }
    }
}

internal object OppoMasterToneShader {
    val DEFINITION = RawEngineToneShaderDefinition(
        engineUniforms = """
            uniform mat3 uOutputTransform;
            uniform highp sampler3D uMasterLow;
            uniform highp sampler3D uMasterHigh;
            uniform highp sampler2D uMasterCurves;
            uniform highp vec3 uMasterScene;
            uniform highp vec4 uMasterVigRect;
            uniform int uMasterVigSwap;
        """.trimIndent(),
        engineFunctions = """
            // LMTLut0..5 ("colorSpaceLmt_MasterMode") expects BT.2020 PQ input and outputs Display P3 HLG.
            // uProfileToEngineTransform delivers unclamped linear Display P3; convert to linear BT.2020 here
            // so uOutputTransform still maps the Display P3 output to the target display gamut.
            const mat3 DISPLAY_P3_TO_BT2020 = mat3(
                0.75383303, 0.04574385, -0.00121034,
                0.19859737, 0.94177722,  0.01760172,
                0.04756960, 0.01247893,  0.98360862
            );
            // ITU-R BT.2408 HLG 1000-nit peak / 203-nit SDR white (log2 = 2.30045, matching OPPO GainMapMax).
            const float OPPO_HDR_PEAK_RATIO = 1000.0 / 203.0;
            // proproc_gamma_table.bin matches ST.2084 PQ (round(PQ(i / 65535) * 1023) for all 65536 entries).
            // Photon scene white corresponds to 1023/65535 in ProProc's base 10-bit PQ domain.
            vec3 masterGamma(vec3 x) {
                vec3 l = clamp(x * (1023.0 / 65535.0), vec3(0.0), vec3(1.0));
                vec3 lp = pow(max(l, vec3(1e-12)), vec3(0.1593017578125));
                vec3 pq = pow((0.8359375 + 18.8515625 * lp) / (1.0 + 18.6875 * lp), vec3(78.84375));
                return mix(vec3(0.0), pq, greaterThan(l, vec3(0.0)));
            }
            vec3 masterRow(highp sampler3D atlas, vec3 p) {
                vec3 a = texture(atlas, p).rgb;
                vec3 b = texture(atlas, p + vec3(0.0, 0.0, 1.0/3.0)).rgb;
                return mix(a, b, uMasterScene.y);
            }
            float masterTone(float x) {
                highp float pos = clamp(x, 0.0, 1.0) * 1023.0;
                highp int i0 = int(pos);
                highp int i1 = min(i0 + 1, 1023);
                float t0 = texelFetch(uMasterCurves, ivec2(i0, 4), 0).r;
                float t1 = texelFetch(uMasterCurves, ivec2(i1, 4), 0).r;
                return mix(t0, t1, pos - float(i0));
            }
            float sampleMasterVignette(vec2 uv) {
                vec2 p = clamp(uMasterVigSwap != 0 ? uv.yx : uv, vec2(0.0), vec2(1.0));
                vec2 grid = p * vec2(16.0, 12.0);
                highp int x0 = int(grid.x);
                highp int y0 = int(grid.y);
                highp int x1 = min(x0 + 1, 16);
                highp int y1 = min(y0 + 1, 12);
                vec2 f = grid - vec2(float(x0), float(y0));
                float g00 = texelFetch(uMasterCurves, ivec2(y0 * 17 + x0, 5), 0).r;
                float g10 = texelFetch(uMasterCurves, ivec2(y0 * 17 + x1, 5), 0).r;
                float g01 = texelFetch(uMasterCurves, ivec2(y1 * 17 + x0, 5), 0).r;
                float g11 = texelFetch(uMasterCurves, ivec2(y1 * 17 + x1, 5), 0).r;
                return mix(mix(g00, g10, f.x), mix(g01, g11, f.x), f.y);
            }
            vec3 applyMasterVignette(vec3 h) {
                if (uMasterVigRect.z <= 0.0 || uMasterVigRect.w <= 0.0) {
                    return h;
                }
                vec2 fullUv = uMasterVigRect.xy + vTexCoord * uMasterVigRect.zw;
                float gain = sampleMasterVignette(fullUv);
                float y = 0.299280 * h.r + 0.586914 * h.g + 0.114258 * h.b;
                float u = -0.168736 * h.r - 0.331264 * h.g + 0.500000 * h.b;
                float v = 0.500000 * h.r - 0.418688 * h.g - 0.081312 * h.b;
                float oneMinusY = 1.0 - clamp(y, 0.0, 1.0);
                float yOut = oneMinusY > 0.0 ? 1.0 - pow(oneMinusY, gain * gain) : 1.0;
                vec3 rgb = vec3(
                    yOut + 1.40144 * v,
                    yOut - 0.34486 * u - 0.71462 * v,
                    yOut + 1.771484 * u
                );
                return clamp(rgb, 0.0, 1.0);
            }
            vec3 oppoMasterHlg(vec3 color) {
                vec3 bt2020 = DISPLAY_P3_TO_BT2020 * color;
                vec3 code = masterGamma(bt2020);
                vec3 coord = (code * 63.0 + 0.5) / 64.0;
                coord.z = (coord.z + uMasterScene.x) / 3.0;
                vec3 h = mix(masterRow(uMasterLow, coord), masterRow(uMasterHigh, coord), uMasterScene.z);
                return applyMasterVignette(h);
            }
            vec3 oppoMasterHlgToHdrLinear(vec3 h) {
                vec3 light = mix(h * h / 3.0, (exp((h - 0.55991073) * 5.59181631) + 0.28466892) / 12.0,
                                 greaterThan(h, vec3(0.5)));
                float ootfLuma = dot(light, vec3(0.2627, 0.678, 0.0593));
                return light * (ootfLuma > 0.0 ? pow(ootfLuma, 0.2) : 0.0);
            }
            vec3 oppoMasterHlgToSdrLinear(vec3 h, vec3 light) {
                // MasterQuick: tone controls luminance, HLG decoding + OOTF controls color (Display P3).
                const vec3 y = vec3(0.299, 0.587, 0.114);
                float brightness = dot(vec3(masterTone(h.r), masterTone(h.g), masterTone(h.b)), y);
                vec3 reference = mix(12.92 * light, 1.055010719 * pow(max(light, vec3(1e-7)), vec3(1.0 / 2.4)) - 0.055010719,
                                     greaterThanEqual(light, vec3(0.00304128256)));
                vec3 encoded = clamp(brightness * reference / (dot(reference, y) + 1.1920929e-7), 0.0, 1.0);
                // The shared output pass expects linear RGB and performs display encoding once.
                return mix(encoded / 12.92, pow((encoded + 0.055) / 1.055, vec3(2.4)),
                           greaterThan(encoded, vec3(0.04045)));
            }
            vec3 applyEngineTone(vec3 color) {
                vec3 h = oppoMasterHlg(color);
                vec3 light = oppoMasterHlgToHdrLinear(h);
                return uOutputTransform * oppoMasterHlgToSdrLinear(h, light);
            }
        """.trimIndent(),
        nativeHdrGainFunctions = """
            vec3 applyEngineHdrGain(
                vec3 sdrEngineColor,
                vec3 longEngineColor,
                float sceneExposureGain,
                float droMidtoneScale
            ) {
                vec3 hSdr = oppoMasterHlg(sdrEngineColor);
                vec3 sdrLight = oppoMasterHlgToHdrLinear(hSdr);
                vec3 sdrLinear = max(uOutputTransform * oppoMasterHlgToSdrLinear(hSdr, sdrLight), vec3(0.0));

                vec3 hdrLight = sdrLight;
                if (sceneExposureGain > 0.0) {
                    float sdrPeak = max(max(sdrEngineColor.r, sdrEngineColor.g), sdrEngineColor.b);
                    float alignedLongPeak = max(
                        max(longEngineColor.r, longEngineColor.g),
                        longEngineColor.b
                    ) * droMidtoneScale;
                    float droWeight = smoothstep(
                        ${RawHdrReferenceMath.HDR_DRO_HIGHLIGHT_START},
                        ${RawHdrReferenceMath.HDR_DRO_HIGHLIGHT_FULL},
                        sdrPeak
                    );
                    float hdrPeak = mix(sdrPeak, max(sdrPeak, alignedLongPeak), droWeight);
                    if (hdrPeak > sdrPeak) {
                        vec3 hdrEngineColor = sdrPeak > 1e-6
                            ? sdrEngineColor * (hdrPeak / sdrPeak)
                            : longEngineColor * droMidtoneScale;
                        hdrLight = oppoMasterHlgToHdrLinear(oppoMasterHlg(hdrEngineColor));
                    }
                }

                // Match libOPAlgoCamHDRTransformCamera's HLG-to-SDR gainmask kernel:
                // per-channel linear ratio clamped to [1.0, 1000/203], keeping black HDR pixels unboosted.
                vec3 hdrLinear = max(uOutputTransform * (hdrLight * OPPO_HDR_PEAK_RATIO), vec3(0.0));
                vec3 ratio = clamp(hdrLinear / (sdrLinear + vec3(1e-6)), vec3(1.0), vec3(OPPO_HDR_PEAK_RATIO));
                return mix(vec3(1.0), ratio, greaterThan(hdrLinear, vec3(1e-6)));
            }
        """.trimIndent(),
    )
}

internal class OppoMasterToneAlgorithm(quad: RawFullscreenQuad) :
    RawRenderingEngineToneAlgorithm(quad, OppoMasterToneShader.DEFINITION) {
    private val textures = IntArray(3)

    override fun bindEngineResources(program: Int, input: RawEngineColorResources) {
        super.bindEngineResources(program, input)
        val scene = input.oppoScene ?: OppoMasterScene.PREVIEW
        glUniform3f(glGetUniformLocation(program, "uMasterScene"), scene.column.toFloat(), scene.columnMix, scene.rowMix)
        val vig = input.oppoVignetteRect
        if (vig != null) {
            glUniform4f(glGetUniformLocation(program, "uMasterVigRect"), vig.originX, vig.originY, vig.scaleX, vig.scaleY)
            glUniform1i(glGetUniformLocation(program, "uMasterVigSwap"), if (vig.swapAxes) 1 else 0)
        } else {
            glUniform4f(glGetUniformLocation(program, "uMasterVigRect"), 0f, 0f, 0f, 0f)
            glUniform1i(glGetUniformLocation(program, "uMasterVigSwap"), 0)
        }
        try {
            if (textures[0] == 0) upload()
            for (i in textures.indices) {
                glActiveTexture(GL_TEXTURE0 + FIRST_UNIT + i)
                glBindTexture(if (i < 2) GL_TEXTURE_3D else GL_TEXTURE_2D, textures[i])
                glUniform1i(glGetUniformLocation(program, SAMPLERS[i]), FIRST_UNIT + i)
            }
        } finally {
            glActiveTexture(GL_TEXTURE0)
        }
    }

    private fun upload() {
        val limit = IntArray(1)
        glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, limit, 0)
        check(limit[0] >= FIRST_UNIT + textures.size)
        glGetIntegerv(GL_MAX_3D_TEXTURE_SIZE, limit, 0)
        check(limit[0] >= 192)
        glGetIntegerv(GL_MAX_TEXTURE_SIZE, limit, 0)
        check(limit[0] >= 1024)
        glGenTextures(textures.size, textures, 0)
        try {
            check(textures.none { it == 0 })
            val buffer = ByteBuffer.allocateDirect(64 * 64 * 192 * 4).order(ByteOrder.nativeOrder())
            for (i in textures.indices) {
                val volume = i < 2
                val target = if (volume) GL_TEXTURE_3D else GL_TEXTURE_2D
                val filter = if (volume) GL_LINEAR else GL_NEAREST
                val name = if (volume) "scene$i" else "curves"
                val data = MyCameraApplication.instance.assets.open("oppo_master/$name.bin").use { it.readBytes() }
                check(data.size == if (volume) buffer.capacity() else 1024 * 6 * 4)
                buffer.clear()
                buffer.put(data).flip()
                glActiveTexture(GL_TEXTURE0 + FIRST_UNIT + i)
                glBindTexture(target, textures[i])
                glTexParameteri(target, GL_TEXTURE_MIN_FILTER, filter)
                glTexParameteri(target, GL_TEXTURE_MAG_FILTER, filter)
                glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
                glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
                if (volume) {
                    glTexParameteri(target, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE)
                    glTexStorage3D(target, 1, GL_RGB10_A2, 64, 64, 192)
                    glTexSubImage3D(target, 0, 0, 0, 0, 64, 64, 192, GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, buffer)
                } else {
                    glTexStorage2D(target, 1, GL_R32F, 1024, 6)
                    glTexSubImage2D(target, 0, 0, 0, 1024, 6, GL_RED, GL_FLOAT, buffer)
                }
                val error = glGetError()
                check(error == GL_NO_ERROR) { "OPPO Master $name texture upload failed, GL error $error" }
            }
        } catch (failure: Throwable) {
            releaseEngineResources()
            throw failure
        }
    }

    override fun releaseEngineResources() {
        if (textures.any { it != 0 }) glDeleteTextures(textures.size, textures, 0)
        textures.fill(0)
    }

    companion object {
        private const val FIRST_UNIT = 10
        private val SAMPLERS = arrayOf("uMasterLow", "uMasterHigh", "uMasterCurves")
    }
}
