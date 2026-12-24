package app.pautas.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.pautas.core.io.Library
import app.pautas.core.model.*

private enum class Sheet { NONE, MEASURE, PARTS, PROPERTIES, EXPORT, VERSIONS, TEXT, LYRICS }

@Composable
fun EditorScreen(library: Library, id: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val m = remember(id) { EditorModel(context, library, id) }
    DisposableEffect(m) { onDispose { m.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (m.playing) m.play(); m.flush() }
    BackHandler(onBack = onClose)
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(m) { for (t in m.messages) { snack.currentSnackbarData?.dismiss(); launchSnack(snack, t) } }
    var sheet by remember { mutableStateOf(Sheet.NONE) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding()) {
        TopBar(m, onClose) { sheet = it }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView({ ScoreView(it, m) }, Modifier.fillMaxSize()) { v ->
                // lidos aqui para que a tela redesenhe quando mudam
                m.selection; m.spot; m.playing; m.tool; m.pending.size; m.rejected.size
                v.update(m.doc)
            }
            m.failed?.let { Text(it, Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.error) }
            if (m.doc == null && m.failed == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
            if (m.rejected.isNotEmpty()) ExtendedFloatingActionButton({ m.clearInk() }, Modifier.align(Alignment.TopEnd).padding(16.dp)) { Text("Limpar traços não reconhecidos") }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
        Palette(m) { sheet = it }
    }

    val score = m.score ?: return
    val close = { sheet = Sheet.NONE }
    when (sheet) {
        Sheet.MEASURE -> m.spot?.let { MeasureDialog(m, score, it, close) }
        Sheet.PARTS -> PartsDialog(m, score, close)
        Sheet.PROPERTIES -> PropertiesDialog(m, score, close)
        Sheet.EXPORT -> ExportDialog(m, score, close)
        Sheet.VERSIONS -> VersionsDialog(m, library, close)
        Sheet.TEXT -> {
            val first = score.locate().firstOrNull { it.second.id in m.selection }?.second
            if (first == null) close() else TextPrompt("Texto ou expressão", first.text.orEmpty(), "dolce, pizz., cantabile…", close) { m.text(it); close() }
        }
        Sheet.LYRICS -> score.locate().firstOrNull { it.second.id in m.selection }?.second.let { if (it == null) close() else LyricsDialog(m, score, it.id, close) }
        Sheet.NONE -> {}
    }
    m.clefSpot?.let { ClefDialog(m, score, it) { m.clefSpot = null } }
}

private suspend fun launchSnack(s: SnackbarHostState, t: String) { s.showSnackbar(t, duration = SnackbarDuration.Short) }

@Composable
private fun TopBar(m: EditorModel, onClose: () -> Unit, open: (Sheet) -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var speeds by remember { mutableStateOf(false) }
    var views by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PaletteButton("Voltar", icon = Icons.Back, onClick = onClose)
        TextButton({ open(Sheet.PROPERTIES) }, Modifier.widthIn(max = 260.dp)) {
            Text(m.score?.title?.ifEmpty { "Sem título" }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        }
        PaletteButton("Desfazer", enabled = m.canUndo, icon = Icons.Undo) { m.undo() }
        PaletteButton("Refazer", enabled = m.canRedo, icon = Icons.Redo) { m.redo() }
        Spacer(Modifier.width(12.dp))
        Row(Modifier.clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            PaletteButton(Tool.PEN.label, m.tool == Tool.PEN, icon = Icons.Pen) { m.tool = Tool.PEN }
            PaletteButton(Tool.INSERT.label, m.tool == Tool.INSERT, glyph = glyph(0xE1D5)) { m.tool = Tool.INSERT; m.selection = emptySet() }
            PaletteButton(Tool.SELECT.label, m.tool == Tool.SELECT, icon = Icons.Select) { m.tool = Tool.SELECT }
            PaletteButton(Tool.ERASER.label, m.tool == Tool.ERASER, icon = Icons.Eraser) { m.tool = Tool.ERASER }
            PaletteButton(Tool.ANNOTATE.label, m.tool == Tool.ANNOTATE, icon = Icons.Annotate) { m.tool = Tool.ANNOTATE; m.selection = emptySet() }
        }
        Spacer(Modifier.width(12.dp))
        PaletteButton("Voltar ao início", icon = Icons.Rewind) { m.rewind() }
        PaletteButton(if (m.playing) "Pausar" else "Tocar", m.playing, icon = if (m.playing) Icons.Pause else Icons.Play) { m.play() }
        PaletteButton("Metrônomo", m.metronome, icon = Icons.Metronome) { m.toggleMetronome() }
        Box {
            TextButton({ speeds = true }) { Text("${(m.speed * 100).toInt()}%") }
            DropdownMenu(speeds, { speeds = false }) { for (v in listOf(.5, .6, .7, .8, .9, 1.0, 1.1, 1.25, 1.5)) DropdownMenuItem({ Text("${(v * 100).toInt()}% do andamento") }, { m.speed(v); speeds = false }) }
        }
        Spacer(Modifier.weight(1f))
        val parts = m.score?.parts.orEmpty()
        if (parts.size > 1) Box {
            TextButton({ views = true }) { Text(m.only?.let { parts.getOrNull(it)?.name } ?: "Partitura geral", maxLines = 1, overflow = TextOverflow.Ellipsis) }
            DropdownMenu(views, { views = false }) {
                DropdownMenuItem({ Text("Partitura geral") }, { m.show(null); views = false })
                parts.forEachIndexed { i, p -> DropdownMenuItem({ Text(p.name) }, { m.show(i); views = false }) }
            }
        }
        Box {
            PaletteButton("Mais opções", icon = Icons.More) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                fun go(s: Sheet) = { menu = false; open(s) }
                DropdownMenuItem({ Text("Instrumentos e volumes") }, go(Sheet.PARTS))
                DropdownMenuItem({ Text("Título, compositor e página") }, go(Sheet.PROPERTIES))
                DropdownMenuItem({ Text("Exportar") }, go(Sheet.EXPORT))
                DropdownMenuItem({ Text("Imprimir") }, { menu = false; m.score?.let { print(context, it, m.only, m.newId) } })
                DropdownMenuItem({ Text("Versões") }, go(Sheet.VERSIONS))
                if (m.score?.parts?.any { it.inst.transposing } == true) DropdownMenuItem({ Text("Mostrar em som real") }, { m.edit { it.inConcert(!it.concert) }; menu = false }, trailingIcon = { Checkbox(m.score?.concert == true, null) })
                DropdownMenuItem({ Text("Escrever com o dedo") }, { m.fingerWrites = !m.fingerWrites; menu = false }, trailingIcon = { Checkbox(m.fingerWrites, null) })
            }
        }
    }
}

@Composable
private fun Palette(m: EditorModel, open: (Sheet) -> Unit) {
    val has = m.selection.isNotEmpty()
    val insert = m.tool == Tool.INSERT
    var arts by remember { mutableStateOf(false) }
    var dyns by remember { mutableStateOf(false) }
    var octs by remember { mutableStateOf(false) }
    var tups by remember { mutableStateOf(false) }
    @Composable fun Sep() = VerticalDivider(Modifier.height(32.dp).padding(horizontal = 4.dp))
    @Composable fun Key(label: String, on: Boolean = false, enabled: Boolean = true, glyph: String? = null, icon: ImageVector? = null, text: String? = null, space: Float = 6f, onClick: () -> Unit) = PaletteButton(label, on, enabled, glyph, icon, text, space, 39.dp, onClick)
    Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        val one = if (!insert && m.selection.size == 1) m.score?.locate()?.firstOrNull { it.second.id in m.selection }?.second else null
        val names = listOf("Semibreve", "Mínima", "Semínima", "Colcheia", "Semicolcheia", "Fusa", "Semifusa")
        val cps = intArrayOf(0xE1D2, 0xE1D3, 0xE1D5, 0xE1D7, 0xE1D9, 0xE1DB, 0xE1DD)
        for (b in Base.entries) Key(names[b.ordinal], if (one != null) one.dur.base == b else insert && m.base == b, glyph = glyph(cps[b.ordinal])) { m.duration(b) }
        Key("Ponto de aumento", if (one != null) one.dur.dots > 0 else insert && m.dotted, glyph = glyph(0xE1E7), space = 9f) { m.dot() }
        if (insert) Key("Pausa", m.restMode, glyph = glyph(0xE4E5)) { m.restMode = !m.restMode; m.graceMode = false }
        if (insert) Key("Apoggiatura", m.graceMode, glyph = glyph(0xE560), space = 8f) { m.graceMode = !m.graceMode; m.restMode = false }
        Sep()
        for ((a, n) in listOf(-1 to "Bemol", 0 to "Bequadro", 1 to "Sustenido")) Key(n, insert && m.alter == a, enabled = has || insert, glyph = glyph(when (a) { -1 -> 0xE260; 0 -> 0xE261; else -> 0xE262 })) { m.accidental(a) }
        Sep()
        Key("Subir um grau", enabled = has, icon = Icons.Up) { m.move(1) }
        Key("Descer um grau", enabled = has, icon = Icons.Down) { m.move(-1) }
        Box {
            Key("Oitavas", enabled = has, glyph = glyph(0xE511), space = 5f) { octs = true }
            DropdownMenu(octs, { octs = false }) {
                DropdownMenuItem({ Text("Subir uma oitava") }, { m.move(7); octs = false })
                DropdownMenuItem({ Text("Descer uma oitava") }, { m.move(-7); octs = false })
                DropdownMenuItem({ Text("Linha 8va: soa uma oitava acima") }, { m.span(SpanType.OTTAVA_UP); octs = false })
                DropdownMenuItem({ Text("Linha 8vb: soa uma oitava abaixo") }, { m.span(SpanType.OTTAVA_DOWN); octs = false })
            }
        }
        Sep()
        TextButton({ m.tie() }, Modifier.widthIn(min = 40.dp), enabled = has, contentPadding = PaddingValues(6.dp)) { Text("Ligar") }
        TextButton({ m.span(SpanType.SLUR) }, Modifier.widthIn(min = 40.dp), enabled = has, contentPadding = PaddingValues(6.dp)) { Text("Frase") }
        Key("Crescendo", enabled = has, glyph = glyph(0xE53E), space = 3.4f) { m.span(SpanType.CRESCENDO) }
        Key("Diminuendo", enabled = has, glyph = glyph(0xE53F), space = 3.4f) { m.span(SpanType.DIMINUENDO) }
        Box {
            Key("Quiálteras", enabled = has, glyph = glyph(0xE883), space = 8f) { tups = true }
            DropdownMenu(tups, { tups = false }) { for ((a, n) in listOf(3 to 2, 5 to 4, 6 to 4, 7 to 4, 2 to 3)) DropdownMenuItem({ Text(when (a) { 3 -> "Tercina"; 5 -> "Quintina"; 6 -> "Sextina"; 7 -> "Septina"; else -> "Duína" } + " ($a:$n)") }, { m.tuplet(a, n); tups = false }) }
        }
        Box {
            Key("Articulações", enabled = has, glyph = glyph(0xE4A0), space = 8f) { arts = true }
            DropdownMenu(arts, { arts = false }) {
                val l = listOf("Staccato", "Tenuto", "Acento", "Marcato", "Staccatissimo", "Fermata", "Trinado")
                for (a in Articulation.entries) DropdownMenuItem({ Text(l[a.ordinal]) }, { m.articulation(a); arts = false })
            }
        }
        Box {
            Key("Dinâmica", enabled = has, glyph = glyph(0xE52D)) { dyns = true }
            DropdownMenu(dyns, { dyns = false }) {
                for (d in Dynamic.entries) DropdownMenuItem({ Text(d.name.lowercase()) }, { m.dynamic(d); dyns = false })
                DropdownMenuItem({ Text("Nenhuma") }, { m.dynamic(null); dyns = false })
            }
        }
        TextButton({ open(Sheet.TEXT) }, Modifier.widthIn(min = 40.dp), enabled = has, contentPadding = PaddingValues(6.dp)) { Text("Texto") }
        TextButton({ open(Sheet.LYRICS) }, Modifier.widthIn(min = 40.dp), enabled = has, contentPadding = PaddingValues(6.dp)) { Text("Letra") }
        Sep()
        Key("Copiar", enabled = has, icon = Icons.Copy) { m.copy() }
        Key("Colar", icon = Icons.Paste) { m.paste() }
    }
        // sempre à vista, mesmo quando o resto da paleta precisa rolar
        PaletteButton("Apagar", enabled = has, icon = Icons.Delete) { m.delete() }
        TextButton({ m.voice = 1 - m.voice }) { Text("Voz ${m.voice + 1}") }
        FilledTonalButton({ open(Sheet.MEASURE) }, enabled = m.spot != null) { Text(m.spot?.let { "Compasso ${it.measure + 1}" } ?: "Compasso") }
    }
}
