package com.hinnka.mycamera.raw

/** Shared DNG SDK-style ProfileGainTableMap renderer used before exposure preparation. */
internal object DngProfileGainTableRenderShader {
    val LOOKUP_GLSL = """
        float profileGainTableValue(highp sampler2D gainTable, ivec3 size, int tableX, int tableY, float tableIndex) {
            if (size.z == 1) return texelFetch(gainTable, ivec2(tableX, tableY), 0).r;
            int pointCount = max(size.z, 1);
            float clampedIndex = clamp(tableIndex, 0.0, float(pointCount - 1));
            int i0 = int(floor(clampedIndex));
            int i1 = min(i0 + 1, pointCount - 1);
            float amount = clampedIndex - float(i0);
            int row = tableY * max(size.x, 1) + tableX;
            float gain0 = texelFetch(gainTable, ivec2(i0, row), 0).r;
            float gain1 = texelFetch(gainTable, ivec2(i1, row), 0).r;
            return mix(gain0, gain1, amount);
        }

        float profileGainTableLinearInput(vec3 profileRgb, vec4 weights0, float weightMax, float baselineGain) {
            float rgbMin = min(profileRgb.r, min(profileRgb.g, profileRgb.b));
            float rgbMax = max(profileRgb.r, max(profileRgb.g, profileRgb.b));
            float weighted = dot(vec4(profileRgb, rgbMin), weights0) + rgbMax * weightMax;
            return max(weighted * baselineGain, 0.0);
        }

        float profileGainTableInput(vec3 profileRgb, vec4 weights0, float weightMax, float baselineGain, float gamma) {
            // dng_render applies PGTM before its exposure ramp and scales the five-element
            // MapInputWeights result by TotalBaselineExposure to preserve post-exposure lookup.
            return pow(clamp(profileGainTableLinearInput(profileRgb, weights0, weightMax, baselineGain), 0.0, 1.0), gamma);
        }

        float sampleProfileGainTable(highp sampler2D gainTable, ivec3 size, vec4 grid, vec2 uv, float normalizedInput) {
            int mapH = max(size.x, 1);
            int mapV = max(size.y, 1);
            vec2 spacing = max(grid.zw, vec2(1e-8));
            vec2 position = (uv - grid.xy) / spacing;
            position = clamp(position, vec2(0.0), vec2(float(mapH - 1), float(mapV - 1)));
            int x0 = int(floor(position.x));
            int y0 = int(floor(position.y));
            int x1 = min(x0 + 1, mapH - 1);
            int y1 = min(y0 + 1, mapV - 1);
            float tx = position.x - float(x0);
            float ty = position.y - float(y0);
            // Match Adobe DNG SDK RefBaselineProfileGainTableMap exactly: weightScaled =
            // weight * tableSize, followed by clamping integer indices to tableSize - 1.
            float tableIndex = clamp(normalizedInput, 0.0, 1.0) * float(max(size.z, 1));
            float gain00 = profileGainTableValue(gainTable, size, x0, y0, tableIndex);
            float gain10 = profileGainTableValue(gainTable, size, x1, y0, tableIndex);
            float gain01 = profileGainTableValue(gainTable, size, x0, y1, tableIndex);
            float gain11 = profileGainTableValue(gainTable, size, x1, y1, tableIndex);
            return max(mix(mix(gain00, gain10, tx), mix(gain01, gain11, tx), ty), 0.0);
        }
    """.trimIndent()

    val GLSL = """
        uniform highp sampler2D uProfileGainTableMap;
        uniform int uProfileGainEnabled;
        uniform ivec3 uProfileGainTableSize;
        uniform vec4 uProfileGainGrid;
        uniform vec4 uProfileGainWeights0;
        uniform float uProfileGainWeightMax;
        uniform float uProfileGainGamma;
        uniform float uProfileGainBaselineGain;
        uniform vec2 uGlobalUvOrigin;
        uniform vec2 uGlobalUvScale;

        $LOOKUP_GLSL

        float profileGainTableLinearInput(vec3 profileRgb) {
            return profileGainTableLinearInput(profileRgb, uProfileGainWeights0, uProfileGainWeightMax, uProfileGainBaselineGain);
        }

        float profileGainTableInput(vec3 profileRgb) {
            return profileGainTableInput(
                profileRgb, uProfileGainWeights0, uProfileGainWeightMax, uProfileGainBaselineGain, uProfileGainGamma
            );
        }

        float profileGainTableGainAtInput(float normalizedInput) {
            if (uProfileGainEnabled == 0) return 1.0;
            vec2 globalUv = uGlobalUvOrigin + vTexCoord * uGlobalUvScale;
            return sampleProfileGainTable(uProfileGainTableMap, uProfileGainTableSize, uProfileGainGrid, globalUv, normalizedInput);
        }

        vec3 applyProfileGainTableMap(vec3 profileRgb) {
            if (uProfileGainEnabled == 0) return profileRgb;
            float gain = profileGainTableGainAtInput(profileGainTableInput(profileRgb));
            return profileRgb * gain;
        }

        vec3 applyProfileGainTableMapWithLinearHighlights(
            vec3 profileRgb,
            float linearStart,
            float exposureGain,
            float sceneExposureGain
        ) {
            if (uProfileGainEnabled == 0) return profileRgb;
            // The N axis is an arbitrary weighted lookup coordinate. HDRNet stores short-
            // exposure values there, independently of render exposure. Test the shoulder in
            // profile RGB at the HDR scene exposure, then map its anchors back onto N along
            // this pixel's RGB ray. SDR preparation retains its own render exposure.
            float linearInput = max(max(profileRgb.r, profileRgb.g), profileRgb.b) * sceneExposureGain;
            float tableLinearInput = profileGainTableLinearInput(profileRgb);
            float tableInput = pow(clamp(tableLinearInput, 0.0, 1.0), uProfileGainGamma);
            float shoulderLinearInput = clamp(linearStart, 0.0, 1.0);
            if (linearInput <= shoulderLinearInput) {
                return profileRgb * profileGainTableGainAtInput(tableInput);
            }

            float tableInputScale = tableLinearInput / linearInput;
            float shoulderTableInput = pow(
                clamp(shoulderLinearInput * tableInputScale, 0.0, 1.0), uProfileGainGamma);
            float shoulderGain = profileGainTableGainAtInput(shoulderTableInput);
            float shoulderOutput = shoulderLinearInput * shoulderGain;
            float whiteTableInput = pow(clamp(tableInputScale, 0.0, 1.0), uProfileGainGamma);
            float mappedWhiteGain = profileGainTableGainAtInput(whiteTableInput);
            // PGTM gains are applied before render exposure. Reconstruct the captured long
            // exposure, not sensor white: undo the pending render gain in this multiplier.
            float recoveryWhiteGain = sceneExposureGain / exposureGain;
            float whiteGain = max(max(shoulderGain, mappedWhiteGain), recoveryWhiteGain);
            float recoverySlope = (whiteGain - shoulderOutput) /
                max(1.0 - shoulderLinearInput, 0.000001);
            float extendedOutput = linearInput <= 1.0
                ? shoulderOutput + recoverySlope * (linearInput - shoulderLinearInput)
                : linearInput * whiteGain;
            float extendedGain = extendedOutput / max(linearInput, 0.000001);
            return profileRgb * max(extendedGain, 0.0);
        }
    """.trimIndent()
}
