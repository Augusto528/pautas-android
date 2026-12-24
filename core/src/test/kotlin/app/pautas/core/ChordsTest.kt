package app.pautas.core

import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.MusicXml
import app.pautas.core.layout.*
import app.pautas.core.model.*
import app.pautas.core.recognition.*
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.*

class ChordsTest {
    private val ids = Ids(); private val ed = Edits(ids)
    private fun Score.chord(m: Int, tick: Int, t: String, part: Int = 0) = ed.setChord(this, part, 0, m, tick * TPQ / 480, t)
    private fun Score.show(part: Int = 0) = parts[part].staves[0].bars.map { b -> b.chords.joinToString(" ") { "${it.tick * 480 / TPQ}:${it.text}" } }

    @Test fun `grafia aceita e recusada`() {
        for ((a, b) in listOf("c" to "C", "F♯ m7" to "F#m7", "Bb7M/D" to "Bb7M/D", "Bbb5" to "Bbb5", "C6/9" to "C6/9", "Cº" to "C°", "A7(b13)" to "A7(b13)", "Dsus4" to "Dsus4", "CMaj7" to "Cmaj7", "C7/9/G#" to "C7/9/G#")) assertEquals(b, Chords.clean(a))
        for (a in listOf("", "H", "Cadeira", "#", "C/", "C/H", "7", "Cx")) assertNull(Chords.clean(a), a)
        assertEquals(Triple("Bb", "b5", null), Chords.parts("Bbb5"))
    }

    @Test fun `escreve, troca, apaga e transpoe`() {
        var s = ed.newScore("", "", listOf("clarinet", "violin"), bars = 2).chord(0, 0, "D").chord(0, 960, "f#m7/c#").chord(1, 0, "G")
        assertEquals(listOf("0:D 960:F#m7/C#", "0:G"), s.show())
        assertFailsWith<EditException> { s.chord(0, 0, "xis") }; assertFailsWith<EditException> { s.chord(0, 1920, "C") }
        // clarinete em si bemol: escrito um tom acima do som
        val c = s.inConcert(true); assertEquals(listOf("0:C 960:Em7/B", "0:F"), c.show()); assertEquals(s, c.inConcert(false))
        s = ed.erase(s, setOf(Mark.Chord(0, 0, 0, 0))); assertEquals("960:F#m7/C#", s.show()[0])
        assertEquals("960:A", s.chord(0, 960, "A").show()[0])
    }

    @Test fun `nao ha limite de cifras por compasso`() {
        var s = ed.newScore("", "", listOf("violin"), bars = 2); val names = listOf("C", "Am", "Dm", "G7", "Em", "A7", "F", "Fm", "Bb", "D7")
        var tick = -1; for (c in names) { tick = s.nextChord(0, 0, 0, tick)!!; s = ed.setChord(s, 0, 0, 0, tick, c) }
        assertEquals(names.size, s.bar(0, 0, 0).chords.size); assertEquals(names.take(4), names.indices.take(4).map { i -> s.bar(0, 0, 0).chords.first { it.tick == i * TPQ }.text })
        val l = Engraver(s).layout(); s.bar(0, 0, 0).chords.map { l.chordBox(Mark.Chord(0, 0, 0, it.tick))!! }.zipWithNext { a, b -> assertTrue(a[2] < b[0]) }
        assertTrue(ed.newScore("", "", listOf("violin"), TimeSig(6, 8), bars = 1).chordGrid(0, 0, 0).flatten().all { it % (TPQ / 16) == 0 })
        // à mão, uma de cada vez, sempre à direita da anterior e apesar de uma só figura no compasso
        s = ed.newScore("", "", listOf("violin"), bars = 2).fill(0, 0, listOf("g4:w"), ids); val ink = InkInterpreter(ed, ids)
        for (n in 1..6) { val at = Engraver(s).layout(); val y = at.systems[0].staves[0].y - 6; val last = s.bar(0, 0, 0).chords.lastOrNull()?.let { at.chordBox(Mark.Chord(0, 0, 0, it.tick))!![2] }
            val x = last?.plus(1.5f) ?: (at.systems[0].measures[0].contentX + 1)
            val c = Stroke(FloatArray(20) { x + 1 + cos(-.8 - it * 4.7 / 19).toFloat() }, FloatArray(20) { y + 1.3f * sin(-.8 - it * 4.7 / 19).toFloat() })
            val r = ink.apply(s, at, 0, listOf(c), 0, listOf(Fix(listOf(0), "Cifra", text = names[n]))); s = r.score
            assertEquals(names.subList(1, n + 1), s.bar(0, 0, 0).chords.map { it.text }, "$n") }
    }

    @Test fun `acompanha a mudanca de formula mesmo em compassos sem notas`() {
        val s = ed.newScore("", "", listOf("violin"), bars = 2).chord(0, 0, "C").chord(0, 1440, "G").chord(1, 0, "Am")
        assertEquals(listOf("0:C", "0:G 480:Am", ""), ed.setTime(s, 0, TimeSig(3, 4)).show().let { it + List(3 - it.size) { "" } }.take(3))
    }

    @Test fun `gravacao e MusicXML guardam as cifras`() {
        val s = ed.newScore("", "", listOf("piano", "clarinet"), bars = 2).fill(0, 0, listOf("c4:q e4:q g4:h"), ids).chord(0, 0, "C").chord(0, 720, "Bb7M/D").chord(1, 480, "F#m7b5").chord(1, 0, "A6/9", 1)
        assertEquals(s, Library.decode(Library.encode(s)))
        val r = MusicXml.read(MusicXml.write(s, ids).encodeToByteArray(), ids)
        assertEquals(s.show(), r.score.show()); assertEquals(s.show(1), r.score.show(1)); assertEquals(emptyList(), r.warnings)
    }

    @Test fun `MusicXML de outro programa, sem o texto da cifra`() {
        val x = MusicXml.write(ed.newScore("", "", listOf("violin"), bars = 1).chord(0, 0, "Ebm7"), ids)
        assertEquals("0:Ebm7", MusicXml.read(x.replace(" text=\"m7\"", "").encodeToByteArray(), ids).score.show()[0])
    }

    @Test fun `ficam acima das notas, sem se sobrepor, e a borracha as alcanca`() {
        val s = ed.newScore("", "", listOf("violin"), bars = 2, bpm = 90.0).fill(0, 0, listOf("c7:e c7:e c7:e c7:e c7:q c7:q"), ids).chord(0, 0, "F#m7/C#").chord(0, 240, "Bb7M/D").chord(0, 480, "G")
        val l = Engraver(s).layout(); val ps = l.pages[0].prims
        val boxes = listOf(0, 240, 480).map { t -> l.chordBox(Mark.Chord(0, 0, 0, t * TPQ / 480))!! }
        boxes.zipWithNext { a, b -> assertTrue(a[2] < b[0], "${a[2]} ${b[0]}") }
        val high = l.events.values.minOf { it.top }; for (b in boxes) assertTrue(b[3] < high)
        assertEquals(Mark.Chord(0, 0, 0, TPQ / 2), l.markAt(0, boxes[1][0] + .5f, boxes[1][3] - 1, .4f))
        Render.png(l.pages[0], "cifras", 20f)
        assertTrue(ps.filterIsInstance<Text>().first { it.s.startsWith("=") }.bottom < boxes[0][1])
    }
}
