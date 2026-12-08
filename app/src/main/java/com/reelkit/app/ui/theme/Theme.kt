package com.reelkit.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.reelkit.app.ads.findActivity
import com.reelkit.app.data.prefs.ThemeMode

private val Obsidian = Color(0xFF0B0D14)
private val StudioSurface = Color(0xFF141824)
private val ElevatedDark = Color(0xFF1C2233)
private val DarkOutline = Color(0xFF333C52)
private val DarkOutlineVariant = Color(0xFF232A3C)

private val Porcelain = Color(0xFFF6F7FB)
private val PureWhite = Color(0xFFFFFFFF)
private val SoftTint = Color(0xFFEEF1F8)
private val LightOutline = Color(0xFFC5CDDC)
private val LightOutlineVariant = Color(0xFFE3E8F2)

private val CoralDark = Color(0xFFFF4D6D)
private val CoralLight = Color(0xFFE11D48)
private val VioletDark = Color(0xFF7B61FF)
private val VioletLight = Color(0xFF635BFF)
private val CyanDark = Color(0xFF22D3EE)
private val CyanLight = Color(0xFF0891B2)
private val Success = Color(0xFF10B981)
private val Warning = Color(0xFFF59E0B)

private val DarkColors = darkColorScheme(
    primary = CoralDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3E1624),
    onPrimaryContainer = Color(0xFFFFD9E0),
    secondary = VioletDark,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF231D46),
    onSecondaryContainer = Color(0xFFE0DAFF),
    tertiary = CyanDark,
    background = Obsidian,
    surface = StudioSurface,
    surfaceVariant = ElevatedDark,
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF8FAFC),
    onSurfaceVariant = Color(0xFF9AA5BA),
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
)

private val LightColors = lightColorScheme(
    primary = CoralLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE4EA),
    onPrimaryContainer = Color(0xFF881337),
    secondary = VioletLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDE9FE),
    onSecondaryContainer = Color(0xFF312E81),
    tertiary = CyanLight,
    background = Porcelain,
    surface = PureWhite,
    surfaceVariant = SoftTint,
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF525E75),
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
)

private val StudioTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 32.sp,
        lineHeight = 40.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 34.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 29.sp,
        letterSpacing = 0.15.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 25.sp,
        letterSpacing = 0.15.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.15.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 22.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 19.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.15.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.15.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.15.sp,
    ),
)

private val LocalIsDarkTheme = staticCompositionLocalOf { true }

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
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !isDark
            insets.isAppearanceLightNavigationBars = !isDark
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                @Suppress("DEPRECATION")
                window.statusBarColor = scheme.background.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = scheme.surface.toArgb()
            }
        }
    }
    CompositionLocalProvider(LocalIsDarkTheme provides isDark) {
        MaterialTheme(
            colorScheme = scheme,
            typography = StudioTypography,
            content = content,
        )
    }
}

object ReelKitPalette {
    val coral: Color
        @Composable get() = if (LocalIsDarkTheme.current) CoralDark else CoralLight
    val coralBright = CoralDark
    val violet: Color
        @Composable get() = if (LocalIsDarkTheme.current) VioletDark else VioletLight
    val violetBright = VioletDark
    val cyan: Color
        @Composable get() = if (LocalIsDarkTheme.current) CyanDark else CyanLight
    val cyanBright = CyanDark
    val success = Success
    val warning = Warning
    val card: Color
        @Composable get() = MaterialTheme.colorScheme.surface
    val playerCanvas = Obsidian
    val playerScrim = Obsidian.copy(alpha = 0.84f)
    val cardBorder = 1.dp
    val cardElevation = 2.dp
    val brandGradient: Brush
        @Composable get() {
            val dark = LocalIsDarkTheme.current
            return Brush.linearGradient(
                listOf(if (dark) CoralDark else CoralLight, if (dark) VioletDark else VioletLight),
            )
        }
    val subtleGradient: Brush
        @Composable get() {
            val dark = LocalIsDarkTheme.current
            return Brush.horizontalGradient(
                listOf(
                    (if (dark) CoralDark else CoralLight).copy(alpha = 0.10f),
                    (if (dark) VioletDark else VioletLight).copy(alpha = 0.10f),
                ),
            )
        }
}
