package id.instrumen.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Nilai warna adalah konstanta desain, bukan magic number logika.
@Suppress("MagicNumber")
private val InstrumenPrimary = Color(0xFF00695C)

private val InstrumenLightColors = lightColorScheme(
    primary = InstrumenPrimary,
    onPrimary = Color.White,
    background = Color.White,
    surface = Color.White,
)

@Composable
fun InstrumenTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = InstrumenLightColors,
        typography = Typography(),
        content = content,
    )
}
