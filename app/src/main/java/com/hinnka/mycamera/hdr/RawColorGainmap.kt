package com.hinnka.mycamera.hdr

import android.util.Half
import java.nio.ByteBuffer
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/** Matches a developed SDR/HDR pair in linear sRGB and encodes the remaining RGB difference. */
internal object RawColorGainmap {
    /** ISO 21496-1 / Ultra HDR offset for 3-channel RGB gainmaps; stabilizes log ratios near black. */
    const val COLOR_OFFSET = 1f / 64f
    /** Small offset for 1-channel luminance gainmaps so saturated zero channels stay unlifted. */
    const val SCALAR_OFFSET = RawGainmapMath.OFFSET
    const val MIN_RESIDUAL_EV = -2f
    const val MAX_RESIDUAL_EV = 4f
    const val FIT_SIZE = 64
    const val REDUCTION_BLOCK = 8

    private const val POWER = 1.0 / 2.2
    private const val MIN_SDR_ANCHOR = 0.012f
    private const val MAX_SDR_ANCHOR = 0.55f
    private const val MIN_HDR_ANCHOR = 0.003f
    private const val MIN_RANGE_EV = 1f / 256f
    private const val INVALID_SAMPLE_EV = 128f

    fun hasAlignedGeometry(sdrWidth: Int, sdrHeight: Int, hdrWidth: Int, hdrHeight: Int): Boolean {
        val width = (sdrWidth + 1) / 2
        val height = (sdrHeight + 1) / 2
        if (hdrWidth == width && hdrHeight == height) return true
        // A normalized gallery rendition can differ by a pixel on either axis after resizing.
        val crossError = abs(sdrWidth.toLong() * hdrHeight - sdrHeight.toLong() * hdrWidth)
        return crossError <= maxOf(sdrWidth, sdrHeight, hdrWidth, hdrHeight).toLong()
    }

    fun fitExposure(pixels: ByteBuffer, count: Int): Float {
        val differences = FloatArray(count)
        var accepted = 0
        for (pixel in 0 until count) {
            val sdr = halfAt(pixels, pixel * 4)
            val hdr = halfAt(pixels, pixel * 4 + 2)
            if (sdr in MIN_SDR_ANCHOR..MAX_SDR_ANCHOR && hdr.isFinite() && hdr >= MIN_HDR_ANCHOR) {
                differences[accepted++] = log2(sdr / hdr)
            }
        }
        if (accepted < minOf(12, count)) return 1f
        Arrays.sort(differences, 0, accepted)
        val median = (differences[(accepted - 1) / 2] + differences[accepted / 2]) * 0.5f
        val initialExposure = 2f.pow(median)

        var sdrPower = 0.0
        var hdrPower = 0.0
        for (pixel in 0 until count) {
            val sdr = halfAt(pixels, pixel * 4)
            val hdr = halfAt(pixels, pixel * 4 + 2)
            if (sdr !in MIN_SDR_ANCHOR..MAX_SDR_ANCHOR || !hdr.isFinite() || hdr < MIN_HDR_ANCHOR) continue

            // After exposure registration, reject highlights that the SDR shoulder pushed into
            // midtones. The ratio weight also rejects texture/geometry mismatches and deep noise.
            val projectedHdr = hdr * initialExposure
            val weight = smoothStep(MIN_SDR_ANCHOR, 0.055f, sdr) *
                (1f - smoothStep(0.32f, MAX_SDR_ANCHOR, sdr)) *
                (1f - smoothStep(0.42f, 0.70f, projectedHdr)) *
                (1f - smoothStep(0.35f, 1.35f, abs(log2(sdr / hdr) - median)))
            if (weight > 0f) {
                sdrPower += weight * sdr.toDouble().pow(POWER)
                hdrPower += weight * hdr.toDouble().pow(POWER)
            }
        }
        return if (hdrPower > 0.0) (sdrPower / hdrPower).pow(1.0 / POWER).toFloat() else 1f
    }

    fun readRange(pixels: ByteBuffer): Range? {
        val lo = halfAt(pixels, 0)
        val hi = halfAt(pixels, 2)
        val peak = halfAt(pixels, 4)
        if (!lo.isFinite() || !hi.isFinite() || !peak.isFinite() || peak >= INVALID_SAMPLE_EV) return null
        val minEv = minOf(lo, 0f)
        return Range(minEv, maxOf(hi, 0f, minEv + MIN_RANGE_EV), maxOf(1.01f, 2f.pow(peak)))
    }

    data class Range(val minEv: Float, val maxEv: Float, val fullDisplayRatio: Float) {
        val minRatio: Float get() = 2f.pow(minEv)
        val maxRatio: Float get() = 2f.pow(maxEv)
    }

    private fun halfAt(bytes: ByteBuffer, offset: Int): Float {
        val bits = (bytes.get(offset).toInt() and 0xff) or ((bytes.get(offset + 1).toInt() and 0xff) shl 8)
        return Half.toFloat(bits.toShort())
    }

    private fun smoothStep(low: Float, high: Float, input: Float): Float {
        val t = ((input - low) / (high - low)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private const val PAIR_FUNCTIONS = """
        uniform highp sampler2D uSdr;
        uniform highp sampler2D uHdr;
        uniform ivec2 uGridSize;
        uniform ivec2 uDrawSize;

        vec3 toLinear(vec3 encoded) {
            vec3 clamped = clamp(encoded, 0.0, 1.0);
            return mix(clamped / 12.92, pow((clamped + 0.055) / 1.055, vec3(2.4)),
                greaterThan(clamped, vec3(0.04045)));
        }

        float luma(vec3 rgb) {
            return dot(rgb, vec3(0.2126, 0.7152, 0.0722));
        }

        float peak(vec3 rgb) {
            return max(rgb.r, max(rgb.g, rgb.b));
        }

        vec3 toBasePrimaries(vec3 rgb) {
            float low = min(rgb.r, min(rgb.g, rgb.b));
            if (low >= 0.0) return rgb;
            float y = luma(rgb);
            if (y <= 0.0) return vec3(0.0);
            // Positive-light colors outside the base gamut move along the same-Y chroma ray.
            // At its boundary the smallest channel is zero. Do not limit the HDR peak here.
            return max(mix(vec3(y), rgb, y / (y - low)), vec3(0.0));
        }

        bool finiteColor(vec3 rgb) {
            return !any(isnan(rgb)) && !any(isinf(rgb));
        }

        vec4 packHalfPair(vec2 pair) {
            uint bits = packHalf2x16(pair);
            uvec4 bytes = (uvec4(bits) >> uvec4(0u, 8u, 16u, 24u)) & 255u;
            return vec4(bytes) / 255.0;
        }

        void readPair(out vec3 sdr, out vec3 hdr) {
            // Upload and readback use Bitmap row order. Both intermediate textures use the same
            // order, with integer coordinates throughout the 2x2 reduction on odd-sized images.
            ivec2 p = ivec2(gl_FragCoord.xy);
            if (any(notEqual(uDrawSize, uGridSize))) {
                p = min(ivec2((vec2(p) + 0.5) * vec2(uGridSize) / vec2(uDrawSize)), uGridSize - 1);
            }
            ivec2 sdrSize = textureSize(uSdr, 0);
            ivec2 hdrSize = textureSize(uHdr, 0);
            ivec2 begin = 2 * p;
            ivec2 end = min(begin + 2, sdrSize);
            bool sameResolution = all(equal(sdrSize, hdrSize));
            sdr = vec3(0.0);
            hdr = vec3(0.0);
            for (int y = begin.y; y < end.y; ++y) {
                for (int x = begin.x; x < end.x; ++x) {
                    ivec2 position = ivec2(x, y);
                    sdr += toLinear(texelFetch(uSdr, position, 0).rgb);
                    if (sameResolution) hdr += texelFetch(uHdr, position, 0).rgb;
                }
            }
            float area = float((end.x - begin.x) * (end.y - begin.y));
            sdr /= area;
            if (sameResolution) {
                hdr /= area;
            } else if (all(equal(hdrSize, uGridSize))) {
                // The stored linear RGB sidecar was already reduced on the exact same grid.
                hdr = texelFetch(uHdr, p, 0).rgb;
            } else {
                // Gallery may scale the SDR bitmap independently. Apply the same normalized
                // rectangle to the HDR reference, including partial source-pixel coverage.
                vec2 scale = vec2(hdrSize) / vec2(sdrSize);
                vec2 lo = vec2(begin) * scale;
                vec2 hi = min(vec2(end) * scale, vec2(hdrSize));
                ivec2 loPixel = ivec2(floor(lo));
                ivec2 hiPixel = min(ivec2(ceil(hi)), hdrSize);
                for (int y = loPixel.y; y < hiPixel.y; ++y) {
                    float wy = min(hi.y, float(y + 1)) - max(lo.y, float(y));
                    for (int x = loPixel.x; x < hiPixel.x; ++x) {
                        float wx = min(hi.x, float(x + 1)) - max(lo.x, float(x));
                        hdr += texelFetch(uHdr, ivec2(x, y), 0).rgb * (wx * wy);
                    }
                }
                hdr /= (hi.x - lo.x) * (hi.y - lo.y);
            }
        }
    """

    val EXPOSURE_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp int;
        out vec4 fragColor;
        $PAIR_FUNCTIONS

        void main() {
            vec3 sdr;
            vec3 hdr;
            readPair(sdr, hdr);
            bool eligible = peak(sdr) < 0.98 && finiteColor(hdr) && min(hdr.r, min(hdr.g, hdr.b)) >= 0.0;
            vec2 levels = eligible ? vec2(luma(sdr), luma(hdr)) : vec2(0.0);
            fragColor = packHalfPair(levels);
        }
    """.trimIndent()

    val RESIDUAL_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp int;
        uniform float uExposure;
        uniform float uStrength;
        uniform float uOffset;
        uniform int uScalarMode;
        out vec4 fragColor;
        $PAIR_FUNCTIONS

        void main() {
            vec3 sdr;
            vec3 hdr;
            readPair(sdr, hdr);
            if (!finiteColor(hdr)) {
                fragColor = vec4(0.0, 0.0, 0.0, $INVALID_SAMPLE_EV);
                return;
            }
            vec3 hdrTarget = toBasePrimaries(hdr * uExposure);
            if (uStrength <= 1.0) {
                hdr = mix(sdr, hdrTarget, uStrength);
            } else {
                float sdrY = luma(sdr);
                float hdrY = luma(hdrTarget);
                if (hdrY > sdrY) {
                    float baseRatio = (hdrY + uOffset) / (sdrY + uOffset);
                    float boostedRatio = 1.0 + (baseRatio - 1.0) * uStrength;
                    hdr = hdrTarget * (boostedRatio / baseRatio);
                } else {
                    hdr = hdrTarget;
                }
            }
            vec3 residual;
            vec3 clampedHdr;
            if (uScalarMode != 0) {
                float lumaResidual = clamp(
                    log2((luma(hdr) + uOffset) / (luma(sdr) + uOffset)),
                    $MIN_RESIDUAL_EV,
                    $MAX_RESIDUAL_EV
                );
                residual = vec3(lumaResidual);
                clampedHdr = max((sdr + uOffset) * exp2(lumaResidual) - uOffset, vec3(0.0));
            } else {
                residual = clamp(
                    log2((hdr + uOffset) / (sdr + uOffset)),
                    vec3($MIN_RESIDUAL_EV),
                    vec3($MAX_RESIDUAL_EV)
                );
                clampedHdr = max((sdr + uOffset) * exp2(residual) - uOffset, vec3(0.0));
            }
            // The maximum component of the reconstructed HDR endpoint governs full-display
            // headroom. Storing the peak in stops avoids half-float overflow for bright sources.
            fragColor = vec4(residual, log2(max(peak(clampedHdr), 1.0)));
        }
    """.trimIndent()

    val RANGE_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp int;
        uniform highp sampler2D uSource;
        uniform int uReadResidual;
        out vec4 fragColor;

        void main() {
            ivec2 begin = ivec2(gl_FragCoord.xy) * $REDUCTION_BLOCK;
            ivec2 end = min(begin + $REDUCTION_BLOCK, textureSize(uSource, 0));
            vec3 result = vec3(0.0);
            for (int y = begin.y; y < end.y; ++y) {
                for (int x = begin.x; x < end.x; ++x) {
                    vec4 sampleValue = texelFetch(uSource, ivec2(x, y), 0);
                    vec3 stats = uReadResidual != 0
                        ? vec3(min(sampleValue.r, min(sampleValue.g, sampleValue.b)),
                               max(sampleValue.r, max(sampleValue.g, sampleValue.b)), sampleValue.a)
                        : sampleValue.rgb;
                    result = vec3(min(result.x, stats.x), max(result.yz, stats.yz));
                }
            }
            fragColor = vec4(result, 1.0);
        }
    """.trimIndent()

    val RANGE_READBACK_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp int;
        uniform highp sampler2D uSource;
        out vec4 fragColor;

        void main() {
            vec3 range = texelFetch(uSource, ivec2(0), 0).rgb;
            uint bits = packHalf2x16(int(gl_FragCoord.x) == 0 ? range.xy : vec2(range.z, 0.0));
            uvec4 bytes = (uvec4(bits) >> uvec4(0u, 8u, 16u, 24u)) & 255u;
            fragColor = vec4(bytes) / 255.0;
        }
    """.trimIndent()

    val ENCODE_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp int;
        uniform highp sampler2D uSource;
        uniform vec2 uGainRange;
        out vec4 fragColor;

        void main() {
            vec3 residual = texelFetch(uSource, ivec2(gl_FragCoord.xy), 0).rgb;
            // Achromatic IGN dithering breaks 8-bit iso-contours while preserving R == G == B.
            float ign = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
            float dither = (ign - 0.5) * (0.98 / 255.0);
            vec3 normalized = (residual - uGainRange.x) / (uGainRange.y - uGainRange.x) + dither;
            fragColor = vec4(clamp(normalized, 0.0, 1.0), 1.0);
        }
    """.trimIndent()

    val PACK_ALPHA_FRAGMENT = """
        #version 300 es
        precision highp float;
        precision highp int;
        uniform highp sampler2D uSource;
        uniform ivec2 uSourceSize;
        uniform int uPackedWidth;
        uniform int uRowBytes;
        out vec4 fragColor;

        float readBitmapByte(ivec2 packedPosition, int lane) {
            int row = packedPosition.y;
            int column = packedPosition.x * 4 + lane;
            int packedRowBytes = uPackedWidth * 4;
            if (uRowBytes != packedRowBytes) {
                int byteIndex = row * packedRowBytes + column;
                row = byteIndex / uRowBytes;
                column = byteIndex - row * uRowBytes;
            }
            if (row >= uSourceSize.y || column >= uSourceSize.x) return 0.0;
            return texelFetch(uSource, ivec2(column, row), 0).r;
        }

        void main() {
            ivec2 position = ivec2(gl_FragCoord.xy);
            fragColor = vec4(
                readBitmapByte(position, 0),
                readBitmapByte(position, 1),
                readBitmapByte(position, 2),
                readBitmapByte(position, 3)
            );
        }
    """.trimIndent()
}
