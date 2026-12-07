package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.lut.VideoRenderTiming
import com.hinnka.mycamera.lut.compute
import com.hinnka.mycamera.lut.cpu
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import kotlin.math.ceil
import kotlin.math.log2

/** Exposure-fusion pyramid for the MGC RAW4x short-exposure input. */
internal class RawGoogleLtmFusionGl(private val timing: VideoRenderTiming? = null) {
    private data class Size(val width: Int, val height: Int) {
        fun half() = Size((width + 1) / 2, (height + 1) / 2)
        fun even() = Size(width + width % 2, height + height % 2)
    }

    private data class Level(val size: Size, val band: Int, val reconstructed: Int)

    private var begin = 0
    private var down = 0
    private var detail = 0
    private var partial = 0
    private var collapse = 0
    private var finish = 0
    private var previous = 0
    private var next = 0
    private var fractional = 0
    private var output = 0
    private var size = Size(0, 0)
    private var levels = emptyList<Level>()
    private val uniformLocations = mutableMapOf<Int, MutableMap<String, Int>>()

    /**
     * [shortTexture] holds clamped, half-float linear sRGB after short AE. Curve channels
     * contain the signed tone/weight codes. Returns signed Q12 codes stored as floats.
     */
    fun render(shortTexture: Int, width: Int, height: Int, curveTexture: Int, planTexture: Int): Int {
        if (shortTexture == 0 || width <= 0 || height <= 0 || curveTexture == 0 || planTexture == 0) return 0
        if (begin == 0) timing.cpu("raw.ltm.fusion.init") { initialize() }
        val valid = Size(width, height)
        val padded = valid.even()
        val depth = log2(2.0 * minOf(padded.width, padded.height))
        val amount = ceil(depth).toFloat() - depth.toFloat()
        ensureSurfaces(valid, padded, ceil(depth).toInt())

        timing.compute("raw.ltm.fusion") {
            val exposureLayers = EXPOSURE_LIMIT
            val top = levels.last()
            val largeAxis = maxOf(padded.width, padded.height)
            val spatialStrength = 0.5f * ((log2(largeAxis.toFloat()) - 3f) / 3f).coerceIn(0f, 1f)
            var current = previous
            var target = next
            GLES31.glUseProgram(begin)
            sampler(begin, "uShort", 0, shortTexture)
            sampler(begin, "uCurves", 1, curveTexture)
            sampler(begin, "uPlan", 2, planTexture)
            uniformSize(begin, "uValid", valid)
            uniformSize(begin, "uSize", padded)
            dispatch(padded, current, GLES30.GL_R32UI, layered = true)

            for (index in 0 until levels.lastIndex) {
                val level = levels[index]
                val coarse = levels[index + 1]
                if (index == levels.lastIndex - 1 && amount > 0f) {
                    GLES31.glUseProgram(partial)
                    sampler(partial, "uFine", 0, current, GLES30.GL_TEXTURE_2D_ARRAY)
                    sampler(partial, "uPlan", 1, planTexture)
                    uniformSize(partial, "uSize", level.size)
                    GLES31.glUniform1f(uniform(partial, "uAmount"), amount)
                    GLES31.glUniform1i(uniform(partial, "uFinal"), 0)
                    GLES31.glBindImageTexture(1, top.reconstructed, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32I)
                    dispatch(level.size, fractional, GLES30.GL_R32UI, exposureLayers)
                    current = fractional
                }
                GLES31.glUseProgram(down)
                sampler(down, "uFine", 0, current, GLES30.GL_TEXTURE_2D_ARRAY)
                sampler(down, "uPlan", 1, planTexture)
                uniformSize(down, "uFineSize", level.size)
                uniformSize(down, "uSize", coarse.size)
                dispatch(coarse.size, target, GLES30.GL_R32UI, exposureLayers)

                GLES31.glUseProgram(detail)
                sampler(detail, "uFine", 0, current, GLES30.GL_TEXTURE_2D_ARRAY)
                sampler(detail, "uCoarse", 1, target, GLES30.GL_TEXTURE_2D_ARRAY)
                sampler(detail, "uPlan", 2, planTexture)
                uniformSize(detail, "uFineSize", level.size)
                uniformSize(detail, "uCoarseSize", coarse.size)
                GLES31.glUniform1f(uniform(detail, "uSpatialStrength"), spatialStrength)
                GLES31.glUniform1i(uniform(detail, "uFirst"), if (index == 0) 1 else 0)
                dispatch(level.size, level.band, GLES30.GL_R32I)
                current = target
                target = if (target == next) previous else next
            }
            GLES31.glUseProgram(partial)
            sampler(partial, "uFine", 0, current, GLES30.GL_TEXTURE_2D_ARRAY)
            sampler(partial, "uPlan", 1, planTexture)
            uniformSize(partial, "uSize", top.size)
            GLES31.glUniform1i(uniform(partial, "uFinal"), 1)
            GLES31.glBindImageTexture(0, fractional, 0, true, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32UI)
            dispatch(top.size, top.reconstructed, GLES30.GL_R32I, imageUnit = 1)
            GLES31.glBindImageTexture(0, 0, 0, true, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32UI)

            for (index in levels.lastIndex - 1 downTo 1) {
                val level = levels[index]
                val coarse = levels[index + 1]
                GLES31.glUseProgram(collapse)
                sampler(collapse, "uBand", 0, level.band)
                sampler(collapse, "uBase", 1, coarse.reconstructed)
                uniformSize(collapse, "uSize", level.size)
                uniformSize(collapse, "uCoarseSize", coarse.size)
                dispatch(level.size, level.reconstructed, GLES30.GL_R32I)
            }

            GLES31.glUseProgram(finish)
            sampler(finish, "uBand", 0, levels[0].band)
            sampler(finish, "uBase", 1, levels[1].reconstructed)
            sampler(finish, "uShort", 2, shortTexture)
            sampler(finish, "uCurves", 3, curveTexture)
            uniformSize(finish, "uSize", valid)
            uniformSize(finish, "uCoarseSize", levels[1].size)
            dispatch(valid, output, GLES30.GL_RGBA32F)
        }
        GLES31.glUseProgram(0)
        val error = GLES30.glGetError()
        check(error == GLES30.GL_NO_ERROR) { "Google LTM exposure fusion GL error 0x${error.toString(16)}" }
        return output
    }

    private fun initialize() {
        try {
            begin = program("BEGIN", BEGIN_SHADER)
            down = program("GAUSSIAN", DOWN_SHADER)
            detail = program("LAPLACIAN", DETAIL_SHADER)
            partial = program("PARTIAL_FUSION", PARTIAL_SHADER)
            collapse = program("COLLAPSE", COLLAPSE_SHADER)
            finish = program("END", FINISH_SHADER)
        } catch (failure: RuntimeException) {
            release()
            throw failure
        }
    }

    private fun ensureSurfaces(valid: Size, padded: Size, depth: Int) {
        if (size == valid) return
        releaseSurfaces()
        try {
            previous = exposureTexture(padded, "level zero")
            next = exposureTexture(padded.half(), "level one")
            var coarse = padded
            val result = mutableListOf<Level>()
            try {
                repeat(depth + 1) { index ->
                    val band = if (index < depth) surface(coarse, GLES30.GL_R32I, "Laplacian") else 0
                    val reconstructed = try {
                        if (index > 0) surface(coarse, GLES30.GL_R32I, "reconstructed") else 0
                    } catch (failure: RuntimeException) {
                        MgcGlesSurfaces.deleteTextures(band)
                        throw failure
                    }
                    result.add(Level(coarse, band, reconstructed))
                    coarse = coarse.half()
                }
            } finally {
                levels = result
            }
            fractional = exposureTexture(levels[levels.lastIndex - 1].size, "fractional level")
            output = surface(valid, GLES30.GL_RGBA32F, "LTM1")
            size = valid
        } catch (failure: RuntimeException) {
            releaseSurfaces()
            throw failure
        }
    }

    private fun exposureTexture(size: Size, label: String): Int {
        val names = IntArray(1)
        GLES30.glGenTextures(1, names, 0)
        val target = GLES30.GL_TEXTURE_2D_ARRAY
        GLES30.glBindTexture(target, names[0])
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexStorage3D(target, 1, GLES30.GL_R32UI, size.width, size.height, EXPOSURE_LIMIT)
        GLES30.glBindTexture(target, 0)
        val error = GLES30.glGetError()
        if (error != GLES30.GL_NO_ERROR) {
            MgcGlesSurfaces.deleteTextures(names[0])
            error("Google LTM fusion $label allocation failed: 0x${error.toString(16)}")
        }
        return names[0]
    }

    private fun surface(size: Size, format: Int, label: String): Int =
        MgcGlesSurfaces.texture(format, size.width, size.height, "Google LTM fusion $label")

    private fun program(label: String, shader: String): Int =
        RawGlesProgram.compileCompute(shader, "GOOGLE_LTM_FUSION_$label").also {
            check(it != 0) { "Google LTM fusion $label shader unavailable" }
        }

    private fun uniform(program: Int, name: String): Int =
        uniformLocations.getOrPut(program) { mutableMapOf() }.getOrPut(name) {
            GLES31.glGetUniformLocation(program, name)
        }

    private fun uniformSize(program: Int, name: String, size: Size) =
        GLES31.glUniform2i(uniform(program, name), size.width, size.height)

    private fun sampler(program: Int, name: String, unit: Int, texture: Int, target: Int = GLES30.GL_TEXTURE_2D) {
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0 + unit)
        GLES31.glBindTexture(target, texture)
        GLES30.glBindSampler(unit, 0)
        GLES31.glUniform1i(uniform(program, name), unit)
    }

    private fun dispatch(
        size: Size, texture: Int, format: Int, layers: Int = 1, imageUnit: Int = 0, layered: Boolean = layers > 1,
    ) {
        GLES31.glBindImageTexture(imageUnit, texture, 0, layered, 0, GLES31.GL_WRITE_ONLY, format)
        GLES31.glDispatchCompute(GlesComputeWorkGroup.imageGroupCount(size.width),
            GlesComputeWorkGroup.imageGroupCount(size.height), layers)
        GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
        GLES31.glBindImageTexture(imageUnit, 0, 0, layered, 0, GLES31.GL_WRITE_ONLY, format)
    }

    private fun releaseSurfaces() {
        MgcGlesSurfaces.deleteTextures(previous, next, fractional, output)
        for (level in levels) MgcGlesSurfaces.deleteTextures(level.band, level.reconstructed)
        previous = 0
        next = 0
        fractional = 0
        output = 0
        levels = emptyList()
        size = Size(0, 0)
    }

    fun release() {
        releaseSurfaces()
        for (program in intArrayOf(begin, down, detail, partial, collapse, finish)) {
            if (program != 0) GLES31.glDeleteProgram(program)
        }
        begin = 0
        down = 0
        detail = 0
        partial = 0
        collapse = 0
        finish = 0
        uniformLocations.clear()
    }

    private companion object {
        const val EXPOSURE_LIMIT = 11
        const val TILE = GlesComputeWorkGroup.IMAGE_TILE_SIZE
        const val GLSL_HEADER = """#version 310 es
precision highp float;
precision highp int;
layout(local_size_x=$TILE, local_size_y=$TILE) in;
"""
        const val PACKED_EXPOSURE = """
ivec2 decodeExposure(uint word) {
    return ivec2(bitfieldExtract(int(word), 0, 16), bitfieldExtract(int(word), 16, 16));
}

uint encodeExposure(ivec2 exposure) {
    return (uint(exposure.x) & 65535u) | (uint(exposure.y) << 16);
}
"""

        const val SHORT_LUMINANCE = """
// F16 fusion derives luminance after remapping the green and blue channels.
float exposureLuma(vec3 rgb) {
    float g = rgb.g + (rgb.g * (1.0 - rgb.g) * 4.0) * (0.008 * rgb.g + 0.056 * (1.0 - rgb.g));
    float b = rgb.b + (rgb.b * (1.0 - rgb.b) * 4.0) * (-0.02 * rgb.b - 0.088 * (1.0 - rgb.b));
    return 0.75 * max(rgb.r, max(g, b)) + 0.25 * min(rgb.r, min(g, b));
}
"""

        const val PLAN = """
uniform highp sampler2D uPlan;
const int EXPOSURE_LIMIT = 11;

int exposureCount() {
    return clamp(int(texelFetch(uPlan, ivec2(0), 0).r), 1, EXPOSURE_LIMIT);
}
"""

        const val BEGIN_SHADER = GLSL_HEADER + PACKED_EXPOSURE + SHORT_LUMINANCE + PLAN + """
uniform highp sampler2D uShort;
uniform highp sampler2D uCurves;
layout(r32ui, binding=0) writeonly uniform highp uimage2DArray uOutput;
uniform ivec2 uValid;
uniform ivec2 uSize;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, uSize))) return;
    vec3 rgb = texelFetch(uShort, min(p, uValid - 1), 0).rgb;
    float y = exposureLuma(rgb);
    int key = clamp(int(roundEven((log(y + 1e-5) + 11.512925148) * (4095.0 / 11.512934685))), 0, 4095);
    int n = exposureCount();
    for (int e = 0; e < n; e++) {
        ivec2 pair = ivec2(texelFetch(uCurves, ivec2(key, e), 0).rb);
        imageStore(uOutput, ivec3(p, e), uvec4(encodeExposure(pair)));
    }
}
"""

        const val DOWN_SHADER = GLSL_HEADER + PACKED_EXPOSURE + PLAN + """
uniform highp usampler2DArray uFine;
layout(r32ui, binding=0) writeonly uniform highp uimage2DArray uOutput;
uniform ivec2 uFineSize;
uniform ivec2 uSize;
shared uint samples[18 * 18];

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    int e = int(gl_WorkGroupID.z);
    bool activeExposure = e < exposureCount();
    ivec2 origin = ivec2(gl_WorkGroupID.xy) * 16 - 1;
    for (uint lane = gl_LocalInvocationIndex; lane < 324u; lane += 64u) {
        ivec2 offset = ivec2(int(lane % 18u), int(lane / 18u));
        ivec2 samplePos = clamp(origin + offset, ivec2(0), uFineSize - 1);
        samples[lane] = activeExposure ? texelFetch(uFine, ivec3(samplePos, e), 0).r : 0u;
    }
    barrier();
    if (!activeExposure || any(greaterThanEqual(p, uSize))) return;
    ivec2 local = ivec2(gl_LocalInvocationID.xy) * 2;
    ivec2 sum = ivec2(0);
    for (int y = 0; y < 4; y++) {
        int start = (local.y + y) * 18 + local.x;
        ivec2 edge = decodeExposure(samples[start]) + decodeExposure(samples[start + 3]);
        ivec2 core = decodeExposure(samples[start + 1]) + decodeExposure(samples[start + 2]);
        sum += (3 * edge + 5 * core) * ((y == 0 || y == 3) ? 3 : 5);
    }
    imageStore(uOutput, ivec3(p, e), uvec4(encodeExposure((sum + 128) >> 8)));
}
"""

        const val EXPAND_COORDINATES = """
uniform ivec2 uCoarseSize;

ivec4 expandCoordinates(ivec2 p) {
    ivec2 center = p >> 1;
    ivec2 neighbor = center + (p & 1) * 2 - 1;
    return ivec4(min(center, uCoarseSize - 1), clamp(neighbor, ivec2(0), uCoarseSize - 1));
}

int expandSamples(int center, int across, int down, int diagonal) {
    return (9 * center + 3 * (across + down) + diagonal + 8) >> 4;
}
"""

        const val DETAIL_SHADER = GLSL_HEADER + PACKED_EXPOSURE + PLAN + EXPAND_COORDINATES + """
uniform highp usampler2DArray uFine;
uniform highp usampler2DArray uCoarse;
uniform ivec2 uFineSize;
uniform float uSpatialStrength;
uniform bool uFirst;
layout(r32i, binding=0) writeonly uniform highp iimage2D uOutput;

// Begin builds the extended Gaussian directly from the short image's repeated edge.
// Continue can only repeat the boundary of the existing Gaussian level.
int fine(ivec2 p, int e) {
    ivec2 source = clamp(p, ivec2(0), uFineSize - 1);
    return bitfieldExtract(int(texelFetch(uFine, ivec3(source, e), 0).r), 0, 16);
}

int coarse(ivec2 p, int e) {
    ivec2 edge = clamp(p, ivec2(0), uCoarseSize - 1);
    bvec2 halo = notEqual(p, edge);
    int result = 0;
    if (!uFirst || !any(halo)) {
        result = bitfieldExtract(int(texelFetch(uCoarse, ivec3(edge, e), 0).r), 0, 16);
    } else if (all(halo)) {
        result = fine(p * 2, e);
    } else {
        ivec2 axis = halo.x ? ivec2(0, 1) : ivec2(1, 0);
        ivec2 center = p * 2;
        int outer = fine(center - axis, e) + fine(center + 2 * axis, e);
        int inner = fine(center, e) + fine(center + axis, e);
        result = (3 * outer + 5 * inner + 8) >> 4;
    }
    return result;
}

// An 8×8 fine tile expands four coarse cells per axis plus a one-cell halo.
const int COARSE_TILE_STEP = $TILE / 2;
const int COARSE_TILE_SIDE = COARSE_TILE_STEP + 2;
const int COARSE_TILE_AREA = COARSE_TILE_SIDE * COARSE_TILE_SIDE;
shared int coarseTile[EXPOSURE_LIMIT * COARSE_TILE_AREA];

int tileSample(ivec2 p, int e) {
    return coarseTile[e * COARSE_TILE_AREA + p.y * COARSE_TILE_SIDE + p.x];
}

void main() {
    int n = exposureCount();
    ivec2 tileOrigin = ivec2(gl_WorkGroupID.xy) * COARSE_TILE_STEP - 1;
    for (int index = int(gl_LocalInvocationIndex); index < n * COARSE_TILE_AREA; index += $TILE * $TILE) {
        int position = index % COARSE_TILE_AREA;
        ivec2 q = tileOrigin + ivec2(position % COARSE_TILE_SIDE, position / COARSE_TILE_SIDE);
        coarseTile[index] = coarse(q, index / COARSE_TILE_AREA);
    }
    // Edge lanes participate in loading the tile even when they have no fine output.
    barrier();
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, uFineSize))) return;
    ivec2 local = ivec2(gl_LocalInvocationID.xy);
    ivec2 center = (local >> 1) + 1;
    ivec2 neighbor = center + (local & 1) * 2 - 1;
    ivec4 c = ivec4(center, neighbor);
    float exposureScale = clamp(log2(max(texelFetch(uPlan, ivec2(0), 0).g, 1.0)) - 1.0, 0.0, 1.0);
    float fusionStrength = uSpatialStrength * exposureScale;
    float result = 0.0;
    for (int e = 0; e < n; e++) {
        ivec2 pair = decodeExposure(texelFetch(uFine, ivec3(p, e), 0).r);
        int low = expandSamples(tileSample(c.xy, e), tileSample(c.zy, e), tileSample(c.xw, e), tileSample(c.zw, e));
        float band = float(pair.x - low);
        // The AOT fusion decreases dark-side detail amplification across synthetic exposures.
        float detailStrength = fusionStrength * (float(n - e) / float(n));
        result += (band + min(band, 0.0) * detailStrength) * float(pair.y);
    }
    imageStore(uOutput, p, ivec4(int(roundEven(result * (1.0 / 4096.0)))));
}
"""

        const val PARTIAL_SHADER = GLSL_HEADER + PACKED_EXPOSURE + PLAN + """
uniform highp usampler2DArray uFine;
uniform ivec2 uSize;
uniform float uAmount;
uniform bool uFinal;
layout(r32ui, binding=0) writeonly uniform highp uimage2DArray uFractional;
layout(r32i, binding=1) writeonly uniform highp iimage2D uOutput;

ivec2 sampleExposure(ivec2 p, int e) {
    return decodeExposure(texelFetch(uFine, ivec3(p, e), 0).r);
}

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    int e = int(gl_GlobalInvocationID.z);
    int n = exposureCount();
    if (any(greaterThanEqual(p, uSize)) || e >= n) return;
    int sum = 0;
    for (int i = 0; i < n; i++) {
        ivec2 pair = sampleExposure(p, i);
        sum += pair.x * pair.y;
    }
    int fused = (sum + 2048) >> 12;
    if (uFinal) {
        imageStore(uOutput, p, ivec4(fused));
    } else {
        ivec2 pair = sampleExposure(p, e);
        pair.x = int(roundEven(mix(float(pair.x), float(fused), uAmount)));
        imageStore(uFractional, ivec3(p, e), uvec4(encodeExposure(pair)));
    }
}
"""

        const val RECONSTRUCT = EXPAND_COORDINATES + """
uniform highp isampler2D uBand;
uniform highp isampler2D uBase;
uniform ivec2 uSize;

int reconstruct(ivec2 p) {
    ivec4 c = expandCoordinates(p);
    return texelFetch(uBand, p, 0).r + expandSamples(texelFetch(uBase, c.xy, 0).r,
        texelFetch(uBase, c.zy, 0).r, texelFetch(uBase, c.xw, 0).r, texelFetch(uBase, c.zw, 0).r);
}
"""

        const val COLLAPSE_SHADER = GLSL_HEADER + RECONSTRUCT + """
layout(r32i, binding=0) writeonly uniform highp iimage2D uOutput;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, uSize))) return;
    imageStore(uOutput, p, ivec4(reconstruct(p)));
}
"""

        const val FINISH_SHADER = GLSL_HEADER + RECONSTRUCT + SHORT_LUMINANCE + """
uniform highp sampler2D uShort;
uniform highp sampler2D uCurves;
layout(rgba32f, binding=0) writeonly uniform highp image2D uOutput;

float gammaToLinear(int code) {
    return texelFetch(uCurves, ivec2(code, 11), 0).r;
}

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(p, uSize))) return;
    vec3 rgb = texelFetch(uShort, p, 0).rgb;
    int code = clamp(reconstruct(p), 0, 4500);
    float linear = gammaToLinear(min(code, 4095));
    float tailSlope = (gammaToLinear(4095) - gammaToLinear(4064)) * (1.0 / 31.0);
    linear += roundEven(float(max(code - 4095, 0)) * tailSlope);
    float original = max(exposureLuma(rgb) * 4095.0, 1.0);
    float scale = max(1.0, linear / original) * 4095.0;
    imageStore(uOutput, p, vec4(min(roundEven(rgb * scale), vec3(32767.0)), 1.0));
}
"""
    }
}
