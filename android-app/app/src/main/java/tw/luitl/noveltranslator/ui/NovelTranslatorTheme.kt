package tw.luitl.noveltranslator.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF7B5135),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBC5),
    onPrimaryContainer = Color(0xFF2C1607),
    secondary = Color(0xFF735746),
    background = Color(0xFFFFF9F4),
    surface = Color(0xFFFFF9F4),
    surfaceVariant = Color(0xFFF2E2D7),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB786),
    onPrimary = Color(0xFF4A280F),
    primaryContainer = Color(0xFF633B22),
    secondary = Color(0xFFE2BFA9),
    background = Color(0xFF1B110B),
    surface = Color(0xFF1B110B),
    surfaceVariant = Color(0xFF51443C),
    error = Color(0xFFFFB4AB),
)

@Composable
fun NovelTranslatorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
