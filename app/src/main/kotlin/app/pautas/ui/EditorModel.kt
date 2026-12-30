package app.pautas.ui

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pautas.audio.Player
import app.pautas.core.edit.Clip
import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.layout.Engraver
import app.pautas.core.layout.Layout
import app.pautas.core.model.*
import app.pautas.core.recognition.Fix
import app.pautas.core.recognition.HandStore
import app.pautas.core.recognition.InkInterpreter
import app.pautas.core.recognition.Reading
import app.pautas.core.recognition.Samples
import app.pautas.core.recognition.Stroke
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Tool(val label: String) { PEN("Escrever"), INSERT("Inserir notas"), SELECT("Selecionar"), ERASER("Borracha"), ANNOTATE("Anotar à mão") }

/** Partitura e gravação correspondente: a tela e o reconhecimento sempre usam o par. */
class Doc(val score: Score, val layout: Layout, val only: Int?)

data class Spot(val part: Int, val staff: Int, val measure: Int)

/** Clave em edição: a que vale na pauta a partir de [tick] no compasso [measure]. */
data class ClefSpot(val part: Int, val staff: Int, val measure: Int, val tick: Int)

/** Traço em coordenadas da página [page]. */
class PageStroke(val page: Int, val stroke: Stroke)

/** Copiado entre partituras enquanto o app está aberto; o segundo valor diz se as alturas estão em som real. */
private var clipboard: Pair<Clip, Boolean>? = null

/** Estado e ações do editor de uma partitura. Tudo aqui roda na linha principal; trabalho pesado vai para Default/IO. */
class EditorModel(context: Context, private val library: Library, val id: String) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ids = AtomicLong()
    val newId: () -> Long = { ids.incrementAndGet() }
    val edits = Edits(newId)

    var score by mutableStateOf<Score?>(null); private set
    var doc by mutableStateOf<Doc?>(null); private set
    var failed by mutableStateOf<String?>(null); private set
    var selection by mutableStateOf(emptySet<Long>())
    var spot by mutableStateOf<Spot?>(null)
    var tool by mutableStateOf(Tool.PEN)
    var fingerWrites by mutableStateOf(false)
    var base by mutableStateOf(Base.QUARTER)
    var dotted by mutableStateOf(false)
    var restMode by mutableStateOf(false)
    var graceMode by mutableStateOf(false)
    var alter by mutableStateOf<Int?>(null)
    var voice by mutableStateOf(0)
    var pen by mutableStateOf(Pen.BLUE)
    /** Modo de leitura: só a folha, sem barras, virando com um toque ou com o pedal. */
    var reading by mutableStateOf(false); private set
    /** Vezes em que se pediu para ver os botões da leitura. */
    var peeks by mutableIntStateOf(0)
    fun read(on: Boolean) { clearInk(); selection = emptySet(); spot = null; reading = on }
    var only by mutableStateOf<Int?>(null); private set
    val messages = Channel<String>(Channel.CONFLATED)

    private val undoStack = ArrayDeque<Score>(); private val redoStack = ArrayDeque<Score>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set

    private val layouts = Channel<Score>(Channel.CONFLATED)
    private var saveJob: Job? = null
    private var dirty = false

    // reprodução
    private val player = Player(context.applicationContext) { scope.launch { playing = false } }
    var playing by mutableStateOf(false); private set
    var speed by mutableStateOf(1.0); private set
    var metronome by mutableStateOf(false); private set
    var countIn by mutableStateOf(false)
    var chordSound by mutableStateOf(true); private set
    var loop by mutableStateOf(false); private set

    fun close() { player.pause(); flush(); scope.cancel(); saver.launch { library.closed(id) } }

    // ---- edição ----

    /** Aplica [f]; recusas viram mensagem. [merge] junta ao passo de desfazer anterior. */
    fun edit(merge: Boolean = false, f: Edits.(Score) -> Score): Boolean {
        typed = null
        val old = score ?: return false
        val new = try { edits.f(old) } catch (e: EditException) { messages.trySend(e.message!!); return false }
        if (new === old) return true
        if (!merge) { undoStack.addLast(old); if (undoStack.size > 300) undoStack.removeFirst() }
        redoStack.clear(); set(new)
        return true
    }

    private var typed: String? = null
    /** Edição de um campo de texto, a cada letra: tudo o que se digita de seguida no [field] é um passo só de desfazer. */
    fun type(field: String, f: Edits.(Score) -> Score) { val go = typed == field; if (edit(go, f)) typed = field }

    private fun set(s: Score) {
        typed = null; score = s; layouts.trySend(s)
        canUndo = undoStack.isNotEmpty(); canRedo = redoStack.isNotEmpty()
        if (selection.isNotEmpty()) { val live = s.locate().map { it.second.id }.toHashSet(); selection = selection.filterTo(HashSet()) { it in live } }
        only = only?.takeIf { it < s.parts.size }           // desfazer pode ter levado a parte que estava na tela
        spot = spot?.takeIf { it.part < s.parts.size && it.measure < s.measures.size }
        dirty = true; saveJob?.cancel()
        saveJob = scope.launch { delay(800); flush() }
    }

    fun undo() { val s = score ?: return; clearInk(); undoStack.removeLastOrNull()?.let { redoStack.addLast(s); set(it) } }
    fun redo() { val s = score ?: return; clearInk(); redoStack.removeLastOrNull()?.let { undoStack.addLast(s); set(it) } }

    /** Grava já, fora do ciclo de vida da tela. */
    fun flush() {
        val s = score ?: return
        if (!dirty) return
        dirty = false
        saver.launch { try { library.save(id, s) } catch (e: Exception) { Log.e("Pautas", "salvar", e); dirty = true; messages.trySend("Falha ao salvar: ${e.message}") } }
    }

    fun show(part: Int?) { if (only != part) { only = part; clearInk(); score?.let { layouts.trySend(it) } } }

    // ---- ações sobre a seleção ----

    private inline fun selected(f: (Set<Long>) -> Unit) { if (selection.isEmpty()) messages.trySend("Selecione notas primeiro") else f(selection) }

    fun duration(b: Base) {
        base = b
        if (tool != Tool.INSERT && selection.isNotEmpty()) selection.toList().let { l -> edit { s -> l.fold(s) { q, i -> val e = q.locate().firstOrNull { it.second.id == i }?.second; if (e == null) q else setDuration(q, i, b, if (e.dur.base == b) e.dur.dots else 0) } } }
    }

    fun dot() {
        if (tool == Tool.INSERT || selection.isEmpty()) dotted = !dotted
        else selection.toList().let { l -> edit { s -> l.fold(s) { q, i -> val e = q.locate().firstOrNull { it.second.id == i }?.second; if (e == null) q else setDuration(q, i, e.dur.base, (e.dur.dots + 1) % 3) } } }
    }

    fun accidental(a: Int) { if (tool == Tool.INSERT || selection.isEmpty()) alter = if (alter == a) null else a else edit { setAlter(it, selection, a) } }
    fun articulation(a: Articulation) = selected { s -> edit { toggleArticulation(it, s, a) } }
    fun dynamic(d: Dynamic?) = selected { s -> val first = score!!.locate().first { it.second.id in s }.second.id; edit { setDynamic(it, if (d == null) s else setOf(first), d) } }
    fun tremolo(strokes: Int) = selected { s -> edit { toggleTremolo(it, s, strokes) } }
    fun tie() = selected { s -> edit { toggleTie(it, s) } }
    fun span(t: SpanType) = selected { s -> edit { toggleSpan(it, s, t) } }
    fun tuplet(actual: Int, normal: Int) = selected { s -> edit { toggleTuplet(it, s, actual, normal) } }
    fun text(t: String) = selected { s -> val first = score!!.locate().first { it.second.id in s }.second.id; edit { setText(it, first, t) } }
    /** Distribui a letra; devolve o motivo quando não dá. */
    fun lyrics(id: Long, verse: Int, t: String): String? = try { val s = edits.setLyrics(score!!, id, verse, t); edit { s }; null } catch (e: EditException) { e.message }
    fun move(steps: Int, merge: Boolean = false) = selected { s -> edit(merge) { if (abs(steps) == 7) transpose(it, s, steps / 7 * 12) else moveSteps(it, s, steps) } }
    fun delete() = selected { s -> edit { delete(it, s) } }
    fun copy() = selected { s -> clipboard = edits.copy(score!!, s) to score!!.concert; messages.trySend("Copiado") }
    fun copyChords(at: Mark.Chord) { clipboard = edits.copyChords(score!!, at.part, at.staff, at.measure) to score!!.concert; messages.trySend("Cifras copiadas. Toque em outro compasso e escolha Colar, em Edição") }
    fun cut() { if (selection.isNotEmpty()) { copy(); delete() } }

    /** Nota anterior ou seguinte à escolhida, na mesma voz. */
    fun step(by: Int) {
        val s = score ?: return; val all = s.locate().toList(); val at = all.firstOrNull { it.second.id in selection }?.first
        val line = all.filter { (l, _) -> if (at != null) l.part == at.part && l.staff == at.staff && l.voice == at.voice else spot.let { p -> p == null || l.part == p.part && l.staff == p.staff && l.measure >= p.measure } }
        val i = line.indexOfFirst { it.second.id in selection }
        val (l, e) = line.getOrNull(if (i < 0) 0 else i + by) ?: return
        selection = setOf(e.id); spot = Spot(l.part, l.staff, l.measure)
    }

    fun paste() {
        val (c, concert) = clipboard ?: return Unit.also { messages.trySend("Nada copiado ainda") }
        if (concert != score!!.concert) return Unit.also { messages.trySend("Copiado com o som real ${if (concert) "ligado" else "desligado"}. Copie de novo") }
        val at = spot ?: return Unit.also { messages.trySend("Toque no compasso onde quer colar") }
        // depois da última nota escolhida na primeira pauta e voz da seleção
        val sel = score!!.locate().filter { it.second.id in selection }.map { it.first }.toList().let { l -> l.lastOrNull { it.part == l[0].part && it.staff == l[0].staff && it.voice == l[0].voice } }
        val l = sel?.let { it.copy(index = it.index + 1) } ?: Loc(at.part, at.staff, at.measure, voice, Int.MAX_VALUE)
        edit { s -> paste(s, c, l.copy(index = l.index.coerceAtMost(s.voice(l).size))) }
    }

    // ---- toque na partitura (coordenadas da página) ----

    fun hit(page: Int, x: Float, y: Float): Long? = doc?.layout?.events?.values?.filter { it.page == page && abs(x - it.x - .65f) < 1.25f && y > it.top - .6f && y < it.bottom + .6f }
        ?.minByOrNull { e -> abs(e.x + .6f - x) + (e.heads.minOfOrNull { abs(it.y - y) } ?: 0f) }?.id

    fun spotAt(page: Int, x: Float, y: Float): Spot? {
        val (sys, sp) = doc?.layout?.staffAt(page, y) ?: return null
        if (y < sys.top - 4 || y > sys.bottom + 4) return null
        return sys.measures.lastOrNull { it.x0 <= x }?.takeIf { x <= it.x1 }?.let { Spot(sp.part, sp.staff, it.index) }
    }

    var clefSpot by mutableStateOf<ClefSpot?>(null)

    /** Cifra em edição, ou o lugar de uma nova. */
    var chordSpot by mutableStateOf<Mark.Chord?>(null)

    /** Cifra na nota escolhida ou no primeiro lugar livre do compasso marcado. */
    fun chordHere() {
        val l = score!!.locate().firstOrNull { it.second.id in selection }?.first
        chordSpot = if (l != null) Mark.Chord(l.part, l.staff, l.measure, score!!.voice(l).take(l.index).sumOf { it.ticks }) else spot?.let { p -> Mark.Chord(p.part, p.staff, p.measure, score!!.run { nextChord(p.part, p.staff, p.measure, bar(p.part, p.staff, p.measure).chords.lastOrNull()?.tick ?: -1) } ?: 0) }
    }

    /** A pessoa segurou o "+" do fim da partitura: perguntar quantos compassos. */
    var askMeasures by mutableStateOf(false)
    /** Compassos acabaram de entrar no fim: a tela o mantém à vista quando a nova gravação chegar. */
    var grew = false
    fun addMeasures(n: Int) { grew = true; edit { addMeasures(it, it.measures.size, n) } }

    /** Toque numa clave ou cifra abre a tela dela. */
    fun openSign(page: Int, x: Float, y: Float): Boolean {
        val d = doc?.takeIf { it.score === score } ?: return false
        (d.layout.markAt(page, x, y, .3f) as? Mark.Chord)?.let { chordSpot = it; return true }
        val c = d.layout.clefHit(page, x, y) ?: return false
        if (d.score.parts[c.part].inst.drums) messages.trySend("A pauta de percussão usa só a clave de percussão") else clefSpot = ClefSpot(c.part, c.staff, c.measure, c.tick)
        return true
    }

    /** Símbolo que a borracha apaga no ponto; [reach]: a que distância dele ainda vale. */
    fun markAt(page: Int, x: Float, y: Float, reach: Float): Mark? = doc?.takeIf { it.score === score }?.layout?.markAt(page, x, y, reach)

    fun erase(marks: Set<Mark>) { edit { erase(it, marks) } }

    fun tap(page: Int, x: Float, y: Float) {
        if (openSign(page, x, y)) return
        val h = hit(page, x, y)
        spot = spotAt(page, x, y)
        selection = when { h == null -> emptySet(); h in selection -> selection - h; tool == Tool.SELECT -> selection + h; else -> setOf(h) }
    }

    fun selectMeasure(page: Int, x: Float, y: Float) {
        val at = spotAt(page, x, y) ?: return
        spot = at; selection = score!!.bar(at.part, at.staff, at.measure).voices.flatten().map { it.id }.toSet()
    }

    fun selectRect(page: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        selection = doc?.layout?.events?.values.orEmpty().filter { e -> e.page == page && e.x + .6f in x0..x1 && (if (e.heads.isEmpty()) (e.top + e.bottom) / 2 in y0..y1 else e.heads.any { it.y in y0..y1 }) }.map { it.id }.toSet()
        spot = spotAt(page, x0, (y0 + y1) / 2) ?: spot
    }

    /** Insere a figura escolhida na paleta, ou soma ao acorde se já há nota nessa coluna. */
    fun insertAt(page: Int, x: Float, y: Float) {
        val d = doc ?: return
        if (d.score !== score) return
        if (openSign(page, x, y)) return
        val at = spotAt(page, x, y) ?: return
        val (sys, sp) = d.layout.staffAt(page, y)!!
        val top = d.layout.topAt(sys, sp, x)
        val dia = top - ((y - sp.y) * 2).roundToInt()
        val l0 = Loc(at.part, at.staff, at.measure, voice, 0)
        val evs = d.score.voice(l0)
        fun ev(e: Event) = d.layout.events[e.id]
        if (graceMode) {
            val main = evs.filter { !it.isRest }.minByOrNull { abs((ev(it)?.x ?: 0f) + .6f - x) } ?: return Unit.also { messages.trySend("A apoggiatura precisa de uma nota neste compasso") }
            val high = d.layout.topAt(sys, sp, ev(main)!!.x + .6f) - ((y - sp.y) * 2).roundToInt()       // a clave e a linha de oitava são as da nota
            edit { toggleGrace(it, main.id, Pitch.ofDiatonic(high, alter ?: defaultAlter(it, l0.copy(index = evs.indexOf(main)), high))) }
            alter = null; return
        }
        val same = evs.firstOrNull { e -> !e.isRest && ev(e)?.let { abs(it.x + .6f - x) < .95f } == true }
        val l = l0.copy(index = same?.let { evs.indexOf(it) } ?: evs.count { e -> (ev(e)?.x ?: 0f) + .6f < x })
        val pitch = Pitch.ofDiatonic(dia, alter ?: edits.defaultAlter(d.score, l, dia))
        spot = at
        if (same != null && !restMode) edit { toggleNote(it, same.id, pitch) }
        else { val e = Event(newId(), Duration(base, if (dotted && base != Base.N64) 1 else 0), if (restMode) emptyList() else listOf(Note(pitch)))
            val rest = evs.firstOrNull { r -> r.isRest && ev(r)?.let { abs(it.x + .6f - x) < .95f } == true }
            if (edit { s -> rest?.let { over(s, it.id, e) } ?: insert(s, l, e) }) selection = setOf(e.id) }
        alter = null
    }

    /** Prende o traço ao compasso mais perto de onde ele começou. */
    fun annotate(p: PageStroke): Boolean {
        // a gravação pode estar um traço atrás: anotar não muda o lugar dos compassos
        val d = doc ?: return false
        val xs = p.stroke.xs; val ys = p.stroke.ys
        val (sys, sp) = d.layout.staffAt(p.page, ys[0]) ?: return Unit.let { messages.trySend("Não há pauta nesta página para prender a anotação"); false }
        val at = sys.measures.lastOrNull { it.x0 <= xs[0] } ?: sys.measures[0]
        fun r(v: Float) = (v * 50).roundToInt() / 50f
        return edit { draw(it, sp.part, sp.staff, at.index, xs.map { x -> r(x - at.x0) }, ys.map { y -> r(y - sp.y) }, pen) }
    }

    // ---- tinta ----

    /** Traços à espera de reconhecimento e traços recusados (em vermelho). */
    val pending = mutableStateListOf<PageStroke>()
    val rejected = mutableStateListOf<PageStroke>()
    var penDown = false; private set
    private var inkJob: Job? = null
    private val hand = HandStore(File(context.filesDir, "letra"))
    private val interpreter by lazy { hand.current().let { (net, hand) -> InkInterpreter(edits, newId, net, hand, this.hand.chords()) } }

    /** Última vez que a caneta se mexeu perto da tela sem encostar; 0 se foi embora. */
    private var hoverAt = 0L
    fun penHover(near: Boolean) { hoverAt = if (near) SystemClock.uptimeMillis() else 0 }

    fun penStart() { penDown = true; inkJob?.cancel() }
    fun penEnd(s: PageStroke?) { penDown = false; if (s != null) pending += s; if (pending.isNotEmpty()) schedule() }
    fun clearInk() { inkJob?.cancel(); pending.clear(); rejected.clear() }

    private fun schedule() {
        inkJob?.cancel()
        inkJob = scope.launch {
            // depois de uma cabeça sozinha costuma vir a haste: espera mais, para a nota não se mexer antes dela
            val head = pending.lastOrNull()?.stroke?.let { it.x1 - it.x0 in .8f..2.2f && it.y1 - it.y0 in .5f..1.6f } == true
            delay(if (head) 2 * PAUSE_MS else PAUSE_MS)
            // quem ainda paira com a caneta costuma estar no meio de um grupo: reconhecer agora mudaria as notas de lugar
            var extra = 0
            while (extra < 12 && SystemClock.uptimeMillis() - hoverAt < 150) { delay(100); extra++ }
            val d = doc ?: return@launch
            if (d.score !== score) return@launch            // a nova gravação agenda de novo
            val page = pending.firstOrNull()?.page ?: return@launch         // a ponta de borracha da caneta pode ter levado o traço
            val fresh = pending.filter { it.page == page }
            val again = rejected.filter { r -> r.page == page && fresh.any { f -> close(r.stroke, f.stroke) } }
            val batch = again + fresh
            val r = withContext(Dispatchers.Default) { interpreter.apply(d.score, d.layout, page, batch.map { it.stroke }, voice) }
            // penStart cancela este trabalho; aqui a caneta está parada e a partitura não mudou
            if (d.score !== score || !pending.containsAll(fresh)) { schedule(); return@launch }
            pending.removeAll(fresh.toSet()); rejected.clear(); r.rejected.mapTo(rejected) { batch[it] }
            interpreter.accept(r)
            if (r.score !== d.score) edit { r.score }
            lastInk = LastInk(d, page, batch, voice, r.groups, r.rejected, emptyList(), score!!)
            r.message?.let { messages.trySend(it) }
            if (pending.isNotEmpty()) schedule()
        }
    }

    /** A última escrita reconhecida, para poder ser corrigida enquanto nada mais mudou. */
    class LastInk(val before: Doc, val page: Int, val strokes: List<PageStroke>, val voice: Int, val groups: List<List<Int>>, val rejected: List<Int>, val fixes: List<Fix>, val after: Score) {
        /** Y da linha de cima da pauta em que está a tinta [s]. */
        fun top(s: Collection<Int>) = before.layout.staffAt(page, s.map { strokes[it].stroke }.let { l -> (l.minOf { it.y0 } + l.maxOf { it.y1 }) / 2 })!!.second.y
    }
    private var lastInk by mutableStateOf<LastInk?>(null)
    val fixable get() = lastInk?.takeIf { it.after === score && pending.isEmpty() }
    var fixing by mutableStateOf(false)

    /** Os traços [which] da última escrita eram [what]: troca a leitura, num só passo de desfazer, e guarda a amostra. */
    fun fix(which: Set<Int>, what: Reading, dots: Int, text: String?) {
        val l = fixable ?: return; val s = which.sorted()
        val fixes = l.fixes.filter { f -> f.strokes.none { it in which } } + Fix(s, what.kind, what.base, dots, text)
        scope.launch {
            interpreter.back()
            val r = withContext(Dispatchers.Default) { interpreter.apply(l.before.score, l.before.layout, l.page, l.strokes.map { it.stroke }, l.voice, fixes) }
            if (l.after !== score) return@launch
            interpreter.accept(r)
            val old = l.before.score
            if (r.score === old) { if (l.after !== old) { undoStack.removeLastOrNull(); redoStack.clear(); set(old) } } else edit(merge = l.after !== old) { r.score }
            rejected.clear(); r.rejected.mapTo(rejected) { l.strokes[it] }
            lastInk = LastInk(l.before, l.page, l.strokes, l.voice, r.groups, r.rejected, fixes, score!!)
            val fresh = Samples.of(what, dots, text, s.map { l.strokes[it].stroke }, l.top(s), interpreter.hand, java.time.LocalDate.now().toString())
            val kept = withContext(Dispatchers.IO) { runCatching { hand.add(fresh) }.onFailure { Log.e("Pautas", "guardar amostra", it) }.isSuccess }
            messages.trySend(if (s.any { it in r.rejected }) "Não coube aqui (${r.message ?: "sem lugar na pauta"})" + if (kept) ", mas a amostra foi guardada" else ""
                else if (kept) "Corrigido. A amostra foi para Treinar com minha letra" else "Corrigido, mas não consegui guardar a amostra")
        }
    }

    private fun close(a: Stroke, b: Stroke) = a.x0 < b.x1 + 1.5f && b.x0 < a.x1 + 1.5f && a.y0 < b.y1 + 1.5f && b.y0 < a.y1 + 1.5f

    // ---- reprodução ----

    fun play() {
        val s = score ?: return
        if (playing) { player.pause(); playing = false; return }
        val from = spot?.measure
        playing = true
        val resume = resumeAt?.takeIf { from == null }
        player.play(s, countIn) { perf -> (resume ?: from?.let { m -> perf.bars.firstOrNull { it.measure == m }?.let { b -> perf.seconds(b.start) } } ?: 0.0) to null }
        spot = null
    }

    /** Do primeiro ao último compasso com algo selecionado, só uma vez ou, com [loop], até parar. */
    fun playSelection() {
        val s = score ?: return; val ms = s.locate().filter { it.second.id in selection }.map { it.first.measure }.toList(); if (ms.isEmpty()) return
        player.pause(); playing = true
        player.play(s, countIn) { perf ->
            val a = perf.bars.indexOfFirst { it.measure == ms.min() }.coerceAtLeast(0)
            val b = (a until perf.bars.size).firstOrNull { perf.bars[it].measure == ms.max() } ?: perf.bars.lastIndex
            perf.seconds(perf.bars[a].start) to perf.seconds(perf.bars[b].let { it.start + it.length })
        }
    }
    fun toggleChords() { chordSound = !chordSound; player.chords = chordSound }
    fun toggleLoop() { loop = !loop; player.loop = loop }

    private val resumeAt get() = player.position.takeIf { it > 0 && player.performance?.let { p -> it < p.seconds(p.length) - .05 } == true }
    fun rewind() { val was = playing; player.pause(); playing = false; spot = Spot(0, 0, 0); if (was) play() }
    fun speed(v: Double) { speed = v; player.speed = v }
    fun toggleMetronome() { metronome = !metronome; player.metronome = metronome }

    /** Compasso e fração em ticks que está soando. */
    fun playhead(): Pair<Int, Int>? {
        val p = player.performance ?: return null
        val t = p.tick(player.position)
        return p.barAt(t)?.let { it.measure to t - it.start }
    }

    /** Volume, panorama, mudo e solo: ouvidos na hora e gravados na partitura. */
    fun mix(part: Int, merge: Boolean = false, f: (Part) -> Part) {
        edit(merge) { s -> s.copy(parts = s.parts.mapIndexed { i, p -> if (i == part) f(p) else p }) }
        score?.let(player::balance)
    }

    /** Mudanças que alteram a lista de partes exigem recomeçar a reprodução. */
    fun editParts(f: Edits.(Score) -> Score) { player.pause(); playing = false; only = null; edit(f = f) }

    suspend fun saveVersion(name: String) = withContext(Dispatchers.IO) { score?.let { library.save(id, it) }; library.saveVersion(id, name) }
    suspend fun versions() = withContext(Dispatchers.IO) { library.versions(id) }
    fun restore(s: Score) { clearInk(); player.pause(); playing = false; only = null; ids.set(maxOf(ids.get(), Library.maxId(s))); edit { s } }

    // No fim da classe: a abertura pode correr na hora, e aí todos os campos acima já precisam existir.
    init {
        library.open(id)        // antes de ler: daqui em diante a sincronização não troca esta partitura
        scope.launch {
            try {
                awaitSaves()
                val s = withContext(Dispatchers.IO) { library.load(id) }
                ids.set(Library.maxId(s)); score = s; layouts.send(s)
            } catch (e: Exception) { failed = e.message ?: "Não foi possível abrir a partitura" }
        }
        scope.launch {
            for (s in layouts) {
                val part = only?.takeIf { it < s.parts.size }
                val l = withContext(Dispatchers.Default) { Engraver(s, part).layout() }
                doc = Doc(s, l, part)
                if (pending.isNotEmpty() && !penDown) schedule()
            }
        }
    }

    companion object {
        /** Espera as gravações em andamento terminarem. */
        suspend fun awaitSaves() = saver.launch {}.join()

        private const val PAUSE_MS = 650L
        /** Vive com o processo: a última gravação não pode ser cancelada ao fechar a tela. */
        private val saver = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }
}
