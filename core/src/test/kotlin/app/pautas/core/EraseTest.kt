package app.pautas.core

import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.layout.*
import app.pautas.core.model.*
import kotlin.test.*

class EraseTest {
    private val ids = Ids(); private val ed = Edits(ids)
    private fun marks(s: Score) = Engraver(s).layout().pages.flatMap { it.prims }.mapNotNull { it.mark }.toSet()

    /** Cada símbolo desenhado sai sozinho: some da página e nenhum outro some com ele. */
    @Test fun `todo simbolo sai sozinho, sem levar outro`() {
        val s = sample(ids).let { ed.editMeasure(it, 2) { m -> m.copy(barline = Barline.DOUBLE) } }.let { ed.editMeasure(it, 7) { m -> m.copy(repeatStart = true) } }.let { ed.editMeasure(it, 8) { m -> m.copy(repeatEnd = true) } }
        val all = marks(s); val kinds = mutableMapOf<String, Int>(); val bad = mutableListOf<String>()
        for (k in all) {
            val out = try { ed.erase(s, setOf(k)) } catch (e: EditException) {
                assertTrue(k is Mark.ClefAt || k == Mark.Time(0) || k is Mark.Key || k is Mark.Bar || k is Mark.Flag || k is Mark.Group, "$k: ${e.message}"); continue }
            kinds.merge(k::class.simpleName!!, 1, Int::plus)
            val now = marks(out)
            // a primeira clave e a primeira fórmula são trocadas; a barra especial volta a ser simples
            if (k is Mark.Bar) assertNotEquals(s.measures[k.measure], out.measures[k.measure])
            else if (k is Mark.Key) assertNotEquals(s.keys[k.measure], out.keys[k.measure])     // instrumento transpositor mantém a sua, escrita
            else if (k is Mark.Whole) assertTrue(ed.find(out, k.id)?.let { out.event(it).isRest } ?: true)      // a nota vira pausa
            else if (k !is Mark.Time && k !is Mark.ClefAt && !(k is Mark.Dot && s.event(ed.find(s, k.id)!!).dur.dots > 1) && k !is Mark.Flag && !(k is Mark.Grace && s.event(ed.find(s, k.id)!!).graces.size > 1)) if (k in now) bad += "$k continua"
            if (k is Mark.Time || out.measures.size < s.measures.size) continue      // a barra do fim tira o último compasso, vazio
            val lost = (all - now - k).filter { l -> when {
                l is Mark.ClefAt && l.tick == 0 && l.measure > 0 && s.bar(l.part, l.staff, l.measure).clef == null || l is Mark.Key && s.measures[l.measure].key == null -> false  // repetidos no começo da linha
                l is Mark.Flag -> false                                     // o grupo muda de composição
                k is Mark.OfEvent && l is Mark.OfEvent && l.id == k.id -> k is Mark.Accidental || k is Mark.Dot || k is Mark.Art || k is Mark.Dyn || k is Mark.Tie || k is Mark.Words || k is Mark.Lyric || k is Mark.Grace && l !is Mark.Grace && l !is Mark.Accidental
                (k is Mark.Whole || k is Mark.Head) && (l is Mark.Line || l is Mark.Tie) -> false      // a ligadura até uma nota apagada não liga nada
                k is Mark.Line && k.span.type.octave != 0 -> l !is Mark.Head && l !is Mark.Accidental && l !is Mark.Tie       // as notas mudam de altura
                k is Mark.Group || k is Mark.Key -> l !is Mark.Accidental && l !is Mark.Group && l !is Mark.Key
                k is Mark.Flag || k is Mark.Dot -> l !is Mark.Whole          // pausas cedem lugar
                else -> true
            } }
            if (lost.isNotEmpty()) bad += "$k levou $lost"
        }
        assertEquals(emptyList(), bad)
        for (n in listOf("Head", "Whole", "Accidental", "Dot", "Art", "Dyn", "Tie", "Group", "Line", "ClefAt", "Key", "Time", "Bar", "Repeat", "Words", "Grace", "Lyric", "Drawn")) assertTrue((kinds[n] ?: 0) > 0, "faltou $n em $kinds")
    }

    /** O toque no meio de cada símbolo acerta esse símbolo. */
    @Test fun `o toque acha o simbolo`() {
        val l = Engraver(sample(ids)).layout(); val wrong = mutableListOf<String>(); var n = 0
        l.pages.forEachIndexed { i, p -> for (q in p.prims) if (q is Glyph && q.mark != null) { val b = box(q); n++
            val got = l.markAt(i, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, .4f); if (got != q.mark) wrong += "${q.mark} deu $got" } }
        assertTrue(wrong.size <= n / 50, "${wrong.size} de $n: ${wrong.take(8)}")
    }

    @Test fun `clave, barra final e compasso novo saem`() {
        var s = ed.newScore("", "", listOf("piano"), bars = 3)
        assertFailsWith<EditException> { ed.erase(s, setOf(Mark.ClefAt(0, 0, 0, 0))) }
        s = ed.setClef(s, 0, 0, 0, Clef.ALTO); assertEquals(Clef.TREBLE, ed.erase(s, setOf(Mark.ClefAt(0, 0, 0, 0))).parts[0].staves[0].clef)
        s = ed.setClef(s, 0, 0, 1, Clef.BASS); assertNull(ed.erase(s, setOf(Mark.ClefAt(0, 0, 1, 0))).bar(0, 0, 1).clef)
        assertEquals(Barline.NORMAL, ed.erase(s, setOf(Mark.Bar(2))).measures[2].barline)
        val more = ed.addMeasures(s, 3); assertEquals(s.measures, ed.erase(more, setOf(Mark.Bar(2))).measures)
        assertFailsWith<EditException> { ed.erase(s, setOf(Mark.Bar(0))) }
        assertEquals(3, ed.erase(s, setOf(Mark.Bar(0), Mark.ClefAt(0, 0, 1, 0))).measures.size)
        s = ed.setTime(s, 0, TimeSig(3, 4)); assertEquals(TimeSig(4, 4), ed.erase(s, setOf(Mark.Time(0))).times[0])
        s = ed.setTime(s, 1, TimeSig(2, 4)); ed.erase(s, setOf(Mark.Time(1))).let { assertEquals(TimeSig(3, 4), it.times[1]); assertNull(it.measures[1].time) }
    }

    @Test fun `bandeirola e barra de ligacao saem se a nota mais longa couber`() {
        val s = ed.newScore("", "", listOf("violin"), bars = 1).fill(0, 0, listOf("a4:e b4:e c5:s"), ids); val v = s.bar(0, 0, 0).voices[0].map { it.id }
        fun bases(k: Mark) = ed.erase(s, setOf(k)).bar(0, 0, 0).voices[0].map { it.dur.base }
        assertTrue(Mark.Flag(v.take(2)) in marks(s)); assertTrue(Mark.Flag(v.drop(2)) in marks(s))
        assertEquals(listOf(Base.QUARTER, Base.QUARTER, Base.N16), bases(Mark.Flag(v.take(2)))); assertEquals(listOf(Base.EIGHTH, Base.EIGHTH, Base.EIGHTH), bases(Mark.Flag(v.drop(2))))
        val full = ed.newScore("", "", listOf("violin"), bars = 1).fill(0, 0, listOf("a4:h. b4:e c5:e"), ids)
        assertFailsWith<EditException> { ed.erase(full, setOf(Mark.Flag(full.bar(0, 0, 0).voices[0].drop(1).map { it.id }))) }
    }

    @Test fun `acidente volta ao da armadura e uma cabeca sai do acorde`() {
        var s = ed.newScore("", "", listOf("violin"), key = 1, bars = 2).fill(0, 0, listOf("f5:q c5+e5+g5:q"), ids)
        val (a, b) = s.bar(0, 0, 0).voices[0].map { it.id }
        s = ed.setAlter(s, setOf(a), 0)
        s = ed.erase(s, setOf(Mark.Accidental(a, 38), Mark.Head(b, 37)))
        assertEquals(1, s.bar(0, 0, 0).voices[0][0].notes[0].pitch.alter); assertEquals(listOf(35, 39), s.bar(0, 0, 0).voices[0][1].notes.map { it.pitch.diatonic })
        assertEquals(1, ed.erase(s, setOf(Mark.Head(b, 35), Mark.Head(b, 39))).bar(0, 0, 0).voices[0].size)
    }
}
