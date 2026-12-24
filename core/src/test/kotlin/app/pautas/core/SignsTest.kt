package app.pautas.core

import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.MusicXml
import app.pautas.core.layout.*
import app.pautas.core.model.*
import app.pautas.core.playback.Performance
import kotlin.test.*

/** Letra, apoggiatura, linha de oitava, som real e anotações. */
class SignsTest {
    private val ids = Ids(); private val ed = Edits(ids)
    private fun score(inst: String, vararg bars: String, key: Int = 0) = ed.newScore("", "", listOf(inst), key = key, bars = bars.size).fill(0, 0, bars.toList(), ids)
    private fun Score.ids(m: Int = 0) = bar(0, 0, m).voices[0].map { it.id }
    private fun Score.midis() = Performance.of(this).notes.map { it.key }
    private fun texts(s: Score) = Engraver(s).layout().pages.flatMap { it.prims }.filterIsInstance<Text>().map { it.s }

    @Test fun `letra vai uma silaba por nota, pulando pausas e ligaduras`() {
        var s = score("flute", "c5:q d5:q r:q e5:q", "f5:h f5:q g5:q")
        s = ed.toggleTie(s, setOf(s.ids(1)[0]))
        s = ed.setLyrics(s, s.ids()[0], 0, "A-mor _ sem fim")
        assertEquals(listOf("A-", "mor", null, "_", "sem", null, "fim"), s.locate().map { it.second.lyrics.getOrNull(0) }.toList())
        assertEquals("A-mor _ sem fim", ed.lyrics(s, s.ids()[0], 0)); assertEquals("mor _ sem fim", ed.lyrics(s, s.ids()[1], 0))
        s = ed.setLyrics(s, s.ids()[1], 1, "* dois"); assertEquals("* * dois", ed.lyrics(s, s.ids()[0], 1)); assertEquals("A-mor _ sem fim", ed.lyrics(s, s.ids()[0], 0))
        assertTrue(texts(s).containsAll(listOf("A", "mor", "sem", "fim", "dois", "-")))
        assertFailsWith<EditException> { ed.setLyrics(s, s.ids()[0], 0, "a b c d e f") }
        val xml = MusicXml.write(s, ids); assertTrue("<syllabic>begin</syllabic><text>A</text>" in xml && "<syllabic>end</syllabic><text>mor</text>" in xml)
        assertEquals(s.locate().map { it.second.lyrics }.toList(), MusicXml.read(xml.toByteArray(), ids).score.locate().map { it.second.lyrics }.toList())
    }

    @Test fun `apoggiatura soa antes da nota e acompanha a transposicao`() {
        var s = score("flute", "c5:q e5:q", "g5:q")
        s = ed.toggleGrace(s, s.ids()[1], Pitch(3, 5, 1)); s = ed.toggleGrace(s, s.ids(1)[0], Pitch(5, 5))
        val n = Performance.of(s).notes
        assertEquals(listOf(72, 78, 76, 81, 79), n.map { it.key }); assertEquals(TPQ, n[2].start); assertTrue(n[1].start < TPQ && n[1].end == TPQ)
        assertEquals(listOf(84, 90, 88, 93, 91), ed.transpose(s, s.locate().map { it.second.id }.toSet(), 12).midis())
        assertEquals(s.locate().map { it.second.graces }.toList(), MusicXml.read(MusicXml.write(s, ids).toByteArray(), ids).score.locate().filter { !it.second.isRest }.map { it.second.graces }.toList())
        assertTrue(ed.toggleGrace(s, s.ids()[1], Pitch(3, 5)).bar(0, 0, 0).voices[0][1].graces.isEmpty())
        assertFailsWith<EditException> { val r = score("flute", "r:q"); ed.toggleGrace(r, r.ids()[0], Pitch(0, 5)) }
    }

    @Test fun `linha de oitava muda o som e deixa as notas no lugar`() {
        val s = score("flute", "c5:q d5:q e5:q f5:q", "g5:q")
        fun ys(q: Score) = Engraver(q).layout().events.values.sortedBy { it.id }.map { it.heads[0].y - Engraver(q).layout().systems[0].staves[0].y }
        val up = ed.toggleSpan(s, setOf(s.ids()[1], s.ids()[2]), SpanType.OTTAVA_UP)
        assertEquals(listOf(72, 86, 88, 77, 79), up.midis()); assertEquals(ys(s), ys(up)); assertTrue("8va" in texts(up))
        val l = Engraver(up).layout(); val e = l.events.getValue(s.ids()[1]); assertEquals(38 + 7, l.topAt(l.systems[0], l.systems[0].staves[0], e.x + .6f)); assertEquals(38, l.topAt(l.systems[0], l.systems[0].staves[0], l.events.getValue(s.ids(1)[0]).x + .6f))
        assertEquals(s.midis(), ed.toggleSpan(up, setOf(s.ids()[1], s.ids()[2]), SpanType.OTTAVA_UP).midis())
        assertEquals(s, ed.erase(up, setOf(Mark.Line(up.parts[0].staves[0].spans[0]))))
        assertFailsWith<EditException> { ed.toggleSpan(up, setOf(s.ids()[2], s.ids()[3]), SpanType.OTTAVA_DOWN) }
        val back = MusicXml.read(MusicXml.write(up, ids).toByteArray(), ids).score; assertEquals(up.midis(), back.midis()); assertEquals(SpanType.OTTAVA_UP, back.parts[0].staves[0].spans.single().type)
        assertEquals(listOf(60, 74, 76, 77, 79), ed.toggleSpan(s, setOf(s.ids()[0]), SpanType.OTTAVA_DOWN).midis())
    }

    @Test fun `som real nao muda o que soa e volta igual`() {
        for (inst in Instrument.all.filter { !it.drums }) for (key in -7..7) {
            val s = score(inst.id, "c4:q d#4+f4:q eb4:q bb4:q", key = key); val c = s.inConcert(true)
            assertEquals(s.midis(), c.midis(), "${inst.id} $key"); assertEquals(s.midis(), c.inConcert(false).midis(), "${inst.id} $key")
            assertEquals(MusicXml.write(c.inConcert(false), ids), MusicXml.write(c, ids))
            if (inst.transposing) assertEquals(key, c.writtenKey(c.parts[0], 0))
        }
        val cl = score("clarinet", "e4:q g4:q"); assertEquals(cl, cl.inConcert(true).inConcert(false)); assertEquals(listOf(1, 3), cl.inConcert(true).bar(0, 0, 0).voices[0].map { it.notes[0].pitch.step })
        val ctrl = score("contrabass", "e3:q"); assertEquals(ctrl.parts, ctrl.inConcert(true).parts)
    }

    @Test fun `anotacao acompanha o compasso e e gravada`() {
        var s = score("flute", "c5:q", "d5:q", "e5:q"); s = ed.draw(s, 0, 0, 1, listOf(2f, 4f), listOf(-2f, -3f))
        assertEquals(s, Library.decode(Library.encode(s)))
        assertEquals(2, ed.addMeasures(s, 0).drawings.single().measure); assertEquals(0, ed.deleteMeasures(s, 0, 0).drawings.single().measure); assertEquals(emptyList(), ed.deleteMeasures(s, 1, 1).drawings)
        val l = Engraver(s).layout(); val k = l.pages[0].prims.filterIsInstance<Ink>().single()
        assertEquals(l.systems[0].measures[1].x0 + 2, k.xs[0]); assertEquals(Mark.Drawn(s.drawings[0].id), l.markAt(0, (k.xs[0] + k.xs[1]) / 2, (k.ys[0] + k.ys[1]) / 2, .3f))
        assertEquals(emptyList(), ed.erase(s, setOf(k.mark!!)).drawings)
    }
}
