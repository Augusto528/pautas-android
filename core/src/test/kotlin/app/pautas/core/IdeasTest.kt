package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.MusicXml
import app.pautas.core.layout.*
import app.pautas.core.model.*
import app.pautas.core.playback.Mixer
import app.pautas.core.playback.Performance
import app.pautas.core.playback.Synth
import kotlin.test.*

/** O que chegou na 2.2: letras de ensaio, suingue, precaução, trêmulo, vozes 3 e 4, colar entre instrumentos e com cifras. */
class IdeasTest {
    private val ids = Ids(); private val ed = Edits(ids)
    private fun new(inst: List<String>, bars: Int = 4) = ed.newScore("x", "", inst, bars = bars)
    private fun trip(s: Score) = MusicXml.read(MusicXml.write(s, ids).toByteArray(), ids).score

    @Test fun `letras de ensaio seguem a ordem e a borracha tira`() {
        var s = new(listOf("flute"), 8); for (m in listOf(4, 0, 2)) s = ed.toggleRehearsal(s, m)
        assertEquals(listOf("A", null, "B", null, "C"), s.measures.take(5).map { it.rehearsal })
        assertEquals(s.measures.map { it.rehearsal }, trip(s).measures.map { it.rehearsal })
        s = ed.erase(s, listOf(Mark.Rehearsal(0))); assertEquals(listOf(null, null, "A", null, "B"), s.measures.take(5).map { it.rehearsal })
        s = ed.toggleRehearsal(ed.editMeasure(s, 2) { it.copy(rehearsal = "Solo") }, 6); assertEquals(listOf("Solo", "B", "C"), s.measures.mapNotNull { it.rehearsal })
        assertTrue(Engraver(s).layout().pages[0].prims.any { it is Text && it.s == "Solo" && it.mark == Mark.Rehearsal(2) })
    }

    @Test fun `suingue atrasa so a segunda colcheia dos tempos de colcheia`() {
        val s = new(listOf("flute")).fill(0, 0, listOf("c5:e d5:e e5:s f5:s g5:e a5:h", "c5:e d5:e c5:h."), ids).let { s -> ed.editMeasure(ed.editMeasure(s, 0) { it.copy(swing = true) }, 1) { it.copy(swing = false) } }
        val at = Performance.of(s).notes.map { it.start }
        assertEquals(listOf(0, TPQ * 2 / 3, TPQ, TPQ * 5 / 4, TPQ * 3 / 2, TPQ * 2, TPQ * 4, TPQ * 9 / 2, TPQ * 5), at)
        assertEquals(listOf(true, false, false, false), trip(s).swings)
        assertEquals(true, ed.addMeasures(s, 0).measures[0].swing); assertEquals(false, ed.deleteMeasures(s, 1, 1).measures[1].swing)
    }

    @Test fun `acidente de precaucao no compasso seguinte`() {
        val s = new(listOf("flute")).fill(0, 0, listOf("f#5:w", "f5:h f5:h", "f5:w"), ids)
        fun signs(s: Score) = Engraver(s).layout().pages[0].prims.filter { it is Glyph && it.cp in 0xE260..0xE262 && it.ref != 0L }.map { (it as Glyph).cp to (it.mark == null) }
        assertEquals(listOf(0xE262 to false, 0xE261 to true), signs(s)); assertEquals(listOf(0xE262 to false), signs(s.copy(courtesy = false)))
    }

    @Test fun `tremolo repete a nota, vai ao MusicXML e se apaga`() {
        var s = new(listOf("violin")).fill(0, 0, listOf("c5:h d5:e r:e e5:q", "c5+e5:w"), ids); val a = s.bar(0, 0, 0).voices[0][0].id; val w = s.bar(0, 0, 1).voices[0][0].id
        s = ed.toggleTremolo(s, setOf(a), 3); s = ed.toggleTremolo(s, setOf(w), 1)
        val n = Performance.of(s).notes; assertEquals(16, n.count { it.start < 2 * TPQ }); assertEquals(16, n.count { it.start >= 4 * TPQ })
        assertEquals(listOf(3, 1), trip(s).locate().map { it.second.tremolo }.filter { it > 0 }.toList())
        assertEquals(3, Engraver(s).layout().pages[0].prims.count { it.mark == Mark.Tremolo(a) })
        assertEquals(0, ed.erase(s, listOf(Mark.Tremolo(a))).bar(0, 0, 0).voices[0][0].tremolo); assertEquals(0, ed.toggleTremolo(s, setOf(a), 3).bar(0, 0, 0).voices[0][0].tremolo)
    }

    @Test fun `quatro vozes guardam o lugar no MusicXML e nao se cobrem`() {
        val s = new(listOf("organ")).fill(0, 0, listOf("e5:w"), ids).fill(0, 0, listOf("c5:h c5:h"), ids, 2).fill(0, 0, listOf("a4:w"), ids, 3)
        assertEquals(listOf(1, 0, 1, 1), trip(s).bar(0, 0, 0).voices.map { minOf(1, it.size) })
        val x = new(listOf("organ")).fill(0, 0, listOf("c5:q"), ids).fill(0, 0, listOf("d5:q"), ids, 2); val l = Engraver(x).layout()
        val (p, q) = x.bar(0, 0, 0).voices.let { l.events.getValue(it[0][0].id) to l.events.getValue(it[2][0].id) }; assertTrue(q.x - p.x > 1f); assertTrue(p.up && q.up)
    }

    @Test fun `colar em outro instrumento mantem o som, e as cifras vao junto`() {
        var s = new(listOf("flute", "clarinet", "alto-sax")).fill(0, 0, listOf("c5:q d5:q e5:q f5:q"), ids)
        s = ed.setChord(ed.setChord(s, 0, 0, 0, TPQ, "Dm7"), 0, 0, 0, 3 * TPQ, "F/A")
        val clip = ed.copy(s, s.bar(0, 0, 0).voices[0].drop(1).map { it.id }.toSet())
        for (p in 1..2) { val t = ed.paste(s, clip, Loc(p, 0, 1, 0, 0)); val b = t.bar(p, 0, 1)
            assertEquals(listOf(74, 76, 77), b.voices[0].map { t.sounding(t.parts[p], it.notes[0].pitch) }); assertEquals(if (p == 1) listOf("Em7", "G/B") else listOf("Bm7", "D/F#"), b.chords.map { it.text }); assertEquals(listOf(0, 2 * TPQ), b.chords.map { it.tick }) }
        assertEquals(listOf(74, 76, 77), ed.paste(s, clip, Loc(0, 0, 2, 0, 0)).bar(0, 0, 2).voices[0].map { it.notes[0].pitch.midi })
        val only = ed.paste(s, ed.copyChords(s, 0, 0, 0), Loc(0, 0, 3, 0, 0)); assertEquals(s.bar(0, 0, 0).chords, only.bar(0, 0, 3).chords); assertTrue(only.bar(0, 0, 3).isEmpty)
    }

    @Test fun `repete a musica inteira`() {
        val s = new(listOf("flute"), 1).fill(0, 0, listOf("c5:w"), ids); var on = 0
        val m = Mixer(s, Performance.of(s), object : Synth { override val sampleRate = 1000; override fun program(ch: Int, program: Int, drums: Boolean) {}; override fun mix(ch: Int, volume: Float, pan: Float) {}
            override fun noteOn(ch: Int, key: Int, velocity: Int) { on++ }; override fun noteOff(ch: Int, key: Int) {}; override fun silence() {}; override fun render(out: FloatArray, offset: Int, frames: Int) {} })
        m.loop = true; m.start(0.0); repeat(75) { m.render(FloatArray(200), 100); assertFalse(m.done) }; assertEquals(4, on)
        m.loop = false; repeat(30) { m.render(FloatArray(200), 100) }; assertTrue(m.done)
    }

    @Test fun `desenho das novidades`() {
        var s = sample(ids).fill(2, 0, listOf("f5:h e5:h"), ids, 2).fill(2, 0, listOf("a4:q g4:q f4:h"), ids, 3)
        s = ed.toggleRehearsal(ed.toggleRehearsal(s, 0), 5); s = ed.editMeasure(s, 0) { it.copy(swing = true) }
        for ((n, e) in s.bar(0, 0, 0).voices[0].withIndex()) s = ed.toggleTremolo(s, setOf(e.id), n % 3 + 1)
        s = ed.toggleTremolo(s, setOf(s.bar(3, 0, 1).voices[0][0].id), 3)
        assertEquals(s, Library.decode(Library.encode(s))); Engraver(s).layout().pages.forEachIndexed { i, p -> Render.png(p, "ideias-$i", 14f) }
    }
}
