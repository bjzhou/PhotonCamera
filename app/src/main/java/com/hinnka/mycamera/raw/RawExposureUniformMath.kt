package com.hinnka.mycamera.raw

import kotlin.math.abs

/** Q56 evaluation and binary32 rounding for the RAW AE solver's metadata uniforms. */
internal object RawExposureUniformMath {
    private const val FRACTION_BITS = 56
    private const val ONE_Q56 = 1L shl FRACTION_BITS
    private const val LN2_Q56 = 0x00b17217f7d1cf79L
    private const val WORD_MASK = 0xffffffffL
    private const val FLOAT_HIDDEN_BIT = 1 shl 23
    private val inverse = LongArray(25) { ONE_Q56 / (it + 1) }

    fun logTet(tet: Float): Float {
        val bits = tet.toRawBits()
        var exponent = (bits ushr 23) - 127
        val mantissa = (bits and (FLOAT_HIDDEN_BIT - 1)) or FLOAT_HIDDEN_BIT
        var unit = FLOAT_HIDDEN_BIT
        if (mantissa > 0xb504f3) {
            unit = unit shl 1
            exponent++
        }

        val remainderNegative = mantissa < unit
        val difference = abs(mantissa - unit)
        if (exponent == 0 && difference in 1..65535) {
            // Keep the significand near one before rounding a log close to zero.
            val mantissaBits = if (unit == FLOAT_HIDDEN_BIT) 23 else 24
            val differenceQ56 = difference.toLong() shl (FRACTION_BITS - mantissaBits)
            var factor = inverse[8]
            for (index in 7 downTo 0) {
                val term = multiplyQ56(factor, differenceQ56)
                factor = if (remainderNegative) inverse[index] + term else inverse[index] - term
            }
            val top = 31 - Integer.numberOfLeadingZeros(difference)
            val normalized = difference.toLong() shl (FRACTION_BITS - top)
            return roundToFloat(multiplyQ56(factor, normalized), top - mantissaBits, remainderNegative)
        }

        val ratio = fractionQ56(difference, mantissa + unit)
        val squared = multiplyQ56(ratio, ratio)
        var term = ratio
        var sum = term
        for (index in 2 until inverse.size step 2) {
            term = multiplyQ56(term, squared)
            sum += multiplyQ56(term, inverse[index])
        }
        val remainder = sum shl 1
        val range = LN2_Q56 * exponent
        val logarithm = if (remainderNegative) range - remainder else range + remainder
        return roundToFloat(abs(logarithm), 0, logarithm < 0)
    }

    fun compensationGain(stops: Float): Float {
        if (stops >= 128f) return Float.POSITIVE_INFINITY
        if (stops < -126f) return StrictMath.pow(2.0, stops.toDouble()).toFloat()

        val bits = stops.toRawBits() and Int.MAX_VALUE
        val mantissa = ((bits and (FLOAT_HIDDEN_BIT - 1)) or FLOAT_HIDDEN_BIT).toLong()
        val shift = (bits ushr 23) - 127 + FRACTION_BITS - 23
        val stopsQ56 = when {
            shift >= 0 -> mantissa shl shift
            shift <= -24 -> 0L
            else -> mantissa ushr -shift
        }
        val argument = multiplyQ56(stopsQ56, LN2_Q56)
        val scale = (roundToFloat(argument, 0, false) * 1.442695f + 0.5f).toInt()
        val range = LN2_Q56 * scale
        val negative = stops < 0f
        val residualNegative = (argument < range) != negative
        val residual = abs(argument - range)
        var value = ONE_Q56
        for (index in 16 downTo 0) {
            val term = multiplyQ56(multiplyQ56(residual, inverse[index]), value)
            value = if (residualNegative) ONE_Q56 - term else ONE_Q56 + term
        }
        return roundToFloat(value, if (negative) -scale else scale, false)
    }

    private fun fractionQ56(numerator: Int, denominator: Int): Long {
        var remainder = numerator.toLong()
        var quotient = 0L
        repeat(FRACTION_BITS / 7) {
            remainder = remainder shl 7
            val digit = remainder / denominator
            quotient = (quotient shl 7) or digit
            remainder -= digit * denominator
        }
        return quotient
    }

    private fun multiplyQ56(first: Long, second: Long): Long {
        val firstLow = first and WORD_MASK
        val secondLow = second and WORD_MASK
        val firstHigh = first ushr 32
        val secondHigh = second ushr 32
        val crossLeft = firstLow * secondHigh
        val crossRight = firstHigh * secondLow
        val middle = ((firstLow * secondLow) ushr 32) + (crossLeft and WORD_MASK) + (crossRight and WORD_MASK)
        val upper = firstHigh * secondHigh + (crossLeft ushr 32) + (crossRight ushr 32) + (middle ushr 32)
        return (upper shl 8) or ((middle and WORD_MASK) ushr 24)
    }

    private fun roundToFloat(value: Long, scale: Int, negative: Boolean): Float {
        if (value == 0L) return 0f
        val top = 63 - java.lang.Long.numberOfLeadingZeros(value)
        val cut = top - 23
        var rounded = if (cut <= 0) value shl -cut else value ushr cut
        if (cut > 0) {
            val tail = value - (rounded shl cut)
            val midpoint = 1L shl (cut - 1)
            if (tail > midpoint || (tail == midpoint && (rounded and 1L) != 0L)) rounded++
        }
        val exponent = top - FRACTION_BITS + scale + 127
        val bits = (exponent shl 23) + rounded.toInt() - FLOAT_HIDDEN_BIT
        return Float.fromBits(if (negative) bits or Int.MIN_VALUE else bits)
    }
}
