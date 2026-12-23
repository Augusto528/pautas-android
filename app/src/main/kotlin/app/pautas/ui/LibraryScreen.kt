package app.pautas.ui

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.pautas.BuildConfig
import app.pautas.Release
import app.pautas.Updater
import app.pautas.core.io.Library
import app.pautas.core.io.ScoreInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Última busca por versão nova; vale enquanto o app está aberto. */
private var found: Release? = null
private var checkedAt = 0L

@Composable
fun LibraryScreen(library: Library, onTrain: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<ScoreInfo>?>(null) }
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<ScoreInfo?>(null) }
    var deleting by remember { mutableStateOf<ScoreInfo?>(null) }
    var notice by remember { mutableStateOf<Pair<String, String?>?>(null) }     // mensagem, partitura a abrir depois

    /** Trabalho em disco seguido da releitura da lista. */
    fun work(block: () -> Unit) { scope.launch {
        try { list = withContext(Dispatchers.IO) { block(); library.list() } }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notice = (e.message ?: "Algo deu errado") to null }
    } }
    LaunchedEffect(Unit) { EditorModel.awaitSaves(); work {} }

    var update by remember { mutableStateOf(found) }
    var progress by remember { mutableStateOf<Float?>(null) }
    /** Procura versão nova; sozinho, no máximo de hora em hora e calado quando não há internet. */
    fun look(asked: Boolean) {
        if (!asked && checkedAt != 0L && SystemClock.elapsedRealtime() - checkedAt < 3_600_000) return
        scope.launch {
            try {
                found = Updater.check(); update = found; checkedAt = SystemClock.elapsedRealtime()
                if (asked && found == null) notice = "Você já tem a versão mais recente." to null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (asked) notice = "Não foi possível procurar atualizações. Confira a internet e tente de novo." to null
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { look(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch {
        try {
            val (id, warnings) = withContext(Dispatchers.IO) { import(context, uri).let { (s, w) -> library.create(s, folder.orEmpty()) to w } }
            if (warnings.isEmpty()) onOpen(id) else notice = "Partitura importada, com ressalvas:\n\n" + warnings.take(12).joinToString("\n") { "• $it" } to id
        } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notice = "Não foi possível importar: ${e.message}" to null }
    } }

    val folders = list.orEmpty().map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted()
    Scaffold(floatingActionButton = { ExtendedFloatingActionButton({ creating = true }, containerColor = MaterialTheme.colorScheme.secondary, contentColor = MaterialTheme.colorScheme.onSecondary) { Icon(Icons.Add, null); Spacer(Modifier.width(8.dp)); Text("Nova partitura") } }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 32.dp)) {
            Row(Modifier.padding(top = 28.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pautas", style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Serif)
                TextButton({ look(true) }, enabled = update == null) { Text("Versão ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Spacer(Modifier.weight(1f))
                TextButton(onTrain) { Icon(Icons.Pen, null); Spacer(Modifier.width(8.dp)); Text("Treinar com minha letra") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton({ pick.launch(arrayOf("*/*")) }) { Text("Importar") }
            }
            update?.let { r -> UpdateCard(r, progress) { scope.launch {
                progress = 0f
                try { EditorModel.awaitSaves(); Updater.install(context, r) { progress = it } }
                catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notice = "Não foi possível atualizar: ${e.message}" to null }
                progress = null
            } } }
            if (folders.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(folder == null, { folder = null }, { Text("Todas") })
                for (f in folders) FilterChip(folder == f, { folder = f }, { Text(f) })
            }
            val shown = list?.filter { folder == null || it.folder == folder }
            if (shown?.isEmpty() == true) Column(Modifier.fillMaxWidth().padding(top = 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Nenhuma partitura por aqui", style = MaterialTheme.typography.titleLarge)
                Text("Crie uma nova ou importe um arquivo MusicXML, MIDI ou Pautas.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyVerticalGrid(GridCells.Adaptive(260.dp), contentPadding = PaddingValues(top = 16.dp, bottom = 96.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                items(shown.orEmpty(), { it.id }) { s -> ScoreCard(s, { onOpen(s.id) }, { moving = s }, { work { library.duplicate(s.id) } }, { deleting = s }) }
            }
        }
    }
    if (creating) NewScoreDialog({ creating = false }) { s -> creating = false; scope.launch {
        try { onOpen(withContext(Dispatchers.IO) { library.create(s, folder.orEmpty()) }) } catch (e: java.io.IOException) { notice = "Não foi possível criar: ${e.message}" to null }
    } }
    moving?.let { s -> TextPrompt("Pasta", s.folder, if (folders.isEmpty()) "Nome da pasta" else folders.joinToString(", "), { moving = null }) { f -> moving = null; work { library.move(s.id, f) } } }
    deleting?.let { s -> AlertDialog({ deleting = null }, { TextButton({ deleting = null; work { library.delete(s.id) } }) { Text("Excluir", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ deleting = null }) { Text("Cancelar") } },
        title = { Text("Excluir \"${s.title}\"?") }, text = { Text("A partitura e todas as suas versões serão apagadas. Não dá para desfazer.") }) }
    notice?.let { (t, id) -> AlertDialog({ notice = null; id?.let(onOpen) }, { Button({ notice = null; id?.let(onOpen) }) { Text(if (id == null) "Entendi" else "Abrir") } }, text = { Text(t) }) }
}

@Composable
private fun UpdateCard(r: Release, progress: Float?, install: () -> Unit) = Card(Modifier.fillMaxWidth().padding(bottom = 12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Versão ${r.version} disponível", style = MaterialTheme.typography.titleMedium)
            if (r.notes.isNotEmpty()) Text(r.notes, style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
            Text("O Pautas fecha ao terminar; abra de novo. Suas partituras continuam no tablet.", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(16.dp))
        Button(install, enabled = progress == null) { Text(when { progress == null -> "Atualizar"; progress < 1f -> "Baixando ${(progress * 100).toInt()}%"; else -> "Instalando" }) }
    }
}

@Composable
private fun ScoreCard(s: ScoreInfo, open: () -> Unit, move: () -> Unit, duplicate: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable(onClick = open), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(start = 20.dp, top = 16.dp, bottom = 16.dp, end = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(s.title.ifEmpty { "Sem título" }, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (s.composer.isNotEmpty()) Text(s.composer, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Spacer(Modifier.height(20.dp))
                Text(s.parts.joinToString(", "), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.modified)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                PaletteButton("Opções de ${s.title}", icon = Icons.More) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Mover para pasta") }, { menu = false; move() })
                    DropdownMenuItem({ Text("Duplicar") }, { menu = false; duplicate() })
                    DropdownMenuItem({ Text("Excluir") }, { menu = false; delete() })
                }
            }
        }
    }
}
