package app.pautas.ui

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pautas.core.io.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** O que chegou: a partitura a abrir, quando é uma só, e o que dizer a quem importou. */
class Arrival(val open: String?, val notice: String?)

/** Arquivo escolhido pela pessoa, já lido. [writable] diz se dá para gravar uma partitura por cima dele. */
private class Picked(val uri: Uri, val name: String, val date: Long?, val writable: Boolean, val found: List<Found>, val skipped: List<String>)

private fun pick(context: Context, uri: Uri): Picked {
    var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { '.' in it } ?: "Importada"; var date: Long? = null; var writable = true
    context.contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) {
        fun col(n: String) = c.getColumnIndex(n).takeIf { it >= 0 && !c.isNull(it) }
        col(OpenableColumns.DISPLAY_NAME)?.let { name = c.getString(it) }
        col(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let { date = c.getLong(it).takeIf { t -> t > 0 } }
        col(DocumentsContract.Document.COLUMN_FLAGS)?.let { writable = c.getInt(it) and DocumentsContract.Document.FLAG_SUPPORTS_WRITE != 0 }
    } }
    val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("não foi possível ler o arquivo")
    val (found, skipped) = Library.read(data, name.substringBeforeLast('.'))
    return Picked(uri, name, date, writable && name.substringAfterLast('.').lowercase() in setOf("musicxml", "xml"), found, skipped)
}

/** Lê os arquivos um a um; um ilegível não impede os outros. Devolve também o que falhou. */
private suspend fun pickAll(context: Context, uris: List<Uri>, progress: (Int) -> Unit): Pair<List<Picked>, List<String>> = withContext(Dispatchers.IO) {
    val failed = mutableListOf<String>()
    uris.mapIndexedNotNull { i, uri -> ensureActive(); progress(i)
        try { pick(context, uri) } catch (e: Exception) { if (e is CancellationException) throw e; Log.e("Pautas", "ler arquivo", e); failed += "${uri.lastPathSegment?.substringAfterLast('/') ?: "Arquivo"}: ${e.message}"; null }
    } to failed
}

private fun remarks(l: List<String>) = if (l.isEmpty()) "" else "\n\n" + l.take(12).joinToString("\n") { "• $it" } + if (l.size > 12) "\n• e mais ${l.size - 12}" else ""
private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"
private fun date(t: Long?) = t?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it)) } ?: "data desconhecida"
private fun String.shown() = ifBlank { "Sem título" }

@Composable
private fun Reading(at: Int, total: Int, cancel: () -> Unit) {
    var late by remember { mutableStateOf(false) }; LaunchedEffect(Unit) { delay(400); late = true }       // arquivo pequeno não pisca a tela
    if (late) AlertDialog({}, { TextButton(cancel) { Text("Cancelar") } }, text = { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(if (total == 1) "Lendo o arquivo" else "Lendo ${at + 1} de $total"); LinearProgressIndicator({ at / total.toFloat() }, Modifier.fillMaxWidth()) } })
}

/** Lê [uris], pergunta sobre as partituras repetidas e só então mexe na biblioteca. */
@Composable
fun ImportFlow(library: Library, uris: List<Uri>, folder: String, onDone: (Arrival) -> Unit) {
    class Case(val found: Found, val date: Long?, val twin: Twin<Any>?)
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    var at by remember(uris) { mutableIntStateOf(0) }
    var rows by remember(uris) { mutableStateOf<List<Case>?>(null) }
    var failed by remember(uris) { mutableStateOf(emptyList<String>()) }
    var storing by remember(uris) { mutableStateOf(false) }

    fun store(list: List<Case>, choices: Map<Case, Repeat>) { if (storing) return; storing = true; scope.launch {
        var added = 0; var replaced = 0; var last: String? = null; val notes = failed.toMutableList()
        withContext(Dispatchers.IO) {
            EditorModel.awaitSaves()
            val shelf = Shelf(library.list(), { it.title }) { library.load(it.id) }
            for (r in list) try {
                val s = r.found.score; val old = r.twin?.of as? ScoreInfo
                when (choices[r]) {
                    Repeat.SKIP -> continue
                    Repeat.REPLACE -> { library.replace(old!!.id, s); last = old.id; replaced++ }
                    Repeat.KEEP, null -> { val t = if (r.twin == null) s.title else shelf.free(s.title)
                        last = library.create(s.copy(title = t), r.found.folder.ifEmpty { folder }); library.info(last)?.let(shelf::add); added++ }
                }
                notes += r.found.warnings.map { if (list.size == 1) it else "${s.title.shown()}: $it" }
            } catch (e: Exception) { if (e is CancellationException) throw e; Log.e("Pautas", "importar", e); notes += "${r.found.score.title.shown()}: ${e.message}" }
        }
        val done = added + replaced; val skipped = list.count { choices[it] == Repeat.SKIP }
        val said = listOfNotNull(if (added > 0) count(added, "partitura importada", "partituras importadas") else null, if (replaced > 0) count(replaced, "substituída", "substituídas") else null, if (skipped > 0) count(skipped, "repetida pulada", "repetidas puladas") else null)
        onDone(when {
            list.isEmpty() -> Arrival(null, "Não foi possível importar." + remarks(notes))
            list.size == 1 && done == 1 -> Arrival(last, if (notes.isEmpty()) null else "Partitura importada, com ressalvas:" + remarks(notes))
            else -> Arrival(null, said.joinToString(", ").ifEmpty { "Não foi possível importar" } + "." + remarks(notes))
        })
    } }

    LaunchedEffect(uris) {
        val (files, bad) = pickAll(context, uris) { at = it }
        failed = bad + files.flatMap { it.skipped }
        val list = withContext(Dispatchers.IO) {
            EditorModel.awaitSaves()
            // as que chegam também são comparadas entre si
            val shelf = Shelf<Any>(library.list(), { if (it is ScoreInfo) it.title else (it as Found).score.title }) { if (it is ScoreInfo) library.load(it.id) else (it as Found).score }
            files.flatMap { p -> p.found.map { f -> ensureActive(); Case(f, p.date, shelf.find(f.score)).also { shelf.add(f) } } }
        }
        rows = list
        if (list.none { it.twin != null }) store(list, emptyMap())
    }
    val twins = rows?.filter { it.twin != null }.orEmpty()
    if (rows == null || storing || twins.isEmpty()) Reading(at, uris.size) { if (!storing) onDone(Arrival(null, null)) }
    else RepeatsDialog(twins.map { r -> val old = r.twin!!.of as? ScoreInfo
        Doubt(r.found.score.title, r.twin.same, if (old != null) "Neste tablet: ${old.title.shown()}, ${date(old.modified)}. Arquivo: ${date(r.date)}." else "Aparece mais de uma vez nos arquivos escolhidos.", old != null)
    }, "Importar", "Substituir guarda a partitura anterior em \"Versões\".", { onDone(Arrival(null, null)) }) { store(rows!!, twins.zip(it).toMap()) }
}

private class Doubt(val title: String, val same: Boolean, val about: String, val replaceable: Boolean)

private val Repeat.label get() = when (this) { Repeat.SKIP -> "Pular"; Repeat.REPLACE -> "Substituir"; Repeat.KEEP -> "Manter as duas" }

/** Lista as repetidas e pede uma decisão para cada uma. */
@Composable
private fun RepeatsDialog(l: List<Doubt>, confirm: String, note: String, onClose: () -> Unit, onOk: (List<Repeat>) -> Unit) {
    val what = remember { l.map { if (it.same) Repeat.SKIP else Repeat.KEEP }.toMutableStateList() }
    Panel(if (l.size == 1) "Uma partitura repetida" else "${l.size} partituras repetidas", onClose, confirm, { onOk(what.toList()) }, true, scroll = false) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (l.size > 1) item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) { Text("Para todas:")
                for (r in Repeat.entries) if (r != Repeat.REPLACE || l.any { it.replaceable }) AssistChip({ l.forEachIndexed { i, d -> if (r != Repeat.REPLACE || d.replaceable) what[i] = r } }, { Text(r.label) }) } }
            itemsIndexed(l) { i, d -> Column {
                Text(d.title.shown(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (d.same) "Mesma música." else "Mesmo título, música diferente.", color = if (d.same) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                Text(d.about, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (r in Repeat.entries) if (r != Repeat.REPLACE || d.replaceable) FilterChip(what[i] == r, { what[i] = r }, { Text(r.label) }) }
            } }
            item { Text(note, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/**
 * Envia várias partituras, uma por arquivo MusicXML. O Drive não deixa um app olhar uma pasta sozinho; para achar as repetidas,
 * a pessoa marca no seletor do Android os arquivos que já estão lá.
 */
@Composable
fun SendDialog(library: Library, list: List<ScoreInfo>, onClose: (String?) -> Unit) {
    class Case(val info: ScoreInfo, val twin: Twin<Picked>?)
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val on = remember { list.map { it.id }.toMutableStateList() }
    var check by remember { mutableStateOf(true) }
    var total by remember { mutableIntStateOf(0) }; var at by remember { mutableIntStateOf(0) }       // lendo ou enviando quando total > 0
    var there by remember { mutableStateOf(emptyList<Picked>()) }
    var rows by remember { mutableStateOf<List<Case>?>(null) }
    var failed by remember { mutableStateOf(emptyList<String>()) }

    fun deliver(all: List<Case>, choices: Map<Case, Repeat>) { rows = null; total = all.size; at = 0; scope.launch {
        val notes = failed.toMutableList(); var replaced = 0
        val files = withContext(Dispatchers.IO) {
            EditorModel.awaitSaves()
            val names = FileNames(there.map { it.name.substringBeforeLast('.') }); val fresh = mutableListOf<Pair<String, (java.io.OutputStream) -> Unit>>()
            all.forEachIndexed { i, r -> at = i
                try { when (choices[r]) {
                    Repeat.SKIP -> {}
                    Repeat.REPLACE -> { val data = Library.xml(library.load(r.info.id))       // pronta antes de abrir o arquivo, que é esvaziado
                        (context.contentResolver.openOutputStream(r.twin!!.of.uri, "wt") ?: throw IOException("o arquivo não aceita gravação")).use { it.write(data) }; replaced++ }
                    Repeat.KEEP, null -> { val data = Library.xml(library.load(r.info.id)); fresh += "${names.next(r.info.title)}.musicxml" to { o -> o.write(data) } }
                } } catch (e: Exception) { if (e is CancellationException) throw e; Log.e("Pautas", "enviar", e); notes += "${r.info.title.shown()}: ${e.message}" }
            }
            prepare(context, fresh)
        }
        val skipped = choices.values.count { it == Repeat.SKIP }
        val said = listOfNotNull(if (replaced > 0) count(replaced, "arquivo substituído na pasta", "arquivos substituídos na pasta") else null, if (skipped > 0) count(skipped, "repetida pulada", "repetidas puladas") else null)
        try { if (files.isNotEmpty()) send(context, files, Export.XML.mime) } catch (e: Exception) { notes += "Não foi possível abrir a lista de apps: ${e.message}" }
        onClose(if (said.isEmpty() && notes.isEmpty()) null else said.joinToString(", ").ifEmpty { "Atenção" } + "." + remarks(notes))
    } }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) { total = uris.size; at = 0; scope.launch {
        val (files, bad) = pickAll(context, uris) { at = it }
        val all = withContext(Dispatchers.IO) {
            EditorModel.awaitSaves()
            // um zip conta como várias, e nenhuma delas pode ser trocada sozinha
            val shelf = Shelf(files.flatMap { p -> p.found.map { p to it } }, { it.second.score.title }) { it.second.score }
            list.filter { it.id in on }.map { i -> ensureActive(); Case(i, shelf.find(library.load(i.id))?.let { Twin(it.of.first, it.same) }) }
        }
        there = files; failed = bad + files.flatMap { it.skipped }; total = 0
        if (all.any { it.twin != null }) rows = all else deliver(all, emptyMap())
    } } }

    val twins = rows?.filter { it.twin != null }.orEmpty()
    when {
        total > 0 -> Reading(at, total) { onClose(null) }
        rows != null -> RepeatsDialog(twins.map { r -> Doubt(r.info.title, r.twin!!.same, "Neste tablet: ${date(r.info.modified)}. Na pasta: ${r.twin.of.name}, ${date(r.twin.of.date)}.", r.twin.of.writable) },
            "Enviar", "Substituir grava por cima do arquivo que está na pasta.", { onClose(null) }) { deliver(rows!!, twins.zip(it).toMap()) }
        else -> Panel("Enviar partituras", { onClose(null) }, "Enviar", { if (check) pick.launch(arrayOf("*/*")) else deliver(list.filter { it.id in on }.map { Case(it, null) }, emptyMap()) }, true, on.isNotEmpty(), scroll = false) {
            Row(Modifier.fillMaxWidth().toggleable(check, role = Role.Switch) { check = it }, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text("Procurar repetidas na pasta", style = MaterialTheme.typography.titleMedium)
                    Text(if (check) "Antes de enviar, abra a pasta e marque os arquivos que já estão lá." else "Envia sem conferir. Use quando a pasta estiver vazia.", style = MaterialTheme.typography.bodySmall) }
                Switch(check, null)
            }
            val every = on.size == list.size
            Row(verticalAlignment = Alignment.CenterVertically) { Text(count(on.size, "escolhida", "escolhidas"), Modifier.weight(1f)); TextButton({ on.clear(); if (!every) on += list.map { it.id } }) { Text(if (every) "Desmarcar todas" else "Marcar todas") } }
            LazyColumn(Modifier.weight(1f, false)) { items(list, { it.id }) { s ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(s.id in on, role = Role.Checkbox) { if (it) on += s.id else on -= s.id }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Checkbox(s.id in on, null); Text(s.title.shown(), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(s.folder, style = MaterialTheme.typography.bodySmall) }
            } }
        }
    }
}
