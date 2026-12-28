package com.videodownloader.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ═══════════════════════════════════════════════════════════════
// نظام التصميم — ألوان الهوية + الخطوط + الأشكال
// سمة فاتح/داكن تلقائياً حسب النظام + خيار يدوي
// ═══════════════════════════════════════════════════════════════

val BrandPrimary = Color(0xFF7C3AED)       // بنفسجي — لون الهوية الأساسي
val BrandPrimaryLight = Color(0xFFA78BFA)
val BrandPink = Color(0xFFF472B6)          // نهاية التدرّج
val BrandGradientDark = Color(0xFF6D28D9)
val SuccessGreen = Color(0xFF22C55E)
val SuccessDark = Color(0xFF15803D)
val WarnAmber = Color(0xFFF59E0B)
val WarnDark = Color(0xFFB45309)

// تدرّج الهوية — يُستخدم في الأزرار والشعار
val BrandGradient = listOf(BrandGradientDark, BrandPrimary, BrandPink)

private val LightScheme = lightColorScheme(
    primary = BrandPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE9FE),
    onPrimaryContainer = Color(0xFF2E1065),
    secondary = BrandPink,
    secondaryContainer = Color(0xFFFFE4F1),
    onSecondaryContainer = Color(0xFF3B0A26),
    tertiary = Color(0xFF0EA5E9),
    surface = Color.White,
    onSurface = Color(0xFF16122B),
    surfaceVariant = Color(0xFFEFEEF8),
    onSurfaceVariant = Color(0xFF5D5D70),
    surfaceContainer = Color(0xFFF4F3FB),
    surfaceContainerHigh = Color(0xFFEDECF6),
    outlineVariant = Color(0xFFE2E1EE),
    background = Color(0xFFF6F6FA),
    onBackground = Color(0xFF16122B),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D)
)

private val DarkScheme = darkColorScheme(
    primary = BrandPrimaryLight,
    onPrimary = Color(0xFF1B1030),
    primaryContainer = Color(0xFF3B1D7A),
    onPrimaryContainer = Color(0xFFEDE9FE),
    secondary = BrandPink,
    secondaryContainer = Color(0xFF4A1D3A),
    onSecondaryContainer = Color(0xFFFFE4F1),
    tertiary = Color(0xFF38BDF8),
    surface = Color(0xFF171C2B),
    onSurface = Color(0xFFE7E9F3),
    surfaceVariant = Color(0xFF232A3C),
    onSurfaceVariant = Color(0xFFA2A6BC),
    surfaceContainer = Color(0xFF1D2436),
    surfaceContainerHigh = Color(0xFF242C41),
    outlineVariant = Color(0xFF2E3852),
    background = Color(0xFF0F1420),
    onBackground = Color(0xFFE7E9F3),
    error = Color(0xFFF87171),
    errorContainer = Color(0xFF451717),
    onErrorContainer = Color(0xFFFECACA)
)

// خطوط متدرّجة الأوزان — تسلسل بصري واضح
private val AppTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.ExtraBold,
        fontSize = 25.sp,
        lineHeight = 33.sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 21.sp,
        lineHeight = 28.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 23.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 21.sp
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.5.sp,
        lineHeight = 18.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.5.sp,
        lineHeight = 17.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

// زوايا ناعمة موحّدة — إحساس عصري
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp)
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
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}
