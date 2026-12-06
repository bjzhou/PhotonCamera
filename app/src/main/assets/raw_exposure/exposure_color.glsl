// The including shader defines int exposureColorLookup(int table, int index).
// Table 0 maps contrast and table 1 maps gamma. Both contain 4096 signed entries.

#ifndef EXACT
#define EXACT
#endif

struct ExposureColorParameters {
    uint gainShift;
    uint gainMultiplier;
    int highlightSaturation;
    int shadowSaturationDelta;
};

ExposureColorParameters exposureColorParameters(float relativeTet, vec2 saturation) {
    // Keep the multiplier in Q15 and apply its power of two shift to the raw code first.
    EXACT float gain = (1.0 / 32767.0) * 4095.0 * relativeTet;
    uint gainShift = uint(clamp(int(floatBitsToUint(gain) >> 23u) - 127, 0, 16));
    EXACT float gainMultiplier = (gain / float(1u << gainShift)) * 32768.0;
    uint quantizedGain = uint(clamp(roundEven(gainMultiplier), 0.0, 65535.0));
    ivec2 saturationQ12 = ivec2(clamp(saturation * 4096.0, vec2(-32768.0), vec2(32767.0)));
    return ExposureColorParameters(gainShift, quantizedGain, saturationQ12.x, saturationQ12.y - saturationQ12.x);
}

int roundExposureColorQ12(int value) {
    return (value + 2048) >> 12;
}

ivec3 roundExposureColorQ12(ivec3 value) {
    return (value + 2048) >> 12;
}

// A one-ULP reciprocal difference can move gamma sampling across a half integer.
// Recover the correctly rounded float for the positive 12-bit denominator with integer arithmetic.
float exposureColorReciprocal(uint denominator) {
    int highBit = findMSB(denominator | 1u);
    if ((denominator & (denominator - 1u)) == 0u) {
        return uintBitsToFloat(uint(127 - highBit) << 23u);
    }
    uint numeratorHigh = 1u << 24u;
    uint quotientHigh = numeratorHigh / denominator;
    uint numeratorLow = (numeratorHigh - quotientHigh * denominator) << uint(highBit);
    uint quotientLow = numeratorLow / denominator;
    uint mantissa = (quotientHigh << uint(highBit)) + quotientLow;
    uint remainderTwice = (numeratorLow - quotientLow * denominator) * 2u;
    if (remainderTwice > denominator || (remainderTwice == denominator && (mantissa & 1u) != 0u)) {
        mantissa += 1u;
    }
    return uintBitsToFloat((uint(126 - highBit) << 23u) | (mantissa & 0x7fffffu));
}

uvec3 exposePixel(uvec3 rgb, ExposureColorParameters parameters) {
    uvec3 scaled = min(rgb << parameters.gainShift, uvec3(65535u));
    uvec3 product = min(scaled * parameters.gainMultiplier, uvec3(0x7fffffffu));
    uvec3 exposed = min((product + 16384u) >> 15u, uvec3(4095u));

    uint low = min(exposed.r, min(exposed.g, exposed.b));
    uint high = max(exposed.r, max(exposed.g, exposed.b));
    uint halfRange = (low + high + 1u) >> 1u;
    int contrastIndex = int((halfRange + high + 1u) >> 1u);
    float inverseContrastIndex = exposureColorReciprocal(uint(max(contrastIndex, 1)));
    EXACT float contrast = clamp(float(exposureColorLookup(0, contrastIndex)) * inverseContrastIndex, 1.0, 32767.0);
    EXACT vec3 punched = vec3(exposed) * contrast;
    ivec3 gammaIndex = ivec3(min(roundEven(punched), vec3(4095.0)));
    ivec3 curved = ivec3(exposureColorLookup(1, gammaIndex.r), exposureColorLookup(1, gammaIndex.g),
                        exposureColorLookup(1, gammaIndex.b));

    int darkest = min(curved.r, min(curved.g, curved.b));
    int brightest = max(curved.r, max(curved.g, curved.b));
    int midpoint = (darkest + brightest + 1) >> 1;
    int shadow = 4095 - midpoint;
    int shadowWeight = roundExposureColorQ12(shadow * shadow);
    int saturation = parameters.highlightSaturation + roundExposureColorQ12(shadowWeight * parameters.shadowSaturationDelta);
    ivec3 saturated = max(midpoint + roundExposureColorQ12((curved - midpoint) * saturation), ivec3(0));

    int colorRange = roundExposureColorQ12(brightest * (4095 - darkest));
    // This blend rounds the range and its square separately. 20972 is 0.64 in Q15.
    int originalWeight = (roundExposureColorQ12(colorRange * colorRange) * 20972 + 16384) >> 15;
    ivec3 mixed = saturated + roundExposureColorQ12((curved - saturated) * originalWeight);
    return uvec3(clamp((mixed + 8) >> 4, ivec3(0), ivec3(255)));
}

uvec3 exposePixel(uvec3 rgb, float relativeTet, vec2 saturation) {
    return exposePixel(rgb, exposureColorParameters(relativeTet, saturation));
}
