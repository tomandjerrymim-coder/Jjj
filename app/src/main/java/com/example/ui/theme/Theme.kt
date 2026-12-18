package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class SecurityColors(
    val critical: Color,
    val criticalBg: Color,
    val high: Color,
    val highBg: Color,
    val medium: Color,
    val mediumBg: Color,
    val low: Color,
    val lowBg: Color,
    val secure: Color,
    val secureBg: Color,
    val codeBackground: Color,
    val diffAddedBg: Color,
    val diffRemovedBg: Color,
)

private val DarkSecurityColors = SecurityColors(
    critical = CriticalRed,
    criticalBg = CriticalRedBg,
    high = HighOrange,
    highBg = HighOrangeBg,
    medium = MediumAmber,
    mediumBg = MediumAmberBg,
    low = LowSky,
    lowBg = LowSkyBg,
    secure = SecureEmerald,
    secureBg = SecureEmeraldBg,
    codeBackground = CodeEditorBg,
    diffAddedBg = CodeDiffAddedBg,
    diffRemovedBg = CodeDiffRemovedBg,
)

private val LightSecurityColors = SecurityColors(
    critical = CriticalRedLight,
    criticalBg = CriticalRedBgLight,
    high = HighOrangeLight,
    highBg = HighOrangeBgLight,
    medium = MediumAmberLight,
    mediumBg = MediumAmberBgLight,
    low = LowSkyLight,
    lowBg = LowSkyBgLight,
    secure = SecureEmeraldLight,
    secureBg = SecureEmeraldBgLight,
    codeBackground = CodeEditorBgLight,
    diffAddedBg = CodeDiffAddedBgLight,
    diffRemovedBg = CodeDiffRemovedBgLight,
)

val LocalSecurityColors = staticCompositionLocalOf { DarkSecurityColors }

private val DarkColorScheme = darkColorScheme(
    primary = TealPrimaryDark,
    onPrimary = TealOnPrimaryDark,
    primaryContainer = TealPrimaryContainerDark,
    onPrimaryContainer = TealOnPrimaryContainerDark,
    secondary = SkySecondaryDark,
    onSecondary = SkyOnSecondaryDark,
    secondaryContainer = SkySecondaryContainerDark,
    onSecondaryContainer = SkyOnSecondaryContainerDark,
    tertiary = SecureEmerald,
    onTertiary = Color(0xFF042F1E),
    background = ObsidianBackground,
    onBackground = CoolWhiteText,
    surface = SlateSurface,
    onSurface = CoolWhiteText,
    surfaceVariant = SlateSurfaceVariant,
    onSurfaceVariant = MutedSlateText,
    surfaceContainerLowest = ObsidianBackground,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceContainer,
    surfaceContainerHigh = SlateSurfaceContainerHigh,
    surfaceContainerHighest = SlateSurfaceContainerHighest,
    outline = SlateOutline,
    outlineVariant = SlateOutlineVariant,
    error = CriticalRed,
    onError = Color(0xFF2D0607),
    errorContainer = CriticalRedBg,
    onErrorContainer = Color(0xFFFFDAD6),
)

private val LightColorScheme = lightColorScheme(
    primary = TealPrimaryLight,
    onPrimary = TealOnPrimaryLight,
    primaryContainer = TealPrimaryContainerLight,
    onPrimaryContainer = TealOnPrimaryContainerLight,
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = SecureEmeraldLight,
    onTertiary = Color.White,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnBackground,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = CriticalRedLight,
    onError = Color.White,
    errorContainer = CriticalRedBgLight,
    onErrorContainer = Color(0xFF7F1D1D),
)

val CodeGuardShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

object CodeGuardTheme {
    val securityColors: SecurityColors
        @Composable get() = LocalSecurityColors.current
}

@Composable
fun CodeGuardAppTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val securityColors = if (darkTheme) DarkSecurityColors else LightSecurityColors

    CompositionLocalProvider(LocalSecurityColors provides securityColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = CodeGuardShapes,
            content = content
        )
    }
}
