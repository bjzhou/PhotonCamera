float divideNormal(float numerator, float denominator) {
    if (numerator == 0.0) return numerator;
    uint left = floatBitsToUint(numerator);
    uint right = floatBitsToUint(denominator);
    uint signBit = (left ^ right) & 0x80000000u;
    int exponent = int((left >> 23) & 255u) - int((right >> 23) & 255u);
    uint divisor = (right & 0x7fffffu) | 0x800000u;
    uint remainder = (left & 0x7fffffu) | 0x800000u;
    if (remainder < divisor) {
        remainder <<= 1;
        --exponent;
    }
    remainder -= divisor;
    uint significand = 1u;
    for (int bit = 22; bit >= 0; --bit) {
        significand <<= 1;
        remainder <<= 1;
        if (remainder >= divisor) {
            significand |= 1u;
            remainder -= divisor;
        }
    }
    uint twice = remainder << 1;
    if (twice > divisor || (twice == divisor && (significand & 1u) != 0u)) ++significand;
    return uintBitsToFloat(signBit | ((uint(exponent + 127) << 23) + significand - 0x800000u));
}
