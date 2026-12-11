package ai.pickyour.dictate

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Pick Your AI palette, dark theme tokens from pickyour.ai (docs/DESIGN_SYSTEM.md). Not a frozen brand vote yet. */
object Pya {
    val bg = Color(0xFF080E16)
    val bg2 = Color(0xFF0D1420)
    val surface = Color(0xFF101927)
    val surface2 = Color(0xFF15202F)
    val surface3 = Color(0xFF1A2939)
    val line = Color(0xFF263441)
    val line2 = Color(0xFF334351)
    val text = Color(0xFFEAF2F3)
    val muted = Color(0xFF91A5B3)
    val dim = Color(0xFF809BA8)
    val accent = Color(0xFF69E5BD)
    val accent2 = Color(0xFF28B899)
    val onAccent = Color(0xFF072B25)
    val red = Color(0xFFFB817C)
    val orange = Color(0xFFF3B76C)
    val blue = Color(0xFF91B8FA)
}

private val PyaDark = darkColorScheme(
    primary = Pya.accent, onPrimary = Pya.onAccent,
    primaryContainer = Pya.accent2, onPrimaryContainer = Pya.onAccent,
    secondary = Pya.accent2, onSecondary = Pya.onAccent,
    secondaryContainer = Pya.surface3, onSecondaryContainer = Pya.text,
    tertiary = Pya.blue, onTertiary = Pya.bg,
    background = Pya.bg, onBackground = Pya.text,
    surface = Pya.surface, onSurface = Pya.text,
    surfaceVariant = Pya.surface2, onSurfaceVariant = Pya.muted,
    surfaceContainerLowest = Pya.bg, surfaceContainerLow = Pya.bg2,
    surfaceContainer = Pya.surface, surfaceContainerHigh = Pya.surface2,
    surfaceContainerHighest = Pya.surface3,
    outline = Pya.line2, outlineVariant = Pya.line,
    error = Pya.red, onError = Pya.bg,
)

@Composable
fun PyaTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = PyaDark, content = content)
