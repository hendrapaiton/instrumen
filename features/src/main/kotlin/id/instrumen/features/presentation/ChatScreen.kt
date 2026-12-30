package id.instrumen.features.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import id.instrumen.core.model.MessageRole
import id.instrumen.features.domain.ChatMessageItem
import id.instrumen.features.domain.ConversationItem
import id.instrumen.features.domain.GenerationPhase
import id.instrumen.features.domain.SamplingParams
import org.koin.androidx.compose.koinViewModel

private data class ChatActions(
    val onInputChanged: (String) -> Unit,
    val onSend: () -> Unit,
    val onStop: () -> Unit,
    val onSelectConversation: (String) -> Unit,
    val onCreateConversation: () -> Unit,
    val onDeleteConversation: (String) -> Unit,
    val onArchiveConversation: (String, Boolean) -> Unit,
    val onToggleSampling: () -> Unit,
    val onApplySampling: (SamplingParams, Boolean, Boolean) -> Unit
)

/** Layar Chat P4: riwayat Room + snapshot coordinator, composer, panel sampling. */
@Composable
fun ChatScreen(viewModel: ChatViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val actions = ChatActions(
        onInputChanged = { viewModel.onAction(ChatUiAction.InputChanged(it)) },
        onSend = { viewModel.onAction(ChatUiAction.Send) },
        onStop = { viewModel.onAction(ChatUiAction.Stop) },
        onSelectConversation = { viewModel.onAction(ChatUiAction.SelectConversation(it)) },
        onCreateConversation = { viewModel.onAction(ChatUiAction.CreateConversation) },
        onDeleteConversation = { viewModel.onAction(ChatUiAction.DeleteConversation(it)) },
        onArchiveConversation = { id, archived ->
            viewModel.onAction(ChatUiAction.ArchiveConversation(id, archived))
        },
        onToggleSampling = { viewModel.onAction(ChatUiAction.ToggleSamplingPanel) },
        onApplySampling = { sampling, stream, includeUsage ->
            viewModel.onAction(ChatUiAction.UpdateSampling(sampling, stream, includeUsage))
        }
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ConversationBar(state, actions)
        RateLimitBanner(state)
        state.errorMessage?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
        state.generation?.error?.message?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
        MessagesList(state, Modifier.weight(1f))
        if (state.showSamplingPanel) {
            SamplingPanel(state, actions)
        }
        Composer(state, actions)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ConversationBar(
    state: ChatUiState,
    actions: ChatActions
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            items(state.conversations, key = { it.id }) { conversation ->
                FilterChip(
                    selected = conversation.id == state.selectedConversationId,
                    onClick = { actions.onSelectConversation(conversation.id) },
                    label = { Text(conversation.title) }
                )
            }
        }
        Button(onClick = actions.onCreateConversation) { Text("Baru") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = actions.onToggleSampling) {
            Text(if (state.showSamplingPanel) "Tutup sampling" else "Sampling")
        }
        val selected = state.conversations.firstOrNull { it.id == state.selectedConversationId }
        if (selected != null) {
            OutlinedButton(
                onClick = { actions.onArchiveConversation(selected.id, selected.archivedAt == null) }
            ) { Text(if (selected.archivedAt == null) "Arsipkan" else "Pulihkan") }
            OutlinedButton(onClick = { actions.onDeleteConversation(selected.id) }) { Text("Hapus") }
        }
    }
}

@Composable
private fun RateLimitBanner(state: ChatUiState) {
    state.rateLimitSecondsLeft?.let { seconds ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Terlalu banyak permintaan. Coba lagi dalam ${seconds}d.",
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Composable
private fun MessagesList(
    state: ChatUiState,
    modifier: Modifier = Modifier
) {
    val generation = state.generation
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.messages.isEmpty() && generation == null) {
            item {
                Text("Belum ada pesan. Tulis pesan pertama untuk memulai (butuh profil + key aktif).")
            }
        }
        items(state.messages, key = { it.id }) { message ->
            val liveText = if (message.status.name == "STREAMING") generation?.streamText.orEmpty() else ""
            MessageBubble(message, liveText)
        }
        if (generation?.phase == GenerationPhase.CONNECTING) {
            item { Text("Menghubungkan ke server…") }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessageItem,
    liveText: String
) {
    val isUser = message.role == MessageRole.USER
    val shownContent = liveText.ifBlank { message.content }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Card {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = message.role.name.lowercase())
                if (shownContent.isNotBlank()) Text(text = shownContent)
                message.toolCalls.forEach { call ->
                    Text(text = "Tool ${call.toolName} [${call.status.name}]: ${call.argumentsJson}")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = message.status.name)
                    message.totalTokens?.let { Text(text = "Token: $it") }
                    if (message.usagePartial) Text(text = "usage parsial")
                }
                message.errorMessage?.let { Text(text = it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun Composer(
    state: ChatUiState,
    actions: ChatActions
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        OutlinedTextField(
            value = state.input,
            onValueChange = actions.onInputChanged,
            label = { Text("Pesan") },
            modifier = Modifier.weight(1f)
        )
        if (state.isGenerating) {
            Button(onClick = actions.onStop) { Text("Stop") }
        } else {
            Button(
                onClick = actions.onSend,
                enabled = state.input.isNotBlank() && state.selectedConversationId != null
            ) { Text("Kirim") }
        }
    }
}

@Composable
private fun SamplingPanel(
    state: ChatUiState,
    actions: ChatActions
) {
    val conversation: ConversationItem? =
        state.conversations.firstOrNull { it.id == state.selectedConversationId }
    var temperature by remember(conversation?.id) { mutableStateOf(state.sampling.temperature) }
    var topP by remember(conversation?.id) { mutableStateOf(state.sampling.topP) }
    var maxTokensText by remember(conversation?.id) { mutableStateOf(state.sampling.maxTokens.toString()) }
    var topKText by remember(conversation?.id) { mutableStateOf(state.sampling.topK?.toString().orEmpty()) }
    var seedText by remember(conversation?.id) { mutableStateOf(state.sampling.seed?.toString().orEmpty()) }
    var penaltyText by remember(conversation?.id) {
        mutableStateOf(state.sampling.repetitionPenalty.toString())
    }
    var stopText by remember(conversation?.id) {
        mutableStateOf(state.sampling.stop.joinToString(","))
    }
    var streamOn by remember(conversation?.id) { mutableStateOf(state.stream) }
    var includeUsageOn by remember(conversation?.id) { mutableStateOf(state.includeUsage) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Temperature: $temperature")
        Slider(value = temperature, onValueChange = { temperature = it }, valueRange = 0f..2f)
        Text(text = "Top P: $topP")
        Slider(value = topP, onValueChange = { topP = it }, valueRange = 0.01f..1f)
        OutlinedTextField(
            value = maxTokensText,
            onValueChange = { maxTokensText = it },
            label = { Text("Max tokens") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = topKText,
            onValueChange = { topKText = it },
            label = { Text("Top K (opsional)") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = seedText,
            onValueChange = { seedText = it },
            label = { Text("Seed (opsional)") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = penaltyText,
            onValueChange = { penaltyText = it },
            label = { Text("Repetition penalty") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = stopText,
            onValueChange = { stopText = it },
            label = { Text("Stop (pisahkan koma)") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stream")
            Switch(checked = streamOn, onCheckedChange = { streamOn = it })
            Text("Include usage")
            Switch(checked = includeUsageOn, onCheckedChange = { includeUsageOn = it })
        }
        Button(onClick = {
            val sampling = SamplingParams(
                temperature = temperature,
                topP = topP,
                topK = topKText.toIntOrNull(),
                maxTokens = maxTokensText.toIntOrNull() ?: state.sampling.maxTokens,
                repetitionPenalty = penaltyText.toFloatOrNull() ?: state.sampling.repetitionPenalty,
                seed = seedText.toLongOrNull(),
                stop = stopText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            )
            actions.onApplySampling(sampling, streamOn, includeUsageOn)
        }) { Text("Terapkan sampling") }
    }
}
