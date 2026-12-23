package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.layout.*
import app.pautas.core.model.*
import kotlin.test.*

class EngraverTest {
    @Test fun `grava a partitura de exemplo dentro das margens`() {
        val s = sample()
        val l = Engraver(s).layout()
        l.pages.forEachIndexed { i, p -> Render.png(p, "sample-$i", 14f) }
        assertEquals(s.measures.indices.toList(), l.systems.flatMap { it.measures.map { m -> m.index } })
        assertEquals(s.locate().map { it.second.id }.toSet(), l.events.keys)
        for (sys in l.systems) assertTrue(sys.measures.last().x1 <= l.pages[0].w && sys.bottom <= l.pages[0].h)
        for (m in l.systems.flatMap { it.measures }) assertTrue(m.xs.toList().zipWithNext().all { (a, b) -> b > a }, "colunas fora de ordem em ${m.index}")
    }

    @Test fun `partitura orquestral longa é gravada em tempo interativo`() {
        val ids = Ids(); val ed = Edits(ids)
        var s = ed.newScore("Longa", "", TEMPLATES.last().second, bars = 200)
        for (p in s.parts.indices) s = s.fill(p, 0, List(200) { "c5:e d5:e e5:e f5:e g5:q r:q" }, ids)
        repeat(3) { Engraver(s).layout() }
        val t = System.nanoTime(); val l = Engraver(s).layout(); val ms = (System.nanoTime() - t) / 1_000_000
        println("200 compassos x ${s.parts.size} partes: $ms ms, ${l.pages.size} páginas")
        assertTrue(ms < 1500)
    }

    @Test fun `armadura cabe na pauta em qualquer clave`() {
        val ids = Ids(); val ed = Edits(ids)
        fun ys(c: Clef, key: Int) = Engraver(ed.setClef(ed.newScore("", "", listOf("violin"), key = key, bars = 1), 0, 0, 0, c)).layout().let { l -> l.pages[0].prims.filterIsInstance<Glyph>().filter { it.cp == 0xE260 || it.cp == 0xE262 }.map { it.y - l.systems[0].staves[0].y } }
        assertEquals(listOf(0f, 1.5f, -.5f, 1f, 2.5f, .5f, 2f), ys(Clef.TREBLE, 7)); assertEquals(listOf(2f, .5f, 2.5f, 1f, 3f, 1.5f, 3.5f), ys(Clef.TREBLE, -7))
        assertEquals(listOf(1f, 2.5f, .5f), ys(Clef.BASS, 3)); assertEquals(listOf(2.5f, 1f, 3f), ys(Clef.ALTO, -3)); assertEquals(listOf(3f, 1f, 2.5f, .5f), ys(Clef.TENOR, 4))
        for (g in listOf(Sign.G, Sign.F, Sign.C)) for (l in 1..5) for (k in listOf(7, -7)) assertTrue(ys(Clef(g, l), k).all { it in -1f..5f }, "$g$l $k ${ys(Clef(g, l), k)}")
    }
}
