package app.pautas.core

import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.MusicXml
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.playback.Performance
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.jupiter.api.Timeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Defeitos achados na revisão da 2.0. */
@Timeout(60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ReviewTest {
    private val id = Ids(); private val ed = Edits(id)
    private fun flute(vararg bars: String, time: TimeSig = TimeSig(4, 4)) = ed.newScore("x", "", listOf("flute"), time, bars = bars.size).fill(0, 0, bars.toList(), id)
    private fun Score.ids(m: Int) = bar(0, 0, m).voices[0].map { it.id }

    @Test fun `repeticao logo depois das casas termina`() {
        // A :|1 |2 |: B :|
        val ms = listOf(Measure(repeatStart = true), Measure(volta = 1, repeatEnd = true), Measure(volta = 2), Measure(repeatStart = true), Measure(repeatEnd = true))
        assertEquals(listOf(0, 1, 0, 2, 3, 4, 3, 4), Performance.order(ms))
        assertEquals(listOf(0, 1, 0, 2, 3, 3), Performance.order(ms.take(3) + Measure(repeatEnd = true)))
    }

    @Test fun `ultima casa com repeticao nao volta de novo`() {
        val ms = listOf(Measure(), Measure(volta = 1, repeatEnd = true), Measure(volta = 2, repeatEnd = true), Measure())
        assertEquals(listOf(0, 1, 0, 2, 3), Performance.order(ms))
    }

    @Test fun `so a segunda casa marcada ainda toca`() { assertEquals(listOf(0, 1), Performance.order(listOf(Measure(volta = 2), Measure(volta = 2)))) }

    @Test fun `trinado soa em semifusa e depois de ligadura`() {
        var s = flute("c5:t d5:t e5:e e5:q r:h"); s = ed.setDuration(s, s.ids(0)[0], Base.N64, 0)
        val i = s.ids(0); s = ed.toggleArticulation(s, setOf(i[0]), Articulation.TRILL); s = ed.toggleTie(s, setOf(i[3])); s = ed.toggleArticulation(s, setOf(i[4]), Articulation.TRILL)
        val n = Performance.of(s).notes
        assertTrue(n.any { it.start == 0 }); assertTrue(n.any { it.start == s.bar(0, 0, 0).voices[0].take(3).sumOf { e -> e.ticks } })
    }

    @Test fun `apagar o fim de uma linha de oitava encurta a linha`() {
        var s = flute("c5:q d5:q e5:q f5:q"); val i = s.ids(0); s = ed.toggleSpan(s, i.toSet(), SpanType.OTTAVA_UP)
        s = ed.delete(s, setOf(i[3]))
        assertEquals(listOf(Span(SpanType.OTTAVA_UP, i[0], i[2])), s.parts[0].staves[0].spans)
        assertEquals(6, s.bar(0, 0, 0).voices[0][0].notes[0].pitch.octave)
    }

    @Test fun `apagar a ultima nota da tercina deixa a pausa dela`() {
        var s = flute("c5:e d5:e e5:e"); val i = s.ids(0); s = ed.toggleTuplet(s, i.toSet(), 3, 2)
        s = ed.delete(s, setOf(i[2]))
        assertEquals(TPQ, s.bar(0, 0, 0).voices[0].sumOf { it.ticks }); assertTrue(s.bar(0, 0, 0).voices[0][2].isRest)
        assertTrue(ed.delete(s, i.toSet()).bar(0, 0, 0).isEmpty)
    }

    @Test fun `colar leva ligaduras e nao apaga o resto do ultimo compasso`() {
        var s = flute("c5:q d5:q e5:q f5:q", "g5:q r:q r:h", "", "a4:q b4:q c5:q d5:q"); val i = s.ids(0)
        s = ed.toggleSpan(s, setOf(i[2], i[3]), SpanType.SLUR)
        val c = ed.copy(s, setOf(i[2], i[3], s.ids(1)[0]))
        s = ed.paste(s, c, Loc(0, 0, 2, 0, 0))
        assertEquals(listOf("E", "F"), s.bar(0, 0, 2).voices[0].map { "CDEFGAB"[it.notes[0].pitch.step].toString() })
        assertEquals(listOf("G", "B", "C", "D"), s.bar(0, 0, 3).voices[0].map { "CDEFGAB"[it.notes[0].pitch.step].toString() })
        assertTrue(Span(SpanType.SLUR, s.ids(2)[0], s.ids(2)[1]) in s.parts[0].staves[0].spans)
    }

    @Test fun `escrever sobre uma pausa toma o lugar dela`() {
        val s = flute("c5:q r:q e5:h"); val i = s.ids(0)
        val a = ed.over(s, i[1], parse("d5:e", id)[0])!!
        assertEquals(listOf("CEN", "D8", "R8", "E2"), a.bar(0, 0, 0).voices[0].mapIndexed { k, e -> if (k == 0) "CEN" else (if (e.isRest) "R" else "CDEFGAB"[e.notes[0].pitch.step].toString()) + (TPQ * 4 / e.ticks) })
        assertEquals(null, ed.over(s, i[1], parse("d5:h", id)[0]))
    }

    @Test fun `orquestra inteira cabe na pagina`() {
        val s = ed.newScore("Sinfonia", "", TEMPLATES.last().second, bars = 8); val l = Engraver(s).layout()
        assertTrue(l.systems.all { it.bottom <= l.pages[it.page].h }); assertEquals(297f / 210, l.pages[0].h / l.pages[0].w, .01f)
    }

    @Test fun `o comeco de uma obra longa e uma partitura inteira`() {
        var s = flute("c5:w", "d5:w", "e5:w"); s = ed.toggleSpan(s, setOf(s.ids(0)[0], s.ids(2)[0]), SpanType.SLUR)
        assertEquals(2, Engraver(s.start(2)).layout().events.size); assertEquals(s, s.start(9))
    }

    @Test fun `excluir o primeiro compasso passa a clave adiante sem criar outra`() {
        var s = flute("c5:w", "d5:w"); s = ed.setClef(s, 0, 0, 0, Clef.BASS, 2 * TPQ); s = ed.deleteMeasures(s, 0, 0)
        assertEquals(Clef.BASS, s.parts[0].staves[0].clef); assertEquals(null, s.bar(0, 0, 0).clef)
    }

    @Test fun `midi com tempo absurdo vira mensagem`() {
        val head = "MThd".toByteArray() + byteArrayOf(0, 0, 0, 6, 0, 0, 0, 1, 0, 96) + "MTrk".toByteArray()
        for (delta in listOf(byteArrayOf(-1, -1, -1, 127), byteArrayOf(-1, -1, -1, -1, 127))) { val t = delta + byteArrayOf(0x90.toByte(), 60, 90, 10, 0x80.toByte(), 60, 0)
            assertFailsWith<java.io.IOException> { Library.read(head + byteArrayOf(0, 0, 0, t.size.toByte()) + t, "x") } }
    }

    @Test fun `uma partitura ilegivel nao impede levar as outras`() {
        val dir = Files.createTempDirectory("lib").toFile(); val lib = Library(dir); lib.create(flute("c5:w").copy(title = "Boa")); val bad = lib.create(flute("c5:w").copy(title = "Ruim"))
        File(dir, "$bad/score.json").writeText("{"); File(dir, "$bad/score.json.bak").delete()
        val out = ByteArrayOutputStream(); assertEquals(listOf("Ruim"), lib.pack(out)); assertEquals(setOf("Boa.musicxml"), MusicXml.entries(out.toByteArray()).keys)
    }

    // ---- revisão da 2.1 ----

    private fun Score.notes(m: Int) = bar(0, 0, m).voices[0]

    @Test fun `mudar o acidente de uma nota ligada muda as duas`() {
        val s = flute("r:h f5:h", "f5:h r:h").let { ed.toggleTie(it, setOf(it.ids(0)[1])) }
        for (n in listOf(s.ids(0)[1], s.ids(1)[0])) { val a = ed.setAlter(s, setOf(n), 1)
            assertEquals(listOf(1, 1), listOf(a.notes(0)[1], a.notes(1)[0]).map { it.notes[0].pitch.alter }); assertEquals(1, Performance.of(a).notes.size) }
    }

    @Test fun `ligadura de valor acompanha a frase e se desfaz quando a nota seguinte muda`() {
        val s = flute("f5:h f5:h").let { ed.toggleTie(it, setOf(it.ids(0)[0])) }; val i = s.ids(0)
        fun tie(q: Score) = q.notes(0)[0].notes[0].tie
        assertTrue(tie(ed.moveSteps(s, i.toSet(), 1))); assertTrue(tie(ed.transpose(s, i.toSet(), 3)))
        assertTrue(!tie(ed.moveSteps(s, setOf(i[1]), 1))); assertTrue(!tie(ed.transpose(s, setOf(i[0]), 12))); assertTrue(!tie(ed.delete(s, setOf(i[1]))))
        assertTrue(!tie(ed.setDuration(s, i[0], Base.QUARTER, 0)))
        val c = ed.paste(s.let { ed.addMeasures(it, 1) }, ed.copy(s, i.toSet()), Loc(0, 0, 1, 0, 0)); assertTrue(c.notes(1)[0].notes[0].tie)
        assertTrue(!ed.paste(s.let { ed.addMeasures(it, 1) }, ed.copy(s, setOf(i[0])), Loc(0, 0, 1, 0, 0)).notes(1)[0].notes[0].tie)
    }

    @Test fun `nota ligada num compasso incompleto tambem soa`() {
        val s = flute("f5:h", "f5:h").let { ed.toggleTie(it, setOf(it.ids(0)[0])) }
        assertEquals(listOf(0, 4 * TPQ), Performance.of(s).notes.map { it.start })
    }

    @Test fun `inserir e copiar nao partem uma quialtera`() {
        val s = flute("f5:e g5:e a5:e", "").let { ed.toggleTuplet(it, it.ids(0).toSet(), 3, 2) }
        assertFailsWith<EditException> { ed.insert(s, Loc(0, 0, 0, 0, 1), parse("c5:q", id)[0]) }
        // copiar só uma nota do grupo leva a figura comum
        val c = ed.paste(s, ed.copy(s, setOf(s.ids(0)[1])), Loc(0, 0, 1, 0, 0)); assertEquals(null, c.notes(1)[0].dur.tuplet)
        val w = ed.paste(s, ed.copy(s, s.ids(0).toSet()), Loc(0, 0, 1, 0, 0)); assertEquals(3, w.notes(1).count { it.dur.tuplet != null })
    }

    @Test fun `inserir num compasso cheio nao come as pausas de uma quialtera`() {
        var s = flute("c5:q d5:q e5:q"); parse("f5:e g5:e a5:e", id).also { l -> s = s.copy(parts = s.parts.map { p -> p.copy(staves = p.staves.map { st -> st.copy(bars = st.bars.map { b -> b.copy(voices = listOf(b.voices[0] + l.map { it.copy(dur = Duration(Base.EIGHTH, 0, Tuplet(3, 2, 999))) })) }) }) }) }
        s = ed.delete(s, s.ids(0).drop(4).toSet())
        assertFailsWith<EditException> { ed.insert(s, Loc(0, 0, 0, 0, 0), parse("c5:e", id)[0]) }
    }

    @Test fun `sforzando vale so para a nota dele`() {
        var s = flute("c5:q d5:q e5:q f5:q"); val i = s.ids(0)
        s = ed.setDynamic(s, setOf(i[0]), Dynamic.P); s = ed.setDynamic(s, setOf(i[1]), Dynamic.SFZ); s = ed.setDynamic(s, setOf(i[2]), Dynamic.FP)
        assertEquals(listOf(48, 116, 96, 48), Performance.of(s).notes.map { it.velocity })
    }

    @Test fun `dinamica escrita numa pauta do piano vale para as duas`() {
        var s = ed.newScore("x", "", listOf("piano"), bars = 1).fill(0, 0, listOf("c5:w"), id).fill(0, 1, listOf("c3:w"), id)
        s = ed.setDynamic(s, setOf(s.bar(0, 0, 0).voices[0][0].id), Dynamic.PP); assertEquals(listOf(34, 34), Performance.of(s).notes.map { it.velocity })
        s = ed.setDynamic(s, setOf(s.bar(0, 1, 0).voices[0][0].id), Dynamic.F); assertEquals(setOf(34, 92), Performance.of(s).notes.map { it.velocity }.toSet())
    }

    @Test fun `fermatas ao mesmo tempo nao freiam duas vezes`() {
        var s = ed.newScore("x", "", listOf("flute", "violin"), bars = 2).fill(0, 0, listOf("c5:w", "c5:w"), id).fill(1, 0, listOf("c5:h d5:h", "c5:w"), id)
        s = ed.toggleArticulation(s, setOf(s.bar(0, 0, 0).voices[0][0].id, s.bar(1, 0, 0).voices[0][1].id), Articulation.FERMATA)
        assertEquals(listOf(100 / 1.8, 100.0), Performance.of(s).tempos.map { it.bpm })
    }

    @Test fun `musicxml guarda andamento sem numero, nota guia nao desloca e compasso comprido nao perde notas`() {
        val s = ed.editMeasure(flute("c5:w", ""), 1) { it.copy(tempoText = "Meno mosso") }
        assertEquals("Meno mosso", MusicXml.read(Library.xml(s), id).score.measures[1].tempoText)
        fun xml(body: String) = """<score-partwise><part-list><score-part id="P1"><part-name>Flauta</part-name></score-part></part-list><part id="P1"><measure number="1"><attributes><divisions>1</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes>$body</measure></part></score-partwise>""".toByteArray()
        fun n(step: String, more: String = "") = "<note>$more<pitch><step>$step</step><octave>5</octave></pitch><duration>1</duration><type>quarter</type></note>"
        assertEquals(listOf(true, false, false, false), MusicXml.read(xml(n("C", "<cue/>") + n("D") + n("E") + n("F")), id).score.notes(0).map { it.isRest })
        assertEquals(5, MusicXml.read(xml("CDEFG".map { n("$it") }.joinToString("")), id).score.notes(0).size)
    }

    @Test fun `projeto com numeros impossiveis vira mensagem`() {
        val t = Library.encode(flute("c5:w"))
        for ((a, b) in listOf("\"beats\":4" to "\"beats\":0", "\"unit\":4" to "\"unit\":0", "\"bpm\":100.0" to "\"bpm\":0.0", "\"base\":\"WHOLE\"" to "\"base\":\"WHOLE\",\"tuplet\":{\"actual\":0,\"normal\":2,\"id\":9}")) {
            assertTrue(a in t, a); assertFailsWith<java.io.IOException>(b) { Library.decode(t.replace(a, b)) } }
    }

    @Test fun `titulo e nome compridos cabem na folha`() {
        val s = flute("c5:w").copy(title = "Concerto ".repeat(12)).let { it.copy(parts = it.parts.map { p -> p.copy(name = "Flauta ".repeat(20)) }) }; val l = Engraver(s).layout()
        assertTrue(l.pages[0].prims.filterIsInstance<app.pautas.core.layout.Text>().all { it.s.length * it.size * .5f < l.pages[0].w }); assertTrue(l.systems[0].measures[0].let { it.x1 > it.contentX })
    }
}
