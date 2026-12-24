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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.pautas.core.io.Library
import app.pautas.core.model.*

private enum class Sheet { NONE, MEASURE, PARTS, PROPERTIES, EXPORT, VERSIONS, TEXT, LYRICS, TRANSPOSE }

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
            Row(Modifier.align(Alignment.TopEnd).padding(16.dp), Arrangement.spacedBy(8.dp)) {
                if (m.fixable != null) ExtendedFloatingActionButton({ m.fixing = true }, containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary) { Text("Reconheci errado") }
                if (m.rejected.isNotEmpty()) ExtendedFloatingActionButton({ m.clearInk() }) { Text("Limpar traços não reconhecidos") }
            }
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
        Sheet.TRANSPOSE -> TransposeDialog(m, score, close)
        Sheet.NONE -> {}
    }
    m.chordSpot?.let { ChordDialog(m, score, it) { m.chordSpot = null } }
    if (m.fixing) m.fixable.let { l -> if (l == null) m.fixing = false else FixDialog(m, l) { m.fixing = false } }
    if (m.askMeasures) MoreMeasuresDialog(m) { m.askMeasures = false }
    m.clefSpot?.let { ClefDialog(m, score, it) { m.clefSpot = null } }
}

private suspend fun launchSnack(s: SnackbarHostState, t: String) { s.showSnackbar(t, duration = SnackbarDuration.Short) }

@Composable
private fun TopBar(m: EditorModel, onClose: () -> Unit, open: (Sheet) -> Unit) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var speeds by remember { mutableStateOf(false) }
    var views by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth > 1080.dp
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            PaletteButton("Voltar", icon = Icons.Back, onClick = onClose)
            // só o título cede espaço quando a tela é estreita
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ open(Sheet.PROPERTIES) }, Modifier.weight(1f, false), contentPadding = PaddingValues(8.dp)) {
                    Text(m.score?.title?.ifEmpty { "Sem título" }.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                }
                val parts = m.score?.parts.orEmpty()
                if (parts.size > 1) Box {
                    TextButton({ views = true }, contentPadding = PaddingValues(8.dp)) {
                        if (wide) Text(m.only?.let { parts.getOrNull(it)?.name } ?: "Partitura geral", maxLines = 1, overflow = TextOverflow.Ellipsis) else Icon(Icons.Down, "Partitura geral ou uma parte")
                    }
                    DropdownMenu(views, { views = false }) {
                        DropdownMenuItem({ Text("Partitura geral") }, { m.show(null); views = false })
                        parts.forEachIndexed { i, p -> DropdownMenuItem({ Text(p.name) }, { m.show(i); views = false }) }
                    }
                }
            }
            Row(Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                @Composable fun Pick(t: Tool, icon: ImageVector? = null, glyph: String? = null) = PaletteButton(t.label, m.tool == t, icon = icon, glyph = glyph, name = if (wide && m.tool == t) t.label else null) { m.tool = t; if (t == Tool.INSERT || t == Tool.ANNOTATE) m.selection = emptySet() }
                Pick(Tool.PEN, Icons.Pen); Pick(Tool.INSERT, glyph = glyph(0xE1D5)); Pick(Tool.SELECT, Icons.Select); Pick(Tool.ERASER, Icons.Eraser); Pick(Tool.ANNOTATE, Icons.Annotate)
            }
            Row(Modifier.then(if (wide) Modifier.weight(1f) else Modifier), Arrangement.End, Alignment.CenterVertically) {
                PaletteButton("Desfazer", enabled = m.canUndo, icon = Icons.Undo) { m.undo() }
                PaletteButton("Refazer", enabled = m.canRedo, icon = Icons.Redo) { m.redo() }
                PaletteButton("Voltar ao início", icon = Icons.Rewind) { m.rewind() }
                FilledIconButton({ m.play() }, Modifier.size(48.dp).semantics { contentDescription = if (m.playing) "Pausar" else "Tocar" }) { Icon(if (m.playing) Icons.Pause else Icons.Play, null) }
                PaletteButton("Metrônomo", m.metronome, icon = Icons.Metronome) { m.toggleMetronome() }
                Box {
                    PaletteButton("Opções de reprodução", text = "${(m.speed * 100).toInt()}%") { speeds = true }
                    DropdownMenu(speeds, { speeds = false }) {
                        @Composable fun Check(label: String, on: Boolean, f: () -> Unit) = DropdownMenuItem({ Text(label) }, f, trailingIcon = { Checkbox(on, null) })
                        Check("Contar um compasso antes", m.countIn) { m.countIn = !m.countIn }
                        Check("Tocar as cifras", m.chordSound) { m.toggleChords() }
                        Check("Repetir o trecho selecionado", m.loop) { m.toggleLoop() }
                        HorizontalDivider()
                        for (v in listOf(.5, .6, .7, .8, .9, 1.0, 1.1, 1.25, 1.5)) DropdownMenuItem({ Text("${(v * 100).toInt()}% do andamento") }, { m.speed(v); speeds = false }, trailingIcon = { if (v == m.speed) Text("atual") })
                    }
                }
                if (wide) PaletteButton("Compartilhar", icon = Icons.Share) { open(Sheet.EXPORT) }
                Box {
                    PaletteButton("Mais opções", icon = Icons.More) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        fun go(s: Sheet) = { menu = false; open(s) }
                        DropdownMenuItem({ Text("Instrumentos e volumes") }, go(Sheet.PARTS))
                        DropdownMenuItem({ Text("Título, compositor e página") }, go(Sheet.PROPERTIES))
                        DropdownMenuItem({ Text("Transpor a partitura") }, go(Sheet.TRANSPOSE))
                        if (m.score?.parts?.any { it.inst.transposing } == true) DropdownMenuItem({ Text("Mostrar em som real") }, { m.edit { it.inConcert(!it.concert) }; menu = false }, trailingIcon = { Checkbox(m.score?.concert == true, null) })
                        DropdownMenuItem({ Text("Escrever com o dedo") }, { m.fingerWrites = !m.fingerWrites; menu = false }, trailingIcon = { Checkbox(m.fingerWrites, null) })
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Compartilhar ou exportar") }, go(Sheet.EXPORT))
                        DropdownMenuItem({ Text("Imprimir") }, { menu = false; m.score?.let { print(context, it, m.only, m.newId) } })
                        DropdownMenuItem({ Text("Versões") }, go(Sheet.VERSIONS))
                    }
                }
            }
        }
    }
}

/** Mostra só o que serve agora: figuras ao inserir, tudo que age sobre a seleção quando há uma, e uma orientação nos outros casos. */
@Composable
private fun Palette(m: EditorModel, open: (Sheet) -> Unit) {
    val insert = m.tool == Tool.INSERT
    val has = m.selection.isNotEmpty() && !insert
    var arts by remember { mutableStateOf(false) }
    var dyns by remember { mutableStateOf(false) }
    var octs by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(false) }
    var tups by remember { mutableStateOf(false) }
    @Composable fun Sep() = VerticalDivider(Modifier.height(28.dp).padding(horizontal = 5.dp))
    @Composable fun Key(label: String, on: Boolean = false, glyph: String? = null, icon: ImageVector? = null, text: String? = null, space: Float = 6f, onClick: () -> Unit) = PaletteButton(label, on, true, glyph, icon, text, space, if (insert) 48.dp else 40.dp, onClick = onClick)
    @Composable fun Item(label: String, glyph: String? = null, space: Float = 5f, onClick: () -> Unit) = DropdownMenuItem({ Text(label) }, onClick, leadingIcon = glyph?.let { { MusicGlyph(it, Modifier.size(28.dp), space) } })
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (!insert && !has) Text(when (m.tool) {
            Tool.ERASER -> "Passe sobre um símbolo para apagar só ele."
            Tool.SELECT -> "Toque numa nota ou arraste para marcar uma área. Dois toques pegam o compasso inteiro."
            Tool.ANNOTATE -> "Desenhe à vontade: anotações não viram notas, e a borracha as apaga."
            else -> "Escreva na pauta, ou a cifra acima dela, e pare um instante. Para editar, toque com o dedo."
        }, Modifier.weight(1f).padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        else Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            val one = if (has && m.selection.size == 1) m.score?.locate()?.firstOrNull { it.second.id in m.selection }?.second else null
            val names = listOf("Semibreve", "Mínima", "Semínima", "Colcheia", "Semicolcheia", "Fusa", "Semifusa")
            val cps = intArrayOf(0xE1D2, 0xE1D3, 0xE1D5, 0xE1D7, 0xE1D9, 0xE1DB, 0xE1DD)
            for (b in Base.entries) Key(names[b.ordinal], if (one != null) one.dur.base == b else insert && m.base == b, glyph = glyph(cps[b.ordinal])) { m.duration(b) }
            Key("Ponto de aumento", if (one != null) one.dur.dots > 0 else insert && m.dotted, glyph = glyph(0xE1E7), space = 9f) { m.dot() }
            if (insert) { Sep()
                Key("Pausa", m.restMode, glyph = glyph(0xE4E5)) { m.restMode = !m.restMode; m.graceMode = false }
                Key("Apoggiatura", m.graceMode, glyph = glyph(0xE560), space = 8f) { m.graceMode = !m.graceMode; m.restMode = false }
            }
            Sep()
            for ((a, n) in listOf(-1 to "Bemol", 0 to "Bequadro", 1 to "Sustenido")) Key(n, insert && m.alter == a, glyph = glyph(when (a) { -1 -> 0xE260; 0 -> 0xE261; else -> 0xE262 })) { m.accidental(a) }
            if (!has) return@Row
            Sep()
            Key("Subir um grau", icon = Icons.Up) { m.move(1) }
            Key("Descer um grau", icon = Icons.Down) { m.move(-1) }
            Box {
                Key("Oitavas", glyph = glyph(0xE511), space = 5f) { octs = true }
                DropdownMenu(octs, { octs = false }) {
                    Item("Subir uma oitava") { m.move(7); octs = false }
                    Item("Descer uma oitava") { m.move(-7); octs = false }
                    HorizontalDivider()
                    Item("Linha 8va: soa uma oitava acima") { m.span(SpanType.OTTAVA_UP); octs = false }
                    Item("Linha 8vb: soa uma oitava abaixo") { m.span(SpanType.OTTAVA_DOWN); octs = false }
                }
            }
            Sep()
            Key("Ligar à nota seguinte", icon = Icons.Tie) { m.tie() }
            Box {
                Key("Ligadura de frase e garfos", glyph = glyph(0xE53E), space = 3.4f) { lines = true }
                DropdownMenu(lines, { lines = false }) {
                    Item("Ligadura de frase") { m.span(SpanType.SLUR); lines = false }
                    Item("Crescendo", glyph(0xE53E), 3f) { m.span(SpanType.CRESCENDO); lines = false }
                    Item("Diminuendo", glyph(0xE53F), 3f) { m.span(SpanType.DIMINUENDO); lines = false }
                }
            }
            Box {
                Key("Quiálteras", glyph = glyph(0xE883), space = 8f) { tups = true }
                DropdownMenu(tups, { tups = false }) { for ((a, n) in listOf(3 to 2, 5 to 4, 6 to 4, 7 to 4, 2 to 3)) Item(when (a) { 3 -> "Tercina"; 5 -> "Quintina"; 6 -> "Sextina"; 7 -> "Septina"; else -> "Duína" } + " ($a:$n)", glyph(0xE880 + a), 7f) { m.tuplet(a, n); tups = false } }
            }
            Box {
                Key("Articulações", glyph = glyph(0xE4A0), space = 8f) { arts = true }
                DropdownMenu(arts, { arts = false }) {
                    val l = listOf("Staccato" to 0xE4A2, "Tenuto" to 0xE4A4, "Acento" to 0xE4A0, "Marcato" to 0xE4AC, "Staccatissimo" to 0xE4A6, "Fermata" to 0xE4C0, "Trinado" to 0xE566)
                    for (a in Articulation.entries) l[a.ordinal].let { (n, cp) -> Item(n, glyph(cp), 6f) { m.articulation(a); arts = false } }
                }
            }
            Box {
                Key("Dinâmica", glyph = glyph(0xE52D)) { dyns = true }
                DropdownMenu(dyns, { dyns = false }) {
                    for (d in Dynamic.entries) DropdownMenuItem({ Text(d.name.lowercase()) }, { m.dynamic(d); dyns = false })
                    DropdownMenuItem({ Text("Nenhuma") }, { m.dynamic(null); dyns = false })
                }
            }
            TextButton({ open(Sheet.TEXT) }, Modifier.widthIn(min = 40.dp), contentPadding = PaddingValues(6.dp)) { Text("Texto") }
            TextButton({ open(Sheet.LYRICS) }, Modifier.widthIn(min = 40.dp), contentPadding = PaddingValues(6.dp)) { Text("Letra") }
            Sep()
            Key("Copiar", icon = Icons.Copy) { m.copy() }
        }
        // sempre à vista, mesmo quando o resto da paleta precisa rolar
        if (has) PaletteButton("Tocar o trecho selecionado", icon = Icons.Play, width = 40.dp) { m.playSelection() }
        if (has) PaletteButton("Apagar", icon = Icons.Delete, width = 40.dp) { m.delete() }
        if (m.spot != null || has) TextButton({ m.chordHere() }, Modifier.widthIn(min = 40.dp), contentPadding = PaddingValues(6.dp)) { Text("Cifra") }
        if (m.spot != null) PaletteButton("Colar", icon = Icons.Paste, width = 40.dp) { m.paste() }
        TextButton({ m.voice = 1 - m.voice }, contentPadding = PaddingValues(8.dp)) { Text("Voz ${m.voice + 1}") }
        FilledTonalButton({ open(Sheet.MEASURE) }, enabled = m.spot != null, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(m.spot?.let { "Compasso ${it.measure + 1}" } ?: "Compasso") }
    }
}
