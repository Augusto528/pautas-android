package app.pautas.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.shadow
import app.pautas.core.layout.Engraver
import app.pautas.core.layout.Page
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.Version
import app.pautas.core.layout.Glyph
import app.pautas.core.layout.Line
import app.pautas.core.layout.Smufl
import app.pautas.core.layout.Text as ScoreText
import app.pautas.core.model.*
import app.pautas.core.recognition.Reading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun Panel(title: String, onClose: () -> Unit, confirm: String = "Fechar", onConfirm: () -> Unit = onClose, dismiss: Boolean = false, enabled: Boolean = true, scroll: Boolean = true, wide: Boolean = false, body: @Composable ColumnScope.() -> Unit) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    Surface(Modifier.padding(24.dp).widthIn(max = if (wide) 1000.dp else 640.dp).fillMaxWidth(), MaterialTheme.shapes.extraLarge, shadowElevation = 12.dp) { Column(Modifier.padding(start = 28.dp, end = 28.dp, top = 24.dp, bottom = 20.dp)) {
        Text(title, Modifier.padding(bottom = 16.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Column(Modifier.weight(1f, false).then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier), verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(8.dp, Alignment.End)) { if (dismiss) TextButton(onClose) { Text("Cancelar") }; Button(onConfirm, enabled = enabled) { Text(confirm) } }
    } }
}

@Composable
fun TextPrompt(title: String, value: String, hint: String, onClose: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf(value) }
    Panel(title, onClose, "Salvar", { onOk(t) }, true) { OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), placeholder = { Text(hint) }, singleLine = true) }
}

/** Letra a partir da nota [id], uma estrofe por vez; o que muda numa estrofe é gravado ao passar para outra. */
@Composable
fun LyricsDialog(m: EditorModel, s: Score, id: Long, onClose: () -> Unit) {
    var verse by remember { mutableIntStateOf(0) }
    var t by remember { mutableStateOf(m.edits.lyrics(s, id, 0)) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save(): Boolean { if (t.trim() != m.edits.lyrics(m.score!!, id, verse)) error = m.lyrics(id, verse, t); return error == null }
    Panel("Letra a partir da nota escolhida", onClose, "Salvar", { if (save()) onClose() }, true) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (v in 0..3) FilterChip(v == verse, { if (save()) { verse = v; t = m.edits.lyrics(m.score!!, id, v) } }, { Text("${v + 1}ª estrofe") }) }
        OutlinedTextField(t, { t = it; error = null }, Modifier.fillMaxWidth(), label = { Text("Letra") }, placeholder = { Text("Can-ta _ co-ra-ção") }, isError = error != null, supportingText = error?.let { { Text(it) } }, minLines = 3)
        Text("Cada sílaba vai para uma nota. Separe palavras com espaço e sílabas com hífen. Use _ para prolongar a sílaba na nota seguinte e * para pular uma nota.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun <T> Choice(label: String, value: T, options: List<Pair<T, String>>, modifier: Modifier = Modifier, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text(options.firstOrNull { it.first == value }?.second ?: "$value", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 420.dp)) { for ((v, n) in options) DropdownMenuItem({ Text(n) }, { open = false; onPick(v) }) }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, null) }

private val KEYS = (-7..7).map { k ->
    val major = listOf("Dó♭", "Sol♭", "Ré♭", "Lá♭", "Mi♭", "Si♭", "Fá", "Dó", "Sol", "Ré", "Lá", "Mi", "Si", "Fá♯", "Dó♯")[k + 7]
    val minor = listOf("Lá♭", "Mi♭", "Si♭", "Fá", "Dó", "Sol", "Ré", "Lá", "Mi", "Si", "Fá♯", "Dó♯", "Sol♯", "Ré♯", "Lá♯")[k + 7]
    k to "$major maior / $minor menor" + if (k == 0) "" else " (${abs(k)}${if (k > 0) "♯" else "♭"})"
}
private val TIMES = listOf(TimeSig(4, 4), TimeSig(4, 4, true), TimeSig(2, 2, true), TimeSig(2, 4), TimeSig(3, 4), TimeSig(5, 4), TimeSig(6, 4), TimeSig(7, 4), TimeSig(3, 2), TimeSig(4, 2),
    TimeSig(3, 8), TimeSig(5, 8), TimeSig(6, 8), TimeSig(7, 8), TimeSig(9, 8), TimeSig(12, 8)).map { it to "${it.beats}/${it.unit}" + if (!it.symbol) "" else if (it.unit == 4) " (C)" else " (C cortado)" }

/** Campo de andamento: só aplica valores utilizáveis. */
@Composable
private fun BpmField(value: Double?, modifier: Modifier = Modifier, onChange: (Double?) -> Unit) {
    var t by remember { mutableStateOf(value?.let { if (it % 1 == 0.0) "${it.toInt()}" else "$it" }.orEmpty()) }
    val v = t.replace(',', '.').toDoubleOrNull()
    OutlinedTextField(t, { s -> t = s; val n = s.replace(',', '.').toDoubleOrNull(); if (s.isBlank()) onChange(null) else if (n != null && n in 10.0..400.0) onChange(n) }, modifier, label = { Text("Semínimas por minuto") },
        isError = t.isNotBlank() && (v == null || v !in 10.0..400.0), supportingText = { if (t.isNotBlank() && (v == null || v !in 10.0..400.0)) Text("Entre 10 e 400") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

// -------------------------------------------------------------------- nova partitura

@Composable
fun NewScoreDialog(onClose: () -> Unit, onCreate: (Score) -> Unit) {
    var title by remember { mutableStateOf("") }; var composer by remember { mutableStateOf("") }
    val insts = remember { mutableStateListOf<String>().apply { addAll(TEMPLATES[0].second) } }
    var template by remember { mutableStateOf<String?>(TEMPLATES[0].first) }
    var time by remember { mutableStateOf(TimeSig(4, 4)) }; var key by remember { mutableIntStateOf(0) }; var bpm by remember { mutableStateOf<Double?>(100.0) }
    var bars by remember { mutableIntStateOf(16) }; var pickup by remember { mutableStateOf<Int?>(null) }
    Panel("Nova partitura", onClose, "Criar", {
        var n = 0L
        onCreate(Edits { ++n }.newScore(title.trim(), composer.trim(), insts.toList(), time, key, bpm ?: 100.0, bars, pickup))
    }, true, insts.isNotEmpty(), scroll = false, wide = true) { Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) { Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
        OutlinedTextField(composer, { composer = it }, Modifier.fillMaxWidth(), label = { Text("Compositor") }, singleLine = true)
        Choice("Formação", template, TEMPLATES.map { it.first to it.first }.let { l -> if (template == null) listOf(null to "Personalizada") + l else l }, Modifier.fillMaxWidth()) { t -> template = t; TEMPLATES.firstOrNull { it.first == t }?.let { insts.clear(); insts.addAll(it.second) } }
        insts.toList().forEachIndexed { i, id -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Instrument.byId(id).label, Modifier.weight(1f)); PaletteButton("Remover ${Instrument.byId(id).label}", icon = Icons.Delete) { insts.removeAt(i); template = null }
        } }
        AddInstrument { insts += it; template = null }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Fórmula de compasso", time, TIMES, Modifier.weight(1f)) { time = it; pickup = null }
            Choice("Armadura (som real)", key, KEYS, Modifier.weight(1f)) { key = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Compassos", bars, listOf(8, 16, 32, 64, 128).map { it to "$it" }, Modifier.weight(1f)) { bars = it }
            Choice("Anacruse", pickup, listOf<Pair<Int?, String>>(null to "Nenhuma") + Base.entries.filter { it.ticks < time.ticks && it.ordinal in 1..4 }.flatMap { b -> listOf(Duration(b), Duration(b, 1)) }.filter { it.ticks < time.ticks }.map { it.ticks to figure(it) }, Modifier.weight(1f)) { pickup = it }
        }
        BpmField(bpm) { bpm = it }
        }
        // a primeira página, gravada de verdade com o que foi escolhido até aqui
        if (LocalConfiguration.current.screenWidthDp >= 840) {
            val chosen = listOf(title, composer, insts.toList(), time, key, bpm, bars, pickup)
            val page by produceState<Page?>(null, chosen) { value = withContext(Dispatchers.Default) {
                var n = 0L
                if (insts.isEmpty()) null else Engraver(Edits { ++n }.newScore(title.trim(), composer.trim(), insts.toList(), time, key, bpm ?: 100.0, minOf(bars, 32), pickup)).layout().pages.first()
            } }
            PagePreview(page, Modifier.padding(8.dp).width(400.dp).aspectRatio(210f / 297, true).border(1.dp, MaterialTheme.colorScheme.outlineVariant))
        }
    } }
}

@Composable
private fun PagePreview(page: Page?, modifier: Modifier) {
    val context = LocalContext.current; val painter = remember { PagePainter(context) }
    Canvas(modifier.shadow(6.dp).background(androidx.compose.ui.graphics.Color.White).semantics { contentDescription = "Como a primeira página vai ficar" }) {
        page?.let { p -> val k = size.width / p.w; drawIntoCanvas { c -> c.nativeCanvas.run { save(); scale(k, k); painter.draw(this, p.prims); restore() } } }
    }
}

private fun figure(d: Duration) = listOf("Semibreve", "Mínima", "Semínima", "Colcheia", "Semicolcheia", "Fusa", "Semifusa")[d.base.ordinal] + if (d.dots > 0) " pontuada" else ""

@Composable
private fun AddInstrument(onAdd: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }) { Icon(Icons.Add, null); Spacer(Modifier.width(8.dp)); Text("Adicionar instrumento") }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 480.dp)) {
            for (f in Family.entries) {
                Text(f.label, Modifier.padding(16.dp, 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                for (i in Instrument.all) if (i.family == f) DropdownMenuItem({ Text(i.label) }, { open = false; onAdd(i.id) })
            }
        }
    }
}

// -------------------------------------------------------------------- compasso

@Composable
fun MeasureDialog(m: EditorModel, s: Score, at: Spot, onClose: () -> Unit) {
    val i = at.measure; val ms = s.measures[i]
    fun change(f: (Measure) -> Measure) = m.edit { editMeasure(it, i, f) }
    var tempo by remember { mutableStateOf(ms.tempoText.orEmpty()) }
    var tab by remember { mutableIntStateOf(0) }
    Panel("Compasso ${i + 1}", onClose) {
        PrimaryTabRow(tab, containerColor = androidx.compose.ui.graphics.Color.Transparent) { listOf("Básico", "Repetições").forEachIndexed { n, t -> Tab(tab == n, { tab = n }, text = { Text(t) }) } }
        if (tab == 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Choice("Fórmula a partir daqui", s.times[i], TIMES, Modifier.weight(1f)) { t -> m.edit { setTime(it, i, t) } }
                Choice("Armadura (som real)", s.keys[i], KEYS, Modifier.weight(1f)) { k -> m.edit { setKey(it, i, k) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BpmField(ms.bpm, Modifier.weight(1f)) { b -> if (b != null || i > 0) m.type("bpm $i") { s -> editMeasure(s, i) { it.copy(bpm = b) } } }
                OutlinedTextField(tempo, { t -> tempo = t; m.type("andamento $i") { s -> editMeasure(s, i) { it.copy(tempoText = t.trim().ifEmpty { null }) } } }, Modifier.weight(1f), label = { Text("Andamento (texto)") }, placeholder = { Text("Allegro") }, singleLine = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Choice("Colcheias a partir daqui", ms.swing, listOf(null to if (s.swings[i]) "Com suingue, como antes" else "Iguais, como antes", true to "Com suingue", false to "Iguais"), Modifier.weight(1f)) { v -> change { it.copy(swing = v) } }
                Choice("Barra final", ms.barline, listOf(Barline.NORMAL to "Simples", Barline.DOUBLE to "Dupla", Barline.FINAL to "Final"), Modifier.weight(1f)) { v -> change { it.copy(barline = v) } }
            }
            Toggle("Letra de ensaio" + ms.rehearsal?.let { ": $it" }.orEmpty(), ms.rehearsal != null) { m.edit { toggleRehearsal(it, i) } }
            if (!s.parts[at.part].inst.drums) OutlinedButton({
                // com uma nota escolhida neste compasso, a clave entra antes dela
                val sel = s.locate().firstOrNull { (l, e) -> e.id in m.selection && l.part == at.part && l.staff == at.staff && l.measure == i }?.first
                onClose(); m.clefSpot = ClefSpot(at.part, at.staff, i, sel?.let { l -> s.voice(l).take(l.index).sumOf { it.ticks } } ?: 0)
            }, Modifier.fillMaxWidth()) { Text("Clave de ${s.parts[at.part].name}") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (ms.wide == 0) "Largura automática" else "Largura: ${ms.wide * 25}% a mais", Modifier.weight(1f))
                PaletteButton("Estreitar o compasso", enabled = ms.wide > 0, icon = Icons.Down) { change { it.copy(wide = it.wide - 1) } }
                PaletteButton("Alargar o compasso", enabled = ms.wide < 12, icon = Icons.Up) { change { it.copy(wide = it.wide + 1) } }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ m.edit { addMeasures(it, i) } }) { Text("Inserir antes") }
                OutlinedButton({ m.edit { addMeasures(it, i + 1) } }) { Text("Inserir depois") }
                OutlinedButton({ m.edit { addMeasures(it, it.measures.size, 8) } }) { Text("Mais 8 no fim") }
                OutlinedButton({ if (m.edit { deleteMeasures(it, i, i) }) onClose() }) { Text("Excluir compasso", color = MaterialTheme.colorScheme.error) }
            }
        } else {
            Toggle("Início de repetição", ms.repeatStart) { v -> change { it.copy(repeatStart = v) } }
            Toggle("Fim de repetição", ms.repeatEnd) { v -> change { it.copy(repeatEnd = v) } }
            Choice("Casa", ms.volta, listOf(null to "Nenhuma", 1 to "1ª vez", 2 to "2ª vez", 3 to "3ª vez"), Modifier.fillMaxWidth()) { v -> change { it.copy(volta = v) } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable fun Mark(label: String, on: Boolean, cp: Int? = null, f: (Measure) -> Measure) = FilterChip(on, { change(f) }, { Text(label) }, leadingIcon = cp?.let { { MusicGlyph(glyph(it), Modifier.size(24.dp), 4.5f) } })
                Mark("Segno no começo", ms.segno, 0xE047) { it.copy(segno = !it.segno) }; Mark("Coda no começo", ms.coda, 0xE048) { it.copy(coda = !it.coda) }
                Mark("Fine no fim", ms.fine) { it.copy(fine = !it.fine) }; Mark("Para a Coda no fim", ms.toCoda) { it.copy(toCoda = !it.toCoda) }
            }
            Choice("Salto no fim do compasso", ms.jump, listOf<Pair<Jump?, String>>(null to "Nenhum") + Jump.entries.map { it to it.label + if (it.segno) ", volta ao segno" else ", volta ao começo" }, Modifier.fillMaxWidth()) { j -> change { it.copy(jump = j) } }
            jumpProblem(s)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** O sinal que falta para os saltos da partitura fazerem o que dizem. */
private fun jumpProblem(s: Score): String? { val l = s.measures.mapNotNull { it.jump }
    return when {
        l.any { it.segno } && s.measures.none { it.segno } -> "Falta marcar o segno: sem ele, o D.S. volta ao começo."
        l.any { it == Jump.DC_FINE || it == Jump.DS_FINE } && s.measures.none { it.fine } -> "Falta marcar o Fine: sem ele, a música vai até o fim."
        l.any { it.coda } && (s.measures.none { it.toCoda } || s.measures.none { it.coda }) -> "Faltam o \"Para a Coda\" e a coda: sem os dois, a música segue até o fim."
        else -> null
    }
}

/** Cada tempo do compasso e o começo de cada figura, mais [tick]. */
private fun places(s: Score, m: Int, bar: Bar, tick: Int) = (bar.voices.flatMap { v -> v.runningFold(0) { t, e -> t + e.ticks } } + (0 until s.capacity(m) step s.times[m].beat) + tick).distinct().filter { it < s.capacity(m) }.sorted()
private fun beatName(s: Score, m: Int, t: Int) = (1 + t / s.times[m].beat.toDouble()).let { n -> if (n % 1 == 0.0) "${n.toInt()}" else "%.2f".format(java.util.Locale("pt", "BR"), n).trimEnd('0') }

// -------------------------------------------------------------------- cifra

/** Digita, corrige, muda de lugar ou retira uma cifra. */
@Composable
fun ChordDialog(m: EditorModel, s: Score, at: Mark.Chord, onClose: () -> Unit) {
    val bar = s.parts.getOrNull(at.part)?.staves?.getOrNull(at.staff)?.bars?.getOrNull(at.measure); if (bar == null || at.tick >= s.capacity(at.measure)) return onClose()
    val old = remember(at) { bar.chords.firstOrNull { it.tick == at.tick }?.text }
    var t by remember(at) { mutableStateOf(old.orEmpty()) }
    var tick by remember(at) { mutableIntStateOf(at.tick) }
    val good = Chords.clean(t) != null
    fun put(text: String) = m.edit { q -> setChord(if (tick != at.tick && old != null) setChord(q, at.part, at.staff, at.measure, at.tick, "") else q, at.part, at.staff, at.measure, tick, text) }
    val free = s.chordPlaces(at.part, at.staff, at.measure).filter { p -> p != tick && bar.chords.none { it.tick == p } }
    Panel("Cifra no compasso ${at.measure + 1}", onClose, "Salvar", { if (put(t)) onClose() }, true, good) {
        OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), label = { Text("Cifra") }, placeholder = { Text("F#m7, Bb/D, C7M…") }, singleLine = true, isError = t.isNotBlank() && !good,
            supportingText = { Text(if (t.isBlank() || good) "Comece com a letra de A a G. Use # para sustenido, b para bemol e / para o baixo." else "Isto não é uma cifra que o app conheça.") })
        Choice("Lugar no compasso", tick, (free + tick + at.tick).distinct().sorted().map { it to "Tempo " + beatName(s, at.measure, it) }, Modifier.fillMaxWidth()) { tick = it }
        OutlinedButton({ if (put(t)) m.chordSpot = m.score!!.nextChord(at.part, at.staff, at.measure, tick)?.let { at.copy(tick = it) } }, enabled = good) { Text("Salvar e pôr outra neste compasso") }
        if (bar.chords.isNotEmpty()) OutlinedButton({ m.copyChords(at); onClose() }) { Text("Copiar as cifras deste compasso") }
        if (old != null) OutlinedButton({ if (m.edit { setChord(it, at.part, at.staff, at.measure, at.tick, "") }) onClose() }) { Text("Retirar esta cifra", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun MoreMeasuresDialog(m: EditorModel, onClose: () -> Unit) = Panel("Quantos compassos no fim?", onClose, "Cancelar") {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { for (n in listOf(1, 4, 8, 16)) OutlinedButton({ m.addMeasures(n); onClose() }, Modifier.weight(1f)) { Text("$n") } }
}

// -------------------------------------------------------------------- clave

private val ORDINALS = listOf("1ª (de baixo)", "2ª", "3ª", "4ª", "5ª (de cima)")

/** Troca o sinal, a linha da nota de referência, a oitava e o lugar da clave. Cada mudança já aparece na partitura e pode ser desfeita. */
@Composable
fun ClefDialog(m: EditorModel, s: Score, at: ClefSpot, onClose: () -> Unit) {
    val st = s.parts.getOrNull(at.part)?.staves?.getOrNull(at.staff); if (st == null || at.measure >= s.measures.size || at.tick >= s.capacity(at.measure)) return onClose()
    val i = at.measure; val clef = st.clefAt(i, at.tick); val bar = st.bars[i]
    val own = if (at.tick > 0) bar.changes.any { it.tick == at.tick } else bar.clef != null || i == 0
    fun put(c: Clef) = m.edit { setClef(it, at.part, at.staff, i, c, at.tick) }
    val places = places(s, i, bar, at.tick).filter { t -> t == at.tick || bar.changes.none { it.tick == t } }
    fun name(t: Int) = if (t == 0) "Início do compasso" else "Antes do tempo " + beatName(s, i, t)
    Panel("Clave de ${s.parts[at.part].name}, compasso ${i + 1}", onClose) {
        ClefPreview(clef, Modifier.fillMaxWidth().height(170.dp)) { l -> if (l != clef.line) put(clef.copy(line = l)) }
        Text("A nota ${clef.sign.label} fica na linha marcada. Toque em outra linha para mudá-la.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (g in listOf(Sign.G, Sign.F, Sign.C)) FilterChip(clef.sign == g, { if (clef.sign != g) put(Clef(g)) }, { Text("Clave de ${g.label.lowercase()}") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Linha da nota ${clef.sign.label}", clef.line, (5 downTo 1).map { it to ORDINALS[it - 1] }, Modifier.weight(1f)) { put(clef.copy(line = it)) }
            Choice("Oitava", clef.octave, listOf(0 to "Como escrito", -1 to "Oitava abaixo (8)") + if (clef.sign == Sign.C) emptyList() else listOf(1 to "Oitava acima (8)"), Modifier.weight(1f)) { put(clef.copy(octave = it)) }
        }
        if (i > 0 || at.tick > 0 || !own) Choice("Lugar no compasso", at.tick, places.map { it to name(it) }, Modifier.fillMaxWidth()) { t ->
            if (t != at.tick && m.edit { q -> setClef(if (own) removeClef(q, at.part, at.staff, i, at.tick) else q, at.part, at.staff, i, clef, t) }) m.clefSpot = at.copy(tick = t)
        } else OutlinedButton({ m.clefSpot = at.copy(tick = places.firstOrNull { it > 0 } ?: 0) }, enabled = places.size > 1) { Text("Nova clave no meio deste compasso") }
        Text(if (own) "Vale daqui até a próxima clave da pauta. As notas já escritas mantêm o som e mudam de posição." else "Aqui ainda vale a clave anterior. Ao mudar algo acima, uma clave nova entra neste ponto.", style = MaterialTheme.typography.bodySmall)
        if (own && (i > 0 || at.tick > 0)) OutlinedButton({ if (m.edit { removeClef(it, at.part, at.staff, i, at.tick) }) onClose() }) { Text("Retirar esta clave", color = MaterialTheme.colorScheme.error) }
    }
}

/** Pauta com a clave e a sua nota de referência; tocar numa linha a escolhe. */
@Composable
private fun ClefPreview(clef: Clef, modifier: Modifier, onLine: (Int) -> Unit) {
    val context = LocalContext.current; val painter = remember { PagePainter(context) }; val pick by rememberUpdatedState(onLine)
    Canvas(modifier.background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(12.dp)).semantics { contentDescription = "Clave de ${clef.sign.label.lowercase()} na linha ${clef.line}" }
        .pointerInput(Unit) { detectTapGestures { p -> val k = size.height / 11f; pick((5 - ((p.y / k) - 3.5f).roundToInt()).coerceIn(1, 5)) } }) {
        val k = size.height / 11; val w = size.width / k; val y = 5f - clef.line
        drawIntoCanvas { c -> c.nativeCanvas.run {
            save(); scale(k, k); translate(0f, 3.5f)
            painter.draw(this, (0..4).map { Line(1f, it.toFloat(), w - 1, it.toFloat(), .13f) } + Glyph(Smufl.clef(clef), 2f, y))
            painter.draw(this, listOf(Line(1f, y, w - 1, y, .22f), Glyph(Smufl.HEAD_WHOLE, w / 2, y), ScoreText(clef.sign.label, w / 2 + 2.4f, y - .35f, 1.6f)), 0xFF2140C8.toInt()); restore()
        } }
    }
}

// -------------------------------------------------------------------- partes

@Composable
fun PartsDialog(m: EditorModel, s: Score, onClose: () -> Unit) {
    var removing by remember { mutableStateOf<Int?>(null) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var merge by remember { mutableStateOf(false) }      // um arraste de volume = um passo de desfazer
    fun swap(a: Int, b: Int) = m.editParts { it.copy(parts = it.parts.toMutableList().apply { add(b, removeAt(a)) }) }
    Panel("Instrumentos e volumes", onClose, scroll = false) {
        LazyColumn(Modifier.weight(1f, false)) {
            itemsIndexed(s.parts, { _, p -> p.id }) { i, p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ renaming = i }, Modifier.width(150.dp)) { Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Slider(p.volume, { v -> m.mix(i, merge) { it.copy(volume = v) }; merge = true }, Modifier.weight(1f), onValueChangeFinished = { merge = false })
                    PaletteButton("Mudo: ${p.name}", p.mute, text = "M") { m.mix(i) { it.copy(mute = !it.mute) } }
                    PaletteButton("Solo: ${p.name}", p.solo, text = "S") { m.mix(i) { it.copy(solo = !it.solo) } }
                    PaletteButton("Mover ${p.name} para cima", enabled = i > 0, icon = Icons.Up) { swap(i, i - 1) }
                    PaletteButton("Mover ${p.name} para baixo", enabled = i < s.parts.size - 1, icon = Icons.Down) { swap(i, i + 1) }
                    PaletteButton("Excluir ${p.name}", enabled = s.parts.size > 1, icon = Icons.Delete) { removing = i }
                }
            }
        }
        AddInstrument { id -> m.editParts { addPart(it, id) } }
    }
    removing?.let { i -> Panel("Excluir ${s.parts[i].name}?", { removing = null }, "Excluir", { m.editParts { it.copy(parts = it.parts.filterIndexed { k, _ -> k != i }) }; removing = null }, true) { Text("A música desta parte sai da partitura. Dá para desfazer enquanto a partitura estiver aberta.") } }
    renaming?.let { i -> TextPrompt("Nome da parte", s.parts[i].name, s.parts[i].inst.label, { renaming = null }) { n -> if (n.isNotBlank()) m.edit { it.copy(parts = it.parts.mapIndexed { k, p -> if (k == i) p.copy(name = n.trim()) else p }) }; renaming = null } }
}

@Composable
fun PropertiesDialog(m: EditorModel, s: Score, onClose: () -> Unit) {
    var t by remember { mutableStateOf(s.title) }; var c by remember { mutableStateOf(s.composer) }
    var land by remember { mutableStateOf(s.landscape) }; var courtesy by remember { mutableStateOf(s.courtesy) }; var size by remember { mutableFloatStateOf(s.spaceMm) }
    Panel("Partitura", onClose, "Salvar", { m.edit { it.copy(title = t.trim(), composer = c.trim(), landscape = land, spaceMm = size, courtesy = courtesy) }; onClose() }, true) {
        OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
        OutlinedTextField(c, { c = it }, Modifier.fillMaxWidth(), label = { Text("Compositor") }, singleLine = true)
        Toggle("Página A4 deitada", land) { land = it }
        Toggle("Acidentes de precaução entre parênteses", courtesy) { courtesy = it }
        Choice("Tamanho da pauta", size, listOf(1.1f to "Muito pequena (orquestra)", 1.35f to "Pequena", 1.6f to "Média", 1.75f to "Normal", 2.1f to "Grande"), Modifier.fillMaxWidth()) { size = it }
    }
}

private val INTERVALS = listOf("", "2ª menor", "2ª maior", "3ª menor", "3ª maior", "4ª justa", "trítono", "5ª justa", "6ª menor", "6ª maior", "7ª menor", "7ª maior", "oitava")

@Composable
fun TransposeDialog(m: EditorModel, s: Score, onClose: () -> Unit) {
    var n by remember { mutableIntStateOf(0) }
    fun name(i: Int) = if (i == 0) "Sem mudança" else "${INTERVALS[abs(i)]} ${if (i > 0) "acima" else "abaixo"} (${abs(i)} ${if (abs(i) == 1) "semitom" else "semitons"})".replaceFirstChar { it.uppercaseChar() }
    fun key(i: Int) = KEYS.first { it.first == m.edits.transposeAll(s.copy(parts = emptyList()), i).keys[0] }.second
    Panel("Transpor a partitura", onClose, "Transpor", { if (m.edit { transposeAll(it, n) }) onClose() }, true, n != 0) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PaletteButton("Descer um semitom", enabled = n > -12, icon = Icons.Down) { n-- }
            Text(name(n), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            PaletteButton("Subir um semitom", enabled = n < 12, icon = Icons.Up) { n++ }
        }
        Text("Tom no começo: ${key(0)}." + if (n == 0) "" else " Passa a ${key(n)}.")
        Text("Muda as notas, as armaduras e as cifras de todas as partes, menos a percussão. Dá para desfazer.", style = MaterialTheme.typography.bodySmall)
    }
}

// -------------------------------------------------------------------- correção do reconhecimento

/** Mostra a última escrita: a pessoa toca no que saiu errado e diz o que era. */
@Composable
fun FixDialog(m: EditorModel, l: EditorModel.LastInk, onClose: () -> Unit) {
    var picked by remember(l) { mutableStateOf(if (l.rejected.isNotEmpty()) l.rejected.toSet() else if (l.groups.size == 1) l.strokes.indices.toSet() else emptySet()) }
    var single by remember { mutableStateOf(false) }
    var what by remember(l) { mutableStateOf<Reading?>(null) }
    var dots by remember(l) { mutableIntStateOf(0) }
    var chord by remember(l) { mutableStateOf("") }
    val good = Chords.clean(chord)
    val w = what; val ready = picked.isNotEmpty() && w != null && (w.kind != "Cifra" || good != null)
    Panel("O que você escreveu?", onClose, "Corrigir", { m.fix(picked, w!!, if (w.base == null) 0 else dots, good.takeIf { w.kind == "Cifra" }); onClose() }, true, ready, wide = true) {
        if (l.strokes.size > 1) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text("Toque no que saiu errado. O que estiver em azul será corrigido.", Modifier.weight(1f))
            FilterChip(single, { single = !single }, { Text("Escolher traço por traço") })
        }
        OnPaper { InkPreview(l, picked, Modifier.fillMaxWidth().height(200.dp)) { i ->
            val g = if (single) setOf(i) else l.groups.firstOrNull { i in it }?.toSet() ?: setOf(i)
            picked = if (i in picked) picked - g else picked + g
        } }
        for ((section, options) in Reading.all.groupBy { it.section }) {
            Text(section, style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (r in options) FilterChip(what === r, { what = r }, { Text(r.label) }, leadingIcon = if (r.cp == 0) null else { { MusicGlyph(glyph(r.cp), Modifier.size(28.dp), 4.5f) } })
                if (section == "Cifra") OutlinedTextField(chord, { chord = it; what = options[0] }, Modifier.width(260.dp), placeholder = { Text("F#m7, Bb/D, C7M…") }, singleLine = true, isError = chord.isNotBlank() && good == null)
            }
            if (section == "Pausas") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (d in 0..2) FilterChip(dots == d, { dots = d }, { Text(listOf("Sem ponto", "Um ponto", "Dois pontos")[d]) }, enabled = w?.base != null) }
        }
        Text("O desenho e o que ele era ficam guardados em Treinar com minha letra, só neste tablet.", style = MaterialTheme.typography.bodySmall)
    }
}

/** A tinta sobre a pauta em que foi escrita; o toque escolhe o traço mais perto. */
@Composable
private fun InkPreview(l: EditorModel.LastInk, picked: Set<Int>, modifier: Modifier, onPick: (Int) -> Unit) {
    val ink = l.strokes.map { it.stroke }; val top = l.top(ink.indices.toList()); val pick by rememberUpdatedState(onPick)
    val x0 = ink.minOf { it.x0 } - 2; val x1 = ink.maxOf { it.x1 } + 2; val y0 = minOf(top, ink.minOf { it.y0 }) - 1; val y1 = maxOf(top + 4, ink.maxOf { it.y1 }) + 1
    fun scale(w: Float, h: Float) = minOf(w / (x1 - x0), h / (y1 - y0))
    val on = MaterialTheme.colorScheme.primary; val off = MaterialTheme.colorScheme.onSurface; val line = MaterialTheme.colorScheme.outline
    Canvas(modifier.background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).semantics { contentDescription = "Seus traços" }
        .pointerInput(l) { detectTapGestures { p -> val k = scale(size.width.toFloat(), size.height.toFloat()); val x = (p.x - size.width / 2) / k + (x0 + x1) / 2; val y = (p.y - size.height / 2) / k + (y0 + y1) / 2
            ink.indices.minByOrNull { i -> ink[i].xs.indices.minOf { j -> kotlin.math.hypot(ink[i].xs[j] - x, ink[i].ys[j] - y) } }?.let { pick(it) } } }) {
        val k = scale(size.width, size.height); fun at(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(size.width / 2 + (x - (x0 + x1) / 2) * k, size.height / 2 + (y - (y0 + y1) / 2) * k)
        for (i in 0..4) at(0f, top + i).y.let { drawLine(line, androidx.compose.ui.geometry.Offset(12.dp.toPx(), it), androidx.compose.ui.geometry.Offset(size.width - 12.dp.toPx(), it), 1.dp.toPx()) }
        ink.forEachIndexed { i, s -> val p = androidx.compose.ui.graphics.Path(); s.xs.indices.forEach { j -> at(s.xs[j], s.ys[j]).let { if (j == 0) p.moveTo(it.x, it.y) else p.lineTo(it.x, it.y) } }
            if (s.xs.size == 1) at(s.xs[0], s.ys[0]).let { p.lineTo(it.x + 1, it.y) }
            drawPath(p, if (i in picked) on else off, style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)) }
    }
}

// -------------------------------------------------------------------- compartilhar, exportar e versões

@Composable
fun ExportDialog(m: EditorModel, s: Score, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf<Export?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@rememberLauncherForActivityResult
        val k = kind ?: return@rememberLauncherForActivityResult
        progress = 0f; error = null
        scope.launch {
            try { withContext(Dispatchers.Default) { export(context, uri, k, s, m.only, m.newId, m.chordSound) { progress = it } }; m.messages.trySend("Arquivo exportado"); onClose() }
            catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = "Não foi possível exportar: ${e.message}" }
            progress = null
        }
    }
    fun share(k: Export) { progress = 0f; error = null; scope.launch {
        try { val f = withContext(Dispatchers.Default) { prepare(context, listOf(fileName(s, k, m.only) to { o -> write(context, o, k, s, m.only, m.newId, m.chordSound) { progress = it } })) }; send(context, f, k.mime); onClose() }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = "Não foi possível compartilhar: ${e.message}" }
        progress = null
    } }
    val part = m.only?.let { s.parts.getOrNull(it)?.name }
    Panel("Compartilhar ou exportar", { if (progress == null) onClose() }, enabled = progress == null) {
        for (k in Export.entries) if (k != Export.PARTS || s.parts.size > 1) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { Text(k.label + if (part != null && k == Export.PDF) " (só $part)" else "", Modifier.weight(1f))
            if (k == Export.PDF) Button({ share(k) }, enabled = progress == null) { Text("Compartilhar") } else FilledTonalButton({ share(k) }, enabled = progress == null) { Text("Compartilhar") }
            OutlinedButton({
            kind = k
            save.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType(k.mime).putExtra(android.content.Intent.EXTRA_TITLE, fileName(s, k, m.only)))
        }, enabled = progress == null) { Text("Salvar") } }
        if (s.parts.size > 1) Text("Compartilhar abre a lista do Android, com WhatsApp, e-mail e outros. Para o PDF de uma parte só, escolha a parte no alto da tela antes.", style = MaterialTheme.typography.bodySmall)
        progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun VersionsDialog(m: EditorModel, library: Library, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<Version>?>(null) }
    var naming by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { list = m.versions() }
    val f = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Panel("Versões", onClose, scroll = false) {
        FilledTonalButton({ naming = true }) { Text("Salvar versão atual") }
        if (list?.isEmpty() == true) Text("Nenhuma versão guardada. Uma versão é uma cópia da partitura à qual você pode voltar.")
        LazyColumn(Modifier.weight(1f, false)) { items(list.orEmpty(), { it.file.name }) { v ->
            ListItem({ Text(v.name) }, supportingContent = { Text(f.format(Date(v.time))) }, trailingContent = { TextButton({
                scope.launch { try { val s = withContext(Dispatchers.IO) { library.loadVersion(v) }; m.restore(s); m.messages.trySend("Versão \"${v.name}\" aberta. Desfazer volta à anterior."); onClose() } catch (e: Exception) { m.messages.trySend(e.message ?: "Versão ilegível") } }
            }) { Text("Abrir") } })
        } }
    }
    if (naming) TextPrompt("Nome da versão", "", "Antes da revisão", { naming = false }) { n -> naming = false; scope.launch { try { m.saveVersion(n); list = m.versions() } catch (e: java.io.IOException) { m.messages.trySend("Falha ao salvar a versão: ${e.message}") } } }
}
