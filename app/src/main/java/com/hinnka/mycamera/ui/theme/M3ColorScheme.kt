package com.hinnka.mycamera.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Strict Material 3 Expressive Dark Color System (https://m3.material.io/styles/color/roles).
 *
 * Uses perceptually uniform OKLCH tonal derivation for seed colors and supports Android 12+
 * Material You [dynamicDarkColorScheme]. Surfaces intentionally carry subtle chromatic warmth
 * (never pure `#000000`) so layered tonal containers establish hierarchy without wireframe borders.
 */
fun buildM3DarkColorScheme(
    context: Context,
    seedColor: Color,
    useDynamicColor: Boolean
): ColorScheme {
    if (useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dynamic = dynamicDarkColorScheme(context)
        // Ensure surface hierarchy has clear tonal lift above pure black even on low-chroma wallpapers
        val surface = if (dynamic.surface.luminance() < 0.008f) {
            lerp(dynamic.surface, dynamic.primaryContainer, 0.14f)
        } else {
            dynamic.surface
        }
        return dynamic.copy(
            background = surface,
            surface = surface,
        )
    }
    return buildSeedM3DarkColorScheme(seedColor)
}

fun buildSeedM3DarkColorScheme(seedColor: Color): ColorScheme {
    val seedOklch = seedColor.toOklch()
    val hue = if (seedOklch.c < 0.015f) 32f else seedOklch.h
    val primaryChroma = seedOklch.c.coerceIn(0.11f, 0.19f)
    val secondaryChroma = (primaryChroma * 0.42f).coerceIn(0.032f, 0.065f)
    val tertiaryHue = (hue + 52f) % 360f
    val tertiaryChroma = (primaryChroma * 0.58f).coerceIn(0.05f, 0.10f)
    // Chromatic neutral surfaces give true M3 Expressive warmth instead of cold grey/black
    val neutralChroma = 0.020f
    val neutralVariantChroma = 0.032f

    fun toneColor(targetTone: Float, chroma: Float, targetHue: Float): Color {
        val l = (targetTone / 100f).coerceIn(0f, 1f)
        return oklchToSrgbInGamut(l = l, c = chroma, hDeg = targetHue)
    }

    // Luminous expressive primary (e.g. peach / soft amber / vivid lavender) + rich saturated container
    val primary = toneColor(80f, primaryChroma * 0.92f, hue)
    val onPrimary = ensureContrast(toneColor(18f, primaryChroma * 0.7f, hue), primary, preferDark = true)
    val primaryContainer = toneColor(38f, primaryChroma * 1.15f, hue)
    val onPrimaryContainer = ensureContrast(toneColor(93f, primaryChroma * 0.35f, hue), primaryContainer, preferDark = false)
    val inversePrimary = toneColor(58f, primaryChroma * 1.25f, hue)

    val secondary = toneColor(78f, secondaryChroma, hue)
    val onSecondary = ensureContrast(toneColor(20f, secondaryChroma, hue), secondary, preferDark = true)
    val secondaryContainer = toneColor(32f, secondaryChroma * 1.2f, hue)
    val onSecondaryContainer = ensureContrast(toneColor(92f, secondaryChroma * 0.6f, hue), secondaryContainer, preferDark = false)

    val tertiary = toneColor(80f, tertiaryChroma, tertiaryHue)
    val onTertiary = ensureContrast(toneColor(20f, tertiaryChroma * 0.7f, tertiaryHue), tertiary, preferDark = true)
    val tertiaryContainer = toneColor(34f, tertiaryChroma * 0.95f, tertiaryHue)
    val onTertiaryContainer = ensureContrast(toneColor(92f, tertiaryChroma * 0.45f, tertiaryHue), tertiaryContainer, preferDark = false)

    // Warm tinted M3 Surface Container ladder (distinct tonal elevation with zero borders needed)
    val surfaceLowest = toneColor(14f, neutralChroma * 0.85f, hue)
    val surface = toneColor(18f, neutralChroma, hue)
    val surfaceDim = toneColor(16f, neutralChroma, hue)
    val surfaceLow = toneColor(21f, neutralChroma * 1.05f, hue)
    val surfaceContainer = toneColor(24f, neutralChroma * 1.1f, hue)
    val surfaceHigh = toneColor(28f, neutralChroma * 1.18f, hue)
    val surfaceHighest = toneColor(33f, neutralChroma * 1.22f, hue)
    val surfaceBright = toneColor(37f, neutralChroma * 1.22f, hue)

    val onSurface = toneColor(92f, neutralChroma * 0.55f, hue)
    val surfaceVariant = toneColor(34f, neutralVariantChroma, hue)
    val onSurfaceVariant = toneColor(78f, neutralVariantChroma * 0.85f, hue)
    val outline = toneColor(58f, neutralVariantChroma, hue)
    val outlineVariant = toneColor(36f, neutralVariantChroma, hue)

    val inverseSurface = toneColor(92f, neutralChroma * 0.6f, hue)
    val inverseOnSurface = toneColor(20f, neutralChroma, hue)

    return darkColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        inversePrimary = inversePrimary,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
        background = surface,
        onBackground = onSurface,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceTint = primary,
        inverseSurface = inverseSurface,
        inverseOnSurface = inverseOnSurface,
        error = M3Error80,
        onError = M3Error20,
        errorContainer = M3Error30,
        onErrorContainer = M3Error90,
        outline = outline,
        outlineVariant = outlineVariant,
        scrim = Color.Black,
        surfaceBright = surfaceBright,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceHigh,
        surfaceContainerHighest = surfaceHighest,
        surfaceContainerLow = surfaceLow,
        surfaceContainerLowest = surfaceLowest,
        surfaceDim = surfaceDim,
    )
}

/**
 * High-impact Expressive accent derived from the active [ColorScheme.primary] for focal CTAs
 * (Expressive shutter core and primary full-width Quick Settings action pill).
 */
val ColorScheme.expressiveVividAccent: Color
    get() {
        val base = primary.toOklch()
        val hue = if (base.c < 0.015f) 32f else base.h
        val vividChroma = maxOf(base.c * 1.45f, 0.16f).coerceAtMost(0.22f)
        return oklchToSrgbInGamut(l = 0.64f, c = vividChroma, hDeg = hue)
    }

val ColorScheme.onExpressiveVividAccent: Color
    get() = ensureContrast(Color(0xFF1A0D07), expressiveVividAccent, preferDark = true)

/** Expressive tinted canvas color for M3 camera & full-screen chrome. */
val m3CanvasBackground: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.surface

// Official M3 Baseline Error Tonal Roles (Dark)
private val M3Error80 = Color(0xFFFFB4AB)
private val M3Error20 = Color(0xFF690005)
private val M3Error30 = Color(0xFF93000A)
private val M3Error90 = Color(0xFFFFDAD6)

private data class Oklch(val l: Float, val c: Float, val h: Float)

private fun Color.toOklch(): Oklch {
    val r = srgbToLinear(red)
    val g = srgbToLinear(green)
    val b = srgbToLinear(blue)

    val l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b
    val m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b
    val s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b

    val lCbrt = cbrt(l.toDouble()).toFloat()
    val mCbrt = cbrt(m.toDouble()).toFloat()
    val sCbrt = cbrt(s.toDouble()).toFloat()

    val okL = 0.2104542553f * lCbrt + 0.7936177850f * mCbrt - 0.0040720468f * sCbrt
    val okA = 1.9779984951f * lCbrt - 2.4285922050f * mCbrt + 0.4505937099f * sCbrt
    val okB = 0.0259040371f * lCbrt + 0.7827717662f * mCbrt - 0.8086757660f * sCbrt

    val chroma = hypot(okA, okB)
    val hue = ((atan2(okB.toDouble(), okA.toDouble()) * 180.0 / PI).toFloat() + 360f) % 360f
    return Oklch(okL, chroma, hue)
}

private fun oklchToSrgbInGamut(l: Float, c: Float, hDeg: Float): Color {
    val rad = hDeg * (PI / 180.0)
    val cosH = cos(rad).toFloat()
    val sinH = sin(rad).toFloat()

    fun tryConvert(chroma: Float): Triple<Float, Float, Float> {
        val a = chroma * cosH
        val b = chroma * sinH

        val lCbrt = l + 0.3963377774f * a + 0.2158037573f * b
        val mCbrt = l - 0.1055613458f * a - 0.0638541728f * b
        val sCbrt = l - 0.0894841775f * a - 1.2914855480f * b

        val lLin = lCbrt * lCbrt * lCbrt
        val mLin = mCbrt * mCbrt * mCbrt
        val sLin = sCbrt * sCbrt * sCbrt

        val rLin = +4.0767416621f * lLin - 3.3077115913f * mLin + 0.2309699292f * sLin
        val gLin = -1.2684380046f * lLin + 2.6097574011f * mLin - 0.3413193965f * sLin
        val bLin = -0.0041960863f * lLin - 0.7034186147f * mLin + 1.7076147010f * sLin
        return Triple(rLin, gLin, bLin)
    }

    var lo = 0f
    var hi = c
    var best = tryConvert(c)
    if (best.first !in 0f..1f || best.second !in 0f..1f || best.third !in 0f..1f) {
        repeat(10) {
            val mid = (lo + hi) * 0.5f
            val candidate = tryConvert(mid)
            if (candidate.first in 0f..1f && candidate.second in 0f..1f && candidate.third in 0f..1f) {
                lo = mid
                best = candidate
            } else {
                hi = mid
            }
        }
    }

    return Color(
        red = linearToSrgb(best.first.coerceIn(0f, 1f)),
        green = linearToSrgb(best.second.coerceIn(0f, 1f)),
        blue = linearToSrgb(best.third.coerceIn(0f, 1f)),
        alpha = 1f
    )
}

private fun srgbToLinear(c: Float): Float =
    if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

private fun linearToSrgb(c: Float): Float =
    if (c <= 0.0031308f) 12.92f * c else (1.055f * c.pow(1f / 2.4f) - 0.055f)

private fun contrastRatio(foreground: Color, background: Color): Float {
    val l1 = foreground.luminance()
    val l2 = background.luminance()
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}

private fun ensureContrast(candidate: Color, background: Color, preferDark: Boolean): Color {
    if (contrastRatio(candidate, background) >= 4.5f) return candidate
    val darkFallback = Color(0xFF18110E)
    val lightFallback = Color(0xFFFFF4EE)
    val primaryChoice = if (preferDark) darkFallback else lightFallback
    val secondaryChoice = if (preferDark) lightFallback else darkFallback
    return if (contrastRatio(primaryChoice, background) >= contrastRatio(secondaryChoice, background)) {
        primaryChoice
    } else {
        secondaryChoice
    }
}
