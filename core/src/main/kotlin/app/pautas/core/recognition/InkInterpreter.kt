package app.pautas.core.recognition

import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.layout.EventPos
import app.pautas.core.layout.Layout
import app.pautas.core.layout.MeasurePos
import app.pautas.core.layout.StaffPos
import app.pautas.core.layout.SystemPos
import app.pautas.core.model.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [rejected]: índices dos traços não aproveitados. [message]: motivo, quando houver. */
class InkResult(val score: Score, val rejected: List<Int>, val message: String?, val added: Set<Long>, val labels: List<String>, val hand: Float? = null, val written: Map<Long, Written> = emptyMap(),
                /** Cifras lidas e o retângulo da tinta delas. */ val chords: Map<Mark.Chord, FloatArray> = emptyMap(),
                /** Traços que foram lidos juntos, para quem escreveu apontar o que saiu errado. */ val groups: List<List<Int>> = emptyList())

/** O que a pessoa disse que os traços [strokes] são: [kind] é uma classe da rede, um dos nomes de [Found], "Cifra" (com [text]) ou "Junk", nada. */
class Fix(val strokes: List<Int>, val kind: String, val base: Base? = null, val dots: Int = 0, val text: String? = null)

/** Onde a caneta pôs uma nota. */
class Written(val page: Int, val x: Float, val y: Float)

/** Converte tinta em edições da partitura usando o contexto musical (pauta, compasso, notas vizinhas). */
class InkInterpreter(private val edits: Edits, private val newId: () -> Long, private val net: SymbolNet = SymbolNet.default, hand: Float = 1f, private val reader: ChordReader = ChordReader()) {
    private val segmenter = Segmenter(net)

    /** Tamanho da letra de quem escreve; 1 = haste de 3,5 espaços. Ajusta as distâncias aceitas. */
    @Volatile private var knownHand = hand

    /** Onde a caneta pôs as últimas notas: o espaçamento as move, mas o ponto e a haste ainda vêm no lugar escrito. */
    @Volatile private var last = emptyMap<Long, Written>()

    /** O mesmo para as cifras: o sufixo costuma vir depois de uma pausa. */
    @Volatile private var lastChords = emptyMap<Mark.Chord, FloatArray>()

    val hand get() = knownHand
    private var before: () -> Unit = {}

    /** Esquece o último resultado aceito, que vai ser lido de novo com correções. */
    fun back() = before()

    /** Avisa que [r] entrou na partitura; um resultado abandonado, porque a caneta voltou a escrever, não conta. */
    fun accept(r: InkResult) { val h = knownHand; val l = last; val c = lastChords; before = { knownHand = h; last = l; lastChords = c }
        r.hand?.let { knownHand = it }; if (r.written.isNotEmpty()) last = r.written; if (r.chords.isNotEmpty()) lastChords = r.chords }

    /** Nota ou pausa nova, ainda fora da partitura. */
    private class New(val f: Found, val base: Base, val x: Float, val headY: Float?, val up: Boolean, val stemX: Float) {
        var dots = 0
        var flags = 0
        var id = 0L
        val alters = mutableListOf<Pair<Float, Int>>()
        val arts = mutableSetOf<Articulation>()
        val extra = mutableListOf<Pair<Float, Found>>()     // outras cabeças do acorde
        var failed = false
    }

    /** [fixes]: traços cuja leitura a pessoa já corrigiu; o resto é reconhecido à volta deles. */
    fun apply(score: Score, layout: Layout, page: Int, strokes: List<Stroke>, voice: Int = 0, fixes: List<Fix> = emptyList()): InkResult {
        if (strokes.isEmpty() || layout.systems.none { it.page == page }) return InkResult(score, strokes.indices.toList(), null, emptySet(), emptyList())
        if (fixes.isEmpty() && strokes.size == 1 && scratch(strokes[0], layout.events.values.filter { it.page == page }, layout, page) != null) return music(score, layout, page, strokes, voice, fixes)
        val (out, chords, used) = chords(score, layout, page, strokes, fixes)
        if (chords.isEmpty()) return music(score, layout, page, strokes, voice, fixes)
        val taken = used.flatten().toSet(); val rest = strokes.indices.filter { it !in taken }
        if (rest.isEmpty()) return InkResult(out, emptyList(), null, emptySet(), chords.map { "Cifra" }, chords = chords, groups = used)
        val r = music(out, layout, page, rest.map { strokes[it] }, voice, fixes.filter { it.kind != CHORD }.map { f -> Fix(f.strokes.map(rest::indexOf), f.kind, f.base, f.dots) })
        return InkResult(r.score, r.rejected.map { rest[it] }, r.message, r.added, r.labels + chords.map { "Cifra" }, r.hand, r.written, chords, r.groups.map { g -> g.map { rest[it] } } + used)
    }

    /** Cifras escritas acima da pauta. O que não se lê como cifra segue para o reconhecimento das notas. */
    private fun chords(score: Score, layout: Layout, page: Int, strokes: List<Stroke>, fixes: List<Fix>): Triple<Score, Map<Mark.Chord, FloatArray>, List<List<Int>>> {
        var out = score; val done = LinkedHashMap<Mark.Chord, FloatArray>(); val used = mutableListOf<List<Int>>()
        fun box(g: List<Int>) = floatArrayOf(g.minOf { strokes[it].x0 }, g.minOf { strokes[it].y0 }, g.maxOf { strokes[it].x1 }, g.maxOf { strokes[it].y1 })
        // entre duas pautas, a cifra é da de baixo; só o grupo inteiro diz se está mais perto dela
        val lines = layout.systems.filter { it.page == page }.flatMap { s -> s.staves.map { s to it } }.sortedBy { it.second.y }
        fun under(s: Stroke) = lines.indexOfFirst { it.second.y > (s.y0 + s.y1) / 2 + .2f }.takeIf { it >= 0 && s.y1 < lines[it].second.y + .5f && (it == 0 || s.y0 > lines[it - 1].second.y + 3) }
        /** Escreve [text] na pauta [sp], no instante em que a tinta [p] começa. */
        fun put(p: List<Int>, text: String, sys: SystemPos, sp: StaffPos) {
            val q = box(p); val mp = sys.measures.last { it === sys.measures[0] || it.x0 <= q[0] + 1 }; val m = mp.index; val cap = out.capacity(m); val beat = score.times[m].beat
            val notes = layout.events.values.filter { it.page == page && it.loc.measure == m }.map { it.tick to it.x }
            val there = out.bar(sp.part, sp.staff, m).chords.mapNotNull { c -> Mark.Chord(sp.part, sp.staff, m, c.tick).let { k -> (done[k] ?: layout.chordBox(k))?.let { k to it } } }
            // escrita por cima de outra, toma o lugar dela; ao lado, entra antes ou depois, sem limite por compasso
            val over = there.firstOrNull { (k, o) -> k !in done && min(o[2], q[2]) - max(o[0], q[0]) > .5f * min(o[2] - o[0], q[2] - q[0]) }?.first?.tick
            val after = there.filter { it.second[0] <= q[0] }.maxOfOrNull { it.first.tick } ?: -1; val until = there.filter { it.second[0] > q[0] }.minOfOrNull { it.first.tick } ?: cap
            // a cifra vale a partir da nota ou do tempo mais perto do começo dela; sem um livre, da divisão do tempo
            val tick = over ?: ((listOf((0 until cap step beat).map { it to mp.xAt(it, cap) } + notes) + out.chordGrid(sp.part, sp.staff, m).drop(1).map { l -> l.map { it to mp.xAt(it, cap) } })
                .map { l -> l.filter { it.first > after && it.first < until } }.firstOrNull { it.isNotEmpty() } ?: return)
                .let { open -> open.filter { it in notes && abs(it.second - q[0]) < 1.8f }.ifEmpty { open }.minBy { abs(it.second - q[0]) }.first }
                .let { t -> if (t == beat && notes.isEmpty() && there.isEmpty()) 0 else t }      // sozinha num compasso vazio, é do começo dele
            out = edits.setChord(out, sp.part, sp.staff, m, tick, text); used += p; done[Mark.Chord(sp.part, sp.staff, m, tick)] = q
        }
        for (f in fixes.filter { it.kind == CHORD }.sortedBy { box(it.strokes)[0] }) { val b = box(f.strokes); val (sys, sp) = lines.firstOrNull { it.second.y > (b[1] + b[3]) / 2 } ?: lines.last(); put(f.strokes, f.text!!, sys, sp) }
        val known = fixes.flatMap { it.strokes }.toSet()
        for ((at, l) in strokes.indices.filter { it !in known }.groupBy { under(strokes[it]) }) {
            if (at == null) continue
            val floor = if (at == 0) -1e9f else lines[at - 1].second.y + 4
            val (sys, sp) = lines[at]; val tall = l.maxOf { strokes[it].h }
            /** Separa onde o vão entre traços passa de [gap]. */
            fun split(l: List<Int>, gap: Float): List<List<Int>> { var x = -1e9f; val r = mutableListOf<MutableList<Int>>()
                for (i in l.sortedBy { strokes[it].x0 }) { if (strokes[i].x0 - x > gap) r += mutableListOf(i) else r.last() += i; x = max(x, strokes[i].x1) }; return r }
            fun root(g: List<Int>): List<Pair<List<Int>, ChordReader.Read>>? {
                val b = box(g)
                if (b[3] - b[1] !in .7f..9f || (b[1] + b[3]) / 2 > sp.y - 1 || sp.y - b[3] > max(2.2f, b[1] - floor + 1)) return null
                // perto de uma cabeça de nota é acidente, articulação ou parte dela
                if (layout.events.values.any { e -> e.page == page && e.loc.part == sp.part && e.loc.staff == sp.staff && e.x > b[0] - 1.5f && e.x < b[2] + .5f && e.heads.any { it.y < b[3] } }) return null
                reader.read(g.map { strokes[it] })?.takeIf { it.p > SURE && it.size in .7f..7f }?.let { return listOf(g to it) }
                val parts = split(g, .3f * tall)
                return if (parts.size > 1 && parts.size < 6) parts.map { p -> reader.read(p.map { strokes[it] })?.takeIf { it.p > SURE }?.let { p to it } ?: return null } else null
            }
            for (g in split(l, max(1f, .6f * tall))) {
                val b = box(g)
                val old = (lastChords.entries + done.entries).filter { (k, _) -> k.part == sp.part && k.staff == sp.staff && k.measure < out.measures.size }.map { it.key to it.value } +
                    sys.measures.flatMap { m -> out.bar(sp.part, sp.staff, m.index).chords.mapNotNull { c -> Mark.Chord(sp.part, sp.staff, m.index, c.tick).let { k -> layout.chordBox(k)?.let { k to it } } } }
                val host = old.lastOrNull { (_, o) -> b[0] > (o[0] + o[2]) / 2 && b[0] - o[2] < 2.5f && b[1] < o[3] && b[3] > o[1] - .5f }
                val prefix = host?.let { (k, _) -> out.bar(k.part, k.staff, k.measure).chords.firstOrNull { it.tick == k.tick }?.text }
                val more = if (prefix == null) null else reader.read(g.map { strokes[it] }, prefix, host.second.let { max(it[3] - it[1], b[3] - b[1]) })?.takeIf { it.p > SURE }
                val roots = root(g)
                if (more != null && (roots == null || more.p > roots.minOf { it.second.p })) {
                    val (k, o) = host!!
                    out = edits.setChord(out, k.part, k.staff, k.measure, k.tick, more.text); used += g.toList()
                    done[k] = floatArrayOf(min(o[0], b[0]), min(o[1], b[1]), max(o[2], b[2]), max(o[3], b[3]))
                } else for ((p, r) in roots.orEmpty()) put(p, r.text, sys, sp)
            }
        }
        return Triple(out, done, used)
    }

    private fun music(score: Score, layout: Layout, page: Int, strokes: List<Stroke>, voice: Int, fixes: List<Fix>): InkResult {
        fun top(y: Float) = layout.staffAt(page, y)!!.second.y
        val onPage = layout.events.values.filter { it.page == page }

        // Rabiscar por cima de um símbolo apaga.
        if (fixes.isEmpty() && strokes.size == 1) scratch(strokes[0], onPage, layout, page)?.let { marks ->
            try { return InkResult(edits.erase(score, marks), emptyList(), null, emptySet(), listOf("Scratch"), groups = listOf(listOf(0))) }
            catch (e: EditException) { if (marks.any { it !is Mark.Bar }) return InkResult(score, emptyList(), e.message, emptySet(), listOf("Scratch"), groups = listOf(listOf(0))) }
        }

        val anchors = onPage.filter { it.stemX != null && score.event(it.loc).dur.base.ordinal >= Base.QUARTER.ordinal }
            .map { StemAnchor(it.id, it.stemX!!, it.tipY, if (it.up) it.bottom else it.top) }
        val known = fixes.flatMap { it.strokes }.toSet(); val free = strokes.indices.filter { it !in known }; val ink = free.map { strokes[it] }
        val seg = if (free.isEmpty()) Segments(emptyList(), emptyList(), emptyList(), 0f, knownHand) else segmenter.segment(ink, anchors, listOfNotNull(knownHand, guess(ink)?.takeIf { it / knownHand !in .85f..1.18f }), ::top)
        val st = seg.strokes.toMutableList(); val origin = seg.origin.map { free[it] }.toMutableList()
        // o que a pessoa corrigiu entra pronto, no meio do que foi lido
        val sure = fixes.filter { it.kind != "Junk" }.associateBy { f -> val g = f.strokes.map { strokes[it] }; val from = st.size; st += g; origin += f.strokes
            Found(f.kind, List(g.size) { from + it }, 1f, g.minOf { it.x0 }, g.minOf { it.y0 }, g.maxOf { it.x1 }, g.maxOf { it.y1 }) }
        val joined = join(seg.found); val last = last; var hand = seg.hand
        joined.mapNotNull { f -> when (f.kind) { "Quarter-Note", "Half-Note" -> (f.y1 - f.y0) / 3.5f; "Whole-Note" -> (f.x1 - f.x0) / 1.45f; else -> null } }.sorted()
            .let { if (it.isNotEmpty()) hand = it[it.size / 2].coerceIn(SMALL, 2.5f) }

        /** Notas e pausas já na partitura a que um ponto em (x, y) pode pertencer, com a distância. */
        fun dotted(x: Float, y: Float): Long? {
            fun fits(dx: Float, dy: Float) = dx > .55f * hand && dx < 1 + 1.9f * hand && dy < .6f + .5f * hand
            last.filter { (id, w) -> w.page == page && fits(x - w.x, abs(w.y - y)) && edits.find(score, id) != null }.minByOrNull { x - it.value.x }?.let { return it.key }
            return onPage.filter { fits(x - it.x - .6f, if (it.heads.isEmpty()) abs(y - (it.top + it.bottom) / 2) * .6f else it.heads.minOf { h -> abs(h.y - y) }) }.maxByOrNull { it.x }?.id
        }
        val found = (joined + sure.keys).sortedBy { it.x0 }.let { l -> l.map { f -> if (f in sure) return@map f
            // borrão pequeno à direita de uma figura é ponto de aumento, não outra cabeça nem pausa
            val small = max(f.x1 - f.x0, f.y1 - f.y0) < max(hand, .75f * hand + .25f) * when (f.kind) { "Notehead" -> .95f; "Whole-Half-Rest" -> 1f; "Whole-Note", "Dot" -> .8f; else -> 0f }
            if (small && f.shape == null && (l.any { o -> o !== f && (o.kind in NOTE || o.kind in REST) && f.cx - o.cx > .5f && f.cx - o.cx < 1 + 2.4f * hand } || dotted(f.cx, f.cy) != null)) f.named("Dot") else f
        } }
        var out = score
        var message: String? = null
        val rejected = mutableListOf<Found>()
        val touched = mutableSetOf<Long>()
        fun attempt(f: Found, block: () -> Unit) {
            try { block() } catch (e: EditException) { message = e.message; rejected += f }
        }

        // ---- 1. notas e pausas novas ----
        val news = mutableListOf<New>()
        val loose = mutableListOf<Found>()
        for (f in found) {
            val base = NOTE[f.kind]; val rest = REST[f.kind]
            when {
                base != null && f.kind != "Whole-Note" -> {
                    // com barra de ligação, a nota não tem bandeirola
                    val beamed = base.flags > 0 && found.any { it.kind == Found.BEAM && it.x0 < f.x1 + .3f * hand && it.x1 > f.x0 - .3f * hand && it.y0 < f.y1 && it.y1 > f.y0 }
                    val b = if (beamed) Base.QUARTER else base
                    val sh = f.shape ?: HeadFinder.find(f.strokes.map { st[it].scale(1 / hand) }, b.flags > 0).let { NoteShape(it.headX * hand, it.headY * hand, it.up) }
                    news += New(f, b, sh.headX, sh.headY, sh.up, if (sh.up) f.x1 else f.x0).also { it.flags = b.flags }
                }
                f.kind == "Whole-Note" || f.kind == "Notehead" -> loose += f
                f.kind == "Whole-Half-Rest" -> {
                    val y = f.cy - top(f.cy)
                    news += New(f, sure[f]?.base ?: if (y < 1.5f) Base.WHOLE else Base.HALF, f.cx, null, true, f.cx)
                }
                rest != null -> news += New(f, rest, f.cx, null, true, f.cx)
            }
        }
        for (f in loose) {
            // cabeça avulsa: entra no acorde da haste vizinha ou vale como semibreve/semínima
            val host = news.filter { it.headY != null && it.base != Base.WHOLE && abs(it.x - f.cx) < 1.3f * hand && f.cy > it.f.y0 - 1.2f * min(1f, hand) && f.cy < it.f.y1 + 1.2f * min(1f, hand) }.minByOrNull { abs(it.x - f.cx) }
                ?: news.filter { it.f.kind == f.kind && abs(it.x - f.cx) < .9f * min(1f, hand) && abs(it.headY!! - f.cy) < 8 }.minByOrNull { abs(it.x - f.cx) }
            if (host != null) host.extra += (f.shape?.headY ?: f.cy) to f
            else news += New(f, if (f.kind == "Notehead") Base.QUARTER else Base.WHOLE, f.cx, f.cy, true, f.cx)
        }
        for (n in news) sure[n.f]?.let { n.dots = it.dots }
        fun New.heads() = listOfNotNull(headY) + extra.map { it.first }

        fun nearestOld(x: Float, y: Float, dx: Float, rests: Boolean = false) = onPage.filter { (rests || it.heads.isNotEmpty()) && abs(it.x + .6f - x) < dx && y > it.top - 5 && y < it.bottom + 5 }
            .minByOrNull { abs(it.x + .6f - x) + if (y < it.top - 2.5f || y > it.bottom + 2.5f) 1f else 0f }
        fun nearestNew(x: Float, y: Float, dx: Float, rests: Boolean = false) = news.filter { (rests || it.headY != null) && abs(it.x - x) < dx && y > it.f.y0 - 5 && y < it.f.y1 + 5 }.minByOrNull { abs(it.x - x) }

        // ---- 2. modificadores de notas novas ----
        val later = mutableListOf<Found>()
        val loners = mutableListOf<Found>()         // acidentes sem nota ao lado
        fun middle(f: Found) = if (f.kind == "Flat") f.y1 - min(.7f, (f.y1 - f.y0) * .3f) else f.cy
        for (f in found) {
            if (NOTE[f.kind] != null || REST[f.kind] != null || f.kind == "Notehead" || f.kind == "Whole-Half-Rest") continue
            when (f.kind) {
                Found.BEAM -> {
                    val hit = news.filter { it.headY != null && it.stemX > f.x0 - .6f * hand && it.stemX < f.x1 + .6f * hand && f.cy > it.f.y0 - 2.5f * hand && f.cy < it.f.y1 + 2.5f * hand }
                    hit.forEach { it.flags++ }
                    val olds = anchors.filter { it.x > f.x0 - .9f && it.x < f.x1 + .9f && f.cy > min(it.tipY, it.headY) - 1.5f && f.cy < max(it.tipY, it.headY) + 1.5f }
                    if (hit.isEmpty() && olds.isEmpty()) rejected += f
                    attempt(f) { for (a in olds) edits.find(out, a.id)?.let { l -> val d = out.event(l).dur
                        d.base.shorter?.takeIf { d.base.ordinal >= Base.QUARTER.ordinal }?.let { out = edits.setDuration(out, a.id, it, d.dots); touched += a.id } } }
                }
                "Sharp", "Flat", "Natural", "Double-Sharp" -> {
                    val y = middle(f)
                    val n = news.filter { n -> n.x - f.x1 > -.4f && n.x - f.x1 < 3f && n.heads().any { abs(it - y) < 1.1f } }.minByOrNull { it.x }
                    val alter = ALTER.getValue(f.kind)
                    val o = onPage.filter { it.heads.isNotEmpty() && it.x - f.x1 > -.6f && it.x - f.x1 < 3f && it.heads.any { h -> abs(h.y - y) < 1.1f } }.minByOrNull { it.x }
                    if (n != null && (o == null || n.x <= o.x)) n.alters += y to alter
                    else if (o != null) { out = edits.setAlter(out, setOf(o.id), alter, o.heads.minBy { abs(it.y - y) }.diatonic); touched += o.id }
                    else if (f.kind == "Double-Sharp") rejected += f
                    else loners += f
                }
                "Dot" -> {
                    val n = news.filter { n -> f.cx - n.x > .55f * hand && f.cx - n.x < 1 + 1.9f * hand && (n.headY == null || n.heads().any { abs(it - f.cy) < .6f + .5f * hand }) }.maxByOrNull { it.x }
                    val o = dotted(f.cx, f.cy)
                    val an = nearestNew(f.cx, f.cy, .8f); val ao = nearestOld(f.cx, f.cy, .8f)
                    when {
                        n != null && (o == null || n.x >= (last[o]?.x ?: layout.events.getValue(o).x)) -> n.dots++
                        o != null -> attempt(f) { val d = out.event(edits.find(out, o)!!).dur; out = edits.setDuration(out, o, d.base, d.dots + 1); touched += o }
                        an != null -> an.arts += Articulation.STACCATO
                        ao != null -> { out = edits.toggleArticulation(out, setOf(ao.id), Articulation.STACCATO); touched += ao.id }
                        else -> rejected += f
                    }
                }
                "Accent", "Marcato", "Fermata", Found.LINE -> {
                    // linha curta: tenuto perto da cabeça; suplementar (ignorada) se cruza a cabeça ou fica entre ela e a pauta
                    val a = when (f.kind) { "Accent" -> Articulation.ACCENT; "Marcato" -> Articulation.MARCATO; "Fermata" -> Articulation.FERMATA; else -> Articulation.TENUTO }
                    val rests = a == Articulation.FERMATA
                    val n = nearestNew(f.cx, f.cy, 1.5f, rests); val o = nearestOld(f.cx, f.cy, 1.5f, rests)
                    if (f.kind == Found.LINE) {
                        val ys = n?.heads() ?: o?.heads?.map { it.y }
                        val s = top(f.cy)
                        val ledger = ys != null && (f.cy < s - .5f || f.cy > s + 4.5f) && ys.any { h -> abs(h - f.cy) < .45f || (if (f.cy < s) h < f.cy else h > f.cy) }
                        if (ys == null) { rejected += f; continue }
                        if (ledger) continue
                    }
                    if (n != null && (o == null || abs(n.x - f.cx) <= abs(o.x + .6f - f.cx))) n.arts += a
                    else if (o != null) { out = edits.toggleArticulation(out, setOf(o.id), a); touched += o.id }
                    else rejected += f
                }
                else -> later += f
            }
        }

        // claves desta leva, com a pauta em que foram escritas
        val clefsNow = later.filter { it.kind.endsWith("-Clef") }.map { f -> val (sys, sp) = layout.staffAt(page, f.cy)!!
            val c = when (f.kind) { "G-Clef" -> Clef(Sign.G, octave = layout.clefAt(sys, sp, f.cx).takeIf { it.sign == Sign.G }?.octave ?: 0); "F-Clef" -> Clef.BASS
                else -> Clef(Sign.C, (5 - (f.cy - sp.y).roundToInt()).coerceIn(1, 5)) }
            Triple(f, sp, c) }

        // ---- 3. inserção, compasso a compasso, da esquerda para a direita ----
        fun measureAt(x: Float, y: Float): Triple<SystemPos, StaffPos, MeasurePos> {
            val (sys, sp) = layout.staffAt(page, y)!!
            return Triple(sys, sp, sys.measures.lastOrNull { it.x0 <= x } ?: sys.measures[0])
        }
        fun New.value(): Duration {
            val b = if (headY == null) base else Base.entries.getOrNull(max(base.ordinal, if (flags > 0) Base.QUARTER.ordinal + flags else 0)) ?: Base.N64
            return Duration(b, min(dots, 2).coerceAtMost(Base.N64.ordinal - b.ordinal))
        }
        val home = home(news.map { n -> val (sys, sp, mp) = measureAt(n.x, n.headY ?: n.f.cy); Placed(n.x, n.stemX, n.value().ticks, sys, sp, mp) }, out, voice, layout, hand, found.filter { it.kind == Found.BEAM })
            .let { l -> news.withIndex().associate { (i, n) -> n to l[i] } }
        for ((_, group) in news.groupBy { n -> home.getValue(n).let { Triple(it.sp.part, it.sp.staff, it.mp.index) } }) {
            // Sinais que caem no fim de um compasso alteram os índices, por isso tudo é relido de [out].
            for (n in group.sortedBy { it.x }) {
                val (sp, mp) = home.getValue(n).let { it.sp to it.mp }
                // vale a clave escrita agora à esquerda da nota ou, sem ela, a última desenhada
                val sys = layout.systems.first { it.page == page && sp in it.staves }
                val clefTop = (clefsNow.filter { (f, s, _) -> s === sp && f.cx < n.x }.maxByOrNull { it.first.cx }?.third ?: layout.clefAt(sys, sp, n.x)).let { layout.topAt(sys, sp, n.x, it) }
                fun pitch(y: Float, l: Loc): Pitch {
                    val d = clefTop - ((y - sp.y) * 2).roundToInt()
                    val a = n.alters.minByOrNull { abs(it.first - y) }?.takeIf { abs(it.first - y) < 1.1f }?.second
                    return Pitch.ofDiatonic(d, a ?: edits.defaultAlter(out, l, d))
                }
                attempt(n.f) {
                    val l0 = Loc(sp.part, sp.staff, mp.index, voice, 0)
                    val evs = out.voice(l0)
                    // coluna já ocupada por nota: acrescenta ao acorde
                    val same = if (n.headY == null) null else evs.firstOrNull { e -> !e.isRest && layout.events[e.id]?.let { abs(it.x + .6f - n.x) < .6f + .35f * min(1f, hand) } == true }
                        ?: group.firstOrNull { it.id != 0L && it.headY != null && abs(it.x - n.x) < .8f * min(1f, hand) && it !== n }?.let { g -> evs.firstOrNull { it.id == g.id } }
                    if (same != null) {
                        val l = l0.copy(index = evs.indexOf(same))
                        for (y in n.heads()) out = edits.toggleNote(out, same.id, pitch(y, l))
                        n.id = same.id; touched += same.id
                        return@attempt
                    }
                    val index = evs.indexOfLast { e -> (layout.events[e.id]?.takeIf { it.loc.measure == mp.index }?.let { it.x + .6f } ?: news.firstOrNull { it.id == e.id }?.x ?: Float.MAX_VALUE) < n.x } + 1
                    val l = l0.copy(index = index)
                    val notes = n.heads().map { Note(pitch(it, l)) }.distinctBy { it.pitch.diatonic }.sortedBy { it.pitch }
                    val e = Event(newId(), n.value(), notes, n.arts.toSet())
                    // em cima de uma pausa, a figura toma o lugar dela
                    val rest = evs.firstOrNull { r -> r.isRest && layout.events[r.id]?.let { abs(it.x + .6f - n.x) < .6f + .35f * min(1f, hand) } == true }
                    out = rest?.let { edits.over(out, it.id, e) } ?: edits.insert(out, l, e)
                    n.id = e.id; touched += e.id
                }
                if (n.id == 0L) n.failed = true
            }
        }

        // ---- 4. sinais que dependem de notas já inseridas ou do compasso ----
        fun nearest(x: Float, y: Float, dx: Float, rests: Boolean = true): Long? {
            val a = news.filter { it.id != 0L && (rests || it.headY != null) && abs(y - (it.headY ?: it.f.cy)) < 9 }.map { it.id to abs(it.x - x) }
            val b = onPage.filter { (rests || it.heads.isNotEmpty()) && y > it.top - 6 && y < it.bottom + 6 }.map { it.id to abs(it.x + .6f - x) }
            return (a + b).filter { it.second < dx }.minByOrNull { it.second }?.first
        }
        val letters = later.filter { it.kind.startsWith("Letter-") }.sortedBy { it.x0 }.toMutableList()
        while (letters.isNotEmpty()) {
            val word = mutableListOf(letters.removeAt(0))
            while (true) { val nx = letters.firstOrNull { it.x0 - word.last().x1 < 1.3f && abs(it.cy - word.last().cy) < 1.8f } ?: break; word += nx; letters -= nx }
            val s = word.joinToString("") { it.kind.takeLast(1) }
            val d = Dynamic.entries.firstOrNull { it.name == s }
            val id = nearest(word[0].cx, word[0].cy, 3f)
            if (d != null && id != null) { out = edits.setDynamic(out, setOf(id), d); touched += id } else rejected += word
        }
        /** Compasso e instante em que entra uma clave: antes da primeira figura à direita dela. */
        fun moment(f: Found, mp: MeasurePos, sp: StaffPos, s: Score): Pair<Int, Int> {
            val cap = s.capacity(mp.index); var end = 0; var next: Int? = null
            for (v in s.bar(sp.part, sp.staff, mp.index).voices) { var t = 0
                for (e in v) { val x = news.firstOrNull { it.id == e.id }?.x ?: layout.events[e.id]?.let { it.x + .6f }
                    if (x != null && x > f.cx) { next = min(next ?: t, t); break }
                    t += e.ticks }
                end = max(end, t) }
            // compasso vazio: o tempo em que a clave começa; perto do início, vale desde a barra
            val beat = s.times[mp.index].beat
            val tick = next ?: if (end > 0) end else ((f.x0 - mp.contentX) / (mp.x1 - mp.contentX) * cap / beat).toInt().coerceAtLeast(0) * beat
            return if (tick < cap) mp.index to tick else if (mp.index + 1 < s.measures.size) mp.index + 1 to 0 else throw EditException("Não há compasso depois desta clave")
        }
        // dois ou mais acidentes seguidos, sem nota ao lado, na ordem de uma armadura
        for (row in loners.sortedBy { it.x0 }.fold(mutableListOf<MutableList<Found>>()) { l, f -> val p = l.lastOrNull()?.last()
            if (p != null && p.kind == f.kind && f.x0 - p.x1 < 1.6f * max(1f, hand) && layout.staffAt(page, p.cy)!!.second === layout.staffAt(page, f.cy)!!.second) l.last() += f else l += mutableListOf(f); l }) {
            val (_, sp, mp) = measureAt(row[0].cx, row[0].cy); val sys = layout.systems.first { it.page == page && sp in it.staves }
            val top = (clefsNow.filter { it.second === sp && it.first.cx < row[0].cx }.maxByOrNull { it.first.cx }?.third ?: layout.clefAt(sys, sp, row[0].cx)).top
            val order = if (row[0].kind == "Flat") listOf(6, 2, 5, 1, 4, 0, 3) else listOf(3, 0, 4, 1, 5, 2, 6)
            val right = row.withIndex().count { (i, f) -> i < 7 && (top - ((middle(f) - sp.y) * 2).roundToInt()).mod(7) == order[i] }
            val part = out.parts[sp.part]; val m = target(row[0], mp, layout, sp, out)
            val key = if (row[0].kind == "Natural") 0.takeIf { row.size >= 2 && m > 0 && abs(out.writtenKey(part, m - 1)) == row.size }
                else (-7..7).sortedBy { abs(it) }.firstOrNull { (if (out.concert) it else part.inst.writtenKey(it)) == if (row[0].kind == "Flat") -row.size else row.size }?.takeIf { row.size >= 2 && right * 2 >= row.size }
            if (key == null || part.inst.drums) rejected += row else out = edits.setKey(out, m, key)
        }
        // duas linhas juntas são barra dupla (no último compasso, a final); três ou mais, com a grossa cheia de traços, são a final
        for (l in later.filter { it.kind == "Barline" }.sortedBy { it.cx }.fold(mutableListOf<MutableList<Found>>()) { l, f -> val p = l.lastOrNull()?.last()
            if (p != null && f.cx - p.cx < 1.5f * max(1f, hand) && min(f.y1, p.y1) > max(f.y0, p.y0)) l.last() += f else l += mutableListOf(f); l }.filter { it.size > 1 }) {
            later -= l.toSet()
            val (_, _, mp) = measureAt(l[0].cx, l[0].cy); val m = if (mp.index > 0 && l[0].cx - mp.x0 < 1.5f) mp.index - 1 else mp.index
            out = edits.editMeasure(out, m) { it.copy(barline = if (l.size > 2 || m == out.measures.size - 1) Barline.FINAL else Barline.DOUBLE) }
        }
        for (f in later) attempt(f) {
            val (_, sp, mp) = measureAt(f.cx, f.cy)
            when (f.kind) {
                Found.ARC -> {
                    val a = nearest(f.x0, f.cy, 1.8f, false); val b = nearest(f.x1, f.cy, 1.8f, false)
                    if (a == null || b == null || a == b) { rejected += f; return@attempt }
                    val la = edits.find(out, a)!!; val lb = edits.find(out, b)!!
                    val ea = out.event(la); val eb = out.event(lb)
                    val adjacent = la.copy(index = la.index + 1) == lb || lb.index == 0 && lb.measure == la.measure + 1 && la.index == out.voice(la).lastIndex
                    if (adjacent && ea.notes.any { n -> eb.notes.any { it.pitch == n.pitch } }) out = edits.toggleTie(out, setOf(a))
                    else out = edits.toggleSpan(out, setOf(a, b), SpanType.SLUR)
                }
                Found.CRESC, Found.DIM -> {
                    val a = nearest(f.x0, f.cy, 4f); val b = nearest(f.x1, f.cy, 4f)
                    if (a == null || b == null || a == b) { rejected += f; return@attempt }
                    out = edits.toggleSpan(out, setOf(a, b), if (f.kind == Found.CRESC) SpanType.CRESCENDO else SpanType.DIMINUENDO)
                }
                "Digit-3" -> {
                    val mid = nearest(f.cx, f.cy, 2f) ?: run { rejected += f; return@attempt }
                    val l = edits.find(out, mid)!!; val v = out.voice(l)
                    // o grupo de três figuras cujo centro está sob o algarismo
                    val ok = listOf(l.index - 1, l.index, l.index - 2).filter { it >= 0 }.any { s -> (1..3).reversed().any { n ->
                        s + n <= v.size && runCatching { edits.toggleTuplet(out, v.subList(s, s + n).map { it.id }.toSet(), 3, 2) }.getOrNull()?.also { out = it } != null } }
                    if (!ok) throw EditException("Não encontrei três figuras iguais para a tercina")
                }
                "G-Clef", "F-Clef", "C-Clef" -> {
                    val (m, tick) = moment(f, mp, sp, out)
                    out = edits.setClef(out, sp.part, sp.staff, m, clefsNow.first { it.first === f }.third, tick)
                }
                "Barline" -> {
                    // haste escrita depois de uma pausa, quando a cabeça já virou nota: semibreve passa a mínima, semínima já tem haste
                    fun touches(x: Float, y: Float) = abs(x - f.cx) < 1.3f * max(1f, hand) && min(abs(y - f.y0), abs(y - f.y1)) < .9f * max(1f, hand)
                    val o = last.entries.firstOrNull { (_, w) -> w.page == page && touches(w.x, w.y) }?.key
                        ?: onPage.filter { e -> e.heads.any { touches(e.x + .7f, it.y) } }.minByOrNull { abs(it.x + .7f - f.cx) }?.id
                    val old = o?.let { edits.find(out, it) }?.let(out::event)
                    if (old != null && (old.dur.base == Base.WHOLE || old.dur.base == Base.QUARTER)) {
                        if (old.dur.base == Base.WHOLE) out = edits.setDuration(out, old.id, Base.HALF, old.dur.dots)
                        touched += old.id; return@attempt
                    }
                    if (mp.index == out.measures.size - 1 && (mp.index == 0 || f.cx - mp.x0 > 1.5f)) out = edits.addMeasures(out, out.measures.size)
                    else if (min(abs(f.cx - mp.x1), abs(f.cx - mp.x0)) < 1.5f) {
                        val m = if (abs(f.cx - mp.x1) < 1.5f) mp.index else mp.index - 1
                        if (m >= 0) out = edits.editMeasure(out, m) { it.copy(barline = if (it.barline == Barline.NORMAL) Barline.DOUBLE else Barline.FINAL) }
                    } else throw EditException("Já existe uma barra no fim deste compasso")
                }
                else -> {
                    val t = when (f.kind) { "Common-Time" -> TimeSig(4, 4, true); "Cut-Time" -> TimeSig(2, 2, true)
                        else -> f.kind.removeSuffix("-Time").split("-").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 && f.kind.endsWith("-Time") }?.let { TimeSig(it[0], it[1]) } }
                    if (t != null) out = edits.setTime(out, target(f, mp, layout, sp, out), t)
                    else if (!f.kind.startsWith("Letter-")) rejected += f
                }
            }
        }
        val written = news.filter { it.id != 0L }.associate { it.id to Written(page, it.x, it.headY ?: it.f.cy) }
        val bad = rejected.flatMap { it.strokes }.map { origin[it] }.toSet() +
            news.filter { it.failed }.flatMap { n -> n.f.strokes + n.extra.flatMap { it.second.strokes } }.map { origin[it] }
        if (bad.isNotEmpty() && message == null) message = "Não reconheci parte da escrita"
        return InkResult(out, bad.sorted(), message, touched, found.map { it.kind }, hand, written, groups = found.map { f -> f.strokes.map { origin[it] }.distinct() })
    }

    /** Figura nova e o compasso em que a caneta a pôs. */
    private class Placed(val x: Float, val stemX: Float, val ticks: Int, val sys: SystemPos, val sp: StaffPos, val mp: MeasurePos) { fun at(m: MeasurePos) = Placed(x, stemX, ticks, sys, sp, m) }

    /**
     * A escrita que passa da barra continua no compasso que ainda não encheu: a figura que encosta na barra, a ligada por
     * [beams] a uma de dentro e as que vêm logo em seguida. Só vale enquanto couber e se o compasso seguinte estiver vazio até ali.
     */
    private fun home(l: List<Placed>, s: Score, voice: Int, layout: Layout, hand: Float, beams: List<Found>): List<Placed> {
        val out = l.toMutableList(); val spilled = mutableSetOf<Int>()
        for (i in l.indices.sortedBy { l[it].x }) { val n = l[i]
            val prev = n.sys.measures.lastOrNull { it.index < n.mp.index } ?: continue
            fun mine(m: MeasurePos) = l.indices.filter { it != i && l[it].sp === n.sp && out[it].mp === m && l[it].x < n.x }
            val inside = mine(prev); val before = s.bar(n.sp.part, n.sp.staff, prev.index).voices.getOrElse(voice) { emptyList() }
            val last = inside.maxByOrNull { l[it].x }
            if (before.isEmpty() && last == null || mine(n.mp).isNotEmpty()) continue
            if (before.dropLastWhile { it.isRest }.sumOf { it.ticks } + inside.sumOf { l[it].ticks } + n.ticks > s.capacity(prev.index)) continue
            if (s.bar(n.sp.part, n.sp.staff, n.mp.index).voices.flatten().any { e -> layout.events[e.id]?.let { it.x < n.x } == true }) continue
            fun on(b: Found, x: Float) = x > b.x0 - .6f * hand && x < b.x1 + .6f * hand
            if (n.x - n.mp.x0 < .75f * hand.coerceIn(.8f, 1.2f) || last != null && (beams.any { on(it, l[last].stemX) && on(it, n.stemX) } || last in spilled && n.x - l[last].x < 3.2f * hand)) { out[i] = n.at(prev); spilled += i }
        }
        return out
    }

    /** Sinal escrito depois da música do compasso vale para o compasso seguinte. */
    private fun target(f: Found, mp: MeasurePos, layout: Layout, sp: StaffPos, s: Score): Int {
        val after = s.bar(sp.part, sp.staff, mp.index).voices.flatten().any { e -> layout.events[e.id]?.let { it.loc.measure == mp.index && it.x < f.cx } == true }
        return if (after && f.cx > (mp.contentX + mp.x1) / 2 && mp.index + 1 < s.measures.size) mp.index + 1 else mp.index
    }

    /** Tamanho da letra pelos traços: hastes de 3,5 espaços, corrigidas pelas cabeças, porque num acorde ou grupo a haste é mais comprida. */
    private fun guess(strokes: List<Stroke>): Float? {
        fun List<Float>.mid() = if (isEmpty()) null else sorted()[size / 2]
        val stem = strokes.filter { it.h > 1.9f && it.w < it.h * .7f || it.h > 3.4f * SMALL && it.w < it.h * .3f }.map { it.h }.mid() ?: return null
        val head = strokes.filter { max(it.w, it.h) in max(min(.4f, .115f * stem), .08f * stem)..0.6f * stem && it.h > .2f * it.w && it.h < 2.2f * it.w }.map { max(it.w, it.h) / 1.2f }.mid()
        return (stem / 3.5f).let { if (head == null) it else it.coerceIn(.8f * head, 1.25f * head) }.coerceIn(SMALL, 2.5f)
    }

    private fun scratch(s: Stroke, evs: List<EventPos>, layout: Layout, page: Int): Set<Mark>? {
        if (s.w < 2.2f || s.length < s.w * 4) return null
        var turns = 0; var dir = 0; var ext = s.xs[0]
        for (x in s.xs) {
            if (dir >= 0 && x > ext || dir <= 0 && x < ext) { if (dir == 0) dir = if (x > ext) 1 else -1; ext = x }
            else if (abs(x - ext) > .8f) { turns++; dir = -dir; ext = x }
        }
        if (turns < 5) return null
        // a clave de sol também dá muitas voltas; tomada por rabisco, apagaria as notas vizinhas
        if (net.classify(listOf(s.scale(1 / knownHand)))[SymbolNet.CLASSES.indexOf("G-Clef")] > .5f) return null
        val notes = evs.flatMap { e -> if (e.heads.isEmpty()) listOfNotNull(Mark.Whole(e.id).takeIf { e.x + .6f in s.x0 + .3f..s.x1 - .3f && (e.top + e.bottom) / 2 in s.y0 - .5f..s.y1 + .5f })
            else e.heads.filter { it.x + .6f in s.x0 + .3f..s.x1 - .3f && it.y in s.y0 - .5f..s.y1 + .5f }.map { Mark.Head(e.id, it.diatonic) } }
        // haste e barra de ligação caem no rabisco de quem apaga só a cabeça; a barra de compasso, no de quem apaga a última nota
        val rest = layout.marksIn(page, s.x0, s.y0, s.x1, s.y1).filter { it !is Mark.Whole && it !is Mark.Head && (notes.isEmpty() || it !is Mark.Flag && it !is Mark.Bar) }
        return (notes + rest).toSet().ifEmpty { null }
    }

    /** Cabeça e haste escritas longe demais uma da outra para o agrupamento: junta a haste solta à cabeça na sua ponta. */
    private fun join(l: List<Found>): List<Found> {
        val out = l.toMutableList()
        for (b in l) if (b.kind == "Barline" && b.y1 - b.y0 in 3f * SMALL..12f) {
            val k = ((b.y1 - b.y0) / 3.5f).coerceIn(SMALL, 2.5f)
            fun gap(f: Found) = max(f.x0 - b.cx, b.cx - f.x1)
            fun end(f: Found) = listOf(b.y0, b.y1).any { it > f.y0 - .6f * k && it < f.y1 + .6f * k }
            val h = out.filter { (it.kind == "Whole-Note" || it.kind == "Notehead" || it.kind == "Dot" && it.x1 - it.x0 > .35f * k && gap(it) < .3f * k) && gap(it) < .8f * k && end(it) }.minByOrNull(::gap) ?: continue
            out -= h; out -= b
            out += Found(if (h.kind == "Whole-Note") "Half-Note" else "Quarter-Note", h.strokes + b.strokes, min(h.p, b.p), min(h.x0, b.x0), min(h.y0, b.y0), max(h.x1, b.x1), max(h.y1, b.y1))
        }
        return out.sortedBy { it.x0 }
    }

    private companion object {
        /** Segurança mínima para aceitar uma cifra. */
        const val SURE = .3f
        /** Menor letra aceita, em relação à haste de 3,5 espaços. */
        const val SMALL = .35f
        const val CHORD = "Cifra"
        val NOTE = mapOf("Whole-Note" to Base.WHOLE, "Half-Note" to Base.HALF, "Quarter-Note" to Base.QUARTER, "Eighth-Note" to Base.EIGHTH,
            "Sixteenth-Note" to Base.N16, "Thirty-Two-Note" to Base.N32, "Sixty-Four-Note" to Base.N64)
        val REST = mapOf("Quarter-Rest" to Base.QUARTER, "Eighth-Rest" to Base.EIGHTH, "Sixteenth-Rest" to Base.N16, "Thirty-Two-Rest" to Base.N32, "Sixty-Four-Rest" to Base.N64)
        val ALTER = mapOf("Sharp" to 1, "Flat" to -1, "Natural" to 0, "Double-Sharp" to 2)
    }
}
