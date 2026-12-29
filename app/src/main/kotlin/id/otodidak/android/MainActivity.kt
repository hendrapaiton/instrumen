package id.otodidak.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import id.otodidak.core.designsystem.theme.OtodidakTheme
import id.otodidak.features.placeholder.OtodidakPlaceholderScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OtodidakTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val navController = rememberNavController()
                    NavHost(navController = navController, startDestination = ROUTE_PLACEHOLDER) {
                        composable(ROUTE_PLACEHOLDER) {
                            OtodidakPlaceholderScreen()
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val ROUTE_PLACEHOLDER = "placeholder"
    }
}
