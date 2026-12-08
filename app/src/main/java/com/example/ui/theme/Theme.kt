package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
  primary = EmeraldMint,
  onPrimary = EmeraldDeep,
  primaryContainer = EmeraldContainer,
  onPrimaryContainer = Color(0xFFA7F3D0),
  secondary = SkyCyan,
  onSecondary = SkyDeep,
  secondaryContainer = SkyContainer,
  onSecondaryContainer = Color(0xFFBAE6FD),
  tertiary = AmberWarn,
  onTertiary = Color(0xFF2B1700),
  tertiaryContainer = AmberContainer,
  onTertiaryContainer = Color(0xFFFDE68A),
  error = CoralError,
  onError = Color(0xFF3A030B),
  errorContainer = CoralContainer,
  onErrorContainer = Color(0xFFFECDD3),
  background = ObsidianBg,
  onBackground = TextPrimaryDark,
  surface = SlateSurface,
  onSurface = TextPrimaryDark,
  surfaceVariant = SlateContainer,
  onSurfaceVariant = TextMutedDark,
  surfaceContainerLow = SlateSurface,
  surfaceContainer = SlateContainer,
  surfaceContainerHigh = SlateContainerHigh,
  outline = SlateOutline,
  outlineVariant = Color(0xFF1F2A3A),
)

private val LightColorScheme = lightColorScheme(
  primary = EmeraldLightPrimary,
  onPrimary = Color.White,
  primaryContainer = Color(0xFFD1FAE5),
  onPrimaryContainer = Color(0xFF064E3B),
  secondary = SkyLightSecondary,
  onSecondary = Color.White,
  secondaryContainer = Color(0xFFE0F2FE),
  onSecondaryContainer = Color(0xFF0C4A6E),
  tertiary = Color(0xFFB45309),
  onTertiary = Color.White,
  tertiaryContainer = Color(0xFFFEF3C7),
  onTertiaryContainer = Color(0xFF78350F),
  error = Color(0xFFDC2626),
  onError = Color.White,
  errorContainer = Color(0xFFFEE2E2),
  onErrorContainer = Color(0xFF7F1D1D),
  background = LightBg,
  onBackground = TextPrimaryLight,
  surface = LightSurface,
  onSurface = TextPrimaryLight,
  surfaceVariant = LightContainer,
  onSurfaceVariant = TextMutedLight,
  surfaceContainerLow = LightSurface,
  surfaceContainer = LightContainer,
  surfaceContainerHigh = LightContainerHigh,
  outline = LightOutline,
  outlineVariant = Color(0xFFD8E3EE),
)

@Composable
fun KerneliaTheme(
  darkTheme: Boolean = true, // Systems terminal aesthetic defaults to dark, supports light toggle
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
  MaterialTheme(
    colorScheme = colorScheme,
    typography = Typography,
    content = content,
  )
}
