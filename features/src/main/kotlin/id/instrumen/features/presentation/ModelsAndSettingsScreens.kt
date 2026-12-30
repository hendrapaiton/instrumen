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

/** Layar Models P3: cache Room + refresh hemat kuota (manual/≥5 menit). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(viewModel: ModelsViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(text = "Model")
            Text(
                "Daftar dari cache lokal. Refresh jaringan memakan kuota request " +
                    "(60/menit) sehingga hanya manual atau ≥5 menit sejak refresh terakhir."
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.profiles.forEach { profile ->
                    FilterChip(
                        selected = profile.id == state.selectedProfileId,
                        onClick = { viewModel.onAction(ModelsUiAction.SelectProfile(profile.id)) },
                        label = { Text(profile.name) }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.onAction(ModelsUiAction.Refresh(force = false)) },
                    enabled = !state.isLoading && state.selectedProfileId != null
                ) { Text("Refresh") }
                OutlinedButton(
                    onClick = { viewModel.onAction(ModelsUiAction.Refresh(force = true)) },
                    enabled = !state.isLoading && state.selectedProfileId != null
                ) { Text("Paksa refresh") }
                if (state.isLoading) CircularProgressIndicator()
            }
            state.errorMessage?.let { Text(text = it) }
            if (state.models.isEmpty() && !state.isLoading) {
                Text("Tidak ada model dalam cache. Tekan Refresh untuk mengambil dari server.")
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.models, key = { it.modelId }) { model ->
                    ModelRow(
                        model = model,
                        onClick = { viewModel.onAction(ModelsUiAction.ShowDetail(model)) }
                    )
                }
            }
        }
    }

    state.selectedModel?.let { model ->
        AlertDialog(
            onDismissRequest = { viewModel.onAction(ModelsUiAction.DismissDetail) },
            title = { Text(model.modelId) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = "Objek: ${model.objectType}")
                    Text(text = "Pemilik: ${model.ownedBy}")
                    Text(text = "Created server: ${model.createdServer}")
                    Text(text = "Diambil (epoch ms): ${model.fetchedAt}")
                    Text(text = "Default profil: ${if (model.isDefault) "ya" else "bukan"}")
                }
            },
            confirmButton = {
                if (!model.isDefault) {
                    TextButton(
                        onClick = {
                            viewModel.onAction(ModelsUiAction.SelectDefault(model.modelId))
                            viewModel.onAction(ModelsUiAction.DismissDetail)
                        }
                    ) { Text("Jadikan default") }
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.onAction(ModelsUiAction.DismissDetail) }) {
                    Text("Tutup")
                }
            }
        )
    }
}

@Composable
private fun ModelRow(
    model: ModelItem,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = model.modelId + if (model.isDefault) " · default" else "")
            Text(text = "${model.objectType} · ${model.ownedBy}")
        }
    }
}

/** Layar Pengaturan P3: hanya preferensi non-rahasia (`02` §7.3). */
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val settings = state.settings
    var usageDays by remember(settings.usageRetentionDays) {
        mutableStateOf(settings.usageRetentionDays.toString())
    }
    var responseDays by remember(settings.responseRetentionDays) {
        mutableStateOf(settings.responseRetentionDays.toString())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = "Pengaturan")
        Text(text = "Tema")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("system", "light", "dark").forEach { mode ->
                OutlinedButton(
                    onClick = { viewModel.onAction(SettingsUiAction.SetThemeMode(mode)) },
                    enabled = settings.themeMode != mode
                ) { Text(mode) }
            }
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
        OutlinedTextField(
            value = usageDays,
            onValueChange = { usageDays = it },
            label = { Text("Retensi usage (hari)") },
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = {
            usageDays.toIntOrNull()?.takeIf { it > 0 }?.let {
                viewModel.onAction(SettingsUiAction.SetUsageRetentionDays(it))
            }
        }) { Text("Simpan retensi usage") }
        OutlinedTextField(
            value = responseDays,
            onValueChange = { responseDays = it },
            label = { Text("Retensi record Responses (hari)") },
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = {
            responseDays.toIntOrNull()?.takeIf { it > 0 }?.let {
                viewModel.onAction(SettingsUiAction.SetResponseRetentionDays(it))
            }
        }) { Text("Simpan retensi Responses") }
        SettingSwitch(
            label = "Tampilkan metrik developer (/metrics)",
            checked = settings.developerMetricsEnabled,
            onCheckedChange = { viewModel.onAction(SettingsUiAction.SetDeveloperMetricsEnabled(it)) }
        )
        Text("Tidak ada API key/token yang disimpan di layar ini; secret hanya di Android Keystore.")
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
