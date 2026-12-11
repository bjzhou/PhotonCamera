package com.hinnka.mycamera.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Official Material 3 Type Scale tokens (https://m3.material.io/styles/typography/type-scale-tokens).
 */
val M3Typography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 57.sp,
        lineHeight = 64.sp,
        letterSpacing = (-0.25).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 45.sp,
        lineHeight = 52.sp,
        letterSpacing = 0.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 44.sp,
        letterSpacing = 0.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
)

/** Apply tabular numerals for optical readouts (shutter, ISO, EV, focal length, timers). */
fun TextStyle.tabularNumerals(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * Official Material 3 Shape Scale tokens (https://m3.material.io/styles/shape/shape-scale-tokens).
 */
val M3Shapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Expressive shape tokens dedicated to M3 camera surfaces and morphing controls. */
object M3CameraShapeTokens {
    val ViewfinderCornerRadius = 24.dp
    val XpanViewfinderCornerRadius = 16.dp
    val SheetTopShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val TopSheetBottomShape = RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp)
    val FloatingToolbarShape = CircleShape
    val SelectedIconToggleRadius = 14.dp
    val UnselectedIconToggleRadius = 22.dp
    val ParameterStripShape = RoundedCornerShape(20.dp)
    val ParameterActivePillShape = RoundedCornerShape(16.dp)
    val ParameterRulerCardShape = RoundedCornerShape(24.dp)
    val QuickSettingCardShape = RoundedCornerShape(18.dp)
    val GalleryThumbShape = RoundedCornerShape(16.dp)
}

/**
 * Official Material 3 Motion tokens (https://m3.material.io/styles/motion/overview).
 * Separates spatial spring physics (movement/morphing) from non-overshooting effects transitions.
 */
object M3Motion {
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val StandardEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    fun <T> fastSpatial() = spring<T>(
        dampingRatio = 0.78f,
        stiffness = 700f,
    )

    fun <T> defaultSpatial() = spring<T>(
        dampingRatio = 0.84f,
        stiffness = 380f,
    )

    fun dpFastSpatial() = spring<Dp>(
        dampingRatio = 0.78f,
        stiffness = 650f,
    )

    fun offsetSpatial() = spring<IntOffset>(
        dampingRatio = 0.84f,
        stiffness = 420f,
    )

    fun <T> fastEffects() = tween<T>(
        durationMillis = 150,
        easing = StandardEasing,
    )

    fun <T> defaultEffects() = tween<T>(
        durationMillis = 220,
        easing = EmphasizedDecelerate,
    )

    fun <T> effectsSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 800f,
    )

    fun enterVertical() = tween<IntSize>(
        durationMillis = 220,
        easing = EmphasizedDecelerate,
    )

    fun exitVertical() = tween<IntSize>(
        durationMillis = 160,
        easing = EmphasizedAccelerate,
    )
}
