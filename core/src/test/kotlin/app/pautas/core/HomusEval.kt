package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.recognition.*
import app.pautas.core.recognition.Stroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import kotlin.random.Random
import kotlin.test.*

/** Avaliação com escrita real. Só roda com PAUTAS_HOMUS=<pasta HOMUS>; o dataset não é distribuído aqui. */
class HomusEval {
    private val root = System.getenv("PAUTAS_HOMUS")?.let(::File)

    private fun writers(r: IntRange) = r.map { w ->
        val all = File(root, "$w").listFiles()!!.sorted().map { f ->
            val l = f.readText().replace("\r", "").trim().lines()
            l[0] to l.drop(1).filter { it.trim(';').isNotBlank() }.map { s -> s.split(";").filter { it.isNotEmpty() }.map { p -> p.split(",").map { it.toFloat() } } }
        }
        val q = all.filter { it.first == "Quarter-Note" }.map { s -> s.second.flatten().let { p -> p.maxOf { it[1] } - p.minOf { it[1] } } }.sorted().let { it[it.size / 2] } / 3.5f
        all.map { (l, s) -> l to s.map { t -> Stroke(FloatArray(t.size) { t[it][0] / q }, FloatArray(t.size) { t[it][1] / q }) } }
    }

    private fun Stroke.move(dx: Float, dy: Float) = Stroke(FloatArray(xs.size) { xs[it] + dx }, FloatArray(ys.size) { ys[it] + dy })

    @Test fun `simbolos isolados de escritores ineditos`() {
        if (root == null) return
        val net = SymbolNet.default; var ok = 0; var n = 0; var t = 0L
        for (w in writers(81..100)) for ((l, s) in w) {
            val t0 = System.nanoTime(); val p = net.classify(s); t += System.nanoTime() - t0
            n++; if (SymbolNet.CLASSES[p.indices.maxBy { p[it] }] == l) ok++
        }
        println("isolados: ${ok * 1000 / n / 10.0}% de $n, ${t / n / 1000} us cada")
        assertTrue(ok > n * .9)
    }

    @Test fun `cabecas de notas`() {
        if (root == null) return
        val kinds = listOf("Quarter-Note", "Half-Note", "Eighth-Note", "Sixteenth-Note", "Thirty-Two-Note")
        val rnd = Random(3); val ws = writers(81..100).flatten()
        val img = BufferedImage(1500, kinds.size * 220, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics(); g.color = Color.WHITE; g.fillRect(0, 0, 1500, 1100)
        kinds.forEachIndexed { r, k -> val c = ws.filter { it.first == k }
            for (i in 0 until 30) { val s = c[rnd.nextInt(c.size)].second
                val x0 = s.minOf { it.x0 }; val y0 = s.minOf { it.y0 }; val z = 15f; val ox = 10 + i % 15 * 99; val oy = r * 220 + 5 + i / 15 * 108
                g.color = Color.BLACK; for (t in s) g.drawPolyline(IntArray(t.xs.size) { ox + ((t.xs[it] - x0) * z).toInt() }, IntArray(t.xs.size) { oy + ((t.ys[it] - y0) * z).toInt() }, t.xs.size)
                val h = HeadFinder.find(s, r > 1); g.color = if (h.up) Color.RED else Color.BLUE; val hx = ox + ((h.headX - x0) * z).toInt(); val hy = oy + ((h.headY - y0) * z).toInt()
                g.drawOval(hx - 5, hy - 5, 10, 10) } }
        File("build/render").mkdirs(); javax.imageio.ImageIO.write(img, "png", File("build/render/heads.png"))
    }

    /** Escreve compassos com símbolos reais lado a lado e confere o que entrou na partitura. */
    @Test fun `compassos escritos por escritores ineditos`() {
        if (root == null) return
        val figs = mapOf("Half-Note" to Base.HALF, "Quarter-Note" to Base.QUARTER, "Eighth-Note" to Base.EIGHTH, "Sixteenth-Note" to Base.N16)
        val rests = mapOf("Quarter-Rest" to Base.QUARTER, "Eighth-Rest" to Base.EIGHTH)
        val rnd = Random(7); var good = 0; var total = 0; var bars = 0; var perfect = 0; var slow = 0L
        for (w in writers(81..100)) repeat(20) {
            val ids = Ids(); val ed = Edits(ids)
            val s = ed.newScore("", "", listOf("violin"), bars = 1)
            val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y; val m = l.systems[0].measures[0]
            val ink = mutableListOf<Stroke>(); val want = mutableListOf<Pair<Base, Pair<Int?, Int>>>()
            val carry = HashMap<Int, Int>()
            var x = m.contentX + 1; var left = TPQ * 4
            while (left > 0 && want.size < 6) {
                val pool = (figs + if (want.isNotEmpty()) rests else emptyMap()).filter { it.value.ticks <= left }.keys.toList(); val k = pool[rnd.nextInt(pool.size)]
                val sm = w.filter { it.first == k }.let { it[rnd.nextInt(it.size)].second }
                val b = figs[k] ?: rests[k]!!; left -= b.ticks
                val pos = 1 + rnd.nextInt(7)          // posição 0..8 na pauta (meios espaços)
                
                val h = if (k in figs) HeadFinder.find(sm, b.flags > 0) else null
                if (h != null && rnd.nextInt(5) == 0) {
                    val a = listOf("Sharp" to 1, "Flat" to -1)[rnd.nextInt(2)]; val acc = w.first { it.first == a.first }.second
                    val cy = if (a.second < 0) acc.maxOf { it.y1 } - .7f else (acc.minOf { it.y0 } + acc.maxOf { it.y1 }) / 2
                    ink += acc.map { it.move(x - acc.minOf { it.x0 }, y + pos / 2f - cy) }; x += acc.maxOf { it.x1 } - acc.minOf { it.x0 } + .6f; carry[pos] = a.second
                }
                val dy = if (h != null) y + pos / 2f - h.headY else y + 2 - (sm.minOf { it.y0 } + sm.maxOf { it.y1 }) / 2
                ink += sm.map { it.move(x - sm.minOf { it.x0 }, dy) }
                x += sm.maxOf { it.x1 } - sm.minOf { it.x0 } + .9f + rnd.nextFloat()
                want += b to ((if (h != null) 38 - pos else null) to (if (h != null) carry[pos] ?: 0 else 0))
            }
            val t0 = System.nanoTime(); val r = InkInterpreter(ed, ids).apply(s, l, 0, ink); slow = maxOf(slow, System.nanoTime() - t0)
            val got = r.score.bar(0, 0, 0).voices[0].map { e -> e.dur.base to (e.notes.firstOrNull()?.pitch?.diatonic to (e.notes.firstOrNull()?.pitch?.alter ?: 0)) }
            // alinhamento por subsequência comum
            val d = Array(want.size + 1) { IntArray(got.size + 1) }
            for (i in want.indices) for (j in got.indices) d[i + 1][j + 1] = if (want[i] == got[j]) d[i][j] + 1 else maxOf(d[i][j + 1], d[i + 1][j])
            good += d[want.size][got.size]; total += want.size; bars++; if (want == got) perfect++ 
        }
        println("compassos: ${good * 1000 / total / 10.0}% dos símbolos ($total), $perfect/$bars compassos perfeitos, pior tempo ${slow / 1_000_000} ms")
        assertTrue(good > total * .8)
    }
}
