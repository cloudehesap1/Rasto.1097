package com.rasto.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object RastoColors {
    val Bg = Color(0xFF07080A)          // mat siyah
    val Surface = Color(0xFF101217)     // koyu füme
    val Surface2 = Color(0xFF161A21)
    val Outline = Color(0xFF232833)
    val Blue = Color(0xFF2F7BFF)        // kontrollü elektrik mavisi
    val Cyan = Color(0xFF35D6EA)        // JARVIS camgöbeği
    val CyanDim = Color(0xFF1A6E80)
    val BlueSoft = Color(0xFF5AA9FF)
    val BlueDim = Color(0xFF1B3A73)
    val Text = Color(0xFFE6E9EF)
    val TextDim = Color(0xFF8A93A3)
    val Rose = Color(0xFFFF5C8D)        // ROZA imza rengi (gül)
    val RoseDim = Color(0xFF8C3A55)
    val Success = Color(0xFF3CCB8A)
    val Warning = Color(0xFFF2B33D)
    val Error = Color(0xFFFF5A5F)
}

private val scheme = darkColorScheme(
    primary = RastoColors.Blue,
    onPrimary = Color.White,
    primaryContainer = RastoColors.BlueDim,
    onPrimaryContainer = RastoColors.Text,
    secondary = RastoColors.Cyan,
    onSecondary = Color.Black,
    tertiary = RastoColors.Rose,
    onTertiary = Color.White,
    background = RastoColors.Bg,
    onBackground = RastoColors.Text,
    surface = RastoColors.Surface,
    onSurface = RastoColors.Text,
    surfaceVariant = RastoColors.Surface2,
    onSurfaceVariant = RastoColors.TextDim,
    surfaceContainer = RastoColors.Surface,
    surfaceContainerHigh = RastoColors.Surface2,
    surfaceContainerHighest = RastoColors.Surface2,
    surfaceContainerLow = RastoColors.Surface,
    outline = RastoColors.Outline,
    outlineVariant = RastoColors.Outline,
    error = RastoColors.Error,
)

private val typography = Typography(
    displaySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, letterSpacing = 6.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.4.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, letterSpacing = 0.8.sp),
)

@Composable
fun RastoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
