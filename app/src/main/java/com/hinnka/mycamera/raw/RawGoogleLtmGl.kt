package com.hinnka.mycamera.raw

import android.content.Context
import android.graphics.Rect
import android.opengl.GLES30
import android.opengl.GLES31
import android.util.Size
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Shares one GPU gain computation between the viewfinder and the DNG gain-table exporter. */
internal class RawGoogleLtmGl {
    data class Baked(
        val map: DngProfileGainTableMap,
        val textureId: Int,
        val shortGain: Float,
        val hdrRatio: Float,
    )

    private data class Gain(val texture: Int, val width: Int, val height: Int)

    private val inputs = RawGoogleLtmInputsGl()
    private val planner = RawGoogleLtmPlanGl()
    private val fusion = RawGoogleLtmFusionGl()
    private val shadow = RawGoogleLtmShadowGl()
    private val curve = RawGoogleLtmTexture()
    private val gain = RawGoogleLtmTexture()
    private val output = RawGoogleLtmTexture()
    private val override = RawGoogleLtmTexture()
    private var exportTransfer: RawFloatTextureTransfer? = null
    private var gainProgram = 0
    private var applyProgram = 0

    fun exposureOverride(shortGain: Float, ratio: Float): Int {
        val longGain = shortGain * ratio
        if (!shortGain.isFinite() || shortGain <= 0f || !ratio.isFinite() || ratio < 1f ||
            !longGain.isFinite() || !override.ensure(1, 1, GLES30.GL_RGBA32F)
        ) return 0
        val buffer = directFloats(4)
        buffer.put(shortGain).put(ratio).put(longGain).put(0f).position(0)
        upload(override.id, 1, 1, GLES30.GL_RGBA, buffer)
        return if (checkGl("exposure override upload")) override.id else 0
    }

    fun render(
        context: Context,
        profileTexture: Int,
        width: Int,
        height: Int,
        toLinearSrgb: FloatArray,
        exposureTexture: Int,
        baselineGain: Float,
        previewGrid: Size,
    ): Int {
        return try {
            val grid = calculate(
                context, profileTexture, Rect(0, 0, width, height), toLinearSrgb, exposureTexture, baselineGain,
                previewGrid,
            ) ?: return 0
            if (applyProgram == 0) applyProgram = RawGlesProgram.compileCompute(APPLY_SHADER, "GOOGLE_LTM_APPLY")
            if (applyProgram == 0 || !output.ensure(width, height, GLES30.GL_RGBA16F)) return 0
            GLES31.glUseProgram(applyProgram)
            bind(applyProgram, "uSource", 0, profileTexture)
            bind(applyProgram, "uGain", 1, grid.texture)
            GLES31.glUniform2i(uniform(applyProgram, "uSize"), width, height)
            dispatch(output.id, GLES30.GL_RGBA16F, width, height)
            if (checkGl("preview apply")) output.id else 0
        } catch (error: RuntimeException) {
            PLog.e("RawGoogleLtmGl", "Google LTM preview failed", error)
            0
        }
    }

    fun bake(
        context: Context,
        sourceTexture: Int,
        bounds: Rect,
        toLinearSrgb: FloatArray,
        exposureTexture: Int,
        baselineGain: Float,
        samplingArea: PhotonPgtmSamplingArea,
    ): Baked? {
        val grid = calculate(context, sourceTexture, bounds, toLinearSrgb, exposureTexture, baselineGain)
            ?: return null
        val transfer = exportTransfer ?: RawFloatTextureTransfer().also { exportTransfer = it }
        var shortGain = 0f
        var ratio = 0f
        var values: FloatArray? = null
        // Only the completed DNG tags cross to the CPU. Their texture is also handed off to the renderer.
        transfer.read(grid.texture, grid.width, grid.height, label = "Google LTM PGTM", writable = false) { bytes ->
            val floats = bytes.asFloatBuffer()
            if (floats[3] != 1f) return@read
            shortGain = floats[1]
            ratio = floats[2]
            values = FloatArray(grid.width * grid.height) { index -> floats[index * 4] }
        }
        val spacingH = samplingArea.extentH / grid.width
        val spacingV = samplingArea.extentV / grid.height
        val map = DngProfileGainTableMap(
            mapPointsV = grid.height, mapPointsH = grid.width,
            mapSpacingV = spacingV, mapSpacingH = spacingH,
            mapOriginV = samplingArea.originV + spacingV * 0.5,
            mapOriginH = samplingArea.originH + spacingH * 0.5,
            mapPointsN = 1, mapInputWeights = floatArrayOf(0f, 1f, 0f, 0f, 0f),
            gamma = 1f, gains = values ?: return null,
        )
        if (!map.isValid) return null
        return Baked(map, gain.detach(), shortGain, ratio)
    }

    private fun calculate(
        context: Context,
        source: Int,
        bounds: Rect,
        matrix: FloatArray,
        exposure: Int,
        baselineGain: Float,
        previewGrid: Size? = null,
    ): Gain? {
        if (source == 0 || exposure == 0 || bounds.isEmpty || !baselineGain.isFinite() || baselineGain <= 0f ||
            matrix.size != 9 || !matrix.all(Float::isFinite)
        ) return null
        if (gainProgram == 0) gainProgram = RawGlesProgram.compileCompute(GAIN_SHADER, "GOOGLE_LTM_GAIN")
        if (gainProgram == 0 || !ensureOutputCurve()) return null
        val input = inputs.prepare(source, bounds, matrix, exposure, previewGrid) ?: return null
        val plan = planner.prepare(context, exposure) ?: return null
        val fused = fusion.render(input.shortTexture, input.width, input.height, plan.curves, plan.parameters)
        if (fused == 0) return null
        val matchBuffer = shadow.solve(
            input.ltm0Texture, input.shortLinearTexture, fused, exposure, input.width, input.height,
        )
        if (matchBuffer == 0 || !gain.ensure(input.width, input.height, GLES30.GL_RGBA32F)) return null

        GLES31.glUseProgram(gainProgram)
        bind(gainProgram, "uSourceLuma", 0, input.sourceLumaTexture)
        bind(gainProgram, "uLtm0", 1, input.ltm0Texture)
        bind(gainProgram, "uShort", 2, input.shortLinearTexture)
        bind(gainProgram, "uLtm1", 3, fused)
        bind(gainProgram, "uOutputCurve", 4, curve.id)
        bind(gainProgram, "uExposure", 5, exposure)
        GLES31.glUniform2i(uniform(gainProgram, "uSize"), input.width, input.height)
        GLES31.glUniform1i(uniform(gainProgram, "uCurveLast"), MgcOutputCurve.samples().lastIndex)
        GLES31.glUniform1f(uniform(gainProgram, "uBaselineGain"), baselineGain)
        GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, matchBuffer)
        try {
            dispatch(gain.id, GLES30.GL_RGBA32F, input.width, input.height)
        } finally {
            GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, 0)
        }
        if (!checkGl("gain grid")) return null
        return Gain(gain.id, input.width, input.height)
    }

    private fun ensureOutputCurve(): Boolean {
        if (curve.id != 0) return true
        val samples = MgcOutputCurve.samples()
        val height = (samples.size + CURVE_WIDTH - 1) / CURVE_WIDTH
        if (!curve.ensure(CURVE_WIDTH, height, GLES30.GL_R32F)) return false
        val buffer = directFloats(CURVE_WIDTH * height)
        buffer.put(samples).position(0)
        upload(curve.id, CURVE_WIDTH, height, GLES30.GL_RED, buffer)
        if (checkGl("inverse ACR3 upload")) return true
        curve.release()
        return false
    }

    fun release() {
        inputs.release()
        planner.release()
        fusion.release()
        shadow.release()
        exportTransfer?.release()
        exportTransfer = null
        curve.release()
        gain.release()
        output.release()
        override.release()
        if (gainProgram != 0) GLES31.glDeleteProgram(gainProgram)
        if (applyProgram != 0) GLES31.glDeleteProgram(applyProgram)
        gainProgram = 0
        applyProgram = 0
    }

    private companion object {
        const val TILE = GlesComputeWorkGroup.IMAGE_TILE_SIZE
        const val CURVE_WIDTH = 1024

        val GAIN_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(rgba32f, binding=0) writeonly uniform highp image2D uOutput;
            layout(std430, binding=0) readonly buffer ShadowMatch { vec4 parameters; };
            uniform highp sampler2D uSourceLuma;
            uniform highp sampler2D uLtm0;
            uniform highp sampler2D uShort;
            uniform highp sampler2D uLtm1;
            uniform highp sampler2D uOutputCurve;
            uniform highp sampler2D uExposure;
            uniform ivec2 uSize;
            uniform int uCurveLast;
            uniform float uBaselineGain;
            ${RawGoogleLtmExposureShader.GLSL}

            float curve(int index) {
                return texelFetch(uOutputCurve, ivec2(index % $CURVE_WIDTH, index / $CURVE_WIDTH), 0).r;
            }

            float maxRgb(vec3 value) {
                return max(value.r, max(value.g, value.b));
            }

            vec3 shadowMatchedRgb(ivec2 p, vec4 match) {
                // Geometrically blend the tone-mapped images and anchor their highlights to the short image.
                const float epsilon = 1e-7;
                vec3 ltm0 = clamp(texelFetch(uLtm0, p, 0).rgb * 0.000244200259, 0.0, 1.0);
                vec3 ltm1 = clamp(texelFetch(uLtm1, p, 0).rgb * 0.000244200259, 0.0, 1.0);
                vec3 a = ltm0 + epsilon;
                vec3 blended = clamp(a * pow((ltm1 + epsilon) / a, vec3(match.x)),
                    epsilon, 1.0 + epsilon) - epsilon;
                float peak = maxRgb(blended);
                vec3 processed = blended * match.z;
                if (match.y * match.z >= 1.0) {
                    float shoulder = 1.0 - peak;
                    float rolloff = 1.0 + (match.y - 1.0) * shoulder * shoulder;
                    float gain = (epsilon + peak * match.z * rolloff) / (peak + epsilon);
                    processed = clamp(blended * gain, 0.0, 1.0);
                }
                vec3 shortRgb = texelFetch(uShort, p, 0).rgb * 0.0000610500647;
                float weight = clamp(4.0 * maxRgb(shortRgb) - 1.0, 0.0, 1.0);
                vec3 anchored = mix(processed, max(processed, shortRgb), weight);
                // Preserve the Q12 RGB quantization before computing the inverse-ACR3 luminance.
                return floor(clamp(anchored, 0.0, 1.0) * 4095.0 + 0.5) / 4095.0;
            }

            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(p, uSize))) return;
                vec4 match = parameters;
                bool hasMatch = match.w == 1.0;
                bool valid = hasMatch || match.w == 2.0;
                float sourceLuma = texelFetch(uSourceLuma, p, 0).r;
                float gain = 1.0;
                if (valid && sourceLuma > 0.0) {
                    vec3 target = hasMatch ? shadowMatchedRgb(p, match) : vec3(0.0);
                    vec3 weights = vec3(0.2126, 0.7152, 0.0722);
                    float index = clamp(dot(target, weights), 0.0, 1.0) * float(uCurveLast);
                    int lower = min(int(index), uCurveLast - 1);
                    float y0 = curve(lower);
                    float y = y0 + (curve(lower + 1) - y0) * (index - float(lower));
                    gain = clamp(y / sourceLuma / uBaselineGain, 1.0 / 4096.0, 4096.0);
                }
                vec4 packedGain = vec4(gain, 0.0, 0.0, valid ? 1.0 : 0.0);
                if (all(equal(p, ivec2(0))) && valid) {
                    vec4 ae = texelFetch(uExposure, ivec2(0), 0);
                    packedGain.gb = vec2(ae.r, ltmExposureRatio(ae.rb));
                }
                imageStore(uOutput, p, packedGain);
            }
        """.trimIndent()

        val APPLY_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(rgba16f, binding=0) writeonly uniform highp image2D uOutput;
            uniform highp sampler2D uSource;
            uniform highp sampler2D uGain;
            uniform ivec2 uSize;
            ${DngProfileGainTableRenderShader.LOOKUP_GLSL}
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(p, uSize))) return;
                ivec2 gainSize = textureSize(uGain, 0);
                vec2 spacing = 1.0 / vec2(gainSize);
                vec2 uv = (vec2(p) + 0.5) / vec2(uSize);
                float gain = sampleProfileGainTable(uGain, ivec3(gainSize, 1), vec4(spacing * 0.5, spacing), uv, 0.0);
                vec4 source = texelFetch(uSource, p, 0);
                imageStore(uOutput, p, vec4(source.rgb * gain, source.a));
            }
        """.trimIndent()
    }
}

internal object RawGoogleLtmExposureShader {
    // Equality belongs to the original gains. A rounded reciprocal and multiply can make
    // even identical positive gains divide to one ULP below 1 on a GPU.
    val GLSL = """
        float ltmExposureRatio(vec2 gains) {
            if (!(gains.x > 0.0 && gains.y >= gains.x) || any(isinf(gains))) return 0.0;
            if (gains.x == gains.y) return 1.0;
            float ratio = gains.y / gains.x;
            if (!(ratio > 0.0) || isinf(ratio)) return 0.0;
            return max(ratio, 1.0);
        }
    """.trimIndent()
}

internal class RawGoogleLtmTexture {
    var id = 0
        private set
    private var width = 0
    private var height = 0
    private var format = 0

    fun ensure(width: Int, height: Int, format: Int): Boolean {
        if (id != 0 && this.width == width && this.height == height && this.format == format) return true
        release()
        val name = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, name, 0)
        if (width > name[0] || height > name[0]) return false
        GLES30.glGenTextures(1, name, 0)
        id = name[0]
        if (id == 0) return false
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (!checkGl("texture allocation")) {
            release()
            return false
        }
        this.width = width
        this.height = height
        this.format = format
        return true
    }

    fun detach(): Int = id.also { id = 0 }

    fun release() {
        if (id != 0) GLES30.glDeleteTextures(1, intArrayOf(detach()), 0)
    }
}

internal fun directFloats(count: Int) = ByteBuffer.allocateDirect(count * Float.SIZE_BYTES)
    .order(ByteOrder.nativeOrder()).asFloatBuffer()

internal fun uniform(program: Int, name: String) = GLES31.glGetUniformLocation(program, name)

internal fun bind(program: Int, name: String, unit: Int, texture: Int) {
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    GLES30.glBindSampler(unit, 0)
    GLES31.glUniform1i(uniform(program, name), unit)
}

private fun dispatch(texture: Int, format: Int, width: Int, height: Int) {
    GLES31.glBindImageTexture(0, texture, 0, false, 0, GLES31.GL_WRITE_ONLY, format)
    GLES31.glDispatchCompute(
        GlesComputeWorkGroup.imageGroupCount(width), GlesComputeWorkGroup.imageGroupCount(height), 1,
    )
    GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
        GLES31.GL_FRAMEBUFFER_BARRIER_BIT)
    GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, format)
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
}

internal fun upload(texture: Int, width: Int, height: Int, format: Int, values: java.nio.FloatBuffer) {
    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    GLES30.glBindBuffer(GLES30.GL_PIXEL_UNPACK_BUFFER, 0)
    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
    GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
    GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_PIXELS, 0)
    GLES30.glPixelStorei(GLES30.GL_UNPACK_SKIP_ROWS, 0)
    GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, width, height, format, GLES30.GL_FLOAT, values)
}

internal fun checkGl(stage: String): Boolean {
    val error = GLES30.glGetError()
    if (error == GLES30.GL_NO_ERROR) return true
    PLog.e("RawGoogleLtmGl", "Google LTM $stage failed, GL error 0x${error.toString(16)}")
    return false
}
