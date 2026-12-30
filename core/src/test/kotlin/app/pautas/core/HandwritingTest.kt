package app.pautas.core

import app.pautas.core.layout.*
import app.pautas.core.recognition.*
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.*

class HandwritingTest {
    private val rnd = Random(4)
    private fun st(vararg p: Pair<Float, Float>) = Stroke(FloatArray(p.size) { p[it].first + rnd.nextFloat() * .05f }, FloatArray(p.size) { p[it].second + rnd.nextFloat() * .05f })
    private fun head(y: Float, x: Float = 1f) = st(*Array(40) { i -> x + .6f * (.4f + .6f * (i % 7) / 6) * cos(i * PI / 10).toFloat() to y + .45f * (.4f + .6f * (i % 5) / 4) * sin(i * PI / 10).toFloat() })
    private fun stem(y: Float, x: Float = 1f) = st(*Array(10) { x + .55f to y - .1f - it * .35f })
    private fun ex(id: String) = Exercise.all.first { it.id == id }

    @Test fun `todo exercicio tem modelo desenhavel e classe conhecida`() {
        assertEquals(Exercise.all.size, Exercise.all.map { it.id }.toSet().size)
        for (e in Exercise.all) { assertTrue(e.model().isNotEmpty(), e.id); if (e.symbol != null) assertTrue(e.symbol in SymbolNet.CLASSES, e.id)
            val right = e.model().maxOf { when (it) { is Glyph -> it.x + 1.2f; is Line -> maxOf(it.x1, it.x2); is Beam -> it.x2; else -> 0f } }; assertTrue(right < if (e.expected.size > 1) 15.5f else 8.5f, "${e.id} $right") }
        val m = ex("seminima-cima").model().filterIsInstance<Glyph>().single(); assertEquals(3f, m.y); assertEquals(0f, m.x, .2f)
    }

    @Test fun `guarda, exporta e le de volta`() {
        val dir = createTempDirectory().toFile(); val store = HandStore(File(dir, "letra"))
        val s = Samples.of(ex("acorde-2"), listOf(head(2.5f), head(3.5f), stem(3.5f)), "2026-12-23")
        store.add(listOf(s)); store.add(listOf(s.copy(exercicio = "fusa")))
        assertEquals(listOf("acorde-2", "fusa"), store.samples().map { it.exercicio }); assertEquals(s, store.samples()[0])
        val text = Samples.encode(listOf(s)); assertEquals(listOf(s), Samples.decode(text))
        assertTrue(text.startsWith("""{"formato":"pautas-amostras","versao":1,"amostras":[{"exercicio":"acorde-2","esperado":[{"figura":4,"pontos":0,"posicoes":[5,7]}],"tracos":[["""), text.take(200))
        assertFails { Samples.decode("""{"formato":"outro","versao":1,"amostras":[]}""") }
        store.remove("fusa"); assertEquals(1, store.samples().size); store.clear(); assertEquals(0, store.samples().size)
        dir.deleteRecursively()
    }

    @Test fun `confere grupos pelo que foi pedido`() {
        fun reads(id: String, vararg s: Stroke) = Trainer.reads(Samples.of(ex(id), s.toList(), ""), SymbolNet.default, 1f)
        val pair = arrayOf(head(3f), stem(3f), head(2.5f, 4f), stem(2.5f, 4f), st(1.5f to -.3f, 3f to -.5f, 4.6f to -.8f))
        assertEquals(true, reads("colcheias-2-cima", *pair)); assertEquals(false, reads("colcheias-4", *pair))
    }

    /** Alguém que escreve a pausa de semínima como um "Z" curto, que a rede de fábrica não lê: depois do ajuste, lê, e as notas também. */
    @Test fun `aprende um jeito proprio de escrever e volta ao original`() {
        val l = (1..8).flatMap { listOf(
            Samples.of(ex("pausa-seminima"), listOf(st(0f to 1f, .5f to 1f, 1f to 1f, .5f to 1.8f, 0f to 2.6f, .5f to 2.6f, 1f to 2.6f)), ""),
            Samples.of(ex("seminima-cima"), listOf(head(3f), stem(3f)), "")) }
        val dir = createTempDirectory().toFile(); val store = HandStore(dir); store.add(l)
        val f = Trainer(l).fit(); assertTrue(f.before <= 8 && f.better); assertEquals(listOf(16, 16), listOf(f.after, f.total))
        store.adopt(f); val (net, hand) = store.current()
        assertTrue(l.all { Trainer.reads(it, net, hand)!! }); assertTrue(store.adjusted)
        store.reset(); assertSame(SymbolNet.default, store.current().first); assertEquals(16, store.samples().size)
        dir.deleteRecursively()
    }

    /** Alguém cujo sustenido são só dois traços cruzados: depois das correções, "F#" é lido, e o "F" sozinho continua. */
    @Test fun `aprende com as cifras corrigidas`() {
        fun f(x: Float) = listOf(st(x to 0f, x to 2.5f), st(x to 0f, x + 1.4f to 0f), st(x to 1.2f, x + 1f to 1.2f))
        fun odd(x: Float) = listOf(st(x to .2f, x + .9f to 1.3f), st(x + .9f to .2f, x to 1.3f), st(x to .75f, x + .9f to .75f))
        fun s(t: String, ink: List<Stroke>) = Samples.of(Reading.of("Cifra")!!, 0, t, ink, 5f, 1f, "").single()
        val l = (1..8).flatMap { listOf(s("F#", f(0f) + odd(1.9f)), s("F", f(0f))) }
        assertEquals(listOf(3, 3), ChordReader().align(l[0].strokes, "F#")!!.map { it.first.size }); assertNull(ChordReader().align(l[0].strokes, "F(9)"))
        val fit = Trainer.chords(l)!!; println("cifras: ${fit.before} -> ${fit.after} de ${fit.total}"); assertTrue(fit.better); assertEquals(16, fit.after)
        val dir = createTempDirectory().toFile(); val store = HandStore(dir); store.adoptChords(fit); assertTrue(store.adjusted); assertEquals("F#", store.chords().read(l[0].strokes)!!.text)
        store.reset(); assertFalse(store.adjusted); assertNull(Trainer.chords(emptyList())); dir.deleteRecursively()
    }
}
