package com.soham.skydive.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soham.skydive.storage.ThemeMode

@Immutable
data class SkydiveSemanticColors(
    val emerald: Color,
    val emeraldContainer: Color,
    val amber: Color,
    val amberContainer: Color,
    val coral: Color,
    val coralContainer: Color,
    val sky: Color,
    val skyContainer: Color,
    val indigo: Color,
    val indigoContainer: Color,
    val subtleBorder: Color,
)

private val DarkSemanticColors = SkydiveSemanticColors(
    emerald = Color(0xFF10B981),
    emeraldContainer = Color(0xFF0A2E25),
    amber = Color(0xFFF59E0B),
    amberContainer = Color(0xFF33240B),
    coral = Color(0xFFEF4444),
    coralContainer = Color(0xFF361518),
    sky = Color(0xFF38BDF8),
    skyContainer = Color(0xFF0D2B42),
    indigo = Color(0xFF818CF8),
    indigoContainer = Color(0xFF1E2247),
    subtleBorder = Color(0xFF1F304B),
)

private val LightSemanticColors = SkydiveSemanticColors(
    emerald = Color(0xFF047857),
    emeraldContainer = Color(0xFFD1FAE5),
    amber = Color(0xFFB45309),
    amberContainer = Color(0xFFFEF3C7),
    coral = Color(0xFFB91C1C),
    coralContainer = Color(0xFFFEE2E2),
    sky = Color(0xFF0284C7),
    skyContainer = Color(0xFFE0F2FE),
    indigo = Color(0xFF4338CA),
    indigoContainer = Color(0xFFE0E7FF),
    subtleBorder = Color(0xFFCBD5E1),
)

val LocalSkydiveColors = staticCompositionLocalOf { DarkSemanticColors }

private val SkydiveDarkColorScheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF041A29),
    primaryContainer = Color(0xFF0D334D),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF22D3EE),
    onSecondary = Color(0xFF022026),
    secondaryContainer = Color(0xFF0B3540),
    onSecondaryContainer = Color(0xFFA5F3FC),
    tertiary = Color(0xFF818CF8),
    onTertiary = Color(0xFF13163B),
    tertiaryContainer = Color(0xFF262C63),
    onTertiaryContainer = Color(0xFFE0E7FF),
    background = Color(0xFF070D19),
    onBackground = Color(0xFFE6EEF9),
    surface = Color(0xFF0B1221),
    onSurface = Color(0xFFE6EEF9),
    surfaceVariant = Color(0xFF131F36),
    onSurfaceVariant = Color(0xFF9AB0CB),
    surfaceContainerLowest = Color(0xFF050A14),
    surfaceContainerLow = Color(0xFF0E1729),
    surfaceContainer = Color(0xFF111C31),
    surfaceContainerHigh = Color(0xFF17253F),
    surfaceContainerHighest = Color(0xFF1E304F),
    outline = Color(0xFF334766),
    outlineVariant = Color(0xFF1E2F49),
    error = Color(0xFFEF4444),
    onError = Color(0xFF2B0606),
    errorContainer = Color(0xFF3D1418),
    onErrorContainer = Color(0xFFFECACA),
)

private val SkydiveLightColorScheme = lightColorScheme(
    primary = Color(0xFF0EA5E9),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDDF3FE),
    onPrimaryContainer = Color(0xFF053855),
    secondary = Color(0xFF0891B2),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF083344),
    tertiary = Color(0xFF4F46E5),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE0E7FF),
    onTertiaryContainer = Color(0xFF1E1B4B),
    background = Color(0xFFF4F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE8EFF7),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFFEFF4FA),
    surfaceContainerHigh = Color(0xFFE4ECF5),
    surfaceContainerHighest = Color(0xFFD9E4F0),
    outline = Color(0xFF94A3B8),
    outlineVariant = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

val SkydiveTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.25.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.35.sp,
    ),
)

val SkydiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun SkydiveTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit,
) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = if (useDark) SkydiveDarkColorScheme else SkydiveLightColorScheme
    val semanticColors = if (useDark) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalSkydiveColors provides semanticColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = SkydiveTypography,
            shapes = SkydiveShapes,
            content = content,
        )
    }
}

object SkydiveThemeTokens {
    val colors: SkydiveSemanticColors
        @Composable
        get() = LocalSkydiveColors.current
}
