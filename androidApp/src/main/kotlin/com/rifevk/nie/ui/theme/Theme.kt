package com.rifevk.nie.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rifevk.nie.shared.model.AppSettings

private val LightColors = lightColorScheme(
    primary = Color(0xFF4C662B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEBA3),
    onPrimaryContainer = Color(0xFF121F00),
    secondary = Color(0xFF57633F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBE8BC),
    onSecondaryContainer = Color(0xFF151F04),
    tertiary = Color(0xFF3B6655),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFBEEBD4),
    onTertiaryContainer = Color(0xFF002116),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF9FAEF),
    onBackground = Color(0xFF1A1C16),
    surface = Color(0xFFF9FAEF),
    onSurface = Color(0xFF1A1C16),
    surfaceVariant = Color(0xFFE1E4D3),
    onSurfaceVariant = Color(0xFF44483D),
    outline = Color(0xFF75796C),
    outlineVariant = Color(0xFFC5C8BA),
    surfaceDim = Color(0xFFD9DBCC),
    surfaceBright = Color(0xFFF9FAEF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F5E9),
    surfaceContainer = Color(0xFFEDEFE3),
    surfaceContainerHigh = Color(0xFFE8EADD),
    surfaceContainerHighest = Color(0xFFE2E4D7),
    inverseSurface = Color(0xFF2F312B),
    inverseOnSurface = Color(0xFFF1F2E5),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFC0CAB5),
    onPrimary = Color(0xFF2B3324),
    primaryContainer = Color(0xFF43483E),
    onPrimaryContainer = Color(0xFFDCE6D0),
    secondary = Color(0xFFBFC9B4),
    onSecondary = Color(0xFF2A3124),
    secondaryContainer = Color(0xFF3F4738),
    onSecondaryContainer = Color(0xFFDBE5CF),
    tertiary = Color(0xFFA8C8B4),
    onTertiary = Color(0xFF113326),
    tertiaryContainer = Color(0xFF2A4A3B),
    onTertiaryContainer = Color(0xFFC4E6D1),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131412),
    onBackground = Color(0xFFE3E4D6),
    surface = Color(0xFF131412),
    onSurface = Color(0xFFE3E4D6),
    surfaceVariant = Color(0xFF43483E),
    onSurfaceVariant = Color(0xFFC3C8BC),
    outline = Color(0xFF8D9287),
    outlineVariant = Color(0xFF43483E),
    surfaceDim = Color(0xFF131412),
    surfaceBright = Color(0xFF3A3B36),
    surfaceContainerLowest = Color(0xFF0E0F0C),
    surfaceContainerLow = Color(0xFF1A1B17),
    surfaceContainer = Color(0xFF1F201E),
    surfaceContainerHigh = Color(0xFF292A26),
    surfaceContainerHighest = Color(0xFF343531),
    inverseSurface = Color(0xFFE3E4D6),
    inverseOnSurface = Color(0xFF30312B),
)

private val RifeVkTypography = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.Bold, fontSize = 36.sp, lineHeight = 42.sp, letterSpacing = (-0.8).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.6).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 27.sp, lineHeight = 33.sp, letterSpacing = (-0.4).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 29.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

private val RifeVkShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

@Composable
fun RifeVkTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val colors = when {
        settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colors,
        typography = RifeVkTypography,
        shapes = RifeVkShapes,
        content = content,
    )
}
