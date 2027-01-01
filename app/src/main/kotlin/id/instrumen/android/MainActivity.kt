package id.instrumen.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import id.instrumen.core.designsystem.theme.InstrumenTheme
import id.instrumen.features.presentation.ChatScreen
import id.instrumen.features.presentation.ConnectionsScreen
import id.instrumen.features.presentation.ModelsScreen
import id.instrumen.features.presentation.PlaygroundScreen
import id.instrumen.features.presentation.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            InstrumenTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    InstrumenApp()
                }
            }
        }
    }
}

private data class TopDestination(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val DESTINATIONS = listOf(
    TopDestination("connections", "Koneksi", Icons.Filled.Home),
    TopDestination("chat", "Chat", Icons.Filled.Email),
    TopDestination("models", "Model", Icons.Filled.List),
    TopDestination("playground", "Playground", Icons.Filled.PlayArrow),
    TopDestination("settings", "Pengaturan", Icons.Filled.Settings)
)

/** Navigasi utama P3: Koneksi, Chat (placeholder), Model, Pengaturan. */
@Composable
private fun InstrumenApp() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    Scaffold(
        bottomBar = {
            NavigationBar {
                DESTINATIONS.forEach { destination ->
                    NavigationBarItem(
                        selected = currentRoute == destination.route,
                        onClick = {
                            navController.navigate(destination.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(destination.icon, contentDescription = destination.label) },
                        label = { Text(destination.label) }
                    )
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "connections",
            modifier = Modifier.padding(padding)
        ) {
            composable("connections") { ConnectionsScreen() }
            composable("chat") { ChatScreen() }
            composable("models") { ModelsScreen() }
            composable("playground") { PlaygroundScreen() }
            composable("settings") { SettingsScreen() }
        }
    }
}
