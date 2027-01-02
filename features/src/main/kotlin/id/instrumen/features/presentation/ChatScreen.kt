@file:Suppress("TooManyFunctions")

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
import id.instrumen.core.model.ToolCallStatus
import id.instrumen.features.domain.ChatMessageItem
import id.instrumen.features.domain.ConversationItem
import id.instrumen.features.domain.GenerationPhase
import id.instrumen.features.domain.OutputMode
import id.instrumen.features.domain.SamplingParams
import id.instrumen.features.domain.ToolCallItem
import id.instrumen.features.domain.ToolChoiceMode
import id.instrumen.features.domain.ToolDefinitionItem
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
    val onApplySampling: (SamplingParams, Boolean, Boolean) -> Unit,
    val onToggleOutput: () -> Unit,
    val onToggleTools: () -> Unit,
    val onApplyOutputConfig: (OutputMode, ToolChoiceMode?, Boolean) -> Unit,
    val onUpsertTool: (ToolDefinitionItem) -> Unit,
    val onDeleteTool: (String) -> Unit,
    val onSetToolEnabled: (String, Boolean) -> Unit,
    val onToolResultDraftChanged: (String, String) -> Unit,
    val onSubmitToolResult: (String) -> Unit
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
        },
        onToggleOutput = { viewModel.onAction(ChatUiAction.ToggleOutputPanel) },
        onToggleTools = { viewModel.onAction(ChatUiAction.ToggleToolsPanel) },
        onApplyOutputConfig = { mode, choice, useTools ->
            viewModel.onAction(ChatUiAction.UpdateOutputConfig(mode, choice, useTools))
        },
        onUpsertTool = { viewModel.onAction(ChatUiAction.UpsertToolDefinition(it)) },
        onDeleteTool = { viewModel.onAction(ChatUiAction.DeleteToolDefinition(it)) },
        onSetToolEnabled = { id, enabled -> viewModel.onAction(ChatUiAction.SetToolEnabled(id, enabled)) },
        onToolResultDraftChanged = { id, text ->
            viewModel.onAction(ChatUiAction.ToolResultDraftChanged(id, text))
        },
        onSubmitToolResult = { viewModel.onAction(ChatUiAction.SubmitToolResult(it)) }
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
        MessagesList(state, actions, Modifier.weight(1f))
        if (state.showSamplingPanel) {
            SamplingPanel(state, actions)
        }
        if (state.showOutputPanel) {
            OutputPanel(state, actions)
        }
        if (state.showToolsPanel) {
            ToolsPanel(state, actions)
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
        OutlinedButton(onClick = actions.onToggleOutput) {
            Text(if (state.showOutputPanel) "Tutup output" else "Output")
        }
        OutlinedButton(onClick = actions.onToggleTools) {
            Text(if (state.showToolsPanel) "Tutup tools" else "Tools")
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
    actions: ChatActions,
    modifier: Modifier = Modifier
) {
    val generation = state.generation
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(state.messages.size, generation?.streamText?.length) {
        val lastIndex = state.messages.lastIndex
        if (lastIndex >= 0) {
            listState.scrollToItem(lastIndex)
        }
    }
    LazyColumn(
        state = listState,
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
            MessageBubble(state, actions, message, liveText)
        }
        if (generation?.phase == GenerationPhase.CONNECTING) {
            item { Text("Menghubungkan ke server…") }
        }
    }
}

@Composable
private fun MessageBubble(
    state: ChatUiState,
    actions: ChatActions,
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
                    ToolCallCard(state, actions, call)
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
private fun SamplingField(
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
        SamplingField("Max tokens", maxTokensText) { maxTokensText = it }
        SamplingField("Top K (opsional)", topKText) { topKText = it }
        SamplingField("Seed (opsional)", seedText) { seedText = it }
        SamplingField("Repetition penalty", penaltyText) { penaltyText = it }
        SamplingField("Stop (pisahkan koma)", stopText) { stopText = it }
        val toolModeForced = state.toolChoice?.isToolMode == true
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Stream")
            Switch(
                checked = streamOn || toolModeForced,
                onCheckedChange = { streamOn = it },
                enabled = !toolModeForced
            )
            Text("Include usage")
            Switch(checked = includeUsageOn, onCheckedChange = { includeUsageOn = it })
        }
        if (toolModeForced) {
            Text("Streaming dipaksa aktif: tool calling hanya berjalan pada mode streaming.")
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
            actions.onApplySampling(sampling, streamOn || toolModeForced, includeUsageOn)
        }) { Text("Terapkan sampling") }
    }
}

private const val TOOL_PANEL_NOTE =
    "tool_choice required/function membuat server memancarkan tool_calls " +
        "(streaming dipaksa aktif). Mode auto/none membalas sebagai chat biasa. " +
        "Maksimal 16 tool enabled; parameters maksimal 64 KiB."

private const val STRICT_EXAMPLE =
    """{"type":"object","properties":{"jawaban":{"type":"string"}},"required":["jawaban"],""" +
        """"additionalProperties":false}"""

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun OutputPanel(
    state: ChatUiState,
    actions: ChatActions
) {
    val conversationId = state.selectedConversationId
    var mode by remember(conversationId) { mutableStateOf(state.outputMode) }
    var schemaName by remember(conversationId) {
        mutableStateOf((state.outputMode as? OutputMode.JsonSchema)?.name.orEmpty())
    }
    var schemaText by remember(conversationId) {
        mutableStateOf((state.outputMode as? OutputMode.JsonSchema)?.schemaJson.orEmpty())
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Mode output", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = mode == OutputMode.Text,
                onClick = { mode = OutputMode.Text },
                label = { Text("Text") }
            )
            FilterChip(
                selected = mode == OutputMode.JsonObject,
                onClick = { mode = OutputMode.JsonObject },
                label = { Text("JSON Object") }
            )
            FilterChip(
                selected = mode is OutputMode.JsonSchema,
                onClick = { mode = OutputMode.JsonSchema(schemaName, schemaText) },
                label = { Text("JSON Schema strict") }
            )
        }
        if (mode is OutputMode.JsonSchema) {
            SamplingField("Nama skema", schemaName) { schemaName = it }
            SamplingField("Skema JSON", schemaText) { schemaText = it }
            OutlinedButton(onClick = { schemaText = STRICT_EXAMPLE }) {
                Text("Contoh strict minimal")
            }
            Text(
                "Schema lebih dari 64 KiB ditolak lokal. Setiap objek wajib " +
                    "additionalProperties:false dan semua properti wajib di required."
            )
        }
        state.configErrorMessage?.let {
            Text(text = it, color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = {
            val effective = if (mode is OutputMode.JsonSchema) {
                OutputMode.JsonSchema(schemaName, schemaText)
            } else {
                mode
            }
            actions.onApplyOutputConfig(effective, state.toolChoice, state.useTools)
        }) { Text("Simpan output") }
    }
}

@Composable
private fun ToolDefinitionRow(
    definition: ToolDefinitionItem,
    actions: ChatActions,
    onEdit: (ToolDefinitionItem) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = definition.name, modifier = Modifier.weight(1f))
        Switch(
            checked = definition.enabled,
            onCheckedChange = { actions.onSetToolEnabled(definition.id, it) }
        )
        OutlinedButton(onClick = { onEdit(definition) }) { Text("Edit") }
        OutlinedButton(onClick = { actions.onDeleteTool(definition.id) }) { Text("Hapus") }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ToolChoicePicker(
    choice: ToolChoiceMode?,
    enabledTools: List<ToolDefinitionItem>,
    onChoice: (ToolChoiceMode?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "tool_choice", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = choice == ToolChoiceMode.Auto,
                onClick = { onChoice(ToolChoiceMode.Auto) },
                label = { Text("auto") }
            )
            FilterChip(
                selected = choice == ToolChoiceMode.None,
                onClick = { onChoice(ToolChoiceMode.None) },
                label = { Text("none") }
            )
            FilterChip(
                selected = choice == ToolChoiceMode.Required,
                onClick = { onChoice(ToolChoiceMode.Required) },
                label = { Text("required") }
            )
        }
        enabledTools.forEach { definition ->
            FilterChip(
                selected = choice == ToolChoiceMode.Function(definition.name),
                onClick = { onChoice(ToolChoiceMode.Function(definition.name)) },
                label = { Text("Function: ${definition.name}") }
            )
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ToolsPanel(
    state: ChatUiState,
    actions: ChatActions
) {
    var editingId by remember { mutableStateOf("") }
    var nameText by remember { mutableStateOf("") }
    var descriptionText by remember { mutableStateOf("") }
    var parametersText by remember { mutableStateOf(STRICT_EXAMPLE) }
    var strictOn by remember { mutableStateOf(true) }
    var useToolsOn by remember(state.selectedConversationId) { mutableStateOf(state.useTools) }
    var choice by remember(state.selectedConversationId) { mutableStateOf(state.toolChoice) }
    val enabledTools = state.toolDefinitions.filter { it.enabled }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = "Tools", style = MaterialTheme.typography.titleSmall)
        Text(TOOL_PANEL_NOTE)
        state.toolDefinitions.forEach { definition ->
            ToolDefinitionRow(definition, actions) { selected ->
                editingId = selected.id
                nameText = selected.name
                descriptionText = selected.description
                parametersText = selected.parametersJson
                strictOn = selected.strict == true
            }
        }
        SamplingField("Nama tool", nameText) { nameText = it }
        SamplingField("Deskripsi tool", descriptionText) { descriptionText = it }
        SamplingField("Parameters (JSON Schema)", parametersText) { parametersText = it }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Strict")
            Switch(checked = strictOn, onCheckedChange = { strictOn = it })
        }
        Button(onClick = {
            actions.onUpsertTool(
                ToolDefinitionItem(
                    id = editingId,
                    name = nameText,
                    description = descriptionText,
                    parametersJson = parametersText,
                    strict = if (strictOn) true else null,
                    enabled = state.toolDefinitions.firstOrNull { it.id == editingId }?.enabled ?: false
                )
            )
            editingId = ""
            nameText = ""
            descriptionText = ""
            parametersText = STRICT_EXAMPLE
        }) { Text("Simpan tool") }
        ToolChoicePicker(choice, enabledTools) { choice = it }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Gunakan tool pada percakapan ini")
            Switch(checked = useToolsOn, onCheckedChange = { useToolsOn = it })
        }
        state.configErrorMessage?.let {
            Text(text = it, color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = {
            actions.onApplyOutputConfig(state.outputMode, choice, useToolsOn)
        }) { Text("Terapkan tool_choice") }
    }
}

@Composable
private fun ToolCallCard(
    state: ChatUiState,
    actions: ChatActions,
    call: ToolCallItem
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text = call.toolName, style = MaterialTheme.typography.titleSmall)
                Text(text = call.status.name)
            }
            if (call.argumentsJson.isNotBlank()) {
                Text(text = prettyJsonOrRaw(call.argumentsJson))
            }
            call.errorMessage?.let {
                Text(text = it, color = MaterialTheme.colorScheme.error)
            }
            when (call.status) {
                ToolCallStatus.RECEIVED, ToolCallStatus.APPROVED -> {
                    val draft = state.toolResultDrafts[call.id].orEmpty()
                    SamplingField("Hasil tool", draft) { text ->
                        actions.onToolResultDraftChanged(call.id, text)
                    }
                    Button(
                        onClick = { actions.onSubmitToolResult(call.id) },
                        enabled = draft.isNotBlank()
                    ) { Text("Kirim hasil") }
                }
                ToolCallStatus.INVALID -> Text(
                    text = "Argumen tidak valid — tidak dapat dikirim.",
                    color = MaterialTheme.colorScheme.error
                )
                ToolCallStatus.EXECUTED -> call.resultJson?.let { result ->
                    Text(text = "Hasil terkirim: " + prettyJsonOrRaw(result))
                }
                else -> Unit
            }
        }
    }
}

/** State pemindaian string JSON untuk pretty-printer mini di bawah. */
private class JsonScanState {
    var inString: Boolean = false
    var escaped: Boolean = false

    fun appendStringChar(out: StringBuilder, char: Char) {
        out.append(char)
        when {
            escaped -> escaped = false
            char == '\\' -> escaped = true
            char == '"' -> inString = false
            else -> Unit
        }
    }
}

/** Pretty-printer JSON mini untuk tampilan; teks tidak seimbang dikembalikan apa adanya. */
private fun prettyJsonOrRaw(raw: String): String {
    val out = StringBuilder()
    val scan = JsonScanState()
    var depth = 0
    for (char in raw) {
        when {
            scan.escaped -> scan.appendStringChar(out, char)
            scan.inString -> scan.appendStringChar(out, char)
            char == '"' -> {
                scan.inString = true
                out.append(char)
            }
            isOpenBracket(char) -> depth = appendOpenBracket(out, char, depth)
            isCloseBracket(char) -> {
                depth = appendCloseBracket(out, char, depth)
                if (depth < 0) return raw
            }
            char == ',' -> out.append(",\n").append("  ".repeat(depth))
            char == ':' -> out.append(": ")
            char.isWhitespace() -> Unit
            else -> out.append(char)
        }
    }
    return if (depth == 0 && !scan.inString) out.toString() else raw
}

private fun isOpenBracket(char: Char): Boolean = char == '{' || char == '['

private fun isCloseBracket(char: Char): Boolean = char == '}' || char == ']'

private fun appendOpenBracket(out: StringBuilder, char: Char, depth: Int): Int {
    out.append(char)
    val nextDepth = depth + 1
    out.append('\n').append("  ".repeat(nextDepth))
    return nextDepth
}

private fun appendCloseBracket(out: StringBuilder, char: Char, depth: Int): Int {
    val nextDepth = depth - 1
    if (nextDepth >= 0) {
        out.append('\n').append("  ".repeat(nextDepth)).append(char)
    }
    return nextDepth
}
