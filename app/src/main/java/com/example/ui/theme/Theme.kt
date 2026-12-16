package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val NomonchiDarkColorScheme =
  darkColorScheme(
    primary = NomonchiPink,
    onPrimary = Color.White,
    secondary = NomonchiPurple,
    onSecondary = Color.White,
    tertiary = NomonchiCyan,
    onTertiary = NomonchiBackground,
    background = NomonchiBackground,
    onBackground = NomonchiOnDark,
    surface = NomonchiSurface,
    onSurface = NomonchiOnDark,
    surfaceVariant = NomonchiSurfaceVariant,
    onSurfaceVariant = NomonchiMuted,
  )

@Composable
fun MyApplicationTheme(
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = NomonchiDarkColorScheme,
    typography = Typography,
    content = content,
  )
}
