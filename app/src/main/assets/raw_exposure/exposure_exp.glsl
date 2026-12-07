uvec2 unsignedFloatQ(float value) {
    uint bits = floatBitsToUint(value) & 0x7fffffffu;
    int exponent = int(bits >> 23) - 127;
    uint mantissa = (bits & 0x7fffffu) | 0x800000u;
    int shift = exponent + 33;
    if (shift >= 0) return qShl(uvec2(mantissa, 0u), shift);
    if (shift <= -24) return uvec2(0u);
    return uvec2(mantissa >> (-shift), 0u);
}

float exposureExp(uvec2 absoluteArgument, bool negativeInput) {
    float argument = qToFloat(absoluteArgument, 0, false);
    int scale = int(argument * 1.442695 + 0.5);
    uvec2 range = qSmall(Q_LN2, uint(scale));
    bool residualNegative = qLess(absoluteArgument, range);
    uvec2 residual = residualNegative ? qSub(range, absoluteArgument) : qSub(absoluteArgument, range);
    residualNegative = residualNegative != negativeInput;
    uvec2 value = Q_ONE;
    for (int i = 16; i >= 0; --i) {
        uvec2 term = qMul(qMul(residual, Q_INVERSE[i]), value);
        value = residualNegative ? qSub(Q_ONE, term) : qAdd(Q_ONE, term);
    }
    return qToFloat(value, negativeInput ? -scale : scale, false);
}
