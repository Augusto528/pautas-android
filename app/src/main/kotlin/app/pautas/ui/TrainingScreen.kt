package app.pautas.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.pautas.core.recognition.*
import app.pautas.core.recognition.Stroke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.min

/** Área à parte do editor: coleta a escrita de quem usa o app e ajusta o reconhecimento a ela. Nada sai do aparelho sem exportar. */
@Composable
fun TrainingScreen(store: HandStore, onBack: () -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    var samples by remember { mutableStateOf<List<Sample>?>(null) }
    var adjusted by remember { mutableStateOf(false) }
    var at by rememberSaveable { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf(false) }

    /** Trabalho em disco seguido da releitura; falha vira mensagem e não perde o que está na tela. */
    fun work(then: () -> Unit = {}, block: () -> Unit) { scope.launch {
        try { withContext(Dispatchers.IO) { block(); store.samples() to store.adjusted }.let { (s, a) -> samples = s; adjusted = a }; then() }
        catch (e: Exception) { if (e is CancellationException) throw e; notice = e.message ?: "Algo deu errado" }
    } }
    LaunchedEffect(Unit) { work {} }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) work({ notice = "Amostras exportadas." }) {
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("O destino não aceita gravação")).use { it.write(Samples.encode(store.samples()).toByteArray()) }
    } }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { var n = 0; work({ notice = if (n == 0) "Todas as amostras desse arquivo já estavam aqui." else (if (n == 1) "Uma amostra nova entrou." else "$n amostras novas entraram.") + " Toque em Ajustar o reconhecimento para o app usá-las." }) {
        val text = (context.contentResolver.openInputStream(uri) ?: throw IOException("Não foi possível ler o arquivo")).use { it.readBytes().decodeToString() }
        n = store.merge(try { Samples.decode(text) } catch (e: IllegalArgumentException) { throw IOException("Este não é um arquivo de amostras do Pautas", e) })
    } } }

    val all = Exercise.all; val count = remember(samples) { samples.orEmpty().groupingBy { it.exercicio }.eachCount() }
    val useful = remember(samples) { samples.orEmpty().count { it.simbolo in SymbolNet.CLASSES || it.simbolo == null && it.esperado.isNotEmpty() } }
    val chords = remember(samples) { samples.orEmpty().count { it.exercicio == "cifra" } }; val ready = useful >= MIN || chords >= MIN_CHORDS

    fun adjust() { scope.launch {
        progress = 0f
        try {
            val done = withContext(Dispatchers.Default) { val l = store.samples()
                val signs = if (useful >= MIN) Trainer(l).fit { progress = it } else null; val letters = if (chords >= MIN_CHORDS) Trainer.chords(l) else null
                store.reset(); if (signs?.better == true) store.adopt(signs); if (letters?.better == true) store.adoptChords(letters)
                listOfNotNull(signs?.let { "Figuras e sinais" to it }, letters?.let { "Cifras" to it }) }
            adjusted = done.any { it.second.better }
            notice = done.joinToString("\n\n") { (what, f) -> if (f.better) "$what: o app agora lê melhor a sua letra. Em amostras que ficaram fora do ajuste, passou de ${f.before} para ${f.after} certas em ${f.total}."
                else "$what: o reconhecimento original já lê a sua letra tão bem quanto o ajustado (${f.before} certas em ${f.total}), então ele foi mantido." }.ifEmpty { "As cifras guardadas ainda não bastam para um ajuste." } +
                if (adjusted) "\n\nVale a partir da próxima partitura que você abrir." else ""
        } catch (e: Exception) { if (e is CancellationException) throw e; notice = e.message ?: "Algo deu errado" }
        progress = null
    } }

    val current = all.firstOrNull { it.id == at }
    if (current != null) {
        Practice(current, count[current.id] ?: 0, all.indexOf(current) + 1, all.size, { at = null }, { at = all.getOrNull(all.indexOf(current) + 1)?.id }, { work { store.remove(current.id) } }) { ink ->
            work({ at = all.getOrNull(all.indexOf(current) + 1)?.id }) { store.add(ink.map { Samples.of(current, it, LocalDate.now().toString()) }) }
        }
    } else {
        BackHandler(enabled = progress == null, onBack = onBack)
        Scaffold { pad -> Column(Modifier.padding(pad).padding(horizontal = 32.dp)) {
            Row(Modifier.padding(top = 28.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                PaletteButton("Voltar", enabled = progress == null, icon = Icons.Back, onClick = onBack)
                Text("Treinar com minha letra", style = MaterialTheme.typography.headlineMedium)
            }
            Text("Copie cada figura do seu jeito de escrever. Depois o app se ajusta à sua letra. O que você corrige no editor com \"Reconheci errado\" também entra aqui. As amostras ficam só neste tablet, a menos que você as exporte.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                val total = samples?.size ?: 0; val idle = progress == null
                Button({ at = (all.firstOrNull { it.id !in count } ?: all.minBy { count.getValue(it.id) }).id }, enabled = samples != null && idle) { Text(if (total == 0) "Começar" else "Continuar") }
                FilledTonalButton(::adjust, enabled = ready && idle) { Text("Ajustar o reconhecimento") }
                OutlinedButton({ save.launch("pautas-amostras.json") }, enabled = total > 0 && idle) { Text("Exportar amostras") }
                OutlinedButton({ pick.launch(arrayOf("*/*")) }, enabled = samples != null && idle) { Text("Ler amostras de um arquivo") }
                if (adjusted) TextButton({ work({ notice = "O app voltou ao reconhecimento original. Suas amostras continuam guardadas." }) { store.reset() } }, enabled = idle) { Text("Voltar ao original") }
                if (total > 0) TextButton({ clearing = true }, enabled = idle) { Text("Apagar tudo", color = MaterialTheme.colorScheme.error) }
            }
            progress?.let { p -> LinearProgressIndicator({ p }, Modifier.fillMaxWidth()) }
            Text(when { progress != null -> "Ajustando à sua letra..."; adjusted -> "Ajuste à sua letra em uso."; !ready -> "Escreva pelo menos $MIN amostras ($useful até agora) ou corrija $MIN_CHORDS cifras no editor ($chords até agora) para poder ajustar."; else -> "Reconhecimento original em uso." },
                Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            LazyVerticalGrid(GridCells.Adaptive(220.dp), contentPadding = PaddingValues(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((section, l) in all.groupBy { it.section }) {
                    item(span = { GridItemSpan(maxLineSpan) }) { Text(section, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium) }
                    items(l, { it.id }) { e -> Card(Modifier.clickable(enabled = progress == null) { at = e.id }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        ModelPreview(e, Modifier.fillMaxWidth().height(84.dp).background(Color.White))
                        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                            Text(e.title); val n = count[e.id] ?: 0
                            Text(if (n == 0) "Nenhuma amostra" else if (n == 1) "1 amostra" else "$n amostras", style = MaterialTheme.typography.bodySmall, color = if (n == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                        }
                    } }
                }
            }
        } }
    }
    if (clearing) AlertDialog({ clearing = false }, { TextButton({ clearing = false; work { store.clear() } }) { Text("Apagar", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton({ clearing = false }) { Text("Cancelar") } },
        title = { Text("Apagar todas as amostras?") }, text = { Text("O ajuste à sua letra também será desfeito. Exporte antes se quiser guardar uma cópia.") })
    notice?.let { AlertDialog({ notice = null }, { Button({ notice = null }) { Text("Entendi") } }, text = { Text(it) }) }
}

private const val MIN = 40
private const val MIN_CHORDS = 8

/** O modelo do exercício gravado numa pauta. */
@Composable
private fun ModelPreview(e: Exercise, modifier: Modifier) {
    val context = LocalContext.current; val painter = remember { PagePainter(context) }; val model = remember(e.id) { e.model() }
    androidx.compose.foundation.Canvas(modifier) { drawIntoCanvas { c -> c.nativeCanvas.run {
        val k = size.height / 13; val w = size.width / k
        save(); scale(k, k); translate(0f, 4.5f)
        painter.draw(this, (0..4).map { app.pautas.core.layout.Line(1.6f, it.toFloat(), w - 1.6f, it.toFloat(), .11f) }, 0xFFB4BDCD.toInt())
        translate(w / 2 - if (e.expected.size > 1) 6.5f else 1.2f, 0f); painter.draw(this, model); restore()
    } } }
}

@Composable
private fun Practice(e: Exercise, saved: Int, number: Int, total: Int, back: () -> Unit, skip: () -> Unit, forget: () -> Unit, done: (List<List<Stroke>>) -> Unit) {
    val ink = remember(e.id) { mutableStateListOf<Stroke>() }
    var columns by remember { mutableStateOf<(List<Stroke>) -> List<List<Stroke>>>({ emptyList() }) }
    BackHandler(onBack = back)
    Scaffold { pad -> Column(Modifier.padding(pad).fillMaxSize()) {
        Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            PaletteButton("Voltar à lista", icon = Icons.Back, onClick = back)
            Column(Modifier.weight(1f)) {
                Text(e.title, style = MaterialTheme.typography.headlineSmall)
                Text("$number de $total. Copie o modelo, uma vez em cada espaço." + if (saved > 0) " Você já guardou $saved." else "", style = MaterialTheme.typography.bodySmall)
            }
            if (saved > 0) TextButton(forget) { Text("Apagar as guardadas") }
            PaletteButton("Desfazer traço", enabled = ink.isNotEmpty(), icon = Icons.Undo) { ink.removeAt(ink.lastIndex) }
            PaletteButton("Limpar", enabled = ink.isNotEmpty(), icon = Icons.Delete) { ink.clear() }
            OutlinedButton(skip) { Text("Pular") }
            Button({ done(columns(ink.toList())) }, enabled = ink.isNotEmpty()) { Text("Guardar e seguir") }
        }
        // a lista é lida aqui para que mudanças redesenhem a folha
        val shown = ink.toList()
        AndroidView({ TrainingPad(it) }, Modifier.fillMaxSize(), update = { v -> v.show(e, shown) { ink += it }; columns = v::columns })
    } }
}

/**
 * Pauta com o modelo à esquerda e espaços para copiá-lo.
 * shortcut: desenha direto no Canvas, com mais atraso que a tinta do editor; usar InProgressStrokesView se incomodar.
 */
@SuppressLint("ViewConstructor")
class TrainingPad(context: Context) : View(context) {
    private val painter = PagePainter(context); private val density = resources.displayMetrics.density
    private var exercise: Exercise? = null; private var model = emptyList<app.pautas.core.layout.Prim>()
    private var ink = emptyList<Stroke>(); private var onStroke: (Stroke) -> Unit = {}
    private val xs = ArrayList<Float>(); private val ys = ArrayList<Float>(); private var pen = -1; private var stylus = false
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    private val wide get() = exercise!!.expected.size > 1
    private val column get() = if (wide) 18f else 11f
    private val copies get() = if (wide) 3 else 4
    /** Perto do tamanho em que se escreve numa página inteira do editor. */
    private val scale get() = min(14f * density, width / ((copies + 1) * column))
    private val left get() = (width / scale - (copies + 1) * column) / 2
    private val top get() = height / scale / 2 - 3

    init { setBackgroundColor(0xFFFFFFFF.toInt()); contentDescription = "Folha de treino" }

    fun show(e: Exercise, strokes: List<Stroke>, add: (Stroke) -> Unit) { if (exercise !== e) { exercise = e; model = e.model() }; ink = strokes; onStroke = add; invalidate() }

    /** Traços de cada espaço, com x a partir da borda dele. O que cai sobre o modelo conta no primeiro. */
    fun columns(l: List<Stroke>): List<List<Stroke>> = l.groupBy { (((it.x0 + it.x1) / 2 / column).toInt()).coerceIn(1, copies) }.toSortedMap()
        .map { (c, g) -> g.map { s -> Stroke(FloatArray(s.xs.size) { s.xs[it] - c * column }, s.ys) } }

    override fun onDraw(c: Canvas) {
        if (exercise == null) return
        c.save(); c.scale(scale, scale); c.translate(left, top)
        line.color = 0xFF8A93A8.toInt(); line.strokeWidth = .1f; for (i in 0..4) c.drawLine(0f, i.toFloat(), (copies + 1) * column, i.toFloat(), line)
        line.color = 0xFFCBD3E0.toInt(); for (i in 1..copies) c.drawLine(i * column, -5f, i * column, 9f, line)
        c.save(); c.translate(2.5f, 0f); painter.draw(c, model); c.restore()
        line.color = 0xFF10131F.toInt(); line.strokeWidth = 2.2f * density / scale
        for (s in ink) trace(c, s.xs::get, s.ys::get, s.xs.size)
        if (pen >= 0) trace(c, xs::get, ys::get, xs.size)
        c.restore()
    }

    private fun trace(c: Canvas, x: (Int) -> Float, y: (Int) -> Float, n: Int) {
        path.rewind(); path.moveTo(x(0), y(0)); if (n == 1) path.lineTo(x(0) + .01f, y(0))
        for (i in 1 until n) path.lineTo(x(i), y(i))
        c.drawPath(path, line)
    }

    private fun add(px: Float, py: Float) { val x = px / scale - left; val y = py / scale - top; if (xs.isEmpty() || abs(x - xs.last()) + abs(y - ys.last()) > .03f) { xs += x; ys += y } }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val isPen = e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS
                // depois da primeira caneta, dedos e palma não escrevem mais; a caneta toma o lugar de um dedo já encostado
                if (exercise != null && (isPen || !stylus && pen < 0)) { stylus = stylus || isPen; pen = e.getPointerId(i); xs.clear(); ys.clear(); requestUnbufferedDispatch(e); add(e.getX(i), e.getY(i)) }
            }
            MotionEvent.ACTION_MOVE -> e.findPointerIndex(pen).takeIf { pen >= 0 && it >= 0 }?.let { p -> for (h in 0 until e.historySize) add(e.getHistoricalX(p, h), e.getHistoricalY(p, h)); add(e.getX(p), e.getY(p)) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(i) == pen) {
                add(e.getX(i), e.getY(i)); pen = -1
                if (e.flags and MotionEvent.FLAG_CANCELED == 0) onStroke(Stroke(xs.toFloatArray(), ys.toFloatArray()))
            }
            MotionEvent.ACTION_CANCEL -> pen = -1
        }
        invalidate(); return true
    }
}
