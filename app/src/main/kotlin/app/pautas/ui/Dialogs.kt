package app.pautas.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.Version
import app.pautas.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

@Composable
private fun Panel(title: String, onClose: () -> Unit, confirm: String = "Fechar", onConfirm: () -> Unit = onClose, dismiss: Boolean = false, enabled: Boolean = true, scroll: Boolean = true, body: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onClose, { Button(onConfirm, enabled = enabled) { Text(confirm) } }, Modifier.widthIn(max = 640.dp),
    dismissButton = if (dismiss) ({ TextButton(onClose) { Text("Cancelar") } }) else null, title = { Text(title) },
    text = { Column(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier, verticalArrangement = Arrangement.spacedBy(12.dp), content = body) },
    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
)

@Composable
fun TextPrompt(title: String, value: String, hint: String, onClose: () -> Unit, onOk: (String) -> Unit) {
    var t by remember { mutableStateOf(value) }
    Panel(title, onClose, "Salvar", { onOk(t) }, true) { OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), placeholder = { Text(hint) }, singleLine = true) }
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
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(on, onChange) }

private val KEYS = (-7..7).map { k ->
    val major = listOf("Dó♭", "Sol♭", "Ré♭", "Lá♭", "Mi♭", "Si♭", "Fá", "Dó", "Sol", "Ré", "Lá", "Mi", "Si", "Fá♯", "Dó♯")[k + 7]
    val minor = listOf("Lá♭", "Mi♭", "Si♭", "Fá", "Dó", "Sol", "Ré", "Lá", "Mi", "Si", "Fá♯", "Dó♯", "Sol♯", "Ré♯", "Lá♯")[k + 7]
    k to "$major maior / $minor menor" + if (k == 0) "" else " (${abs(k)}${if (k > 0) "♯" else "♭"})"
}
private val TIMES = listOf(TimeSig(4, 4), TimeSig(4, 4, true), TimeSig(2, 2, true), TimeSig(2, 4), TimeSig(3, 4), TimeSig(5, 4), TimeSig(6, 4), TimeSig(7, 4), TimeSig(3, 2), TimeSig(4, 2),
    TimeSig(3, 8), TimeSig(5, 8), TimeSig(6, 8), TimeSig(7, 8), TimeSig(9, 8), TimeSig(12, 8)).map { it to "${it.beats}/${it.unit}" + if (!it.symbol) "" else if (it.unit == 4) " (C)" else " (C cortado)" }
private val CLEFS = listOf(Clef.TREBLE to "Sol", Clef.BASS to "Fá", Clef.ALTO to "Dó na 3ª linha", Clef.TENOR to "Dó na 4ª linha", Clef.TREBLE_8VB to "Sol, oitava abaixo")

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
        onCreate(Edits { ++n }.newScore(title.trim().ifEmpty { "Sem título" }, composer.trim(), insts.toList(), time, key, bpm ?: 100.0, bars, pickup))
    }, true, insts.isNotEmpty()) {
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
    Panel("Compasso ${i + 1}", onClose) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Fórmula a partir daqui", s.times[i], TIMES, Modifier.weight(1f)) { t -> m.edit { setTime(it, i, t) } }
            Choice("Armadura (som real)", s.keys[i], KEYS, Modifier.weight(1f)) { k -> m.edit { setKey(it, i, k) } }
        }
        if (!s.parts[at.part].inst.drums) Choice("Clave de ${s.parts[at.part].name}", s.parts[at.part].staves[at.staff].clefs[i], CLEFS, Modifier.fillMaxWidth()) { c -> m.edit { setClef(it, at.part, at.staff, i, c) } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BpmField(ms.bpm, Modifier.weight(1f)) { b -> if (b != null || i > 0) change { it.copy(bpm = b) } }
            OutlinedTextField(tempo, { t -> tempo = t; change { it.copy(tempoText = t.trim().ifEmpty { null }) } }, Modifier.weight(1f), label = { Text("Andamento (texto)") }, placeholder = { Text("Allegro") }, singleLine = true)
        }
        Toggle("Início de repetição", ms.repeatStart) { v -> change { it.copy(repeatStart = v) } }
        Toggle("Fim de repetição", ms.repeatEnd) { v -> change { it.copy(repeatEnd = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Casa", ms.volta, listOf(null to "Nenhuma", 1 to "1ª vez", 2 to "2ª vez", 3 to "3ª vez"), Modifier.weight(1f)) { v -> change { it.copy(volta = v) } }
            Choice("Barra final", ms.barline, listOf(Barline.NORMAL to "Simples", Barline.DOUBLE to "Dupla", Barline.FINAL to "Final"), Modifier.weight(1f)) { v -> change { it.copy(barline = v) } }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ m.edit { addMeasures(it, i) } }) { Text("Inserir antes") }
            OutlinedButton({ m.edit { addMeasures(it, i + 1) } }) { Text("Inserir depois") }
            OutlinedButton({ m.edit { addMeasures(it, it.measures.size, 8) } }) { Text("Mais 8 no fim") }
            OutlinedButton({ if (m.edit { deleteMeasures(it, i, i) }) onClose() }) { Text("Excluir compasso", color = MaterialTheme.colorScheme.error) }
        }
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
    var land by remember { mutableStateOf(s.landscape) }; var size by remember { mutableFloatStateOf(s.spaceMm) }
    Panel("Partitura", onClose, "Salvar", { m.edit { it.copy(title = t.trim(), composer = c.trim(), landscape = land, spaceMm = size) }; onClose() }, true) {
        OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
        OutlinedTextField(c, { c = it }, Modifier.fillMaxWidth(), label = { Text("Compositor") }, singleLine = true)
        Toggle("Página A4 deitada", land) { land = it }
        Choice("Tamanho da pauta", size, listOf(1.1f to "Muito pequena (orquestra)", 1.35f to "Pequena", 1.6f to "Média", 1.75f to "Normal", 2.1f to "Grande"), Modifier.fillMaxWidth()) { size = it }
    }
}

// -------------------------------------------------------------------- exportar e versões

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
            try { withContext(Dispatchers.Default) { export(context, uri, k, s, m.only, m.newId) { progress = it } }; m.messages.trySend("Arquivo exportado"); onClose() }
            catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; error = "Não foi possível exportar: ${e.message}" }
            progress = null
        }
    }
    val part = m.only?.let { s.parts.getOrNull(it)?.name }
    Panel("Exportar", { if (progress == null) onClose() }, enabled = progress == null) {
        for (k in Export.entries) OutlinedButton({
            kind = k
            val name = (s.title.ifBlank { "Partitura" } + if (part != null && k == Export.PDF) " - $part" else "").replace(Regex("[\\\\/:*?\"<>|]"), "_")
            save.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType(k.mime).putExtra(android.content.Intent.EXTRA_TITLE, "$name.${k.ext}"))
        }, Modifier.fillMaxWidth(), enabled = progress == null) { Text(k.label + if (part != null && k == Export.PDF) " (só $part)" else "") }
        if (s.parts.size > 1) Text("Para o PDF de uma parte, escolha a parte no alto da tela antes de exportar.", style = MaterialTheme.typography.bodySmall)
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
