package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.layout.*
import app.pautas.core.model.*
import app.pautas.core.recognition.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.*

/** Traços sintéticos simples; a avaliação com escrita real está em [HomusEval]. */
class InkTest {
    private val ids = Ids(); private val ed = Edits(ids)
    private var s = ed.newScore("", "", listOf("violin", "viola"), bars = 3)
    private var l = Engraver(s).layout()
    private val y get() = l.systems[0].staves[0].y
    private fun x(m: Int) = l.systems[0].measures[m].contentX + 1

    private fun path(vararg p: Pair<Float, Float>): Stroke {
        val xs = mutableListOf<Float>(); val ys = mutableListOf<Float>()
        p.toList().zipWithNext { a, b -> for (i in 0 until 8) { xs += a.first + (b.first - a.first) * i / 8; ys += a.second + (b.second - a.second) * i / 8 } }
        return Stroke((xs + p.last().first).toFloatArray(), (ys + p.last().second).toFloatArray())
    }
    private fun ring(cx: Float, cy: Float, rx: Float, ry: Float, turns: Float = 1f) = (turns * 24).toInt().let { n ->
        Stroke(FloatArray(n + 1) { cx + rx * (if (turns > 1) .4f + .6f * (it % 7) / 6 else 1f) * cos(it * PI / 12).toFloat() }, FloatArray(n + 1) { cy + ry * (if (turns > 1) .4f + .6f * (it % 5) / 4 else 1f) * sin(it * PI / 12).toFloat() }) }
    private fun head(x: Float, y: Float) = ring(x, y, .65f, .45f, 3f)
    private fun quarter(x: Float, y: Float) = listOf(head(x, y), path(x + .6f to y - .1f, x + .65f to y - 3.4f))
    private fun half(x: Float, y: Float) = listOf(ring(x, y, .65f, .45f), path(x + .65f to y, x + .68f to y - 3.4f))

    private val ink = InkInterpreter(ed, ids)
    private fun write(vararg st: List<Stroke>): InkResult = ink.apply(s, l, 0, st.toList().flatten()).also { ink.accept(it); s = it.score; l = Engraver(s).layout() }
    private fun show(m: Int, p: Int = 0) = s.bar(p, 0, m).voices[0].joinToString(" ") { e -> (if (e.isRest) "r" else e.notes.joinToString("+") { n -> "cdefgab"[n.pitch.step] + (when (n.pitch.alter) { 1 -> "#"; -1 -> "b"; else -> "" }) + n.pitch.octave + if (n.tie) "~" else "" }) + ":" + e.dur.base.name + ".".repeat(e.dur.dots) }
    private fun pos(m: Int, i: Int) = l.events[s.bar(0, 0, m).voices[0][i].id]!!

    @Test fun `notas viram figuras na altura escrita e na pauta certa`() {
        val a = x(0); val r = write(quarter(a, y + 3), half(a + 3.5f, y + 2.5f), quarter(a + 7, y + 1.5f))
        assertNull(r.message, r.labels.toString()); assertEquals("g4:QUARTER a4:HALF c5:QUARTER", show(0))
        write(quarter(x(1), l.systems[0].staves[1].y + 2)); assertEquals("c4:QUARTER", show(1, 1))
    }

    @Test fun `haste escrita depois da cabeca ja reconhecida`() {
        val a = x(0); val h = half(a, y + 2.5f); val q = quarter(a + 9, y + 1.5f)
        write(h.take(1)); assertEquals("a4:WHOLE", show(0))
        assertEquals(emptyList(), write(h.drop(1)).rejected); assertEquals("a4:HALF", show(0))
        write(q.take(1)); assertEquals("a4:HALF c5:QUARTER", show(0))
        val at = pos(0, 1).x + .6f     // a nota se ajusta ao espaçamento; a haste vai onde ela ficou
        val r = write(quarter(at, y + 1.5f).drop(1)); assertEquals(emptyList(), r.rejected, r.message); assertEquals("a4:HALF c5:QUARTER", show(0))
    }

    @Test fun `ponto e haste valem no lugar onde a nota foi escrita, mesmo depois de ela se ajustar`() {
        fun tap(x: Float, y: Float) = listOf(Stroke(floatArrayOf(x, x + .03f), floatArrayOf(y, y + .02f)))
        val a = x(0) + 5; write(half(a, y + 2.5f)); assertTrue(a - pos(0, 0).x > 3)     // o espaçamento puxou a nota para a esquerda
        write(tap(a + 1.4f, y + 2.3f)); assertEquals("a4:HALF.", show(0))
        val b = x(1) + 5; val h = half(b, y + 1.5f); write(h.take(1)); assertEquals("c5:WHOLE", show(1))
        write(h.drop(1)); assertEquals("c5:HALF", show(1))
        val n = pos(1, 0); write(tap(n.x + 1.9f, y + 1.3f)); assertEquals("c5:HALF.", show(1))   // e também no lugar novo
        s = s.fill(0, 0, listOf("", "", "g4:q r:q"), ids); l = Engraver(s).layout()
        val r = pos(2, 1); write(tap(r.x + 1.9f, y + 1.6f)); assertEquals("g4:QUARTER r:QUARTER.", show(2))
    }

    @Test fun `pausas em qualquer ponto da escrita dao o mesmo resultado`() {
        val blank = s; val a = x(0) + .5f
        val all = listOf(quarter(a, y + 3), quarter(a + 4, y + 2.5f), half(a + 8, y + 1.5f)).flatten()
        val wrong = (0 until 32).mapNotNull { mask ->
            s = blank; l = Engraver(s).layout(); val ink = InkInterpreter(ed, ids); var batch = listOf<Stroke>(); val log = mutableListOf<String>()
            all.forEachIndexed { i, st ->
                batch = batch + st
                if (i == 5 || mask shr i and 1 == 1) { val r = ink.apply(s, l, 0, batch); ink.accept(r); log += r.labels.joinToString("+"); batch = r.rejected.map { batch[it] }; s = r.score; l = Engraver(s).layout() }
            }
            show(0).takeIf { it != "g4:QUARTER a4:QUARTER c5:HALF" || batch.isNotEmpty() }?.let { "$mask: $it, sobrou ${batch.size} $log" }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test fun `compasso cheio recusa e devolve o traco`() {
        s = s.fill(0, 0, listOf("c5:w"), ids); l = Engraver(s).layout()
        val r = write(quarter(l.systems[0].measures[0].x1 - 2.2f, y + 2))
        assertEquals(listOf(0, 1), r.rejected); assertEquals("c5:WHOLE", show(0)); assertTrue(r.message!!.contains("Não cabe"))
    }

    @Test fun `acorde, ponto, acidente e colcheias ligadas sobre notas existentes`() {
        s = s.fill(0, 0, listOf("g4:q a4:q b4:h"), ids); l = Engraver(s).layout()
        val n = pos(0, 0)
        write(listOf(head(n.x + .6f, y + 2))); assertEquals("g4+b4:QUARTER a4:QUARTER b4:HALF", show(0))
        val a = pos(0, 0); val b = pos(0, 1)
        write(listOf(path(a.stemX!! to a.tipY, b.stemX!! to b.tipY))); assertEquals("g4+b4:EIGHTH r:EIGHTH a4:EIGHTH r:EIGHTH b4:HALF", show(0))
        val c = pos(0, 4)
        s = ed.delete(s, setOf(pos(0, 3).id)); l = Engraver(s).layout()
        val q = pos(0, 0)
        val sharp = q.x - 1.9f
        val r = write(listOf(path(sharp + .3f to y + 1.6f, sharp + .3f to y + 4.4f), path(sharp + .9f to y + 1.6f, sharp + .9f to y + 4.4f), path(sharp - .1f to y + 2.7f, sharp + 1.3f to y + 2.4f), path(sharp - .1f to y + 3.7f, sharp + 1.3f to y + 3.4f)))
        assertTrue(show(0).startsWith("g#4+b4"), r.labels.toString()); assertNotNull(c)
    }

    @Test fun `colcheias e semicolcheias ligadas, em qualquer ordem e tamanho`() {
        for (k in listOf(1f, 1.6f)) for (beams in 1..2) for (order in 0..2) {
            s = ed.newScore("", "", listOf("violin"), bars = 2); l = Engraver(s).layout()
            val a = x(0) + 1; val top = y - 2.5f * k
            fun at(p: Pair<Float, Float>) = a + p.first * k to p.second
            val ys = listOf(3f, 2.5f, 2f, 2.5f)
            val heads = ys.mapIndexed { i, h -> ring(a + i * 2f * k, y + h, .65f * k, .45f * k, 3f) }
            val stems = ys.mapIndexed { i, h -> path(at(i * 2f + .62f to y + h), at(i * 2f + .66f to top + .1f)) }
            val bars = List(beams) { b -> path(at(.5f to top + b * .8f * k), at(6.8f to top + .15f + b * .8f * k)) }
            write(when (order) { 0 -> heads.zip(stems).flatMap { it.toList() } + bars; 1 -> heads + bars + stems; else -> bars + stems.reversed() + heads })
            val d = if (beams == 1) "EIGHTH" else "N16"
            assertEquals("g4:$d a4:$d b4:$d a4:$d", show(0).substringBefore(" r:"), "tamanho $k, $beams barras, ordem $order")
        }
    }

    @Test fun `acordes, notas encostadas e barra sem levantar a caneta`() {
        val a = x(0)
        write(listOf(head(a, y + 3), head(a, y + 2), head(a + .05f, y + 1), path(a + .62f to y + 3, a + .66f to y - 2.6f)), listOf(ring(a + 4, y + 3.5f, .65f, .45f), ring(a + 4, y + 2.5f, .65f, .45f), path(a + 4.65f to y + 3.5f, a + 4.68f to y - .8f)))
        assertEquals("g4+b4+d5:QUARTER f4+a4:HALF", show(0).substringBefore(" r:"))
        val b = x(1)
        write(quarter(b, y + 3), quarter(b + 1.6f, y + 3), listOf(head(b + 4, y + 3), head(b + 6, y + 2.5f), path(b + 4.6f to y + 2.9f, b + 4.65f to y - 1, b + 6.65f to y - 1.1f, b + 6.6f to y + 2.4f)))
        assertEquals("g4:QUARTER g4:QUARTER g4:EIGHTH a4:EIGHTH", show(1).substringBefore(" r:"))
    }

    @Test fun `a letra pequena vale o mesmo que a grande`() {
        for (k in listOf(.4f, .55f, .75f)) {
            s = ed.newScore("", "", listOf("violin"), bars = 2); l = Engraver(s).layout(); val a = x(0) + 1
            fun small(i: Int, h: Float) = listOf(ring(a + i * 2f * k, y + h, .65f * k, .45f * k, 3f), path(a + (i * 2 + .62f) * k to y + h, a + (i * 2 + .66f) * k to y + h - 3.4f * k))
            val r = InkInterpreter(ed, ids).apply(s, l, 0, small(0, 3f) + small(2, 2.5f) + small(4, 2f)); s = r.score
            assertEquals("g4:QUARTER a4:QUARTER b4:QUARTER", show(0), "tamanho $k: ${r.labels}")
        }
    }

    @Test fun `o compasso guarda espaco ate encher, e o que passa da barra fica nele`() {
        fun wide(m: Int) = l.systems[0].measures[m].let { it.x1 - it.contentX }
        s = ed.newScore("", "", listOf("piano"), bars = 8).fill(0, 1, listOf("c3:q c3:q c3:q c3:q"), ids); l = Engraver(s).layout()
        var free = Float.MAX_VALUE
        for (n in 1..3) { s = s.fill(0, 0, listOf(List(n) { "g4:q" }.joinToString(" ")), ids); l = Engraver(s).layout()
            free = minOf(free, l.systems[0].measures[0].x1 - pos(0, n - 1).right); assertTrue(wide(0) >= 17, "$n: ${wide(0)}") }
        assertTrue(free > 6.5f, "$free")
        // a cabeça em cima da barra completa o compasso; bem depois dela, já é do outro
        val bar = l.systems[0].measures[0].x1; val before = s
        write(quarter(bar + .3f, y + 2)); assertEquals("g4:QUARTER g4:QUARTER g4:QUARTER b4:QUARTER", show(0)); assertEquals("", show(1))
        s = before; l = Engraver(s).layout(); write(quarter(bar + 2.5f, y + 2)); assertEquals("b4:QUARTER", show(1))
        // quatro semicolcheias ligadas que começam dentro e terminam fora
        s = before; l = Engraver(s).layout(); val a = bar - 3.5f
        write(*Array(4) { i -> listOf(head(a + i * 2, y + 2), path(a + i * 2 + .62f to y + 1.9f, a + i * 2 + .66f to y - 1.5f)) }, listOf(path(a + .5f to y - 1.5f, a + 6.8f to y - 1.5f), path(a + .5f to y - .8f, a + 6.8f to y - .8f)))
        assertEquals(before.bar(0, 0, 0).voices[0].size + 4, s.bar(0, 0, 0).voices[0].size, show(0) + " | " + show(1)); assertEquals("", show(1))
        // cheio, volta ao tamanho natural; alargado pela pessoa, cresce
        val full = Engraver(before.fill(0, 0, listOf("g4:q g4:q g4:q g4:q"), ids)).layout().systems[0].measures.size; assertTrue(full >= Engraver(before).layout().systems[0].measures.size)
        s = ed.editMeasure(before, 0) { it.copy(wide = 4) }; val w = wide(0); l = Engraver(s).layout(); assertTrue(wide(0) > w * 1.3f, "$w ${wide(0)}")
    }

    @Test fun `ligadura de valor e de expressao`() {
        s = s.fill(0, 0, listOf("a4:q a4:q c5:h"), ids); l = Engraver(s).layout()
        fun arc(a: EventPos, b: EventPos) = listOf(Stroke(FloatArray(20) { a.x + .6f + (b.x - a.x) * it / 19 }, FloatArray(20) { y + 5.2f + 1.1f * sin(it * PI / 19).toFloat() }))
        write(arc(pos(0, 0), pos(0, 1))); assertEquals("a4~:QUARTER a4:QUARTER c5:HALF", show(0))
        write(arc(pos(0, 0), pos(0, 2))); assertEquals(SpanType.SLUR, s.parts[0].staves[0].spans.single().type)
    }

    @Test fun `dinamica, garfo, barra e rabisco`() {
        s = s.fill(0, 0, listOf("a4:q b4:q c5:h"), ids); l = Engraver(s).layout()
        val a = pos(0, 0); val c = pos(0, 2)
        val f = write(listOf(path(a.x to y + 7.5f, a.x + .3f to y + 5f), Stroke(FloatArray(14) { a.x + .75f - .5f * cos(it * PI / 13).toFloat() * (if (it > 11) .3f else 1f) }, FloatArray(14) { y + 5.7f - .6f * sin(it * PI / 9).toFloat() })))
        assertEquals(Dynamic.P, s.bar(0, 0, 0).voices[0][0].dynamic, f.labels.toString())
        write(listOf(path(c.x to y + 6, a.x + 2 to y + 6.6f, c.x to y + 7.2f))); assertEquals(SpanType.CRESCENDO, s.parts[0].staves[0].spans.single().type)
        val e = l.systems[0].measures[2].x1 - 3
        write(listOf(path(e to y, e to y + 4))); assertEquals(4, s.measures.size)
        val p = pos(0, 1)
        write(listOf(path(*Array(9) { (p.x + if (it % 2 == 0) -.8f else 2f) to p.heads[0].y - .4f + it * .1f }))); assertEquals("a4:QUARTER r:QUARTER c5:HALF", show(0))
    }

    @Test fun `clave no meio do compasso e armadura escritas a mao`() {
        write(quarter(x(0), y + 3), quarter(x(0) + 4, y + 2), quarter(x(0) + 8, y + 1))
        val a = pos(0, 1).x + 1.9f
        // clave de fá pouco antes da terceira nota
        write(listOf(Stroke(FloatArray(24) { a + .2f + 1.1f * sin(it * 4.4 / 23 - .7).toFloat() }, FloatArray(24) { y + .2f + it * .14f }), ring(a + 1.9f, y + .5f, .12f, .12f, 2f), ring(a + 1.9f, y + 1.5f, .12f, .12f, 2f)))
        assertEquals(listOf(ClefChange(2 * TPQ, Clef.BASS)), s.bar(0, 0, 0).changes)
        fun sharp(x: Float, c: Float) = listOf(path(x + .3f to y + c - 1.4f, x + .3f to y + c + 1.4f), path(x + .9f to y + c - 1.4f, x + .9f to y + c + 1.4f), path(x - .1f to y + c - .3f, x + 1.3f to y + c - .6f), path(x - .1f to y + c + .7f, x + 1.3f to y + c + .4f))
        val b = l.systems[0].measures[1].contentX + .5f
        write(sharp(b, 1f), sharp(b + 1.9f, 2.5f))          // fá e dó na clave de fá
        assertEquals(listOf(0, 2, 2), s.keys.take(3))
    }

    /** O que a caneta escreve, um rabisco por cima apaga, um de cada vez. */
    @Test fun `rabisco apaga clave, acidente, barra dupla e barra final sozinhos`() {
        fun zig(x0: Float, y0: Float, x1: Float, y1: Float) = listOf(path(*Array(9) { (if (it % 2 == 0) x0 else x1) to y0 + (y1 - y0) * it / 8 }))
        fun over(k: Mark) = l.pages[0].prims.filter { it.mark == k }.map { box(it) }.let { b ->
            val x = (b.minOf { it[0] } + b.maxOf { it[2] }) / 2; val top = maxOf(b.minOf { it[1] }, y); write(zig(x - 1.3f, top - .2f, x + 1.3f, minOf(b.maxOf { it[3] }, y + 4.5f))) }
        s = s.fill(0, 0, listOf("a4:q b4:q c5:h", "a4:h"), ids); s = ed.setAlter(s, setOf(s.bar(0, 0, 0).voices[0][1].id), -1)
        s = ed.setClef(s, 0, 0, 1, Clef.BASS); l = Engraver(s).layout()
        val b = s.bar(0, 0, 0).voices[0][1].id
        assertEquals(listOf("Scratch"), over(Mark.ClefAt(0, 0, 1, 0)).labels); assertNull(s.bar(0, 0, 1).clef); assertEquals("a4:QUARTER bb4:QUARTER c5:HALF", show(0)); assertEquals("a4:HALF", show(1))
        over(Mark.Accidental(b, 34)); assertEquals("a4:QUARTER b4:QUARTER c5:HALF", show(0))
        fun bar(m: Int, vararg dx: Float) = l.systems[0].measures[m].x1.let { x -> write(dx.map { path(x - it to y, x - it to y + 4) }) }
        bar(1, 1.2f, .5f).let { assertEquals(Barline.DOUBLE, s.measures[1].barline, it.labels.toString()) }
        over(Mark.Bar(1)); assertEquals(Barline.NORMAL, s.measures[1].barline)
        bar(1, .5f); assertEquals(Barline.DOUBLE, s.measures[1].barline); bar(1, .3f); assertEquals(Barline.FINAL, s.measures[1].barline)
        over(Mark.Bar(1)); assertEquals(Barline.NORMAL, s.measures[1].barline); assertEquals(3, s.measures.size)
        over(Mark.Bar(2)); assertEquals(Barline.NORMAL, s.measures[2].barline)
        bar(2, 1.2f, .5f).let { assertEquals(Barline.FINAL, s.measures[2].barline, it.labels.toString()) }
        assertEquals(3, s.measures.size); assertEquals("a4:QUARTER b4:QUARTER c5:HALF", show(0))
        assertNotNull(over(Mark.ClefAt(0, 0, 0, 0)).message)
    }

    // ---- cifras ----

    private fun f(x: Float, y: Float) = listOf(path(x + 1.6f to y - 2.6f, x to y - 2.6f), path(x to y - 2.6f, x to y), path(x to y - 1.4f, x + 1.2f to y - 1.4f))
    private fun c(x: Float, y: Float) = listOf((0..20).map { (PI * (.25 + it * 1.5 / 20)) }.let { a -> Stroke(FloatArray(21) { x + 1 + cos(a[it]).toFloat() }, FloatArray(21) { y - 1.3f - 1.3f * sin(a[it]).toFloat() }) })
    private fun sharp(x: Float, y: Float) = listOf(path(x + .35f to y - 2f, x + .25f to y), path(x + .85f to y - 2.1f, x + .75f to y - .1f), path(x to y - 1.2f, x + 1.1f to y - 1.4f), path(x to y - .6f, x + 1.1f to y - .8f))
    private fun seven(x: Float, y: Float) = listOf(path(x to y - 2f, x + 1.1f to y - 2f, x + .4f to y))
    private fun chords(m: Int, p: Int = 0) = s.bar(p, 0, m).chords.joinToString(" ") { "${it.tick * 4 / TPQ / 4}:${it.text}" }

    @Test fun `cifra acima da pauta, com sufixo escrito depois, e borracha por rabisco`() {
        val a = x(0); val r = write(f(a, y - 1.5f)); assertEquals("0:F", chords(0), r.labels.toString()); assertEquals("", show(0)); assertEquals(emptyList(), r.rejected)
        write(sharp(a + 2, y - 1.5f), seven(a + 3.6f, y - 1.7f)); assertEquals("0:F#7", chords(0))
        // a mesma leva pode trazer nota e cifra; cada uma vai para o seu lugar
        write(quarter(x(1), y + 3), c(x(1), y - 1.5f), f(x(1) + 7, y - 1.5f)); assertEquals("g4:QUARTER", show(1)); assertEquals("0:C", chords(1).substringBefore(" ")); assertTrue(chords(1).endsWith(":F"))
        // entre as pautas, vale a de baixo
        write(f(x(2), l.systems[0].staves[1].y - 1.2f)); assertEquals("0:F", chords(2, 1)); assertEquals("", chords(2))
        val b = l.chordBox(Mark.Chord(0, 0, 0, 0))!!
        write(listOf(path(*Array(9) { (if (it % 2 == 0) b[0] - .5f else b[2] + .5f) to b[1] + (b[3] - b[1]) * it / 8 }))); assertEquals("", chords(0))
    }

    @Test fun `sustenido junto de nota acima da pauta continua sendo acidente`() {
        write(quarter(x(0) + 2, y - 3)); write(sharp(pos(0, 0).x - 2f, y - 1.95f)); assertEquals("e6", s.bar(0, 0, 0).voices[0][0].notes[0].let { "cdefgab"[it.pitch.step] + "${it.pitch.octave}" }); assertEquals("", chords(0)); assertEquals(1, s.bar(0, 0, 0).voices[0][0].notes[0].pitch.alter)
    }
}
