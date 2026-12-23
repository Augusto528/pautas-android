package app.pautas

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.pautas.core.io.Library
import app.pautas.core.recognition.HandStore
import app.pautas.ui.EditorScreen
import app.pautas.ui.LibraryScreen
import app.pautas.ui.PautasTheme
import app.pautas.ui.TrainingScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        setContent {
            PautasTheme {
                val library = remember { Library(File(filesDir, "scores").apply { mkdirs() }) }
                var open by rememberSaveable { mutableStateOf<String?>(null) }
                var training by rememberSaveable { mutableStateOf(false) }
                val hand = remember { HandStore(File(filesDir, "letra")) }
                LaunchedEffect(Unit) { withContext(Dispatchers.Default) { runCatching { hand.refresh() }.onFailure { Log.e("Pautas", "refazer o ajuste", it) } } }
                open?.let { EditorScreen(library, it) { open = null } } ?: if (training) TrainingScreen(hand) { training = false } else LibraryScreen(library, { training = true }) { open = it }
            }
        }
    }
}
