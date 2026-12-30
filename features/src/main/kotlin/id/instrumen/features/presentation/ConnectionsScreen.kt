package id.instrumen.features.presentation

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import id.instrumen.core.model.AuthMode
import id.instrumen.features.domain.ConnectionHealth
import id.instrumen.features.domain.ProfileItem
import org.koin.androidx.compose.koinViewModel

private data class ProfileCardActions(
    val onSelect: () -> Unit,
    val onSetActive: () -> Unit,
    val onTest: () -> Unit,
    val onDelete: () -> Unit
)

/** Layar Koneksi P3: profil ganda, tes koneksi, dan siklus hidup API key. */
@Composable
fun ConnectionsScreen(viewModel: ConnectionsViewModel = koinViewModel()) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateForm by remember { mutableStateOf(state.profiles.isEmpty()) }
    var showKeyForm by remember { mutableStateOf(false) }
    var profilePendingDelete by remember { mutableStateOf<ProfileItem?>(null) }

    ConnectionsEffects(viewModel, snackbarHostState)

    Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(text = "Koneksi")
            if (state.isLoading) CircularProgressIndicator()
            ProfilesSection(
                state = state,
                showCreateForm = showCreateForm,
                onToggleCreateForm = { showCreateForm = !showCreateForm },
                onCreateProfile = { name, chat, embed, authMode ->
                    viewModel.onAction(ConnectionsUiAction.CreateProfile(name, chat, embed, authMode))
                    showCreateForm = false
                },
                onRequestDelete = { profilePendingDelete = it }
            )
            SelectedProfileSection(
                state = state,
                showKeyForm = showKeyForm,
                onToggleKeyForm = { showKeyForm = !showKeyForm },
                onSubmitKey = { raw ->
                    val selected = state.profiles.firstOrNull { it.id == state.selectedProfileId }
                    if (selected != null) {
                        viewModel.onAction(ConnectionsUiAction.SubmitKey(selected, raw))
                    }
                    showKeyForm = false
                },
                onDeleteCredential = { id ->
                    viewModel.onAction(ConnectionsUiAction.DeleteCredential(id))
                }
            )
        }
    }

    profilePendingDelete?.let { profile ->
        DeleteProfileDialog(
            profile = profile,
            onConfirm = {
                viewModel.onAction(ConnectionsUiAction.DeleteProfile(profile.id))
                profilePendingDelete = null
            },
            onDismiss = { profilePendingDelete = null }
        )
    }
}

@Composable
private fun ConnectionsEffects(
    viewModel: ConnectionsViewModel,
    snackbarHostState: SnackbarHostState
) {
    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is ConnectionsUiEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.text)
            }
        }
    }
}

@Composable
private fun SelectedProfileSection(
    state: ConnectionsUiState,
    showKeyForm: Boolean,
    onToggleKeyForm: () -> Unit,
    onSubmitKey: (String) -> Unit,
    onDeleteCredential: (String) -> Unit
) {
    val selected = state.profiles.firstOrNull { it.id == state.selectedProfileId }
    if (selected != null) {
        CredentialsSection(
            state = state,
            showKeyForm = showKeyForm,
            onToggleKeyForm = onToggleKeyForm,
            onSubmitKey = onSubmitKey,
            onDeleteCredential = onDeleteCredential
        )
    }
}

@Composable
private fun ProfilesSection(
    state: ConnectionsUiState,
    showCreateForm: Boolean,
    onToggleCreateForm: () -> Unit,
    onCreateProfile: (name: String, chat: String, embed: String?, authMode: AuthMode) -> Unit,
    onRequestDelete: (ProfileItem) -> Unit
) {
    if (state.profiles.isEmpty() && !showCreateForm) {
        Text("Belum ada profil. Buat profil pertama untuk menghubungkan server Orkestra.")
        Button(onClick = onToggleCreateForm) { Text("Buat profil") }
    }
    state.profiles.forEach { profile ->
        ProfileCardWithActions(profile, state, onRequestDelete)
    }
    OutlinedButton(onClick = onToggleCreateForm) {
        Text(if (showCreateForm) "Tutup form profil" else "Tambah profil")
    }
    if (showCreateForm) {
        CreateProfileForm(onCreate = onCreateProfile)
    }
}

@Composable
private fun ProfileCardWithActions(
    profile: ProfileItem,
    state: ConnectionsUiState,
    onRequestDelete: (ProfileItem) -> Unit
) {
    val viewModel: ConnectionsViewModel = koinViewModel()
    val actions = ProfileCardActions(
        onSelect = { viewModel.onAction(ConnectionsUiAction.SelectProfile(profile.id)) },
        onSetActive = { viewModel.onAction(ConnectionsUiAction.SetActive(profile.id)) },
        onTest = { viewModel.onAction(ConnectionsUiAction.TestConnection(profile)) },
        onDelete = { onRequestDelete(profile) }
    )
    ProfileCard(
        profile = profile,
        isActive = profile.id == state.activeProfileId,
        isSelected = profile.id == state.selectedProfileId,
        health = state.healthByProfile[profile.id],
        actions = actions
    )
}

@Composable
private fun ProfileCard(
    profile: ProfileItem,
    isActive: Boolean,
    isSelected: Boolean,
    health: ConnectionHealth?,
    actions: ProfileCardActions
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = actions.onSelect)
            .padding(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = profile.name + if (isActive) " (aktif)" else if (isSelected) " (terpilih)" else "")
            Text(text = "Chat: ${profile.chatBaseUrl}")
            profile.embedBaseUrl?.let { Text(text = "Embed: $it") }
            Text(text = "Auth: ${profile.authMode.name} · Model default: ${profile.defaultModel ?: "-"}")
            Text(
                text = "Kesehatan: ${profile.lastHealth.name}" +
                    (health?.let { " · tes terakhir: ${if (it.reachable) "terjangkau" else "tidak terjangkau"}" } ?: "")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = actions.onTest) { Text("Tes koneksi") }
                if (!isActive) OutlinedButton(onClick = actions.onSetActive) { Text("Jadikan aktif") }
                OutlinedButton(onClick = actions.onDelete) { Text("Hapus") }
            }
        }
    }
}

@Composable
private fun DeleteProfileDialog(
    profile: ProfileItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Hapus profil?") },
        text = {
            Text(
                "Profil '${profile.name}' dan semua key di Keystore-nya akan dihapus. " +
                    "Riwayat percakapan tidak ikut dihapus."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Hapus") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        }
    )
}

@Composable
private fun CreateProfileForm(
    onCreate: (name: String, chat: String, embed: String?, authMode: AuthMode) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var chatUrl by remember { mutableStateOf("http://10.0.2.2:3000") }
    var embedUrl by remember { mutableStateOf("") }
    var authMode by remember { mutableStateOf(AuthMode.API_KEY) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "Profil baru")
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Nama profil") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = chatUrl,
            onValueChange = { chatUrl = it },
            label = { Text("Base URL chat") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = embedUrl,
            onValueChange = { embedUrl = it },
            label = { Text("Base URL embed (opsional)") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AuthMode.entries.forEach { mode ->
                OutlinedButton(
                    onClick = { authMode = mode },
                    enabled = authMode != mode
                ) { Text(mode.name) }
            }
        }
        Button(
            onClick = {
                onCreate(
                    name,
                    chatUrl,
                    embedUrl.ifBlank { null },
                    authMode
                )
            },
            enabled = name.isNotBlank() && chatUrl.isNotBlank()
        ) { Text("Simpan profil") }
    }
}

@Composable
private fun CredentialsSection(
    state: ConnectionsUiState,
    showKeyForm: Boolean,
    onToggleKeyForm: () -> Unit,
    onSubmitKey: (String) -> Unit,
    onDeleteCredential: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = "API Key profil terpilih")
        if (state.credentials.isEmpty()) {
            Text("Belum ada key. Tambahkan key yang dibuat operator lewat orkestra-admin.")
        }
        state.credentials.forEach { credential ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${credential.keyPrefix ?: credential.label} · ${credential.status.name}",
                    color = if (credential.status.name == "ACTIVE") Color.Unspecified else Color.Gray
                )
                TextButton(onClick = { onDeleteCredential(credential.id) }) { Text("Hapus") }
            }
        }
        OutlinedButton(onClick = onToggleKeyForm) {
            Text(if (showKeyForm) "Tutup form key" else "Tambah / ganti API key")
        }
        if (showKeyForm) {
            SecureKeyForm(onSubmitKey)
        }
    }
}

@Composable
private fun SecureKeyForm(onSubmitKey: (String) -> Unit) {
    val activity = LocalContext.current as? Activity
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    var rawKey by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Buat key di host server lalu tempel di sini:\n" +
                "orkestra-admin key issue --env test --tenant default\n" +
                "Key hanya diuji lalu disimpan di Android Keystore; tidak pernah di Room/log."
        )
        OutlinedTextField(
            value = rawKey,
            onValueChange = { rawKey = it },
            label = { Text("API key (llm_test_…)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = { onSubmitKey(rawKey); rawKey = "" },
            enabled = rawKey.isNotBlank()
        ) { Text("Uji & simpan key") }
    }
}
