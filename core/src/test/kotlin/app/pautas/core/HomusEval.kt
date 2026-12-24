package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.recognition.*
import app.pautas.core.recognition.Stroke
import kotlinx.serialization.json.Json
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

    /** Onde está a cabeça: quando ela foi escrita em traço próprio, no meio dele. */
    private fun truth(sm: List<Stroke>, flagged: Boolean): NoteShape {
        val f = HeadFinder.find(sm, flagged)
        fun d(a: Stroke) = kotlin.math.abs((a.y0 + a.y1) / 2 - f.headY)
        val own = sm.filter { a -> sm.size > 1 && a.h < 1.6f && a.w in .4f..2.3f && maxOf(a.w, a.h) > .5f && d(a) < 1.2f && sm.any { it !== a && it.h > 2 } && a.length > 1.8f * maxOf(a.w, a.h) }.minByOrNull(::d)
        return if (own == null) f else NoteShape(f.headX, (own.y0 + own.y1) / 2, f.up)
    }

    /** PAUTAS_LETRA=ajuste: rede e letra treinadas com metade das amostras de [w]; os testes escrevem com a outra metade. Com outro valor, só separa a metade. */
    private fun split(w: List<Pair<String, List<Stroke>>>): Triple<List<Pair<String, List<Stroke>>>, SymbolNet, Float> {
        val mode = System.getenv("PAUTAS_LETRA") ?: return Triple(w, SymbolNet.default, 1f)
        val (train, test) = w.groupBy { it.first }.values.map { it.take(it.size / 2) to it.drop(it.size / 2) }.let { l -> l.flatMap { it.first } to l.flatMap { it.second } }
        if (mode != "ajuste") return Triple(test, SymbolNet.default, 1f)
        return Trainer(train.map(::sample)).fit().let { Triple(test, SymbolNet(SymbolNet.bytes, it.last), it.hand) }
    }

    private fun sample(x: Pair<String, List<Stroke>>) = Sample(x.first, x.first, mapOf("Half-Note" to 2, "Quarter-Note" to 4, "Eighth-Note" to 8)[x.first]?.let { listOf(Expected(it, 0, listOf(4))) } ?: emptyList(), x.second.map { t -> t.xs.indices.flatMap { listOf(t.xs[it], t.ys[it]) } }, "")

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

    /** Ajuste à letra de cada escritor inédito: treina com três de cada quatro amostras dele, confere na quarta e na escrita dos outros. */
    @Test fun `ajuste a letra`() {
        if (root == null) return
        val ws = writers(81..100); val rates = (System.getenv("PAUTAS_AJUSTE") ?: "0.003:0.02:120").split(",").map { it.split(":").map { v -> v.toFloat() } }
        fun right(net: SymbolNet, l: List<Pair<String, List<Stroke>>>) = l.count { (k, s) -> val p = net.classify(s); SymbolNet.CLASSES[p.indices.maxBy { p[it] }] == k }
        for ((rate, pull, steps) in rates) {
            val r = ws.indices.toList().parallelStream().map { i ->
                val mine = ws[i].groupBy { it.first }.values; val test = mine.map { it.last() }; val train = mine.flatMap { it.dropLast(1) }
                val samples = train.map(::sample)
                val t0 = System.nanoTime(); val f = Trainer(samples, rate, pull, steps.toInt()).fit(); val ms = (System.nanoTime() - t0) / 1_000_000; val net = SymbolNet(SymbolNet.bytes, f.last)
                val others = ws[(i + 1) % 20] + ws[(i + 7) % 20]
                listOf(test.size, right(SymbolNet.default, test), right(net, test), others.size, right(SymbolNet.default, others), right(net, others), f.total, f.before, f.after, if (f.better) 1 else 0, ms.toInt())
            }.toList().reduce { a, b -> a.zip(b) { x, y -> x + y } }
            fun p(a: Int, b: Int) = "${r[a] * 1000 / r[b] / 10.0}%"
            println("ajuste $rate $pull $steps: nele ${p(1, 0)} -> ${p(2, 0)}, nos outros ${p(4, 3)} -> ${p(5, 3)}, estimado ${p(7, 6)} -> ${p(8, 6)}, aceito ${r[9]}/20, ${r[10] / 20} ms")
            assertTrue(r[2] > r[1])
        }
    }

    /** Clave real escrita entre a segunda e a terceira nota de um compasso, e armadura de dois a quatro acidentes num compasso vazio. */
    @Test fun `claves e armaduras no meio da partitura`() {
        if (root == null) return
        val rnd = Random(2); val ok = java.util.TreeMap<String, Int>(); val n = HashMap<String, Int>(); val got = HashMap<String, Int>()
        for (w in writers(81..100)) repeat(4) {
            for ((k, sign) in listOf("G-Clef" to Sign.G, "F-Clef" to Sign.F, "C-Clef" to Sign.C)) {
                val ids = Ids(); val ed = Edits(ids); val s = ed.newScore("", "", listOf(if (sign == Sign.G) "cello" else "violin"), bars = 2).fill(0, 0, listOf("c4:q d4:q e4:q f4:q"), ids)
                val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y; val v = s.bar(0, 0, 0).voices[0]; val x = l.events[v[1].id]!!.x + 1.6f
                val c = w.filter { it.first == k }[it].second; val line = if (sign == Sign.C) 1 + rnd.nextInt(5) else sign.usual
                val cy = (c.minOf { a -> a.y0 } + c.maxOf { a -> a.y1 }) / 2; val h = if (sign == Sign.C) 5f - line else if (sign == Sign.F) 1.6f else 2f
                val r = InkInterpreter(ed, ids).apply(s, l, 0, c.map { it.move(x - c.minOf { a -> a.x0 }, y + h - cy) })
                n.merge(k, 1, Int::plus); if (r.score.bar(0, 0, 0).changes == listOf(ClefChange(2 * TPQ, Clef(sign, line)))) ok.merge(k, 1, Int::plus) else got.merge("$k: ${r.labels} ${r.score.bar(0, 0, 0).changes}", 1, Int::plus)
            }
            for ((k, d) in listOf("Sharp" to listOf(38, 35, 39, 36), "Flat" to listOf(34, 37, 33, 36))) {
                val ids = Ids(); val ed = Edits(ids); val s = ed.newScore("", "", listOf("violin"), bars = 4); val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y
                var x = l.systems[0].measures[1].contentX + .3f; val count = 2 + rnd.nextInt(3); val g = w.filter { it.first == k }
                val ink = d.take(count).flatMap { p -> val a = g[rnd.nextInt(g.size)].second; val cy = if (k == "Flat") a.maxOf { it.y1 } - .7f else (a.minOf { it.y0 } + a.maxOf { it.y1 }) / 2
                    a.map { it.move(x - a.minOf { b -> b.x0 }, y + (38 - p) / 2f - cy) }.also { x += a.maxOf { b -> b.x1 } - a.minOf { b -> b.x0 } + .15f + rnd.nextFloat() * .5f } }
                val r = InkInterpreter(ed, ids).apply(s, l, 0, ink)
                n.merge(k, 1, Int::plus); if (r.score.keys == listOf(0).plus(List(3) { if (k == "Flat") -count else count })) ok.merge(k, 1, Int::plus) else got.merge("$k $count: ${r.labels}", 1, Int::plus)
            }
        }
        println("claves e armaduras: " + n.keys.sorted().joinToString { "$it ${(ok[it] ?: 0) * 100 / n[it]!!}%" } + "\n" + got.entries.sortedByDescending { it.value }.take(25).joinToString("\n") { "${it.value}x ${it.key}" })
        assertTrue(ok.values.sum() > n.values.sum() * .7)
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

    /** Uma figura por compasso, escrita em tamanhos diferentes, com e sem ponto (na mesma leva ou depois do reconhecimento). */
    @Test fun `figuras e pontos em varios tamanhos`() {
        if (root == null) return
        val figs = mapOf("Whole-Note" to Base.WHOLE, "Half-Note" to Base.HALF, "Quarter-Note" to Base.QUARTER)
        val ws = writers(81..100); var worst = 1f
        for (k in listOf(.4f, .5f, .65f, .8f, 1f, 1.4f, 1.8f, 2.3f)) for ((name, base) in figs) for (mode in listOf("só", "ponto", "ponto depois", "toque depois")) {
            val rnd = Random(5); var ok = 0; var n = 0; val got = HashMap<String, Int>()
            for (w in ws) for ((_, raw) in w.filter { it.first == name }) {
                fun List<Stroke>.sized() = map { s -> Stroke(FloatArray(s.xs.size) { s.xs[it] * k }, FloatArray(s.ys.size) { s.ys[it] * k }) }
                val fig = raw.sized()
                val ids = Ids(); val ed = Edits(ids); var s = ed.newScore("", "", listOf("violin"), if (base == Base.WHOLE && mode != "só") TimeSig(6, 4) else TimeSig(4, 4), bars = 2)
                val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y; val m = l.systems[0].measures[0]
                val pos = 1 + rnd.nextInt(7)
                val hy = if (base == Base.WHOLE) (fig.minOf { it.y0 } + fig.maxOf { it.y1 }) / 2 else HeadFinder.find(fig, false).headY
                val x0 = m.contentX + 1 + rnd.nextFloat() * 3
                val ink = fig.map { it.move(x0 - fig.minOf { a -> a.x0 }, y + pos / 2f - hy) }
                val hx = if (base == Base.WHOLE) ink.maxOf { it.x1 } else HeadFinder.find(ink, false).headX + .7f * k
                val d = (if (mode == "toque depois") listOf(Stroke(floatArrayOf(0f, .03f), floatArrayOf(0f, .02f))) else w.filter { it.first == "Dot" }.let { it[rnd.nextInt(it.size)].second }.sized())
                val dot = d.map { it.move(hx + (.35f + rnd.nextFloat() * .7f) * k - d.minOf { a -> a.x0 }, y + pos / 2f + (rnd.nextFloat() - .6f) * .8f * k - (d.minOf { a -> a.y0 } + d.maxOf { a -> a.y1 }) / 2) }
                val ip = InkInterpreter(ed, ids)
                var kinds: List<String>
                if (mode == "só" || mode == "ponto") ip.apply(s, l, 0, if (mode == "só") ink else ink + dot).let { s = it.score; kinds = it.labels }
                else { val a = ip.apply(s, l, 0, ink); ip.accept(a); val b = ip.apply(a.score, Engraver(a.score).layout(), 0, a.rejected.map { ink[it] } + dot); s = b.score; kinds = a.labels + b.labels }
                val v = s.bar(0, 0, 0).voices[0].filter { !it.isRest }
                n++
                if (v.size == 1 && v[0].dur == Duration(base, if (mode == "só") 0 else 1) && v[0].notes.size == 1) ok++ else (kinds.joinToString("+") + " " + v.joinToString(" ") { it.dur.base.name + ".".repeat(it.dur.dots) + "x" + it.notes.size }).let { got[it] = (got[it] ?: 0) + 1 }
            }
            worst = minOf(worst, ok / n.toFloat())
            println("tamanho $k $name $mode: ${ok * 100 / n}% ${got.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.value}x ${it.key}" }}")
        }
        assertTrue(worst > .7f, "$worst")
    }

    /** Escreve compassos com símbolos reais lado a lado e confere o que entrou na partitura. */
    @Test fun `compassos escritos por escritores ineditos`() {
        if (root == null) return
        val figs = mapOf("Half-Note" to Base.HALF, "Quarter-Note" to Base.QUARTER, "Eighth-Note" to Base.EIGHTH, "Sixteenth-Note" to Base.N16)
        val rests = mapOf("Quarter-Rest" to Base.QUARTER, "Eighth-Rest" to Base.EIGHTH)
        val rnd = Random(7); var good = 0; var total = 0; var bars = 0; var perfect = 0; var nd = 0; var slow = 0L; val why = java.util.TreeMap<String, Int>()
        for ((w, net, hand) in writers(81..100).map(::split)) repeat(20) {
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
                
                val h = if (k in figs) truth(sm, b.flags > 0) else null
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
            val t0 = System.nanoTime(); val r = InkInterpreter(ed, ids, net, hand).apply(s, l, 0, ink); slow = maxOf(slow, System.nanoTime() - t0)
            val got = r.score.bar(0, 0, 0).voices[0].map { e -> e.dur.base to (e.notes.firstOrNull()?.pitch?.diatonic to (e.notes.firstOrNull()?.pitch?.alter ?: 0)) }
            // alinhamento por subsequência comum
            val d = Array(want.size + 1) { IntArray(got.size + 1) }
            for (i in want.indices) for (j in got.indices) d[i + 1][j + 1] = if (want[i] == got[j]) d[i][j] + 1 else maxOf(d[i][j + 1], d[i + 1][j])
            for (w0 in want.indices) if (want.size == got.size && want[w0] != got[w0]) (if (want[w0].first != got[w0].first) "valor ${want[w0].first}->${got[w0].first}" else if (want[w0].second.first != got[w0].second.first) "altura ${(want[w0].second.first ?: 99) - (got[w0].second.first ?: 99)}" else "acidente").let { why[it] = (why[it] ?: 0) + 1 }
            if (want.size != got.size) "tamanho ${got.size - want.size}".let { why[it] = (why[it] ?: 0) + 1 }
            good += d[want.size][got.size]; total += want.size; bars++; if (want == got) perfect++ else if (System.getenv("PAUTAS_VER") != null && want.size > got.size && nd++ < 24) draw(ink, want.joinToString(" ") { "${it.first}${it.second.first ?: "r"}" } + "|" + got.joinToString(" ") { "${it.first}${it.second.first ?: "r"}" }, r.labels.joinToString("+"), nd - 1)
        }
        if (System.getenv("PAUTAS_VER") != null) javax.imageio.ImageIO.write(sheet, "png", File("build/render/juntas.png"))
        println("compassos: ${good * 1000 / total / 10.0}% dos símbolos ($total), $perfect/$bars compassos perfeitos, pior tempo ${slow / 1_000_000} ms, $why")
        assertTrue(good > total * .8)
    }

    /**
     * Figuras juntas: colcheias e semicolcheias ligadas, acordes e notas quase encostadas. O HOMUS só tem símbolos isolados,
     * então as cabeças e hastes são reais (escritores inéditos), esticadas até a barra, e só as barras são sintéticas.
     */
    @Test fun `figuras juntas`() {
        if (root == null) return
        val split = writers(81..100).map(::split); val ws = split.map { it.first }; val styles = listOf("colcheias", "semicolcheias", "misto", "traço contínuo", "barra rabiscada", "acorde", "acorde de mínima", "acordes ligados", "notas apertadas", "colcheias soltas apertadas")
        val show = System.getenv("PAUTAS_VER"); val lines = (System.getenv("PAUTAS_K")?.split(",")?.map { it.toFloat() } ?: listOf(1f, 1.5f, 2f)).flatMap { k -> (System.getenv("PAUTAS_S")?.split(",") ?: styles).map { k to it } }.parallelStream().map { (k, style) ->
            var slow = 0L; val rnd = Random(11); var ok = 0; var n = 0; var hit = 0; var all = 0; val got = HashMap<String, Int>(); val why = java.util.TreeMap<String, Int>()
            fun j(a: Float) = (rnd.nextFloat() * 2 - 1) * a
            for ((w, net, hand) in split) repeat(System.getenv("PAUTAS_N")?.toInt() ?: 4) {
                val flagged = style == "colcheias soltas apertadas"; val half = style == "acorde de mínima"
                val beams = when (style) { "colcheias", "traço contínuo", "barra rabiscada", "acordes ligados" -> 1; "semicolcheias", "misto" -> 2; else -> 0 }
                val chord = style.startsWith("acorde")
                val name = if (half) "Half-Note" else if (flagged) "Eighth-Note" else "Quarter-Note"
                val pool = w.filter { it.first == name }.map { it.second }.filter { it.maxOf { s -> s.y1 } - it.minOf { s -> s.y0 } > 2.2f }
                val up = HeadFinder.find(pool[rnd.nextInt(pool.size)], flagged).up
                val same = pool.filter { HeadFinder.find(it, flagged).up == up }
                // cabeças escritas em traço separado da haste, do mesmo escritor ou de outro inédito
                fun heads(x: List<Pair<String, List<Stroke>>>) = x.filter { it.first == (if (half) "Half-Note" else "Quarter-Note") && it.second.size == 2 }.mapNotNull { (_, s) -> s.minBy { it.h }.takeIf { h -> h.h < 1.5f && h.w in .5f..2.2f && s.maxOf { it.h } > 2 } }
                val hs = heads(w).ifEmpty { ws.flatMap(::heads) }
                val count = if (chord && beams == 0) 1 + rnd.nextInt(2) else if (style == "misto") 3 else if (style == "traço contínuo") 2 else 2 + rnd.nextInt(3)
                val gap = if (beams > 0 || chord) .5f + rnd.nextFloat() * 1.2f else .15f + rnd.nextFloat() * .4f
                val base0 = 2 + rnd.nextInt(5); val poss = List(count) { (base0 + rnd.nextInt(-2, 3)).coerceIn(-1, 9) }
                val slope = j(.12f); val len = 3.3f + rnd.nextFloat()
                val line0 = if (up) poss.min() / 2f / k - len else poss.max() / 2f / k + len        // unidades da letra
                val ink = mutableListOf<Stroke>(); val want = mutableListOf<Pair<Base, List<Int>>>(); val tips = mutableListOf<Pair<Float, Float>>()
                var x = 0f
                for (i in 0 until count) {
                    val sm = same[rnd.nextInt(same.size)]; val hy = poss[i] / 2f / k
                    val sh = truth(sm, flagged)
                    val x0 = sm.minOf { it.x0 }; val far = if (up) sm.minOf { it.y0 } else sm.maxOf { it.y1 }
                    val ps = mutableListOf(poss[i])        // as outras cabeças do acorde ficam entre a primeira e a ponta da haste
                    if (chord) for (c in 0..rnd.nextInt(2)) ps += ps.last() - (if (up) 1 else -1) * (kotlin.math.ceil(1.9f * k).toInt() + rnd.nextInt(2))
                    val span = (ps.last() - poss[i]) / 2f / k
                    val tip = if (beams > 0) line0 + slope * x + j(.25f) + (if (chord) (if (up) -1 else 1) * 1.9f else 0f) else hy + far - sh.headY + span
                    val edge = if (up) sh.headY - .6f else sh.headY + .6f
                    fun fy(y: Float) = if ((y - edge) * (far - edge) > 0) (edge - sh.headY + hy) + (y - edge) / (far - edge) * (tip - (edge - sh.headY + hy)) else y - sh.headY + hy
                    val part = sm.map { s -> Stroke(FloatArray(s.xs.size) { s.xs[it] - x0 + x }, FloatArray(s.ys.size) { fy(s.ys[it]) }) }
                    if (style == "traço contínuo") ink += hs[rnd.nextInt(hs.size)].let { h -> h.move(x + (if (up) -h.x1 + 1.1f + j(.15f) else -h.x0 + j(.15f)), hy - (h.y0 + h.y1) / 2) } else ink += part
                    val sx = if (style == "traço contínuo") (if (up) x + 1.1f else x) else part.flatMap { s -> s.xs.indices.map { s.xs[it] to s.ys[it] } }.let { p -> if (up) p.minBy { it.second } else p.maxBy { it.second } }.first
                    tips += sx to tip
                    for (q in ps.drop(1)) ink += hs[rnd.nextInt(hs.size)].let { h -> h.move(x + (if (up) sx - x - h.x1 else sx - x - h.x0) + j(.15f), q / 2f / k - (h.y0 + h.y1) / 2) }
                    want += (if (half) Base.HALF else if (flagged) Base.EIGHTH else Base.entries[Base.QUARTER.ordinal + (if (style == "misto" && i == 0) 1 else beams)]) to ps.map { 38 - it }.sorted()
                    x += maxOf(part.maxOf { it.x1 } - x, 1f) + gap
                }
                fun bar(a: Pair<Float, Float>, b: Pair<Float, Float>, d: Float, scribble: Boolean = false): Stroke {
                    val xa = a.first - rnd.nextFloat() * .3f; val xb = b.first + rnd.nextFloat() * .3f; val m = 12 * (if (scribble) 3 else 1); val bow = j(.12f)
                    fun u(i: Int) = i / (m - 1f) * (if (scribble) 3 else 1)
                    fun t(i: Int): Float { val c = minOf(u(i).toInt(), if (scribble) 2 else 0); val v = u(i) - c; return if (c % 2 == 0) v else 1 - v }      // vai, volta e vai
                    val oa = j(.15f); val ob = j(.15f)
                    return Stroke(FloatArray(m) { xa + (xb - xa) * t(it) }, FloatArray(m) { a.second + oa + (b.second + ob - a.second - oa) * t(it) + d + bow * kotlin.math.sin(t(it) * 3.14f) + (if (scribble) u(it) * .12f else 0f) })
                }
                val inw = if (up) .75f else -.75f
                if (style == "traço contínuo") {
                    val (a, b) = tips; val ya = poss[0] / 2f / k; val yb = poss[1] / 2f / k
                    val p = listOf(a.first + j(.1f) to ya, a, b, b.first + j(.1f) to yb)
                    ink += Stroke(FloatArray(31) { i -> p[minOf(i / 10, 2)].first.let { q -> q + (p[minOf(i / 10, 2) + 1].first - q) * (i / 10f - minOf(i / 10, 2)) } + j(.03f) }, FloatArray(31) { i -> p[minOf(i / 10, 2)].second.let { q -> q + (p[minOf(i / 10, 2) + 1].second - q) * (i / 10f - minOf(i / 10, 2)) } + j(.03f) })
                } else if (beams > 0) { ink += bar(tips[0], tips.last(), 0f, style == "barra rabiscada"); if (beams > 1) ink += bar(tips[if (style == "misto") 1 else 0], tips.last(), inw) }
                val ids = Ids(); val ed = Edits(ids); val s = ed.newScore("", "", listOf("violin"), bars = 2)
                val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y; val m = l.systems[0].measures[0]
                val big = ink.map { s0 -> Stroke(FloatArray(s0.xs.size) { m.contentX + 1.5f + s0.xs[it] * k }, FloatArray(s0.ys.size) { y + s0.ys[it] * k }) }
                val t0 = System.nanoTime(); val r = InkInterpreter(ed, ids, net, hand).apply(s, l, 0, big); slow = maxOf(slow, System.nanoTime() - t0)
                val g = r.score.parts[0].staves[0].bars.flatMap { it.voices[0] }.filter { !it.isRest }.map { e -> e.dur.base to e.notes.map { it.pitch.diatonic } }
                val d = Array(want.size + 1) { IntArray(g.size + 1) }
                for (a in want.indices) for (b in g.indices) d[a + 1][b + 1] = if (want[a] == g[b]) d[a][b] + 1 else maxOf(d[a][b + 1], d[a + 1][b])
                hit += d[want.size][g.size]; all += want.size; n++
                if (g == want) ok++ else r.labels.joinToString("+").let { got[it] = (got[it] ?: 0) + 1 }
                if (g != want) (if (g.size != want.size) "quantidade" else if (g.map { it.first } != want.map { it.first }) "valor" else if (g.map { it.second.size } != want.map { it.second.size }) "cabeças" else "altura").let { why[it] = (why[it] ?: 0) + 1 }
                if (show == style && k == 1.5f && g != want && got.values.sum() <= 24) draw(big, "$want".replace("[(","").replace("), (", " ") + "|" + "$g".replace("), (", " ") , r.labels.joinToString("+"), got.values.sum() - 1)
            }
            Triple(ok, n, "juntas $k $style: ${ok * 100 / n}% grupos, ${hit * 100 / all}% notas, $why ${slow / 1_000_000} ms ${got.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.value}x ${it.key}" }}")
        }.toList()
        lines.forEach { println(it.third) }
        println("juntas: média ${lines.sumOf { it.first } * 1000 / lines.sumOf { it.second } / 10.0}%")
        if (show != null) javax.imageio.ImageIO.write(sheet, "png", File("build/render/juntas.png"))
    }

    private val sheet by lazy { BufferedImage(1800, 1200, BufferedImage.TYPE_INT_RGB).also { it.createGraphics().run { color = Color.WHITE; fillRect(0, 0, 1800, 1200) } } }
    private fun draw(ink: List<Stroke>, label: String, sub: String, i: Int) {
        val g = sheet.createGraphics(); val ox = i % 6 * 300 + 8f; val oy = i / 6 * 300 + 30f; val x0 = ink.minOf { it.x0 }; val y0 = ink.minOf { it.y0 }
        val z = minOf(280 / (ink.maxOf { it.x1 } - x0), 250 / (ink.maxOf { it.y1 } - y0), 22f); g.stroke = java.awt.BasicStroke(2f)
        ink.forEachIndexed { c, s -> g.color = Color.getHSBColor(c * .37f, 1f, .7f); g.drawPolyline(IntArray(s.xs.size) { (ox + (s.xs[it] - x0) * z).toInt() }, IntArray(s.xs.size) { (oy + (s.ys[it] - y0) * z).toInt() }, s.xs.size) }
        g.color = Color.BLACK; g.apply { font = font.deriveFont(9f) }.drawString(label.replace("QUARTER","Q").replace("EIGHTH","E"), ox, oy - 14); g.drawString(sub.replace("-Note", ""), ox, oy - 4)
    }

    /** Cifras montadas com letras e acidentes de quem ficou fora do treino. PAUTAS_CIFRAS=<saida.bin.teste.json de train_chords.py>. */
    @Test fun `cifras de escritores ineditos`() {
        val file = System.getenv("PAUTAS_CIFRAS")?.let(::File); if (root == null || file == null) return
        val rnd = Random(7); val w = writers(81..100)
        val letters = Json.decodeFromString<Map<String, List<List<List<List<Float>>>>>>(file.readText()).mapValues { (_, l) -> l.map { s -> s.map { t -> Stroke(FloatArray(t.size) { t[it][0] }, FloatArray(t.size) { t[it][1] }) } }.filter { it.size <= 4 } } +
            mapOf("#" to "Sharp", "b" to "Flat").mapValues { (_, n) -> w.flatten().filter { it.first == n }.map { it.second } }
        fun line(vararg v: Float) = Stroke(floatArrayOf(v[0], v[2]), floatArrayOf(v[1], v[3]))
        fun write(t: String, x: Float, base: Float): List<Stroke> { var at = x; val k = rnd.nextDouble(.9, 1.6).toFloat(); val gap = rnd.nextDouble(.1, .6).toFloat() * k
            return t.flatMapIndexed { i, c -> val s = when (c) { '/' -> listOf(line(1.2f, 0f, 0f, 2.8f)); '+' -> listOf(line(0f, .7f, 1.4f, .7f), line(.7f, 0f, .7f, 1.4f)); '°' -> letters.getValue("0").random(rnd).map { it.scale(.45f) }; else -> letters.getValue("$c").random(rnd) }
                val big = i == 0 || t[i - 1] == '/' || c == '/'; val m = if (big) k else k * rnd.nextDouble(.65, .95).toFloat()
                val g = s.map { it.scale(m) }; val x0 = g.minOf { it.x0 }; val y1 = g.maxOf { it.y1 }; val dy = base - y1 - if (big) 0f else rnd.nextDouble(.0, .6).toFloat()
                g.map { it.move(at - x0, dy) }.also { at = it.maxOf { it.x1 } + gap } } }
        val suf = listOf("", "", "", "m", "m", "7", "7", "m7", "7M", "6", "9", "4", "°", "m6", "+", "5", "13", "m7b5")
        val ids = Ids(); val ed = Edits(ids); val s = ed.newScore("", "", listOf("violin", "cello"), bars = 6); val lay = Engraver(s).layout(); val sys = lay.systems[0]
        val ok = HashMap<String, IntArray>(); val wrong = HashMap<String, Int>(); var ns = 0L; var cnt = 0
        fun tally(k: String, hit: Boolean) { ok.getOrPut(k) { IntArray(2) }.let { it[1]++; if (hit) it[0]++ } }
        repeat(2000) { n ->
            val r = "CDEFGAB".random(rnd).toString() + listOf("", "", "#", "b").random(rnd).let { a -> a }
            val root = if (r in listOf("Cb", "Fb", "E#", "B#")) r.take(1) else r
            val t = root + suf.random(rnd) + if (rnd.nextInt(6) == 0) "/" + "CDEFGAB".random(rnd) else ""
            val m = sys.measures[n % 2 + 0]; val st = sys.staves[n / 2 % 2]
            val ink = write(t, m.contentX + 1, st.y - rnd.nextDouble(.8, 2.0).toFloat())
            val t0 = System.nanoTime(); val res = InkInterpreter(ed, ids).apply(s, lay, 0, ink); ns += System.nanoTime() - t0; cnt++
            val got = res.score.bar(st.part, 0, m.index).chords.joinToString(" ") { it.text }
            tally("cifra inteira", got == t); tally("tônica", Chords.parts(got)?.first == root); if (t.length == 1) tally("só letra", got == t); if (root.length == 2 && t.length == 2) tally("letra e acidente", got == t)
            tally("nada lido", got == ""); if (got != t) wrong.merge("$t→$got", 1, Int::plus)
        }
        for ((k, v) in ok) println("$k: ${v[0] * 1000 / v[1] / 10.0}% de ${v[1]}")
        println("${ns / cnt / 1000} us por cifra; erros: " + wrong.keys.take(60).joinToString(" "))
        // símbolos musicais escritos no mesmo lugar não podem virar cifra
        val bad = HashMap<String, IntArray>()
        for (x in w) for ((l, g) in x) { val h = g.maxOf { it.y1 }; val x0 = g.minOf { it.x0 }; val m = sys.measures[1]
            val res = InkInterpreter(ed, ids).apply(s, lay, 0, g.map { it.move(m.contentX + 3 - x0, sys.staves[0].y - 1 - h) })
            bad.getOrPut(l) { IntArray(2) }.let { it[1]++; if (res.score.parts[0].staves[0].bars[1].chords.isNotEmpty()) it[0]++ } }
        println("virou cifra: ${bad.values.sumOf { it[0] } * 1000 / bad.values.sumOf { it[1] } / 10.0}%; " + bad.filter { it.value[0] > 0 }.entries.sortedByDescending { it.value[0] }.joinToString { "${it.key} ${it.value[0]}/${it.value[1]}" })
    }
}
