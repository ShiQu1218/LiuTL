package tw.luitl.noveltranslator.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape

private val LightColors = lightColorScheme(
    primary = Color(0xFFB96A0B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB2),
    onPrimaryContainer = Color(0xFF291800),
    secondary = Color(0xFF625A50),
    onSecondary = Color.White,
    background = Color(0xFFFCF9F4),
    onBackground = Color(0xFF1D1C19),
    surface = Color(0xFFFCF9F4),
    onSurface = Color(0xFF1D1C19),
    surfaceVariant = Color(0xFFEDE9E2),
    onSurfaceVariant = Color(0xFF4E4A44),
    outline = Color(0xFF81776B),
    outlineVariant = Color(0xFFD3CDC4),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF2B35D),
    onPrimary = Color(0xFF432B00),
    primaryContainer = Color(0xFF624000),
    onPrimaryContainer = Color(0xFFFFDDB2),
    secondary = Color(0xFFD0C4B6),
    onSecondary = Color(0xFF352F28),
    background = Color(0xFF151512),
    onBackground = Color(0xFFE8E2DA),
    surface = Color(0xFF1C1B18),
    onSurface = Color(0xFFE8E2DA),
    surfaceVariant = Color(0xFF2C2A26),
    onSurfaceVariant = Color(0xFFD0C8BD),
    outline = Color(0xFF9B9185),
    outlineVariant = Color(0xFF494640),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

private val BrowserTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 24.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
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
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
)

private val BrowserShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun NovelTranslatorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = BrowserTypography,
        shapes = BrowserShapes,
        content = content,
    )
}
