package com.hinnka.mycamera.processor

/** MGC V25 DetectRaw16Max2HotPixelsHalide, with one output lane per sensor sample. */
internal object GlesMgcRawHotPixelShaders {
    val detectMax2 = """
        #version 310 es
        precision highp int;
        precision highp usampler2D;
        precision highp uimage2D;

        layout(local_size_x = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE}, local_size_y = ${GlesComputeWorkGroup.IMAGE_TILE_SIZE}) in;
        uniform highp usampler2D uRawTexture;
        layout(rgba8ui, binding = 0) writeonly uniform highp uimage2D uHotPixelMask;
        layout(std430, binding = 0) buffer HotPixelList {
            uint count;
            uint coords[];
        } uHotPixelList;
        uniform ivec2 uImageSize;
        uniform uint uWhiteLevel;
        uniform uvec4 uPhaseBlack;
        uniform uvec4 uPhaseGainQ8;
        uniform uvec4 uPhaseThresholdOffsetQ8;
        uniform uint uMaxSparseCount;
        const uint THRESHOLD_SCALE_Q8 = 640u;
        const ivec2 NEIGHBORS[12] = ivec2[12](
            ivec2(-1, -1), ivec2( 0, -1), ivec2( 1, -1),
            ivec2(-1,  0),               ivec2( 1,  0),
            ivec2(-1,  1), ivec2( 0,  1), ivec2( 1,  1),
            ivec2(-2,  0), ivec2( 2,  0), ivec2( 0, -2), ivec2(0, 2)
        );

        int phaseAt(ivec2 p) {
            return (p.x & 1) + 2 * (p.y & 1);
        }

        uint signalAt(ivec2 p) {
            if (any(lessThan(p, ivec2(0))) || any(greaterThanEqual(p, uImageSize))) {
                return 0u;
            }
            uint raw = texelFetch(uRawTexture, p, 0).r;
            int phase = phaseAt(p);
            uint black = uPhaseBlack[phase];
            uint signal = max(raw, black) - black;
            return min((signal * uPhaseGainQ8[phase]) >> 8, uWhiteLevel);
        }

        bool isHotPixel(ivec2 p) {
            uint largest = 0u;
            uint secondLargest = 0u;
            for (int i = 0; i < 12; ++i) {
                uint neighbor = signalAt(p + NEIGHBORS[i]);
                secondLargest = max(secondLargest, min(largest, neighbor));
                largest = max(largest, neighbor);
            }
            uint threshold = secondLargest * THRESHOLD_SCALE_Q8 +
                uPhaseThresholdOffsetQ8[phaseAt(p)];
            return (signalAt(p) << 8) > threshold;
        }

        void main() {
            ivec2 packedCoord = ivec2(gl_GlobalInvocationID.xy);
            if (packedCoord.x >= (uImageSize.x + 3) / 4 || packedCoord.y >= uImageSize.y) return;
            uvec4 mask = uvec4(0u);
            for (int lane = 0; lane < 4; ++lane) {
                ivec2 p = ivec2(packedCoord.x * 4 + lane, packedCoord.y);
                if (p.x < uImageSize.x && isHotPixel(p)) {
                    mask[lane] = 255u;
                    if (uMaxSparseCount > 0u) {
                        uint idx = atomicAdd(uHotPixelList.count, 1u);
                        if (idx < uMaxSparseCount) {
                            uHotPixelList.coords[idx] = (uint(p.y) << 16u) | uint(p.x);
                        }
                    }
                }
            }
            imageStore(uHotPixelMask, packedCoord, mask);
        }
    """.trimIndent()

    /**
     * Evaluates the exact same same-CFA median replacement as [RawHotPixelShaders.SUPPRESS],
     * but only for the detected sparse hot-pixel coordinates. Results are written to a separate
     * SSBO so the subsequent GL_POINTS scatter pass never samples its render target.
     */
    val sparseRepairCompute = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp usampler2D;

        layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;
        layout(std430, binding = 0) readonly buffer HotPixelList {
            uint count;
            uint coords[];
        } uHotPixelList;
        layout(std430, binding = 1) writeonly buffer HotPixelRepaired {
            uint values[];
        } uRepaired;

        uniform highp usampler2D uRaw;
        uniform highp usampler2D uHotPixelMask;
        uniform ivec2 uImageSize;
        uniform int uCount;

        const int NEIGHBOR_COUNT = 12;
        const int CARDINAL_COUNT = 4;
        const ivec2 SAME_CFA_OFFSETS[NEIGHBOR_COUNT] = ivec2[NEIGHBOR_COUNT](
            ivec2(-2,  0), ivec2( 2,  0),
            ivec2( 0, -2), ivec2( 0,  2),
            ivec2(-2, -2), ivec2( 2, -2),
            ivec2(-2,  2), ivec2( 2,  2),
            ivec2(-4,  0), ivec2( 4,  0),
            ivec2( 0, -4), ivec2( 0,  4)
        );

        bool inside(ivec2 coord) {
            return all(greaterThanEqual(coord, ivec2(0))) && all(lessThan(coord, uImageSize));
        }

        bool maskedAt(ivec2 coord) {
            uvec4 packedMask = texelFetch(uHotPixelMask, ivec2(coord.x >> 2, coord.y), 0);
            return packedMask[coord.x & 3] != 0u;
        }

        uint medianOf(inout uint values[NEIGHBOR_COUNT], int count) {
            for (int i = 1; i < count; ++i) {
                uint value = values[i];
                int j = i - 1;
                while (j >= 0 && values[j] > value) {
                    values[j + 1] = values[j];
                    j -= 1;
                }
                values[j + 1] = value;
            }
            int middle = count / 2;
            if ((count & 1) != 0) return values[middle];
            return (values[middle - 1] + values[middle] + 1u) >> 1;
        }

        void main() {
            int idx = int(gl_GlobalInvocationID.x);
            if (idx >= uCount) return;
            uint packed = uHotPixelList.coords[idx];
            ivec2 coord = ivec2(int(packed & 0xFFFFu), int(packed >> 16u));
            uint original = texelFetch(uRaw, coord, 0).r;

            uint values[NEIGHBOR_COUNT];
            int count = 0;
            for (int i = 0; i < CARDINAL_COUNT; ++i) {
                ivec2 neighbor = coord + SAME_CFA_OFFSETS[i];
                if (inside(neighbor) && !maskedAt(neighbor)) {
                    values[count] = texelFetch(uRaw, neighbor, 0).r;
                    count += 1;
                }
            }
            if (count == 0) {
                for (int i = CARDINAL_COUNT; i < NEIGHBOR_COUNT; ++i) {
                    ivec2 neighbor = coord + SAME_CFA_OFFSETS[i];
                    if (inside(neighbor) && !maskedAt(neighbor)) {
                        values[count] = texelFetch(uRaw, neighbor, 0).r;
                        count += 1;
                    }
                }
            }
            uRepaired.values[idx] = count == 0 ? original : medianOf(values, count);
        }
    """.trimIndent()

    /**
     * Scatters repaired uint16 codes back onto the target R16UI texture via VBO-backed GL_POINTS.
     * Uses vertex attributes rather than vertex-stage SSBOs so it works when
     * GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS is 0.
     */
    val sparseScatterVertex = """
        #version 300 es
        precision highp float;
        precision highp int;
        layout(location = 0) in uint aPackedCoord;
        layout(location = 1) in uint aRepairedValue;
        uniform ivec2 uImageSize;
        flat out uint vRepairedValue;

        void main() {
            int x = int(aPackedCoord & 0xFFFFu);
            int y = int(aPackedCoord >> 16u);
            vec2 center = vec2(float(x) + 0.5, float(y) + 0.5);
            vec2 ndc = (center / vec2(uImageSize)) * 2.0 - 1.0;
            gl_Position = vec4(ndc, 0.0, 1.0);
            gl_PointSize = 1.0;
            vRepairedValue = aRepairedValue;
        }
    """.trimIndent()

    val sparseScatterFragment = """
        #version 300 es
        precision highp float;
        precision highp int;
        flat in uint vRepairedValue;
        layout(location = 0) out highp uint oRaw;

        void main() {
            oRaw = vRepairedValue;
        }
    """.trimIndent()
}
