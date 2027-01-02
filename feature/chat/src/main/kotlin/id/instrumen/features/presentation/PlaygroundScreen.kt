@file:Suppress("TooManyFunctions")

package id.instrumen.features.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import id.instrumen.features.domain.EmbeddingEncoding
import id.instrumen.features.domain.SamplingParams
import org.koin.androidx.compose.koinViewModel

/** Layar Playground P6: segmen Completions / Responses / Embeddings. */
@Composable
fun PlaygroundScreen(viewModel: PlaygroundViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SegmentBar(state) { viewModel.onAction(PlaygroundUiAction.SelectSegment(it)) }
        when (state.segment) {
            PlaygroundSegment.COMPLETIONS -> CompletionsSegment(state, viewModel)
            PlaygroundSegment.RESPONSES -> ResponsesSegment(state, viewModel)
            PlaygroundSegment.EMBEDDINGS -> EmbeddingsSegment(state, viewModel)
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SegmentBar(
    state: PlaygroundUiState,
    onSelect: (PlaygroundSegment) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = state.segment == PlaygroundSegment.COMPLETIONS,
            onClick = { onSelect(PlaygroundSegment.COMPLETIONS) },
            label = { Text("Completions") }
        )
        FilterChip(
            selected = state.segment == PlaygroundSegment.RESPONSES,
            onClick = { onSelect(PlaygroundSegment.RESPONSES) },
            label = { Text("Responses") }
        )
        if (state.embedAvailable) {
            FilterChip(
                selected = state.segment == PlaygroundSegment.EMBEDDINGS,
                onClick = { onSelect(PlaygroundSegment.EMBEDDINGS) },
                label = { Text("Embeddings") }
            )
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CompletionsSegment(
    state: PlaygroundUiState,
    viewModel: PlaygroundViewModel
) {
    var temperatureText by remember { mutableStateOf(state.completionSampling.temperature.toString()) }
    var maxTokensText by remember { mutableStateOf(state.completionSampling.maxTokens.toString()) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Completions playground", style = MaterialTheme.typography.titleSmall)
        Text("Prompt legacy; array digabung server dengan baris baru. Echo tidak didukung server.")
        Field("Prompt completions", state.completionInput) {
            viewModel.onAction(PlaygroundUiAction.CompletionInputChanged(it))
        }
        Field("Temperature", temperatureText) { temperatureText = it }
        Field("Max tokens", maxTokensText) { maxTokensText = it }
        SwitchRow("Stream", state.completionStream) { stream ->
            viewModel.onAction(
                PlaygroundUiAction.UpdateCompletionSampling(
                    sampling = SamplingParams(
                        temperature = temperatureText.toFloatOrNull() ?: 1.0f,
                        maxTokens = maxTokensText.toIntOrNull() ?: 256
                    ),
                    stream = stream
                )
            )
        }
        if (state.saveCompletionHistory) {
            Text("Riwayat completions tersimpan (opt-in aktif).")
        }
        if (state.completionRunning) {
            Button(onClick = { viewModel.onAction(PlaygroundUiAction.CompletionStop) }) {
                Text("Stop completions")
            }
        } else {
            Button(
                onClick = {
                    viewModel.onAction(
                        PlaygroundUiAction.UpdateCompletionSampling(
                            sampling = SamplingParams(
                                temperature = temperatureText.toFloatOrNull() ?: 1.0f,
                                maxTokens = maxTokensText.toIntOrNull() ?: 256
                            ),
                            stream = state.completionStream
                        )
                    )
                    viewModel.onAction(PlaygroundUiAction.CompletionRun)
                },
                enabled = state.completionInput.isNotBlank()
            ) { Text("Jalankan completions") }
        }
        state.completionError?.let {
            Text(text = it, color = MaterialTheme.colorScheme.error)
        }
        if (state.completionOutput.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(text = state.completionOutput, modifier = Modifier.padding(10.dp))
            }
        }
        if (state.saveCompletionHistory && state.completionRuns.isNotEmpty()) {
            CompletionsHistoryList(state)
        }
    }
}

@Composable
private fun CompletionsHistoryList(state: PlaygroundUiState) {
    Text(text = "Riwayat", style = MaterialTheme.typography.titleSmall)
    state.completionRuns.take(HISTORY_LIMIT).forEach { run ->
        Text(text = "- ${run.outputText.take(OUTPUT_PREVIEW_CHARS)} [${run.status.name}]")
    }
}

@Composable
private fun ResponsesSegment(
    state: PlaygroundUiState,
    viewModel: PlaygroundViewModel
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Responses playground", style = MaterialTheme.typography.titleSmall)
        Text(
            "Record server ber-TTL 1 jam dan hilang bila server restart. " +
                "store=false menghapus record di server setelah selesai. " +
                "Stop memanggil endpoint cancel, bukan sekadar menutup stream."
        )
        Field("Input responses", state.responsesInput) {
            viewModel.onAction(PlaygroundUiAction.ResponsesInputChanged(it))
        }
        SwitchRow("Stream", state.responsesStream) {
            viewModel.onAction(PlaygroundUiAction.ResponsesStreamChanged(it))
        }
        SwitchRow("Simpan di server (store)", state.responsesStore) {
            viewModel.onAction(PlaygroundUiAction.ResponsesStoreChanged(it))
        }
        Field("Max output tokens (opsional)", state.responsesMaxTokensText) { text ->
            viewModel.onAction(
                PlaygroundUiAction.ResponsesParamsChanged(text, state.responsesTemperatureText)
            )
        }
        Field("Temperature (opsional)", state.responsesTemperatureText) { text ->
            viewModel.onAction(
                PlaygroundUiAction.ResponsesParamsChanged(state.responsesMaxTokensText, text)
            )
        }
        if (state.responsesRunning) {
            Button(onClick = { viewModel.onAction(PlaygroundUiAction.ResponsesStop) }) {
                Text("Stop responses")
            }
        } else {
            Button(
                onClick = { viewModel.onAction(PlaygroundUiAction.ResponsesRun) },
                enabled = state.responsesInput.isNotBlank()
            ) { Text("Kirim responses") }
        }
        state.responsesError?.let {
            Text(text = it, color = MaterialTheme.colorScheme.error)
        }
        state.responsesStatus?.let { status ->
            Text(text = "Status: ${status.name}")
        }
        if (state.responsesOutput.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(text = state.responsesOutput, modifier = Modifier.padding(10.dp))
            }
        }
        if (state.responses.isNotEmpty()) {
            Text(text = "Record lokal", style = MaterialTheme.typography.titleSmall)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.responses.forEach { record ->
                    ResponseRecordCard(record, viewModel)
                }
            }
        }
    }
}

@Composable
private fun ResponseRecordCard(
    record: id.instrumen.features.domain.ResponseRecordItem,
    viewModel: PlaygroundViewModel
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = "${record.id} [${record.status.name}]")
            if (record.outputText.isNotBlank()) Text(text = record.outputText)
            Text(text = usageLabel(record.promptTokens, record.completionTokens, record.totalTokens))
            if (record.isLocallyExpired) Text("Kedaluwarsa lokal (TTL 3600 dtk).")
            if (!record.storedOnServer) Text("Tidak disimpan di server (store=false).")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { viewModel.onAction(PlaygroundUiAction.ResponsesSync(record.id)) },
                    enabled = record.storedOnServer
                ) { Text("Sync") }
                OutlinedButton(
                    onClick = { viewModel.onAction(PlaygroundUiAction.ResponsesCancel(record.id)) },
                    enabled = record.storedOnServer ||
                        record.status == id.instrumen.core.model.ResponseRecordStatus.IN_PROGRESS
                ) { Text("Cancel") }
            }
        }
    }
}

private fun usageLabel(prompt: Int?, completion: Int?, total: Int?): String = when {
    total == null -> "Usage tidak tersedia"
    else -> "Token: prompt=${prompt ?: "-"} completion=${completion ?: "-"} total=$total"
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun EmbeddingsSegment(
    state: PlaygroundUiState,
    viewModel: PlaygroundViewModel
) {
    var dimensionsText by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Embeddings", style = MaterialTheme.typography.titleSmall)
        Text("Satu input per baris (maksimal 64). Cosine dihitung lokal antar dua vektor terpilih.")
        Field("Input embeddings", state.embeddingsInput) {
            viewModel.onAction(PlaygroundUiAction.EmbeddingsInputChanged(it))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.embeddingFormat == EmbeddingEncoding.FLOAT,
                onClick = {
                    viewModel.onAction(PlaygroundUiAction.EmbeddingsFormatChanged(EmbeddingEncoding.FLOAT))
                },
                label = { Text("float") }
            )
            FilterChip(
                selected = state.embeddingFormat == EmbeddingEncoding.BASE64,
                onClick = {
                    viewModel.onAction(PlaygroundUiAction.EmbeddingsFormatChanged(EmbeddingEncoding.BASE64))
                },
                label = { Text("base64") }
            )
        }
        Field("Dimensions (opsional)", dimensionsText) { text ->
            dimensionsText = text
            viewModel.onAction(PlaygroundUiAction.EmbeddingsDimensionsChanged(text.toIntOrNull()))
        }
        Button(
            onClick = { viewModel.onAction(PlaygroundUiAction.EmbeddingsRun) },
            enabled = state.embeddingsInput.isNotBlank() && !state.embeddingsRunning
        ) { Text("Jalankan embeddings") }
        state.embeddingsError?.let {
            Text(text = it, color = MaterialTheme.colorScheme.error)
        }
        state.embeddingResults.forEachIndexed { index, result ->
            EmbeddingResultCard(result, index, viewModel)
        }
        if (state.cosineLabelA != null || state.cosineLabelB != null) {
            Text(
                text = "Cosine (${state.cosineLabelA ?: "-"} vs ${state.cosineLabelB ?: "-"}): " +
                    (state.cosine?.let { "%.6f".format(it) } ?: "tidak terdefinisi")
            )
        }
        if (state.saveEmbeddingHistory && state.embeddingHistory.isNotEmpty()) {
            EmbeddingHistoryList(state, viewModel)
        }
    }
}

@Composable
private fun EmbeddingResultCard(
    result: id.instrumen.features.domain.EmbeddingVectorResult,
    index: Int,
    viewModel: PlaygroundViewModel
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = result.inputText)
            Text(
                text = "dim=${result.dimensions} norm=${"%.4f".format(vectorNorm(result.vector))} " +
                    "awal=${result.vector.take(PREVIEW_VALUES).joinToString(",")}"
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { viewModel.onAction(PlaygroundUiAction.SelectCosineVector(0, index)) }
                ) { Text("Pilih A") }
                OutlinedButton(
                    onClick = { viewModel.onAction(PlaygroundUiAction.SelectCosineVector(1, index)) }
                ) { Text("Pilih B") }
            }
        }
    }
}

@Composable
private fun EmbeddingHistoryList(
    state: PlaygroundUiState,
    viewModel: PlaygroundViewModel
) {
    Text(text = "Riwayat embedding", style = MaterialTheme.typography.titleSmall)
    state.embeddingHistory.take(HISTORY_LIMIT).forEach { item ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${item.inputText} dim=${item.dimensions}",
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { viewModel.onAction(PlaygroundUiAction.SelectHistoryVector(0, item.id)) }
            ) { Text("A") }
            OutlinedButton(
                onClick = { viewModel.onAction(PlaygroundUiAction.SelectHistoryVector(1, item.id)) }
            ) { Text("B") }
        }
    }
}

private const val HISTORY_LIMIT = 10
private const val OUTPUT_PREVIEW_CHARS = 80
private const val PREVIEW_VALUES = 5

private fun vectorNorm(vector: FloatArray): Double =
    kotlin.math.sqrt(vector.sumOf { (it * it).toDouble() })
