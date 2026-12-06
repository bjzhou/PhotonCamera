// IEEE-754 ties-to-even division for finite positive normal inputs and a normal result.
float divideNormal(float numerator, float denominator) {
    if (numerator == 0.0) return 0.0;
    if (denominator == 0.0) return uintBitsToFloat(0x7f800000u);
    uint left = floatBitsToUint(numerator);
    uint right = floatBitsToUint(denominator);
    int exponent = int(left >> 23) - int(right >> 23);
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
    return uintBitsToFloat((uint(exponent + 127) << 23) + significand - 0x800000u);
}
