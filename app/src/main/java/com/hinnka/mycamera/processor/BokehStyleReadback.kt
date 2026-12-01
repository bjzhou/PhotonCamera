package com.hinnka.mycamera.processor

import android.util.Half
import java.nio.IntBuffer

/** Packed GPU input to the CPU highlight planners. Each occupied 8x8 tile is emitted once. */
internal class BokehStyleReadback(
    private val words: IntBuffer,
    private val width: Int,
    height: Int,
    private val bubble: Boolean,
    private val halfFloat: Boolean,
    private val occupiedTiles: Int,
) {
    val pixelCount = width * height
    private val groupsX = GlesComputeWorkGroup.imageGroupCount(width)
    private val depthStride = (width + 1) / 2
    private val tileStride = tileWords(halfFloat)
    private val firstTile = HEADER_WORDS + depthWords(width, height, bubble)
    private val classification = IntArray(firstTile - HEADER_WORDS)
    private val tileOffsets = IntArray(groupsX * GlesComputeWorkGroup.imageGroupCount(height))

    init {
        words.position(HEADER_WORDS)
        words.get(classification)
        for (tile in 0 until occupiedTiles) {
            val offset = firstTile + tile * tileStride
            tileOffsets[words[offset]] = offset + 1
        }
    }

    fun forEachSource(action: (pixel: Int, sourceOffset: Int) -> Unit) {
        val pixelWords = if (halfFloat) 2 else 1
        for (tile in 0 until occupiedTiles) {
            val offset = firstTile + tile * tileStride
            val tileIndex = words[offset]
            val left = tileIndex % groupsX * TILE_SIZE
            val bottom = tileIndex / groupsX * TILE_SIZE
            for (lane in 0 until TILE_PIXELS) {
                val source = offset + 1 + lane * pixelWords
                // The shader writes zero for inactive cells and for lanes outside the image.
                val active = if (halfFloat) words[source + 1] ushr 16 else words[source] ushr 24
                if (active != 0) {
                    val pixel = (bottom + lane / TILE_SIZE) * width + left + lane % TILE_SIZE
                    action(pixel, source)
                }
            }
        }
    }

    fun sourceOffset(pixel: Int): Int {
        val x = pixel % width
        val y = pixel / width
        val tile = y / TILE_SIZE * groupsX + x / TILE_SIZE
        val lane = y % TILE_SIZE * TILE_SIZE + x % TILE_SIZE
        return tileOffsets[tile] + lane * (if (halfFloat) 2 else 1)
    }

    fun channel(sourceOffset: Int, component: Int): Float {
        if (!halfFloat) return (words[sourceOffset] ushr (component * 8) and 0xff) / 255f
        val value = Half.toFloat((words[sourceOffset + component / 2] ushr (component % 2 * 16)).toShort())
        return if (value.isFinite()) value.coerceAtLeast(0f) else 0f
    }

    fun bubbleDepth(sourceOffset: Int): Int = words[sourceOffset + 1] ushr 16 and 0xff

    /** Swirl's full-resolution-in-working-space classification, with depth low and coverage high. */
    fun swirlClassification(x: Int, y: Int): Int {
        val word = classification[y * depthStride + x / 2]
        return word ushr (x % 2 * 16) and 0xffff
    }

    companion object {
        const val HEADER_WORDS = 1
        private const val TILE_SIZE = GlesComputeWorkGroup.IMAGE_TILE_SIZE
        private const val TILE_PIXELS = TILE_SIZE * TILE_SIZE

        fun tileWords(halfFloat: Boolean) = 1 + TILE_PIXELS * (if (halfFloat) 2 else 1)

        fun depthWords(width: Int, height: Int, bubble: Boolean) =
            if (bubble) 0 else ((width + 1) / 2) * height

        fun computeShader(bubble: Boolean, halfFloat: Boolean) = """#version 310 es
            precision highp float;
            precision highp int;
            precision highp sampler2D;
            layout(local_size_x = $TILE_SIZE, local_size_y = $TILE_SIZE) in;
            layout(std430, binding = 0) buffer Readback { uint tileCount; uint words[]; };
            uniform sampler2D uSourceTexture;
            uniform sampler2D uClassificationTexture;
            uniform int uGroupRowOffset;
            shared uint tileActive;
            shared uint tileOffset;

            void main() {
                ivec2 size = textureSize(uSourceTexture, 0);
                ivec2 p = ivec2(gl_GlobalInvocationID.xy) + ivec2(0, uGroupRowOffset * $TILE_SIZE);
                bool valid = all(lessThan(p, size));
                uint lane = gl_LocalInvocationIndex;
                if (lane == 0u) tileActive = 0u;
                barrier();

                vec4 source = valid ? texelFetch(uSourceTexture, p, 0) : vec4(0.0);
                bool activePixel = !isinf(source.a) && ${if (bubble) "source.a > 0.0" else "source.a >= ${BokehHighlightPlanner.HIGHLIGHT_MASK_THRESHOLD}"};
                if (activePixel) atomicOr(tileActive, 1u);
                int depthStride = (size.x + 1) / 2;
                ${if (bubble) "" else """
                // Swirl tests depth and mask across the entire aperture, including outside source tiles.
                if (valid && (p.x & 1) == 0) {
                    vec2 first = texelFetch(uClassificationTexture, p, 0).rg;
                    vec2 second = p.x + 1 < size.x ? texelFetch(uClassificationTexture, p + ivec2(1, 0), 0).rg : vec2(0.0);
                    words[p.y * depthStride + p.x / 2] = packUnorm4x8(vec4(first, second));
                }
                """.trimIndent()}
                barrier();
                if (tileActive == 0u) return;

                if (lane == 0u) {
                    tileOffset = ${if (bubble) "0u" else "uint(depthStride * size.y)"} + atomicAdd(tileCount, 1u) * ${tileWords(halfFloat)}u;
                    words[tileOffset] = (gl_WorkGroupID.y + uint(uGroupRowOffset)) * gl_NumWorkGroups.x + gl_WorkGroupID.x;
                }
                barrier();
                ${when {
                    bubble -> """
                        uint depthAndMembership = 0u;
                        if (activePixel) {
                            float depth = texelFetch(uClassificationTexture, p, 0).r;
                            depthAndMembership = (packUnorm4x8(vec4(depth, 0.0, 0.0, 0.0)) | 0x100u) << 16;
                        }
                        uint offset = tileOffset + 1u + lane * 2u;
                        words[offset] = activePixel ? packHalf2x16(source.rg) : 0u;
                        words[offset + 1u] = activePixel ? packHalf2x16(vec2(source.b, 0.0)) | depthAndMembership : 0u;
                    """.trimIndent()
                    halfFloat -> """
                        uint offset = tileOffset + 1u + lane * 2u;
                        words[offset] = activePixel ? packHalf2x16(source.rg) : 0u;
                        words[offset + 1u] = activePixel ? packHalf2x16(source.ba) : 0u;
                    """.trimIndent()
                    else -> "words[tileOffset + 1u + lane] = activePixel ? packUnorm4x8(source) : 0u;"
                }}
            }
        """.trimIndent()
    }
}
