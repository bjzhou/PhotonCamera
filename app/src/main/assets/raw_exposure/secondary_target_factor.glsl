uniform int uSecondaryFactorWordOffset;

float secondaryFactor(float ratio) {
    uint bits = floatBitsToUint(ratio);
    uint start = uint(uSecondaryFactorWordOffset);
    uint firstRatio = records[start];
    uint endRatio = records[start + 1u];
    if (bits < firstRatio) return uintBitsToFloat(0x3f44ec4fu);
    if (bits >= endRatio) return uintBitsToFloat(0x3fa66666u);
    uint index = bits - firstRatio;
    uint block = start + 2u + 3u * (index >> 5);
    uint mask = 0xffffffffu >> (31u - (index & 31u));
    uint lo = uint(bitCount(records[block + 1u] & mask));
    uint hi = uint(bitCount(records[block + 2u] & mask));
    return uintBitsToFloat(records[block] + lo + 2u * hi);
}
