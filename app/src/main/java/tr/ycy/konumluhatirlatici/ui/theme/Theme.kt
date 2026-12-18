package tr.ycy.konumluhatirlatici.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Teal = Color(0xFF0E5E6F)
val AccentAmber = Color(0xFFF2A541)

private val Light = lightColorScheme(
    primary = Teal, onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEBF0), onPrimaryContainer = Color(0xFF00222A),
    secondary = AccentAmber, onSecondary = Color(0xFF2B1B00),
    secondaryContainer = Color(0xFFFFE2B8), onSecondaryContainer = Color(0xFF2B1B00),
    tertiary = Color(0xFF3A8891),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7FD0DE), onPrimary = Color(0xFF00363F),
    primaryContainer = Color(0xFF0E4D59), onPrimaryContainer = Color(0xFFCDEBF0),
    secondary = AccentAmber, onSecondary = Color(0xFF2B1B00),
)

@Composable
fun KonumluTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
