package com.reelkit.app.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.reelkit.app.data.prefs.ThemeMode

private val Obsidian = Color(0xFF0B0D12)
private val StudioSurface = Color(0xFF151923)
private val Elevated = Color(0xFF1E2433)
private val Coral = Color(0xFFFF4D6D)
private val Violet = Color(0xFF7B61FF)
private val Cyan = Color(0xFF22D3EE)
private val Success = Color(0xFF10B981)
private val Warning = Color(0xFFF59E0B)

private val DarkColors = darkColorScheme(
    primary = Coral, onPrimary = Color.White, secondary = Violet, onSecondary = Color.White,
    tertiary = Cyan, background = Obsidian, onBackground = Color(0xFFF4F5F8),
    surface = StudioSurface, onSurface = Color(0xFFF4F5F8), surfaceVariant = Elevated,
    onSurfaceVariant = Color(0xFFB4BAC8), error = Color(0xFFFF6B6B),
)
private val LightColors = lightColorScheme(
    primary = Color(0xFFCA2949), onPrimary = Color.White, secondary = Color(0xFF6549E7),
    onSecondary = Color.White, tertiary = Color(0xFF007F96), background = Color(0xFFF5F6FA),
    onBackground = Color(0xFF171923), surface = Color.White, onSurface = Color(0xFF171923),
    surfaceVariant = Color(0xFFE9EBF2), onSurfaceVariant = Color(0xFF535968),
)

private val StudioTypography = androidx.compose.material3.Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-0.6).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 25.sp, lineHeight = 31.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 19.sp),
)

@Composable
fun ReelKitTheme(themeMode: ThemeMode, content: @Composable () -> Unit) {
    val isDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val scheme = if (isDark) DarkColors else LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !isDark
            insets.isAppearanceLightNavigationBars = !isDark
            if (Build.VERSION.SDK_INT < 35) {
                @Suppress("DEPRECATION")
                run {
                    window.statusBarColor = scheme.background.toArgb()
                    window.navigationBarColor = scheme.background.toArgb()
                }
            }
        }
    }
    MaterialTheme(colorScheme = scheme, typography = StudioTypography, content = content)
}

object ReelKitPalette {
    val coral = Coral
    val violet = Violet
    val cyan = Cyan
    val success = Success
    val warning = Warning
    val card = Elevated
}
