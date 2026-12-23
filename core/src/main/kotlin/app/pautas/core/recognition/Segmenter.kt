package app.pautas.core.recognition

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Haste já existente na página, à qual se pode acrescentar uma barra de ligação. */
class StemAnchor(val id: Long, val x: Float, val tipY: Float, val headY: Float)

/** Símbolo encontrado. [kind] é uma classe de [SymbolNet.CLASSES] ou uma das formas geométricas abaixo. */
class Found(val kind: String, val strokes: List<Int>, val p: Float, val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val cx get() = (x0 + x1) / 2
    val cy get() = (y0 + y1) / 2

    fun named(k: String) = Found(k, strokes, p, x0, y0, x1, y1)

    companion object { const val BEAM = "Beam"; const val ARC = "Arc"; const val CRESC = "Cresc"; const val DIM = "Dim"; const val LINE = "Line" }
}

/**
 * Agrupa traços em símbolos. Formas longas (barras de ligação, ligaduras, garfos) saem por geometria;
 * o restante é dividido em componentes próximos e, em cada um, escolhe-se a partição de menor custo
 * segundo a rede — por isso a ordem em que os traços foram escritos não importa.
 */
class Segmenter(private val net: SymbolNet) {

    /** [staffTop]: y da linha superior da pauta mais próxima de um y. */
    fun segment(input: List<Stroke>, stems: List<StemAnchor>, staffTop: (Float) -> Float): Pair<List<Stroke>, List<Found>> {
        val st = input.flatMap(::splitGate)
        val found = mutableListOf<Found>()
        val left = st.indices.toMutableList()
        fun take(kind: String, vararg i: Int) { found += make(kind, i.toList(), st, .9f); left.removeAll(i.toSet()) }

        // barras de ligação: retas quase horizontais que tocam a ponta de duas hastes ou mais
        for (i in st.indices) {
            val s = st[i]
            if (!straight(s) || s.w < 1.4f || s.h > s.w * .75f) continue
            val touch = stems.filter { onLine(s, it.x, it.tipY, 1f) }.map { it.x } + st.indices.filter { it != i }.flatMap { j ->
                val o = st[j]
                if (o.h < 1.9f || o.w > o.h * .9f) emptyList() else {
                    val a = o.ys.indices.minBy { o.ys[it] }; val b = o.ys.indices.maxBy { o.ys[it] }
                    listOf(a, b).filter { onLine(s, o.xs[it], o.ys[it], .8f) }.map { o.xs[it] }.take(1)
                }
            }
            if (touch.size >= 2 && touch.max() - touch.min() > 1.3f) take(Found.BEAM, i)
        }
        // garfos de dinâmica
        for (i in left.toList()) hairpin(st[i])?.let { take(it, i) }
        for (i in left.toList()) for (j in left.toList()) if (i < j && i in left && j in left) hairpin(st[i], st[j])?.let { take(it, i, j) }
        // ligaduras
        for (i in left.toList()) if (arc(st[i]) && st[i].w > 2.6f) take(Found.ARC, i)

        for (comp in components(left, st)) found += if (comp.size <= FULL) partition(comp, st, staffTop) else windows(comp, st, staffTop)
        return st to found.sortedBy { it.x0 }
    }

    // ---------------------------------------------------------------- geometria

    private fun straight(s: Stroke) = s.length < 1.12f * Stroke.hyp(s.xs.last() - s.xs[0], s.ys.last() - s.ys[0]) + .05f

    /** Laço fechado, de uma volta ou mais. */
    private fun ring(s: Stroke) = max(s.w, s.h).let { m -> s.length > 2.3f * m && Stroke.hyp(s.xs.last() - s.xs[0], s.ys.last() - s.ys[0]) < .3f * m }

    private fun onLine(s: Stroke, x: Float, y: Float, tol: Float): Boolean {
        if (x < s.x0 - tol || x > s.x1 + tol) return false
        val a = s.xs.indices.minBy { s.xs[it] }; val b = s.xs.indices.maxBy { s.xs[it] }
        val t = ((x - s.x0) / max(.01f, s.w)).coerceIn(0f, 1f)
        return abs(s.ys[a] + (s.ys[b] - s.ys[a]) * t - y) < tol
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

    /** Um traço "П" (haste, barra, haste sem levantar a caneta) vira três. */
    private fun splitGate(s: Stroke): List<Stroke> {
        if (s.xs.size < 6 || s.w < 1.3f || s.h < 2f) return listOf(s)
        val k = simplify(s, .45f)
        if (k.size != 4) return listOf(s)
        fun seg(i: Int) = s.xs[k[i + 1]] - s.xs[k[i]] to s.ys[k[i + 1]] - s.ys[k[i]]
        val (ax, ay) = seg(0); val (bx, by) = seg(1); val (cx, cy) = seg(2)
        val ok = abs(ay) > 1.8f && abs(ax) < abs(ay) * .4f && abs(cy) > 1.8f && abs(cx) < abs(cy) * .4f && abs(bx) > 1.2f && abs(by) < abs(bx) * .7f && ay * cy < 0
        return if (!ok) listOf(s) else (0..2).map { Stroke(s.xs.copyOfRange(k[it], k[it + 1] + 1), s.ys.copyOfRange(k[it], k[it + 1] + 1)) }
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
    private fun score(g: List<Int>, st: List<Stroke>, staffTop: (Float) -> Float): Pair<Found, Float>? {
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
        val rel = (y0 + y1) / 2 - staffTop((y0 + y1) / 2)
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
        return make(kind, g, st, p[best]) to GROUP - ln(max(p[best], 1e-6f)) + if (drop) 4f else 0f
    }

    private fun partition(c: List<Int>, st: List<Stroke>, staffTop: (Float) -> Float): List<Found> {
        val n = c.size; val full = (1 shl n) - 1
        val adj = IntArray(n) { i -> var m = 0; for (j in 0 until n) if (i != j && near(st[c[i]], st[c[j]])) m = m or (1 shl j); m }
        fun connected(m: Int): Boolean { var r = m and -m; while (true) { var g = r; for (i in 0 until n) if (r shr i and 1 == 1) g = g or (adj[i] and m); if (g == r) return r == m; r = g } }
        val sym = arrayOfNulls<Pair<Found, Float>>(full + 1)
        for (m in 1..full) if (connected(m)) sym[m] = score((0 until n).filter { m shr it and 1 == 1 }.map { c[it] }, st, staffTop)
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
        return buildList { var m = full; while (m > 0) { add(sym[pick[m]]!!.first); m = m xor pick[m] } }
    }

    /** Componentes grandes: programação dinâmica sobre traços consecutivos da esquerda para a direita. */
    private fun windows(c: List<Int>, st: List<Stroke>, staffTop: (Float) -> Float): List<Found> {
        val o = c.sortedBy { (st[it].x0 + st[it].x1) / 2 }
        val cost = FloatArray(o.size + 1) { Float.MAX_VALUE }; val from = arrayOfNulls<Pair<Int, Found>>(o.size + 1); cost[0] = 0f
        for (e in 1..o.size) for (b in max(0, e - 7) until e) {
            val f = score(o.subList(b, e), st, staffTop) ?: continue
            if (cost[b] + f.second < cost[e]) { cost[e] = cost[b] + f.second; from[e] = b to f.first }
        }
        return buildList { var e = o.size; while (e > 0) { val (b, f) = from[e]!!; add(f); e = b } }
    }

    private companion object {
        val TIMES = SymbolNet.CLASSES.indices.filter { SymbolNet.CLASSES[it].endsWith("-Time") && SymbolNet.CLASSES[it][0].isDigit() }.toSet()
        val COMMON = SymbolNet.CLASSES.indexOf("Common-Time"); val FCLEF = SymbolNet.CLASSES.indexOf("F-Clef")
        const val LINK = .9f
        const val GROUP = .7f
        const val FULL = 7
        val OUTSIDE = listOf("Letter-P", "Letter-F", "Letter-M", "Letter-S", "Letter-Z", "Digit-3", "Accent", "Marcato", "Fermata").map { SymbolNet.CLASSES.indexOf(it) }.toSet()
        val INSIDE = SymbolNet.CLASSES.indices.filter { SymbolNet.CLASSES[it].let { c -> c.endsWith("Clef") || c.endsWith("Time") } }.toSet()
    }
}
