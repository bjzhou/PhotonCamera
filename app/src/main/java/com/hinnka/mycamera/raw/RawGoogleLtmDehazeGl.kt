package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.compute
import com.hinnka.mycamera.lut.cpu
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.utils.PLog

/** Fits and applies a separate Dehaze/DHA curve to each signed-Q12 LTM branch before SLM. */
internal class RawGoogleLtmDehazeGl(private val timing: VideoRenderTiming? = null) {
    data class Result(val ltm0Texture: Int, val ltm1Texture: Int)

    private val output0 = RawGlesTexture()
    private val output1 = RawGlesTexture()
    private val buffers = IntArray(3)
    private var programs: Programs? = null
    private var initializationFailed = false
    private var maxGroupsX = 0
    private var maxGroupsY = 0
    private var maxTextureSize = 0

    /** The result textures are valid until the next render or release on this GL context. */
    fun render(
        ltm0Texture: Int,
        ltm1Texture: Int,
        width: Int,
        height: Int,
        options: RawGoogleLtmDehazeOptions,
    ): Result? {
        if (ltm0Texture == 0 || ltm1Texture == 0 || width <= 0 || height <= 0) return null
        if (!options.dehazeEnabled && !options.dhaEnabled) return Result(ltm0Texture, ltm1Texture)

        if (initializationFailed) return null
        val pipeline = programs ?: initialize()
        if (pipeline == null) {
            initializationFailed = true
            return null
        }
        if (width > maxTextureSize || height > maxTextureSize || width.toLong() * height > Int.MAX_VALUE) {
            report("input grid ${width}x$height exceeds GLES limits")
            return null
        }
        val groupsX = GlesComputeWorkGroup.imageGroupCount(width)
        val groupsY = GlesComputeWorkGroup.imageGroupCount(height)
        if (groupsX > maxGroupsX || groupsY > maxGroupsY) {
            report("dispatch grid ${groupsX}x$groupsY exceeds GLES limits")
            return null
        }
        if (!output0.ensure(width, height, GLES30.GL_RGBA32F) ||
            !output1.ensure(width, height, GLES30.GL_RGBA32F)
        ) return null

        try {
            timing.compute("raw.ltm.dehaze") {
                GLES31.glMemoryBarrier(HANDOFF_BARRIER)
                buffers.forEachIndexed { binding, buffer ->
                    GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, buffer)
                }
                GLES31.glUseProgram(pipeline.clear)
                dispatch(CLEAR_GROUPS)

                GLES31.glUseProgram(pipeline.histogram.id)
                bindInputs(pipeline.histogram, ltm0Texture, ltm1Texture, width, height)
                dispatch(groupsX, groupsY)

                GLES31.glUseProgram(pipeline.cdf)
                dispatch(BRANCH_COUNT, HISTOGRAM_COUNT)

                GLES31.glUseProgram(pipeline.curve)
                GLES31.glUniform2i(pipeline.enabled, if (options.dehazeEnabled) 1 else 0, if (options.dhaEnabled) 1 else 0)
                dispatch(BRANCH_COUNT)

                GLES31.glUseProgram(pipeline.apply.id)
                bindInputs(pipeline.apply, ltm0Texture, ltm1Texture, width, height)
                GLES31.glBindImageTexture(0, output0.id, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
                GLES31.glBindImageTexture(1, output1.id, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
                GLES31.glDispatchCompute(groupsX, groupsY, 1)
                GLES31.glMemoryBarrier(HANDOFF_BARRIER)
            }
        } finally {
            for (unit in 1 downTo 0) {
                GLES31.glBindImageTexture(unit, 0, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA32F)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            }
            for (binding in buffers.indices) GLES31.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, binding, 0)
            GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
        }
        return if (checkGl("compute passes")) Result(output0.id, output1.id) else null
    }

    fun release() {
        programs?.let {
            for (id in intArrayOf(it.clear, it.histogram.id, it.cdf, it.curve, it.apply.id)) {
                GLES31.glDeleteProgram(id)
            }
        }
        programs = null
        initializationFailed = false
        GLES31.glDeleteBuffers(buffers.size, buffers, 0)
        buffers.fill(0)
        output0.release()
        output1.release()
    }

    private fun initialize(): Programs? {
        val limit = IntArray(1)
        GLES30.glGetIntegerv(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, limit, 0)
        if (limit[0] < buffers.size) return unavailable("requires three SSBO binding slots")
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, limit, 0)
        if (limit[0] < 2) return unavailable("requires two compute SSBOs")
        GLES30.glGetIntegerv(GLES31.GL_MAX_IMAGE_UNITS, limit, 0)
        if (limit[0] < BRANCH_COUNT) return unavailable("requires two image units")
        GLES30.glGetIntegerv(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, limit, 0)
        if (limit[0] < BRANCH_COUNT) return unavailable("requires two compute image uniforms")
        val blockLimit = LongArray(1)
        GLES30.glGetInteger64v(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, blockLimit, 0)
        if (blockLimit[0] < BUFFER_SIZES[0]) return unavailable("histogram exceeds SSBO size limit")
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
        maxTextureSize = limit[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0, limit, 0)
        maxGroupsX = limit[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 1, limit, 0)
        maxGroupsY = limit[0]
        if (maxGroupsX < CLEAR_GROUPS || maxGroupsY < HISTOGRAM_COUNT) {
            return unavailable("histogram dispatch exceeds work-group limit")
        }

        return timing.cpu("raw.ltm.dehaze.init") {
            val ids = IntArray(SHADERS.size)
            try {
                for ((index, entry) in SHADERS.withIndex()) {
                    ids[index] = RawGlesProgram.compileCompute(entry.second, "${TAG}_${entry.first}")
                    if (ids[index] == 0) return@cpu unavailable("${entry.first} shader")
                }
                GLES31.glGenBuffers(buffers.size, buffers, 0)
                if (buffers.any { it == 0 }) return@cpu unavailable("cannot allocate buffers")
                for ((binding, buffer) in buffers.withIndex()) {
                    GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffer)
                    GLES31.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, BUFFER_SIZES[binding], null, GLES30.GL_DYNAMIC_COPY)
                }
                GLES31.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, 0)
                if (!checkGl("SSBO allocation")) return@cpu null
                Programs(ids[0], ImagePass(ids[1]), ids[2], ids[3], ImagePass(ids[4])).also { programs = it }
            } finally {
                if (programs == null) {
                    ids.forEach { if (it != 0) GLES31.glDeleteProgram(it) }
                    GLES31.glDeleteBuffers(buffers.size, buffers, 0)
                    buffers.fill(0)
                }
            }
        }
    }

    private fun bindInputs(pass: ImagePass, ltm0: Int, ltm1: Int, width: Int, height: Int) {
        bindInput(0, ltm0, pass.ltm0)
        bindInput(1, ltm1, pass.ltm1)
        GLES31.glUniform2i(pass.size, width, height)
    }

    private fun bindInput(unit: Int, texture: Int, location: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glBindSampler(unit, 0)
        GLES31.glUniform1i(location, unit)
    }

    private fun dispatch(groupsX: Int, groupsY: Int = 1) {
        GLES31.glDispatchCompute(groupsX, groupsY, 1)
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
    }

    private fun unavailable(message: String): Programs? {
        report(message)
        return null
    }

    private fun checkGl(operation: String): Boolean {
        val error = GLES30.glGetError()
        if (error == GLES30.GL_NO_ERROR) return true
        report("$operation failed (GL 0x${error.toString(16)})")
        return false
    }

    private fun report(message: String) {
        PLog.e(
            TAG,
            "$message on ${GLES30.glGetString(GLES30.GL_VENDOR)} " +
                "${GLES30.glGetString(GLES30.GL_RENDERER)} ${GLES30.glGetString(GLES30.GL_VERSION)}",
        )
    }

    private class ImagePass(val id: Int) {
        val ltm0 = GLES31.glGetUniformLocation(id, "uLtm0")
        val ltm1 = GLES31.glGetUniformLocation(id, "uLtm1")
        val size = GLES31.glGetUniformLocation(id, "uSize")
    }

    private class Programs(val clear: Int, val histogram: ImagePass, val cdf: Int, val curve: Int, val apply: ImagePass) {
        val enabled = GLES31.glGetUniformLocation(curve, "uEnabled")
    }

    private companion object {
        const val TAG = "GoogleLtmDehaze"
        const val LANES = GlesComputeWorkGroup.LINEAR_SIZE
        const val TILE = GlesComputeWorkGroup.IMAGE_TILE_SIZE
        const val BRANCH_COUNT = 2
        const val HISTOGRAM_COUNT = 2
        const val SHARDS = 32
        const val HAZE_BINS = 877
        const val HIGHLIGHT_BINS = 5251
        const val CDF_BINS = HAZE_BINS + HIGHLIGHT_BINS
        const val HISTOGRAM_BINS = BRANCH_COUNT * SHARDS * CDF_BINS
        val CLEAR_GROUPS = GlesComputeWorkGroup.linearGroupCount(HISTOGRAM_BINS)
        val BUFFER_SIZES = intArrayOf(
            HISTOGRAM_BINS * Int.SIZE_BYTES,
            BRANCH_COUNT * CDF_BINS * Int.SIZE_BYTES,
            BRANCH_COUNT * HIGHLIGHT_BINS * Float.SIZE_BYTES,
        )
        const val HANDOFF_BARRIER = GLES31.GL_SHADER_STORAGE_BARRIER_BIT or GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
            GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or GLES31.GL_FRAMEBUFFER_BARRIER_BIT

        const val HEADER = """#version 310 es
            precision highp float;
            precision highp int;
        """

        const val INPUTS = """
            uniform highp sampler2D uLtm0;
            uniform highp sampler2D uLtm1;
            uniform ivec2 uSize;
        """

        val CLEAR_SHADER = (HEADER + """
            layout(local_size_x=$LANES) in;
            layout(std430, binding=0) writeonly buffer Histogram { uint bins[]; };

            void main() {
                uint index = gl_GlobalInvocationID.x;
                if (index < uint($HISTOGRAM_BINS)) bins[index] = 0u;
            }
        """).trimIndent()

        val HISTOGRAM_SHADER = (HEADER + INPUTS + """
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(std430, binding=0) buffer Histogram { uint bins[]; };

            void countSample(ivec3 rgb, uint base) {
                // The original zero face-guide value leaves the haze bin unchanged and gives it one vote.
                int haze = clamp(rgb.r + rgb.g + rgb.b, 0, $HAZE_BINS - 1);
                int peak = max(rgb.r, max(rgb.g, rgb.b));
                int minimum = min(rgb.r, min(rgb.g, rgb.b));
                int highlight = clamp(peak + ((peak - minimum) >> 3), 0, $HIGHLIGHT_BINS - 1);
                atomicAdd(bins[base + uint(haze)], 1u);
                atomicAdd(bins[base + uint($HAZE_BINS + highlight)], 1u);
            }

            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(p, uSize))) return;
                uint tile = gl_WorkGroupID.y * gl_NumWorkGroups.x + gl_WorkGroupID.x;
                uint shard = tile % ${SHARDS}u;
                uint base = shard * ${CDF_BINS}u;
                countSample(ivec3(texelFetch(uLtm0, p, 0).rgb), base);
                countSample(ivec3(texelFetch(uLtm1, p, 0).rgb), base + uint($SHARDS * $CDF_BINS));
            }
        """).trimIndent()

        val CDF_SHADER = (HEADER + """
            layout(local_size_x=$LANES) in;
            layout(std430, binding=0) readonly buffer Histogram { uint bins[]; };
            layout(std430, binding=1) buffer Cumulative { uint cumulative[]; };
            shared uint prefix[$LANES];

            void main() {
                int lane = int(gl_LocalInvocationID.x);
                int branch = int(gl_WorkGroupID.x);
                bool highlight = gl_WorkGroupID.y != 0u;
                int offset = highlight ? $HAZE_BINS : 0;
                int count = highlight ? $HIGHLIGHT_BINS : $HAZE_BINS;
                int binsPerLane = (count + $LANES - 1) / $LANES;
                int start = lane * binsPerLane;
                int end = min(start + binsPerLane, count);
                int histBase = branch * $SHARDS * $CDF_BINS + offset;
                int cdfBase = branch * $CDF_BINS + offset;

                uint subtotal = 0u;
                for (int bin = start; bin < end; ++bin) {
                    for (int shard = 0; shard < $SHARDS; ++shard) {
                        subtotal += bins[histBase + shard * $CDF_BINS + bin];
                    }
                    cumulative[cdfBase + bin] = subtotal;
                }
                prefix[lane] = subtotal;
                barrier();
                for (int step = 1; step < $LANES; step *= 2) {
                    uint preceding = lane >= step ? prefix[lane - step] : 0u;
                    barrier();
                    prefix[lane] += preceding;
                    barrier();
                }
                uint preceding = prefix[lane] - subtotal;
                // Each lane reads back only the bins it wrote before the shared scan.
                for (int bin = start; bin < end; ++bin) cumulative[cdfBase + bin] += preceding;
            }
        """).trimIndent()

        val CURVE_SHADER = (HEADER + """
            layout(local_size_x=$LANES) in;
            layout(std430, binding=1) readonly buffer Cumulative { uint cumulative[]; };
            layout(std430, binding=2) writeonly buffer Curve { float gains[]; };
            uniform bvec2 uEnabled;
            shared vec4 thresholds; // t0, t1, quadratic coefficient, linear slope
            shared vec2 shoulder;   // curve value at t1, applied DHA scale
            const float INV_WHITE = 1.0 / 4095.0;

            float interpolateBin(int base, int lower, int upper, float target) {
                float c0 = float(cumulative[base + lower]);
                float c1 = float(cumulative[base + upper]);
                if (c0 == c1) return float(upper);
                return mix(float(lower), float(upper), clamp((target - c0) / (c1 - c0), 0.0, 1.0));
            }

            float hazeBin(int base, float target) {
                // The haze extractor advances past equal CDF entries, including runs of empty bins.
                int low = 0;
                int high = $HAZE_BINS - 1;
                while (low < high) {
                    int mid = (low + high) / 2;
                    if (float(cumulative[base + mid]) > target) high = mid;
                    else low = mid + 1;
                }
                return interpolateBin(base, max(0, low - 1), low, target);
            }

            float highlightBin(int base, float target) {
                // V25 scans down for the first strictly lower CDF value. Bin zero is excluded
                // as a lower bracket, so a percentile wholly inside the darkest bins contributes zero.
                int low = 1;
                int high = $HIGHLIGHT_BINS - 1;
                while (low < high) {
                    int mid = (low + high) / 2;
                    if (float(cumulative[base + mid]) >= target) high = mid;
                    else low = mid + 1;
                }
                return low > 1 ? interpolateBin(base, low - 1, low, target) : 0.0;
            }

            void solve(int base) {
                // Default V25 parameters, with Bento factor 1 and haze strength 1.
                int highlightBase = base + $HAZE_BINS;
                float highlightCount = float(cumulative[highlightBase + $HIGHLIGHT_BINS - 1]);
                const float center = 0.993;
                const float distance = 1.0 - center;
                float radius = min(distance, mix(0.01, 0.05, clamp(distance * 5.0, 0.0, 1.0)));
                float highlightSum = 0.0;
                for (int index = 0; index < 5; ++index) {
                    float percentile = mix(center + radius, center - radius, float(index) * 0.25);
                    highlightSum += highlightBin(highlightBase, percentile * highlightCount) * INV_WHITE;
                }
                float mean = highlightSum * 0.2;
                float automaticScale = mean > 0.0 ? clamp(0.88 / mean, 0.78, 1.7) : 1.7;
                shoulder = vec2(0.0, uEnabled.y ? automaticScale : 1.0);
                thresholds = vec4(0.0, 0.0, 0.0, 1.0);
                if (!uEnabled.x) return;

                float hazeCount = float(cumulative[base + $HAZE_BINS - 1]);
                float hazeSum = 0.0;
                for (int index = 0; index < 20; ++index) {
                    float percentile = 0.001 * mix(0.1, 1.9, float(index) * (1.0 / 19.0));
                    hazeSum += min(hazeBin(base, percentile * hazeCount) * (1.0 / 3.0), 172.0);
                }
                // Thresholds depend on the estimated scale even when the applied DHA scale is 1.
                float haze = (automaticScale * (hazeSum * 0.05)) * 0.98;
                vec2 t = vec2(0.6, 1.2) * haze * INV_WHITE;
                float d = t.y - t.x;
                float whiteDistance = 1.0 - t.y;
                float b = d >= 1.0e-6 ? 1.0 / (d * d + whiteDistance * (d + d)) : 0.0;
                shoulder.x = d * (d * b);
                thresholds = vec4(t, b, (1.0 - shoulder.x) / whiteDistance);
            }

            void main() {
                int branch = int(gl_WorkGroupID.x);
                int lane = int(gl_LocalInvocationID.x);
                if (lane == 0) solve(branch * $CDF_BINS);
                barrier();
                for (int bin = lane; bin < $HIGHLIGHT_BINS; bin += $LANES) {
                    float y = float(bin) * INV_WHITE;
                    float inverseY = 1.0 / max(y, 1.0e-6);
                    // V25's last three entries are a scalar tail with pre-rounded Q12 values
                    // and reciprocals. Preserve those literals at extreme overrange inputs.
                    if (bin == 5248) {
                        y = uintBitsToFloat(0x3fa40a41u);
                        inverseY = uintBitsToFloat(0x3f47c18fu);
                    } else if (bin == 5249) {
                        y = uintBitsToFloat(0x3fa41242u);
                        inverseY = uintBitsToFloat(0x3f47b7d1u);
                    } else if (bin == 5250) {
                        y = uintBitsToFloat(0x3fa41a42u);
                        inverseY = 0.78;
                    }
                    float x = min(y * shoulder.y, 1.0);
                    float distance = max(x - thresholds.x, 0.0);
                    float value = x < thresholds.y
                        ? distance * (thresholds.z * distance)
                        : shoulder.x + (x - thresholds.y) * thresholds.w;
                    gains[branch * $HIGHLIGHT_BINS + bin] = value * inverseY;
                }
            }
        """).trimIndent()

        val APPLY_SHADER = (HEADER + INPUTS + """
            layout(local_size_x=$TILE, local_size_y=$TILE) in;
            layout(std430, binding=2) readonly buffer Curve { float gains[]; };
            layout(rgba32f, binding=0) writeonly uniform highp image2D output0;
            layout(rgba32f, binding=1) writeonly uniform highp image2D output1;

            vec4 applyCurve(vec4 sampleRgb, int branch) {
                ivec3 rgb = ivec3(sampleRgb.rgb);
                int bin = clamp((rgb.r + rgb.g + rgb.b + 1) / 3, 0, $HIGHLIGHT_BINS - 1);
                float gain = gains[branch * $HIGHLIGHT_BINS + bin];
                vec3 value = vec3(rgb) * gain;
                // FCVTAS rounds halfway values away from zero before the signed-16-bit store.
                vec3 whole = trunc(value);
                ivec3 rounded = ivec3(whole + sign(value) * step(vec3(0.5), abs(value - whole)));
                ivec3 q12 = bitfieldExtract(min(rounded, ivec3(4095)), 0, 16);
                return vec4(vec3(q12), sampleRgb.a);
            }

            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                if (any(greaterThanEqual(p, uSize))) return;
                imageStore(output0, p, applyCurve(texelFetch(uLtm0, p, 0), 0));
                imageStore(output1, p, applyCurve(texelFetch(uLtm1, p, 0), 1));
            }
        """).trimIndent()

        val SHADERS = listOf(
            "CLEAR" to CLEAR_SHADER,
            "HISTOGRAM" to HISTOGRAM_SHADER,
            "CDF" to CDF_SHADER,
            "CURVE" to CURVE_SHADER,
            "APPLY" to APPLY_SHADER,
        )
    }
}
