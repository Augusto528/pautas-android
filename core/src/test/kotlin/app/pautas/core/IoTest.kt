package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.io.*
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.playback.Performance
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.*
import kotlin.test.*

class IoTest {
    private val ids = Ids()

    /** Conteúdo musical sem identificadores, para comparar ida e volta. */
    private fun Score.essence() = parts.map { p ->
        p.instrument to p.staves.map { st ->
            val at = st.bars.flatMapIndexed { m, b -> b.voices.flatMapIndexed { v, evs -> evs.mapIndexed { i, e -> e.id to Triple(m, v, i) } } }.toMap()
            Triple(st.clefs to st.bars.map { it.changes }, st.bars.map { b -> b.voices.filter { it.isNotEmpty() }.map { v -> v.map { e ->
                listOf(e.dur.base, e.dur.dots, e.dur.tuplet?.let { it.actual to it.normal }, e.notes, e.articulations, e.dynamic, e.text) } } },
                st.spans.map { Triple(it.type, at[it.start], at[it.end]) })
        }
    }

    @Test fun `musicxml ida e volta preserva a musica`() {
        val s = sample(ids).completed(ids)
        val xml = MusicXml.write(s, ids)
        File("build/render").mkdirs(); File("build/render/sample.musicxml").writeText(xml)
        val r = MusicXml.read(xml.toByteArray(), ids)
        assertEquals(emptyList(), r.warnings)
        s.essence().zip(r.score.essence()).forEach { (a, b) ->
            assertEquals(a.first, b.first)
            a.second.zip(b.second).forEach { (x, y) ->
                assertEquals(x.first, y.first); x.second.zip(y.second).forEachIndexed { m, (o, i) -> assertEquals(o, i, "${a.first} compasso ${m + 1}") }
                assertEquals(x.third.toSet(), y.third.toSet())
            }
        }
        assertEquals(s.measures.map { it.copy(time = null) }, r.score.measures.map { it.copy(time = null) })
        assertEquals(s.times, r.score.times); assertEquals(s.title to s.composer, r.score.title to r.score.composer)
        Engraver(r.score).layout()
    }

    @Test fun `mxl compactado e arquivos invalidos`() {
        val s = sample(ids)
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z ->
            z.putNextEntry(ZipEntry("META-INF/container.xml")); z.write("<container><rootfiles><rootfile full-path=\"m.xml\"/></rootfiles></container>".toByteArray())
            z.putNextEntry(ZipEntry("m.xml")); z.write(MusicXml.write(s, ids).toByteArray())
        } }.toByteArray()
        assertEquals(s.parts.size, MusicXml.read(zip, ids).score.parts.size)
        assertFailsWith<IOException> { MusicXml.read("<html/>".toByteArray(), ids) }
        assertFailsWith<IOException> { MusicXml.read("lixo".toByteArray(), ids) }
        assertFailsWith<IOException> { Midi.read("MThd123".toByteArray(), "", ids) }
    }

    @Test fun `anacruse e transposicao desconhecida na importacao`() {
        val x = """<score-partwise><part-list><score-part id="P1"><part-name>Cornet in A</part-name><midi-instrument id="i"><midi-program>57</midi-program></midi-instrument></score-part></part-list>
            <part id="P1"><measure number="0" implicit="yes"><attributes><divisions>2</divisions><key><fifths>-3</fifths></key><time><beats>3</beats><beat-type>4</beat-type></time><transpose><chromatic>-3</chromatic></transpose></attributes>
            <note><pitch><step>C</step><octave>5</octave></pitch><duration>2</duration><type>quarter</type></note></measure>
            <measure number="1"><note><pitch><step>D</step><octave>5</octave></pitch><duration>6</duration><type>half</type><dot/></note></measure></part></score-partwise>"""
        val r = MusicXml.read(x.toByteArray(), ids)
        assertEquals(TPQ, r.score.capacity(0)); assertEquals(0, r.score.keys[0]); assertEquals("trumpet", r.score.parts[0].instrument)
        assertEquals(72 - 3, r.score.parts[0].inst.sounding(r.score.bar(0, 0, 0).voices[0][0].notes[0].pitch))
    }

    @Test fun `midi ida e volta mantem alturas e tempos`() {
        val ed = Edits(ids)
        var s = ed.newScore("Teste", "", listOf("violin", "clarinet"), TimeSig(3, 4), 1, 90.0, 4)
        s = s.fill(0, 0, listOf("g4:q a4:e b4:e d5:q", "c5:h. ", "f#5:s e5:s d5:e g4:h"), ids).fill(1, 0, listOf("c5:e d5:e e5:e r:e g5:q", "a4:h."), ids)
        s = ed.toggleTuplet(s, s.bar(1, 0, 0).voices[0].take(3).map { it.id }.toSet(), 3, 2)
        val r = Midi.read(Midi.write(s), "x", ids)
        assertEquals(s.times[0], r.times[0]); assertEquals(1, r.keys[0]); assertEquals(90.0, r.measures[0].bpm)
        fun notes(x: Score) = Performance.of(x).notes.map { Triple(it.part, it.start, it.key) }.sortedWith(compareBy({ it.first }, { it.second }))
        assertEquals(notes(s), notes(r)); assertEquals("clarinet", r.parts[1].instrument)
        assertEquals(3, r.bar(1, 0, 0).voices[0].count { it.dur.tuplet != null })
    }

    @Test fun `repeticoes e casas`() {
        fun o(vararg m: Measure) = Performance.order(m.toList())
        assertEquals(listOf(0, 1, 0, 1, 2), o(Measure(), Measure(repeatEnd = true), Measure()))
        assertEquals(listOf(0, 1, 2, 1, 3, 4), o(Measure(), Measure(repeatStart = true), Measure(volta = 1, repeatEnd = true), Measure(volta = 2), Measure()))
        assertEquals(listOf(0, 1, 2, 1, 2, 3), o(Measure(), Measure(repeatStart = true), Measure(repeatEnd = true), Measure()))
        assertEquals(listOf(0, 1, 0, 2), o(Measure(), Measure(volta = 1, repeatEnd = true), Measure()))
    }

    @Test fun `execucao une ligaduras e interpreta dinamica e fermata`() {
        val ed = Edits(ids)
        var s = ed.newScore("", "", listOf("flute"), bpm = 60.0, bars = 2).fill(0, 0, listOf("c5:h c5:h", "d5:q e5:q f5:h"), ids)
        fun id(m: Int, i: Int) = s.bar(0, 0, m).voices[0][i].id
        s = ed.toggleTie(s, setOf(id(0, 0))); s = ed.setDynamic(s, setOf(id(0, 0)), Dynamic.P); s = ed.setDynamic(s, setOf(id(1, 2)), Dynamic.F)
        s = ed.toggleSpan(s, setOf(id(1, 0), id(1, 2)), SpanType.CRESCENDO); s = ed.toggleArticulation(s, setOf(id(1, 2)), Articulation.FERMATA)
        val p = Performance.of(s)
        assertEquals(4, p.notes.size); assertTrue(p.notes[0].end > TPQ * 3)
        assertTrue(p.notes.map { it.velocity }.zipWithNext().all { (a, b) -> b >= a }); assertEquals(Dynamic.F.velocity, p.notes[3].velocity)
        assertEquals(4.0 + 2 + 2 * 1.8, p.seconds(p.length), 1e-6); assertEquals(TPQ * 5, p.tick(5.0))
    }
}
