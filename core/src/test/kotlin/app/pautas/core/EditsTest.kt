package app.pautas.core

import app.pautas.core.edit.*
import app.pautas.core.io.Library
import app.pautas.core.layout.Engraver
import app.pautas.core.playback.Performance
import app.pautas.core.model.*
import kotlin.test.*

class EditsTest {
    private val ids = Ids()
    private val ed = Edits(ids)
    private fun score(vararg bars: String, time: TimeSig = TimeSig(4, 4)) = ed.newScore("", "", listOf("violin"), time, bars = maxOf(4, bars.size)).fill(0, 0, bars.toList(), ids)
    private fun Score.v(m: Int) = bar(0, 0, m).voices[0]
    private fun Score.show(m: Int) = v(m).joinToString(" ") { e -> (if (e.isRest) "r" else e.notes.joinToString("+") { "cdefgab"[it.pitch.step].toString() + it.pitch.octave + if (it.tie) "~" else "" }) + ":" + e.dur.base.name + ".".repeat(e.dur.dots) }
    private fun at(m: Int, i: Int) = Loc(0, 0, m, 0, i)

    @Test fun `apagar uma pausa deixa as outras`() {
        val ids = Ids(); val ed = Edits(ids)
        var s = ed.newScore("", "", listOf("violin"), bars = 2).fill(0, 0, listOf("r:q r:e r:h", "c5:q r:q r:h"), ids)
        fun v(m: Int) = s.bar(0, 0, m).voices[0].map { it.dur.base }
        s = ed.delete(s, setOf(s.bar(0, 0, 0).voices[0][1].id)); assertEquals(listOf(Base.QUARTER, Base.HALF), v(0))
        s = ed.delete(s, setOf(s.bar(0, 0, 0).voices[0][1].id)); assertEquals(listOf(Base.QUARTER), v(0))
        s = ed.delete(s, setOf(s.bar(0, 0, 0).voices[0][0].id)); assertEquals(emptyList(), v(0))
        s = ed.delete(s, setOf(s.bar(0, 0, 1).voices[0][0].id)); assertEquals(listOf(Base.QUARTER, Base.QUARTER, Base.HALF), v(1))   // a nota vira pausa, as pausas ficam
    }

    @Test fun `inserir desloca e consome pausas finais mas recusa excesso`() {
        val s = ed.insert(score("c4:q e4:q r:h"), at(0, 1), parse("d4:q", ids)[0])
        assertEquals("c4:QUARTER d4:QUARTER e4:QUARTER", s.show(0))
        assertFailsWith<EditException> { ed.insert(score("c4:w"), at(0, 1), parse("d4:q", ids)[0]) }
    }

    @Test fun `apagar troca nota por pausa e encurta a ligadura`() {
        var s = score("c4:q d4:q e4:q f4:q")
        s = ed.toggleSpan(s, s.v(0).map { it.id }.toSet(), SpanType.SLUR)
        assertEquals(1, s.parts[0].staves[0].spans.size)
        s = ed.delete(s, setOf(s.v(0)[3].id))
        assertEquals("c4:QUARTER d4:QUARTER e4:QUARTER", s.show(0)); assertEquals(listOf(Span(SpanType.SLUR, s.v(0)[0].id, s.v(0)[2].id)), s.parts[0].staves[0].spans)
        assertTrue(ed.delete(s, setOf(s.v(0)[1].id, s.v(0)[2].id)).parts[0].staves[0].spans.isEmpty())
        s = ed.delete(s, setOf(s.v(0)[1].id))
        assertEquals("c4:QUARTER r:QUARTER e4:QUARTER", s.show(0))
        s = ed.delete(s, setOf(s.v(0)[1].id))
        assertEquals("c4:QUARTER e4:QUARTER", s.show(0))
    }

    @Test fun `mudar a figura preserva o que vem depois`() {
        var s = score("c4:h d4:q e4:q")
        s = ed.setDuration(s, s.v(0)[0].id, Base.QUARTER, 0)
        assertEquals("c4:QUARTER r:QUARTER d4:QUARTER e4:QUARTER", s.show(0))
        s = ed.setDuration(s, s.v(0)[0].id, Base.QUARTER, 1)
        assertEquals("c4:QUARTER. r:EIGHTH d4:QUARTER e4:QUARTER", s.show(0))
        assertFailsWith<EditException> { ed.setDuration(s, s.v(0)[2].id, Base.HALF, 0) }
    }

    @Test fun `tercina ocupa o tempo exato e pode ser desfeita`() {
        var s = score("c4:e d4:e e4:e f4:h")
        val g = s.v(0).take(3).map { it.id }.toSet()
        s = ed.toggleTuplet(s, g, 3, 2)
        assertEquals(TPQ * 3, s.v(0).sumOf { it.ticks })
        assertEquals(TPQ * 3 / 2 + TPQ * 2, ed.toggleTuplet(s, setOf(s.v(0)[1].id), 3, 2).v(0).sumOf { it.ticks })
        assertFailsWith<EditException> { ed.toggleTuplet(score("c4:q d4:e"), emptySet<Long>() + score("c4:q").v(0)[0].id + 1, 3, 2).let { if (it.v(0).none { e -> e.dur.tuplet != null }) throw EditException("") } }
    }

    @Test fun `mudar a formula redistribui e liga notas partidas`() {
        val s = ed.setTime(score("c4:q d4:q e4:h", "f4:w"), 0, TimeSig(3, 4))
        assertEquals("c4:QUARTER d4:QUARTER e4~:QUARTER", s.show(0))
        assertEquals("e4:QUARTER f4~:HALF", s.show(1))
        assertEquals("f4:HALF r:QUARTER", s.show(2))
        assertEquals(s.measures.size, s.parts[0].staves[0].bars.size)
    }

    @Test fun `armadura e acidentes anteriores definem a nota nova`() {
        var s = ed.setKey(score("f#4:q"), 0, 0)
        assertEquals(1, ed.defaultAlter(s, at(0, 1), 31)); assertEquals(0, ed.defaultAlter(s, at(1, 0), 31))
        s = ed.setKey(s, 0, -2)
        assertEquals(-1, ed.defaultAlter(s, at(1, 0), Pitch(6, 4).diatonic))
        // clarinete em Si♭ lê dois sustenidos a mais
        assertEquals(0, Instrument.byId("clarinet").writtenKey(-2)); assertEquals(1, Instrument.byId("horn").writtenKey(0)); assertEquals(3, Instrument.byId("alto-sax").writtenKey(0))
    }

    @Test fun `copiar e colar entre compassos cria identificadores novos`() {
        val s = score("c4:q d4:q", "e4:h")
        val all = s.locate().map { it.second.id }.toSet()
        val r = ed.paste(s, ed.copy(s, all), at(3, 0))
        assertEquals("c4:QUARTER d4:QUARTER", r.show(3)); assertEquals("e4:HALF", r.show(4)); assertEquals(5, r.measures.size)
        assertEquals(r.locate().count(), r.locate().map { it.second.id }.toSet().size)
    }

    @Test fun `inserir e apagar compassos preserva formula e armadura`() {
        var s = ed.setKey(ed.setTime(score("c4:w"), 1, TimeSig(3, 4)).fill(0, 0, listOf("c4:w", "d4:h.", "e4:h.", "f4:q"), ids), 1, 3)
        s = ed.deleteMeasures(s, 1, 1)
        assertEquals(TimeSig(3, 4), s.times[1]); assertEquals(3, s.keys[1]); assertEquals("e4:HALF.", s.show(1))
        s = ed.addMeasures(s, 0)
        assertEquals(TimeSig(4, 4), s.times[0]); assertEquals("c4:WHOLE", s.show(1)); assertEquals(null, s.measures[1].time)
        assertFailsWith<EditException> { ed.deleteMeasures(s, 0, s.measures.size - 1) }
    }

    @Test fun `mover e transpor respeitam a armadura`() {
        var s = ed.setKey(score("e4:q"), 0, 1)
        s = ed.moveSteps(s, setOf(s.v(0)[0].id), 1)
        assertEquals(Pitch(3, 4, 1), s.v(0)[0].notes[0].pitch)
        assertEquals(Pitch(3, 5, 1), ed.transpose(s, setOf(s.v(0)[0].id), 12).v(0)[0].notes[0].pitch)
        assertEquals(67, ed.transpose(s, setOf(s.v(0)[0].id), 1).v(0)[0].notes[0].pitch.midi)
    }

    @Test fun `clave no meio do compasso muda a posicao e guarda o som`() {
        val ids = Ids(); val ed = Edits(ids); var s = ed.newScore("", "", listOf("cello"), bars = 4).fill(0, 0, listOf("c3:q d3:q e3:q f3:q", "g3:h a3:h"), ids)
        val sound = Performance.of(s).notes.map { it.key to it.start }
        s = ed.setClef(s, 0, 0, 0, Clef(Sign.C, 1), 2 * TPQ)
        val st = s.parts[0].staves[0]
        assertEquals(listOf(Clef.BASS, Clef.BASS, Clef(Sign.C, 1)), listOf(st.clefAt(0, 0), st.clefAt(0, TPQ), st.clefAt(0, 2 * TPQ))); assertEquals(Clef(Sign.C, 1), st.clefs[3])
        assertEquals(sound, Performance.of(s).notes.map { it.key to it.start })
        val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y

        assertEquals((st.clefs[1].top - Pitch(3, 3).diatonic) / 2f + y, l.events[s.bar(0, 0, 0).voices[0][3].id]!!.heads[0].y)
        val c = l.clefs.single { it.tick == 2 * TPQ }; assertTrue(c.x > l.events[s.bar(0, 0, 0).voices[0][1].id]!!.x && c.x + 2 < l.events[s.bar(0, 0, 0).voices[0][2].id]!!.x)
        assertSame(c, l.clefHit(0, c.x + 1, y + 2)); assertEquals(Clef.BASS, l.clefAt(l.systems[0], l.systems[0].staves[0], c.x - .5f)); assertEquals(c.clef, l.clefAt(l.systems[0], l.systems[0].staves[0], c.x + 3))
        assertEquals(s, Library.decode(Library.encode(s)))
        // a fórmula nova leva a clave junto com a música
        val t = ed.setTime(s, 0, TimeSig(3, 8)).parts[0].staves[0]
        assertEquals(listOf(1 to TPQ / 2), t.bars.flatMapIndexed { m, b -> b.changes.map { m to it.tick } })
        assertEquals(Clef.TREBLE, ed.setClef(s, 0, 0, 2, Clef.TREBLE, TPQ).let { ed.setTime(it, 2, TimeSig(1, 4)) }.parts[0].staves[0].clefs.last())
        assertEquals(st.copy(bars = st.bars.map { it.copy(changes = emptyList()) }), ed.removeClef(s, 0, 0, 0, 2 * TPQ).parts[0].staves[0])
        assertEquals(Clef(Sign.C, 1), ed.deleteMeasures(s, 0, 0).parts[0].staves[0].clefs[0])
        assertFailsWith<EditException> { ed.setClef(s, 0, 0, 0, Clef.BASS, 4 * TPQ) }
    }

    @Test fun `arquivo antigo abre com as mesmas claves`() {
        val ids = Ids(); val s = Edits(ids).newScore("", "", listOf("viola", "guitar", "drums"), bars = 1); val text = Library.encode(s)
        for (n in listOf("ALTO", "TREBLE_8VB", "PERCUSSION")) assertTrue("\"clef\":\"$n\"" in text, n)
        assertEquals(s, Library.decode(text)); assertFailsWith<java.io.IOException> { Library.decode(text.replace("ALTO", "H9")) }
    }
}
