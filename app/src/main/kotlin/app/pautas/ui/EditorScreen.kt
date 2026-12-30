package app.pautas.ui

import android.content.res.Configuration
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.pautas.MainActivity
import app.pautas.core.io.Library
import app.pautas.core.layout.Smufl
import app.pautas.core.model.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class Sheet { NONE, MEASURE, PARTS, PROPERTIES, EXPORT, VERSIONS, TEXT, LYRICS, TRANSPOSE }

@Composable
fun EditorScreen(library: Library, id: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val m = remember(id) { EditorModel(context, library, id) }
    DisposableEffect(m) { onDispose { m.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (m.playing) m.play(); m.flush() }
    BackHandler { if (m.reading) m.read(false) else onClose() }
    val activity = LocalActivity.current as? MainActivity; var view by remember { mutableStateOf<ScoreView?>(null) }
    DisposableEffect(m) { val keys = { e: KeyEvent -> m.score != null && m.key(e, view, onClose) }; activity?.keys = keys; onDispose { if (activity?.keys === keys) activity.keys = null } }
    // lendo, somem também as barras do sistema; um gesto na borda as traz de volta por um instante
    if (m.reading) DisposableEffect(Unit) { val bars = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; bars?.hide(WindowInsetsCompat.Type.systemBars()); onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) } }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(m) { for (t in m.messages) { snack.currentSnackbarData?.dismiss(); launchSnack(snack, t) } }
    var sheet by remember { mutableStateOf(Sheet.NONE) }

    Column(Modifier.fillMaxSize().background(if (m.reading) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surface).safeDrawingPadding()) {
        if (!m.reading) TopBar(m, onClose) { sheet = it }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val desk = MaterialTheme.colorScheme.background.toArgb()
            AndroidView({ ScoreView(it, m).also { v -> view = v } }, Modifier.fillMaxSize()) { v ->
                // lidos aqui para que a tela redesenhe quando mudam
                m.selection; m.spot; m.playing; m.tool; m.pending.size; m.rejected.size; m.reading
                v.desk = desk
                v.update(m.doc)
            }
            m.failed?.let { Text(it, Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.error) }
            if (m.doc == null && m.failed == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
            Row(Modifier.align(Alignment.TopEnd).padding(16.dp), Arrangement.spacedBy(8.dp)) {
                // saem da frente da música; um toque no alto da tela os traz de volta
                var shown by remember { mutableStateOf(true) }; LaunchedEffect(m.reading, m.peeks) { shown = true; delay(4000); shown = false }
                if (m.reading && shown) Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = .8f)) { Row {
                    PaletteButton(if (m.playing) "Pausar" else "Tocar", icon = if (m.playing) Icons.Pause else Icons.Play) { m.play() }
                    PaletteButton("Sair da leitura", icon = Icons.Close) { m.read(false) }
                } }
                if (m.fixable != null) ExtendedFloatingActionButton({ m.fixing = true }, containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary) { Text("Reconheci errado") }
                if (m.rejected.isNotEmpty()) ExtendedFloatingActionButton({ m.clearInk() }) { Text("Limpar traços não reconhecidos") }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter))
        }
        if (!m.reading) Palette(m) { sheet = it }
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
    val context = LocalContext.current; val activity = LocalActivity.current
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
                    PaletteButton("Opções de reprodução", text = "${(m.speed * 100).roundToInt()}%") { speeds = true }
                    DropdownMenu(speeds, { speeds = false }) {
                        @Composable fun Check(label: String, on: Boolean, f: () -> Unit) = DropdownMenuItem({ Text(label) }, f, trailingIcon = { Checkbox(on, null) })
                        Check("Contar um compasso antes", m.countIn) { m.countIn = !m.countIn }
                        Check("Tocar as cifras", m.chordSound) { m.toggleChords() }
                        Check("Repetir a música ou o trecho tocado", m.loop) { m.toggleLoop() }
                        HorizontalDivider()
                        // os passos de 5% ficam exatos em inteiros
                        fun set(p: Int) = m.speed(p.coerceIn(30, 150) / 100.0)
                        val now = (m.speed * 100).roundToInt()
                        Text("Andamento: $now%", Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.padding(horizontal = 4.dp).width(340.dp), verticalAlignment = Alignment.CenterVertically) {
                            PaletteButton("Mais devagar", enabled = now > 30, text = "−") { set(now - 5) }
                            Slider(now.toFloat(), { set((it / 5).roundToInt() * 5) }, Modifier.weight(1f).semantics { contentDescription = "Andamento" }, valueRange = 30f..150f)
                            PaletteButton("Mais depressa", enabled = now < 150, text = "+") { set(now + 5) }
                        }
                    }
                }
                if (wide) PaletteButton("Modo de leitura", icon = Icons.Read) { m.read(true) }
                if (wide) PaletteButton("Compartilhar", icon = Icons.Share) { open(Sheet.EXPORT) }
                Box {
                    PaletteButton("Mais opções", icon = Icons.More) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        fun go(s: Sheet) = { menu = false; open(s) }
                        DropdownMenuItem({ Text("Modo de leitura") }, { menu = false; m.read(true) })
                        DropdownMenuItem({ Text("Instrumentos e volumes") }, go(Sheet.PARTS))
                        DropdownMenuItem({ Text("Título, compositor e página") }, go(Sheet.PROPERTIES))
                        DropdownMenuItem({ Text("Transpor a partitura") }, go(Sheet.TRANSPOSE))
                        if (m.score?.parts?.any { it.inst.transposing } == true) DropdownMenuItem({ Text("Mostrar em som real") }, { m.edit { it.inConcert(!it.concert) }; menu = false }, trailingIcon = { Checkbox(m.score?.concert == true, null) })
                        DropdownMenuItem({ Text("Escrever com o dedo") }, { m.fingerWrites = !m.fingerWrites; menu = false }, trailingIcon = { Checkbox(m.fingerWrites, null) })
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Compartilhar ou exportar") }, go(Sheet.EXPORT))
                        DropdownMenuItem({ Text("Imprimir") }, { menu = false; m.score?.let { print(context, it, m.only, m.newId) } })
                        DropdownMenuItem({ Text("Versões") }, go(Sheet.VERSIONS))
                        if (LocalConfiguration.current.keyboard == Configuration.KEYBOARD_QWERTY) DropdownMenuItem({ Text("Atalhos do teclado") }, { menu = false; activity?.requestShowKeyboardShortcuts() })
                    }
                }
            }
        }
    }
}

/** Título curto acima das opções que se escolhem pelo desenho. */
@Composable
private fun Section(title: String, body: @Composable RowScope.() -> Unit) = Column(Modifier.padding(horizontal = 12.dp)) {
    Text(title, Modifier.padding(start = 6.dp, top = 6.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(content = body)
}

/** Botão da barra que abre um grupo de opções. */
@Composable
private fun Group(name: String, enabled: Boolean, wide: Boolean, glyph: String? = null, icon: ImageVector? = null, body: @Composable ColumnScope.(close: () -> Unit) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    PaletteButton(name, open, enabled, glyph, icon, space = 5f, name = if (wide) name else null) { open = true }
    DropdownMenu(open, { open = false }) { body { open = false } }
}

/** Figuras e acidentes sempre no mesmo lugar; o resto em três grupos: expressão, texto e edição. */
@Composable
private fun Palette(m: EditorModel, open: (Sheet) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val wide = maxWidth > 1080.dp
    val insert = m.tool == Tool.INSERT
    val has = m.selection.isNotEmpty() && !insert
    val one = if (has && m.selection.size == 1) m.score?.locate()?.firstOrNull { it.second.id in m.selection }?.second else null
    @Composable fun Sep() = VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp))
    @Composable fun Key(label: String, on: Boolean = false, glyph: String? = null, space: Float = 6f, onClick: () -> Unit) = PaletteButton(label, on, insert || has, glyph, space = space, width = 40.dp, onClick = onClick)
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (m.tool == Tool.ANNOTATE) {
            for (p in Pen.entries) PaletteButton(p.label, m.pen == p, name = p.label, tint = Color(PagePainter.color(p)).copy(alpha = 1f)) { m.pen = p }
            Hint("Anotações não viram notas, e a borracha as apaga.", Modifier.weight(1f)); return@Row
        }
        Row(Modifier.weight(1f, false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            val names = listOf("Semibreve", "Mínima", "Semínima", "Colcheia", "Semicolcheia", "Fusa", "Semifusa")
            val cps = intArrayOf(0xE1D2, 0xE1D3, 0xE1D5, 0xE1D7, 0xE1D9, 0xE1DB, 0xE1DD)
            for (b in Base.entries) Key(names[b.ordinal], if (one != null) one.dur.base == b else insert && m.base == b, glyph(cps[b.ordinal])) { m.duration(b) }
            Key("Ponto de aumento", if (one != null) one.dur.dots > 0 else insert && m.dotted, glyph(0xE1E7), 9f) { m.dot() }
            Sep()
            for ((a, n) in listOf(-1 to "Bemol", 0 to "Bequadro", 1 to "Sustenido")) Key(n, insert && m.alter == a, glyph(when (a) { -1 -> 0xE260; 0 -> 0xE261; else -> 0xE262 })) { m.accidental(a) }
            if (insert) { Sep()
                Key("Pausa", m.restMode, glyph(0xE4E5)) { m.restMode = !m.restMode; m.graceMode = false }
                Key("Apoggiatura", m.graceMode, glyph(0xE560), 8f) { m.graceMode = !m.graceMode; m.restMode = false }
            }
        }
        Sep()
        if (wide && !insert && !has && m.spot == null) Hint(when (m.tool) {
            Tool.ERASER -> "Passe sobre um símbolo para apagar só ele."
            Tool.SELECT -> "Toque numa nota ou arraste para marcar uma área. Dois toques pegam o compasso inteiro."
            else -> "Escreva na pauta, ou a cifra acima dela, e pare um instante. Para editar, toque com o dedo."
        }, Modifier.weight(1f)) else {
            Expression(m, has, wide, one)
            Group("Texto", has || m.spot != null, wide, icon = Icons.Letters) { close ->
                DropdownMenuItem({ Text("Texto ou expressão") }, { close(); open(Sheet.TEXT) }, enabled = has)
                DropdownMenuItem({ Text("Letra da música") }, { close(); open(Sheet.LYRICS) }, enabled = has)
                DropdownMenuItem({ Text("Cifra") }, { close(); m.chordHere() })
            }
            Group("Edição", has || m.spot != null, wide, icon = Icons.Copy) { close ->
                if (has) { Section("Mover") { PaletteButton("Subir um grau", icon = Icons.Up) { m.move(1) }; PaletteButton("Descer um grau", icon = Icons.Down) { m.move(-1) }
                        PaletteButton("Subir uma oitava", text = "+8ª") { m.move(7) }; PaletteButton("Descer uma oitava", text = "−8ª") { m.move(-7) } }
                    HorizontalDivider() }
                DropdownMenuItem({ Text("Copiar") }, { close(); m.copy() }, enabled = has, leadingIcon = { Icon(Icons.Copy, null) })
                DropdownMenuItem({ Text("Recortar") }, { close(); m.cut() }, enabled = has, leadingIcon = { Icon(Icons.Cut, null) })
                DropdownMenuItem({ Text("Colar") }, { close(); m.paste() }, enabled = m.spot != null, leadingIcon = { Icon(Icons.Paste, null) })
                // com o tablet em pé, estes dois não cabem na barra ao lado das figuras
                if (has && !wide) { DropdownMenuItem({ Text("Apagar") }, { close(); m.delete() }, leadingIcon = { Icon(Icons.Delete, null) }); DropdownMenuItem({ Text("Tocar o trecho selecionado") }, { close(); m.playSelection() }, leadingIcon = { Icon(Icons.Play, null) }) }
            }
            if (has && wide) PaletteButton("Tocar o trecho selecionado", icon = Icons.Play, width = 40.dp) { m.playSelection() }
            if (has && wide) PaletteButton("Apagar", icon = Icons.Delete, width = 40.dp) { m.delete() }
            Spacer(Modifier.weight(.01f))
        }
        Box { var voices by remember { mutableStateOf(false) }
            PaletteButton("Voz ${m.voice + 1}: escolher a voz", voices, text = "Voz ${m.voice + 1}", width = 64.dp) { voices = true }
            DropdownMenu(voices, { voices = false }) { for (v in 0..3) DropdownMenuItem({ Text("Voz ${v + 1}, hastes para ${if (v % 2 == 0) "cima" else "baixo"}") }, { m.voice = v; voices = false }, trailingIcon = { if (v == m.voice) Text("atual") }) }
        }
        PaletteButton("Opções do compasso", enabled = m.spot != null, text = m.spot?.let { "Compasso ${it.measure + 1}" } ?: "Compasso", width = 112.dp) { open(Sheet.MEASURE) }
    }
}

@Composable private fun Hint(t: String, modifier: Modifier) = Text(t, modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
private fun Expression(m: EditorModel, enabled: Boolean, wide: Boolean, one: Event?) = Group("Expressão", enabled, wide, glyph(0xE52D)) { close ->
    @Composable fun Pick(label: String, glyph: String? = null, icon: ImageVector? = null, on: Boolean = false, space: Float = 6f, f: () -> Unit) = PaletteButton(label, on, glyph = glyph, icon = icon, space = space) { close(); f() }
    Section("Articulação") {
        val l = listOf("Staccato" to 0xE4A2, "Tenuto" to 0xE4A4, "Acento" to 0xE4A0, "Marcato" to 0xE4AC, "Staccatissimo" to 0xE4A6, "Fermata" to 0xE4C0, "Trinado" to 0xE566)
        for (a in Articulation.entries) l[a.ordinal].let { (n, cp) -> Pick(n, glyph(cp), on = one?.articulations?.contains(a) == true) { m.articulation(a) } }
    }
    Section("Dinâmica") {
        for (d in Dynamic.entries) Pick("Dinâmica ${d.name.lowercase()}", glyph(Smufl.dynamic(d)), on = one?.dynamic == d, space = 5f) { m.dynamic(d) }
        Pick("Sem dinâmica", icon = Icons.Delete) { m.dynamic(null) }
    }
    Section("Ligaduras, garfos e trêmulo") {
        Pick("Ligar à nota seguinte", icon = Icons.Tie) { m.tie() }
        Pick("Ligadura de frase", icon = Icons.Slur) { m.span(SpanType.SLUR) }
        Pick("Crescendo", glyph(0xE53E), space = 3.4f) { m.span(SpanType.CRESCENDO) }
        Pick("Diminuendo", glyph(0xE53F), space = 3.4f) { m.span(SpanType.DIMINUENDO) }
        for (n in 1..3) Pick("Trêmulo de $n ${if (n == 1) "traço" else "traços"}", glyph(0xE21F + n), on = one?.tremolo == n) { m.tremolo(n) }
    }
    Section("Quiálteras e linhas de oitava") {
        for ((a, n) in listOf(3 to 2, 5 to 4, 6 to 4, 7 to 4, 2 to 3)) Pick(when (a) { 3 -> "Tercina"; 5 -> "Quintina"; 6 -> "Sextina"; 7 -> "Septina"; else -> "Duína" } + ", $a no lugar de $n", glyph(0xE880 + a), on = one?.dur?.tuplet?.actual == a, space = 8f) { m.tuplet(a, n) }
        Pick("Linha 8va: soa uma oitava acima", glyph(0xE511), space = 5f) { m.span(SpanType.OTTAVA_UP) }
        Pick("Linha 8vb: soa uma oitava abaixo", glyph(0xE51C), space = 5f) { m.span(SpanType.OTTAVA_DOWN) }
    }
}

/** Teclas do editor e do modo de leitura; os pedais de virar página se apresentam como teclado. */
private fun EditorModel.key(e: KeyEvent, view: ScoreView?, close: () -> Unit): Boolean {
    if (e.action != KeyEvent.ACTION_DOWN) return false
    val c = e.keyCode
    if (reading) return true.also { when (c) {
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER -> view?.turn(1)
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> view?.turn(-1)
        KeyEvent.KEYCODE_ESCAPE -> read(false)
        else -> return false
    } }
    val chosen = selection.isNotEmpty()
    if (e.isCtrlPressed) return true.also { when (c) {
        KeyEvent.KEYCODE_Z -> if (e.isShiftPressed) redo() else undo()
        KeyEvent.KEYCODE_Y -> redo()
        KeyEvent.KEYCODE_C -> copy()
        KeyEvent.KEYCODE_X -> cut()
        KeyEvent.KEYCODE_V -> paste()
        KeyEvent.KEYCODE_DPAD_UP -> if (chosen) move(7) else return false
        KeyEvent.KEYCODE_DPAD_DOWN -> if (chosen) move(-7) else return false
        else -> return false
    } }
    when (c) {
        KeyEvent.KEYCODE_SPACE -> if (e.repeatCount == 0) play()
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> if (chosen) delete() else return false
        KeyEvent.KEYCODE_DPAD_UP -> if (chosen) move(1, e.repeatCount > 0) else return false
        KeyEvent.KEYCODE_DPAD_DOWN -> if (chosen) move(-1, e.repeatCount > 0) else return false
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (chosen || spot != null) step(1) else return false
        KeyEvent.KEYCODE_DPAD_LEFT -> if (chosen || spot != null) step(-1) else return false
        in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_7 -> duration(Base.entries[c - KeyEvent.KEYCODE_1])
        KeyEvent.KEYCODE_PERIOD -> dot()
        KeyEvent.KEYCODE_PAGE_DOWN -> view?.turn(1)
        KeyEvent.KEYCODE_PAGE_UP -> view?.turn(-1)
        KeyEvent.KEYCODE_ESCAPE -> if (chosen || spot != null) { selection = emptySet(); spot = null } else close()
        else -> return false
    }
    return true
}

/** O que o Android mostra na lista de atalhos do teclado. */
val SHORTCUTS = KeyboardShortcutGroup("Editor", listOf(
    Triple("Tocar ou pausar", KeyEvent.KEYCODE_SPACE, 0), Triple("Desfazer", KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON), Triple("Refazer", KeyEvent.KEYCODE_Y, KeyEvent.META_CTRL_ON),
    Triple("Copiar", KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON), Triple("Recortar", KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON), Triple("Colar", KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON),
    Triple("Subir a nota um grau", KeyEvent.KEYCODE_DPAD_UP, 0), Triple("Descer a nota um grau", KeyEvent.KEYCODE_DPAD_DOWN, 0), Triple("Subir uma oitava", KeyEvent.KEYCODE_DPAD_UP, KeyEvent.META_CTRL_ON), Triple("Descer uma oitava", KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.META_CTRL_ON),
    Triple("Nota seguinte", KeyEvent.KEYCODE_DPAD_RIGHT, 0), Triple("Nota anterior", KeyEvent.KEYCODE_DPAD_LEFT, 0), Triple("Apagar", KeyEvent.KEYCODE_DEL, 0),
    Triple("Semibreve (de 1 a 7, até a semifusa)", KeyEvent.KEYCODE_1, 0), Triple("Ponto de aumento", KeyEvent.KEYCODE_PERIOD, 0), Triple("Virar a página", KeyEvent.KEYCODE_PAGE_DOWN, 0), Triple("Tirar a seleção ou sair", KeyEvent.KEYCODE_ESCAPE, 0),
).map { (n, k, meta) -> KeyboardShortcutInfo(n, k, meta) })
