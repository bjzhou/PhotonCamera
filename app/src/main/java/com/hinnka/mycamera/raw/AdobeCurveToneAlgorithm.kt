package com.hinnka.mycamera.raw

import android.opengl.GLES30

internal object AdobeCurveToneShader {
    val ADOBE_COMBINED_UNIFORMS = """
        uniform sampler2D uCurveTexture;
        uniform mat3 uOutputTransform;
        uniform float uCurveSize;
        uniform bool uCurveEnabled;
        uniform sampler3D uDcpRgbTableTexture;
        uniform int uDcpRgbTableEnabled;
        uniform float uDcpRgbTableDivisions;
        uniform int uDcpRgbTableGamma;
        uniform mat3 uDcpRgbTableInMatrix;
        uniform mat3 uDcpRgbTableOutMatrix;
        uniform sampler2D uRgbCurveTexture;
        uniform float uRgbCurveSize;
        uniform int uRgbCurveEnabled;
        uniform int uConvertToGrayscale;
    """.trimIndent()
    val ADOBE_PROFILE_COMBINED_UNIFORMS = """
        uniform sampler3D uDcpHueSatTexture;
        uniform sampler3D uDcpLookTableTexture;
        uniform bool uDcpHueSatEnabled;
        uniform bool uDcpLookTableEnabled;
        uniform ivec3 uDcpHueSatDivisions;
        uniform ivec3 uDcpLookTableDivisions;
        uniform int uDcpHueSatEncoding;
        uniform int uDcpLookTableEncoding;
        uniform sampler2D uDcpHncsColorMapTexture;
        uniform int uDcpHncsColorMapEnabled;
        uniform ivec2 uDcpHncsColorMapSize;
        uniform vec3 uDcpHncsColorMapGrid;
        uniform mat3 uDcpHncsRgbToYcc;
        uniform mat3 uDcpHncsYccToRgb;
        uniform vec2 uDcpHncsGrayThresholds;
        uniform vec4 uDcpHncsLowLightDesaturation;
        ${RawEngineTonePass.PROFILE_EXPOSURE_COMBINED_UNIFORMS}
        uniform bool uProfileExposureRampEnabled;
        uniform float uProfileExposureRampSlope;
        uniform bool uProfileExposureSupportOverrange;
        uniform bool uProfileExposureToneEnabled;
        uniform float uProfileExposureToneSlope;
        uniform float uProfileExposureToneA;
        uniform float uProfileExposureToneB;
        uniform float uProfileExposureToneC;
    """.trimIndent()
    val CURVE_COMBINED_FUNCTIONS = """
        float sampleBaseCurve(float value) {
            if (!uCurveEnabled || uCurveSize <= 1.0) {
                return value;
            }
            value = clamp(value, 0.0, 1.0);
            float coordX = value * ((uCurveSize - 1.0) / uCurveSize) + (0.5 / uCurveSize);
            return texture(uCurveTexture, vec2(coordX, 0.5)).r;
        }

        float sampleProfileToneCurve(float value) {
            value = clamp(value, 0.0, 1.0);
            return sampleBaseCurve(applyProfileExposureToneValue(value));
        }

        float sampleProfileToneCurveOverrange(float value) {
            if (!(value > 1.0)) {
                return sampleProfileToneCurve(max(value, 0.0));
            }
            const float dx = 0.001;
            float y1 = sampleProfileToneCurve(1.0);
            float slope = (y1 - sampleProfileToneCurve(1.0 - dx)) / dx;
            return y1 + slope * (value - 1.0);
        }

        void adobeRgbTone(inout float maxValue, inout float midValue, inout float minValue) {
            float oldMax = maxValue;
            float oldMid = midValue;
            float oldMin = minValue;
            maxValue = uProfileExposureSupportOverrange
                ? sampleProfileToneCurveOverrange(oldMax)
                : sampleProfileToneCurve(oldMax);
            minValue = uProfileExposureSupportOverrange
                ? sampleProfileToneCurveOverrange(oldMin)
                : sampleProfileToneCurve(oldMin);
            if (abs(oldMax - oldMin) < 1e-6) {
                midValue = minValue;
            } else {
                midValue = minValue + ((maxValue - minValue) * (oldMid - oldMin) / (oldMax - oldMin));
            }
        }

        vec3 applyAdobeCurve(vec3 color) {
            color = uProfileExposureSupportOverrange
                ? vec3(
                    encodeProfileOverrangeValue(color.r),
                    encodeProfileOverrangeValue(color.g),
                    encodeProfileOverrangeValue(color.b)
                )
                : clamp(color, vec3(0.0), vec3(1.0));
            float r = color.r;
            float g = color.g;
            float b = color.b;

            if (r >= g) {
                if (g > b) {
                    adobeRgbTone(r, g, b);
                } else if (b > r) {
                    adobeRgbTone(b, r, g);
                } else if (b > g) {
                    adobeRgbTone(r, b, g);
                } else {
                    r = uProfileExposureSupportOverrange
                        ? sampleProfileToneCurveOverrange(r)
                        : sampleProfileToneCurve(r);
                    g = uProfileExposureSupportOverrange
                        ? sampleProfileToneCurveOverrange(g)
                        : sampleProfileToneCurve(g);
                    b = g;
                }
            } else {
                if (r >= b) {
                    adobeRgbTone(g, r, b);
                } else if (b > g) {
                    adobeRgbTone(b, g, r);
                } else {
                    adobeRgbTone(g, b, r);
                }
            }

            vec3 toned = vec3(r, g, b);
            if (uProfileExposureSupportOverrange) {
                return vec3(
                    decodeProfileOverrangeValue(toned.r),
                    decodeProfileOverrangeValue(toned.g),
                    decodeProfileOverrangeValue(toned.b)
                );
            }
            return clamp(toned, vec3(0.0), vec3(1.0));
        }
    """.trimIndent()
    val ADOBE_PROFILE_COMBINED_FUNCTIONS = """
        float clampDcpTableCoordinate(float value) {
            return clamp(value, 0.0, 1.0);
        }

        float encodeProfileOverrangeValue(float value) {
            value = max(value, 0.0);
            return value * (256.0 + value) / (256.0 * (1.0 + value));
        }

        float decodeProfileOverrangeValue(float value) {
            value = max(value, 0.0);
            float discriminant = max(64.0 * value * value - 127.0 * value + 64.0, 0.0);
            return 16.0 * (8.0 * value - 8.0 + sqrt(discriminant));
        }

        float encodeLookupValue(float value, int encoding) {
            value = clampDcpTableCoordinate(value);
            if (encoding == 1) {
                return linearToSrgb(vec3(value)).r;
            }
            return value;
        }

        float encodeScaledValue(float value, int encoding) {
            value = max(value, 0.0);
            if (encoding == 1) {
                return linearToSrgb(vec3(value)).r;
            }
            return value;
        }

        float decodeScaledValue(float value, int encoding) {
            value = max(value, 0.0);
            if (encoding == 1) {
                vec3 srgb = max(vec3(value), vec3(0.0));
                bvec3 useHigh = greaterThan(srgb, vec3(0.04045));
                vec3 low = srgb / 12.92;
                vec3 high = pow((srgb + 0.055) / 1.055, vec3(2.4));
                return useHigh.r ? high.r : low.r;
            }
            return value;
        }

        vec3 rgbToDcpHsv(vec3 rgb) {
            float maxValue = max(rgb.r, max(rgb.g, rgb.b));
            float minValue = min(rgb.r, min(rgb.g, rgb.b));
            float delta = maxValue - minValue;

            float hue = 0.0;
            if (delta > 1e-6) {
                if (maxValue == rgb.r) {
                    hue = mod((rgb.g - rgb.b) / delta, 6.0);
                } else if (maxValue == rgb.g) {
                    hue = ((rgb.b - rgb.r) / delta) + 2.0;
                } else {
                    hue = ((rgb.r - rgb.g) / delta) + 4.0;
                }
            }
            float sat = maxValue > 1e-6 ? delta / maxValue : 0.0;
            return vec3(hue, sat, maxValue);
        }

        vec3 dcpHsvToRgb(vec3 hsv) {
            float hue = mod(hsv.x, 6.0);
            float sat = max(hsv.y, 0.0);
            float value = max(hsv.z, 0.0);
            float chroma = value * sat;
            float x = chroma * (1.0 - abs(mod(hue, 2.0) - 1.0));
            vec3 rgb;
            if (hue < 1.0) rgb = vec3(chroma, x, 0.0);
            else if (hue < 2.0) rgb = vec3(x, chroma, 0.0);
            else if (hue < 3.0) rgb = vec3(0.0, chroma, x);
            else if (hue < 4.0) rgb = vec3(0.0, x, chroma);
            else if (hue < 5.0) rgb = vec3(x, 0.0, chroma);
            else rgb = vec3(chroma, 0.0, x);
            float matchValue = value - chroma;
            return rgb + vec3(matchValue);
        }

        vec3 sampleDcpMap(sampler3D tableTexture, ivec3 divisions, vec3 hsv) {
            int hueDivisions = divisions.x;
            int satDivisions = divisions.y;
            int valueDivisions = divisions.z;
            if (hueDivisions <= 0 || satDivisions <= 0 || valueDivisions <= 0) {
                return vec3(0.0, 1.0, 1.0);
            }

            float hScale = float(hueDivisions) / 6.0;
            float sScale = float(max(satDivisions - 1, 0));
            float vScale = float(max(valueDivisions - 1, 0));

            float hScaled = hsv.x * hScale;
            float sScaled = hsv.y * sScale;
            float vScaled = hsv.z * vScale;

            int maxHueIndex0 = hueDivisions - 1;
            int maxSatIndex0 = max(satDivisions - 2, 0);
            int maxValIndex0 = max(valueDivisions - 2, 0);

            int hIndex0 = int(floor(hScaled));
            int sIndex0 = min(int(floor(sScaled)), maxSatIndex0);
            int vIndex0 = min(int(floor(vScaled)), maxValIndex0);
            int hIndex1 = hIndex0 + 1;
            if (hIndex0 >= maxHueIndex0) {
                hIndex0 = maxHueIndex0;
                hIndex1 = 0;
            }

            float hFract1 = hScaled - float(hIndex0);
            float sFract1 = sScaled - float(sIndex0);
            float vFract1 = vScaled - float(vIndex0);
            float hFract0 = 1.0 - hFract1;
            float sFract0 = 1.0 - sFract1;
            float vFract0 = 1.0 - vFract1;

            vec3 p000 = texelFetch(tableTexture, ivec3(sIndex0, hIndex0, vIndex0), 0).rgb;
            vec3 p001 = texelFetch(tableTexture, ivec3(sIndex0, hIndex1, vIndex0), 0).rgb;
            vec3 p010 = texelFetch(tableTexture, ivec3(min(sIndex0 + 1, satDivisions - 1), hIndex0, vIndex0), 0).rgb;
            vec3 p011 = texelFetch(tableTexture, ivec3(min(sIndex0 + 1, satDivisions - 1), hIndex1, vIndex0), 0).rgb;

            vec3 v000 = p000;
            vec3 v001 = p001;
            vec3 v010 = p010;
            vec3 v011 = p011;

            if (valueDivisions > 1) {
                vec3 p100 = texelFetch(tableTexture, ivec3(sIndex0, hIndex0, min(vIndex0 + 1, valueDivisions - 1)), 0).rgb;
                vec3 p101 = texelFetch(tableTexture, ivec3(sIndex0, hIndex1, min(vIndex0 + 1, valueDivisions - 1)), 0).rgb;
                vec3 p110 = texelFetch(tableTexture, ivec3(min(sIndex0 + 1, satDivisions - 1), hIndex0, min(vIndex0 + 1, valueDivisions - 1)), 0).rgb;
                vec3 p111 = texelFetch(tableTexture, ivec3(min(sIndex0 + 1, satDivisions - 1), hIndex1, min(vIndex0 + 1, valueDivisions - 1)), 0).rgb;
                v000 = v000 * vFract0 + p100 * vFract1;
                v001 = v001 * vFract0 + p101 * vFract1;
                v010 = v010 * vFract0 + p110 * vFract1;
                v011 = v011 * vFract0 + p111 * vFract1;
            }

            vec3 edge0 = v000 * hFract0 + v001 * hFract1;
            vec3 edge1 = v010 * hFract0 + v011 * hFract1;
            return edge0 * sFract0 + edge1 * sFract1;
        }

        vec3 applyDcpHsvMap(
            vec3 color, sampler3D tableTexture, ivec3 divisions, int encoding,
            bool preserveHighlights
        ) {
            bool encodeOverrange = uProfileExposureSupportOverrange && divisions.z > 1;
            vec3 mapColor = max(color, vec3(0.0));
            if (encodeOverrange) {
                mapColor = vec3(
                    encodeProfileOverrangeValue(mapColor.r),
                    encodeProfileOverrangeValue(mapColor.g),
                    encodeProfileOverrangeValue(mapColor.b)
                );
            }
            vec3 hsv = rgbToDcpHsv(mapColor);
            float lookupValue = hsv.z;
            float vEncoded = hsv.z;
            if (encoding == 1 && divisions.z > 1) {
                vEncoded = encodeScaledValue(hsv.z, encoding);
                lookupValue = encodeLookupValue(hsv.z, encoding);
            }

            vec3 lookupHsv = vec3(hsv.x, hsv.y, clampDcpTableCoordinate(lookupValue));
            vec3 modify = sampleDcpMap(tableTexture, divisions, lookupHsv);
            hsv.x = mod(hsv.x + (modify.x * 6.0 / 360.0), 6.0);
            hsv.y = clampDcpTableCoordinate(hsv.y * modify.y);
            // The lookup coordinate is bounded, but the HDR reference must retain the
            // mapped value above white. Clipping it here destroys the recovered PGTM
            // coordinate before the HDR shoulder extension can consume it.
            vEncoded = max(vEncoded * modify.z, 0.0);
            if (!preserveHighlights) {
                vEncoded = min(vEncoded, 1.0);
            }
            if (encoding == 1) {
                hsv.z = decodeScaledValue(vEncoded, encoding);
            } else {
                hsv.z = vEncoded;
            }

            vec3 mapped = dcpHsvToRgb(hsv);
            if (encodeOverrange) {
                mapped = vec3(
                    decodeProfileOverrangeValue(mapped.r),
                    decodeProfileOverrangeValue(mapped.g),
                    decodeProfileOverrangeValue(mapped.b)
                );
            }
            return mapped;
        }

        vec3 applyProfileExposureRamp(vec3 color, bool preserveHighlights) {
            if (!uProfileExposureRampEnabled) {
                return color * uProfileExposureLinearGain;
            }
            vec3 ramped = max(color, vec3(0.0)) * uProfileExposureRampSlope;
            return (preserveHighlights || uProfileExposureSupportOverrange)
                ? ramped : min(ramped, vec3(1.0));
        }

        float applyProfileExposureToneValue(float value) {
            if (!uProfileExposureToneEnabled) {
                return value;
            }
            if (value <= 0.25) {
                return value * uProfileExposureToneSlope;
            }
            return (uProfileExposureToneA * value + uProfileExposureToneB) * value +
                uProfileExposureToneC;
        }

        const float DCP_HNCS_EPSILON = 0.000001;

        vec2 dcpHncsFetchColorMap(ivec2 point) {
            return texelFetch(uDcpHncsColorMapTexture, point, 0).rg;
        }

        vec2 dcpHncsSampleColorMap(vec2 grid) {
            vec2 maximum = vec2(uDcpHncsColorMapSize - ivec2(1));
            grid = clamp(grid, vec2(0.0), maximum);
            ivec2 lower = ivec2(floor(grid));
            lower = clamp(lower, ivec2(0), uDcpHncsColorMapSize - ivec2(2));
            vec2 fraction = grid - vec2(lower);
            ivec2 upper = lower + ivec2(1);
            vec2 row0 = mix(
                dcpHncsFetchColorMap(ivec2(lower.x, lower.y)),
                dcpHncsFetchColorMap(ivec2(upper.x, lower.y)),
                fraction.x
            );
            vec2 row1 = mix(
                dcpHncsFetchColorMap(ivec2(lower.x, upper.y)),
                dcpHncsFetchColorMap(ivec2(upper.x, upper.y)),
                fraction.x
            );
            return mix(row0, row1, fraction.y);
        }

        float dcpHncsColorMapWeight(vec3 source, float luma) {
            float grayWeight = 1.0;
            float grayRange = uDcpHncsGrayThresholds.y - uDcpHncsGrayThresholds.x;
            float average = (source.r + source.g + source.b) / 3.0;
            if (grayRange > DCP_HNCS_EPSILON && abs(average) > DCP_HNCS_EPSILON) {
                vec3 distanceFromAverage = abs(source - vec3(average));
                float relativeDistance =
                    max(distanceFromAverage.r, max(distanceFromAverage.g, distanceFromAverage.b)) /
                    abs(average);
                grayWeight = clamp(
                    (relativeDistance - uDcpHncsGrayThresholds.x) / grayRange,
                    0.0,
                    1.0
                );
            }

            float luma16 = luma * 65535.0;
            if (luma16 < uDcpHncsLowLightDesaturation.x) {
                float lowLightWeight =
                    uDcpHncsLowLightDesaturation.y * luma16 * luma16 +
                    uDcpHncsLowLightDesaturation.z * luma16 +
                    uDcpHncsLowLightDesaturation.w;
                grayWeight = min(grayWeight, lowLightWeight);
            }
            return clamp(grayWeight, 0.0, 1.0);
        }

        vec3 applyDcpHncsColorMap(vec3 color) {
            vec3 source = color;
            vec3 ycc = uDcpHncsRgbToYcc * source;
            if (!(ycc.x > DCP_HNCS_EPSILON)) {
                return source;
            }
            vec2 position =
                uDcpHncsColorMapGrid.z * ycc.yz / ycc.x -
                uDcpHncsColorMapGrid.xy;
            vec2 mapped = dcpHncsSampleColorMap(position);
            float colorMapWeight = dcpHncsColorMapWeight(source, ycc.x);
            vec2 normalizedChroma =
                mapped * ycc.x * colorMapWeight / uDcpHncsColorMapGrid.z;
            return uDcpHncsYccToRgb * vec3(ycc.x, normalizedChroma);
        }

        vec3 applyDcpHueSatMap(vec3 color, bool preserveHighlights) {
            if (uDcpHueSatEnabled) {
                color = applyDcpHsvMap(
                    color, uDcpHueSatTexture, uDcpHueSatDivisions, uDcpHueSatEncoding,
                    preserveHighlights
                );
            }
            if (uDcpHncsColorMapEnabled != 0) {
                color = applyDcpHncsColorMap(color);
            }
            return color;
        }

        vec3 applyDcpLookTable(vec3 color, bool preserveHighlights) {
            if (uDcpLookTableEnabled) {
                color = applyDcpHsvMap(
                    color, uDcpLookTableTexture, uDcpLookTableDivisions, uDcpLookTableEncoding,
                    preserveHighlights
                );
            }
            return color;
        }

        vec3 applyAdobeProfilePipeline(vec3 color, bool preserveHighlights) {
            color = applyDcpHueSatMap(color, preserveHighlights);
            if (uProfileExposureRampEnabled) {
                color = applyProfileExposureRamp(color, preserveHighlights);
                color = applyDcpLookTable(color, preserveHighlights);
            } else {
                color = applyDcpLookTable(color, preserveHighlights);
                color = applyProfileExposureRamp(color, preserveHighlights);
            }
            return color;
        }

        vec3 applyAdobeProfilePipeline(vec3 color) {
            return applyAdobeProfilePipeline(color, false);
        }
    """.trimIndent()
    val ADOBE_COMBINED_FUNCTIONS = """
        float encodeRgbTableGammaChannel(float value, int gammaMode) {
            float v = clamp(value, 0.0, 1.0);
            if (gammaMode == 1) {
                return v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1.0 / 2.4) - 0.055;
            }
            if (gammaMode == 2) {
                return pow(v, 1.0 / 1.8);
            }
            if (gammaMode == 3) {
                return pow(v, 1.0 / 2.2);
            }
            if (gammaMode == 4) {
                return v < 0.018053968510807
                    ? 4.5 * v
                    : 1.09929682680944 * pow(v, 0.45) - 0.09929682680944;
            }
            return v;
        }

        float decodeRgbTableGammaChannel(float value, int gammaMode) {
            float v = clamp(value, 0.0, 1.0);
            if (gammaMode == 1) {
                return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4);
            }
            if (gammaMode == 2) {
                return pow(v, 1.8);
            }
            if (gammaMode == 3) {
                return pow(v, 2.2);
            }
            if (gammaMode == 4) {
                return v < 0.0812428582986315
                    ? v / 4.5
                    : pow((v + 0.09929682680944) / 1.09929682680944, 1.0 / 0.45);
            }
            return v;
        }

        vec3 applyRgbToneCurves(vec3 color) {
            if (uRgbCurveEnabled == 0 || uRgbCurveSize <= 1.0) {
                return color;
            }
            vec3 encoded = vec3(
                encodeRgbTableGammaChannel(color.r, 1),
                encodeRgbTableGammaChannel(color.g, 1),
                encodeRgbTableGammaChannel(color.b, 1)
            );
            float scale = (uRgbCurveSize - 1.0) / uRgbCurveSize;
            float offset = 0.5 / uRgbCurveSize;
            vec3 curved = vec3(
                texture(uRgbCurveTexture, vec2(encoded.r * scale + offset, 0.5)).r,
                texture(uRgbCurveTexture, vec2(encoded.g * scale + offset, 0.5)).g,
                texture(uRgbCurveTexture, vec2(encoded.b * scale + offset, 0.5)).b
            );
            return vec3(
                decodeRgbTableGammaChannel(curved.r, 1),
                decodeRgbTableGammaChannel(curved.g, 1),
                decodeRgbTableGammaChannel(curved.b, 1)
            );
        }

        vec3 applyDcpRgbTable(vec3 color) {
            if (uDcpRgbTableEnabled == 0 || uDcpRgbTableDivisions <= 1.0) {
                return color;
            }
            vec3 tableRgb = uDcpRgbTableInMatrix * color;
            vec3 encoded = vec3(
                encodeRgbTableGammaChannel(tableRgb.r, uDcpRgbTableGamma),
                encodeRgbTableGammaChannel(tableRgb.g, uDcpRgbTableGamma),
                encodeRgbTableGammaChannel(tableRgb.b, uDcpRgbTableGamma)
            );
            float scale = (uDcpRgbTableDivisions - 1.0) / uDcpRgbTableDivisions;
            float offset = 0.5 / uDcpRgbTableDivisions;
            vec3 sampled;
            if (uDcpRgbTableEnabled == 1) {
                sampled = vec3(
                    texture(uDcpRgbTableTexture, vec3(encoded.r * scale + offset, 0.5, 0.5)).r,
                    texture(uDcpRgbTableTexture, vec3(encoded.g * scale + offset, 0.5, 0.5)).g,
                    texture(uDcpRgbTableTexture, vec3(encoded.b * scale + offset, 0.5, 0.5)).b
                );
            } else {
                // dng_rgb_table stores samples with R outer (Z), G middle (Y), B inner (X).
                vec3 uvw = vec3(encoded.b, encoded.g, encoded.r) * scale + offset;
                sampled = texture(uDcpRgbTableTexture, uvw).rgb;
            }
            vec3 decoded = vec3(
                decodeRgbTableGammaChannel(sampled.r, uDcpRgbTableGamma),
                decodeRgbTableGammaChannel(sampled.g, uDcpRgbTableGamma),
                decodeRgbTableGammaChannel(sampled.b, uDcpRgbTableGamma)
            );
            return uDcpRgbTableOutMatrix * decoded;
        }

        vec3 applyEngineTone(vec3 color) {
            color = applyAdobeCurve(color);
            color = applyRgbToneCurves(color);
            color = applyDcpRgbTable(color);
            color = uOutputTransform * color;
            if (uConvertToGrayscale != 0) {
                float gray = max(dot(color, vec3(0.2126, 0.7152, 0.0722)), 0.0);
                color = vec3(gray);
            }
            return color;
        }
    """.trimIndent()

    val ADOBE_HDR_UNIFORMS = """
        uniform vec3 uAdobeHdrCurveJoin;
    """.trimIndent()

    val ADOBE_HDR_FUNCTIONS = """
        const float ADOBE_HDR_PEAK = ${RawHdrReferenceMath.HDR_PEAK_RATIO};
        const vec3 ADOBE_PROPHOTO_Y = vec3(0.2880402, 0.7118741, 0.0000857);

        float sampleAdobeHdrToneCurve(float value) {
            float x = max(value, 0.0);
            if (x <= uAdobeHdrCurveJoin.x) {
                return sampleProfileToneCurve(x);
            }
            float headroom = max(ADOBE_HDR_PEAK - uAdobeHdrCurveJoin.y, 0.25);
            float delta = max(uAdobeHdrCurveJoin.z, 0.0) * (x - uAdobeHdrCurveJoin.x);
            return uAdobeHdrCurveJoin.y + headroom * (delta / (headroom + delta));
        }

        void adobeRgbToneHdr(inout float maxValue, inout float midValue, inout float minValue) {
            float oldMax = maxValue;
            float oldMid = midValue;
            float oldMin = minValue;
            maxValue = sampleAdobeHdrToneCurve(oldMax);
            minValue = sampleAdobeHdrToneCurve(oldMin);
            if (abs(oldMax - oldMin) < 1e-6) {
                midValue = minValue;
            } else {
                midValue = minValue + ((maxValue - minValue) * (oldMid - oldMin) / (oldMax - oldMin));
            }
        }

        vec3 applyAdobeCurveHdr(vec3 color) {
            if (uProfileExposureSupportOverrange) {
                return applyAdobeCurve(color);
            }
            vec3 positive = max(color, vec3(0.0));
            float r = positive.r;
            float g = positive.g;
            float b = positive.b;

            if (r >= g) {
                if (g > b) {
                    adobeRgbToneHdr(r, g, b);
                } else if (b > r) {
                    adobeRgbToneHdr(b, r, g);
                } else if (b > g) {
                    adobeRgbToneHdr(r, b, g);
                } else {
                    r = sampleAdobeHdrToneCurve(r);
                    g = sampleAdobeHdrToneCurve(g);
                    b = g;
                }
            } else {
                if (r >= b) {
                    adobeRgbToneHdr(g, r, b);
                } else if (b > g) {
                    adobeRgbToneHdr(b, g, r);
                } else {
                    adobeRgbToneHdr(g, b, r);
                }
            }
            return vec3(r, g, b);
        }

        vec3 applyRgbToneCurvesHdr(vec3 color) {
            if (uRgbCurveEnabled == 0 || uRgbCurveSize <= 1.0) {
                return color;
            }
            vec3 positive = max(color, vec3(0.0));
            float exposure = max(positive.r, max(positive.g, positive.b));
            if (exposure <= 1.0) {
                return applyRgbToneCurves(positive);
            }
            vec3 edge = positive / exposure;
            vec3 atEdge = applyRgbToneCurves(edge);
            float edgeY = dot(atEdge, ADOBE_PROPHOTO_Y);
            if (edgeY <= 1e-6) return atEdge;
            vec3 edgeChromaticity = atEdge / edgeY;
            const float inward = 0.002;
            float tangent = max(
                dot(atEdge - applyRgbToneCurves(edge * (1.0 - inward)), ADOBE_PROPHOTO_Y) / inward,
                0.0
            );
            float blackY = dot(applyRgbToneCurves(vec3(0.0)), ADOBE_PROPHOTO_Y);
            float continuation = max(edgeY - blackY, 0.0);
            float extra = exposure - 1.0;
            const float kneeWidth = 0.25;
            float knee = kneeWidth * (1.0 - exp(-extra / kneeWidth));
            float rawDeltaY = max(continuation * extra + (tangent - continuation) * knee, 0.0);
            float headroom = max(ADOBE_HDR_PEAK - edgeY, 0.25);
            float rolledDeltaY = headroom * (rawDeltaY / (rawDeltaY + headroom));
            return atEdge + edgeChromaticity * rolledDeltaY;
        }

        vec3 applyDcpRgbTableHdr(vec3 color) {
            if (uDcpRgbTableEnabled == 0 || uDcpRgbTableDivisions <= 1.0) {
                return color;
            }
            vec3 tableRgb = max(uDcpRgbTableInMatrix * color, vec3(0.0));
            float exposure = max(tableRgb.r, max(tableRgb.g, tableRgb.b));
            if (exposure <= 1.0) {
                return applyDcpRgbTable(color);
            }
            vec3 edge = color / exposure;
            vec3 atEdge = applyDcpRgbTable(edge);
            float edgeY = dot(atEdge, ADOBE_PROPHOTO_Y);
            if (edgeY <= 1e-6) return atEdge;
            vec3 edgeChromaticity = atEdge / edgeY;
            const float inward = 0.002;
            float tangent = max(
                dot(atEdge - applyDcpRgbTable(edge * (1.0 - inward)), ADOBE_PROPHOTO_Y) / inward,
                0.0
            );
            float blackY = dot(applyDcpRgbTable(vec3(0.0)), ADOBE_PROPHOTO_Y);
            float continuation = max(edgeY - blackY, 0.0);
            float extra = exposure - 1.0;
            const float kneeWidth = 0.25;
            float knee = kneeWidth * (1.0 - exp(-extra / kneeWidth));
            float rawDeltaY = max(continuation * extra + (tangent - continuation) * knee, 0.0);
            float headroom = max(ADOBE_HDR_PEAK - edgeY, 0.25);
            float rolledDeltaY = headroom * (rawDeltaY / (rawDeltaY + headroom));
            return atEdge + edgeChromaticity * rolledDeltaY;
        }

        vec3 applyEngineHdrTone(vec3 color) {
            color = applyAdobeCurveHdr(color);
            color = applyRgbToneCurvesHdr(color);
            color = applyDcpRgbTableHdr(color);
            color = uOutputTransform * color;
            if (uConvertToGrayscale != 0) {
                float gray = max(dot(color, vec3(0.2126, 0.7152, 0.0722)), 0.0);
                color = vec3(gray);
            }
            return color;
        }
    """.trimIndent()

    val DEFINITION = RawEngineToneShaderDefinition(
        engineUniforms = ADOBE_COMBINED_UNIFORMS,
        engineFunctions = "$CURVE_COMBINED_FUNCTIONS\n$ADOBE_COMBINED_FUNCTIONS",
        profileUniforms = ADOBE_PROFILE_COMBINED_UNIFORMS,
        profileFunctions = ADOBE_PROFILE_COMBINED_FUNCTIONS,
        includeAdobeProfilePipeline = true,
        hdrEngineUniforms = ADOBE_HDR_UNIFORMS,
        hdrToneFunctions = ADOBE_HDR_FUNCTIONS,
    )
}

internal class AdobeCurveToneAlgorithm(
    quad: RawFullscreenQuad,
    private val dcpTextures: DcpTextureResources,
    private val curveTextures: RawCurveTextureResources,
) : RawRenderingEngineToneAlgorithm(quad, AdobeCurveToneShader.DEFINITION) {
    private var cachedHdrCurveSource: FloatArray? = null
    private var cachedHdrExposure: RawProfileExposureGl.Uniforms? = null
    private var cachedHdrExtension: RawHdrReferenceMath.LinearCurveExtension? = null

    override fun bindEngineResources(program: Int, input: RawEngineColorResources) {
        val hueSatMap = input.dcpRenderPlan?.hueSatMap?.takeIf {
            input.applyDcpHueSatMap && it.isValid
        }
        val lookTable = input.dcpRenderPlan?.lookTable?.takeIf { it.isValid }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        val hueSatTextureId = hueSatMap?.let(dcpTextures::ensureHueSatTexture)
        bindDcpTable(
            program = program,
            textureUnit = 2,
            textureUniform = "uDcpHueSatTexture",
            enabledUniform = "uDcpHueSatEnabled",
            divisionsUniform = "uDcpHueSatDivisions",
            encodingUniform = "uDcpHueSatEncoding",
            table = hueSatMap,
            textureId = hueSatTextureId,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        val lookTableTextureId = lookTable?.let(dcpTextures::ensureLookTableTexture)
        bindDcpTable(
            program = program,
            textureUnit = 3,
            textureUniform = "uDcpLookTableTexture",
            enabledUniform = "uDcpLookTableEnabled",
            divisionsUniform = "uDcpLookTableDivisions",
            encodingUniform = "uDcpLookTableEncoding",
            table = lookTable,
            textureId = lookTableTextureId,
        )
        RawProfileExposureGl.bindUniforms(program, input.profileExposure)
        val baseCurve = input.dcpRenderPlan?.toneCurveLut ?: ACR3Curve.samples()
        curveTextures.bind(
            program = program,
            curve = baseCurve,
        )
        val hdrJoinLoc = GLES30.glGetUniformLocation(program, "uAdobeHdrCurveJoin")
        if (hdrJoinLoc >= 0) {
            val ext = resolveHdrCurveExtension(baseCurve, input.profileExposure)
            GLES30.glUniform3f(hdrJoinLoc, ext.joinInput, ext.joinOutput, ext.joinSlope)
        }
        bindRgbTable(program, input.dcpRenderPlan?.rgbTable?.takeIf { it.isValid })
        bindRgbToneCurves(program, input.dcpRenderPlan?.rgbToneCurves?.takeIf { it.isValid })
        bindHncsColorCalibration(program, input.dcpRenderPlan?.hncsColorCalibration?.takeIf { it.isValid })
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uConvertToGrayscale"),
            if (input.dcpRenderPlan?.convertToGrayscale == true) 1 else 0,
        )
        RawGlesProgram.logErrors("AdobeCurveToneAlgorithm.bindEngineResources")
    }

    private fun resolveHdrCurveExtension(
        baseCurve: FloatArray,
        exposure: RawProfileExposureGl.Uniforms,
    ): RawHdrReferenceMath.LinearCurveExtension {
        val existing = cachedHdrExtension
        if (existing != null && cachedHdrCurveSource === baseCurve && cachedHdrExposure == exposure) {
            return existing
        }
        val sampleCount = 256
        val composed = FloatArray(sampleCount) { index ->
            val x = index.toFloat() / (sampleCount - 1).toFloat()
            val tonedX = if (exposure.toneEnabled) {
                if (x <= 0.25f) x * exposure.toneSlope
                else (exposure.toneA * x + exposure.toneB) * x + exposure.toneC
            } else {
                x
            }.coerceIn(0f, 1f)
            if (baseCurve.size <= 1) {
                tonedX
            } else {
                val pos = tonedX * (baseCurve.size - 1)
                val i0 = pos.toInt().coerceIn(0, baseCurve.size - 2)
                val frac = pos - i0
                baseCurve[i0] + (baseCurve[i0 + 1] - baseCurve[i0]) * frac
            }
        }
        return RawHdrReferenceMath.solveLinearCurveExtension(composed).also {
            cachedHdrCurveSource = baseCurve
            cachedHdrExposure = exposure
            cachedHdrExtension = it
        }
    }

    private fun bindRgbTable(program: Int, rgbTable: DcpRgbTable?) {
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uDcpRgbTableTexture"), RGB_TABLE_TEXTURE_UNIT)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uDcpRgbTableEnabled"),
            rgbTable?.dimensions ?: 0,
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uDcpRgbTableDivisions"),
            (rgbTable?.divisions ?: 1).toFloat(),
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uDcpRgbTableGamma"),
            rgbTable?.gamma ?: DcpRgbTable.GAMMA_LINEAR,
        )
        val inMatrix = rgbTable?.proPhotoToTableMatrix() ?: RawToneMappingGl.identityMatrix3x3()
        val outMatrix = rgbTable?.tableToProPhotoMatrix() ?: RawToneMappingGl.identityMatrix3x3()
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(program, "uDcpRgbTableInMatrix"),
            1,
            false,
            RawToneMappingGl.transposeMatrix3x3(inMatrix),
            0,
        )
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(program, "uDcpRgbTableOutMatrix"),
            1,
            false,
            RawToneMappingGl.transposeMatrix3x3(outMatrix),
            0,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + RGB_TABLE_TEXTURE_UNIT)
        GLES30.glBindTexture(
            GLES30.GL_TEXTURE_3D,
            rgbTable?.let(dcpTextures::ensureRgbTableTexture) ?: dcpTextures.ensureDummyTexture(),
        )
    }

    private fun bindRgbToneCurves(program: Int, curves: DcpRgbToneCurves?) {
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uRgbCurveTexture"), RGB_CURVE_TEXTURE_UNIT)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uRgbCurveEnabled"),
            if (curves != null) 1 else 0,
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uRgbCurveSize"),
            (curves?.sampleCount ?: 1).toFloat(),
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + RGB_CURVE_TEXTURE_UNIT)
        GLES30.glBindTexture(
            GLES30.GL_TEXTURE_2D,
            curves?.let(dcpTextures::ensureRgbCurveTexture) ?: dcpTextures.ensureDummy2DTexture(),
        )
    }

    private fun bindHncsColorCalibration(program: Int, calibration: DcpHncsColorCalibration?) {
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uDcpHncsColorMapTexture"),
            HNCS_COLOR_MAP_TEXTURE_UNIT,
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uDcpHncsColorMapEnabled"),
            if (calibration != null) 1 else 0,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + HNCS_COLOR_MAP_TEXTURE_UNIT)
        val textureId = calibration?.let(dcpTextures::ensureHncsColorMapTexture)
            ?: dcpTextures.ensureDummy2DTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        if (calibration == null) {
            return
        }
        val colorMap = calibration.colorMap
        GLES30.glUniform2i(
            GLES30.glGetUniformLocation(program, "uDcpHncsColorMapSize"),
            colorMap.width,
            colorMap.height,
        )
        GLES30.glUniform3f(
            GLES30.glGetUniformLocation(program, "uDcpHncsColorMapGrid"),
            colorMap.cbStart,
            colorMap.crStart,
            colorMap.divFactor,
        )
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(program, "uDcpHncsRgbToYcc"),
            1,
            false,
            RawToneMappingGl.transposeMatrix3x3(calibration.rgbToYccMatrix),
            0,
        )
        GLES30.glUniformMatrix3fv(
            GLES30.glGetUniformLocation(program, "uDcpHncsYccToRgb"),
            1,
            false,
            RawToneMappingGl.transposeMatrix3x3(calibration.yccToRgbMatrix),
            0,
        )
        GLES30.glUniform2fv(
            GLES30.glGetUniformLocation(program, "uDcpHncsGrayThresholds"),
            1,
            calibration.grayThresholds,
            0,
        )
        GLES30.glUniform4fv(
            GLES30.glGetUniformLocation(program, "uDcpHncsLowLightDesaturation"),
            1,
            calibration.lowLightDesaturation,
            0,
        )
    }

    companion object {
        private const val RGB_TABLE_TEXTURE_UNIT = 5
        private const val RGB_CURVE_TEXTURE_UNIT = 6
        private const val HNCS_COLOR_MAP_TEXTURE_UNIT = 8
    }

    private fun bindDcpTable(
        program: Int,
        textureUnit: Int,
        textureUniform: String,
        enabledUniform: String,
        divisionsUniform: String,
        encodingUniform: String,
        table: DcpHueSatMap?,
        textureId: Int?,
    ) {
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, textureUniform), textureUnit)
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, enabledUniform),
            if (table != null) 1 else 0,
        )
        GLES30.glUniform3i(
            GLES30.glGetUniformLocation(program, divisionsUniform),
            table?.hueDivisions ?: 1,
            table?.satDivisions ?: 1,
            table?.valueDivisions ?: 1,
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, encodingUniform),
            table?.encoding ?: DcpHueSatMap.ENCODING_LINEAR,
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + textureUnit)
        GLES30.glBindTexture(
            GLES30.GL_TEXTURE_3D,
            textureId ?: dcpTextures.ensureDummyTexture(),
        )
    }
}
