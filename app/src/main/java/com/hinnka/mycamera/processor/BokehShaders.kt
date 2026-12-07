package com.hinnka.mycamera.processor

/**
 * Lens Blur fragment shaders pair with the GLSL ES 3.00 fullscreen vertex
 * shader. Compute shaders use GLSL ES 3.10. The version must come first.
 */
internal object BokehShaders {
    /** 3x3 Gaussian RGB guide and a 3x3 median of the resampled scalar depth. */
    val GUIDED_PREFILTER_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(rgba8, binding = 0) writeonly uniform highp image2D uGuideImage;
        uniform sampler2D uInputTexture;
        uniform sampler2D uDepthTexture;
        uniform ivec2 uSize;
        uniform float uSourceLod;
        uniform int uLinearInput;

        ivec2 reflectBorder(ivec2 p, ivec2 size) {
            return max(ivec2(0), min(abs(p), 2 * (size - 1) - p));
        }

        void main() {
            ivec2 size = uSize;
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(pixel, size))) return;
            const float SIDE = 0.1353352832;
            const float TOTAL = (1.0 + 2.0 * SIDE) * (1.0 + 2.0 * SIDE);
            vec3 guide = vec3(0.0);
            float depths[9];
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    ivec2 p = pixel + ivec2(x, y);
                    vec2 guideUv = (vec2(reflectBorder(p, size)) + 0.5) / vec2(size);
                    vec3 rgb = textureLod(uInputTexture, guideUv, uSourceLod).rgb;
                    if (uLinearInput != 0) rgb = pow(clamp(rgb, 0.0, 1.0), vec3(1.0 / 2.2));
                    guide += (x == 0 ? 1.0 : SIDE) * (y == 0 ? 1.0 : SIDE) * rgb;
                    ivec2 depthPixel = clamp(p, ivec2(0), size - 1);
                    vec2 uv = (vec2(depthPixel) + 0.5) / vec2(size);
                    depths[(y + 1) * 3 + x + 1] = textureLod(uDepthTexture, uv, 0.0).r;
                }
            }
            for (int i = 1; i < 9; i++) {
                float value = depths[i];
                int j = i - 1;
                while (j >= 0 && depths[j] > value) {
                    depths[j + 1] = depths[j];
                    j--;
                }
                depths[j + 1] = value;
            }
            imageStore(uGuideImage, pixel, vec4(guide / TOTAL, depths[4]));
        }
    """.trimIndent()

    /** Largest depth median radius; bounds the compiled tile's shared memory. */
    const val DEPTH_MEDIAN_MAX_RADIUS = 10

    private val REFLECT_101 = """
        int reflect101(int coordinate, int extent) {
            int period = 2 * max(extent - 1, 1);
            int wrapped = abs(coordinate) % period;
            return min(wrapped, period - wrapped) * min(extent - 1, 1);
        }
    """.trimIndent().prependIndent("        ")

    /**
     * `masking_ai::fast_guided_filter` (He & Sun 2015, colour guide, subsampling 2):
     * per half-resolution pixel the horizontal box sums of the moments
     * {count, I, p, I*p, I*I^T} of the guide I and the depth p. 14 floats each.
     */
    val GUIDED_MOMENTS_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) writeonly buffer Moments { float moments[]; };
        uniform sampler2D uGuideTexture;
        uniform ivec2 uSize;
        uniform int uFullRows;
        uniform int uFirstRow;
        uniform int uKernelSize;

        $REFLECT_101

        void main() {
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (pixel.x >= uSize.x || pixel.y >= uSize.y) return;
            float count = 0.0;
            vec3 guide = vec3(0.0);
            float depth = 0.0;
            vec3 guideDepth = vec3(0.0);
            vec3 diagonal = vec3(0.0);  // rr, gg, bb
            vec3 crossTerm = vec3(0.0); // rg, rb, gb
            ivec2 fullSize = textureSize(uGuideTexture, 0);
            ivec2 halfSize = ivec2(uSize.x, uFullRows);
            for (int k = 0; k < uKernelSize; k++) {
                int x = reflect101(pixel.x + k - uKernelSize / 2, uSize.x);
                ivec2 source = ivec2(x, pixel.y + uFirstRow) * fullSize / halfSize;
                vec4 sampleValue = texelFetch(uGuideTexture, source, 0);
                vec3 i = sampleValue.rgb;
                float p = sampleValue.a;
                count += 1.0;
                guide += i;
                depth += p;
                guideDepth += i * p;
                diagonal += i * i;
                crossTerm += vec3(i.r * i.g, i.r * i.b, i.g * i.b);
            }
            int base = (pixel.y * uSize.x + pixel.x) * 14;
            moments[base] = count;
            moments[base + 1] = guide.r;
            moments[base + 2] = guide.g;
            moments[base + 3] = guide.b;
            moments[base + 4] = depth;
            moments[base + 5] = guideDepth.r;
            moments[base + 6] = guideDepth.g;
            moments[base + 7] = guideDepth.b;
            moments[base + 8] = diagonal.r;
            moments[base + 9] = diagonal.g;
            moments[base + 10] = diagonal.b;
            moments[base + 11] = crossTerm.r;
            moments[base + 12] = crossTerm.g;
            moments[base + 13] = crossTerm.b;
        }
    """.trimIndent()

    /**
     * Vertical box sums of the moments and the guided-filter solve
     * a = (Sigma + eps U)^-1 cov(I, p), b = mean(p) - a . mean(I).
     * Out: vec4(a, b) per half-resolution pixel.
     */
    val GUIDED_SOLVE_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) readonly buffer Moments { float moments[]; };
        layout(std430, binding = 1) writeonly buffer Coefficients { vec4 coefficients[]; };
        uniform ivec2 uSize;
        uniform int uKernelSize;
        uniform float uEpsilon;

        $REFLECT_101

        void main() {
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (pixel.x >= uSize.x || pixel.y >= uSize.y) return;
            float sums[14];
            for (int k = 0; k < 14; k++) sums[k] = 0.0;
            for (int k = 0; k < uKernelSize; k++) {
                int y = reflect101(pixel.y + k - uKernelSize / 2, uSize.y);
                int base = (y * uSize.x + pixel.x) * 14;
                for (int k = 0; k < 14; k++) {
                    float value = moments[base + k];
                    sums[k] += value;
                }
            }
            float inverseCount = 1.0 / sums[0];
            vec3 meanGuide = vec3(sums[1], sums[2], sums[3]) * inverseCount;
            float meanDepth = sums[4] * inverseCount;
            vec3 covariance = vec3(sums[5], sums[6], sums[7]) * inverseCount - meanGuide * meanDepth;
            vec3 diagonal = vec3(sums[8], sums[9], sums[10]) * inverseCount - meanGuide * meanGuide;
            float rg = sums[11] * inverseCount - meanGuide.r * meanGuide.g;
            float rb = sums[12] * inverseCount - meanGuide.r * meanGuide.b;
            float gb = sums[13] * inverseCount - meanGuide.g * meanGuide.b;
            mat3 sigma = mat3(
                diagonal.r + uEpsilon, rg, rb,
                rg, diagonal.g + uEpsilon, gb,
                rb, gb, diagonal.b + uEpsilon
            );
            vec3 a = inverse(sigma) * covariance;
            coefficients[pixel.y * uSize.x + pixel.x] = vec4(a, meanDepth - dot(a, meanGuide));
        }
    """.trimIndent()

    /** One direction of the reflected box mean of the guided-filter coefficients. */
    val GUIDED_MEAN_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) readonly buffer Source { vec4 source[]; };
        layout(std430, binding = 1) writeonly buffer Target { vec4 target[]; };
        uniform ivec2 uSize;
        uniform int uKernelSize;
        uniform ivec2 uDirection;

        $REFLECT_101

        void main() {
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (pixel.x >= uSize.x || pixel.y >= uSize.y) return;
            vec4 sum = vec4(0.0);
            for (int k = 0; k < uKernelSize; k++) {
                ivec2 tap = pixel + uDirection * (k - uKernelSize / 2);
                ivec2 p = ivec2(reflect101(tap.x, uSize.x), reflect101(tap.y, uSize.y));
                vec4 value = source[p.y * uSize.x + p.x];
                sum += value;
            }
            target[pixel.y * uSize.x + pixel.x] = sum / float(uKernelSize);
        }
    """.trimIndent()

    /**
     * Full-resolution q = mean(a) . I + mean(b), with the coefficients
     * bilinearly upsampled from the half-resolution grid.
     */
    val GUIDED_APPLY_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) readonly buffer Coefficients { vec4 coefficients[]; };
        layout(rgba8, binding = 0) writeonly uniform highp image2D uDepthImage;
        uniform sampler2D uGuideTexture;
        uniform ivec2 uHalfSize;
        uniform int uFirstRow;
        uniform int uOutputRow;
        uniform int uOutputRows;

        vec4 fetchCoefficients(ivec2 p) {
            ivec2 c = clamp(p, ivec2(0), uHalfSize - 1);
            vec4 value = coefficients[(c.y - uFirstRow) * uHalfSize.x + c.x];
            return value;
        }

        void main() {
            ivec2 size = textureSize(uGuideTexture, 0);
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            if (pixel.x >= size.x || pixel.y >= uOutputRows) return;
            pixel.y += uOutputRow;
            vec2 uv = (vec2(pixel) + 0.5) / vec2(size);
            vec3 guide = texelFetch(uGuideTexture, pixel, 0).rgb;
            vec2 position = uv * vec2(uHalfSize) - 0.5;
            ivec2 base = ivec2(floor(position));
            vec2 f = position - vec2(base);
            vec4 top = mix(fetchCoefficients(base), fetchCoefficients(base + ivec2(1, 0)), f.x);
            vec4 bottom = mix(fetchCoefficients(base + ivec2(0, 1)), fetchCoefficients(base + ivec2(1, 1)), f.x);
            vec4 coefficient = mix(top, bottom, f.y);
            float depth = clamp(dot(coefficient.rgb, guide) + coefficient.a, 0.0, 1.0);
            imageStore(uDepthImage, pixel, vec4(round(depth * 255.0) / 255.0, 0.0, 0.0, 1.0));
        }
    """.trimIndent()

    private val RESAMPLE_BASE_DEPTH = """
        float depthCubic(float x, float b) {
            float c = (1.0 - b) * 0.5;
            if (x < 1.0) {
                return (((12.0 - 9.0 * b - 6.0 * c) * x + (-18.0 + 12.0 * b + 6.0 * c))
                    * x * x + 6.0 - 2.0 * b) / 6.0;
            }
            if (x < 2.0) {
                return (((-b - 6.0 * c) * x + 6.0 * b + 30.0 * c) * x * x
                    + (-12.0 * b - 48.0 * c) * x + 8.0 * b + 24.0 * c) / 6.0;
            }
            return 0.0;
        }

        // The base-depth cache is resampled in 8-bit form before the median pass.
        float sampleBaseDepth(sampler2D source, ivec2 pixel, ivec2 size) {
            ivec2 sourceSize = textureSize(source, 0);
            if (all(equal(sourceSize, size))) return texelFetch(source, pixel, 0).r;
            vec2 ratio = vec2(sourceSize) / vec2(size);
            vec2 center = (vec2(pixel) + 0.5) * ratio - 0.5;
            vec2 support = max(ratio, vec2(1.0));
            vec2 b = 0.5 * clamp((1.0 / ratio - 2.0) / 6.0, 0.0, 1.0);
            ivec2 first = ivec2(ceil(center - 2.0 * support));
            ivec2 last = ivec2(floor(center + 2.0 * support));
            float value = 0.0;
            float weight = 0.0;
            for (int y = first.y; y <= last.y; y++) {
                float wy = depthCubic(abs(float(y) - center.y) / support.y, b.y);
                for (int x = first.x; x <= last.x; x++) {
                    float w = wy * depthCubic(abs(float(x) - center.x) / support.x, b.x);
                    ivec2 tap = clamp(ivec2(x, y), ivec2(0), sourceSize - 1);
                    value += w * texelFetch(source, tap, 0).r;
                    weight += w;
                }
            }
            return round(clamp(value / weight, 0.0, 1.0) * 255.0) / 255.0;
        }
    """.trimIndent().prependIndent("        ")

    private val PORTRAIT_DEPTH = """
        uniform sampler2D uPortraitMatte;
        uniform sampler2D uPortraitDetail;
        uniform int uHasPortrait;
        uniform int uHasPortraitDetail;
        uniform vec4 uPortraitMatteBounds;
        uniform vec4 uPortraitDetailBounds;
        uniform float uPortraitDepth;

        float baseMatteAlpha(vec2 uv) {
            vec2 low = uPortraitMatteBounds.xy;
            vec2 high = uPortraitMatteBounds.zw;
            if (all(equal(low, vec2(0.0))) && all(equal(high, vec2(1.0)))) {
                return textureLod(uPortraitMatte, uv, 0.0).r;
            }
            vec2 local = (uv - low) / (high - low);
            vec2 size = vec2(textureSize(uPortraitMatte, 0));
            vec2 pixel = local * size - 0.5;
            // Zero-extend artificial crop edges. At the original image border, clamp the alpha.
            vec2 leftTop = mix(clamp(pixel + 1.0, 0.0, 1.0), vec2(1.0), equal(low, vec2(0.0)));
            vec2 rightBottom = mix(clamp(size - pixel, 0.0, 1.0), vec2(1.0), equal(high, vec2(1.0)));
            vec2 coverage = min(leftTop, rightBottom);
            if (min(coverage.x, coverage.y) <= 0.0) return 0.0;
            return textureLod(uPortraitMatte, local, 0.0).r * coverage.x * coverage.y;
        }

        float portraitAlpha(vec2 uv) {
            if (uHasPortrait == 0) return 0.0;
            float full = baseMatteAlpha(uv);
            if (uHasPortraitDetail == 0) return full;
            vec2 low = uPortraitDetailBounds.xy;
            vec2 high = uPortraitDetailBounds.zw;
            if (any(lessThan(uv, low)) || any(greaterThan(uv, high))) return full;
            vec2 local = (uv - low) / (high - low);
            vec2 size = vec2(textureSize(uPortraitDetail, 0));
            const float EDGE_TEXELS = 8.0;
            // Blend only at artificial crop edges. An image boundary has no seam.
            vec2 leftTop = mix(smoothstep(vec2(0.0), vec2(EDGE_TEXELS), local * size),
                vec2(1.0), equal(low, vec2(0.0)));
            vec2 rightBottom = mix(smoothstep(vec2(0.0), vec2(EDGE_TEXELS), (1.0 - local) * size),
                vec2(1.0), equal(high, vec2(1.0)));
            vec2 weight = min(leftTop, rightBottom);
            return mix(full, textureLod(uPortraitDetail, local, 0.0).r, min(weight.x, weight.y));
        }
    """.trimIndent().prependIndent("        ")

    /** Read the selected point's depth rectangle, including portrait depth. */
    val FOCAL_SAMPLES_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 4) in;

        layout(std430, binding = 0) writeonly buffer Samples { float samples[]; };
        uniform sampler2D uDepthTexture;
        uniform ivec4 uBounds;
        uniform ivec2 uImageSize;

        $RESAMPLE_BASE_DEPTH
        $PORTRAIT_DEPTH

        void main() {
            int index = int(gl_LocalInvocationID.x);
            ivec2 p = min(uBounds.xy + ivec2(index & 1, index >> 1), uBounds.zw);
            vec2 uv = (vec2(p) + 0.5) / vec2(uImageSize);
            float measured = sampleBaseDepth(uDepthTexture, p, uImageSize);
            samples[index] = mix(measured, uPortraitDepth, portraitAlpha(uv));
        }
    """.trimIndent()

    /** Packs scalar-depth bins, values, and discontinuity flags for the weighted median. */
    val DEPTH_MEDIAN_META_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp uimage2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(r32ui, binding = 0) writeonly uniform highp uimage2D uMetaImage;
        layout(r32ui, binding = 1) writeonly uniform highp uimage2D uChunkImage;
        uniform sampler2D uDepthTexture;
        uniform ivec2 uSize;
        uniform float uFlatThreshold;
        uniform int uGroupRowOffset;

        $RESAMPLE_BASE_DEPTH

        shared uint lowBin[8];
        shared uint highBin[8];
        // One-pixel halo around the 8x8 group, shared by all 3x3 flatness tests.
        const int tileSize = 10;
        shared float tileDepth[tileSize * tileSize];

        int depthBin(float value) {
            return int(round(clamp(value, 0.0, 1.0) * 255.0));
        }

        void main() {
            ivec2 size = uSize;
            ivec2 local = ivec2(gl_LocalInvocationID.xy);
            ivec2 group = ivec2(gl_WorkGroupID.xy) + ivec2(0, uGroupRowOffset);
            ivec2 origin = group * 8;
            ivec2 pixel = origin + local;
            for (int i = int(gl_LocalInvocationIndex); i < tileSize * tileSize; i += 64) {
                ivec2 tap = clamp(origin + ivec2(i % tileSize, i / tileSize) - 1, ivec2(0), size - 1);
                tileDepth[i] = sampleBaseDepth(uDepthTexture, tap, size);
            }
            if (local.y == 0) {
                lowBin[local.x] = 255u;
                highBin[local.x] = 0u;
            }
            barrier();
            if (pixel.x < size.x && pixel.y < size.y) {
                int center = (local.y + 1) * tileSize + local.x + 1;
                float depth = tileDepth[center];
                bool isFlat = true;
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        isFlat = isFlat && abs(tileDepth[center + y * tileSize + x] - depth) <= uFlatThreshold;
                    }
                }
                uint bin = uint(depthBin(depth));
                uint depthBits = packHalf2x16(vec2(depth, 0.0));
                imageStore(uMetaImage, pixel, uvec4(bin | (isFlat ? 256u : 0u) | (depthBits << 16)));
                atomicMin(lowBin[local.x], bin);
                atomicMax(highBin[local.x], bin);
            }
            barrier();
            if (local.y == 0 && pixel.x < size.x && group.y * 8 < size.y) {
                imageStore(uChunkImage, ivec2(pixel.x, group.y), uvec4(lowBin[local.x] | (highBin[local.x] << 8)));
            }
        }
    """.trimIndent()

    const val DEPTH_MEDIAN_SEGMENT_ROWS = 32
    const val DEPTH_MEDIAN_SLIDING_BINS = 16
    private const val DEPTH_MEDIAN_SLIDING_GROUP_SEGMENTS = 4
    const val DEPTH_MEDIAN_SLIDING_GROUP_ROWS = DEPTH_MEDIAN_SLIDING_GROUP_SEGMENTS * DEPTH_MEDIAN_SEGMENT_ROWS
    /** Rows of one sliding dispatch, across two work groups in Y. */
    const val DEPTH_MEDIAN_BAND_ROWS = 8 * DEPTH_MEDIAN_SEGMENT_ROWS

    /**
     * Sliding histograms for regions whose depth spans fewer than 16 bins.
     * Wider regions use the per-pixel radix pass.
     */
    fun depthMedianSlidingComputeShader(radius: Int): String {
        require(radius in 1..DEPTH_MEDIAN_MAX_RADIUS) { "Depth median radius $radius out of range" }
        return """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp uimage2D;
        layout(local_size_x = 8, local_size_y = $DEPTH_MEDIAN_SLIDING_GROUP_SEGMENTS) in;

        const int RADIUS = $radius;
        const int SEGMENT = $DEPTH_MEDIAN_SEGMENT_ROWS;
        const int SEGMENTS_PER_GROUP = $DEPTH_MEDIAN_SLIDING_GROUP_SEGMENTS;
        const int SEGMENTS_PER_BAND = ${DEPTH_MEDIAN_BAND_ROWS / DEPTH_MEDIAN_SEGMENT_ROWS};
        const int BINS = $DEPTH_MEDIAN_SLIDING_BINS;
        const int LANES = 8 * SEGMENTS_PER_GROUP;
        const int HISTOGRAM_SLOTS = BINS * LANES;
        // Fixed-point depth: (2R+1)^2 samples of |depth| <= 4 stay inside int32.
        const float DEPTH_SCALE = 1048576.0;
        // Flat votes count in the low half, edge votes in the high half.
        const int EDGE_COUNT = 65536;

        layout(r32ui, binding = 1) readonly uniform highp uimage2D uMetaImage;
        layout(r32ui, binding = 2) readonly uniform highp uimage2D uChunkImage;
        layout(rgba16f, binding = 0) writeonly uniform highp image2D uRefinedDepth;
        layout(std430, binding = 0) buffer TileList {
            uint groupCountX;
            uint groupCountY;
            uint groupCountZ;
            uint reserved;
            uint tiles[];
        };
        uniform float uRangeSigmaBins;
        uniform float uEdgeWeight;
        uniform int uGroupRowOffset;

        shared int histCount[HISTOGRAM_SLOTS];
        shared int histFlatDepth[HISTOGRAM_SLOTS];
        shared int histEdgeDepth[HISTOGRAM_SLOTS];
        shared float rangeWeight[BINS];
        shared uint segmentFailed[SEGMENTS_PER_GROUP];

        ivec2 size;
        int lane;

        void addSample(int slot, uint depthBits, bool isFlat, int direction) {
            float depth = unpackHalf2x16(depthBits).x;
            int quantized = direction * int(round(depth * DEPTH_SCALE));
            if (isFlat) {
                histCount[slot] += direction;
                histFlatDepth[slot] += quantized;
            } else {
                histCount[slot] += direction * EDGE_COUNT;
                histEdgeDepth[slot] += quantized;
            }
        }

        void addRow(int column, int row, int low, int direction) {
            int y = clamp(row, 0, size.y - 1);
            for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                uint meta = imageLoad(uMetaImage, ivec2(clamp(column + dx, 0, size.x - 1), y)).r;
                int slot = (int(meta & 255u) - low) * LANES + lane;
                addSample(slot, meta >> 16, (meta & 256u) != 0u, direction);
            }
        }

        float vote(int slot) {
            int count = histCount[slot];
            return float(count & 65535) + uEdgeWeight * float(count >> 16);
        }

        float median(int low, int binCount, int centerBin) {
            float total = 0.0;
            for (int i = 0; i < binCount; i++) {
                total += vote(lane + i * LANES) * rangeWeight[abs(low + i - centerBin)];
            }
            float halfTotal = 0.5 * total;
            float below = 0.0;
            for (int i = 0; i < binCount; i++) {
                int slot = lane + i * LANES;
                float binVote = vote(slot);
                below += binVote * rangeWeight[abs(low + i - centerBin)];
                if (below > halfTotal) {
                    return (float(histFlatDepth[slot]) + uEdgeWeight * float(histEdgeDepth[slot])) /
                        (DEPTH_SCALE * binVote);
                }
            }
            // No bin reaching half the vote leaves the last bin, as the radix search does.
            int lastSlot = lane + (255 - low) * LANES;
            if (255 - low < binCount && vote(lastSlot) > 0.0) {
                return (float(histFlatDepth[lastSlot]) + uEdgeWeight * float(histEdgeDepth[lastSlot])) /
                    (DEPTH_SCALE * vote(lastSlot));
            }
            return 1.0;
        }

        void main() {
            size = imageSize(uMetaImage);
            lane = int(gl_LocalInvocationIndex);
            // The center and every voted bin of a sliding segment are within the same 16-bin span.
            if (lane < BINS) {
                rangeWeight[lane] = exp(-float(lane * lane) / (2.0 * uRangeSigmaBins * uRangeSigmaBins));
            }
            int segment = int(gl_LocalInvocationID.y);
            if (gl_LocalInvocationID.x == 0u) segmentFailed[segment] = 0u;
            barrier();

            int column = int(gl_GlobalInvocationID.x);
            int firstRow = (uGroupRowOffset * SEGMENTS_PER_BAND
                + int(gl_WorkGroupID.y) * SEGMENTS_PER_GROUP + segment) * SEGMENT;
            bool inBounds = column < size.x && firstRow < size.y;
            int endRow = min(firstRow + SEGMENT, size.y);
            int low = 0;
            int binCount = 0;
            if (inBounds) {
                int firstChunk = max(firstRow - RADIUS, 0) / 8;
                int lastChunk = min(endRow - 1 + RADIUS, size.y - 1) / 8;
                uint minBin = 255u;
                uint maxBin = 0u;
                for (int dx = -RADIUS; dx <= RADIUS; dx++) {
                    int x = clamp(column + dx, 0, size.x - 1);
                    for (int chunk = firstChunk; chunk <= lastChunk; chunk++) {
                        uint range = imageLoad(uChunkImage, ivec2(x, chunk)).r;
                        minBin = min(minBin, range & 255u);
                        maxBin = max(maxBin, range >> 8);
                    }
                }
                if (maxBin - minBin >= uint(BINS)) {
                    atomicOr(segmentFailed[segment], 1u);
                }
                low = int(minBin);
                binCount = int(maxBin - minBin) + 1;
            }
            barrier();

            if (segmentFailed[segment] != 0u) {
                if (gl_LocalInvocationID.x == 0u) {
                    uint tileX = gl_WorkGroupID.x;
                    for (int tileY = firstRow / 8; tileY * 8 < endRow; tileY++) {
                        uint index = atomicAdd(groupCountX, 1u);
                        tiles[index] = tileX | (uint(tileY) << 16);
                    }
                }
                return;
            }
            if (!inBounds) return;

            for (int i = 0; i < binCount; i++) {
                int slot = i * LANES + lane;
                histCount[slot] = 0;
                histFlatDepth[slot] = 0;
                histEdgeDepth[slot] = 0;
            }
            for (int row = firstRow - RADIUS; row <= firstRow + RADIUS; row++) {
                addRow(column, row, low, 1);
            }
            for (int row = firstRow; row < endRow; row++) {
                ivec2 pixel = ivec2(column, row);
                int centerBin = int(imageLoad(uMetaImage, pixel).r & 255u);
                imageStore(uRefinedDepth, pixel, vec4(median(low, binCount, centerBin), 0.0, 0.0, 1.0));
                if (row + 1 < endRow) {
                    addRow(column, row - RADIUS, low, -1);
                    addRow(column, row + RADIUS + 1, low, 1);
                }
            }
        }
    """.trimIndent()
    }

    /**
     * Per-pixel weighted median of the tiles listed by the sliding pass, one
     * 8x8 work group per listed tile. The window radius is compiled in, sizing
     * the shared tile to the window; the two window passes only
     * read shared memory. The radix counters are per invocation, lane-minor in
     * shared memory; shared memory stays within the GLES 3.1 minimum of 16 KiB
     * at [DEPTH_MEDIAN_MAX_RADIUS].
     */
    fun depthMedianTileComputeShader(radius: Int): String {
        require(radius in 1..DEPTH_MEDIAN_MAX_RADIUS) { "Depth median radius $radius out of range" }
        return """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp uimage2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        const int RADIUS = $radius;
        const int TILE = 8 + 2 * RADIUS;
        const int LANES = 64;
        const int RADIX = 16;
        shared uint tileMeta[TILE * TILE];
        shared float rangeWeight[256];
        // Radix counters of each invocation at [digit * LANES + lane].
        shared float radixWeight[RADIX * LANES];
        shared float fineValue[RADIX * LANES];

        layout(r32ui, binding = 1) readonly uniform highp uimage2D uMetaImage;
        layout(rgba16f, binding = 0) writeonly uniform highp image2D uRefinedDepth;
        layout(std430, binding = 0) readonly buffer TileList {
            uint groupCountX;
            uint groupCountY;
            uint groupCountZ;
            uint reserved;
            uint tiles[];
        };
        uniform float uRangeSigmaBins;
        uniform float uEdgeWeight;

        float sampleWeight(uint meta, int bin, int centerBin) {
            float vote = (meta & 256u) != 0u ? 1.0 : uEdgeWeight;
            return vote * rangeWeight[abs(bin - centerBin)];
        }

        float weightedMedian(ivec2 local, int lane, int centerBin) {

            // Coarse digit: bins >> 4.
            for (int d = 0; d < RADIX; d++) radixWeight[d * LANES + lane] = 0.0;
            for (int y = -RADIUS; y <= RADIUS; y++) {
                int row = (local.y + y) * TILE + local.x;
                for (int x = -RADIUS; x <= RADIUS; x++) {
                    uint meta = tileMeta[row + x];
                    int b = int(meta & 255u);
                    radixWeight[(b >> 4) * LANES + lane] += sampleWeight(meta, b, centerBin);
                }
            }
            float total = 0.0;
            for (int d = 0; d < RADIX; d++) total += radixWeight[d * LANES + lane];
            float halfTotal = 0.5 * total;
            // `below` ends as the vote of all bins under the coarse digit.
            int coarse = RADIX - 1;
            float below = 0.0;
            for (int d = 0; d < RADIX - 1; d++) {
                float next = below + radixWeight[d * LANES + lane];
                if (next > halfTotal) { coarse = d; break; }
                below = next;
            }

            // Accumulate each fine bin's vote and weighted depth in the same sample order.
            for (int d = 0; d < RADIX; d++) {
                int slot = d * LANES + lane;
                radixWeight[slot] = 0.0;
                fineValue[slot] = 0.0;
            }
            for (int y = -RADIUS; y <= RADIUS; y++) {
                int row = (local.y + y) * TILE + local.x;
                for (int x = -RADIUS; x <= RADIUS; x++) {
                    uint meta = tileMeta[row + x];
                    int b = int(meta & 255u);
                    if ((b >> 4) == coarse) {
                        int slot = (b & 15) * LANES + lane;
                        float w = sampleWeight(meta, b, centerBin);
                        float depth = unpackHalf2x16(meta >> 16).x;
                        radixWeight[slot] += w;
                        fineValue[slot] += w * depth;
                    }
                }
            }
            // No bin reaching half the vote leaves the last bin, as bisection does.
            int fine = RADIX - 1;
            for (int d = 0; d < RADIX - 1; d++) {
                below += radixWeight[d * LANES + lane];
                if (below > halfTotal) { fine = d; break; }
            }
            int slot = fine * LANES + lane;
            float binWeight = radixWeight[slot];
            return binWeight > 0.0 ? fineValue[slot] / binWeight : float(coarse * RADIX + fine) / 255.0;
        }

        void main() {
            ivec2 size = imageSize(uMetaImage);
            uint tile = tiles[gl_WorkGroupID.x];
            ivec2 tileOrigin = ivec2(int(tile & 65535u), int(tile >> 16)) * 8;
            ivec2 origin = tileOrigin - RADIUS;
            int lane = int(gl_LocalInvocationIndex);
            for (int i = lane; i < TILE * TILE; i += LANES) {
                ivec2 pixel = clamp(origin + ivec2(i % TILE, i / TILE), ivec2(0), size - 1);
                tileMeta[i] = imageLoad(uMetaImage, pixel).r;
            }
            for (int i = lane; i < 256; i += LANES) {
                rangeWeight[i] = exp(-float(i * i) / (2.0 * uRangeSigmaBins * uRangeSigmaBins));
            }
            barrier();

            ivec2 pixel = tileOrigin + ivec2(gl_LocalInvocationID.xy);
            if (pixel.x >= size.x || pixel.y >= size.y) return;
            ivec2 local = ivec2(gl_LocalInvocationID.xy) + RADIUS;
            int centerBin = int(tileMeta[local.y * TILE + local.x] & 255u);
            imageStore(uRefinedDepth, pixel, vec4(weightedMedian(local, lane, centerBin), 0.0, 0.0, 1.0));
        }
    """.trimIndent()
    }

    /**
     * Fixed-point scale of the integer gradient-field accumulators. PSFs sum
     * to one, so a pixel's delta stays within an impulse's +-radiance limit
     * (16 * 2^24 < 2^31) while large-radius increments of ~1e-5 survive.
     */
    const val DELTA_FIXED_SCALE = 16777216.0f

    /** Largest tangential semiaxis of the swirl PSF, in units of the CoC radius. */
    const val SWIRL_MAX_TANGENTIAL_SCALE = 1.8f

    /** Radiance represented by the default fixed-point scale before alpha normalization. */
    const val SCATTER_FIXED_POINT_RADIANCE = 16.0f

    private val LINEAR_FUNCTIONS = """
        uniform int uLinearInput;

        vec3 toLinear(vec3 color) {
            return uLinearInput != 0 ? max(color, vec3(0.0))
                : pow(clamp(color, 0.0, 1.0), vec3(2.2));
        }

        float luminance(vec3 linear) {
            return dot(linear, vec3(0.2225045, 0.7168786, 0.0606169));
        }

        float lstar(float y) {
            float value = y > 0.00885645167904 ? 116.0 * pow(y, 1.0 / 3.0) - 16.0 : 903.296296296 * y;
            return value * 0.01;
        }
    """.trimIndent().prependIndent("        ")

    /** `ComputeDefocusValuesForDepthParams` + the per-pixel CoC of `sub_2F35938` (§3). */
    internal val LENS_COC_FUNCTIONS = """
        uniform vec4 uFocalRange; // r0 r1 r2 r3 over Lens Blur depth (nearer is smaller)
        uniform float uBlurAmount;

        float lensDefocus(float depth) {
            if (depth < uFocalRange.y) {
                if (uFocalRange.y == uFocalRange.x) return -1.0;
                return -min(1.0, (uFocalRange.y - depth) / (uFocalRange.y - uFocalRange.x));
            }
            if (depth > uFocalRange.z) {
                if (uFocalRange.z == uFocalRange.w) return 1.0;
                return min(1.0, (depth - uFocalRange.z) / (uFocalRange.w - uFocalRange.z));
            }
            return 0.0;
        }

        // Signed, normalized circle of confusion: radius = |coc| * maxRadius.
        float lensCoc(float depth) {
            float value = uBlurAmount * lensDefocus(depth);
            return depth >= uFocalRange.y ? clamp(value, 0.0, 1.0) : clamp(value, -1.0, 0.0);
        }
    """.trimIndent().prependIndent("        ")

    /** `cr_trunc_tent` evaluation exactly as `cr_stage_lens_blur::Splat` performs it. */
    private val TENT_FUNCTION = """
        float lensTent(vec4 tent, float radius) {
            if (radius >= tent.y && radius <= tent.z) return 1.0;
            if (radius <= tent.x) return tent.x == tent.y ? 1.0 : 0.0;
            if (radius >= tent.w) return tent.z == tent.w ? 1.0 : 0.0;
            if (radius < tent.y) return (radius - tent.x) / (tent.y - tent.x);
            return 1.0 - (radius - tent.z) / (tent.w - tent.z);
        }
    """.trimIndent().prependIndent("        ")

    /**
     * Signed scalar CoC in R, sharp coverage in G and the far spread source in A.
     */
    val COC_FRAGMENT_SHADER = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uDepthTexture;
        uniform sampler2D uFocalLayer;
        uniform sampler2D uFocalGuideGrid;
        uniform sampler2D uFocalColorGuide;
        uniform int uHasFocalLayer;
        uniform int uFocalRgbEncoding; // 0: grid alpha, 1: sRGB, 2: linear sRGB
        uniform float uSpreadCap; // 10 px / maxRadius
        uniform float uMaxRadius;
        uniform ivec2 uOriginalSize;
        uniform int uHalfDomain;

        $LENS_COC_FUNCTIONS
        $PORTRAIT_DEPTH

        float domainPortraitAlpha() {
            if (uHalfDomain == 0) return portraitAlpha(vTexCoord);
            ivec2 base = ivec2(gl_FragCoord.xy) * 2;
            float alpha = 0.0;
            for (int y = 0; y < 2; y++) {
                for (int x = 0; x < 2; x++) {
                    ivec2 p = min(base + ivec2(x, y), uOriginalSize - 1);
                    alpha += portraitAlpha((vec2(p) + 0.5) / vec2(uOriginalSize));
                }
            }
            return alpha * 0.25;
        }

        vec3 focalLayerAt(ivec2 pixel) {
            vec2 uv = (vec2(pixel) + 0.5) / vec2(uOriginalSize);
            vec3 layer = texture(uFocalLayer, uv).rgb;
            if (layer.b > 0.0 && uFocalRgbEncoding != 0) {
                vec3 rgb = clamp(texelFetch(uFocalColorGuide, pixel, 0).rgb, 0.0, 1.0);
                if (uFocalRgbEncoding == 2) {
                    rgb = mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0 / 2.4)) - 0.055,
                        greaterThan(rgb, vec3(0.0031308)));
                }
                ivec2 gridSize = textureSize(uFocalLayer, 0);
                vec2 grid = uv * vec2(gridSize) - 0.5;
                ivec2 nearest = ivec2(floor(grid + 0.5));
                vec2 weightedCoverage = vec2(0.0);
                float totalWeight = 0.0;
                const float spaceDenominator = 2.0 * 0.9 * 0.9;
                const float colorDenominator = 2.0 * (20.0 / 255.0) * (20.0 / 255.0);
                for (int y = -1; y <= 1; y++) {
                    for (int x = -1; x <= 1; x++) {
                        ivec2 offset = nearest + ivec2(x, y);
                        ivec2 tap = clamp(offset, ivec2(0), gridSize - 1);
                        vec2 coverage = texelFetch(uFocalLayer, tap, 0).rb;
                        vec2 distance = grid - vec2(offset);
                        vec3 difference = rgb - texelFetch(uFocalGuideGrid, tap, 0).rgb;
                        float weight = exp(-dot(distance, distance) / spaceDenominator
                            - dot(difference, difference) / colorDenominator);
                        weightedCoverage += coverage * weight;
                        totalWeight += weight;
                    }
                }
                // Normalize the alpha by its support. Keep the original support and outside depth.
                if (weightedCoverage.y > max(totalWeight, 1e-30) * 1e-4) {
                    layer.r = layer.b * clamp(weightedCoverage.x / weightedCoverage.y, 0.0, 1.0);
                }
            }
            return layer;
        }

        vec3 domainFocalLayer() {
            if (uHalfDomain == 0) return focalLayerAt(ivec2(gl_FragCoord.xy));
            ivec2 base = ivec2(gl_FragCoord.xy) * 2;
            vec3 layer = vec3(0.0);
            float count = 0.0;
            for (int y = 0; y < 2; y++) {
                for (int x = 0; x < 2; x++) {
                    ivec2 p = base + ivec2(x, y);
                    if (any(greaterThanEqual(p, uOriginalSize))) continue;
                    layer += focalLayerAt(p);
                    count += 1.0;
                }
            }
            return layer / count;
        }

        float focusCoverage(float depth) {
            // MGC's sharp mask uses the depth coordinates of signed radii 0.10 and 0.25 px.
            vec2 depthPerPixel = vec2(uFocalRange.y - uFocalRange.x, uFocalRange.w - uFocalRange.z)
                / (uMaxRadius * uBlurAmount);
            vec2 inFocus = vec2(uFocalRange.y, uFocalRange.z) + vec2(-0.1, 0.1) * depthPerPixel;
            vec2 transition = max(0.15 * depthPerPixel, vec2(3.0 / 255.0)) + 1.0 / 255.0;
            vec2 outside = vec2(inFocus.x - depth, depth - inFocus.y) / transition;
            return 1.0 - clamp(max(outside.x, outside.y), 0.0, 1.0);
        }

        void main() {
            float measured = texture(uDepthTexture, vTexCoord).r;
            float coc = lensCoc(measured);
            float sharp = 0.0;
            if (uHasPortrait != 0) {
                float alpha = domainPortraitAlpha();
                coc = lensCoc(mix(measured, uPortraitDepth, alpha));
                float portraitFocus = focusCoverage(uPortraitDepth);
                // The measured layer has less visible coverage where the portrait is defocused.
                float measuredSharp = focusCoverage(measured) * mix(1.0, portraitFocus, alpha);
                sharp = max(measuredSharp, alpha * portraitFocus);
            } else if (uHasFocalLayer != 0) {
                // The focal coverage and outside depth were premultiplied by trimap support.
                vec3 layer = domainFocalLayer();
                // Where the trimap ends, the original in-focus surface still occludes far splats.
                sharp = layer.r + (1.0 - layer.b) * focusCoverage(measured);
                if (layer.b > 0.0) {
                    float outsideDepth = clamp(layer.g / layer.b, 0.0, 1.0);
                    coc = mix(coc, lensCoc(outsideDepth), layer.b);
                }
            }
            fragColor = vec4(coc, sharp, 0.0, clamp(coc, 0.0, uSpreadCap));
        }
    """.trimIndent()

    /**
     * Separable `GaussianBlur` of the far-side spread (half width ceil(r),
     * sigma = (2r + 1) / 3). The vertical pass applies coc = max(coc, spread)
     * to the far side of the CoC while passing sharp coverage through.
     */
    val COC_SPREAD_FRAGMENT_SHADER = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        out vec4 fragColor;

        uniform sampler2D uCocTexture;
        uniform float uRadius;
        uniform ivec2 uDirection;
        uniform int uFinalize;

        void main() {
            ivec2 size = textureSize(uCocTexture, 0);
            ivec2 pixel = ivec2(gl_FragCoord.xy);
            vec4 center = texelFetch(uCocTexture, pixel, 0);
            int taps = int(ceil(uRadius));
            float sigma = (2.0 * uRadius + 1.0) / 3.0;
            float denominator = -1.0 / (2.0 * sigma * sigma);
            float sum = 0.0;
            float weightSum = 0.0;
            for (int i = -taps; i <= taps; i++) {
                ivec2 p = clamp(pixel + uDirection * i, ivec2(0), size - 1);
                float w = exp(float(i * i) * denominator);
                sum += texelFetch(uCocTexture, p, 0).a * w;
                weightSum += w;
            }
            float spread = sum / weightSum;
            if (uFinalize != 0) {
                float coc = center.r >= 0.0 ? max(center.r, spread) : center.r;
                fragColor = vec4(coc, center.g, 0.0, spread);
            } else {
                fragColor = vec4(center.rgb, spread);
            }
        }
    """.trimIndent()

    /** Highlight guide source: L* of the clamped linear luminance at the guide resolution. */
    val GUIDE_LUMINANCE_FRAGMENT_SHADER = """#version 300 es
        precision highp float;
        precision highp sampler2D;
        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform sampler2D uInputTexture;
        uniform float uSourceLod;

        $LINEAR_FUNCTIONS

        void main() {
            vec3 linear = toLinear(textureLod(uInputTexture, vTexCoord, uSourceLod).rgb);
            fragColor = vec4(lstar(clamp(luminance(linear), 0.0, 1.0)), 0.0, 0.0, 1.0);
        }
    """.trimIndent()

    /** `cr_stage_highlight_guide` gradient mask: 5x5 LoG response of I = Y / max(Y). Out: R = g, G = I. */
    val GUIDE_GRADIENT_FRAGMENT_SHADER = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        out vec4 fragColor;

        uniform sampler2D uLuminanceTexture;
        uniform float uInverseMax;

        const float KERNEL[25] = float[25](
            1.0,  2.0,   2.0,  2.0, 1.0,
            2.0,  0.0,  -4.0,  0.0, 2.0,
            2.0, -4.0, -12.0, -4.0, 2.0,
            2.0,  0.0,  -4.0,  0.0, 2.0,
            1.0,  2.0,   2.0,  2.0, 1.0
        );

        void main() {
            ivec2 size = textureSize(uLuminanceTexture, 0);
            ivec2 pixel = ivec2(gl_FragCoord.xy);
            float response = 0.0;
            for (int y = 0; y < 5; y++) {
                for (int x = 0; x < 5; x++) {
                    ivec2 p = clamp(pixel + ivec2(x - 2, y - 2), ivec2(0), size - 1);
                    response += KERNEL[y * 5 + x] * texelFetch(uLuminanceTexture, p, 0).r * uInverseMax;
                }
            }
            float mask = 1.0 - clamp((1.0 - abs(response * 0.2)) * 5.0, 0.0, 1.0);
            float intensity = texelFetch(uLuminanceTexture, pixel, 0).r * uInverseMax;
            fragColor = vec4(mask, intensity, 0.0, 1.0);
        }
    """.trimIndent()

    /** 7x7 disc dilation of the gradient mask and the tanh-weighted highlight guide. */
    val GUIDE_COMBINE_FRAGMENT_SHADER = """#version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        out vec4 fragColor;

        uniform sampler2D uGradientTexture;

        const int DISC[49] = int[49](
            0, 0, 0, 1, 0, 0, 0,
            0, 1, 1, 1, 1, 1, 0,
            1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1,
            0, 1, 1, 1, 1, 1, 0,
            0, 0, 0, 1, 0, 0, 0
        );

        void main() {
            ivec2 size = textureSize(uGradientTexture, 0);
            ivec2 pixel = ivec2(gl_FragCoord.xy);
            float dilated = 0.0;
            for (int y = 0; y < 7; y++) {
                for (int x = 0; x < 7; x++) {
                    if (DISC[y * 7 + x] == 0) continue;
                    ivec2 p = clamp(pixel + ivec2(x - 3, y - 3), ivec2(0), size - 1);
                    dilated = max(dilated, texelFetch(uGradientTexture, p, 0).r);
                }
            }
            float intensity = texelFetch(uGradientTexture, pixel, 0).g;
            float t = tanh(4.0 * clamp(intensity - 0.55, 0.0, 1.0));
            fragColor = vec4(intensity * (0.2 + t * (0.4 + 0.8 * dilated)), 0.0, 0.0, 1.0);
        }
    """.trimIndent()

    /** Maximum of the selected channels via the monotonic float bit pattern. */
    val MAX_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) buffer Result { uint maxBits; };
        uniform sampler2D uTexture;
        uniform int uRgbMax;
        shared uint groupMax[64];

        void main() {
            ivec2 size = textureSize(uTexture, 0);
            ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
            uint lane = gl_LocalInvocationIndex;
            vec3 color = vec3(0.0);
            if (all(lessThan(pixel, size))) color = texelFetch(uTexture, pixel, 0).rgb;
            float peak = uRgbMax != 0 ? max(color.r, max(color.g, color.b)) : color.r;
            groupMax[lane] = floatBitsToUint(max(peak, 0.0));
            barrier();
            for (uint step = 32u; step > 0u; step >>= 1u) {
                if (lane < step) groupMax[lane] = max(groupMax[lane], groupMax[lane + step]);
                barrier();
            }
            if (lane == 0u) atomicMax(maxBits, groupMax[0]);
        }
    """.trimIndent()

    /** Near/far band occupancy of each eight-row block in a splat domain. */
    val BAND_COVERAGE_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = ${GlesComputeWorkGroup.LINEAR_SIZE}) in;

        layout(std430, binding = 0) writeonly buffer BandRows { uint rowMasks[]; };
        uniform sampler2D uCocTexture;
        uniform float uMaxRadius;
        uniform ivec3 uFirstBin;
        uniform ivec3 uLastBin;
        uniform uint uRowOffset;

        const int LANES = ${GlesComputeWorkGroup.LINEAR_SIZE};
        const int ROWS = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE};
        const int COLUMNS = LANES / ROWS;
        const uint ALL_BANDS = (1u << ${2 * LensBlurLayout.BAND_COUNT}u) - 1u;
        shared uint laneMasks[LANES];
        shared uint columnMasks[COLUMNS];

        uint radiusBands(float coc) {
            float radius = min(abs(coc) * uMaxRadius, ${LensBlurLayout.MAX_RADIUS_BIN}.0);
            // floor(r) <= last and ceil(r) >= first, expressed as strict comparisons.
            uvec3 first = uvec3(greaterThan(vec3(radius), vec3(uFirstBin) - 1.0));
            uvec3 last = uvec3(lessThan(vec3(radius), vec3(uLastBin) + 1.0));
            uvec3 valid = uvec3(lessThanEqual(uFirstBin, uLastBin));
            uvec3 bits = first & last & valid;
            uint mask = bits.x | (bits.y << 1u) | (bits.z << 2u);
            return coc < 0.0 ? mask : mask << ${LensBlurLayout.BAND_COUNT}u;
        }

        void main() {
            int lane = int(gl_LocalInvocationIndex);
            ivec2 size = textureSize(uCocTexture, 0);
            int y = int(gl_WorkGroupID.y) * ROWS + lane / COLUMNS;
            uint mask = 0u;
            if (y < size.y) {
                for (int x = lane % COLUMNS; x < size.x && mask != ALL_BANDS; x += COLUMNS) {
                    mask |= radiusBands(texelFetch(uCocTexture, ivec2(x, y), 0).r);
                }
            }
            laneMasks[lane] = mask;
            barrier();
            if (lane < COLUMNS) {
                uint columnMask = 0u;
                for (int row = 0; row < ROWS; row++) columnMask |= laneMasks[lane + row * COLUMNS];
                columnMasks[lane] = columnMask;
            }
            barrier();
            if (lane == 0) {
                uint groupMask = 0u;
                for (int column = 0; column < COLUMNS; column++) groupMask |= columnMasks[column];
                rowMasks[uRowOffset + gl_WorkGroupID.y] = groupMask;
            }
        }
    """.trimIndent()

    /**
     * `cr_stage_lens_blur::Splat` for one band, one domain and one strip:
     * scatter each source's PSF gradient field (dy, dx, delta), scaled by
     * band and domain weights and highlight-boosted radiance into int32 fixed
     * point accumulators (R, G, B, W per pixel). Swirl rasterizes off-axis
     * ellipses into the same gradient field as the cached aperture masks.
     */
    val SCATTER_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) buffer Deltas { int deltas[]; };
        layout(std430, binding = 1) readonly buffer PsfBank { int psf[]; };

        uniform sampler2D uCocTexture;
        uniform sampler2D uInputTexture;
        uniform sampler2D uGuideTexture;
        uniform sampler2D uFullCocTexture;
        uniform ivec2 uDomainSize;
        uniform int uSourceRow;
        uniform ivec2 uStripRows;
        uniform int uNearField;
        uniform int uHasSharpLayer;
        uniform vec4 uBandTent;
        uniform vec4 uDomainTent;
        uniform float uMaxRadius;
        uniform float uDomainScale;
        uniform float uColorLod;
        uniform float uGuideScale;
        uniform float uHighlightsBoost;
        uniform float uBoostRadius;
        uniform int uTangentialSwirl;
        uniform float uColorFixedScale;
        $LINEAR_FUNCTIONS
        $TENT_FUNCTION

        void addDelta(int rowBase, int column, ivec4 q) {
            if (column >= uDomainSize.x) return;
            int base = (rowBase + max(column, 0)) * 4;
            if (q.r != 0) atomicAdd(deltas[base], q.r);
            if (q.g != 0) atomicAdd(deltas[base + 1], q.g);
            if (q.b != 0) atomicAdd(deltas[base + 2], q.b);
            if (q.a != 0) atomicAdd(deltas[base + 3], q.a);
        }

        float scatterWeight(float coc, float radius) {
            if ((coc < 0.0) != (uNearField != 0)) return 0.0;
            return lensTent(uBandTent, radius) * lensTent(uDomainTent, radius);
        }

        // Integrate horizontal pixel coverage of one ellipse chord using its two edges.
        void scatterChord(int rowBase, int x, vec2 bounds, vec4 signal) {
            vec2 edges = bounds + 0.5;
            ivec2 pixels = ivec2(floor(edges));
            ivec2 columns = pixels + x;
            if (pixels.x == pixels.y) {
                ivec4 delta = ivec4(round(signal * (bounds.y - bounds.x)));
                addDelta(rowBase, columns.x, delta);
                addDelta(rowBase, columns.x + 1, -delta);
                return;
            }

            vec2 leadingCoverage = 1.0 - (edges - vec2(pixels));
            ivec4 full = ivec4(round(signal));
            ivec4 left = ivec4(round(signal * leadingCoverage.x));
            ivec4 right = ivec4(round(signal * leadingCoverage.y));
            // Split the same integer height at each end so the row closes exactly.
            addDelta(rowBase, columns.x, left);
            addDelta(rowBase, columns.x + 1, full - left);
            addDelta(rowBase, columns.y, -right);
            addDelta(rowBase, columns.y + 1, right - full);
        }

        float unitHalfChord(float row, float inverseHeightSquared) {
            return sqrt(max(1.0 - row * row * inverseHeightSquared, 0.0));
        }

        void scatterSwirl(int x, int y, vec2 radial, float radius, float fieldStrength, vec4 signal) {
            float radialRadius = radius * mix(1.0, 0.55, fieldStrength);
            float tangentialRadius = radius * mix(1.0, $SWIRL_MAX_TANGENTIAL_SCALE, fieldStrength);
            vec2 height = vec2(radialRadius * radial.y, tangentialRadius * radial.x);
            float heightSquared = dot(height, height);
            float inverseHeightSquared = 1.0 / heightSquared;
            int extent = int(floor(sqrt(heightSquared)));
            int rowFirst = max(-extent, uStripRows.x - y);
            int rowLast = min(extent, uStripRows.y - 1 - y);
            if (rowFirst > rowLast) return;

            // For a rotated ellipse, the chord is centered at (xy / yy) * row.
            float slope = radial.x * radial.y * (radialRadius * radialRadius - tangentialRadius * tangentialRadius)
                * inverseHeightSquared;
            float halfWidth = radialRadius * tangentialRadius * sqrt(inverseHeightSquared);
            float unitHeightSum = 1.0;
            for (int dy = 1; dy <= extent; dy++) {
                unitHeightSum += 2.0 * unitHalfChord(float(dy), inverseHeightSquared);
            }
            // Normalize using every row so strip boundaries cannot change source energy.
            signal /= 2.0 * halfWidth * unitHeightSum;

            for (int dy = rowFirst; dy <= rowLast; dy++) {
                float offset = float(dy);
                float center = slope * offset;
                float halfChord = halfWidth * unitHalfChord(offset, inverseHeightSquared);
                int rowBase = (y + dy - uStripRows.x) * uDomainSize.x;
                scatterChord(rowBase, x, center + vec2(-halfChord, halfChord), signal);
            }
        }

        void scatterBank(int x, int y, float domainRadius, float weight, vec4 signal) {
            int psfCount = psf[0];
            int maxIntegerRadius = psf[1];
            int integerRadius = int(floor(domainRadius));
            int index = psfCount - 1;
            if (integerRadius <= maxIntegerRadius) {
                int first = psf[3 + 2 * integerRadius];
                int count = psf[4 + 2 * integerRadius];
                index = min(first + int(floor(fract(domainRadius) * float(count) + 0.5)), psfCount - 1);
            }
            int header = psf[2] + 3 * index;
            int halfSize = psf[header];
            int rowTable = psf[header + 1];
            int entryBase = psf[header + 2];
            int rowFirst = max(-halfSize, uStripRows.x - y);
            int rowLast = min(halfSize, uStripRows.y - 1 - y);

            for (int dy = rowFirst; dy <= rowLast; dy++) {
                int start = psf[rowTable + dy + halfSize];
                int end = psf[rowTable + dy + halfSize + 1];
                int rowBase = (y + dy - uStripRows.x) * uDomainSize.x;
                for (int e = start; e < end; e++) {
                    int packedOffset = psf[entryBase + 2 * e];
                    float delta = intBitsToFloat(psf[entryBase + 2 * e + 1]);
                    int dx = (packedOffset << 16) >> 16;
                    addDelta(rowBase, x + dx, ivec4(round((delta * weight) * signal)));
                }
            }
        }

        vec4 sharpMaskedBlurSource(ivec2 pixel) {
            ivec2 imageSize = textureSize(uInputTexture, 0);
            ivec2 base = pixel * 2;
            vec4 source = vec4(0.0);
            float count = 0.0;
            for (int dy = 0; dy < 2; dy++) {
                for (int dx = 0; dx < 2; dx++) {
                    ivec2 p = base + ivec2(dx, dy);
                    if (any(greaterThanEqual(p, imageSize))) continue;
                    float coverage = 1.0 - texelFetch(uFullCocTexture, p, 0).g;
                    vec3 linear = toLinear(texelFetch(uInputTexture, p, 0).rgb);
                    source += vec4(linear * coverage, coverage);
                    count += 1.0;
                }
            }
            return source / count;
        }

        void main() {
            int x = int(gl_GlobalInvocationID.x);
            int y = uSourceRow + int(gl_GlobalInvocationID.y);
            if (x >= uDomainSize.x || y >= uDomainSize.y) return;
            vec2 focus = texelFetch(uCocTexture, ivec2(x, y), 0).rg;
            float coc = focus.r;
            float radius = abs(coc) * uMaxRadius;
            float weight = scatterWeight(coc, radius);
            if (weight <= 0.0) return;

            vec2 uv = (vec2(x, y) + 0.5) / vec2(uDomainSize);
            vec3 color;
            if (uHasSharpLayer != 0 && uDomainScale < 1.0) {
                // Mask each original pixel before the half-resolution color reduction.
                vec4 source = sharpMaskedBlurSource(ivec2(x, y));
                if (source.a <= 0.0) return;
                weight *= source.a;
                color = source.rgb / source.a;
            } else {
                weight *= 1.0 - focus.g;
                if (weight <= 0.0) return;
                color = toLinear(textureLod(uInputTexture, uv, uColorLod).rgb);
            }
            float guideLimit = textureLod(uGuideTexture, uv, 0.0).r * uGuideScale;
            float guide = min(lstar(clamp(luminance(color), 0.0, 1.0)), guideLimit);
            float low = 0.4 + 0.45 * (1.0 - uHighlightsBoost);
            float boostRamp = clamp((radius - 0.5 * uBoostRadius) / (0.5 * uBoostRadius), 0.0, 1.0);
            color *= 1.0 + 5.0 * uHighlightsBoost * smoothstep(low, 1.0, guide) * boostRamp;
            vec4 signal = vec4(color * uColorFixedScale, $DELTA_FIXED_SCALE);
            float domainRadius = radius * uDomainScale;
            if (uTangentialSwirl != 0 && domainRadius > 1.0) {
                vec2 imageSize = vec2(textureSize(uInputTexture, 0));
                vec2 field = (2.0 * uv - 1.0) * (imageSize / min(imageSize.x, imageSize.y));
                float fieldRadius = length(field);
                float strength = smoothstep(0.12, 1.15, fieldRadius);
                // Match the circular bank near the axis and through the first effective blur pixel.
                float swirlWeight = smoothstep(0.0, 0.10, strength) * smoothstep(1.0, 2.0, domainRadius);
                if (swirlWeight > 0.0) {
                    scatterSwirl(x, y, field / fieldRadius, domainRadius, strength, weight * swirlWeight * signal);
                    weight *= 1.0 - swirlWeight;
                }
            }
            if (weight > 0.0) scatterBank(x, y, domainRadius, weight, signal);
        }
    """.trimIndent()

    /**
     * `Integrate`: row prefix sums of the gradient field; the weight channel
     * is clamped at zero on every step. The deltas are cleared for the next
     * scatter. uAccumulate adds into the target instead of overwriting it.
     *
     * One work group per row; each lane owns a contiguous run of columns. The
     * clamped weight recurrence w <- max(w + d, 0) composes as w -> max(w + A, B),
     * so the lanes' runs are combined by a shared-memory scan of (sum, A, B).
     * Sums stay in the fixed-point integers of the deltas, so the result does
     * not depend on the summation order.
     */
    val INTEGRATE_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        layout(local_size_x = 128) in;

        const int LANES = 128;
        // Below any reachable weight; one delta lifts it to the clamp at zero.
        const int NO_FLOOR = -1073741824;

        layout(std430, binding = 0) buffer Deltas { int deltas[]; };
        layout(std430, binding = 1) buffer Target { vec4 target[]; };

        uniform int uWidth;
        uniform int uRows;
        uniform int uAccumulate;
        uniform float uColorFixedScale;

        shared ivec3 colorScan[LANES];
        shared ivec2 weightScan[LANES];

        void main() {
            int row = int(gl_WorkGroupID.x);
            int lane = int(gl_LocalInvocationIndex);
            int run = (uWidth + LANES - 1) / LANES;
            int first = min(lane * run, uWidth);
            int last = min(first + run, uWidth);

            // This lane's run as a color sum and a weight map w -> max(w + A, B).
            ivec3 color = ivec3(0);
            ivec2 weight = ivec2(0, NO_FLOOR);
            if (row < uRows) {
                for (int x = first; x < last; x++) {
                    int base = (row * uWidth + x) * 4;
                    color += ivec3(deltas[base], deltas[base + 1], deltas[base + 2]);
                    int d = deltas[base + 3];
                    weight = ivec2(weight.x + d, max(weight.y + d, 0));
                }
            }
            colorScan[lane] = color;
            weightScan[lane] = weight;
            barrier();
            // Inclusive Hillis-Steele scan; the earlier run is applied first.
            for (int offset = 1; offset < LANES; offset <<= 1) {
                ivec3 earlierColor = ivec3(0);
                ivec2 earlierWeight = ivec2(0, NO_FLOOR);
                bool combine = lane >= offset;
                if (combine) {
                    earlierColor = colorScan[lane - offset];
                    earlierWeight = weightScan[lane - offset];
                }
                barrier();
                if (combine) {
                    ivec2 own = weightScan[lane];
                    colorScan[lane] = earlierColor + colorScan[lane];
                    weightScan[lane] = ivec2(earlierWeight.x + own.x, max(earlierWeight.y + own.x, own.y));
                }
                barrier();
            }
            if (row >= uRows) return;

            ivec3 colorSum = ivec3(0);
            int weightSum = 0;
            if (lane > 0) {
                colorSum = colorScan[lane - 1];
                ivec2 incoming = weightScan[lane - 1];
                weightSum = max(incoming.x, incoming.y);
            }
            for (int x = first; x < last; x++) {
                int index = row * uWidth + x;
                int base = index * 4;
                colorSum += ivec3(deltas[base], deltas[base + 1], deltas[base + 2]);
                weightSum = max(weightSum + deltas[base + 3], 0);
                deltas[base] = 0;
                deltas[base + 1] = 0;
                deltas[base + 2] = 0;
                deltas[base + 3] = 0;
                vec4 sum = vec4(vec3(colorSum) / uColorFixedScale, float(weightSum) / $DELTA_FIXED_SCALE);
                if (uAccumulate != 0) {
                    vec4 current = target[index];
                    target[index] = current + sum;
                } else {
                    target[index] = sum;
                }
            }
        }
    """.trimIndent()

    /** `ResampleToImageDomain` of a 2^-level domain (bilinear) + `AdditiveBlend` into the band. */
    val UPSAMPLE_ADD_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) readonly buffer Source { vec4 source[]; };
        layout(std430, binding = 1) buffer Band { vec4 band[]; };

        uniform int uWidth;
        uniform int uStripRow;
        uniform int uStripRows;
        uniform int uSourceWidth;
        uniform int uSourceRow;
        uniform int uSourceRows;
        uniform float uScale;

        vec4 fetchSource(int x, int y) {
            int cx = clamp(x, 0, uSourceWidth - 1);
            int cy = clamp(y, uSourceRow, uSourceRow + uSourceRows - 1) - uSourceRow;
            vec4 value = source[cy * uSourceWidth + cx];
            return value;
        }

        void main() {
            int x = int(gl_GlobalInvocationID.x);
            int row = int(gl_GlobalInvocationID.y);
            if (x >= uWidth || row >= uStripRows) return;
            vec2 position = (vec2(x, uStripRow + row) + 0.5) * uScale - 0.5;
            ivec2 base = ivec2(floor(position));
            vec2 f = position - vec2(base);
            vec4 top = mix(fetchSource(base.x, base.y), fetchSource(base.x + 1, base.y), f.x);
            vec4 bottom = mix(fetchSource(base.x, base.y + 1), fetchSource(base.x + 1, base.y + 1), f.x);
            int index = row * uWidth + x;
            vec4 current = band[index];
            band[index] = current + mix(top, bottom, f.y);
        }
    """.trimIndent()

    /**
     * `AlphaBlendRev`: front-to-back over of one band, alpha = min(1, W * gain),
     * colour normalized by max(W * gain, 1) and by its largest channel if
     * it exceeds one. The band accumulator is cleared.
     */
    val ALPHA_BLEND_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) buffer Band { vec4 band[]; };
        layout(std430, binding = 1) buffer Scene { vec4 scene[]; };

        uniform int uWidth;
        uniform int uRows;
        uniform float uGain;

        void main() {
            int x = int(gl_GlobalInvocationID.x);
            int row = int(gl_GlobalInvocationID.y);
            if (x >= uWidth || row >= uRows) return;
            int index = row * uWidth + x;
            vec4 layer = band[index];
            band[index] = vec4(0.0);
            float alpha = layer.w * uGain;
            vec3 color = layer.rgb * uGain / max(alpha, 1.0);
            color /= max(1.0, max(color.r, max(color.g, color.b)));
            vec4 current = scene[index];
            current.rgb += color * (1.0 - current.a);
            current.a += min(alpha, 1.0) * (1.0 - current.a);
            scene[index] = current;
        }
    """.trimIndent()

    /** Place the premultiplied sharp original between blurred foreground and background. */
    val SHARP_BLEND_COMPUTE_SHADER = """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) buffer Scene { vec4 scene[]; };
        uniform sampler2D uOriginalTexture;
        uniform sampler2D uCocTexture;
        uniform int uWidth;
        uniform int uStripRow;
        uniform int uRows;

        $LINEAR_FUNCTIONS

        void main() {
            ivec2 p = ivec2(gl_GlobalInvocationID.xy);
            if (p.x >= uWidth || p.y >= uRows) return;
            int index = p.y * uWidth + p.x;
            p.y += uStripRow;
            float sharp = texelFetch(uCocTexture, p, 0).g;
            vec4 current = scene[index];
            float opacity = (1.0 - current.a) * sharp;
            vec3 color = toLinear(texelFetch(uOriginalTexture, p, 0).rgb);
            scene[index] = current + vec4(color * opacity, opacity);
        }
    """.trimIndent()

    /** AlphaNormalizeScene writes final output and clears the strip accumulator. */
    fun storeComputeShader(halfFloatOutput: Boolean): String {
        val format = if (halfFloatOutput) "rgba16f" else "rgba8"
        return """#version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        layout(local_size_x = 8, local_size_y = 8) in;

        layout(std430, binding = 0) buffer Scene { vec4 scene[]; };
        layout($format, binding = 0) writeonly uniform highp image2D uOutputImage;

        uniform sampler2D uOriginalTexture;
        uniform int uLinearInput;
        uniform int uWidth;
        uniform int uStripRow;
        uniform int uRows;

        void main() {
            int x = int(gl_GlobalInvocationID.x);
            int row = int(gl_GlobalInvocationID.y);
            if (x >= uWidth || row >= uRows) return;
            int index = row * uWidth + x;
            vec4 value = scene[index];
            vec3 linear = value.rgb / (value.a + 0.000001);
            vec3 encoded = uLinearInput != 0 ? linear
                : pow(clamp(linear, 0.0, 1.0), vec3(1.0 / 2.2));
            ivec2 pixel = ivec2(x, uStripRow + row);
            float alpha = texelFetch(uOriginalTexture, pixel, 0).a;
            imageStore(uOutputImage, pixel, vec4(encoded, alpha));
            scene[index] = vec4(0.0);
        }
        """.trimIndent()
    }

    /** Clears an SSBO of 32-bit words. */
    val CLEAR_COMPUTE_SHADER = """#version 310 es
        precision highp int;
        layout(local_size_x = 128) in;

        layout(std430, binding = 0) writeonly buffer Words { uint words[]; };
        uniform int uCount;

        void main() {
            int index = int(gl_GlobalInvocationID.x);
            if (index < uCount) words[index] = 0u;
        }
    """.trimIndent()

}
