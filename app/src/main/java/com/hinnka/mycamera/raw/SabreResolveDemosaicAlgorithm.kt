package com.hinnka.mycamera.raw

import android.opengl.GLES30
import android.opengl.GLES31
import com.hinnka.mycamera.processor.GlesComputeWorkGroup
import com.hinnka.mycamera.processor.GlesGpuScheduler
import com.hinnka.mycamera.processor.GlesMgcGreenDemosaicShaders
import com.hinnka.mycamera.utils.PLog

/**
 * Single-frame standard-Bayer Sabre Resolve demosaic shaders.
 *
 * Uses the continuous-weight directional green reconstruction and ratio-corrected chroma
 * interpolation from [GlesMgcGreenDemosaicShaders], operating on a virtual RGGB plane
 * padded by [GlesMgcGreenDemosaicShaders.PLANE_PADDING] on each side.
 */
internal object SabreResolveDemosaicShaders {
    private const val PLANE_PADDING = GlesMgcGreenDemosaicShaders.PLANE_PADDING

    private val commonOps = """
        const int PLANE_PADDING = $PLANE_PADDING;

        int shadd(int a, int b) { return (a + b) >> 1; }
        int srhadd(int a, int b) { return (a + b + 1) >> 1; }
        int sabd(int a, int b) { return abs(a - b); }
        int u16(int v) { return v & 0xffff; }
        int urhadd(int a, int b) { return (a + b + 1) >> 1; }

        float secondWeight(vec2 costs) {
            float total = costs.x + costs.y;
            return total > 0.0 ? costs.x / total : 0.5;
        }

        int ig2(int costX, int costY, int x, int y) {
            vec2 costs = vec2(costX, costY);
            return int(round(mix(float(x), float(y), secondWeight(costs * costs))));
        }

        int ratioCorrectPair(ivec2 costs, ivec2 samples, int centerGuide, ivec2 guides) {
            float weight = secondWeight(vec2(costs));
            float sampleValue = mix(float(samples.x), float(samples.y), weight);
            float guide = mix(float(guides.x), float(guides.y), weight);
            float slope = sampleValue / max(1.0, max(sampleValue, guide));
            float estimate = sampleValue + slope * (float(centerGuide) - guide);
            return int(round(clamp(estimate, 0.0, 32767.0)));
        }
    """.trimIndent()

    /**
     * Pass 1: Normalize packed RGBA16UI RAW, apply CFA-aware LSC, calculation WB, optional
     * opposed-color highlight reconstruction, neutral-white ceiling clamping, and quantize into
     * the padded virtual-RGGB R32I plane.
     */
    val PREPARE_CONVERT = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp usampler2D;
        precision highp iimage2D;

        layout(local_size_x = 8, local_size_y = 8) in;

        layout(binding = 0) uniform highp usampler2D uRawTexture;
        layout(binding = 1) uniform highp sampler2D uLensShadingMap;
        layout(r32i, binding = 0) writeonly uniform highp iimage2D outConverted;

        uniform ivec2 uImageSize;
        uniform ivec2 uFullImageSize;
        uniform ivec2 uGlobalOrigin;
        uniform ivec2 uPlaneSize;
        uniform ivec2 uPhaseOffset;
        uniform int uCfaPattern;
        uniform vec4 uBlackLevel;
        uniform float uWhiteLevel;
        uniform vec4 uCalculationGains;
        uniform float uQuantizationScale;
        uniform float uMaxShadedValue;
        uniform float uHighlightClipThreshold;
        uniform float uHighlightCeiling;
        uniform bool uHighlightReconstructionEnabled;
        uniform bool uLensShadingEnabled;
        uniform bool uLensShadingUsesDngGrid;
        uniform vec2 uLensShadingMapSize;
        uniform vec4 uLensShadingGrid;
        uniform vec2 uLensShadingBoundsOrigin;
        uniform vec2 uLensShadingBoundsSize;

        const int PLANE_PADDING = $PLANE_PADDING;

        int colorAt(int pattern, ivec2 p) {
            int index = (p.x & 1) + ((p.y & 1) << 1);
            if (pattern == 0) return index == 0 ? 0 : (index == 3 ? 2 : 1);
            if (pattern == 1) return index == 1 ? 0 : (index == 2 ? 2 : 1);
            if (pattern == 2) return index == 2 ? 0 : (index == 1 ? 2 : 1);
            return index == 3 ? 0 : (index == 0 ? 2 : 1);
        }

        int channelAt(int pattern, ivec2 p) {
            int index = (p.x & 1) + ((p.y & 1) << 1);
            if (pattern == 0) return index;
            if (pattern == 1) {
                if (index == 0) return 1;
                if (index == 1) return 0;
                if (index == 2) return 3;
                return 2;
            }
            if (pattern == 2) {
                if (index == 0) return 2;
                if (index == 1) return 3;
                if (index == 2) return 0;
                return 1;
            }
            if (index == 0) return 3;
            if (index == 1) return 2;
            if (index == 2) return 1;
            return 0;
        }

        int mirrorPairIndex(int index, int extent) {
            if (extent <= 1) return 0;
            int period = 2 * extent;
            int lifted = index < 0 ? index + period * ((period - 1 - index) / period) : index;
            int folded = lifted % period;
            return folded < extent ? folded : period - 1 - folded;
        }

        int mirrorSite(int site, int extent) {
            if (extent <= 1) return 0;
            int pairCount = extent >> 1;
            if (pairCount <= 0) return 0;
            int mirrored = 2 * mirrorPairIndex(site >> 1, pairCount) + (site & 1);
            return clamp(mirrored, 0, extent - 1);
        }

        ivec2 safeCoord(ivec2 p) {
            return ivec2(
                mirrorSite(p.x, uImageSize.x),
                mirrorSite(p.y, uImageSize.y)
            );
        }

        vec4 sampleLensShadingMap(ivec2 p) {
            if (!uLensShadingEnabled) return vec4(1.0);
            ivec2 globalPosition = p + uGlobalOrigin;
            vec2 norm = (vec2(globalPosition) + vec2(0.5)) / vec2(uFullImageSize);
            vec2 uv = norm;
            if (uLensShadingUsesDngGrid) {
                vec2 boundsSize = max(uLensShadingBoundsSize, vec2(1.0));
                norm = (vec2(globalPosition) + vec2(0.5) - uLensShadingBoundsOrigin) / boundsSize;
                vec2 mapIndex = (norm - uLensShadingGrid.xy) /
                    max(uLensShadingGrid.zw, vec2(1e-8));
                uv = (mapIndex + vec2(0.5)) / max(uLensShadingMapSize, vec2(1.0));
            }
            return max(texture(uLensShadingMap, uv), vec4(0.0));
        }

        int lensShadingChannelAt(int channel, ivec2 p) {
            if (uLensShadingUsesDngGrid || channel == 0 || channel == 3) return channel;
            return (p.y & 1) == 0 ? 1 : 2;
        }

        float sensorAt(ivec2 p, int channel) {
            ivec2 q = safeCoord(p);
            uvec4 packedRaw = texelFetch(uRawTexture, ivec2(q.x / 4, q.y), 0);
            uint code = packedRaw[q.x & 3];
            float raw = uintBitsToFloat(0x4B000000u | code) - 8388608.0;
            float black = uBlackLevel[channel];
            return max(raw - black, 0.0) / max(uWhiteLevel - black, 1.0);
        }

        float calculationAt(ivec2 p, int channel) {
            ivec2 q = safeCoord(p);
            vec4 gains = sampleLensShadingMap(q);
            float value = sensorAt(q, channel) * gains[lensShadingChannelAt(channel, q)] *
                max(uCalculationGains[channel], 1e-6);
            return clamp(value, 0.0, uHighlightCeiling);
        }

        float opposedEstimate(ivec2 p, int ownColor, float fallback) {
            vec3 sum = vec3(0.0);
            vec3 count = vec3(0.0);
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    ivec2 q = safeCoord(p + ivec2(dx, dy));
                    int channel = channelAt(uCfaPattern, q);
                    int color = colorAt(uCfaPattern, q);
                    sum[color] += calculationAt(q, channel);
                    count[color] += 1.0;
                }
            }
            const float power = 3.0;
            vec3 roots = pow(max(sum / max(count, vec3(1.0)), vec3(0.0)),
                vec3(1.0 / power));
            float opposed = ownColor == 0 ? 0.5 * (roots.g + roots.b) :
                (ownColor == 1 ? 0.5 * (roots.r + roots.b) : 0.5 * (roots.r + roots.g));
            return max(pow(max(opposed, 0.0), power), fallback);
        }

        void main() {
            ivec2 planeCoord = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(planeCoord, uPlaneSize))) return;

            ivec2 virtualSite = planeCoord - ivec2(PLANE_PADDING);
            ivec2 source = safeCoord(virtualSite - uPhaseOffset);
            int channel = channelAt(uCfaPattern, source);
            int color = colorAt(uCfaPattern, source);
            float sensor = sensorAt(source, channel);
            vec4 shadingMap = sampleLensShadingMap(source);
            float lscGain = shadingMap[lensShadingChannelAt(channel, source)];
            float value = clamp(
                sensor * lscGain * max(uCalculationGains[channel], 1e-6),
                0.0,
                uHighlightCeiling
            );
            if (uHighlightReconstructionEnabled) {
                float clipMask = smoothstep(uHighlightClipThreshold, 1.0, sensor);
                if (clipMask > 0.0) {
                    value = min(mix(value, opposedEstimate(source, color, value), clipMask),
                        uHighlightCeiling);
                }
            }

            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                max(uCalculationGains.r, 1e-6) * shadingMap.r,
                min(greenShading, max(uCalculationGains.a, 1e-6) * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            float scaled = clamp(value, 0.0, ceiling) * uQuantizationScale;
            int quantized = int(clamp(roundEven(scaled), 0.0, 32767.0));
            imageStore(outConverted, planeCoord, ivec4(quantized, 0, 0, 0));
        }
    """.trimIndent()

    /**
     * Pass 2: Sabre continuous-weight directional green reconstruction at R/B sites.
     */
    val GREEN_AT_COLOR = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp iimage2D;

        layout(local_size_x = 8, local_size_y = 8) in;

        layout(r32i, binding = 0) readonly uniform highp iimage2D inConverted;
        layout(r32i, binding = 1) writeonly uniform highp iimage2D outGreen;

        uniform ivec2 uPlaneSize;

        ${commonOps.prependIndent("        ").trimStart()}

        int at(int u, int v) {
            ivec2 p = clamp(
                ivec2(u + PLANE_PADDING, v + PLANE_PADDING),
                ivec2(0),
                uPlaneSize - ivec2(1)
            );
            return imageLoad(inConverted, p).r;
        }

        void main() {
            ivec2 planeCoord = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(planeCoord, uPlaneSize))) return;

            ivec2 virtualSite = planeCoord - ivec2(PLANE_PADDING);
            int u = virtualSite.x;
            int v = virtualSite.y;
            int c = at(u, v);
            if (((u + v) & 1) != 0) {
                imageStore(outGreen, planeCoord, ivec4(c, 0, 0, 0));
                return;
            }
            int cL = at(u - 2, v);
            int cR = at(u + 2, v);
            int cU = at(u, v - 2);
            int cD = at(u, v + 2);
            int gl = at(u - 1, v);
            int gr = at(u + 1, v);
            int gu = at(u, v - 1);
            int gd = at(u, v + 1);
            int ul = at(u - 1, v - 1);
            int ur = at(u + 1, v - 1);
            int dl = at(u - 1, v + 1);
            int dr = at(u + 1, v + 1);

            int eH = srhadd(shadd(gl, gr), c);
            int eR = srhadd(shadd(c, cR), gr);
            int eL = srhadd(shadd(cL, c), gl);
            int eV = srhadd(shadd(gu, gd), c);
            int eD = srhadd(shadd(c, cD), gd);
            int eU = srhadd(shadd(cU, c), gu);

            int cH = shadd(srhadd(gl, gr), c);
            int cV = shadd(srhadd(gu, gd), c);
            int eHUpDown = srhadd(
                shadd(srhadd(at(u - 1, v - 2), at(u + 1, v - 2)), cU),
                shadd(srhadd(at(u - 1, v + 2), at(u + 1, v + 2)), cD)
            );
            int eVLeftRight = srhadd(
                shadd(srhadd(at(u - 2, v - 1), at(u - 2, v + 1)), cL),
                shadd(srhadd(at(u + 2, v - 1), at(u + 2, v + 1)), cR)
            );
            int pl = shadd(srhadd(ul, dl), gl);
            int pr = shadd(srhadd(ur, dr), gr);
            int pu = shadd(srhadd(ul, ur), gu);
            int pd = shadd(srhadd(dl, dr), gd);
            int costA = u16(
                (u16((sabd(cV, eVLeftRight) >> 2) * 9) >> 3) +
                    (sabd(cV, srhadd(pl, pr)) >> 3) + (sabd(pl, pr) >> 1)
            );
            int costB = u16(
                (u16((sabd(cH, eHUpDown) >> 2) * 9) >> 3) +
                    (sabd(cH, srhadd(pu, pd)) >> 3) + (sabd(pu, pd) >> 1)
            );

            int greenH = ratioCorrectPair(ivec2(sabd(eH, eR), sabd(eH, eL)), ivec2(gr, gl), eH, ivec2(eR, eL));
            int greenV = ratioCorrectPair(ivec2(sabd(eV, eD), sabd(eV, eU)), ivec2(gd, gu), eV, ivec2(eD, eU));
            imageStore(outGreen, planeCoord, ivec4(ig2(costB, costA, greenV, greenH), 0, 0, 0));
        }
    """.trimIndent()

    /**
     * Pass 3: Reconstruct missing R/B chroma using Sabre's ratio-corrected directional stencil,
     * dequantize, clamp to the local neutral-white ceiling, and divide out calculation WB to
     * restore the un-white-balanced Camera-RGB contract.
     */
    val RESOLVE_CAMERA_RGB = """
        #version 310 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
        precision highp iimage2D;
        precision highp image2D;

        layout(local_size_x = 8, local_size_y = 8) in;

        layout(r32i, binding = 0) readonly uniform highp iimage2D inConverted;
        layout(r32i, binding = 1) readonly uniform highp iimage2D inGreen;
        layout(rgba16f, binding = 2) writeonly uniform highp image2D outCameraRgb;
        layout(binding = 1) uniform highp sampler2D uLensShadingMap;

        uniform ivec2 uImageSize;
        uniform ivec2 uFullImageSize;
        uniform ivec2 uGlobalOrigin;
        uniform ivec2 uPlaneSize;
        uniform ivec2 uPhaseOffset;
        uniform float uInverseQuantizationScale;
        uniform float uMaxShadedValue;
        uniform vec3 uCalculationGains;
        uniform bool uLensShadingEnabled;
        uniform bool uLensShadingUsesDngGrid;
        uniform vec2 uLensShadingMapSize;
        uniform vec4 uLensShadingGrid;
        uniform vec2 uLensShadingBoundsOrigin;
        uniform vec2 uLensShadingBoundsSize;

        ${commonOps.prependIndent("        ").trimStart()}

        int converted(int u, int v) {
            ivec2 p = clamp(
                ivec2(u + PLANE_PADDING, v + PLANE_PADDING),
                ivec2(0),
                uPlaneSize - ivec2(1)
            );
            return imageLoad(inConverted, p).r;
        }

        int green(int u, int v) {
            ivec2 p = clamp(
                ivec2(u + PLANE_PADDING, v + PLANE_PADDING),
                ivec2(0),
                uPlaneSize - ivec2(1)
            );
            return imageLoad(inGreen, p).r;
        }

        ${GlesMgcGreenDemosaicShaders.chromaOps.prependIndent("        ").trimStart()}

        vec4 sampleLensShadingMap(ivec2 p) {
            if (!uLensShadingEnabled) return vec4(1.0);
            ivec2 globalPosition = p + uGlobalOrigin;
            vec2 norm = (vec2(globalPosition) + vec2(0.5)) / vec2(uFullImageSize);
            vec2 uv = norm;
            if (uLensShadingUsesDngGrid) {
                vec2 boundsSize = max(uLensShadingBoundsSize, vec2(1.0));
                norm = (vec2(globalPosition) + vec2(0.5) - uLensShadingBoundsOrigin) / boundsSize;
                vec2 mapIndex = (norm - uLensShadingGrid.xy) /
                    max(uLensShadingGrid.zw, vec2(1e-8));
                uv = (mapIndex + vec2(0.5)) / max(uLensShadingMapSize, vec2(1.0));
            }
            return max(texture(uLensShadingMap, uv), vec4(0.0));
        }

        void main() {
            ivec2 outputPos = ivec2(gl_GlobalInvocationID.xy);
            if (any(greaterThanEqual(outputPos, uImageSize))) return;

            ivec2 virtualSite = outputPos + uPhaseOffset;
            int u = virtualSite.x;
            int v = virtualSite.y;
            int cfaColor = (u & 1) + (v & 1);
            int demosaicedRed = cfaColor == 0 ? converted(u, v) : chroma(u, v, false);
            int demosaicedGreen = green(u, v);
            int demosaicedBlue = cfaColor == 2 ? converted(u, v) : chroma(u, v, true);

            vec4 shadingMap = sampleLensShadingMap(outputPos);
            float greenShading = 0.5 * (shadingMap.g + shadingMap.b);
            float neutralWhite = min(
                max(uCalculationGains.r, 1e-6) * shadingMap.r,
                min(greenShading, max(uCalculationGains.b, 1e-6) * shadingMap.a)
            );
            float ceiling = min(neutralWhite, uMaxShadedValue);
            vec3 demosaiced = clamp(
                vec3(demosaicedRed, demosaicedGreen, demosaicedBlue) * uInverseQuantizationScale,
                vec3(0.0),
                vec3(ceiling)
            );
            vec3 cameraRgb = max(demosaiced / max(uCalculationGains, vec3(1e-6)), vec3(0.0));
            imageStore(outCameraRgb, outputPos, vec4(cameraRgb, 1.0));
        }
    """.trimIndent()
}

internal class SabreResolveDemosaicAlgorithm {

    data class Input(
        val metadata: RawMetadata,
        val rawTextureId: Int,
        val outputTextureId: Int,
        val lensShadingTextureId: Int,
        val width: Int,
        val height: Int,
        val highlightReconstructionEnabled: Boolean,
        val globalOriginX: Int = 0,
        val globalOriginY: Int = 0,
        val calculationWhiteBalanceGains: FloatArray,
        val hotPixelNoiseSlope: FloatArray,
        val hotPixelNoiseOffset: FloatArray,
        val lensShadingDescription: String,
        val bindLensShading: (programId: Int, globalOriginX: Int, globalOriginY: Int) -> Unit,
    )

    data class Output(val textureId: Int, val width: Int, val height: Int)

    private var prepareProgram = 0
    private var greenProgram = 0
    private var resolveProgram = 0
    private val hotPixelCorrection = RawHotPixelCorrectionAlgorithm()

    private data class TextureKey(val internalFormat: Int, val width: Int, val height: Int)

    private var tileTexturePoolingEnabled = false
    private val availableTextures = mutableMapOf<TextureKey, ArrayDeque<Int>>()
    private val textureKeys = mutableMapOf<Int, TextureKey>()

    fun initialize(): Boolean {
        if (prepareProgram == 0) {
            prepareProgram = RawGlesProgram.compileCompute(
                SabreResolveDemosaicShaders.PREPARE_CONVERT,
                "SABRE_RESOLVE_PREPARE_CONVERT",
            )
        }
        if (greenProgram == 0) {
            greenProgram = RawGlesProgram.compileCompute(
                SabreResolveDemosaicShaders.GREEN_AT_COLOR,
                "SABRE_RESOLVE_GREEN_AT_COLOR",
            )
        }
        if (resolveProgram == 0) {
            resolveProgram = RawGlesProgram.compileCompute(
                SabreResolveDemosaicShaders.RESOLVE_CAMERA_RGB,
                "SABRE_RESOLVE_CAMERA_RGB",
            )
        }
        return prepareProgram != 0 &&
            greenProgram != 0 &&
            resolveProgram != 0 &&
            hotPixelCorrection.initialize()
    }

    fun execute(input: Input): Output? {
        if (!initialize()) return null
        run(input)
        return Output(input.outputTextureId, input.width, input.height)
    }

    fun setTileTexturePoolingEnabled(enabled: Boolean) {
        tileTexturePoolingEnabled = enabled
        if (!enabled) releaseTileTexturePool()
    }

    fun release() {
        if (prepareProgram != 0) {
            GLES31.glDeleteProgram(prepareProgram)
            prepareProgram = 0
        }
        if (greenProgram != 0) {
            GLES31.glDeleteProgram(greenProgram)
            greenProgram = 0
        }
        if (resolveProgram != 0) {
            GLES31.glDeleteProgram(resolveProgram)
            resolveProgram = 0
        }
        hotPixelCorrection.release()
        releaseTileTexturePool()
    }

    private fun obtainTexture(internalFormat: Int, width: Int, height: Int, label: String): Int {
        val key = TextureKey(internalFormat, width, height)
        if (tileTexturePoolingEnabled) {
            availableTextures[key]?.removeLastOrNull()?.let { return it }
        }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        check(ids[0] != 0) { "Failed to allocate Sabre Resolve texture for $label" }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internalFormat, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        RawGlesProgram.logErrors("SabreResolve allocate $label ${width}x$height")
        if (tileTexturePoolingEnabled) {
            textureKeys[ids[0]] = key
        }
        return ids[0]
    }

    private fun recycleTexture(texture: Int) {
        val key = textureKeys[texture]
        if (tileTexturePoolingEnabled && key != null) {
            availableTextures.getOrPut(key, ::ArrayDeque).addLast(texture)
        } else {
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
            textureKeys.remove(texture)
        }
    }

    private fun releaseTileTexturePool() {
        if (textureKeys.isNotEmpty()) {
            val textures = textureKeys.keys.toIntArray()
            GLES30.glDeleteTextures(textures.size, textures, 0)
        }
        textureKeys.clear()
        availableTextures.clear()
    }

    private fun unbindImages() {
        for (unit in 0..2) {
            GLES31.glBindImageTexture(
                unit,
                0,
                0,
                false,
                0,
                GLES31.GL_READ_ONLY,
                GLES30.GL_RGBA16F,
            )
        }
    }

    private fun maxLensShadingGain(metadata: RawMetadata): Float {
        val map = metadata.lensShadingMap ?: return 1f
        if (metadata.lensShadingMapWidth <= 0 || metadata.lensShadingMapHeight <= 0) return 1f
        var maximum = 1f
        for (value in map) {
            if (value.isFinite() && value > maximum) {
                maximum = value
            }
        }
        return maximum.coerceIn(1f, MAX_SHADED_HEADROOM)
    }

    private fun run(input: Input) {
        val metadata = input.metadata
        val width = input.width
        val height = input.height
        val globalOriginX = input.globalOriginX
        val globalOriginY = input.globalOriginY
        val startNs = System.nanoTime()
        require(metadata.cfaPattern in RawMetadata.CFA_RGGB..RawMetadata.CFA_BGGR) {
            "Sabre Resolve requires a standard 2x2 Bayer CFA, got ${metadata.cfaPattern}"
        }

        val phaseX = if (metadata.cfaPattern == RawMetadata.CFA_GRBG ||
            metadata.cfaPattern == RawMetadata.CFA_BGGR
        ) 1 else 0
        val phaseY = if (metadata.cfaPattern == RawMetadata.CFA_GBRG ||
            metadata.cfaPattern == RawMetadata.CFA_BGGR
        ) 1 else 0
        val padding = GlesMgcGreenDemosaicShaders.PLANE_PADDING
        val planeWidth = width + phaseX + 2 * padding
        val planeHeight = height + phaseY + 2 * padding
        val groupsPlaneX = GlesComputeWorkGroup.imageGroupCount(planeWidth)
        val groupsPlaneY = GlesComputeWorkGroup.imageGroupCount(planeHeight)
        val groupsOutputX = GlesComputeWorkGroup.imageGroupCount(width)
        val groupsOutputY = GlesComputeWorkGroup.imageGroupCount(height)
        val calculationGains = input.calculationWhiteBalanceGains
        val blackLevel4 = FloatArray(4) { index ->
            metadata.blackLevel.getOrElse(index) { metadata.blackLevel.firstOrNull() ?: 0f }
                .coerceAtLeast(0f)
        }
        val maxShadedValue = maxLensShadingGain(metadata)
        val quantizationScale = Short.MAX_VALUE.toFloat() / maxShadedValue

        val liveTextures = linkedSetOf<Int>()
        fun allocate(format: Int, w: Int, h: Int, label: String): Int =
            obtainTexture(format, w, h, label).also(liveTextures::add)
        fun releaseTex(texture: Int) {
            if (liveTextures.remove(texture)) {
                recycleTexture(texture)
            }
        }

        val passWindow = GlesGpuScheduler.PassWindow(TAG, PASS_WINDOW_SIZE)
        try {
            val sourcePackedWidth = (width + 3) / 4
            val hotPixelMask = allocate(GLES30.GL_RGBA8UI, sourcePackedWidth, height, "hot-pixel mask")
            val repairedRaw = allocate(GLES30.GL_RGBA16UI, sourcePackedWidth, height, "hot-pixel repaired RAW")
            unbindImages()

            checkNotNull(
                hotPixelCorrection.execute(
                    RawHotPixelCorrectionAlgorithm.Input(
                        sourceTextureId = input.rawTextureId,
                        maskTextureId = hotPixelMask,
                        repairedTextureId = repairedRaw,
                        width = width,
                        height = height,
                        globalOriginX = globalOriginX,
                        globalOriginY = globalOriginY,
                        cfaPattern = metadata.cfaPattern,
                        blackLevel = blackLevel4,
                        whiteLevel = metadata.whiteLevel,
                        noiseSlope = input.hotPixelNoiseSlope,
                        noiseOffset = input.hotPixelNoiseOffset,
                        frameCount = metadata.frameCount,
                        passWindow = passWindow,
                    ),
                ),
            ) { "RAW hot-pixel correction programs are unavailable" }
            passWindow.awaitResources(
                "release RAW hot-pixel mask",
                longArrayOf(GlesGpuScheduler.textureResource(hotPixelMask)),
            )
            releaseTex(hotPixelMask)

            val converted = allocate(GLES30.GL_R32I, planeWidth, planeHeight, "converted")
            val green = allocate(GLES30.GL_R32I, planeWidth, planeHeight, "green")

            passWindow.beginPass(
                "prepare convert",
                reads = longArrayOf(
                    GlesGpuScheduler.textureResource(repairedRaw),
                    GlesGpuScheduler.textureResource(input.lensShadingTextureId),
                ),
                writes = longArrayOf(GlesGpuScheduler.textureResource(converted)),
            )
            GLES31.glUseProgram(prepareProgram)
            GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
            GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, repairedRaw)
            GLES31.glUniform1i(GLES31.glGetUniformLocation(prepareProgram, "uRawTexture"), 0)
            input.bindLensShading(prepareProgram, globalOriginX, globalOriginY)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(prepareProgram, "uImageSize"), width, height)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(prepareProgram, "uFullImageSize"), metadata.width, metadata.height)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(prepareProgram, "uGlobalOrigin"), globalOriginX, globalOriginY)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(prepareProgram, "uPlaneSize"), planeWidth, planeHeight)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(prepareProgram, "uPhaseOffset"), phaseX, phaseY)
            GLES31.glUniform1i(GLES31.glGetUniformLocation(prepareProgram, "uCfaPattern"), metadata.cfaPattern)
            GLES31.glUniform4fv(GLES31.glGetUniformLocation(prepareProgram, "uBlackLevel"), 1, blackLevel4, 0)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(prepareProgram, "uWhiteLevel"), metadata.whiteLevel)
            GLES31.glUniform4fv(GLES31.glGetUniformLocation(prepareProgram, "uCalculationGains"), 1, calculationGains, 0)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(prepareProgram, "uQuantizationScale"), quantizationScale)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(prepareProgram, "uMaxShadedValue"), maxShadedValue)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(prepareProgram, "uHighlightClipThreshold"), RcdShaders.HIGHLIGHT_RECONSTRUCTION_THRESHOLD)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(prepareProgram, "uHighlightCeiling"), RcdShaders.HIGHLIGHT_RECONSTRUCTION_CEILING)
            GLES31.glUniform1i(
                GLES31.glGetUniformLocation(prepareProgram, "uHighlightReconstructionEnabled"),
                if (input.highlightReconstructionEnabled) 1 else 0,
            )
            GLES31.glBindImageTexture(0, converted, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32I)
            GLES31.glDispatchCompute(groupsPlaneX, groupsPlaneY, 1)
            GlesGpuScheduler.memoryBarrier()
            RawGlesProgram.logErrors("SabreResolve prepare convert")
            unbindImages()
            passWindow.endPass()
            passWindow.awaitResources(
                "release RAW hot-pixel repaired texture",
                longArrayOf(GlesGpuScheduler.textureResource(repairedRaw)),
            )
            releaseTex(repairedRaw)

            passWindow.beginPass(
                "green at color",
                reads = longArrayOf(GlesGpuScheduler.textureResource(converted)),
                writes = longArrayOf(GlesGpuScheduler.textureResource(green)),
            )
            GLES31.glUseProgram(greenProgram)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(greenProgram, "uPlaneSize"), planeWidth, planeHeight)
            GLES31.glBindImageTexture(0, converted, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32I)
            GLES31.glBindImageTexture(1, green, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_R32I)
            GLES31.glDispatchCompute(groupsPlaneX, groupsPlaneY, 1)
            GlesGpuScheduler.memoryBarrier()
            RawGlesProgram.logErrors("SabreResolve green at color")
            unbindImages()
            passWindow.endPass()

            passWindow.beginPass(
                "resolve camera RGB",
                reads = longArrayOf(
                    GlesGpuScheduler.textureResource(converted),
                    GlesGpuScheduler.textureResource(green),
                    GlesGpuScheduler.textureResource(input.lensShadingTextureId),
                ),
                writes = longArrayOf(GlesGpuScheduler.textureResource(input.outputTextureId)),
            )
            GLES31.glUseProgram(resolveProgram)
            input.bindLensShading(resolveProgram, globalOriginX, globalOriginY)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(resolveProgram, "uImageSize"), width, height)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(resolveProgram, "uFullImageSize"), metadata.width, metadata.height)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(resolveProgram, "uGlobalOrigin"), globalOriginX, globalOriginY)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(resolveProgram, "uPlaneSize"), planeWidth, planeHeight)
            GLES31.glUniform2i(GLES31.glGetUniformLocation(resolveProgram, "uPhaseOffset"), phaseX, phaseY)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(resolveProgram, "uInverseQuantizationScale"), 1f / quantizationScale)
            GLES31.glUniform1f(GLES31.glGetUniformLocation(resolveProgram, "uMaxShadedValue"), maxShadedValue)
            GLES31.glUniform3f(
                GLES31.glGetUniformLocation(resolveProgram, "uCalculationGains"),
                calculationGains[0],
                1f,
                calculationGains[3],
            )
            GLES31.glBindImageTexture(0, converted, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32I)
            GLES31.glBindImageTexture(1, green, 0, false, 0, GLES31.GL_READ_ONLY, GLES30.GL_R32I)
            GLES31.glBindImageTexture(2, input.outputTextureId, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F)
            GLES31.glDispatchCompute(groupsOutputX, groupsOutputY, 1)
            GlesGpuScheduler.memoryBarrier()
            RawGlesProgram.logErrors("SabreResolve camera RGB")
            unbindImages()
            passWindow.endPass()
            passWindow.drain("SabreResolve camera RGB handoff")

            PLog.d(
                TAG,
                "Standard Bayer SabreResolve complete: size=${width}x$height plane=${planeWidth}x$planeHeight " +
                    "cfa=${metadata.cfaPattern} maxShaded=$maxShadedValue " +
                    "tookMs=${(System.nanoTime() - startNs) / 1_000_000} " +
                    "calculationWb=${calculationGains.contentToString()} lsc=${input.lensShadingDescription}",
            )
        } finally {
            passWindow.drain("SabreResolve resource release")
            unbindImages()
            if (liveTextures.isNotEmpty()) {
                liveTextures.forEach(::recycleTexture)
                liveTextures.clear()
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
    }

    private companion object {
        const val TAG = "SabreResolveDemosaic"
        const val MAX_SHADED_HEADROOM = 4f
        const val PASS_WINDOW_SIZE = 2
    }
}
