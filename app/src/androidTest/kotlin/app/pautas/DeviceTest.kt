package app.pautas

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.pautas.audio.Player
import app.pautas.core.Ids
import app.pautas.core.io.Library
import app.pautas.core.layout.Engraver
import app.pautas.core.model.Clef
import app.pautas.core.model.bar
import app.pautas.core.recognition.Exercise
import app.pautas.core.recognition.Samples
import app.pautas.core.recognition.Stroke
import app.pautas.core.recognition.Trainer
import app.pautas.core.sample
import app.pautas.ui.Export
import app.pautas.ui.ScoreView
import app.pautas.ui.export
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** O que só um Android de verdade mostra: tinta de baixa latência, áudio, PDF e WAV. Saídas em /sdcard/Download/pautas. */
class DeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val library get() = Library(File(rule.activity.filesDir, "scores"))

    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }
    private fun shot(name: String) { rule.waitForIdle(); sh("mkdir -p $OUT"); sh("screencap -p $OUT/$name.png") }
    private fun find(v: View): ScoreView? = v as? ScoreView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    private fun menu(item: String) { rule.onNodeWithContentDescription("Mais opções").performClick(); rule.onNodeWithText(item).performClick() }

    private fun pen(view: ScoreView, pts: List<Pair<Float, Float>>, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        // na linha principal: a View usa um vetor compartilhado para esta conta
        val at = IntArray(2); rule.runOnUiThread { view.getLocationOnScreen(at) }
        val scale = view.width / 124f       // página de 120 espaços e margem de 2 de cada lado
        val t0 = SystemClock.uptimeMillis()
        pts.forEachIndexed { i, (x, y) ->
            val act = when (i) { 0 -> MotionEvent.ACTION_DOWN; pts.lastIndex -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val pp = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
            val pc = MotionEvent.PointerCoords().apply { this.x = at[0] + (x + 2) * scale; this.y = at[1] + (y + 2) * scale; pressure = .5f; size = .1f }
            val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), act, 1, arrayOf(pp), arrayOf(pc), 0, 0, 1f, 1f, 0, 0, if (tool == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
            assertTrue("evento de caneta recusado", ui.injectInputEvent(e, true)); e.recycle()
        }
    }

    @Test fun canetaEdicaoEReproducao() {
        rule.waitUntil(10000) { rule.onAllNodesWithText("Nova partitura").fetchSemanticsNodes().isNotEmpty() }
        shot("1-biblioteca")
        rule.onNodeWithText("Nova partitura").performClick(); shot("2-nova")
        rule.onNodeWithText("Título").performTextInput("Prelúdio")
        rule.onNodeWithText("Criar").performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithText("Prelúdio").fetchSemanticsNodes().isNotEmpty() && find(rule.activity.window.decorView)?.width?.let { it > 0 } == true }
        SystemClock.sleep(1000)
        val id = library.list().single { it.title == "Prelúdio" }.id
        fun voice() = library.load(id).bar(0, 0, 0).voices[0]
        val l = Engraver(library.load(id)).layout()
        val y = l.systems[0].staves[0].y; val x = l.systems[0].measures[0].contentX + 1.5f
        val view = find(rule.activity.window.decorView)!!
        for ((cx, cy) in listOf(x to y + 3, x + 4 to y + 2.5f, x + 8 to y + 1.5f)) {
            pen(view, (0..36).map { i -> cx + .65f * (.4f + .6f * (i % 7) / 6) * cos(i * PI / 6).toFloat() to cy + .45f * (.4f + .6f * (i % 5) / 4) * sin(i * PI / 6).toFloat() })
            pen(view, (0..10).map { cx + .6f to cy - .1f - it * .33f })
        }
        sh("mkdir -p $OUT"); sh("screencap -p $OUT/3-tinta.png")
        try { rule.waitUntil(15000) { voice().size >= 3 } } catch (e: Throwable) { sh("screencap -p $OUT/4-falhou.png"); throw e }
        shot("4-reconhecido"); shot("9-editor")
        Log.i("PautasTest", "reconhecido: " + voice().map { e -> "${e.dur.base} " + e.notes.map { it.pitch.midi } })
        assertEquals(listOf(67, 69, 72), voice().map { it.notes.single().pitch.midi })

        // parado, o app não pode ficar redesenhando
        SystemClock.sleep(1500)
        val frames = AtomicInteger(); val th = HandlerThread("quadros").apply { start() }
        val lis = Window.OnFrameMetricsAvailableListener { _, _, _ -> frames.incrementAndGet() }
        rule.runOnUiThread { rule.activity.window.addOnFrameMetricsAvailableListener(lis, Handler(th.looper)) }
        SystemClock.sleep(2000)
        rule.runOnUiThread { rule.activity.window.removeOnFrameMetricsAvailableListener(lis) }
        Log.i("PautasTest", "quadros em 2 s parado: ${frames.get()}")
        assertTrue("redesenhou ${frames.get()} vezes em 2 s parado", frames.get() < 20)

        // tocando, a tela anima sem parar e a regra do Compose só ficaria ociosa no fim da música: a pausa é um toque de verdade
        val play = rule.onNodeWithContentDescription("Tocar").fetchSemanticsNode().let { it.positionOnScreen + Offset(it.size.width / 2f, it.size.height / 2f) }
        val t = SystemClock.uptimeMillis()
        rule.onNodeWithContentDescription("Tocar").performTouchInput { click() }
        SystemClock.sleep(2000); sh("screencap -p $OUT/5-tocando.png")
        sh("input tap ${play.x.toInt()} ${play.y.toInt()}")
        rule.onNodeWithContentDescription("Tocar").assertExists()
        assertTrue("a pausa não parou a música", SystemClock.uptimeMillis() - t < 15000)
        for ((i, s) in listOf("Instrumentos e volumes", "Título, compositor e página", "Compartilhar ou exportar", "Versões").withIndex()) {
            menu(s); shot("${6 + i}-dialogo"); rule.onNodeWithText(if (i == 1) "Cancelar" else "Fechar").performClick()
        }
        // toque de verdade na clave abre a tela dela
        val k = view.width / 124f; val at = IntArray(2); rule.runOnUiThread { view.getLocationOnScreen(at) }; val c = l.clefs[0]
        rule.waitForIdle(); SystemClock.sleep(500)     // sem isto a janela anterior continua aberta: o relógio do Compose só anda quando o teste espera
        sh("input tap ${(at[0] + (c.x + 1.2f + 2) * k).toInt()} ${(at[1] + (y + 2 + 2) * k).toInt()}")
        fun opened() = rule.waitUntil(10000) { rule.onAllNodesWithText("Clave de fá").fetchSemanticsNodes().isNotEmpty() }
        try { opened() } catch (e: Throwable) { sh("screencap -p $OUT/9-clave-falhou.png"); throw e }
        rule.onNodeWithText("Clave de dó").performClick(); shot("9-clave"); rule.onNodeWithText("Fechar").performClick(); shot("9-clave-na-partitura")
        rule.waitUntil(5000) { library.load(id).parts[0].staves[0].clef == Clef.ALTO }
        (c.x + 1.2f to y + 2).let { pen(view, listOf(it, it)) }     // com a caneta também
        opened(); rule.onNodeWithText("Fechar").performClick()
        // a borracha tira a clave escrita e deixa as notas
        rule.onNodeWithContentDescription("Borracha").performClick(); rule.waitForIdle(); SystemClock.sleep(500)
        (c.x + 1.2f to y + 2).let { pen(view, listOf(it, it)) }
        rule.waitUntil(5000) { library.load(id).parts[0].staves[0].clef == Clef.TREBLE }
        assertEquals(3, voice().size); shot("9-borracha")
        rule.onNodeWithContentDescription("Desfazer").performClick()
        rule.onNodeWithContentDescription("Desfazer").performClick()
        rule.onNodeWithContentDescription("Desfazer").performClick()
        rule.waitUntil(5000) { voice().isEmpty() }
        // cifra escrita à mão acima da pauta e o "+" que continua a partitura
        rule.onNodeWithContentDescription("Escrever").performClick(); rule.waitForIdle(); SystemClock.sleep(500)
        val h = l.systems[0].measures[1].contentX + 1; val v = y - 4f
        pen(view, (0..20).map { h + 1.8f - it * .09f to v - 1.4f }); pen(view, (0..20).map { h to v - 1.4f + it * .14f }); pen(view, (0..10).map { h + it * .13f to v })
        fun chords() = library.load(id).bar(0, 0, 1).chords.map { it.text }
        try { rule.waitUntil(15000) { chords() == listOf("F") } } catch (e: Throwable) { sh("screencap -p $OUT/9-cifra-falhou.png"); throw e }
        val n = library.load(id).measures.size; SystemClock.sleep(1000); val end = Engraver(library.load(id)).layout()
        val plus = end.systems.last().let { s -> assertEquals(0, s.page); minOf(s.measures.last().x1 + 2.6f, end.pages[0].w - 2) to s.staves[0].y + 2 }
        // o botão pode estar abaixo da tela: o dedo arrasta a página e para, sem embalo
        val high = view.height / k; val drag = maxOf(0f, plus.second + 2 - high * .6f)
        if (drag > 0) pen(view, (0..80).map { 60f to high * .9f - 2 - drag * minOf(it, 20) / 20 }, MotionEvent.TOOL_TYPE_FINGER)
        SystemClock.sleep(800); (plus.first to plus.second - drag).let { pen(view, listOf(it, it)) }
        try { rule.waitUntil(15000) { library.load(id).measures.size == n + 4 } } catch (e: Throwable) { sh("screencap -p $OUT/9-mais-falhou.png"); throw e }
        shot("9-cifra-e-mais")
        // a impressão abre a tela do Android com as páginas da partitura
        menu("Imprimir")
        fun printing() = "printspooler" in String(sh("dumpsys activity activities")).lines().filter { "ResumedActivity" in it }.joinToString()
        for (i in 1..40) { if (printing()) break; SystemClock.sleep(500) }
        assertTrue("a tela de impressão não abriu", printing()); SystemClock.sleep(6000); sh("screencap -p $OUT/9-imprimir.png"); sh("input keyevent BACK")
        // de volta à biblioteca, com a miniatura da música
        for (i in 1..20) { if (!printing()) break; SystemClock.sleep(500) }
        SystemClock.sleep(1000); rule.onNodeWithContentDescription("Voltar").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithText("Continuar").fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(10000) { rule.onAllNodesWithContentDescription("Começo de Prelúdio").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle(); SystemClock.sleep(1000); shot("9-biblioteca")
    }

    /** Quanto demora no aparelho um ajuste à letra com uma rodada completa de exercícios. */
    @Test fun ajusteALetraTerminaEmTempoUtil() {
        val r = kotlin.random.Random(1)
        val l = Exercise.all.flatMap { e -> List(4) { Samples.of(e, List(2) { val x = r.nextFloat() * 2; Stroke(FloatArray(30) { i -> x + cos(i * .4 + x).toFloat() }, FloatArray(30) { i -> i * .1f + r.nextFloat() * .1f }) }, "") } }
        val t = SystemClock.elapsedRealtime(); val f = Trainer(l).fit(); val s = (SystemClock.elapsedRealtime() - t) / 1000.0
        Log.i("PautasTest", "ajuste com ${l.size} amostras: $s s, ${f.before} -> ${f.after} de ${f.total}")
        assertTrue("$s s", s < 240)
    }

    @Test fun audioAoVivoAcompanhaORelogio() {
        val p = Player(rule.activity) {}
        p.play(sample()) { 0.0 to null }
        val limit = SystemClock.uptimeMillis() + 15000
        while (p.position < .5 && SystemClock.uptimeMillis() < limit) SystemClock.sleep(10)
        val a = p.position; val t = SystemClock.elapsedRealtime()
        SystemClock.sleep(3000)
        val heard = p.position - a; val real = (SystemClock.elapsedRealtime() - t) / 1000.0
        p.pause()
        Log.i("PautasTest", "áudio: $heard s ouvidos em $real s")
        assertEquals(real, heard, .3)
        // só um trecho, com contagem: espera na posição de partida e para sozinho no fim
        val end = AtomicInteger(); val q = Player(rule.activity) { end.incrementAndGet() }; val t0 = SystemClock.elapsedRealtime()
        q.play(sample(), true) { 1.0 to 2.0 }; SystemClock.sleep(1500); assertEquals(1.0, q.position, .01)
        while (end.get() == 0 && SystemClock.elapsedRealtime() - t0 < 20000) SystemClock.sleep(50)
        Log.i("PautasTest", "trecho de 1 s com contagem: parou em ${q.position} depois de ${SystemClock.elapsedRealtime() - t0} ms")
        assertEquals(1, end.get()); assertTrue("passou do trecho: ${q.position}", q.position < 2.05); q.pause()
    }

    @Test fun exportaTudo() {
        val s = sample(); val dir = rule.activity.getExternalFilesDir(null)!!
        val f = Export.entries.associateWith { k -> File(dir, "estudo-${k.name.lowercase()}.${k.ext}").also { val ids = Ids(1000); export(rule.activity, Uri.fromFile(it), k, s, null, ids) {} } }
        sh("mkdir -p $OUT"); for (x in f.values) sh("cp $x $OUT/")
        PdfRenderer(ParcelFileDescriptor.open(f[Export.PDF], ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            assertEquals(Engraver(s).layout().pages.size, r.pageCount)
            PdfRenderer(ParcelFileDescriptor.open(f[Export.PARTS], ParcelFileDescriptor.MODE_READ_ONLY)).use { p -> assertEquals(s.parts.indices.sumOf { Engraver(s, it).layout().pages.size }, p.pageCount) }
            r.openPage(0).use { pg ->
                val b = Bitmap.createBitmap(pg.width, pg.height, Bitmap.Config.ARGB_8888)
                pg.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
                assertTrue("PDF em branco", px.count { it ushr 24 > 128 && it and 0xFF < 128 } > 2000)
            }
        }
        val w = ByteBuffer.wrap(f[Export.WAV]!!.readBytes()).order(ByteOrder.LITTLE_ENDIAN); w.position(44)
        val pcm = w.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer(); val a = ShortArray(pcm.remaining()).also { pcm.get(it) }
        val peak = a.maxOf { abs(it.toInt()) }; val clipped = a.count { abs(it.toInt()) >= 32767 }
        Log.i("PautasTest", "WAV: ${a.size / 88200.0} s, pico $peak, $clipped amostras no limite")
        assertTrue("WAV mudo", peak > 2000); assertTrue("WAV estourado: $clipped", clipped < 20)
        assertEquals(s, Library.decode(f[Export.PROJECT]!!.readText()))
    }

    private companion object { const val OUT = "/sdcard/Download/pautas" }
}
