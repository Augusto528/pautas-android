package app.pautas

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import app.pautas.core.io.Library
import app.pautas.core.recognition.HandStore
import app.pautas.ui.EditorScreen
import app.pautas.ui.ImportFlow
import app.pautas.ui.LibraryScreen
import app.pautas.ui.PautasTheme
import app.pautas.ui.SHORTCUTS
import app.pautas.ui.TrainingScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    /** Arquivos abertos com o Pautas ou enviados a ele por outro app, um de cada vez. */
    private val incoming = Channel<Uri>(Channel.UNLIMITED)

    private fun take(i: Intent) { when (i.action) { Intent.ACTION_VIEW -> i.data; Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java); else -> null }?.let(incoming::trySend) }
    public override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }

    /** Quem trata as teclas agora; janelas e menus recebem as deles à parte. */
    var keys: ((KeyEvent) -> Boolean)? = null
    override fun dispatchKeyEvent(e: KeyEvent) = keys?.invoke(e) == true || super.dispatchKeyEvent(e)
    override fun onProvideKeyboardShortcuts(l: MutableList<KeyboardShortcutGroup>, menu: Menu?, device: Int) { super.onProvideKeyboardShortcuts(l, menu, device); if (keys != null) l += SHORTCUTS }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) take(intent)         // ao recriar a tela, o arquivo já foi importado
        setContent {
            // os ícones do sistema acompanham o tema, que pode mudar com o app aberto
            val night = isSystemInDarkTheme()
            LaunchedEffect(night) { (if (night) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)).let { enableEdgeToEdge(it, it) } }
            PautasTheme {
                val library = remember { Library(File(filesDir, "scores").apply { mkdirs() }) }
                var open by rememberSaveable { mutableStateOf<String?>(null) }
                var reload by remember { mutableIntStateOf(0) }
                var training by rememberSaveable { mutableStateOf(false) }
                val hand = remember { HandStore(File(filesDir, "letra")) }
                LaunchedEffect(Unit) { withContext(Dispatchers.Default) { runCatching { hand.refresh() }.onFailure { Log.e("Pautas", "refazer o ajuste", it) } } }
                var notice by remember { mutableStateOf<String?>(null) }
                var arriving by remember { mutableStateOf<Uri?>(null) }
                val free = remember { Channel<Unit>(Channel.CONFLATED) }
                // fecha a partitura aberta antes: ela pode ser a que vai ser substituída
                LaunchedEffect(Unit) { for (uri in incoming) { open = null; arriving = uri; free.receive() } }
                arriving?.let { ImportFlow(library, listOf(it), "") { a -> arriving = null; notice = a.notice; open = a.open; reload++; free.trySend(Unit) } }
                notice?.let { AlertDialog({ notice = null }, { Button({ notice = null }) { Text("Entendi") } }, text = { Text(it) }) }
                open?.let { EditorScreen(library, it) { open = null } } ?: if (training) TrainingScreen(hand) { training = false } else key(reload) { LibraryScreen(library, { training = true }) { open = it } }
            }
        }
    }
}
