package com.roadcopilot.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// High-contrast night palette: pure black background, amber primary, white text, colour-blind-aware accents.
val NightBlack = Color(0xFF000000)
val NightSurface = Color(0xFF0B0F14)
val NightCard = Color(0xFF141A21)
val NightAmber = Color(0xFFFFB300)
val NightCyan = Color(0xFF6FE7F2)
val NightGreen = Color(0xFF39D98A)
val NightRed = Color(0xFFFF5A5F)
val NightText = Color(0xFFFFFFFF)
val NightMuted = Color(0xFFCDD6E0)

private val HighContrastNight = darkColorScheme(
    primary = NightAmber, onPrimary = Color.Black, primaryContainer = Color(0xFF3B2A00), onPrimaryContainer = Color(0xFFFFE08A),
    secondary = NightCyan, onSecondary = Color.Black, secondaryContainer = Color(0xFF08343A), onSecondaryContainer = Color(0xFFB8F6FF),
    tertiary = NightGreen, onTertiary = Color.Black, background = NightBlack, onBackground = NightText, surface = NightSurface,
    onSurface = NightText, surfaceVariant = NightCard, onSurfaceVariant = NightMuted, outline = Color(0xFF8A96A3),
    error = NightRed, onError = Color.Black, surfaceContainer = NightCard, surfaceContainerHigh = Color(0xFF1B232C),
)

private val StandardDark = darkColorScheme(
    primary = Color(0xFF8FCBFF), secondary = Color(0xFF9CD8D0), tertiary = Color(0xFFB7E28C),
    background = Color(0xFF101418), surface = Color(0xFF14191F), surfaceVariant = Color(0xFF1E262E),
)

private val StandardLight = lightColorScheme(
    primary = Color(0xFF0B5C8E), secondary = Color(0xFF1F6F6A), tertiary = Color(0xFF3E6B1F),
    background = Color(0xFFF7F9FC), surface = Color(0xFFFFFFFF), surfaceVariant = Color(0xFFE7EEF5),
)

private val RoadTypography = Typography(
    displayLarge = TextStyle(fontSize = 52.sp, fontWeight = FontWeight.Bold, lineHeight = 56.sp),
    displayMedium = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold, lineHeight = 44.sp),
    headlineLarge = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.SemiBold, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, lineHeight = 32.sp),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium, lineHeight = 24.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun RoadCopilotTheme(themeMode: String = "SYSTEM", nightHighContrast: Boolean = true, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (themeMode.uppercase()) {
        "DARK" -> true
        "LIGHT" -> false
        else -> systemDark
    }
    val scheme = when {
        dark && nightHighContrast -> HighContrastNight
        dark -> StandardDark
        else -> StandardLight
    }
    MaterialTheme(colorScheme = scheme, typography = RoadTypography, content = content)
}
