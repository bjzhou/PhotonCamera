float sceneExp(float positiveLog) {
    uint bits = floatBitsToUint(positiveLog);
    int exponent = int(bits >> 23) - 127;
    uint mantissa = (bits & 0x7fffffu) | 0x800000u;
    if (positiveLog == 0.0) return 1.0;
    uvec2 inputValue = qShl(uvec2(mantissa, 0u), exponent + 33);
    int scale = int(positiveLog * 1.442695 + 0.5);
    uvec2 range = qSmall(Q_LN2, uint(scale));
    bool negative = qLess(inputValue, range);
    uvec2 residual = negative ? qSub(range, inputValue) : qSub(inputValue, range);
    uvec2 value = Q_ONE;
    for (int i = 16; i >= 0; --i) {
        uvec2 term = qMul(qMul(residual, Q_INVERSE[i]), value);
        value = negative ? qSub(Q_ONE, term) : qAdd(Q_ONE, term);
    }
    return qToFloat(value, scale, false);
}

float sceneLog(float positive) {
    uint bits = floatBitsToUint(positive);
    int exponent = int(bits >> 23) - 127;
    uint mantissa = (bits & 0x7fffffu) | 0x800000u;
    uint unit = 0x800000u;
    if (mantissa > 0xb504f3u) {
        unit <<= 1;
        ++exponent;
    }
    bool remainderNegative = mantissa < unit;
    uint diff = remainderNegative ? unit - mantissa : mantissa - unit;
    if (exponent == 0 && diff != 0u && diff <= 65535u) {
        // Factor the small difference out of log(1+d). This keeps the
        // intermediate significand near one when log is close to zero.
        int fraction = unit == 0x800000u ? 23 : 24;
        uvec2 difference = qShl(uvec2(diff, 0u), 56 - fraction);
        uvec2 factor = Q_INVERSE[8];
        for (int i = 7; i >= 0; --i) {
            uvec2 term = qMul(factor, difference);
            factor = remainderNegative ? qAdd(Q_INVERSE[i], term) : qSub(Q_INVERSE[i], term);
        }
        int exponentOfDifference = findMSB(diff | 1u);
        uvec2 normalized = qShl(uvec2(diff, 0u), 56 - exponentOfDifference);
        return qToFloat(qMul(factor, normalized), exponentOfDifference - fraction, remainderNegative);
    }
    uvec2 ratio = qFraction(diff, mantissa + unit);
    uvec2 squared = qMul(ratio, ratio);
    uvec2 term = ratio;
    uvec2 sum = term;
    for (int i = 2; i < 25; i += 2) {
        term = qMul(term, squared);
        sum = qAdd(sum, qMul(term, Q_INVERSE[i]));
    }
    uvec2 remainder = qShl(sum, 1);
    uvec2 range = qSmall(Q_LN2, uint(abs(exponent)));
    bool exponentNegative = exponent < 0;
    if (remainderNegative == exponentNegative) {
        return qToFloat(qAdd(range, remainder), 0, exponentNegative);
    }
    if (qLess(range, remainder)) {
        return qToFloat(qSub(remainder, range), 0, remainderNegative);
    }
    return qToFloat(qSub(range, remainder), 0, exponentNegative);
}
