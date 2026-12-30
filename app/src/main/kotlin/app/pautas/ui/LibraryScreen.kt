package app.pautas.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import app.pautas.core.layout.Engraver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.pautas.BuildConfig
import app.pautas.DriveSync
import app.pautas.Release
import app.pautas.Updater
import app.pautas.core.io.Library
import app.pautas.core.io.ScoreInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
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

    val activity = LocalActivity.current
    var syncing by remember { mutableStateOf<Float?>(null) }
    val answers = remember { Channel<Intent?>(Channel.CONFLATED) }
    val google = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { answers.trySend(it.data) }
    /** Sincroniza com o Drive; sozinho, só se já deu certo antes, e calado quando não dá. */
    fun sync(asked: Boolean) { val a = activity ?: return; if (syncing != null || !asked && !DriveSync.on(a)) return
        syncing = 0f; scope.launch {
            try {
                val t = DriveSync.token(a, if (asked) { p -> google.launch(IntentSenderRequest.Builder(p.intentSender).build()); answers.receive() } else null)
                if (t != null) { val r = DriveSync.run(a, library, t) { syncing = it }; work {}
                    val more = r.copies.map { "$it: mudou aqui e no outro aparelho, e as duas ficaram" } + r.problems
                    if (asked || more.isNotEmpty()) notice = (if (r.sent + r.received == 0) "Tudo igual ao Drive." else "Sincronizado: ${count(r.sent, "enviada", "enviadas")}, ${count(r.received, "recebida", "recebidas")}.") + remarks(more) to null }
            } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; Log.w("Pautas", "sincronizar", e); if (asked) notice = "Não foi possível sincronizar. ${e.message}." to null }
            finally { syncing = null }
        } }
    LaunchedEffect(Unit) { sync(false) }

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

    var arriving by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { arriving = it }
    if (arriving.isNotEmpty()) ImportFlow(library, arriving, folder.orEmpty()) { a -> arriving = emptyList()
        if (a.open != null && a.notice == null) onOpen(a.open) else { a.notice?.let { notice = it to a.open }; work {} }
    }
    var sending by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var trash by remember { mutableStateOf(emptyList<ScoreInfo>()) }; var trashing by remember { mutableStateOf(false) }
    LaunchedEffect(list) { trash = withContext(Dispatchers.IO) { library.trash() } }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null) scope.launch {
        try { val bad = withContext(Dispatchers.IO) { EditorModel.awaitSaves(); library.backup(context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("o destino não aceita gravação")) }
            notice = "Backup guardado. Para trazer tudo de volta, use Importar e escolha esse arquivo." + (if (bad.isEmpty()) "" else "\n\nFicaram de fora, porque não abriram: ${bad.joinToString(", ")}") to null }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notice = "Não foi possível fazer o backup: ${e.message}" to null }
    } }

    var packing by remember { mutableStateOf(false) }
    /** Junta a biblioteca num arquivo e abre a lista de apps que podem recebê-lo. */
    fun carry() { packing = true; scope.launch {
        try { var bad = emptyList<String>()
            withContext(Dispatchers.IO) { EditorModel.awaitSaves(); prepare(context, listOf("pautas-biblioteca.zip" to { o -> bad = library.pack(o) })) }.let { send(context, it, "application/zip") }
            if (bad.isNotEmpty()) notice = "Ficaram de fora, porque não abriram: ${bad.joinToString(", ")}" to null }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notice = "Não foi possível juntar as partituras: ${e.message}" to null }
        packing = false
    } }

    val folders = list.orEmpty().map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted()
    // a última partitura da pasta saiu dela: volta a mostrar todas
    LaunchedEffect(list) { if (list != null && folder != null && folder !in folders) folder = null }
    val import = { pick.launch(arrayOf("*/*")) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { BoxWithConstraints(Modifier.safeDrawingPadding()) {
        val narrow = maxWidth < 840.dp
        Row(Modifier.fillMaxSize()) {
            Cover(Modifier.padding(12.dp).width(if (narrow) 196.dp else 248.dp).fillMaxHeight()) {
                Text("Pautas", Modifier.padding(start = 24.dp, top = 28.dp, bottom = 24.dp), style = MaterialTheme.typography.headlineLarge)
                Button({ creating = true }, Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(Color.White, BRAND), contentPadding = PaddingValues(horizontal = 12.dp)) { Icon(Icons.Add, null); Spacer(Modifier.width(8.dp)); Text("Nova partitura", maxLines = 1) }
                RailItem("Importar", Icons.Import, Modifier.padding(top = 8.dp), onClick = import)
                Column(Modifier.weight(1f).padding(vertical = 16.dp).verticalScroll(rememberScrollState())) {
                    if (folders.isNotEmpty()) {
                        RailItem("Todas", Icons.Folder, on = folder == null, count = list.orEmpty().size) { folder = null }
                        for (f in folders) RailItem(f, Icons.Folder, on = folder == f, count = list.orEmpty().count { it.folder == f }) { folder = f }
                    }
                }
                if (!list.isNullOrEmpty()) RailItem(if (packing) "Juntando..." else "Enviar ou copiar", Icons.Share) { if (!packing) copying = true }
                RailItem(syncing?.let { "Sincronizando ${(it * 100).toInt()}%" } ?: "Sincronizar com o Drive", Icons.Sync) { sync(true) }
                if (trash.isNotEmpty()) RailItem("Lixeira", Icons.Delete, count = trash.size) { trashing = true }
                RailItem("Treinar com minha letra", Icons.Pen, onClick = onTrain)
                RailItem("Versão ${BuildConfig.VERSION_NAME}", Icons.Refresh, Modifier.padding(bottom = 16.dp)) { if (update == null) look(true) }
            }
            val shown = list?.filter { folder == null || it.folder == folder }
            val last = shown?.maxByOrNull { it.modified }
            LazyVerticalGrid(GridCells.Adaptive(if (narrow) 220.dp else 264.dp), Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(start = 12.dp, end = 24.dp, top = 12.dp, bottom = 32.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
                update?.let { r -> item("versão", { GridItemSpan(maxLineSpan) }) { UpdateCard(r, progress) { scope.launch {
                    progress = 0f
                    try { EditorModel.awaitSaves(); Updater.install(context, r) { progress = it } }
                    catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; notice = "Não foi possível atualizar: ${e.message}" to null }
                    progress = null
                } } } }
                if (shown?.isEmpty() == true) item("vazia", { GridItemSpan(maxLineSpan) }) { Empty({ creating = true }, import) }
                @Composable fun menu(s: ScoreInfo) = ScoreMenu(s, { moving = s }, { work { library.duplicate(s.id) } }, { deleting = s })
                last?.let { s -> item("última", { GridItemSpan(maxLineSpan) }) { LastScore(library, s, { onOpen(s.id) }) { menu(s) } } }
                items(shown.orEmpty().filter { it !== last }, { it.id }) { s -> ScoreCard(library, s, { onOpen(s.id) }) { menu(s) } }
            }
        }
    } }
    if (creating) NewScoreDialog({ creating = false }) { s -> creating = false; scope.launch {
        try { onOpen(withContext(Dispatchers.IO) { library.create(s, folder.orEmpty()) }) } catch (e: java.io.IOException) { notice = "Não foi possível criar: ${e.message}" to null }
    } }
    moving?.let { s -> TextPrompt("Pasta", s.folder, if (folders.isEmpty()) "Nome da pasta" else folders.joinToString(", "), { moving = null }) { f -> moving = null; work { library.move(s.id, f) } } }
    deleting?.let { s -> AlertDialog({ deleting = null }, { TextButton({ deleting = null; work { library.delete(s.id) } }) { Text("Excluir", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ deleting = null }) { Text("Cancelar") } },
        title = { Text("Excluir \"${s.title.ifEmpty { "Sem título" }}\"?") }, text = { Text("Ela vai para a lixeira, de onde você pode recuperá-la por 30 dias.") }) }
    if (copying) Panel("Enviar ou copiar", { copying = false }, "Cancelar") {
        @Composable fun Way(title: String, about: String, f: () -> Unit) = OutlinedCard({ copying = false; f() }, Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        Way("Enviar partituras", "Você escolhe quais. Vão uma por arquivo MusicXML, para o Drive, WhatsApp, e-mail ou outro app.") { sending = true }
        Way("Levar tudo para outro aparelho", "Um arquivo só, com todas as partituras e pastas. O Pautas do iPad também o abre.") { carry() }
        Way("Guardar um backup completo", "Tudo como está, com volumes, anotações e versões. Só o Pautas do Android o abre.") { backup.launch("pautas-backup-${java.time.LocalDate.now()}.zip") }
    }
    if (trashing && trash.isEmpty()) trashing = false
    if (trashing) Panel("Lixeira", { trashing = false }) {
        Text("O que está aqui há mais de 30 dias é apagado de vez.", style = MaterialTheme.typography.bodySmall)
        for (s in trash) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(s.title.ifEmpty { "Sem título" }, maxLines = 1, overflow = TextOverflow.Ellipsis); Text("Excluída em ${s.date()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            TextButton({ work { library.destroy(s.id) } }) { Text("Apagar de vez", color = MaterialTheme.colorScheme.error) }
            FilledTonalButton({ work { library.untrash(s.id) } }) { Text("Recuperar") }
        }
    }
    if (sending) SendDialog(library, list.orEmpty().filter { folder == null || it.folder == folder }) { sending = false; if (it != null) notice = it to null }
    notice?.let { (t, id) -> AlertDialog({ notice = null; id?.let(onOpen) }, { Button({ notice = null; id?.let(onOpen) }) { Text(if (id == null) "Entendi" else "Abrir") } }, text = { Text(t) }) }
}

/** Capa lisa de edição impressa, com a clave gravada em relevo no fundo. */
@Composable
private fun Cover(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) = Box(modifier.clip(RoundedCornerShape(20.dp)).background(if (androidx.compose.foundation.isSystemInDarkTheme()) Color(0xFF1B2C80) else BRAND)) {
    CompositionLocalProvider(LocalContentColor provides Color.White.copy(alpha = .1f)) { MusicGlyph(glyph(0xE050), Modifier.fillMaxSize().offset(x = 56.dp, y = 60.dp), 74f) }
    CompositionLocalProvider(LocalContentColor provides Color.White) { Column(Modifier.fillMaxSize(), content = content) }
}

@Composable
private fun RailItem(label: String, icon: ImageVector, modifier: Modifier = Modifier, on: Boolean = false, count: Int? = null, onClick: () -> Unit) = Row(
    modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Color.White.copy(alpha = .18f) else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.padding(horizontal = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Icon(icon, null, Modifier.size(20.dp)); Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (count != null) Text("$count", style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun UpdateCard(r: Release, progress: Float?, install: () -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
        Text("Versão ${r.version} disponível", style = MaterialTheme.typography.titleMedium)
        if (r.notes.isNotEmpty()) Text(r.notes, style = MaterialTheme.typography.bodySmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
        Text("O Pautas fecha ao terminar; abra de novo. Suas partituras continuam no tablet.", style = MaterialTheme.typography.bodySmall)
    }
    Spacer(Modifier.width(16.dp))
    Button(install, enabled = progress == null) { Text(when { progress == null -> "Atualizar"; progress < 1f -> "Baixando ${(progress * 100).toInt()}%"; else -> "Instalando" }) }
}

/** Uma pauta em branco à espera da primeira nota. */
@Composable
private fun Empty(create: () -> Unit, import: () -> Unit) = OnPaper {
    val context = LocalContext.current; val painter = remember { PagePainter(context) }
    Column(Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(3.dp)).background(Color.White).padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.fillMaxWidth().height(150.dp)) { val k = size.height / 12; val w = size.width / k
            drawIntoCanvas { c -> c.nativeCanvas.run { save(); scale(k, k); translate(0f, 4f)
                painter.draw(this, (0..4).map { app.pautas.core.layout.Line(4f, it.toFloat(), w - 4, it.toFloat(), .13f) } + app.pautas.core.layout.Glyph(0xE050, 5f, 3f) + app.pautas.core.layout.Glyph(0xE084, 9f, 1f) + app.pautas.core.layout.Glyph(0xE084, 9f, 3f))
                painter.draw(this, listOf(app.pautas.core.layout.Glyph(0xE1D5, w / 2, 2f)), PagePainter.NOTE); restore() } } }
        Text("Nenhuma partitura por aqui", style = MaterialTheme.typography.headlineSmall)
        Text("Crie uma e escreva com a caneta, ou importe um arquivo MusicXML, MIDI ou Pautas.", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp)) { Button(create) { Text("Criar partitura") }; OutlinedButton(import) { Text("Importar arquivos") } }
    }
}

private val thumbs = LruCache<String, ImageBitmap>(48)
private val engraving = Dispatchers.Default.limitedParallelism(2)

/** Recorte da primeira página a partir do primeiro sistema: a música de verdade, com [w] por [h] espaços de pauta. */
@Composable
private fun Music(library: Library, s: ScoreInfo, w: Float, h: Float, modifier: Modifier) {
    val context = LocalContext.current
    BoxWithConstraints(modifier.aspectRatio(w / h)) {
        val px = constraints.maxWidth; val key = "${s.id} ${s.modified} $px $w"
        // chave nova, estado novo: o produceState guardaria a miniatura anterior
        val image by key(key) { produceState(thumbs[key]) { if (value == null) value = withContext(engraving) { try {
            val l = Engraver(library.load(s.id).start(24)).layout(); val page = l.pages[0]; val b = Bitmap.createBitmap(px, (px * h / w).toInt(), Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).run { scale(px / w, px / w); val y = l.systems.firstOrNull()?.staves?.firstOrNull()?.y ?: 0f
                translate(-4f, 7.5f - y); PagePainter(context).draw(this, page.prims.filter { it !is app.pautas.core.layout.Text || it.y > y - 6 }) }     // sem o título, que já vem embaixo
            b.asImageBitmap().also { thumbs.put(key, it) }
        } catch (e: Exception) { Log.w("Pautas", "miniatura de ${s.id}", e); null } } } }
        image?.let { Image(it, "Começo de ${s.title.ifEmpty { "Sem título" }}", Modifier.fillMaxSize()) }
    }
}

private fun ScoreInfo.about() = (listOf(composer).filter { it.isNotEmpty() } + parts.joinToString(", ")).joinToString("\n")
private fun ScoreInfo.date() = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(modified))

/** A partitura mexida por último, larga, para continuar de onde parou. */
@Composable
private fun LastScore(library: Library, s: ScoreInfo, open: () -> Unit, menu: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surface).clickable(onClick = open)) {
    Music(library, s, 112f, 24f, Modifier.fillMaxWidth().background(Color.White))
    HorizontalDivider()
    Row(Modifier.padding(start = 24.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(s.title.ifEmpty { "Sem título" }, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(s.about(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(s.date(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Button(open) { Text("Continuar") }
        menu()
    }
}

@Composable
private fun ScoreCard(library: Library, s: ScoreInfo, open: () -> Unit, menu: @Composable () -> Unit) = Column(Modifier.clickable(onClick = open)) {
    Music(library, s, 66f, 46f, Modifier.fillMaxWidth().shadow(3.dp, RoundedCornerShape(3.dp)).background(Color.White))
    Row(Modifier.padding(top = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(s.title.ifEmpty { "Sem título" }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(s.about(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(s.date(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        menu()
    }
}

@Composable
private fun ScoreMenu(s: ScoreInfo, move: () -> Unit, duplicate: () -> Unit, delete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        PaletteButton("Opções de ${s.title.ifEmpty { "Sem título" }}", icon = Icons.More) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Mover para pasta") }, { menu = false; move() })
            DropdownMenuItem({ Text("Duplicar") }, { menu = false; duplicate() })
            DropdownMenuItem({ Text("Excluir", color = MaterialTheme.colorScheme.error) }, { menu = false; delete() })
        }
    }
}
