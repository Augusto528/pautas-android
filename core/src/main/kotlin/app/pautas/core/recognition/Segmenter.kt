package app.pautas.core.recognition

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Haste já existente na página, à qual se pode acrescentar uma barra de ligação. */
class StemAnchor(val id: Long, val x: Float, val tipY: Float, val headY: Float)

/** Símbolo encontrado. [kind] é uma classe de [SymbolNet.CLASSES] ou uma das formas geométricas abaixo. */
class Found(val kind: String, val strokes: List<Int>, val p: Float, val x0: Float, val y0: Float, val x1: Float, val y1: Float,
            /** Cabeça e haste, quando a geometria já as achou. */ val shape: NoteShape? = null) {
    val cx get() = (x0 + x1) / 2
    val cy get() = (y0 + y1) / 2

    fun named(k: String) = Found(k, strokes, p, x0, y0, x1, y1, shape)

    companion object { const val BEAM = "Beam"; const val ARC = "Arc"; const val CRESC = "Cresc"; const val DIM = "Dim"; const val LINE = "Line" }
}

/** [strokes]: traços já divididos, na escala da página; [origin]: índice do traço original de cada um. [cost]: quanto menor, mais plausível. */
class Segments(val strokes: List<Stroke>, val origin: List<Int>, val found: List<Found>, val cost: Float, val hand: Float)

/**
 * Agrupa traços em símbolos. Barras de ligação, ligaduras, garfos e as cabeças extras de um acorde saem por geometria;
 * o restante é dividido em componentes próximos e, em cada um, escolhe-se a partição de menor custo
 * segundo a rede — por isso a ordem em que os traços foram escritos não importa.
 * Tudo é medido em unidades do tamanho da letra ([hand]), para quem escreve grande ou pequeno.
 */
class Segmenter(private val net: SymbolNet) {

    /** [staffTop]: y da linha superior da pauta mais próxima de um y. Entre os tamanhos de letra em [hands], o primeiro já conhecido, fica o mais plausível. */
    fun segment(input: List<Stroke>, stems: List<StemAnchor>, hands: List<Float>, staffTop: (Float) -> Float): Segments =
        // medida pela letra grande, a escrita miúda parece ter menos símbolos: o tamanho bem maior que o outro paga por traço
        hands.map { Pass(input, stems, it, staffTop).run() }.minBy { it.cost + if (it.hand * .7f > hands.min()) .4f * input.size * ln(hands[0] / hands.min()) else 0f }

    /** Trecho quase vertical de um traço ([stroke] < 0: haste já na página), de cima para baixo. */
    private class Stem(val stroke: Int, val xa: Float, val ya: Float, val xb: Float, val yb: Float) { fun x(y: Float) = xa + (xb - xa) * ((y - ya) / (yb - ya)).coerceIn(0f, 1f) }

    private inner class Pass(private val input: List<Stroke>, private val anchors: List<StemAnchor>, private val hand: Float, private val pageTop: (Float) -> Float) {
        private val origin = mutableListOf<Int>()
        private val st = input.flatMapIndexed { i, s -> splitBeam(s.scale(1 / hand)).onEach { origin += i } }
        private val left = st.indices.toMutableList()
        private val found = mutableListOf<Found>()
        private var cost = 0f
        private val mates = mutableMapOf<Int, Pair<Int, NoteShape>>()      // haste -> cabeça escrita à parte
        private val touching = mutableListOf<Pair<Int, Int>>()             // haste -> traço que encosta na metade da ponta: bandeirola
        private val beamed = mutableMapOf<Int, Boolean>()       // traço com haste ligada por barra; a barra está em cima?
        private fun top(y: Float) = pageTop(y * hand) / hand
        private fun take(kind: String, i: List<Int>, p: Float = .9f) { found += make(kind, i, st, p); left.removeAll(i.toSet()); cost += GROUP }
        private fun take(kind: String, i: List<Int>, p: Float, shape: NoteShape?) { take(kind, i, p); if (shape != null) found += found.removeLast().let { Found(it.kind, i, p, it.x0, it.y0, it.x1, it.y1, shape) } }

        fun run(): Segments {
            beams()
            for (i in left.toList()) hairpin(st[i])?.let { take(it, listOf(i)) }
            for (i in left.toList()) for (j in left.toList()) if (i < j && i in left && j in left) hairpin(st[i], st[j])?.let { take(it, listOf(i, j)) }
            for (i in left.toList()) if (arc(st[i]) && st[i].w > 2.6f) take(Found.ARC, listOf(i))
            chords()
            for (comp in components(left, st)) for ((f, c) in if (comp.size <= FULL) partition(comp, st, ::top, hand, ::ties) else windows(comp, st, ::top, hand, ::ties)) { found += f; cost += c }
            // a cabeça em traço próprio diz a altura melhor que a tinta toda junta
            for (i in found.indices) found[i].let { f -> if (f.shape == null && f.kind.endsWith("-Note")) f.strokes.firstNotNullOfOrNull { mates[it] }?.takeIf { it.first in f.strokes }
                ?.let { (_, sh) -> found[i] = Found(f.kind, f.strokes, f.p, f.x0, f.y0, f.x1, f.y1, sh) } }
            fun Found.page() = Found(kind, strokes, p, x0 * hand, y0 * hand, x1 * hand, y1 * hand, shape?.let { NoteShape(it.headX * hand, it.headY * hand, it.up) })
            return Segments(st.map { it.scale(hand) }, origin, found.map { it.page() }.sortedBy { it.x0 }, cost, hand)
        }

        /** Custo de separar uma haste da sua cabeça ou da sua bandeirola, ou de ler os dois como outra coisa. */
        private fun ties(g: List<Int>, kind: String): Float {
            var c = 0f
            for ((t, m) in mates) { val a = t in g; val b = m.first in g; if (a != b || a && !kind.endsWith("-Note")) c += 4f }
            for ((t, f) in touching) if ((t in g) != (f in g)) c += 1f
            return c
        }

        /** Barras de ligação: riscos quase horizontais que passam pela ponta de duas hastes; depois, os riscos paralelos a eles. */
        private fun beams() {
            val stems = st.indices.flatMap { i -> verticals(st[i]).map { (a, b) -> Stem(i, st[i].xs[a], st[i].ys[a], st[i].xs[b], st[i].ys[b]) } } +
                anchors.map { val x = it.x / hand; val a = min(it.tipY, it.headY) / hand; val b = max(it.tipY, it.headY) / hand; Stem(-1, x, a, x, b) }
            class Beam(val i: Int, val l: Line, val s: Stroke, val on: List<Stem>, val high: Boolean)
            val all = mutableListOf<Beam>()
            val flat = st.indices.mapNotNull { i -> fit(st[i])?.let { i to it } }
            for ((i, l) in flat) if (st[i].w > .8f) {
                val near = stems.filter { t -> t.stroke != i && t.xa > st[i].x0 - .45f && t.xa < st[i].x1 + .45f }
                val sides = listOf(true, false).map { high -> high to near.filter { t -> val y = if (high) t.ya else t.yb; val x = if (high) t.xa else t.xb; abs(l.y(x) - y) < 1f } }
                val (high, on) = sides.maxBy { it.second.size }
                if (on.size >= 2 && (on.maxOf { it.xa } - on.minOf { it.xa }).let { it > 1.25f || it > .8f && on.all { t -> t.yb - t.ya > 2.3f } }) { all += Beam(i, l, st[i], on, high); on.forEach { if (it.stroke >= 0) beamed[it.stroke] = high } }
            }
            var grew = true
            while (grew) { grew = false
                for ((i, l) in flat) if (all.none { it.i == i } && st[i].w > .45f) {
                    val b = all.firstOrNull { b -> abs(b.l.k - l.k) < .45f && b.on.any { t -> t.stroke != i && t.xa > st[i].x0 - .45f && t.xa < st[i].x1 + .45f &&
                        l.y(t.xa) - b.l.y(t.xa) in (if (b.high) -.6f..1.7f else -1.7f..0.6f) && l.y(t.xa) > t.ya - .7f && l.y(t.xa) < t.yb + .7f } } ?: continue
                    all += Beam(i, l, st[i], b.on, b.high); grew = true
                }
            }
            // reforço da mesma barra (dois riscos quase colados) conta uma vez só
            val used = mutableSetOf<Int>()
            for (b in all) if (used.add(b.i)) {
                val same = all.filter { o -> o.i !in used && min(o.s.x1, b.s.x1) - max(o.s.x0, b.s.x0) > .7f * min(o.s.w, b.s.w) && ((max(o.s.x0, b.s.x0) + min(o.s.x1, b.s.x1)) / 2).let { abs(o.l.y(it) - b.l.y(it)) } < .3f }
                used += same.map { it.i }; take(Found.BEAM, listOf(b.i) + same.map { it.i })
            }
        }

        /**
         * Notas ligadas por barra e acordes: a rede só conhece notas soltas de uma cabeça, então aqui a haste reúne as suas cabeças,
         * mesmo quando não encostam nela.
         */
        private fun chords() {
            class H(val i: Int, val head: Float, val whole: Float) { val s = st[i]; val cy = (s.y0 + s.y1) / 2; val blob = HeadFinder.blob(s) }
            val stems = left.mapNotNull { i -> verticals(st[i]).maxByOrNull { (a, b) -> st[i].ys[b] - st[i].ys[a] }?.let { (a, b) -> Stem(i, st[i].xs[a], st[i].ys[a], st[i].xs[b], st[i].ys[b]) } }
            val heads = left.filter { i -> stems.none { it.stroke == i } && st[i].let { s -> s.w in .3f..2.3f && s.h in .15f..1.7f && max(s.w, s.h) > .42f && (s.h > .3f || !straight(s)) } }
                .map { i -> net.classify(listOf(st[i])).let { H(i, it[HEAD] + it[DOT], it[WHOLE]) } }
            fun gap(h: H, t: Stem) = max(max(h.s.x0 - t.x(h.cy), t.x(h.cy) - h.s.x1), 0f).let { dx -> Stroke.hyp(dx, max(max(t.ya - h.s.y1, h.s.y0 - t.yb), 0f)) }
            // a haste já traz a própria cabeça quando foi escrita sem levantar a caneta
            val own = stems.filter { t -> st[t.stroke].even().let { (x, y) -> val far = x.indices.filter { abs(x[it] - t.x(y[it])) > .22f }; max(far.count { y[it] < t.ya + 1.5f }, far.count { y[it] > t.yb - 1.5f }) } > 17 }.associateWith { HeadFinder.find(listOf(st[it.stroke]), false) }
                .filter { (t, _) -> heads.none { h -> val dx = (h.s.x0 + h.s.x1) / 2 - t.x(h.cy)        // com cabeça à parte numa ponta, aquilo é a bandeirola
                    h.head + h.whole > .5f && h.blob && gap(h, t) < .85f && (dx > 0 && h.cy < t.ya + .5f || dx < 0 && h.cy > t.yb - .5f) } }
            /** Distância da cabeça à haste, ou null se não pode ser dela: haste para cima tem as cabeças à esquerda; para baixo, à direita. */
            fun fit(h: H, t: Stem): Float? {
                val g = gap(h, t); val b = beamed[t.stroke]; val p = h.head + h.whole; val dx = (h.s.x0 + h.s.x1) / 2 - t.x(h.cy)
                val up = b ?: own[t]?.up ?: (dx < 0)
                if (if (up) dx > .3f else dx < -.3f) return null
                if (if (up) h.cy < t.ya + .8f else h.cy > t.yb - .8f) return null        // ali fica a bandeirola
                val far = abs(h.cy - (if (up) t.yb else t.ya))
                val ok = if (b == null) p > .6f && g < (if (far < .9f) 1.05f else .85f) || p > .15f && g < .65f && far < .9f else p > .5f && g < 1.2f || g < 1.1f && far < 1.2f || p > .15f && g < .4f
                return if (ok) g else null
            }
            val by = heads.groupBy { h -> stems.filter { fit(h, it) != null }.minByOrNull { gap(h, it) } }
            for (t in stems) {
                val b = beamed[t.stroke]
                // riscos da mesma altura são a mesma cabeça
                val groups = mutableListOf<MutableList<H>>()
                for (h in by[t].orEmpty().sortedBy { it.cy }) if (groups.lastOrNull()?.any { abs(it.cy - h.cy) < .3f } == true) groups.last() += h else groups += mutableListOf(h)
                // riscos simples perto da ponta de uma haste sem barra são bandeirolas, não cabeças
                if (b == null && groups.size > 1) { val e = if (t.yb - groups.last().last().cy < groups.first().first().cy - t.ya) t.yb else t.ya
                    val base = groups.minBy { g -> abs(g[0].cy - e) }[0]; groups.removeAll { g -> abs(g[0].cy - e) > .62f * (t.yb - t.ya) || base.blob && g.none { it.blob } || g.all { it.s.h > 1.5f * base.s.h + .2f } } }
                val s = st[t.stroke]; val own = own[t]?.takeIf { o -> groups.none { g -> g.any { abs(it.cy - o.headY) < .45f } } }        // senão era só um gancho
                if (b == null && own == null && groups.size == 1 && groups[0].size == 1) groups[0][0].let { h -> if (h.head + h.whole > .5f) {
                    val up = t.yb - h.cy < h.cy - t.ya; mates[t.stroke] = h.i to NoteShape((h.s.x0 + h.s.x1) / 2, HeadFinder.middle(h.s), up)
                    val mid = (t.ya + t.yb) / 2
                    left.filter { i -> i != t.stroke && i != h.i && stems.none { it.stroke == i } && st[i].let { f -> f.xs.indices.any { k -> (if (up) f.ys[k] < mid else f.ys[k] > mid) && f.ys[k] in t.ya - .3f..t.yb + .3f && abs(f.xs[k] - t.x(f.ys[k])) < .3f } } }.forEach { touching += t.stroke to it }
                } }
                if (groups.isEmpty() && own == null || b == null && groups.size + (if (own != null) 1 else 0) < 2) continue
                fun kind(g: List<H>) = if (g.sumOf { it.head.toDouble() } >= g.sumOf { it.whole.toDouble() }) "Notehead" else "Whole-Note"
                val up = b ?: own?.up ?: (t.yb - groups.last().last().cy < groups.first().first().cy - t.ya)
                fun shape(g: List<H>) = g.map { it.s }.let { f -> NoteShape((f.minOf { it.x0 } + f.maxOf { it.x1 }) / 2, HeadFinder.middle(*f.toTypedArray()), up) }
                val first = if (own != null) null else if (up) groups.last() else groups.first()
                if (b != null || first != null && by[t].orEmpty().size == left.count { i -> i != t.stroke && near(st[i], s) }) {
                                        take(if (b == null && kind(first!!) == "Whole-Note") "Half-Note" else "Quarter-Note", listOf(t.stroke) + first.orEmpty().map { it.i }, .9f, if (first == null) own else shape(first))
                }
                for (g in groups) if (g !== first) take(kind(g), g.map { it.i }, g.maxOf { max(it.head, it.whole) }, shape(g)).also { cost -= GROUP - .1f }
            }
        }
    }

    // ---------------------------------------------------------------- geometria

    private fun straight(s: Stroke) = s.length < 1.12f * Stroke.hyp(s.xs.last() - s.xs[0], s.ys.last() - s.ys[0]) + .05f

    /** Laço fechado, de uma volta ou mais. */
    private fun ring(s: Stroke) = max(s.w, s.h).let { m -> s.length > 2.3f * m && Stroke.hyp(s.xs.last() - s.xs[0], s.ys.last() - s.ys[0]) < .3f * m }

    /** Reta y = y0 + k·x ajustada a um traço. */
    private class Line(val k: Float, val y0: Float) { fun y(x: Float) = y0 + k * x }

    /** Reta de um risco quase horizontal, mesmo rabiscado de vai e vem; null se o traço não for um. */
    private fun fit(s: Stroke): Line? {
        if (s.h > s.w || s.w < .45f) return null
        val (px, py) = s.even()
        val mx = px.average(); val my = py.average(); var a = 0.0; var b = 0.0
        for (i in px.indices) { a += (px[i] - mx) * (py[i] - my); b += (px[i] - mx) * (px[i] - mx) }
        val k = (a / max(b, 1e-6)).toFloat(); val l = Line(k, (my - k * mx).toFloat())
        val off = px.indices.maxOf { abs(l.y(px[it]) - py[it]) }
        return l.takeIf { abs(k) < .75f && off < min(.45f, .1f + .17f * s.w) }
    }

    /** Trechos quase verticais e compridos, como pares de índices (de cima, de baixo); os refeitos por cima contam uma vez. */
    private fun verticals(s: Stroke): List<Pair<Int, Int>> {
        if (s.h < 1.6f) return emptyList()
        val out = mutableListOf<Pair<Int, Int>>()
        simplify(s, .3f).zipWithNext().map { (a, b) -> if (s.ys[a] < s.ys[b]) a to b else b to a }
            .filter { (a, b) -> s.ys[b] - s.ys[a] > 1.6f && abs(s.xs[b] - s.xs[a]) < .45f * (s.ys[b] - s.ys[a]) }
            .sortedByDescending { (a, b) -> s.ys[b] - s.ys[a] }.forEach { (a, b) -> if (out.none { abs((s.xs[it.first] + s.xs[it.second]) - (s.xs[a] + s.xs[b])) < 1.2f }) out += a to b }
        return out
    }

    private fun arc(s: Stroke): Boolean {
        val dx = s.xs.last() - s.xs[0]; val dy = s.ys.last() - s.ys[0]; val c = Stroke.hyp(dx, dy)
        if (abs(dx) < 1.4f || c < s.w * .85f || s.h > s.w * .8f || s.length > c * 1.6f) return false
        var hi = 0f; var lo = 0f
        for (i in s.xs.indices) { val d = ((s.xs[i] - s.xs[0]) * dy - (s.ys[i] - s.ys[0]) * dx) / c; hi = max(hi, d); lo = min(lo, d) }
        return max(hi, -lo) > .1f * c && min(hi, -lo) < .3f * max(hi, -lo)
    }

    private fun hairpin(s: Stroke): String? {
        if (s.w < 2.6f || s.h > s.w * .8f || s.h < .5f) return null
        val open = s.xs[0] to s.xs.last()
        val l = s.xs.indices.minBy { s.xs[it] }; val r = s.xs.indices.maxBy { s.xs[it] }
        val v = if (abs(open.first - s.x0) + abs(open.second - s.x0) < s.w * .5f) r else l
        if (v < s.xs.size / 5 || v > s.xs.size * 4 / 5) return null
        fun arm(a: Int, b: Int): Boolean { var len = 0f; for (i in a + 1..b) len += Stroke.hyp(s.xs[i] - s.xs[i - 1], s.ys[i] - s.ys[i - 1])
            return len < 1.12f * Stroke.hyp(s.xs[b] - s.xs[a], s.ys[b] - s.ys[a]) && abs(s.xs[b] - s.xs[a]) > s.w * .6f }
        if (!arm(0, v) || !arm(v, s.xs.lastIndex) || abs(s.ys[0] - s.ys.last()) < .4f) return null
        return if (v == l) Found.CRESC else Found.DIM
    }

    private fun hairpin(a: Stroke, b: Stroke): String? {
        if (!straight(a) || !straight(b) || min(a.w, b.w) < 2.6f || abs(a.x0 - b.x0) > 1.2f || abs(a.x1 - b.x1) > 1.2f || max(a.h, b.h) > 2.5f) return null
        fun end(s: Stroke, left: Boolean) = s.ys[s.xs.indices.minBy { if (left) s.xs[it] else -s.xs[it] }]
        val l = abs(end(a, true) - end(b, true)); val r = abs(end(a, false) - end(b, false))
        return if (l < r * .5f && r > .5f) Found.CRESC else if (r < l * .5f && l > .5f) Found.DIM else null
    }

    /** Haste, barra e haste sem levantar a caneta (com ou sem as cabeças, e com quantas hastes for): corta nas quinas. */
    private fun splitBeam(s: Stroke): List<Stroke> {
        if (s.xs.size < 6 || s.w < 1.2f || s.h < 1.8f) return listOf(s)
        val k = simplify(s, .4f)
        fun dx(i: Int) = s.xs[k[i + 1]] - s.xs[k[i]]
        fun dy(i: Int) = s.ys[k[i + 1]] - s.ys[k[i]]
        fun tall(i: Int) = abs(dy(i)) > 1.7f && abs(dx(i)) < abs(dy(i)) * .45f
        val cuts = (1 until k.size - 2).filter { i -> tall(i - 1) && tall(i + 1) && abs(dx(i)) > 1.2f && abs(dy(i)) < abs(dx(i)) * .7f && dy(i - 1) * dy(i + 1) < 0 }.flatMap { listOf(k[it], k[it + 1]) }.distinct()
        return if (cuts.isEmpty()) listOf(s) else (listOf(0) + cuts + s.xs.lastIndex).zipWithNext().map { (a, b) -> Stroke(s.xs.copyOfRange(a, b + 1), s.ys.copyOfRange(a, b + 1)) }
    }

    /** Douglas–Peucker; devolve os índices mantidos. */
    private fun simplify(s: Stroke, eps: Float): List<Int> {
        fun rec(a: Int, b: Int): List<Int> {
            val dx = s.xs[b] - s.xs[a]; val dy = s.ys[b] - s.ys[a]; val l = max(1e-3f, Stroke.hyp(dx, dy))
            var m = -1; var best = eps
            for (i in a + 1 until b) { val d = abs((s.xs[i] - s.xs[a]) * dy - (s.ys[i] - s.ys[a]) * dx) / l; if (d > best) { best = d; m = i } }
            return if (m < 0) listOf(a) else rec(a, m) + rec(m, b)
        }
        return rec(0, s.xs.lastIndex) + s.xs.lastIndex
    }

    // ---------------------------------------------------------------- partição

    private fun near(a: Stroke, b: Stroke): Boolean {
        if (a.x0 > b.x1 + LINK || b.x0 > a.x1 + LINK || a.y0 > b.y1 + LINK || b.y0 > a.y1 + LINK) return false
        for (i in a.xs.indices) for (j in b.xs.indices) if (Stroke.hyp(a.xs[i] - b.xs[j], a.ys[i] - b.ys[j]) < LINK) return true
        return false
    }

    private fun components(idx: List<Int>, st: List<Stroke>): List<List<Int>> {
        val left = idx.toMutableSet()
        return buildList {
            while (left.isNotEmpty()) {
                val q = ArrayDeque(listOf(left.first().also { left -= it })); val c = mutableListOf<Int>()
                while (q.isNotEmpty()) { val i = q.removeFirst(); c += i; left.filter { near(st[i], st[it]) }.forEach { left -= it; q += it } }
                add(c)
            }
        }
    }

    private fun make(kind: String, i: List<Int>, st: List<Stroke>, p: Float) =
        Found(kind, i, p, i.minOf { st[it].x0 }, i.minOf { st[it].y0 }, i.maxOf { st[it].x1 }, i.maxOf { st[it].y1 })

    /** Melhor símbolo para o grupo e seu custo, ou null se for grande demais. */
    private fun score(g: List<Int>, st: List<Stroke>, staffTop: (Float) -> Float, hand: Float, ties: (List<Int>, String) -> Float): Pair<Found, Float>? {
        val ss = g.map { st[it] }
        val w = ss.maxOf { it.x1 } - ss.minOf { it.x0 }; val y0 = ss.minOf { it.y0 }; val y1 = ss.maxOf { it.y1 }
        if (g.size > 1 && (w > 6.5f || y1 - y0 > 13f)) return null
        if (g.size == 1) {
            val s = ss[0]
            if (straight(s) && s.w < s.h * .3f && s.h > 6.5f) return make("Barline", g, st, .95f) to GROUP
            if (straight(s) && s.w > .7f && s.h < s.w * .45f) return make(Found.LINE, g, st, .8f) to GROUP + .2f
            if (arc(s)) return make(Found.ARC, g, st, .7f) to GROUP + .4f
        }
        val p = net.classify(ss)
        val rel = ((y0 + y1) / 2 - staffTop((y0 + y1) / 2)) * hand        // em espaços da pauta
        val inside = rel > -.3f && rel < 4.6f
        var best = 0
        for (i in 0 until p.size - 1) {
            // letras de dinâmica, quiáltera, fermata e acentos ficam fora das linhas; claves e fórmulas, dentro
            if (i in OUTSIDE && inside) p[i] *= .03f
            if (i in INSIDE && !(rel > -1f && rel < 5f)) p[i] *= .05f
            if (i in TIMES) p[i] *= .1f        // raras: dois sinais empilhados costumam ser outra coisa
            // um C não se fecha, e a clave de fá é bem mais alta que uma semibreve com ponto
            if (i == COMMON && g.size == 1 && ring(ss[0]) || i == FCLEF && y1 - y0 < 2.2f) p[i] *= .02f
            if (p[i] > p[best]) best = i
        }
        val kind = SymbolNet.CLASSES[best]
        // pingo à direita de uma figura não faz parte dela: é o ponto de aumento
        val drop = g.size > 1 && kind.endsWith("-Note") && ss.any { s -> max(s.w, s.h).let { m -> ss.all { it === s || it.x1 < s.x0 + (if (m < max(.6f, .17f * (y1 - y0))) .05f else if (m < max(.9f, .25f * (y1 - y0))) -.12f else return@all false) } } }
        // uma nota tem uma haste só: duas são notas vizinhas
        val twins = g.size > 1 && kind.endsWith("-Note") && ss.mapNotNull { s -> verticals(s).firstOrNull()?.takeIf { (a, b) -> s.ys[b] - s.ys[a] > 2f }?.let { (a, b) -> (s.xs[a] + s.xs[b]) / 2 } }.let { it.size > 1 && it.max() - it.min() > .6f }
        return make(kind, g, st, p[best]) to GROUP - ln(max(p[best], 1e-6f)) + (if (drop) 4f else 0f) + (if (twins) 6f else 0f) + ties(g, kind)
    }

    private fun partition(c: List<Int>, st: List<Stroke>, staffTop: (Float) -> Float, hand: Float, ties: (List<Int>, String) -> Float): List<Pair<Found, Float>> {
        val n = c.size; val full = (1 shl n) - 1
        val adj = IntArray(n) { i -> var m = 0; for (j in 0 until n) if (i != j && near(st[c[i]], st[c[j]])) m = m or (1 shl j); m }
        fun connected(m: Int): Boolean { var r = m and -m; while (true) { var g = r; for (i in 0 until n) if (r shr i and 1 == 1) g = g or (adj[i] and m); if (g == r) return r == m; r = g } }
        val sym = arrayOfNulls<Pair<Found, Float>>(full + 1)
        for (m in 1..full) if (connected(m)) sym[m] = score((0 until n).filter { m shr it and 1 == 1 }.map { c[it] }, st, staffTop, hand, ties)
        val cost = FloatArray(full + 1) { Float.MAX_VALUE }; val pick = IntArray(full + 1); cost[0] = 0f
        for (m in 1..full) {
            val low = m and -m
            var s = m
            while (s > 0) {
                val f = sym[s]
                if (s and low != 0 && f != null && cost[m xor s] + f.second < cost[m]) { cost[m] = cost[m xor s] + f.second; pick[m] = s }
                s = (s - 1) and m
            }
        }
        return buildList { var m = full; while (m > 0) { add(sym[pick[m]]!!); m = m xor pick[m] } }
    }

    /** Componentes grandes: programação dinâmica sobre traços consecutivos da esquerda para a direita. */
    private fun windows(c: List<Int>, st: List<Stroke>, staffTop: (Float) -> Float, hand: Float, ties: (List<Int>, String) -> Float): List<Pair<Found, Float>> {
        val o = c.sortedBy { (st[it].x0 + st[it].x1) / 2 }
        val cost = FloatArray(o.size + 1) { Float.MAX_VALUE }; val from = arrayOfNulls<Pair<Int, Pair<Found, Float>>>(o.size + 1); cost[0] = 0f
        for (e in 1..o.size) for (b in max(0, e - 7) until e) {
            val f = score(o.subList(b, e), st, staffTop, hand, ties) ?: continue
            if (cost[b] + f.second < cost[e]) { cost[e] = cost[b] + f.second; from[e] = b to f }
        }
        return buildList { var e = o.size; while (e > 0) { val (b, f) = from[e]!!; add(f); e = b } }
    }

    private companion object {
        val TIMES = SymbolNet.CLASSES.indices.filter { SymbolNet.CLASSES[it].endsWith("-Time") && SymbolNet.CLASSES[it][0].isDigit() }.toSet()
        val DOT = SymbolNet.CLASSES.indexOf("Dot"); val HEAD = SymbolNet.CLASSES.indexOf("Notehead"); val WHOLE = SymbolNet.CLASSES.indexOf("Whole-Note")
        val COMMON = SymbolNet.CLASSES.indexOf("Common-Time"); val FCLEF = SymbolNet.CLASSES.indexOf("F-Clef")
        const val LINK = .9f
        const val GROUP = .7f
        const val FULL = 7
        val OUTSIDE = listOf("Letter-P", "Letter-F", "Letter-M", "Letter-S", "Letter-Z", "Digit-3", "Accent", "Marcato", "Fermata").map { SymbolNet.CLASSES.indexOf(it) }.toSet()
        val INSIDE = SymbolNet.CLASSES.indices.filter { SymbolNet.CLASSES[it].let { c -> c.endsWith("Clef") || c.endsWith("Time") } }.toSet()
    }
}
