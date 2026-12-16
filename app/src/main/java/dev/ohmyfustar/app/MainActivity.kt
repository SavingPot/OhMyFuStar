package dev.ohmyfustar.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ohmyfustar.app.ui.AppRoot
import dev.ohmyfustar.app.ui.TimetableViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialUrl = intent.getStringExtra("oauth_url")
        setContent {
            OhMyFuStarTheme {
                val vm: TimetableViewModel = viewModel()
                AppRoot(vm, initialUrl)
            }
        }
    }
}

@Composable
fun OhMyFuStarTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(primary = Color(0xFF3F51B5)),
        content = content,
    )
}