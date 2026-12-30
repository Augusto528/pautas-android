package app.pautas.core

import app.pautas.core.edit.EditException
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.io.Midi
import app.pautas.core.io.MusicXml
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.playback.Performance
import app.pautas.core.recognition.InkInterpreter
import app.pautas.core.recognition.Stroke
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Timeout

/** Edições e arquivos sorteados: nada pode derrubar o app, travar ou deixar a partitura inconsistente. PAUTAS_VOLTAS aumenta a procura. */
@Timeout(600, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FuzzTest {
    private val rounds = System.getenv("PAUTAS_VOLTAS")?.toInt() ?: 25

    private fun Random.duration() = Duration(Base.entries[nextInt(1, 6)], if (nextInt(4) == 0) 1 else 0)
    private fun Random.pitch() = Pitch(nextInt(7), nextInt(3, 7), nextInt(-1, 2))

    /** Uma edição qualquer, como as que a tela oferece. */
    private fun step(s: Score, ed: Edits, r: Random, id: () -> Long): Pair<String, () -> Score> {
        val m = r.nextInt(s.measures.size); val p = r.nextInt(s.parts.size); val st = r.nextInt(s.parts[p].staves.size); val v = r.nextInt(4)
        val all = s.locate().toList()
        fun ids(): Set<Long> { if (all.isEmpty()) return emptySet(); val i = r.nextInt(all.size); return all.subList(i, minOf(all.size, i + r.nextInt(1, 6))).map { it.second.id }.toSet() }
        fun one() = if (all.isEmpty()) 0L else all.random(r).second.id
        fun loc() = Loc(p, st, m, v, 0).let { it.copy(index = r.nextInt(s.voice(it).size + 1)) }
        val time = listOf(TimeSig(4, 4), TimeSig(3, 4), TimeSig(6, 8), TimeSig(2, 2), TimeSig(5, 8), TimeSig(3, 8), TimeSig(12, 8), TimeSig(1, 32)).random(r)
        val clef = Clef(listOf(Sign.G, Sign.F, Sign.C).random(r), r.nextInt(1, 6), 0); val on = r.nextBoolean(); val tick = r.nextInt(8) * TPQ / 2
        return when (r.nextInt(37)) {
            in 0..7 -> loc().let { l -> val e = Event(id(), r.duration(), if (r.nextInt(5) == 0) emptyList() else List(r.nextInt(1, 4)) { Note(r.pitch()) }.distinctBy { it.pitch.diatonic }.sortedBy { it.pitch }); "insert $l $e" to { ed.insert(s, l, e) } }
            8 -> ids().let { "delete $it" to { ed.delete(s, it) } }
            9 -> one().let { i -> val d = r.duration(); "duration $i $d" to { ed.setDuration(s, i, d.base, d.dots) } }
            10 -> ids().let { "steps $it" to { ed.moveSteps(s, it, r.nextInt(-3, 4)) } }
            11 -> ids().let { i -> val n = r.nextInt(-13, 14); "transpose $i $n" to { ed.transpose(s, i, n) } }
            12 -> { val n = r.nextInt(-12, 13); "all $n" to { ed.transposeAll(s, n) } }
            13 -> ids().let { i -> val a = Articulation.entries.random(r); "art $i $a" to { ed.toggleArticulation(s, i, a) } }
            14 -> ids().let { "tie $it" to { ed.toggleTie(s, it) } }
            15, 16 -> ids().let { i -> val t = SpanType.entries.random(r); "span $i $t" to { ed.toggleSpan(s, i, t) } }
            17, 18 -> all.randomOrNull(r)?.first.let { l -> val g = if (l == null) emptySet() else s.voice(l).drop(l.index).take(3).map { it.id }.toSet(); "tuplet $g" to { ed.toggleTuplet(s, g, 3, 2) } }
            19 -> ids().let { i -> val at = loc(); "paste $i $at" to { ed.paste(s, ed.copy(s, i), at) } }
            20 -> { val at = r.nextInt(s.measures.size + 1); "add $at" to { ed.addMeasures(s, at, r.nextInt(1, 3)) } }
            21 -> { val z = minOf(s.measures.size - 1, m + r.nextInt(3)); "remove $m..$z" to { ed.deleteMeasures(s, m, z) } }
            22 -> { val k = r.nextInt(-7, 8); "key $m $k" to { ed.setKey(s, m, k) } }
            23, 24 -> "time $m $time" to { ed.setTime(s, m, time) }
            25 -> "clef $p $st $m $clef $tick" to { ed.setClef(s, p, st, m, clef, tick) }
            26 -> { val c = listOf("Am7", "F#", "Bb/D", "C7M", "").random(r); "chord $p $st $m $tick $c" to { ed.setChord(s, p, st, m, tick, c) } }
            27 -> one().let { i -> val g = r.pitch(); "grace $i $g" to { ed.toggleGrace(s, i, g) } }
            28 -> one().let { i -> "lyrics $i" to { ed.setLyrics(s, i, r.nextInt(2), "Can-ta _ a-qui") } }
            29 -> { val volta = listOf(null, null, 1, 2, 3).random(r); val a = r.nextInt(3) == 0; val b = r.nextInt(3) == 0; "measure $m $volta $a $b" to { ed.editMeasure(s, m) { it.copy(repeatStart = a, repeatEnd = b, volta = volta) } } }
            30 -> { val j = Jump.entries.random(r); "jump $m $j" to { ed.editMeasure(s, m) { it.copy(jump = j.takeIf { on }, segno = r.nextInt(4) == 0, coda = r.nextInt(4) == 0, toCoda = r.nextInt(4) == 0, fine = r.nextInt(4) == 0) } } }
            31 -> "concert" to { s.inConcert(!s.concert) }
            32 -> { val l = Engraver(s).layout(); val g = l.pages.flatMap { it.prims }.mapNotNull { it.mark }.distinct(); val k = List(r.nextInt(1, 4)) { g.randomOrNull(r) }.filterNotNull(); "erase $k" to { ed.erase(s, k) } }
            33 -> { val n = r.nextInt(1, 4); ids().let { "tremolo $it $n" to { ed.toggleTremolo(s, it, n) } } }
            34 -> "rehearsal $m" to { ed.toggleRehearsal(s, m) }
            35 -> "swing $m $on" to { ed.editMeasure(s, m) { it.copy(swing = on) } }
            else -> if (s.parts.size < 4) "part" to { ed.addPart(s, Instrument.all.random(r).id) } else "none" to { s }
        }
    }

    private fun check(s: Score, id: () -> Long) {
        val evs = s.locate().toList(); val ids = evs.map { it.second.id }
        assertEquals(ids.size, ids.toSet().size, "identificador repetido")
        assertTrue(evs.all { (_, e) -> e.notes.map { it.pitch.diatonic }.let { it == it.sorted() } }, "acorde fora de ordem")
        for (p in s.parts) for (st in p.staves) for (b in st.bars) for (v in b.voices) v.withIndex().filter { it.value.dur.tuplet != null }.groupBy { it.value.dur.tuplet!!.id }.values.forEach { g ->
            assertTrue(g.last().index - g.first().index == g.size - 1 && g.sumOf { it.value.ticks } % Base.N64.ticks == 0, "quiáltera partida") }
        for (p in s.parts) for (st in p.staves) { assertEquals(s.measures.size, st.bars.size)
            st.bars.forEachIndexed { m, b -> for (v in b.voices) assertTrue(v.sumOf { it.ticks } <= s.capacity(m), "compasso ${m + 1} transborda") }
            assertTrue(st.spans.all { it.start in ids && it.end in ids }, "ligadura sem nota") }
        assertEquals(s, Library.decode(Library.encode(s)))
        val l = Engraver(s).layout()
        assertEquals(ids.toSet(), l.events.keys)
        for (sys in l.systems) assertTrue(sys.bottom <= l.pages[sys.page].h, "sistema passa do fim da página")
        val perf = Performance.of(s); assertTrue(perf.notes.all { it.start >= 0 && it.end >= it.start && it.key in 0..127 }); perf.seconds(perf.length)
        Midi.read(Midi.write(s).takeIf { perf.notes.isNotEmpty() } ?: return, "x", id)
        val back = MusicXml.read(MusicXml.write(s, id).toByteArray(), id)
        assertEquals(sounds(s.inConcert(false)), sounds(back.score), "MusicXML muda as notas")
    }

    /** Nota, compasso e instante de tudo que não é pausa. */
    private fun sounds(s: Score) = s.locate().filter { !it.second.isRest }.map { (l, e) -> listOf(l.part, l.staff, l.measure, l.voice, e.tremolo, s.voice(l).take(l.index).sumOf { it.ticks }, e.dur.base, e.dur.dots, e.notes.map { s.sounding(s.parts[l.part], it.pitch) }.toSet()) }.toSet()

    /** Junta as falhas de todas as sementes, para uma não esconder as outras. */
    private fun each(n: Int, f: (Int) -> Unit) { val bad = (0 until n).mapNotNull { seed -> try { f(seed); null } catch (e: Throwable) { "semente $seed: $e " + e.let { it.cause ?: it }.stackTrace.filter { "pautas" in it.className }.take(4) } }; assertTrue(bad.isEmpty(), "${bad.size} falhas\n" + bad.take(8).joinToString("\n")) }

    @Test fun `edicoes sorteadas nao derrubam nem estragam a partitura`() {
        each(rounds) { seed -> val r = Random(seed); val id = Ids(); val ed = Edits(id)
            var s = if (seed % 3 == 0) sample(id) else ed.newScore("x", "", listOf("piano", "clarinet", "drums").shuffled(r).take(r.nextInt(1, 4)), bars = r.nextInt(1, 6)); val log = ArrayDeque<String>()
            repeat(60) { val (name, f) = step(s, ed, r, id); log += name; if (log.size > 4) log.removeFirst()
                try { s = f(); check(s, id) } catch (_: EditException) {} catch (e: Throwable) { throw AssertionError("passo $it: $e\n${log.joinToString("\n")}", e) } }
        }
    }

    @Test fun `rabiscos sorteados nao derrubam o reconhecimento`() {
        each(rounds) { seed -> val r = Random(seed); val id = Ids(); val ed = Edits(id); val s = sample(id); val l = Engraver(s).layout(); val p = l.pages[0]
            val x = r.nextFloat() * p.w; val y = r.nextFloat() * p.h
            val ink = List(r.nextInt(1, 9)) { var a = x + r.nextFloat() * 8 - 4; var b = y + r.nextFloat() * 6 - 3; val k = r.nextFloat() * 1.5f; val n = r.nextInt(1, 40); Stroke(FloatArray(n) { a += (r.nextFloat() - .4f) * k; a }, FloatArray(n) { b += (r.nextFloat() - .5f) * k; b }) }
            check(InkInterpreter(ed, id).apply(s, l, 0, ink).score, id)
        }
    }

    @Test fun `arquivo estragado vira mensagem`() {
        val id = Ids(); val s = sample(id); val files = listOf(Midi.write(s), MusicXml.write(s, id).toByteArray(), Library.encode(s).toByteArray())
        each(rounds * 8) { seed -> val r = Random(seed); val b = files[seed % 3].copyOf()
            repeat(r.nextInt(1, 6)) { b[if (seed % 3 == 0 || r.nextBoolean()) r.nextInt(b.size) else r.nextInt(minOf(b.size, 3000))] = (if (seed % 3 == 0) r.nextInt(256) else r.nextInt(32, 127)).toByte() }
            val data = if (r.nextInt(4) == 0) b.copyOf(r.nextInt(b.size)) else b
            try { for (f in Library.read(data, "x").first) { Engraver(f.score).layout(); Performance.of(f.score) } } catch (_: IOException) {}
        }
    }
}
