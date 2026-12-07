package com.videodownloader.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// ═══════════════════════════════════════════════════════════════
// سمة التطبيق — فاتح/داكن تلقائياً حسب النظام + خيار يدوي
// ═══════════════════════════════════════════════════════════════

val BrandPrimary = Color(0xFF7C3AED)       // بنفسجي — هوية التطبيق
val BrandPrimaryLight = Color(0xFFA78BFA)
val BrandPink = Color(0xFFF472B6)
val SuccessGreen = Color(0xFF22C55E)
val WarnAmber = Color(0xFFF59E0B)

private val LightScheme = lightColorScheme(
    primary = BrandPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE9FE),
    onPrimaryContainer = Color(0xFF2E1065),
    secondary = BrandPink,
    secondaryContainer = Color(0xFFFFE4F1),
    onSecondaryContainer = Color(0xFF3B0A26),
    surface = Color.White,
    onSurface = Color(0xFF17171F),
    surfaceVariant = Color(0xFFEEEFF7),
    onSurfaceVariant = Color(0xFF5D5D70),
    background = Color(0xFFF7F7FB),
    onBackground = Color(0xFF17171F),
    error = Color(0xFFDC2626)
)

private val DarkScheme = darkColorScheme(
    primary = BrandPrimaryLight,
    onPrimary = Color(0xFF1B1030),
    primaryContainer = Color(0xFF3B1D7A),
    onPrimaryContainer = Color(0xFFEDE9FE),
    secondary = BrandPink,
    secondaryContainer = Color(0xFF4A1D3A),
    onSecondaryContainer = Color(0xFFFFE4F1),
    surface = Color(0xFF171C2B),
    onSurface = Color(0xFFE7E9F3),
    surfaceVariant = Color(0xFF232A3C),
    onSurfaceVariant = Color(0xFFA2A6BC),
    background = Color(0xFF0F1420),
    onBackground = Color(0xFFE7E9F3),
    error = Color(0xFFF87171)
)

@Composable
fun VideoDownloaderTheme(
    themeMode: Int,   // 0 نظام · 1 فاتح · 2 داكن
    content: @Composable () -> Unit
) {
    val dark = when (themeMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        content = content
    )
}
