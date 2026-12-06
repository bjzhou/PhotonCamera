// Q56 mantissas keep elementary-function evaluation independent of GLES exp/log.
const uvec2 Q_ONE = uvec2(0u, 0x01000000u);
const uvec2 Q_LN2 = uvec2(0xf7d1cf79u, 0x00b17217u);
const uvec2 Q_INVERSE[25] = uvec2[25](
    uvec2(0x0u, 0x1000000u), uvec2(0x0u, 0x800000u), uvec2(0x55555555u, 0x555555u),
    uvec2(0x0u, 0x400000u), uvec2(0x33333333u, 0x333333u), uvec2(0xaaaaaaaau, 0x2aaaaau),
    uvec2(0x24924924u, 0x249249u), uvec2(0x0u, 0x200000u), uvec2(0x1c71c71cu, 0x1c71c7u),
    uvec2(0x99999999u, 0x199999u), uvec2(0x745d1745u, 0x1745d1u), uvec2(0x55555555u, 0x155555u),
    uvec2(0x13b13b13u, 0x13b13bu), uvec2(0x92492492u, 0x124924u), uvec2(0x11111111u, 0x111111u),
    uvec2(0x0u, 0x100000u), uvec2(0xf0f0f0fu, 0xf0f0fu), uvec2(0x8e38e38eu, 0xe38e3u),
    uvec2(0x5e50d794u, 0xd7943u), uvec2(0xccccccccu, 0xcccccu), uvec2(0xc30c30cu, 0xc30c3u),
    uvec2(0xba2e8ba2u, 0xba2e8u), uvec2(0x2c8590b2u, 0xb2164u), uvec2(0xaaaaaaaau, 0xaaaaau),
    uvec2(0xa3d70a3du, 0xa3d70u)
);

bool qLess(uvec2 a, uvec2 b) {
    return a.y < b.y || (a.y == b.y && a.x < b.x);
}

uvec2 qAdd(uvec2 a, uvec2 b) {
    uint low = a.x + b.x;
    return uvec2(low, a.y + b.y + uint(low < a.x));
}

uvec2 qSub(uvec2 a, uvec2 b) {
    return uvec2(a.x - b.x, a.y - b.y - uint(a.x < b.x));
}

uvec2 qShl(uvec2 a, int amount) {
    if (amount == 0) return a;
    if (amount >= 32) return uvec2(0u, a.x << (amount - 32));
    return uvec2(a.x << amount, (a.y << amount) | (a.x >> (32 - amount)));
}

uint qShrWord(uvec2 a, int amount) {
    if (amount == 0) return a.x;
    if (amount >= 32) return a.y >> (amount - 32);
    return (a.x >> amount) | (a.y << (32 - amount));
}

uvec2 qSmall(uvec2 a, uint n) {
    uint low;
    uint high;
    umulExtended(a.x, n, high, low);
    return uvec2(low, a.y * n + high);
}

uvec2 qMul(uvec2 a, uvec2 b) {
    uint p00high, p00low, p01high, p01low, p10high, p10low, p11high, p11low;
    umulExtended(a.x, b.x, p00high, p00low);
    umulExtended(a.x, b.y, p01high, p01low);
    umulExtended(a.y, b.x, p10high, p10low);
    umulExtended(a.y, b.y, p11high, p11low);
    uvec2 middle = qAdd(qAdd(uvec2(p00high, 0u), uvec2(p01low, 0u)), uvec2(p10low, 0u));
    uvec2 upper = qAdd(qAdd(uvec2(p01high, 0u), uvec2(p10high, 0u)), uvec2(p11low, p11high));
    upper = qAdd(upper, uvec2(middle.y, 0u));
    return uvec2((middle.x >> 24) | (upper.x << 8), (upper.x >> 24) | (upper.y << 8));
}

uvec2 qFraction(uint numerator, uint denominator) {
    uvec2 quotient = uvec2(0u);
    for (int i = 0; i < 56; ++i) {
        quotient = qShl(quotient, 1);
        numerator <<= 1;
        if (numerator >= denominator) {
            quotient.x |= 1u;
            numerator -= denominator;
        }
    }
    return quotient;
}

float qToFloat(uvec2 value, int scale, bool negative) {
    if ((value.x | value.y) == 0u) return 0.0;
    int top = value.y != 0u ? 32 + findMSB(value.y | 1u) : findMSB(value.x | 1u);
    int cut = top - 23;
    uint rounded;
    if (cut <= 0) {
        rounded = value.x << (-cut);
    } else {
        rounded = qShrWord(value, cut);
        uvec2 tail = qSub(value, qShl(uvec2(rounded, 0u), cut));
        uvec2 midpoint = qShl(uvec2(1u, 0u), cut - 1);
        if (qLess(midpoint, tail) || (all(equal(midpoint, tail)) && (rounded & 1u) != 0u)) ++rounded;
    }
    uint exponent = uint(top - 56 + scale + 127);
    return uintBitsToFloat((negative ? 0x80000000u : 0u) | ((exponent << 23) + rounded - 0x800000u));
}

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
