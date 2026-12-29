package id.otodidak.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Nilai warna adalah konstanta desain, bukan magic number logika.
@Suppress("MagicNumber")
private val OtodidakPrimary = Color(0xFF00695C)

private val OtodidakLightColors = lightColorScheme(
    primary = OtodidakPrimary,
    onPrimary = Color.White,
    background = Color.White,
    surface = Color.White,
)

@Composable
fun OtodidakTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OtodidakLightColors,
        typography = Typography(),
        content = content,
    )
}
