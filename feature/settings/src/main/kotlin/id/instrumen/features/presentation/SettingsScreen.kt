package id.instrumen.features.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.instrumen.features.domain.ModelItem
import org.koin.androidx.compose.koinViewModel

/** Layar Pengaturan P3: hanya preferensi non-rahasia (`02` §7.3). */
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val settings = state.settings

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = "Pengaturan")
        ThemeSelector(current = settings.themeMode) { mode ->
            viewModel.onAction(SettingsUiAction.SetThemeMode(mode))
        }
        SettingSwitch(
            label = "Simpan riwayat embedding (opt-in)",
            checked = settings.saveEmbeddingHistory,
            onCheckedChange = { viewModel.onAction(SettingsUiAction.SetSaveEmbeddingHistory(it)) }
        )
        SettingSwitch(
            label = "Simpan riwayat completions (opt-in)",
            checked = settings.saveCompletionHistory,
            onCheckedChange = { viewModel.onAction(SettingsUiAction.SetSaveCompletionHistory(it)) }
        )
        RetentionField(
            label = "Retensi usage (hari)",
            initialValue = settings.usageRetentionDays,
            onSave = { viewModel.onAction(SettingsUiAction.SetUsageRetentionDays(it)) }
        )
        RetentionField(
            label = "Retensi record Responses (hari)",
            initialValue = settings.responseRetentionDays,
            onSave = { viewModel.onAction(SettingsUiAction.SetResponseRetentionDays(it)) }
        )
        SettingSwitch(
            label = "Tampilkan metrik developer (/metrics)",
            checked = settings.developerMetricsEnabled,
            onCheckedChange = { viewModel.onAction(SettingsUiAction.SetDeveloperMetricsEnabled(it)) }
        )
        if (settings.developerMetricsEnabled) {
            DiagnosticsSection(state) { viewModel.onAction(SettingsUiAction.LoadMetrics) }
        }
        DataWipeSection(state, viewModel)
        Text("Tidak ada API key/token yang disimpan di layar ini; secret hanya di Android Keystore.")
    }
}

@Composable
private fun DataWipeSection(
    state: SettingsUiState,
    viewModel: SettingsViewModel
) {
    Text(text = "Data", style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
    Text("Hapus semua data menghapus riwayat chat, record, dan kredensial yang tersimpan di perangkat ini.")
    state.wipeError?.let {
        Text(text = it, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
    }
    if (state.wipeConfirmPending) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.onAction(SettingsUiAction.ConfirmWipeAllData) }) {
                Text("Yakin, hapus semua")
            }
            OutlinedButton(onClick = { viewModel.onAction(SettingsUiAction.CancelWipeAllData) }) {
                Text("Batal")
            }
        }
    } else {
        OutlinedButton(onClick = { viewModel.onAction(SettingsUiAction.RequestWipeAllData) }) {
            Text("Hapus semua data")
        }
    }
}

@Composable
private fun DiagnosticsSection(
    state: SettingsUiState,
    onLoadMetrics: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Diagnostics")
        Text("/metrics bersifat publik tanpa autentikasi; tampilkan hanya pada server tepercaya.")
        Button(onClick = onLoadMetrics, enabled = !state.metricsLoading) {
            Text(if (state.metricsLoading) "Memuat…" else "Muat metrik")
        }
        state.metricsError?.let {
            Text(text = it, color = androidx.compose.material3.MaterialTheme.colorScheme.error)
        }
        state.metrics.forEach { line ->
            val labels = line.labels?.let { "{$it}" }.orEmpty()
            Text(text = "${line.name}$labels = ${line.value}")
        }
    }
}

@Composable
private fun ThemeSelector(
    current: String,
    onSelect: (String) -> Unit
) {
    Text(text = "Tema")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("system", "light", "dark").forEach { mode ->
            OutlinedButton(onClick = { onSelect(mode) }, enabled = current != mode) { Text(mode) }
        }
    }
}

@Composable
private fun RetentionField(
    label: String,
    initialValue: Int,
    onSave: (Int) -> Unit
) {
    var text by remember(initialValue) { mutableStateOf(initialValue.toString()) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(label) },
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = {
            text.toIntOrNull()?.takeIf { it > 0 }?.let(onSave)
        }) { Text("Simpan") }
    }
}

@Composable
private fun SettingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
