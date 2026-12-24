package app.pautas.core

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
}
