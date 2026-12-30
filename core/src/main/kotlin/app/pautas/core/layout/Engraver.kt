package app.pautas.core.layout

import app.pautas.core.model.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Motor de gravação: transforma [Score] em páginas de primitivas.
 *
 * 1. mede cada compasso (colunas de ataques comuns a todas as pautas);
 * 2. quebra em sistemas e justifica; 3. desenha cada pauta em coordenadas próprias;
 * 4. empilha pautas e sistemas conforme a altura realmente ocupada.
 */
class Engraver(private val score: Score, private val only: Int? = null) {
    private class Acc(val alter: Int, val y: Float, val x: Float, val diatonic: Int, val courtesy: Boolean = false)
    private class Chord(
        val e: Event, val loc: Loc, val tick: Int, val ys: FloatArray, var up: Boolean, val flip: BooleanArray, val accs: List<Acc>, val graces: List<Acc>,
    ) {
        var x = 0f
        /** Recuo para não cobrir a outra voz. */
        var dx = 0f
        var tip = 0f
        var beamed = false
        var top = 0f
        var bottom = 0f
        val flags get() = if (e.isRest) 0 else e.dur.base.flags
        val hasStem get() = !e.isRest && e.dur.base != Base.WHOLE
        val stemX get() = if (up) x + HEAD - .06f else x + .06f
        private val body get() = max(accs.maxOfOrNull { -it.x } ?: 0f, if (!up && flip.any { it }) HEAD else 0f)
        /** Apoggiaturas: [Acc.x] conta a partir daqui para a esquerda; a sozinha tem bandeirola. */
        val graceX get() = x - body - if (graces.size == 1) .75f else .45f
        val left get() = body + if (graces.isEmpty()) 0f else (if (graces.size == 1) .75f else .45f) + graces.maxOf { -it.x } + .7f
        /** Largura da sílaba mais larga. */
        val words = e.lyrics.maxOfOrNull { it.removeSuffix("-").length * LYRIC * .5f + .5f } ?: 0f
        val right get() = dx + (if (e.isRest) 1.3f else HEAD) + (if (up && flip.any { it }) HEAD else 0f) + e.dur.dots * .6f +
            (if (flags > 0 && up && !beamed) .9f else 0f)
    }

    private class StaffRef(val part: Int, val staff: Int, val s: Staff, val p: Part)
    private class Cell(val chords: List<Chord>, val groups: List<List<Chord>>)
    private class Measured(val cells: List<Cell>, val ticks: IntArray, val offs: FloatArray, val width: Float)

    private val staves = score.parts.flatMapIndexed { i, p ->
        if (only != null && only != i) emptyList() else p.staves.mapIndexed { j, s -> StaffRef(i, j, s, p) }
    }
    private val mm = 1 / score.spaceMm
    private val pageW = (if (score.landscape) 297 else 210) * mm
    private val pageH = (if (score.landscape) 210 else 297) * mm
    private val margin = 13 * mm
    private val events = HashMap<Long, EventPos>()
    private val clefs = mutableListOf<ClefPos>()
    private val ottavas = mutableListOf<OttavaPos>()
    private val drawnOct = mutableListOf<Triple<Int, Int, Pair<Float, Float>>>()
    private val chordById = HashMap<Long, Chord>()

    fun layout(): Layout {
        val pages = mutableListOf(Page(pageW, pageH))
        val systems = mutableListOf<SystemPos>()
        if (staves.isEmpty()) return Layout(pages, systems, events, clefs, ottavas)
        val measured = measureAll()

        var y = margin
        val title = if (score.title.isEmpty()) null else Text(score.title, pageW / 2, y + 3f, shrink(score.title, 4f, 1f), Align.CENTER, bold = true)
        title?.let { pages[0].prims += it; y += 4.5f }
        only?.let { pages[0].prims += Text(score.parts[it].name, margin, y + 1f, shrink(score.parts[it].name, 2f, .48f)) }
        if (score.composer.isNotEmpty()) pages[0].prims += Text(score.composer, pageW - margin, y + 1f, shrink(score.composer, 1.8f, if (only != null) .48f else 1f), Align.RIGHT)
        if (score.composer.isNotEmpty() || only != null) y += 2.5f
        y += 1.5f

        var from = 0
        while (from < score.measures.size) {
            val names = if (only != null) 0f else staves.maxOf { textWidth(if (from == 0) it.p.short else it.p.inst.abbr, 1.7f) } + 1.8f
            val x0 = margin + names
            val avail = pageW - margin - x0
            val head = headerWidth(from)
            var to = from
            var w = head
            while (to < score.measures.size) {
                val mw = measured[to].width + if (to == from) 0f else prefixWidth(to)
                if (to > from && w + mw > avail) break
                w += mw; to++
            }
            val sys = buildSystem(measured, from, to, x0, avail, head, w, pages.size - 1)
            val height = sys.bottom - sys.top
            if (y + height > pageH - margin && pages.last().prims.isNotEmpty() && systems.any { it.page == pages.size - 1 }) {
                pages += Page(pageW, pageH); y = margin
            }
            val dy = y - sys.top
            sys.prims.forEach { it.shift(dy) }
            pages.last().prims += sys.prims
            val page = pages.size - 1
            systems += SystemPos(page, y, y + height, staves.mapIndexed { i, s -> StaffPos(s.part, s.staff, sys.ys[i] + dy) }, sys.measures)
            sys.clefs.forEach { (si, c) -> clefs += ClefPos(c.part, c.staff, c.measure, c.tick, c.clef, page, c.x, sys.ys[si] + dy, c.scale) }
            drawnOct.forEach { (si, o, x) -> ottavas += OttavaPos(staves[si].part, staves[si].staff, o, page, x.first, x.second, sys.ys[si] + dy) }; drawnOct.clear()
            for (d in score.drawings) if (d.measure in from until to) { val i = staves.indexOfFirst { it.p.id == d.part && it.staff == d.staff }
                if (i >= 0 && d.xs.isNotEmpty()) { val mx = sys.measures[d.measure - from].x0; val my = sys.ys[i] + dy
                    pages.last().prims += Ink(FloatArray(d.xs.size) { d.xs[it] + mx }, FloatArray(d.ys.size) { d.ys[it] + my }, d.pen).also { it.mark = Mark.Drawn(d.id) } } }
            for (m in from until to) measured[m].cells.forEachIndexed { i, c -> for (ch in c.chords) register(ch, page, sys.ys[i] + dy) }
            y += height + 4f
            from = to
        }
        // pautas demais para a folha: a partitura inteira encolhe até o maior sistema caber
        val room = pageH - margin - (systems.firstOrNull()?.top ?: margin); val tall = systems.maxOf { it.bottom - it.top }
        if (tall > room) return Engraver(score.copy(spaceMm = score.spaceMm * (room / tall).coerceIn(.2f, .97f)), only).layout()
        pages.forEachIndexed { i, p -> if (i > 0) p.prims += Text("${i + 1}", pageW / 2, pageH - margin / 2, 1.6f, Align.CENTER) }
        return Layout(pages, systems, events, clefs, ottavas)
    }

    private fun register(c: Chord, page: Int, dy: Float) {
        val top = staves.first { it.part == c.loc.part && it.staff == c.loc.staff }.s.topAt(c.loc.measure, c.tick)
        events[c.e.id] = EventPos(c.e.id, c.loc, c.tick, page, c.x,
            c.ys.mapIndexed { i, y -> HeadPos(top - (y * 2).toInt(), headX(c, i), y + dy) },
            c.top + dy, c.bottom + dy, if (c.hasStem) c.stemX else null, c.tip + dy, c.up, c.x + c.right)
    }

    // ---------------------------------------------------------------- medida

    private fun measureAll(): List<Measured> {
        val tied = HashMap<Int, Set<Int>>()      // (pauta, voz) → diatônicas ligadas vindas do evento anterior
        val odd = HashMap<Int, Map<Int, Int>>()     // pauta → acidentes do compasso anterior, fora da armadura
        return score.measures.indices.map { m ->
            val cells = staves.mapIndexed { si, s -> cell(s, si, m, tied, odd) }
            val cap = score.capacity(m)
            val onsets = java.util.TreeMap<Int, FloatArray>()
            for (c in cells) for (ch in c.chords) {
                val a = onsets.getOrPut(ch.tick) { floatArrayOf(0f, 0f) }
                a[0] = max(a[0], max(ch.left, (ch.words - HEAD) / 2)); a[1] = max(a[1], max(ch.right, (ch.words + HEAD) / 2))
            }
            // a clave no meio do compasso ganha lugar à esquerda da coluna em que começa a valer
            cells.forEachIndexed { i, c -> for (ch in staves[i].s.bars[m].changes) onsets.getOrPut(ch.tick) { floatArrayOf(0f, 0f) }.let { a -> a[0] = max(a[0], leftAt(c, ch.tick) + CLEF) } }
            staves.forEach { s -> for (c in s.s.bars[m].chords) onsets.getOrPut(c.tick) { floatArrayOf(0f, 0f) } }
            val filled = cells.maxOf { c -> c.chords.maxOfOrNull { it.tick + it.e.ticks } ?: 0 }
            val ticks = onsets.keys.toIntArray()
            val ext = onsets.values.toTypedArray()
            val wide = 1 + score.measures[m].wide * .25f
            val blank = max(EMPTY_BAR, room(cap))
            if (ticks.isEmpty()) return@map Measured(cells, ticks, FloatArray(0), blank * wide)
            val offs = FloatArray(ticks.size)
            offs[0] = .9f + ext[0][0]
            // uma cifra só empurra a cifra seguinte da mesma pauta, nunca as notas embaixo dela
            fun clear(from: Int, to: Int) = staves.maxOf { s -> s.s.bars[m].chords.filter { it.tick < to }.maxOfOrNull { c -> ticks.binarySearch(c.tick).let { i -> if (i < from) offs[i] + chordWidth(c.text) + .7f else 0f } } ?: 0f }
            for (i in 1 until ticks.size) {
                offs[i] = offs[i - 1] + max(spring(ticks[i] - ticks[i - 1]), ext[i - 1][1] + ext[i][0] + .35f)
                if (staves.any { s -> s.s.bars[m].chords.any { it.tick == ticks[i] } }) offs[i] = max(offs[i], clear(i, ticks[i]))
            }
            val end = max(filled, ticks.last())
            var w = offs.last() + max(spring(end - ticks.last()), ext.last()[1] + .7f)
            clear(ticks.size, Int.MAX_VALUE).let { if (it > 0) w = max(w, it + 3) }        // depois da última cifra cabe o começo de outra
            // cada pauta começada guarda, até encher, espaço para escrever à mão o que falta
            var open = cells.all { it.chords.isEmpty() }
            for (c in cells) { val l = c.chords.maxByOrNull { it.tick + it.e.ticks } ?: continue; val f = l.tick + l.e.ticks
                if (f >= cap) continue
                open = true
                val i = ticks.binarySearch(l.tick); val at = offs[i] + max(spring(f - l.tick), ext[i][1] + .7f); val need = room(cap - f)
                if (w - at < need) { if (w > at) for (k in offs.indices) if (offs[k] > at) offs[k] = at + (offs[k] - at) * need / (w - at); w = at + need }
            }
            w = max(w, if (open) blank else if (cells.any { it.chords.isEmpty() }) EMPTY_BAR else 6f) * wide
            for (k in 1 until offs.size) offs[k] = offs[0] + (offs[k] - offs[0]) * wide
            Measured(cells, ticks, offs, w)
        }
    }

    /** Quanto as notas da pauta em [tick] avançam para a esquerda da coluna. */
    private fun leftAt(c: Cell, tick: Int) = c.chords.filter { it.tick == tick }.maxOfOrNull { it.left } ?: 0f

    private fun cell(s: StaffRef, si: Int, m: Int, tied: HashMap<Int, Set<Int>>, odd: HashMap<Int, Map<Int, Int>>): Cell {
        val bar = s.s.bars[m]
        val key = score.writtenKey(s.p, m)
        val drums = s.p.inst.drums
        val multi = bar.voices.count { it.isNotEmpty() } > 1
        class Raw(val e: Event, val v: Int, val i: Int, val t: Int)
        val raws = bar.voices.flatMapIndexed { v, evs -> var t = 0; evs.mapIndexed { i, e -> Raw(e, v, i, t).also { t += e.ticks } } }.sortedBy { it.t }
        val state = HashMap<Int, Int>(); val before = if (score.courtesy) odd[si].orEmpty() else emptyMap()
        val chords = raws.map { r ->
            val e = r.e
            val ps = e.notes.map { it.pitch }.sortedDescending()          // de cima para baixo
            val ys = s.s.topAt(m, r.t).let { top -> FloatArray(ps.size) { (top - ps[it].diatonic) / 2f } }
            val up = if (multi) r.v % 2 == 0 else ys.isEmpty() || (ys.first() + ys.last()) / 2 > 2f
            val flip = BooleanArray(ps.size)
            val order = if (up) ps.indices.reversed() else ps.indices
            var prev = -1
            for (i in order) {
                if (prev >= 0 && abs(ps[i].diatonic - ps[prev].diatonic) <= 1 && !flip[prev]) flip[i] = true
                prev = i
            }
            // da nota para a esquerda
            var gx = 0f
            val graces = e.graces.map { p -> p to (!drums && (state.put(p.diatonic, p.alter) ?: keyAlter(p.step, key)) != p.alter) }.asReversed().map { (p, show) ->
                gx -= HEAD * GRACE; val g = Acc(if (show) p.alter else NONE, (s.s.topAt(m, r.t) - p.diatonic) / 2f, gx, p.diatonic); gx -= .3f + if (show) Smufl.accidentalWidth(p.alter) * GRACE + .15f else 0f; g }.asReversed()
            val from = tied[si * 8 + r.v].orEmpty()
            val polite = HashSet<Int>()
            val need = if (drums) emptyList() else ps.indices.filter { i ->
                val p = ps[i]
                if (p.diatonic in from && r.i == 0) return@filter false
                val was = state.put(p.diatonic, p.alter)
                if ((was ?: keyAlter(p.step, key)) != p.alter) true
                else (was == null && before[p.diatonic].let { it != null && it != p.alter }).also { if (it) polite += i }
            }
            tied[si * 8 + r.v] = e.notes.filter { it.tie }.map { it.pitch.diatonic }.toSet()
            // Acidentes em colunas para não colidirem.
            val cols = mutableListOf<Float>()
            val base = if (!up && flip.any { it }) -HEAD else 0f
            val accs = need.map { i ->
                var c = cols.indexOfFirst { ys[i] - it >= 2.9f }
                if (c < 0) { cols += ys[i]; c = cols.lastIndex } else cols[c] = ys[i]
                Acc(ps[i].alter, ys[i], base - .25f - Smufl.accidentalWidth(ps[i].alter) - c * 1.15f - if (i in polite) .4f else 0f, ps[i].diatonic, i in polite)
            }
            Chord(e, Loc(s.part, s.staff, m, r.v, r.i), r.t, ys, up, flip, accs, graces).also { chordById[e.id] = it }
        }
        odd[si] = state.filter { (d, a) -> keyAlter(d.mod(7), key) != a }
        // cabeças de vozes diferentes que se cobririam: a voz de número maior vai para o lado, menos no uníssono de hastes opostas
        for (c in chords) if (multi && !c.e.isRest) for (o in chords) if (o.tick == c.tick && !o.e.isRest && o.loc.voice < c.loc.voice &&
            c.ys.any { y -> o.ys.any { abs(it - y) < .8f && !(it == y && o.up != c.up && o.e.dur == c.e.dur) } }) c.dx = max(c.dx, o.dx + HEAD + .15f)
        val beat = score.times[m].beat
        val groups = mutableListOf<MutableList<Chord>>()
        val pick = score.measures[m].length?.let { (score.times[m].ticks - it).coerceAtLeast(0) } ?: 0
        for (v in bar.voices.indices) {
            var cur: MutableList<Chord>? = null
            var k: Any? = null
            for (c in chords) {
                if (c.loc.voice != v) continue
                val nk: Any = c.e.dur.tuplet?.id?.let { "t$it" } ?: ((c.tick + pick) / beat)
                if (c.flags == 0) cur = null
                else if (cur != null && nk == k) cur.add(c)
                else { cur = mutableListOf(c); groups += cur }
                k = nk
            }
        }
        val real = groups.filter { it.size > 1 }
        for (g in real) {
            val up = if (multi) g[0].up else g.sumOf { ((it.ys.first() + it.ys.last()) / 2 - 2).toDouble() } > 0
            for (c in g) { c.beamed = true; if (c.up != up) { c.up = up; refl(c) } }
        }
        return Cell(chords, real)
    }

    /** Refaz o lado das segundas quando a barra de ligação inverte a haste. */
    private fun refl(c: Chord) {
        c.flip.fill(false)
        val order = if (c.up) c.ys.indices.reversed() else c.ys.indices
        var prev = -1
        for (i in order) { if (prev >= 0 && abs(c.ys[i] - c.ys[prev]) <= .5f && !c.flip[prev]) c.flip[i] = true; prev = i }
    }

    /** Largura para escrever à mão figuras que somem [ticks]: num só tempo cabem quatro semicolcheias. */
    private fun room(ticks: Int) = 5 + 3f * ticks / TPQ

    private fun spring(ticks: Int) = if (ticks <= 0) 0f else 3.5f * (ticks.toFloat() / TPQ).pow(.6f)

    private fun headerWidth(m: Int): Float = 3.6f + staves.maxOf { keyWidth(score.writtenKey(it.p, m)) } +
        (if (showsTime(m)) 2.6f else 0f) + (if (score.measures[m].repeatStart) 1.4f else 0f)

    private fun showsTime(m: Int) = m == 0 || score.measures[m].time != null && score.times[m] != score.times[m - 1]
    private fun keyChange(s: StaffRef, m: Int) = m > 0 && score.writtenKey(s.p, m) != score.writtenKey(s.p, m - 1)
    private fun keyWidth(k: Int) = if (k == 0) 0f else abs(k) * 1f + .7f

    /** Largura dos símbolos de mudança no meio do sistema. */
    private fun prefixWidth(m: Int): Float {
        var w = 0f
        if (staves.any { it.s.bars[m].clef != null }) w += 3f
        val k = staves.filter { keyChange(it, m) }
        if (k.isNotEmpty()) w += k.maxOf { keyWidth(score.writtenKey(it.p, m).let { n -> if (n == 0) score.writtenKey(it.p, m - 1) else n }) } + .3f
        if (showsTime(m)) w += 2.6f
        if (score.measures[m].repeatStart) w += 1.2f
        return w
    }

    /** Marca o que [f] desenha como parte do símbolo [k]. */
    private inline fun MutableList<Prim>.tag(k: Mark, f: () -> Unit) { val n = size; f(); for (i in n until size) if (this[i].mark == null) this[i].mark = k }

    // ---------------------------------------------------------------- sistema

    private class Sys(val prims: List<Prim>, val ys: List<Float>, val measures: List<MeasurePos>, val clefs: List<Pair<Int, ClefPos>>, val top: Float, val bottom: Float)

    private fun buildSystem(all: List<Measured>, from: Int, to: Int, x0: Float, avail: Float, head: Float, natural: Float, page: Int): Sys {
        val fixed = head + (from + 1 until to).sumOf { prefixWidth(it).toDouble() }.toFloat()
        val last = to == score.measures.size
        var k = (avail - fixed) / (natural - fixed)
        if (last && k > 1.35f) k = 1.35f
        val measures = mutableListOf<MeasurePos>()
        var x = x0
        for (m in from until to) {
            val cx = x + if (m == from) head else prefixWidth(m)
            val md = all[m]
            val x1 = cx + md.width * k
            // Só o espaço entre colunas estica; o recuo inicial fica fixo.
            val xs = FloatArray(md.offs.size) { cx + md.offs[0] + (md.offs[it] - md.offs[0]) * (md.width * k - md.offs[0]) / (md.width - md.offs[0]) }
            measures += MeasurePos(m, x, cx, x1, md.ticks, xs)
            x = x1
        }
        val drawn = mutableListOf<Pair<Int, ClefPos>>()
        val per = staves.indices.map { si -> drawStaff(si, all, measures) { drawn += si to it } }
        // empilha as pautas pela altura ocupada
        val ys = mutableListOf<Float>()
        var prevBottom = 0f
        per.forEachIndexed { i, ps ->
            val top = min(0f, ps.minOf { it.top })
            ys += if (i == 0) 0f else {
                val same = staves[i].part == staves[i - 1].part
                max(ys[i - 1] + if (same) 10f else 9.5f, prevBottom - top + .8f)
            }
            ps.forEach { it.shift(ys[i]) }
            prevBottom = max(ys[i] + 4f, ps.maxOf { it.bottom })
        }
        val prims = per.flatten().toMutableList()
        prims += Text("${from + 1}", x0, -1.6f, 1.2f).takeIf { from > 0 } ?: Text("", x0, 0f, 1f)
        frame(prims, ys, measures, x0, from == 0)
        return Sys(prims, ys, measures, drawn, min(-1f, prims.minOf { it.top }), prims.maxOf { it.bottom })
    }

    /** Barras de compasso, chaves, colchetes e nomes. */
    private fun frame(out: MutableList<Prim>, ys: List<Float>, ms: List<MeasurePos>, x0: Float, first: Boolean) {
        val end = ys.last() + 4
        if (staves.size > 1) out += Line(x0, ys[0], x0, end, .16f)
        // grupos de pautas com barra contínua: mesma parte ou mesma família
        val groups = mutableListOf<IntRange>()
        var a = 0
        for (i in 1..staves.size) {
            val joined = i < staves.size && (staves[i].part == staves[i - 1].part ||
                staves[i].p.inst.family == staves[i - 1].p.inst.family && staves[i].p.staves.size == 1 && staves[i - 1].p.staves.size == 1 &&
                staves[i].p.inst.family != Family.VOICE)
            if (!joined) { groups += a until i; a = i }
        }
        for (g in groups) {
            val t = ys[g.first]; val b = ys[g.last] + 4
            if (g.count() > 1) {
                if (staves[g.first].part == staves[g.last].part) out += Glyph(0xE000, x0 - 1.2f, b, 0, (b - t) / 4f)
                else {
                    out += Line(x0 - .7f, t - .2f, x0 - .7f, b + .2f, .45f)
                    out += Glyph(0xE003, x0 - .92f, t - .2f); out += Glyph(0xE004, x0 - .92f, b + .2f)
                }
            }
            for (m in ms) {
                val info = score.measures[m.index]
                val x = m.x1
                out.tag(Mark.Bar(m.index)) { if (info.repeatEnd || info.barline == Barline.FINAL) {
                    out += Line(x - .25f, t, x - .25f, b, .5f); out += Line(x - .85f, t, x - .85f, b, .16f)
                } else {
                    out += Line(x - .08f, t, x - .08f, b, .16f)
                    if (info.barline == Barline.DOUBLE) out += Line(x - .55f, t, x - .55f, b, .16f)
                } }
                if (info.repeatStart) out.tag(Mark.Repeat(m.index)) {
                    out += Line(m.contentX - 1.1f, t, m.contentX - 1.1f, b, .5f); out += Line(m.contentX - .55f, t, m.contentX - .55f, b, .16f)
                }
                for (i in g) for (d in listOf(1.5f, 2.5f)) {
                    if (info.repeatEnd) out += Glyph(Smufl.DOT, x - 1.55f, ys[i] + d)
                    if (info.repeatStart) out += Glyph(Smufl.DOT, m.contentX - .3f, ys[i] + d)
                }
            }
        }
        if (only == null) staves.groupBy { it.part }.values.forEach { l ->
            val i = staves.indexOf(l.first()); val j = staves.indexOf(l.last())
            out += Text(if (first) l[0].p.short else l[0].p.inst.abbr, x0 - 1.6f, (ys[i] + ys[j]) / 2 + 2.6f, 1.7f, Align.RIGHT)
        }
        for (m in ms) score.measures[m.index].volta?.let { v ->
            val y = min(-3f, out.minOf { it.top } + 0f).coerceAtLeast(-9f)
            out += Line(m.x0 + .3f, y, m.x1 - .3f, y, .14f); out += Line(m.x0 + .3f, y, m.x0 + .3f, y + 1.6f, .14f)
            if (score.measures[m.index].repeatEnd) out += Line(m.x1 - .3f, y, m.x1 - .3f, y + 1.6f, .14f)
            out += Text("$v.", m.x0 + .9f, y + 1.5f, 1.5f)
        }
    }

    // ---------------------------------------------------------------- pauta

    private fun drawStaff(si: Int, all: List<Measured>, ms: List<MeasurePos>, placed: (ClefPos) -> Unit): MutableList<Prim> {
        val s = staves[si]
        val out = mutableListOf<Prim>()
        fun clef(c: Clef, m: Int, tick: Int, x: Float, scale: Float) {
            out.tag(Mark.ClefAt(s.part, s.staff, m, tick)) { out += Glyph(Smufl.clef(c), x, if (c.sign == Sign.PERCUSSION) 2f else 5f - c.line, 0, scale) }
            placed(ClefPos(s.part, s.staff, m, tick, c, 0, x, 0f, scale))
        }
        for (l in 0..4) out += Line(ms[0].x0, l.toFloat(), ms.last().x1, l.toFloat(), .13f)
        for (mp in ms) {
            val m = mp.index
            val firstInSys = mp === ms[0]
            val key = score.writtenKey(s.p, m)
            var x = mp.x0 + .6f
            if (firstInSys) {
                clef(s.s.clefs[m], m, 0, x, 1f); x += 3.1f
                out.tag(Mark.Key(m)) { x = keySig(out, s.s.clefs[m], key, x) }; x += if (staves.any { score.writtenKey(it.p, m) != 0 }) .3f else 0f
            } else {
                if (staves.any { it.s.bars[m].clef != null }) { s.s.bars[m].clef?.let { clef(it, m, 0, x, .8f) }; x += 2.8f }
                if (staves.any { keyChange(it, m) }) out.tag(Mark.Key(m)) { x = keySig(out, s.s.clefs[m], key, x, if (key == 0) score.writtenKey(s.p, m - 1) else 0) + .3f }
            }
            if (showsTime(m)) {
                // alinhado à direita do prefixo para que todas as pautas coincidam
                out.tag(Mark.Time(m)) { timeSig(out, score.times[m], mp.contentX - 2.2f - if (score.measures[m].repeatStart) 1.2f else 0f) }
            }
            for (c in s.s.bars[m].changes) clef(c.clef, m, c.tick, mp.xs[mp.ticks.binarySearch(c.tick)] - leftAt(all[m].cells[si], c.tick) - CLEF + .3f, .8f)
            drawCell(out, s, all[m].cells[si], mp)
        }
        spans(out, si, ms)
        val roof = chords(out, s, ms)
        if (si == 0) { for (mp in ms) tempo(out, score.measures[mp.index], mp, roof); jumps(out, ms); rehearsals(out, ms) }
        lyrics(out, s, ms)
        return out
    }

    private fun keySig(out: MutableList<Prim>, clef: Clef, key: Int, x: Float, cancel: Int = 0): Float {
        val k = if (key == 0) cancel else key
        val pos = if (k > 0) SHARPS else FLATS
        // o desenho da clave de sol, na oitava que melhor cabe na pauta
        val off = (-4..2).map { it * 7 }.minBy { abs((clef.top - it) / 2f - 19) }
        for (i in 0 until abs(k)) {
            var d = pos[i] + off
            if (k > 0 && d > clef.top + (if (clef.sign == Sign.C) 0 else 1)) d -= 7
            out += Glyph(if (key == 0) 0xE261 else if (k > 0) 0xE262 else 0xE260, x + i, (clef.top - d) / 2f)
        }
        return x + abs(k)
    }

    private fun timeSig(out: MutableList<Prim>, t: TimeSig, x: Float) {
        if (t.symbol && (t == TimeSig(4, 4, true) || t == TimeSig(2, 2, true))) { out += Glyph(if (t.unit == 4) 0xE08A else 0xE08B, x, 2f); return }
        fun num(n: Int, y: Float) { val s = "$n"; s.forEachIndexed { i, c -> out += Glyph(0xE080 + (c - '0'), x + .9f - s.length * .9f + i * 1.8f, y) } }
        num(t.beats, 1f); num(t.unit, 3f)
    }

    /** Cifras numa linha só por sistema, acima de tudo que a pauta já tem. Devolve a altura livre que sobra acima delas. */
    private fun chords(out: MutableList<Prim>, s: StaffRef, ms: List<MeasurePos>): Float {
        if (ms.all { s.s.bars[it.index].chords.isEmpty() }) return 0f
        val y = min(-2f, out.minOf { it.top } - .5f).coerceAtLeast(-9f)
        for (mp in ms) for (c in s.s.bars[mp.index].chords) out.tag(Mark.Chord(s.part, s.staff, mp.index, c.tick)) {
            var x = mp.xs[mp.ticks.binarySearch(c.tick)]
            for (t in pieces(c.text)) {
                if (t == "#" || t == "b") out += Glyph(if (t == "#") 0xE262 else 0xE260, x + .08f, y - if (t == "#") .85f else .55f, 0, .72f)
                else out += Text(t, x, y, CHORD, bold = true)
                x += pieceWidth(t)
            }
        }
        return y - CHORD
    }

    /** Letras uma a uma, porque a largura delas no papel é estimada, e acidentes à parte, desenhados com a fonte musical. */
    private fun pieces(t: String) = t.map { "$it" }
    private fun pieceWidth(t: String) = when (t[0]) { '#' -> .95f; 'b' -> .8f; 'M', 'm' -> .95f * CHORD; in 'A'..'G' -> .74f * CHORD; '/', '(', ')', ',', '-' -> .36f * CHORD; 'i', 'j', 'l', 't', '°' -> .4f * CHORD; else -> .58f * CHORD }
    private fun chordWidth(t: String) = pieces(t).sumOf { pieceWidth(it).toDouble() }.toFloat()

    private fun tempo(out: MutableList<Prim>, m: Measure, mp: MeasurePos, roof: Float) {
        val swing = m.swing?.takeIf { it != (mp.index > 0 && score.swings[mp.index - 1]) }?.let { if (it) "Swing" else "Sem swing" }
        if (m.bpm == null && m.tempoText == null && swing == null) return
        var x = if (mp.index == 0) mp.x0 else mp.contentX
        val label = m.bpm?.let { "= ${if (it % 1.0 == 0.0) it.toInt().toString() else it.toString()}" }
        val w = (m.tempoText?.let { textWidth(it, 2.1f) + 1f } ?: 0f) + (label?.let { 1.4f + textWidth(it, 1.8f) } ?: 0f) + (swing?.let { 1f + textWidth(it, 1.8f) } ?: 0f)
        val y = minOf(-3.4f, roof - .4f, free(out, x, x + w))
        m.tempoText?.let { out += Text(it, x, y, 2f, bold = true); x += textWidth(it, 2.1f) + 1f }
        label?.let {
            out += Glyph(0xECA5, x, y, 0, .7f)
            out += Text(it, x + 1.4f, y, 1.8f); x += 2.4f + textWidth(it, 1.8f)
        }
        swing?.let { out += Text(it, x, y, 1.8f, italic = true) }
    }

    /** Linha de base livre entre [x0] e [x1], acima do que já foi desenhado ali. */
    private fun free(out: List<Prim>, x0: Float, x1: Float) = min(-1.4f, (out.filter { p -> box(p).let { it[2] > x0 && it[0] < x1 } }.minOfOrNull { it.top } ?: 0f) - .6f)

    /** Segno, coda, Fine e saltos, acima do que já houver no lugar deles. */
    private fun jumps(out: MutableList<Prim>, ms: List<MeasurePos>) {
        for (mp in ms) { val m = score.measures[mp.index]
            var x = if (mp === ms[0]) mp.contentX - 1.5f else mp.x0
            for (coda in listOf(false, true)) if (if (coda) m.coda else m.segno) { val y = free(out, x, x + 3); out.tag(Mark.Sign(mp.index, coda)) { out += Glyph(if (coda) 0xE048 else 0xE047, x, if (coda) y - .4f else y, 0, .8f) }; x += 3.4f }
            val t = listOfNotNull("Fine".takeIf { m.fine }, "Para a Coda".takeIf { m.toCoda }, m.jump?.label).joinToString("   ")
            if (t.isNotEmpty()) { val w = textWidth(t, 1.8f); val y = free(out, mp.x1 - w, mp.x1); out.tag(Mark.Jump(mp.index)) { out += Text(t, mp.x1 - .2f, y, 1.8f, Align.RIGHT, bold = true) } }
        }
    }

    /** Letras de ensaio num quadro, no começo do compasso e acima de tudo. */
    private fun rehearsals(out: MutableList<Prim>, ms: List<MeasurePos>) {
        for (mp in ms) score.measures[mp.index].rehearsal?.let { t ->
            val w = textWidth(t, 2.4f) + 1.4f; val x = if (mp === ms[0]) mp.x0 else mp.x0 - w / 2; val y = free(out, x, x + w) - .5f
            out.tag(Mark.Rehearsal(mp.index)) {
                out += Text(t, x + w / 2, y, 2.4f, Align.CENTER, bold = true)
                val t0 = y - 2.2f; val b = y + .5f
                out += Line(x, t0, x + w, t0, .14f); out += Line(x, b, x + w, b, .14f); out += Line(x, t0, x, b, .14f); out += Line(x + w, t0, x + w, b, .14f)
            }
        }
    }

    private fun headX(c: Chord, i: Int) = c.x + if (!c.flip[i]) 0f else if (c.up) HEAD - .06f else -HEAD + .06f

    private fun drawCell(out: MutableList<Prim>, s: StaffRef, cell: Cell, mp: MeasurePos) {
        if (cell.chords.isEmpty()) {
            out += Glyph(Smufl.REST_WHOLE, ((mp.xs.getOrNull(mp.ticks.indexOf(s.s.bars[mp.index].changes.lastOrNull()?.tick ?: -1)) ?: mp.contentX) + mp.x1) / 2 - .56f, 1f, 0, ghost = true)
            return
        }
        val multi = s.s.bars[mp.index].voices.count { it.isNotEmpty() } > 1
        for (c in cell.chords) {
            c.x = mp.xs[mp.ticks.binarySearch(c.tick)] + c.dx
            val e = c.e
            if (e.isRest) {
                val y = (if (e.dur.base == Base.WHOLE) 1f else 2f) + if (!multi) 0f else if (c.loc.voice % 2 == 0) -2f - c.loc.voice else 1f + c.loc.voice
                out.tag(Mark.Whole(e.id)) { out += Glyph(Smufl.rest(e.dur.base.ordinal), c.x, y, e.id) }
                out.tag(Mark.Dot(e.id)) { for (d in 0 until e.dur.dots) out += Glyph(Smufl.DOT, c.x + 1.4f + d * .6f, y - .5f, e.id) }
                c.top = y - 1.5f; c.bottom = y + 1.5f; c.tip = y
                continue
            }
            val hi = c.ys.first(); val lo = c.ys.last()
            // linhas suplementares
            var l = -1
            while (l >= hi - .01f) { out += Line(c.x - .4f, l.toFloat(), c.x + HEAD + .4f, l.toFloat(), .16f); l-- }
            l = 5
            while (l <= lo + .01f) { out += Line(c.x - .4f, l.toFloat(), c.x + HEAD + .4f, l.toFloat(), .16f); l++ }
            val dotYs = mutableSetOf<Float>()
            for (i in c.ys.indices) {
                val y = c.ys[i]
                val cross = s.p.inst.drums && Instrument.drumCross(e.notes[e.notes.size - 1 - i].pitch)
                out.tag(Mark.Head(e.id, e.notes[e.notes.size - 1 - i].pitch.diatonic)) { out += Glyph(when { cross -> Smufl.HEAD_X; e.dur.base == Base.WHOLE -> Smufl.HEAD_WHOLE; e.dur.base == Base.HALF -> Smufl.HEAD_HALF; else -> Smufl.HEAD_BLACK },
                    headX(c, i), y, e.id) }
                var dy = if ((y * 2).toInt() % 2 == 0) y - .5f else y
                if (dy in dotYs) dy += 1f
                if (dotYs.add(dy)) out.tag(Mark.Dot(e.id)) { for (d in 0 until e.dur.dots)
                    out += Glyph(Smufl.DOT, c.x + HEAD + .35f + (if (c.up && c.flip.any { it }) HEAD else 0f) + d * .6f, dy, e.id) }
            }
            for (a in c.accs) if (!a.courtesy) out.tag(Mark.Accidental(e.id, a.diatonic)) { out += Glyph(Smufl.accidental(a.alter), c.x + a.x, a.y, e.id) }
            else { out += Glyph(Smufl.accidental(a.alter), c.x + a.x, a.y, e.id); val w = Smufl.accidentalWidth(a.alter)
                out += Text("(", c.x + a.x - .12f, a.y + .75f, 2.3f, Align.RIGHT, ref = e.id); out += Text(")", c.x + a.x + w + .06f, a.y + .75f, 2.3f, ref = e.id) }
            c.top = hi - .5f; c.bottom = lo + .5f
            if (c.hasStem) {
                val extra = max(0, e.dur.base.flags - 2) * .75f
                c.tip = if (c.up) min(hi - 3.5f - extra, 2f) else max(lo + 3.5f + extra, 2f)
            }
        }
        for (g in cell.groups) beam(out, g)
        for (c in cell.chords) if (c.hasStem) {
            out.tag(Mark.Whole(c.e.id)) { out += Line(c.stemX, if (c.up) c.ys.last() - .17f else c.ys.first() + .17f, c.stemX, c.tip, .12f, c.e.id) }
            if (c.flags > 0 && !c.beamed) out.tag(Mark.Flag(listOf(c.e.id))) { out += Glyph(0xE240 + (c.flags - 1) * 2 + if (c.up) 0 else 1, c.stemX - .06f, c.tip, c.e.id) }
            if (c.up) c.top = c.tip else c.bottom = c.tip
        }
        for (c in cell.chords) if (c.e.tremolo > 0 && !c.e.isRest) out.tag(Mark.Tremolo(c.e.id)) {
            // na haste, entre a cabeça e a ponta (abaixo das barras de ligação); na semibreve, sobre a nota
            val n = c.e.tremolo; val x = if (c.hasStem) c.stemX else c.x + HEAD / 2
            val y = when { !c.hasStem -> c.ys.first() - 1.4f - n * .75f; c.up -> min(c.ys.first() - 1.1f - n * .75f, c.tip + .4f + c.flags * .75f); else -> max(c.ys.last() + 1.1f, c.tip - .4f - (c.flags + n) * .75f) }
            for (i in 0 until n) out += Beam(x - .65f, y + i * .75f + .22f, x + .65f, y + i * .75f - .22f, .42f)
            if (!c.hasStem) c.top = min(c.top, y - .3f)
        }
        for (c in cell.chords) if (c.graces.isNotEmpty()) graces(out, c)
        for (c in cell.chords) marks(out, c, multi)
        cell.chords.filter { it.e.dur.tuplet != null }.groupBy { it.e.dur.tuplet!!.id }.values.forEach { g -> out.tag(Mark.Group(g[0].e.id)) { tuplet(out, g) } }
    }

    private fun graces(out: MutableList<Prim>, c: Chord) {
        val gs = c.graces; val tip = gs.minOf { it.y } - 2.5f
        fun stem(g: Acc) = c.graceX + g.x + HEAD * GRACE - .05f
        gs.forEachIndexed { i, g -> out.tag(Mark.Grace(c.e.id, i)) {
            val x = c.graceX + g.x
            out += Glyph(Smufl.HEAD_BLACK, x, g.y, c.e.id, GRACE); out += Line(stem(g), g.y - .1f, stem(g), tip, .1f, c.e.id)
            if (g.alter != NONE) out += Glyph(Smufl.accidental(g.alter), x - .15f - Smufl.accidentalWidth(g.alter) * GRACE, g.y, c.e.id, GRACE)
            var l = -1; while (l >= g.y - .01f) { out += Line(x - .25f, l.toFloat(), x + HEAD * GRACE + .25f, l.toFloat(), .13f); l-- }
            l = 5; while (l <= g.y + .01f) { out += Line(x - .25f, l.toFloat(), x + HEAD * GRACE + .25f, l.toFloat(), .13f); l++ }
            if (gs.size == 1) { out += Glyph(0xE240, stem(g) - .04f, tip, c.e.id, GRACE); out += Line(stem(g) - .55f, tip + 1.55f, stem(g) + .75f, tip + .45f, .1f, c.e.id) }
        } }
        if (gs.size > 1) for (k in 0..1) out += Beam(stem(gs.first()) - .05f, tip + k * .5f, stem(gs.last()) + .05f, tip + k * .5f, .32f)
        c.top = min(c.top, tip); c.bottom = max(c.bottom, gs.maxOf { it.y } + .4f)
    }

    /** Letra sob a pauta: uma linha por estrofe, com hífens entre sílabas e o traço das prolongadas. */
    private fun lyrics(out: MutableList<Prim>, s: StaffRef, ms: List<MeasurePos>) {
        val r = ms.first().index..ms.last().index
        val voices = (0 until r.maxOf { s.s.bars[it].voices.size }).map { v -> r.flatMap { m -> s.s.bars[m].voices.getOrElse(v) { emptyList() } }.mapNotNull { chordById[it.id] } }
        val verses = voices.maxOf { v -> v.maxOfOrNull { it.e.lyrics.size } ?: 0 }
        if (verses == 0) return
        val y0 = max(6.4f, out.maxOf { it.bottom } + 1.7f)
        for (v in 0 until verses) { val y = y0 + v * LYRIC * 1.2f
            for (chords in voices) {
                var end = 0f; var open = false; var last: Mark? = null
                for (c in chords) {
                    val t = c.e.lyrics.getOrElse(v) { "" }; if (t.isEmpty()) continue
                    val cx = c.x + HEAD / 2
                    if (t == "_") { if (last != null) out.tag(Mark.Lyric(c.e.id, v)) { out += Line(end + .2f, y, cx + HEAD / 2, y, .12f) }; end = cx + HEAD / 2; continue }
                    val word = t.removeSuffix("-"); val w = textWidth(word, LYRIC)
                    if (open && cx - w / 2 - end > .5f) out.tag(last!!) { out += Text("-", (end + cx - w / 2) / 2, y, LYRIC, Align.CENTER) }
                    last = Mark.Lyric(c.e.id, v)
                    out.tag(last) { out += Text(word, cx, y, LYRIC, Align.CENTER) }
                    end = cx + w / 2; open = t.endsWith("-")
                }
                // a palavra continua na linha de baixo
                if (open) out.tag(last!!) { out += Text("-", min(end + 1f, ms.last().x1), y, LYRIC, Align.CENTER) }
            }
        }
    }

    private fun beam(out: MutableList<Prim>, g: List<Chord>) {
        val up = g[0].up
        val xa = g.first().stemX; val xb = g.last().stemX
        val slope = ((g.last().tip - g.first().tip) * .5f).coerceIn(-1f, 1f) / max(1f, xb - xa)
        val len = 3.1f + max(0, g.maxOf { it.flags } - 2) * .75f
        val c0 = if (up) g.minOf { it.ys.first() - len - slope * (it.stemX - xa) } else g.maxOf { it.ys.last() + len - slope * (it.stemX - xa) }
        fun at(x: Float) = c0 + slope * (x - xa)
        for (c in g) c.tip = at(c.stemX)
        val dir = if (up) .75f else -.75f
        val base = if (up) 0f else -.5f
        fun seg(a: Float, b: Float, lv: Int) { out += Beam(a - .06f, at(a) + base + lv * dir, b + .06f, at(b) + base + lv * dir, .5f) }
        for (lv in 0 until g.maxOf { it.flags }) {
            var i = 0
            while (i < g.size) {
                if (g[i].flags <= lv) { i++; continue }
                var j = i
                while (j + 1 < g.size && g[j + 1].flags > lv) j++
                out.tag(Mark.Flag(g.subList(i, j + 1).map { it.e.id })) { if (j > i) seg(g[i].stemX, g[j].stemX, lv)
                else if (i > 0) seg(g[i].stemX - 1.1f, g[i].stemX, lv)   // toco
                else seg(g[i].stemX, g[i].stemX + 1.1f, lv) }
                i = j + 1
            }
        }
    }

    private fun marks(out: MutableList<Prim>, c: Chord, multi: Boolean) {
        val e = c.e
        val cx = c.x + HEAD / 2
        for (a in Articulation.entries) if (a in e.articulations) out.tag(Mark.Art(e.id, a)) {
            val forceUp = a == Articulation.FERMATA || a == Articulation.TRILL || a == Articulation.MARCATO
            val above = forceUp || (if (multi) c.up else !c.up)
            val inside = a == Articulation.STACCATO || a == Articulation.TENUTO
            val cp = when (a) {
                Articulation.ACCENT -> 0xE4A0; Articulation.STACCATO -> 0xE4A2; Articulation.TENUTO -> 0xE4A4; Articulation.STACCATISSIMO -> 0xE4A6
                Articulation.MARCATO -> 0xE4AC; Articulation.FERMATA -> 0xE4C0; Articulation.TRILL -> 0xE566
            } + if (above) 0 else 1
            val half = when (a) { Articulation.STACCATO -> .17f; Articulation.STACCATISSIMO -> .2f; Articulation.FERMATA -> 1.2f; Articulation.TRILL -> 1f; Articulation.MARCATO -> .47f; else -> .68f }
            val h = when (a) { Articulation.STACCATO, Articulation.TENUTO -> .3f; Articulation.FERMATA -> 1.4f; Articulation.TRILL -> 1.6f; else -> 1f }
            if (above) {
                var y = c.top - .35f
                if (!inside) y = min(y, -.6f) else if (y > 0 && y < 4 && abs(y - Math.round(y)) < .3f) y -= .45f
                out += Glyph(cp, cx - half, y, e.id); c.top = y - h
            } else {
                var y = c.bottom + .35f
                if (!inside) y = max(y, 4.6f) else if (y > 0 && y < 4 && abs(y - Math.round(y)) < .3f) y += .45f
                out += Glyph(cp, cx - half, y, e.id); c.bottom = y + h
            }
        }
        e.dynamic?.let { d -> out.tag(Mark.Dyn(e.id)) {
            val cp = when (d) {
                Dynamic.PPP -> 0xE52A; Dynamic.PP -> 0xE52B; Dynamic.P -> 0xE520; Dynamic.MP -> 0xE52C; Dynamic.MF -> 0xE52D; Dynamic.F -> 0xE522
                Dynamic.FF -> 0xE52F; Dynamic.FFF -> 0xE530; Dynamic.SF -> 0xE536; Dynamic.SFZ -> 0xE539; Dynamic.FP -> 0xE534
            }
            val y = max(6.2f, c.bottom + 1.5f)
            out += Glyph(cp, cx - .4f * d.name.length - .3f, y, e.id); c.bottom = y + .5f
        } }
        e.text?.let { t -> val y = min(-1.5f, c.top - .8f); out.tag(Mark.Words(e.id)) { out += Text(t, c.x, y, 1.7f, italic = true, ref = e.id) }; c.top = y - 1.5f }
    }

    private fun tuplet(out: MutableList<Prim>, g: List<Chord>) {
        val up = g.count { it.up || it.e.isRest } * 2 >= g.size
        val a = g.first().x; val b = g.last().x + HEAD
        val y = if (up) min(-.8f, g.minOf { it.top } - .7f) else max(4.8f, g.maxOf { it.bottom } + .7f)
        val n = "${g[0].e.dur.tuplet!!.actual}"
        val mid = (a + b) / 2
        n.forEachIndexed { i, ch -> out += Glyph(0xE880 + (ch - '0'), mid - n.length * .5f + i, y + .55f) }
        if (!g.all { it.beamed }) {
            val h = if (up) .8f else -.8f
            val gap = n.length * .5f + .4f
            out += Line(a, y, mid - gap, y, .12f); out += Line(mid + gap, y, b, y, .12f)
            out += Line(a, y, a, y + h, .12f); out += Line(b, y, b, y + h, .12f)
        }
        for (c in g) if (up) c.top = min(c.top, y - .6f) else c.bottom = max(c.bottom, y + .6f)
    }

    /** Ligaduras de valor, de expressão e garfos, partidos nas quebras de sistema. */
    private fun spans(out: MutableList<Prim>, si: Int, ms: List<MeasurePos>) {
        val s = staves[si]
        val r = ms.first().index..ms.last().index
        val left = ms[0].contentX - .3f; val right = ms.last().x1 - .3f
        val nv = r.maxOf { s.s.bars[it].voices.size }
        for (v in 0 until nv) {
            val first = max(0, r.first - 1)
            val seq = (first..min(r.last + 1, s.s.bars.size - 1)).flatMap { m -> s.s.bars[m].voices.getOrElse(v) { emptyList() } }
            for (i in seq.indices) {
                val a = chordById[seq[i].id] ?: continue
                val b = seq.getOrNull(i + 1)?.let { chordById[it.id] }
                val aIn = a.loc.measure in r
                seq[i].notes.sortedByDescending { it.pitch }.forEachIndexed { k, n ->
                    if (!n.tie) return@forEachIndexed
                    val target = b?.e?.notes?.any { it.pitch.diatonic == n.pitch.diatonic } == true
                    val bIn = target && b!!.loc.measure in r
                    if (!aIn && !bIn) return@forEachIndexed
                    val y = a.ys[k]
                    val below = if (a.ys.size == 1) a.up else k >= a.ys.size / 2
                    val o = if (below) .65f else -.65f
                    val x1 = if (aIn) headX(a, k) + HEAD * .8f else left
                    val x2 = if (bIn) b!!.x + HEAD * .2f else if (aIn && !target) x1 + 2f else right
                    // y relativo à pauta: a clave pode mudar entre as notas, usa a de destino quando só ela é visível
                    out.tag(Mark.Tie(seq[i].id, n.pitch.diatonic)) { out += Curve(x1, y + o, x2, y + o, (if (below) 1f else -1f) * (.5f + min(1.2f, (x2 - x1) * .06f))) }
                }
            }
        }
        for (sp in s.s.spans.sortedBy { it.type.octave != 0 }) {
            val a = chordById[sp.start] ?: continue; val b = chordById[sp.end] ?: continue
            if (a.loc.measure > r.last || b.loc.measure < r.first) continue
            val aIn = a.loc.measure in r; val bIn = b.loc.measure in r
            val inner = r.flatMap { m -> s.s.bars[m].voices.getOrElse(a.loc.voice) { emptyList() } }.mapNotNull { chordById[it.id] }
                .filter { (it.loc.measure to it.tick) >= (a.loc.measure to a.tick) && (it.loc.measure to it.tick) <= (b.loc.measure to b.tick) }
            if (inner.isEmpty()) continue
            if (sp.type == SpanType.SLUR) {
                val below = inner.all { it.up } && a.loc.voice == 0 && s.s.bars[a.loc.measure].voices.size == 1 || a.loc.voice % 2 == 1
                fun edge(c: Chord) = if (below) c.bottom + .5f else c.top - .5f
                val x1 = if (aIn) a.x + HEAD / 2 else left
                val x2 = if (bIn) b.x + HEAD / 2 else right
                val y1 = edge(if (aIn) a else inner.first()); val y2 = edge(if (bIn) b else inner.last())
                val sgn = if (below) 1f else -1f
                var h = min(.9f + (x2 - x1) * .07f, 3f)
                for (c in inner) {
                    val t = ((c.x + HEAD / 2 - x1) / max(1f, x2 - x1)).coerceIn(.08f, .92f)
                    if (c === a || c === b) continue
                    h = max(h, sgn * (edge(c) - (y1 + (y2 - y1) * t)) / (3 * t * (1 - t)))
                }
                out.tag(Mark.Line(sp)) { out += Curve(x1, y1, x2, y2, sgn * min(h, 8f)) }
            } else if (sp.type.octave != 0) {
                val up = sp.type.octave > 0
                val all = r.flatMap { m -> s.s.bars[m].voices.flatten() }.mapNotNull { chordById[it.id] }.filter { s.s.ottavaAt(it.loc.measure, it.tick) == sp }
                val x1 = if (aIn) a.x - a.left else left; val x2 = if (bIn) max(b.x + b.right, x1 + 5.2f) else right
                val y = if (up) min(-1.6f, all.minOf { it.top } - 1f) else max(5.8f, all.maxOf { it.bottom } + 1.4f)
                drawnOct += Triple(si, sp.type.octave, x1 - .3f to x2 + .3f)
                out.tag(Mark.Line(sp)) {
                    out += Text((if (up) "8va" else "8vb").let { if (aIn) it else "($it)" }, x1, y + if (up) .2f else .6f, 1.8f, italic = true, bold = true)
                    var x = x1 + if (aIn) 3.6f else 4.8f
                    while (x < x2) { out += Line(x, y, min(x + .8f, x2), y, .13f); x += 1.4f }
                    if (bIn) out += Line(x2, y, x2, y + if (up) .9f else -.9f, .13f)
                }
                for (c in all) if (up) c.top = min(c.top, y - 1.3f) else c.bottom = max(c.bottom, y + .7f)
            } else {
                val y = max(5.8f, inner.maxOf { if (it.e.dynamic == null) it.bottom + 1.2f else 5.8f })
                val x1 = if (aIn) a.x + (if (a.e.dynamic != null) 1.2f + .5f * a.e.dynamic.name.length else 0f) else left
                val x2 = if (bIn) b.x + (if (b.e.dynamic != null) -.6f - .4f * b.e.dynamic.name.length else HEAD) else right
                if (x2 - x1 < 1f) continue
                val (o1, o2) = if (sp.type == SpanType.CRESCENDO) 0f to .65f else .65f to 0f
                out.tag(Mark.Line(sp)) { out += Line(x1, y - o1, x2, y - o2, .14f); out += Line(x1, y + o1, x2, y + o2, .14f) }
            }
        }
    }

    private operator fun Pair<Int, Int>.compareTo(o: Pair<Int, Int>) = compareValuesBy(this, o, { it.first }, { it.second })
    /** Tamanho em que [s] cabe na fração [part] da largura útil da folha. */
    private fun shrink(s: String, size: Float, part: Float) = min(size, (pageW - 2 * margin) * part / (s.length * .5f))
    /** Nome da pauta sem empurrar a música para fora da folha. */
    private val Part.short get() = if (name.length > 32) name.take(31) + "…" else name
    private fun textWidth(s: String, size: Float) = s.length * size * .5f

    private companion object {
        const val HEAD = 1.18f
        const val EMPTY_BAR = 13f
        /** Tamanho das apoggiaturas e o da letra. */
        const val CHORD = 2.1f
        const val GRACE = .65f
        const val LYRIC = 1.75f
        const val NONE = 9
        /** Largura reservada para uma clave no meio do compasso. */
        const val CLEF = 2.9f
        val SHARPS = intArrayOf(38, 35, 39, 36, 33, 37, 34)
        val FLATS = intArrayOf(34, 37, 33, 36, 32, 35, 31)
    }
}
