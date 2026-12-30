package id.instrumen.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import id.instrumen.core.designsystem.theme.InstrumenTheme
import id.instrumen.features.placeholder.InstrumenPlaceholderScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            InstrumenTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val navController = rememberNavController()
                    NavHost(navController = navController, startDestination = ROUTE_PLACEHOLDER) {
                        composable(ROUTE_PLACEHOLDER) {
                            InstrumenPlaceholderScreen()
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
