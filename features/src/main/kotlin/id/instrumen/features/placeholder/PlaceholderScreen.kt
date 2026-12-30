package id.instrumen.features.placeholder

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import id.instrumen.features.R

/**
 * Layar placeholder P0 (Fase 1). Digantikan navigasi fitur nyata mulai P3;
 * modul `:features` dipecah menjadi `feature:*` sebelum P7 (keputusan D6).
 */
@Composable
fun InstrumenPlaceholderScreen(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = stringResource(R.string.features_placeholder_title))
    }
}
