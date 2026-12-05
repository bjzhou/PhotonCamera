package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog

/** Matches the fused image to the long-exposure shadow level on the LTM grid. */
internal class RawGoogleLtmShadowGl {
    private var lookup: Program? = null
    private var mask: Program? = null
    private var boost: Program? = null
    private var accumulate: Program? = null
    private var solve: Program? = null
    private var apply: Program? = null
    private var initializationFailed = false
    private var maxStorageBytes = 0L
    private var maxTextureSize = 0
    private var maxGroupsX = 0
    private var maxGroupsY = 0
    private val buffers = IntArray(3)
    private var partialCapacity = 0
    private var texture = 0
    private var textureWidth = 0
    private var textureHeight = 0

    /**
     * LTM0 and LTM1 contain signed Q12 RGB codes. Short contains unsigned Q14 RGB codes and
     * the maximum code in alpha. Exposure has the short and long gains in R and B.
     * Output is normalized Q12 RGB with alpha zero if the exposure or match is invalid.
     */
    fun render(
        ltm0Texture: Int,
        shortLinearTexture: Int,
        ltm1Texture: Int,
        exposureTexture: Int,
        width: Int,
        height: Int,
    ): Int {
        if (ltm0Texture == 0 || shortLinearTexture == 0 || ltm1Texture == 0 ||
            exposureTexture == 0 || width <= 0 || height <= 0 || !initialize()
        ) return 0

        val pixelCount = width.toLong() * height
        if (width > maxTextureSize || height > maxTextureSize || pixelCount > Int.MAX_VALUE) {
            PLog.e(TAG, "Google LTM shadow grid ${width}x$height exceeds GLES storage limits")
            return 0
        }
        val pixels = pixelCount.toInt()
        val pixelsPerGroup = LANES * PIXELS_PER_LANE
        val partials = ((pixelCount + pixelsPerGroup - 1) / pixelsPerGroup).toInt()
        if (partials.toLong() * VEC4_BYTES > minOf(maxStorageBytes, Int.MAX_VALUE.toLong())) {
            PLog.e(TAG, "Google LTM shadow grid ${width}x$height exceeds GLES storage limits")
            return 0
        }
        val imageGroupsX = GlesComputeWorkGroup.imageGroupCount(width)
        val imageGroupsY = GlesComputeWorkGroup.imageGroupCount(height)
        if (maxOf(partials, imageGroupsX) > maxGroupsX || imageGroupsY > maxGroupsY) {
            PLog.e(TAG, "Google LTM shadow grid ${width}x$height exceeds GLES dispatch limits")
            return 0
        }
        if (!ensureStorage(width, height, partials)) return 0

        // Every pass overwrites its output. The SSBO barrier also orders prior-frame readers
        // against the reused buffers. The input textures were produced by compute shaders.
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT,
        )
        buffers.forEachIndexed { binding, buffer ->
            GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, buffer)
        }
        val tables = checkNotNull(lookup)
        GLES31.glUseProgram(tables.id)
        bindTexture(3, exposureTexture, tables.exposure)
        dispatch(GlesComputeWorkGroup.linearGroupCount(Q14_CODES))

        val first = checkNotNull(mask)
        GLES31.glUseProgram(first.id)
        bindTexture(1, shortLinearTexture, first.short)
        GLES31.glUniform2i(first.size, width, height)
        dispatch(partials)

        val maskBoost = checkNotNull(boost)
        GLES31.glUseProgram(maskBoost.id)
        GLES31.glUniform1i(maskBoost.pixels, pixels)
        GLES31.glUniform1i(maskBoost.partials, partials)
        dispatch(1)

        val weighted = checkNotNull(accumulate)
        GLES31.glUseProgram(weighted.id)
        bindTexture(0, ltm0Texture, weighted.ltm0)
        GLES31.glUniform1i(weighted.short, 1)
        bindTexture(2, ltm1Texture, weighted.ltm1)
        GLES31.glUniform2i(weighted.size, width, height)
        dispatch(partials)

        val match = checkNotNull(solve)
        GLES31.glUseProgram(match.id)
        GLES31.glUniform1i(match.partials, partials)
        dispatch(1)

        val output = checkNotNull(apply)
        GLES31.glUseProgram(output.id)
        GLES31.glUniform1i(output.ltm0, 0)
        GLES31.glUniform1i(output.short, 1)
        GLES31.glUniform1i(output.ltm1, 2)
        GLES31.glUniform2i(output.size, width, height)
        GLES31.glBindImageTexture(0, texture, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
        GLES31.glDispatchCompute(imageGroupsX, imageGroupsY, 1)
        GLES31.glMemoryBarrier(
            GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                GLES31.GL_FRAMEBUFFER_BARRIER_BIT,
        )
        GLES31.glBindImageTexture(0, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
        for (unit in 3 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        for (binding in buffers.indices) {
            GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, 0)
        }
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        return if (checkGl("dispatch")) texture else 0
    }

    fun release() {
        lookup?.let { GLES31.glDeleteProgram(it.id) }
        mask?.let { GLES31.glDeleteProgram(it.id) }
        boost?.let { GLES31.glDeleteProgram(it.id) }
        accumulate?.let { GLES31.glDeleteProgram(it.id) }
        solve?.let { GLES31.glDeleteProgram(it.id) }
        apply?.let { GLES31.glDeleteProgram(it.id) }
        lookup = null
        mask = null
        boost = null
        accumulate = null
        solve = null
        apply = null
        GLES31.glDeleteBuffers(buffers.size, buffers, 0)
        buffers.fill(0)
        deleteTexture()
        partialCapacity = 0
        initializationFailed = false
    }

    private fun initialize(): Boolean {
        if (apply != null) return true
        if (initializationFailed) return false

        val limit = IntArray(1)
        GLES31.glGetIntegerv(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, limit, 0)
        if (limit[0] < buffers.size) return disable("requires three SSBO binding slots")
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, limit, 0)
        if (limit[0] < buffers.size) return disable("requires three compute SSBOs")
        val storageLimit = LongArray(1)
        GLES30.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, storageLimit, 0)
        maxStorageBytes = storageLimit[0]
        if (maxStorageBytes < Q14_CODES * VEC4_BYTES) return disable("lookup table exceeds SSBO limit")
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, limit, 0)
        if (limit[0] < 1) return disable("requires one compute image binding")
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
        maxTextureSize = limit[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0, limit, 0)
        maxGroupsX = limit[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 1, limit, 0)
        maxGroupsY = limit[0]

        lookup = compile(LOOKUP_SHADER, "GoogleLtmShadowLookup") ?: return disable("lookup shader")
        mask = compile(MASK_SHADER, "GoogleLtmShadowMask") ?: return disable("mask shader")
        boost = compile(BOOST_SHADER, "GoogleLtmShadowBoost") ?: return disable("boost shader")
        accumulate = compile(ACCUMULATE_SHADER, "GoogleLtmShadowAccumulate")
            ?: return disable("weighted accumulation shader")
        solve = compile(SOLVE_SHADER, "GoogleLtmShadowSolve") ?: return disable("solve shader")
        apply = compile(APPLY_SHADER, "GoogleLtmShadowApply") ?: return disable("apply shader")
        GLES31.glGenBuffers(buffers.size, buffers, 0)
        if (buffers.any { it == 0 }) return disable("cannot create shadow buffers")
        allocateBuffer(0, Q14_CODES * VEC4_BYTES)
        allocateBuffer(2, VEC4_BYTES)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        return checkGl("initialization") || disable("cannot initialize shadow resources")
    }

    private fun ensureStorage(width: Int, height: Int, partials: Int): Boolean {
        if (partials <= partialCapacity && width == textureWidth && height == textureHeight) return true

        if (partials > partialCapacity) allocateBuffer(1, partials * VEC4_BYTES)
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        if (width != textureWidth || height != textureHeight) {
            deleteTexture()
            val name = IntArray(1)
            GLES30.glGenTextures(1, name, 0)
            texture = name[0]
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA32F, width, height)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        if (!checkGl("RGBA32F output and SSBO allocation") || texture == 0) {
            deleteTexture()
            return false
        }
        partialCapacity = maxOf(partialCapacity, partials)
        textureWidth = width
        textureHeight = height
        return true
    }

    private fun allocateBuffer(binding: Int, bytes: Int) {
        GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffers[binding])
        GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, bytes, null, GLES30.GL_DYNAMIC_COPY)
    }

    private fun deleteTexture() {
        if (texture != 0) GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        texture = 0
        textureWidth = 0
        textureHeight = 0
    }

    private fun disable(message: String): Boolean {
        PLog.e(TAG, "Cannot initialize Google LTM shadow matching ($message) on ${driver()}")
        release()
        initializationFailed = true
        return false
    }

    private fun checkGl(operation: String): Boolean {
        val error = GLES30.glGetError()
        if (error == GLES30.GL_NO_ERROR) return true
        PLog.e(TAG, "Google LTM shadow $operation failed (GL $error) on ${driver()}")
        return false
    }

    private fun driver() =
        "${GLES30.glGetString(GLES30.GL_VENDOR)} ${GLES30.glGetString(GLES30.GL_RENDERER)} " +
            GLES30.glGetString(GLES30.GL_VERSION)

    private fun compile(source: String, name: String): Program? =
        RawGlesProgram.compileCompute(source, name).takeIf { it != 0 }?.let(::Program)

    private fun dispatch(groups: Int) {
        GLES31.glDispatchCompute(groups, 1, 1)
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun bindTexture(unit: Int, texture: Int, location: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glBindSampler(unit, 0)
        GLES31.glUniform1i(location, unit)
    }

    private class Program(val id: Int) {
        val ltm0 = GLES31.glGetUniformLocation(id, "uLtm0")
        val short = GLES31.glGetUniformLocation(id, "uShort")
        val ltm1 = GLES31.glGetUniformLocation(id, "uLtm1")
        val exposure = GLES31.glGetUniformLocation(id, "uExposure")
        val size = GLES31.glGetUniformLocation(id, "uSize")
        val pixels = GLES31.glGetUniformLocation(id, "uPixels")
        val partials = GLES31.glGetUniformLocation(id, "uPartials")
    }

    private companion object {
        const val TAG = "RawGoogleLtmShadowGl"
        const val LANES = GlesComputeWorkGroup.LINEAR_SIZE
        const val TILE = GlesComputeWorkGroup.IMAGE_TILE_SIZE
        const val PIXELS_PER_LANE = 4
        const val VEC4_BYTES = 4 * Float.SIZE_BYTES
        const val Q14_CODES = 16385
        const val LINEAR_HEADER = """#version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=$LANES) in;
        """
        const val REDUCE_WORK_GROUP = """
            shared vec4 scratch[$LANES];
            vec4 reduceWorkGroup(vec4 value) {
                uint lane = gl_LocalInvocationIndex;
                scratch[lane] = value;
                barrier();
                for (uint d = ${LANES}u / 2u; d > 0u; d >>= 1u) {
                    if (lane < d) scratch[lane] += scratch[lane + d];
                    barrier();
                }
                return scratch[0];
            }
        """
        const val REDUCE_PARTIALS = """
            uniform int uPartials;
            vec4 sumPartials() {
                vec4 sum = vec4(0.0);
                for (uint i = gl_LocalInvocationIndex; i < uint(uPartials); i += ${LANES}u) {
                    sum += partials[i];
                }
                return reduceWorkGroup(sum);
            }
        """
        const val MAX_RGB = """
            float maxRgb(vec3 value) {
                return max(value.r, max(value.g, value.b));
            }
        """

        // The Q14 target depends on the current AE ratio. Both Q12 branches use the same gamma.
        // Evaluating these functions over their code domains bounds scratch size for capture grids.
        val LOOKUP_SHADER = (LINEAR_HEADER + """
            layout(std430, binding=0) writeonly buffer Lookup { vec4 terms[]; };
            layout(std430, binding=2) writeonly buffer Parameters { vec4 parameters; };
            uniform highp sampler2D uExposure;
            ${RawGoogleLtmExposureShader.GLSL}

            void main() {
                uint code = gl_GlobalInvocationID.x;
                if (code >= ${Q14_CODES}u) return;
                vec2 gains = texelFetch(uExposure, ivec2(0), 0).rb;
                float ratio = ltmExposureRatio(gains);
                bool valid = ratio > 0.0;
                if (code == 0u) parameters = vec4(0.0, 0.0, 0.0, valid ? 1.0 : 0.0);
                if (!valid) return;

                float target = max(float(code) * ratio * 0.0000610500647, 0.0);
                float maskTarget = clamp(target, 0.01, 1.0);
                float encoded = pow(maskTarget, 0.35);
                float triangle = min((1.0 - abs(encoded + encoded - 1.0)) * 1.25, 1.0);
                float smoothMask = triangle * triangle * (3.0 - triangle - triangle);
                float weight = clamp(pow(smoothMask, 2.85700011), 0.0, 1.0);
                float gamma = code <= 4095u
                    ? pow(clamp(float(code) * 0.000244200259, 0.0, 1.0), 0.454545438)
                    : 0.0;
                terms[code] = vec4(pow(target, 0.454545438), maskTarget, weight, gamma);
            }
        """).trimIndent()

        val MASK_SHADER = (LINEAR_HEADER + """
            $REDUCE_WORK_GROUP
            layout(std430, binding=0) readonly buffer Lookup { vec4 terms[]; };
            layout(std430, binding=1) writeonly buffer Partials { vec4 partials[]; };
            layout(std430, binding=2) readonly buffer Parameters { vec4 parameters; };
            uniform highp sampler2D uShort;
            uniform ivec2 uSize;

            void main() {
                uint group = gl_WorkGroupID.x;
                uint base = group * (${LANES}u * ${PIXELS_PER_LANE}u) + gl_LocalInvocationIndex;
                uint count = uint(uSize.x * uSize.y);
                vec4 sum = vec4(0.0);
                if (parameters.w == 1.0) {
                    for (uint step = 0u; step < ${PIXELS_PER_LANE}u; ++step) {
                        uint i = base + step * ${LANES}u;
                        if (i >= count) break;
                        ivec2 p = ivec2(int(i % uint(uSize.x)), int(i / uint(uSize.x)));
                        uint code = uint(clamp(texelFetch(uShort, p, 0).a, 0.0, float($Q14_CODES - 1)));
                        vec4 target = terms[code];
                        sum += vec4(target.yz, code > 0u ? 1.0 : 0.0, 0.0);
                    }
                    sum.w = 1.0;
                }
                vec4 total = reduceWorkGroup(sum);
                if (gl_LocalInvocationIndex == 0u) partials[group] = total;
            }
        """).trimIndent()

        val BOOST_SHADER = (LINEAR_HEADER + """
            $REDUCE_WORK_GROUP
            layout(std430, binding=1) readonly buffer Partials { vec4 partials[]; };
            layout(std430, binding=2) writeonly buffer Parameters { vec4 parameters; };
            $REDUCE_PARTIALS
            uniform int uPixels;

            void main() {
                vec4 total = sumPartials();
                if (gl_LocalInvocationIndex != 0u) return;
                float inverseArea = 1.0 / float(uPixels);
                float bright = clamp((total.x * inverseArea - 0.7) / 0.3, 0.0, 1.0);
                float brightSquared = bright * bright;
                float boost = total.y * inverseArea * brightSquared * brightSquared * 49806.5977;
                float status = total.w == 0.0 ? 0.0 : (total.z > 0.0 ? 1.0 : 2.0);
                parameters = vec4(floor(boost + 0.5), 0.0, 0.0, status);
            }
        """).trimIndent()

        val ACCUMULATE_SHADER = (LINEAR_HEADER + """
            $REDUCE_WORK_GROUP
            $MAX_RGB
            layout(std430, binding=0) readonly buffer Lookup { vec4 terms[]; };
            layout(std430, binding=1) writeonly buffer Partials { vec4 partials[]; };
            layout(std430, binding=2) readonly buffer Parameters { vec4 parameters; };
            uniform highp sampler2D uLtm0;
            uniform highp sampler2D uShort;
            uniform highp sampler2D uLtm1;
            uniform ivec2 uSize;

            void main() {
                vec4 matchSetup = parameters;
                uint group = gl_WorkGroupID.x;
                uint base = group * (${LANES}u * ${PIXELS_PER_LANE}u) + gl_LocalInvocationIndex;
                uint count = uint(uSize.x * uSize.y);
                vec4 sum = vec4(0.0);
                if (matchSetup.w == 1.0) {
                    for (uint step = 0u; step < ${PIXELS_PER_LANE}u; ++step) {
                        uint i = base + step * ${LANES}u;
                        if (i >= count) break;
                        ivec2 p = ivec2(int(i % uint(uSize.x)), int(i / uint(uSize.x)));
                        uint shortCode = uint(clamp(texelFetch(uShort, p, 0).a, 0.0, float($Q14_CODES - 1)));
                        uint ltm0 = uint(clamp(maxRgb(texelFetch(uLtm0, p, 0).rgb), 0.0, 4095.0));
                        uint ltm1 = uint(clamp(maxRgb(texelFetch(uLtm1, p, 0).rgb), 0.0, 4095.0));
                        vec4 target = terms[shortCode];
                        float maskCode = floor(target.z * 65535.0 + 0.5);
                        float weight = min(maskCode + matchSetup.x, 65535.0) * 0.0000152590219 + 1e-6;
                        vec3 encoded = vec3(target.x, terms[ltm0].w, terms[ltm1].w);
                        sum += vec4(encoded * weight, weight);
                    }
                }
                vec4 total = reduceWorkGroup(sum);
                if (gl_LocalInvocationIndex == 0u) partials[group] = total;
            }
        """).trimIndent()

        val SOLVE_SHADER = (LINEAR_HEADER + """
            $REDUCE_WORK_GROUP
            layout(std430, binding=1) readonly buffer Partials { vec4 partials[]; };
            layout(std430, binding=2) buffer Parameters { vec4 parameters; };
            $REDUCE_PARTIALS

            void main() {
                float status = parameters.w;
                vec4 total = sumPartials();
                if (gl_LocalInvocationIndex != 0u || status != 1.0) return;
                vec3 level = pow(total.xyz / total.w, vec3(2.2));
                vec3 coordinate = (log2(level + 0.0001) + 13.2877121) * 0.0752566829;
                float spread = max(coordinate.z - coordinate.y, 0.0);
                float interpolant = min((max(coordinate.x - coordinate.y, 0.0) + 1e-6) /
                    (spread + 1e-6), 1.0);
                if (spread < 0.03) {
                    float collapse = clamp((0.03 - spread) * 50.0, 0.0, 1.0);
                    interpolant = collapse + (1.0 - collapse) * interpolant;
                }
                float blended = coordinate.z * interpolant + coordinate.y * (1.0 - interpolant);
                float matched = exp2(blended * 13.2878561 - 13.2877121) - 0.0001;
                float furtherGain = level.x / matched;
                if (!(matched > 0.0) || !(furtherGain > 0.0) || isinf(furtherGain)) {
                    parameters = vec4(0.0);
                    return;
                }
                float rolloff = 1.0;
                float digital = furtherGain;
                if (furtherGain > 1.0 && furtherGain <= 1.25) {
                    rolloff = furtherGain;
                    digital = 1.0;
                } else if (furtherGain > 1.25) {
                    float x = clamp(2.0 * (furtherGain - 1.25), 0.0, 1.0);
                    rolloff = min(1.25 + 0.5 * x - 0.25 * x * x, 1.5);
                    digital = furtherGain / rolloff;
                }
                parameters = vec4(interpolant, rolloff, digital, 1.0);
            }
        """).trimIndent()

        val APPLY_SHADER = """
            #version 310 es
            precision highp float;
            precision highp int;
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(rgba32f, binding=0) writeonly uniform highp image2D uOutput;
            layout(std430, binding=2) readonly buffer Parameters { vec4 parameters; };
            uniform highp sampler2D uLtm0;
            uniform highp sampler2D uShort;
            uniform highp sampler2D uLtm1;
            uniform ivec2 uSize;
            $MAX_RGB

            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(p, uSize))) return;
                vec4 match = parameters;
                if (match.w != 1.0) {
                    imageStore(uOutput, p, vec4(0.0, 0.0, 0.0, match.w == 2.0 ? 1.0 : 0.0));
                    return;
                }

                // ApplySlm in the active no-Bento finish mode geometrically blends the two
                // tone-mapped images, then uses the short RGB reference to protect highlights.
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
                vec3 q12 = floor(clamp(anchored, 0.0, 1.0) * 4095.0 + 0.5) / 4095.0;
                imageStore(uOutput, p, vec4(q12, 1.0));
            }
        """.trimIndent()
    }
}
