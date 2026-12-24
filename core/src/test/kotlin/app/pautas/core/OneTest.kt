package app.pautas.core

import app.pautas.core.edit.*
import app.pautas.core.io.*
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.playback.*
import app.pautas.core.recognition.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.*
import kotlin.test.*

/** O que chegou na versão 1.0. */
class OneTest {
    private val ids = Ids(); private val ed = Edits(ids)
    private fun new(bars: Int, vararg inst: String = arrayOf("flute")) = ed.newScore("", "", inst.toList(), bpm = 60.0, bars = bars)
    private fun Score.at(m: Int, f: (Measure) -> Measure) = ed.editMeasure(this, m, f)

    @Test fun `saltos, fine e coda na ordem de execucao`() {
        fun play(s: Score) = Performance.order(s.measures).joinToString("") { "${it + 1}" }
        val s = new(6)
        assertEquals("123412", play(s.at(3) { it.copy(jump = Jump.DC_FINE) }.at(1) { it.copy(fine = true) }))
        assertEquals("1234234" + "56", play(s.at(3) { it.copy(jump = Jump.DS) }.at(1) { it.copy(segno = true) }))
        assertEquals("12342" + "56", play(s.at(3) { it.copy(jump = Jump.DS_CODA) }.at(1) { it.copy(segno = true, toCoda = true) }.at(4) { it.copy(coda = true) }))
        // depois do salto não se repete, e só a última casa toca
        val v = s.at(0) { it.copy(repeatStart = true) }.at(1) { it.copy(volta = 1, repeatEnd = true) }.at(2) { it.copy(volta = 2) }.at(3) { it.copy(jump = Jump.DC) }
        assertEquals("12134" + "13456", play(v))
        assertEquals("1212341234" + "56", play(s.at(0) { it.copy(repeatStart = true) }.at(1) { it.copy(repeatEnd = true) }.at(3) { it.copy(jump = Jump.DC) }))
    }

    @Test fun `saltos vao e voltam no MusicXML, aparecem na pagina e a borracha os tira`() {
        val s = new(4).at(0) { it.copy(segno = true) }.at(1) { it.copy(toCoda = true, fine = true) }.at(2) { it.copy(jump = Jump.DS_CODA) }.at(3) { it.copy(coda = true) }
        fun nav(m: Measure) = listOf(m.segno, m.coda, m.toCoda, m.fine, m.jump)
        val r = MusicXml.read(MusicXml.write(s, ids).toByteArray(), ids)
        assertEquals(s.measures.map(::nav), r.score.measures.map(::nav)); assertTrue(r.score.locate().none { it.second.text != null }); assertTrue(r.warnings.isEmpty())
        val marks = Engraver(s).layout().pages[0].prims.mapNotNull { it.mark }.toSet()
        val own = setOf(Mark.Sign(0, false), Mark.Sign(3, true), Mark.Jump(1), Mark.Jump(2)); assertTrue(marks.containsAll(own))
        assertTrue(ed.erase(s, own).measures.all { nav(it) == nav(Measure()) })
    }

    @Test fun `cifras viram acordes`() {
        fun t(c: String) = Chords.tones(c).sorted().joinToString(",")
        assertEquals("0,4,7", t("C")); assertEquals("0,3,7,10", t("F#m7")); assertEquals("0,4,7,11", t("C7M")); assertEquals("0,4,7,11", t("Cmaj7")); assertEquals("0,4,7,11", t("C7+"))
        assertEquals("0,3,6,10", t("Bm7(b5)")); assertEquals("0,3,6,10", t("Bm7(5-)")); assertEquals("0,3,6,10", t("Bø")); assertEquals("0,3,6,9", t("B°7")); assertEquals("0,3,6", t("B°"))
        assertEquals("0,5,7", t("Gsus4")); assertEquals("0,5,7", t("G4")); assertEquals("0,2,7", t("G2")); assertEquals("0,5,7,10", t("G7sus4")); assertEquals("0,2,4,7", t("Cadd9")); assertEquals("0,2,4,7", t("C9"))
        assertEquals("0,2,4,7,10", t("C7/9")); assertEquals("0,1,4,7,10", t("C7(b9)")); assertEquals("0,2,4,7,9", t("C6/9")); assertEquals("0,7", t("C5")); assertEquals("0,4,8", t("C+")); assertEquals("0,3,7,11", t("Cm(7M)")); assertEquals("0,2,4,7,11", t("Cmaj9"))
        assertEquals("0,3,7,10", t("A-7")); assertEquals("0,4,6,10", t("C7-5")); assertEquals("0,3,4,7,10", t("C7(#9)")); assertEquals("0,4,7", t("C/E"))
    }

    @Test fun `cifras soam ate a proxima, no som real do instrumento, e fora do MIDI`() {
        var s = new(3, "flute", "clarinet"); s = ed.setChord(s, 0, 0, 0, 0, "C/E"); s = ed.setChord(s, 1, 0, 0, 0, "D/F#"); s = ed.setChord(s, 0, 0, 1, TPQ * 2, "G7")
        val l = Performance.of(s).chords.groupBy { it.start / TPQ }
        // clarinete em Si bemol: Ré escrito soa Dó, a mesma cifra da flauta
        assertEquals(listOf(40, 55, 60, 64), l[0]!!.map { it.key }.sorted()); assertEquals(setOf(0, 4, 6, 8), l.keys)
        assertEquals(listOf(43, 55, 59, 62, 65), l[6]!!.map { it.key }.sorted()); assertTrue(l[4]!!.all { it.end <= 6 * TPQ })
        assertFailsWith<IOException>("o MIDI só leva as notas") { Midi.read(Midi.write(s), "", ids) }
    }

    @Test fun `transpor a partitura leva notas, armaduras e cifras`() {
        var s = new(2, "flute", "clarinet").fill(0, 0, listOf("c4:q e4:q g4:q f#4:q", "b3:w"), ids); s = ed.setChord(ed.setKey(s, 1, 1), 0, 0, 0, 0, "F#m7/A")
        s = s.fill(1, 0, listOf("d4:w"), ids)
        fun notes(q: Score, p: Int = 0) = q.locate().filter { it.first.part == p }.flatMap { it.second.notes }.joinToString(" ") { n -> "CDEFGAB"[n.pitch.step] + (if (n.pitch.alter > 0) "#" else if (n.pitch.alter < 0) "b" else "") + n.pitch.octave }
        val up = ed.transposeAll(s, 2)
        assertEquals("D4 F#4 A4 G#4 C#4", notes(up)); assertEquals("E4", notes(up, 1)); assertEquals(listOf(2, 3), up.keys); assertEquals("G#m7/B", up.bar(0, 0, 0).chords[0].text)
        val flat = ed.transposeAll(s, 1); assertEquals("Db4 F4 Ab4 G4 C4", notes(flat)); assertEquals(listOf(-5, -4), flat.keys)
        for (n in -12..12) { val q = ed.transposeAll(s, n)
            assertEquals(s.locate().flatMap { it.second.notes }.map { it.pitch.midi + n }.toList(), q.locate().flatMap { it.second.notes }.map { it.pitch.midi }.toList()); assertTrue(q.keys.all { abs(it) <= 6 })
            assertEquals(notes(s), notes(ed.transposeAll(q, -n))) }
        assertFailsWith<EditException> { ed.transposeAll(s.fill(0, 0, listOf("c0:w"), ids), -12) }
    }

    private class Log : Synth {
        override val sampleRate = 1000; var frame = 0; val on = mutableListOf<String>(); var held = 0
        override fun program(ch: Int, program: Int, drums: Boolean) {}
        override fun mix(ch: Int, volume: Float, pan: Float) {}
        override fun noteOn(ch: Int, key: Int, velocity: Int) { on += "$frame:$key" }
        override fun noteOff(ch: Int, key: Int) {}
        override fun silence() {}
        override fun render(out: FloatArray, offset: Int, frames: Int) { frame += frames }
    }

    @Test fun `contagem, trecho e repeticao do trecho`() {
        val s = new(3).fill(0, 0, listOf("c5:q d5:q e5:q f5:q", "g5:w", "a5:w"), ids)
        val f = Log(); val m = Mixer(s, Performance.of(s), f); m.start(4.0, 8.0, true); assertEquals(0.0, m.position, 1e-6)
        m.render(FloatArray(40000), 9000)
        assertEquals(listOf("0:76", "1000:77", "2000:77", "3000:77", "4000:79"), f.on); assertTrue(m.done); assertEquals(4.0, m.origin)
        f.on.clear(); f.frame = 0; m.loop = true; m.start(4.0, 8.0); m.render(FloatArray(40000), 9000); assertEquals(listOf("0:79", "4000:79", "8000:79"), f.on); assertFalse(m.done)
        // anacruse de um tempo: a contagem inclui os três que faltam
        val p = ed.newScore("", "", listOf("flute"), bpm = 60.0, bars = 2, pickup = TPQ); val g = Log(); Mixer(p, Performance.of(p), g).apply { start(0.0, null, true); render(FloatArray(20000), 7500) }
        assertEquals(listOf("0:76", "1000:77", "2000:77", "3000:77", "4000:76", "5000:77", "6000:77"), g.on)
    }

    @Test fun `a biblioteca inteira viaja num arquivo so`() {
        val a = Library(File("build/one-a").apply { deleteRecursively() }); val b = Library(File("build/one-b").apply { deleteRecursively() })
        val s = ed.setChord(new(2).fill(0, 0, listOf("c5:q d5:q r:h", "g5:w"), ids), 0, 0, 0, 0, "Am7")
        a.create(s.copy(title = "Valsa/1"), "Aulas"); a.create(s.copy(title = "Valsa/1"), "Aulas"); a.create(s.copy(title = "")); b.create(s.copy(title = "Minha"))
        val data = ByteArrayOutputStream().also(a::pack).toByteArray(); assertTrue(Library.isPack(data)); assertFalse(Library.isPack("MThd".toByteArray()))
        val (found, out) = Library.read(data, "x"); assertEquals(3, found.size); assertEquals(emptyList(), out + found.flatMap { it.warnings }); found.forEach { b.create(it.score, it.folder) }; val l = b.list(); assertEquals(4, l.size); assertEquals(2, l.count { it.title == "Valsa/1" && it.folder == "Aulas" })
        b.load(l.first { it.folder == "Aulas" }.id).let { q -> assertEquals("Am7", q.bar(0, 0, 0).chords[0].text); assertEquals(s.locate().map { it.second.notes }.toList(), q.locate().map { it.second.notes }.toList()) }
    }

    @Test fun `partituras repetidas sao achadas pela musica ou pelo titulo`() {
        val lib = Library(File("build/one-c").apply { deleteRecursively() }); val full = sample(); val id = lib.create(full)
        val other = lib.create(new(4).fill(0, 0, listOf("c5:q"), ids).copy(title = "Valsa"))
        fun shelf() = Shelf(lib.list(), { it.title }, { lib.load(it.id) })
        fun trip(s: Score) = Library.read(Library.xml(s), "x").first.single().score
        // ida e volta, mesmo com outro título e sem as anotações, é a mesma música
        shelf().find(trip(full).copy(title = "Outro nome"))!!.let { assertTrue(it.same); assertEquals(id, it.of.id) }
        assertTrue(shelf().find(trip(trip(full)))!!.same)
        // mesmo título com uma nota a mais
        shelf().find(new(4).fill(0, 0, listOf("c5:q d5:q"), ids).copy(title = " valsa "))!!.let { assertFalse(it.same); assertEquals(other, it.of.id) }
        assertNull(shelf().find(new(4).fill(0, 0, listOf("e5:q"), ids).copy(title = "Nova")))
        val sh = shelf(); assertEquals("Valsa (2)", sh.free("Valsa")); assertEquals("Nova", sh.free("Nova")); sh.add(sh.find(full)!!.of.copy(title = "Valsa (2)")); assertEquals("Valsa (3)", sh.free("Valsa (2)"))
        // substituir guarda a anterior, com as anotações
        lib.replace(id, trip(full)); assertEquals(emptyList(), lib.load(id).drawings); assertEquals(full.drawings, lib.loadVersion(lib.versions(id).single()).drawings)
        FileNames(listOf("valsa")).let { n -> assertEquals("Valsa (2)", n.next("Valsa")); assertEquals("Valsa (3)", n.next("Valsa")); assertEquals("a_b", n.next("a/b")) }
    }

    // ---- correção do reconhecimento ----

    private fun path(vararg p: Pair<Float, Float>) = Stroke((0 until p.size - 1).flatMap { i -> (0 until 10).map { p[i].first + (p[i + 1].first - p[i].first) * it / 10 } }.plus(p.last().first).toFloatArray(),
        (0 until p.size - 1).flatMap { i -> (0 until 10).map { p[i].second + (p[i + 1].second - p[i].second) * it / 10 } }.plus(p.last().second).toFloatArray())
    private fun ring(cx: Float, cy: Float, turns: Float) = (turns * 24).toInt().let { n -> Stroke(FloatArray(n) { cx + .65f * cos(it * 2 * PI / 24).toFloat() }, FloatArray(n) { cy + .45f * sin(it * 2 * PI / 24).toFloat() }) }

    @Test fun `o que a pessoa corrige entra no lugar certo e vira amostra`() {
        val s = new(2); val l = Engraver(s).layout(); val ink = InkInterpreter(ed, ids); val y = l.systems[0].staves[0].y; val x = l.systems[0].measures[0].contentX + 1
        // duas semínimas; a segunda era mínima pontuada
        val st = listOf(ring(x, y + 3, 3f), path(x + .6f to y + 2.9f, x + .65f to y - .4f), ring(x + 5, y + 2, 3f), path(x + 5.6f to y + 1.9f, x + 5.65f to y - 1.4f), path(x + 6.6f to y + 2f, x + 6.65f to y + 2.03f))
        val r = ink.apply(s, l, 0, st); ink.accept(r); assertEquals(st.indices.toList(), r.groups.flatten().sorted())
        val g = r.groups.first { 2 in it }; assertTrue(3 in g && 0 !in g)
        ink.back(); val c = ink.apply(s, l, 0, st, 0, listOf(Fix(listOf(2, 3, 4), "Half-Note", Base.HALF, 1), Fix(listOf(0, 1), "Quarter-Note", Base.QUARTER)))
        assertEquals(listOf(Base.QUARTER to 0, Base.HALF to 1), c.score.bar(0, 0, 0).voices[0].map { it.dur.base to it.dur.dots }); assertEquals(listOf(Pitch(4, 4), Pitch(6, 4)), c.score.bar(0, 0, 0).voices[0].map { it.notes[0].pitch })
        val (note, dot) = Samples.of(Reading.of("Half-Note")!!, 1, null, st.subList(2, 5), y, ink.hand, "2026-12-24")
        assertEquals("minima-cima", note.exercicio); assertEquals("Half-Note", note.simbolo); assertEquals(listOf(Expected(2, 0, listOf(4))), note.esperado); assertEquals(2, note.tracos.size); assertEquals("Dot", dot.simbolo)
        // cifra, sinal e nada
        val top = listOf(path(x to y - 4, x + 1 to y - 3), path(x + 1 to y - 4, x to y - 3))
        assertEquals("Bb7", ink.apply(s, l, 0, top, 0, listOf(Fix(listOf(0, 1), "Cifra", text = "Bb7"))).score.bar(0, 0, 0).chords.single().text)
        assertSame(s, ink.apply(s, l, 0, top, 0, listOf(Fix(listOf(0, 1), "Junk"))).score)
        assertEquals(Barline.DOUBLE, ink.apply(s, l, 0, listOf(ring(l.systems[0].measures[0].x1, y + 2, 1f)), 0, listOf(Fix(listOf(0), "Barline"))).score.measures[0].barline)
        assertEquals(1, ink.apply(s, l, 0, st, 0, listOf(Fix(st.indices.toList(), "Quarter-Rest", Base.QUARTER))).score.bar(0, 0, 0).voices[0].size)
    }

    @Test fun `amostras lidas de um arquivo se juntam sem repetir`() {
        val h = HandStore(File("build/one-hand").apply { deleteRecursively() }); fun a(k: Float) = Sample("ponto", "Dot", tracos = listOf(listOf(k, 0f, k, .1f)), data = "2026-12-24")
        h.add(listOf(a(0f), a(1f))); assertEquals(1, h.merge(Samples.decode(Samples.encode(listOf(a(1f), a(2f), a(2f)))))); assertEquals(3, h.samples().size)
        assertTrue(Samples.decode("""{"formato":"pautas-amostras","versao":1,"amostras":[{"exercicio":"x","esperado":[{"figura":3}],"tracos":[[0,0]],"data":""},{"exercicio":"x","tracos":[[0,0,1]],"data":""}]}""").isEmpty())
        assertFailsWith<IllegalArgumentException> { Samples.decode("{}") }
        assertEquals(Reading.all.size, Reading.all.map { it.id }.distinct().size); assertTrue(Exercise.all.filter { it.symbol != null && it.section == "Sinais" }.all { e -> Reading.all.any { it.id == e.id && it.kind == e.symbol } })
    }
}
