package app.pautas

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.pautas.core.io.Library
import app.pautas.ui.EditorScreen
import app.pautas.ui.LibraryScreen
import app.pautas.ui.PautasTheme
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge()
        setContent {
            PautasTheme {
                val library = remember { Library(File(filesDir, "scores").apply { mkdirs() }) }
                var open by rememberSaveable { mutableStateOf<String?>(null) }
                open?.let { EditorScreen(library, it) { open = null } } ?: LibraryScreen(library) { open = it }
            }
        }
    }
}
