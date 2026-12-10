package com.hinnka.mycamera.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.hinnka.mycamera.data.CameraUiStyle
import com.hinnka.mycamera.data.UserPreferencesRepository
import com.hinnka.mycamera.model.AppAppearance

val LocalCameraUiStyle = staticCompositionLocalOf { CameraUiStyle.CLASSIC }

private data class ThemePreferencesSnapshot(
    val accentColor: Int = AppAppearance.DEFAULT_ACCENT_COLOR,
    val uiStyle: CameraUiStyle = CameraUiStyle.CLASSIC,
    val useDynamicColor: Boolean = true,
)

private val DarkColorScheme = darkColorScheme(
    primary = DefaultAccentColor,
    background = DarkBackground,
    surface = DarkSurface,
    surfaceVariant = DarkSurfaceVariant,
    onPrimary = Color.White,
    onSecondary = Color.White,
    onTertiary = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    onSurfaceVariant = TextSecondary
)

private val LightColorScheme = lightColorScheme(
    primary = DefaultAccentColor
)

@Composable
fun PhotonCameraTheme(
    darkTheme: Boolean = true, // 相机应用默认深色主题
    dynamicColor: Boolean = false, // Classic 模式禁用动态颜色以保持一致性；M3 模式遵循用户偏好
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    // 只订阅主题相关字段，不初始化相机资源；UserPreferences 字段按需解析。
    val themePrefsFlow = remember(context.applicationContext) {
        UserPreferencesRepository(context.applicationContext).flow {
            ThemePreferencesSnapshot(
                accentColor = it.accentColor,
                uiStyle = it.uiStyle,
                useDynamicColor = it.useDynamicColor,
            )
        }
    }
    val themePrefs by themePrefsFlow.collectAsState(initial = ThemePreferencesSnapshot())
    val uiStyle = themePrefs.uiStyle
    val accent = Color(themePrefs.accentColor)

    val colorScheme = if (uiStyle == CameraUiStyle.MATERIAL3) {
        remember(context, accent, themePrefs.useDynamicColor) {
            buildM3DarkColorScheme(
                context = context,
                seedColor = accent,
                useDynamicColor = themePrefs.useDynamicColor
            )
        }
    } else {
        val baseColorScheme = when {
            dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> DarkColorScheme
            else -> LightColorScheme
        }
        remember(baseColorScheme, accent) {
            val container = lerp(baseColorScheme.surface, accent, 0.22f)
            val onAccent = accentContentColor(accent)
            val onContainer = accentContentColor(container)
            baseColorScheme.copy(
                primary = accent,
                onPrimary = onAccent,
                primaryContainer = container,
                onPrimaryContainer = onContainer,
                secondary = accent,
                onSecondary = onAccent,
                secondaryContainer = container,
                onSecondaryContainer = onContainer,
                tertiary = accent,
                onTertiary = onAccent,
                tertiaryContainer = container,
                onTertiaryContainer = onContainer,
                inversePrimary = accent,
                surfaceTint = accent
            )
        }
    }

    val typography = if (uiStyle == CameraUiStyle.MATERIAL3) M3Typography else Typography
    val shapes = if (uiStyle == CameraUiStyle.MATERIAL3) M3Shapes else Shapes()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context.findActivity()
            if (activity != null) {
                val window = activity.window
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
            }
            view.isForceDarkAllowed = false
        }
    }

    CompositionLocalProvider(LocalCameraUiStyle provides uiStyle) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = shapes,
            content = content
        )
    }
}

private fun android.content.Context.findActivity(): Activity? {
    var context = this
    while (context is android.content.ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
