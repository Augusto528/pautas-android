package app.pautas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.Ids
import app.pautas.core.fill
import app.pautas.core.layout.Engraver
import app.pautas.core.model.*
import app.pautas.core.recognition.HandStore
import app.pautas.core.recognition.SymbolNet
import app.pautas.core.recognition.Trainer
import app.pautas.ui.ScoreView
import app.pautas.ui.TrainingPad
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Fluxo completo pela interface: criar, escrever com a caneta, editar, desfazer, reabrir. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
class AppTest {
    init { ScoreView.wetInk = false
        // cada teste ganha pastas novas, mas o FileProvider guarda as do primeiro
        (androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear() }
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val library get() = Library(File(rule.activity.filesDir, "scores"))
    private fun saved() = library.list().single().let { library.load(it.id) }

    private fun roots() = Class.forName("android.view.WindowManagerGlobal").let { g -> val i = g.getMethod("getInstance").invoke(null); g.getDeclaredField("mViews").apply { isAccessible = true }.get(i) as List<*> }.filterIsInstance<View>().filter { it.isShown && it.width > 0 }
    /** Fecha o menu aberto. */
    private fun dismiss() { rule.waitForIdle(); rule.runOnUiThread { for (a in 0..1) roots().last().dispatchKeyEvent(android.view.KeyEvent(a, android.view.KeyEvent.KEYCODE_BACK)) }; rule.waitForIdle() }

    private fun shot(name: String) {
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        // janelas e menus são outras raízes: por cima da principal, escurecida, no lugar delas
        val roots = roots()
        for (r in roots) {
            val p = r.layoutParams as android.view.WindowManager.LayoutParams; val at = IntArray(2); r.getLocationOnScreen(at)
            if (p.flags and android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) c.drawColor(0x66000000)
            c.save(); if (r !== v) { if (at[0] == 0 && at[1] == 0 && r.width < v.width) c.translate((v.width - r.width) / 2f, (v.height - r.height) / 2f) else c.translate(at[0].toFloat(), at[1].toFloat()) }
            r.draw(c); c.restore()
        }
        File("build/shots").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** O relógio da linha principal só anda quando pedido; sem isto os `delay` do app nunca terminam. */
    private fun until(ms: Long, ok: () -> Boolean) = rule.waitUntil(ms) { shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS); ok() }

    /** O botão da janela, e não o de mesmo nome na tela atrás dela. */
    private fun last(text: String) = rule.onAllNodesWithText(text).let { it[it.fetchSemanticsNodes().size - 1] }.performClick()

    private fun find(v: View): ScoreView? = v as? ScoreView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    /** Traço de caneta em espaços de pauta, na página 0. */
    private fun pen(view: ScoreView, pts: List<Pair<Float, Float>>) = (view.width / (120f + 4)).let { k -> stylus(view, pts.map { (x, y) -> (x + 2) * k to (y + 2) * k }) }        // A4 com espaço de 1,75 mm = 120 espaços; mais as margens

    private fun stylus(view: View, pts: List<Pair<Float, Float>>, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) = rule.runOnUiThread {
        val t0 = SystemClock.uptimeMillis()
        pts.forEachIndexed { i, (x, y) ->
            val act = if (i == 0) MotionEvent.ACTION_DOWN else if (i == pts.lastIndex) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
            val pp = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
            val pc = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f; size = .1f }
            val e = MotionEvent.obtain(t0, t0 + i * 8, act, 1, arrayOf(pp), arrayOf(pc), 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
            view.dispatchTouchEvent(e); e.recycle()
        }
    }

    @Test fun `criar, escrever, desfazer e reabrir`() {
        until(20000) { rule.onAllNodesWithText("Nenhuma partitura por aqui").fetchSemanticsNodes().isNotEmpty() }
        shot("1-biblioteca-vazia")
        rule.onNodeWithText("Nova partitura").performClick()
        rule.onNodeWithText("Título").performTextInput("Prelúdio")
        shot("2-nova")
        rule.onNodeWithText("Criar").performClick()
        until(20000) { find(rule.activity.window.decorView)?.width?.let { it > 0 } == true && rule.onAllNodesWithText("Prelúdio").fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle(); Thread.sleep(500)
        val s = saved(); val l = app.pautas.core.layout.Engraver(s).layout()
        val y = l.systems[0].staves[0].y; val x = l.systems[0].measures[0].contentX + 1.5f
        val view = find(rule.activity.window.decorView)!!
        fun quarter(cx: Float, cy: Float) {
            pen(view, (0..72).map { i -> cx + .65f * (.4f + .6f * (i % 7) / 6) * cos(i * PI / 12).toFloat() to cy + .45f * (.4f + .6f * (i % 5) / 4) * sin(i * PI / 12).toFloat() })
            pen(view, (0..10).map { cx + .6f to cy - .1f - it * .33f })
        }
        quarter(x, y + 3); quarter(x + 4, y + 2.5f); quarter(x + 8, y + 1.5f)
        shot("3-tinta")
        until(20000) { saved().bar(0, 0, 0).voices[0].isNotEmpty() }
        assertEquals(listOf("4/4" to 67, "4/4" to 69, "4/4" to 72), saved().bar(0, 0, 0).voices[0].map { "4/4" to it.notes.single().pitch.midi })
        shot("4-reconhecido")
        rule.onNodeWithContentDescription("Desfazer").performClick()
        until(20000) { saved().bar(0, 0, 0).isEmpty }
        rule.onNodeWithContentDescription("Refazer").performClick()
        until(20000) { saved().bar(0, 0, 0).voices[0].size == 3 }
        // toque com o dedo na clave: troca para dó na 1ª linha e, depois, uma nova clave no 3º tempo
        fun clef() = saved().parts[0].staves[0]
        until(20000) { rule.waitForIdle(); true }
        (view.width / (120f + 4)).let { k -> val c = l.clefs[0]; val at = (c.x + 1.2f + 2) * k to (y + 2 + 2) * k; SystemClock.sleep(400); stylus(view, listOf(at, at), MotionEvent.TOOL_TYPE_FINGER) }
        until(20000) { rule.onAllNodesWithText("Clave de dó").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Fechar").performClick()
        (view.width / 124f).let { k -> val c = l.clefs[0]; val at = (c.x + 3.2f) * k to (y + 4) * k; stylus(view, listOf(at, at)) }     // com a caneta também
        until(20000) { rule.onAllNodesWithText("Clave de dó").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Clave de dó").performClick()
        rule.onNodeWithContentDescription("Clave de dó na linha 3").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .8f, height / 11f * 7.5f)) }
        shot("5-clave")
        until(20000) { clef().clef == Clef(Sign.C, 1) }
        rule.onNodeWithText("Nova clave no meio deste compasso").performClick()
        rule.onNodeWithText("Antes do tempo 2").performClick(); rule.onNodeWithText("Antes do tempo 3").performClick()
        rule.onNodeWithText("Clave de fá").performClick()
        shot("5-clave-no-meio")
        until(20000) { clef().bars[0].changes == listOf(ClefChange(2 * TPQ, Clef.BASS)) }
        assertEquals(listOf(67, 69, 72), saved().bar(0, 0, 0).voices[0].map { it.notes.single().pitch.midi })
        rule.onNodeWithText("Fechar").performClick(); shot("5-clave-na-partitura")
        // a borracha tira só a clave do meio e, depois, devolve a primeira à do instrumento
        rule.onNodeWithContentDescription("Borracha").performClick()
        fun rub(i: Int) { val c = Engraver(saved()).layout().clefs.filter { it.part == 0 && it.staff == 0 }[i]; (view.width / 124f).let { k -> val at = (c.x + 1f + 2) * k to (c.staffY + 5 - c.clef.line + 2) * k; stylus(view, listOf(at, at)) } }
        rub(1); until(20000) { clef().bars[0].changes.isEmpty() }; assertEquals(Clef(Sign.C, 1), clef().clef)
        rub(0); until(20000) { clef().clef == Clef.TREBLE }
        assertEquals(listOf(67, 69, 72), saved().bar(0, 0, 0).voices[0].map { it.notes.single().pitch.midi }); shot("5-clave-apagada")
        // seleciona a primeira nota: letra e linha de oitava; depois apoggiatura e anotação
        fun first() = saved().bar(0, 0, 0).voices[0][0]
        fun at(px: Float, py: Float) = (view.width / 124f).let { k -> listOf((px + 2) * k to (py + 2) * k).let { it + it } }
        fun pos() = Engraver(saved()).layout().events.getValue(first().id)
        rule.onNodeWithContentDescription("Selecionar").performClick(); rule.waitForIdle()
        stylus(view, pos().let { at(it.x + .6f, it.heads[0].y) }); rule.waitForIdle()
        rule.onNodeWithText("Texto").performClick(); rule.onNodeWithText("Letra da música").performClick(); rule.onNode(hasSetTextAction()).performTextInput("Lá-ri um dois"); shot("5-letra")
        rule.onNodeWithText("Salvar").performClick(); rule.onNodeWithText("Faltam notas para 1 sílaba(s) no fim da letra").assertExists()
        rule.onNode(hasSetTextAction()).performTextReplacement("Lá-ri rá"); rule.onNodeWithText("Salvar").performClick()
        until(20000) { saved().bar(0, 0, 0).voices[0].map { it.lyrics } == listOf(listOf("Lá-"), listOf("ri"), listOf("rá")) }
        rule.onNodeWithText("Expressão").performClick(); rule.onNodeWithContentDescription("Linha 8va: soa uma oitava acima").performClick()
        until(20000) { first().notes.single().pitch.midi == 79 }
        rule.onNodeWithContentDescription("Inserir notas").performClick(); rule.onNodeWithContentDescription("Apoggiatura").performClick(); rule.waitForIdle()
        stylus(view, pos().let { at(it.x - .5f, it.heads[0].y - .5f) })
        until(20000) { first().graces.map { it.midi } == listOf(81) }
        rule.onNodeWithContentDescription("Anotar à mão").performClick(); rule.waitForIdle()
        for (d in 0..1) pen(view, (0..30).map { i -> x + i * .5f to y - 5 - d * 2 + sin(i * .6f) })      // dois traços seguidos
        until(20000) { saved().drawings.map { it.measure } == listOf(0, 0) }; until(20000) { true }; shot("5-anotada")
        // cifra escrita à mão acima do compasso, corrigida na tela dela; depois o "+" no fim
        rule.onNodeWithContentDescription("Escrever").performClick(); rule.waitForIdle()
        Engraver(saved()).layout().systems[0].let { q -> val cx = q.measures[1].contentX + 1; val cy = q.staves[0].y - 4f
            pen(view, (0..20).map { i -> cx + 1.8f - i * .09f to cy - 1.4f }); pen(view, (0..20).map { i -> cx to cy - 1.4f + i * .14f }); pen(view, (0..10).map { i -> cx + i * .13f to cy }) }       // F em três traços
        until(20000) { saved().bar(0, 0, 1).chords.map { it.text } == listOf("F") }
        fun tapChord() = Engraver(saved()).layout().chordBox(saved().bar(0, 0, 1).chords[0].let { Mark.Chord(0, 0, 1, it.tick) })!!.let { b -> SystemClock.sleep(400); stylus(view, at(b[0] + .7f, b[3] - 1)) }
        until(20000) { rule.waitForIdle(); true }; tapChord()
        until(20000) { rule.onAllNodesWithText("Cifra no compasso 2").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasSetTextAction()).performTextReplacement("F# m7/c#"); shot("5-cifra"); rule.onNodeWithText("Salvar").performClick()
        until(20000) { saved().bar(0, 0, 1).chords == listOf(ChordAt(0, "F#m7/C#")) }; shot("5-cifra-na-partitura")
        val bars = saved().measures.size; fun plus() = Engraver(saved()).layout().let { q -> val z = q.systems.last(); assertEquals(0, z.page); at(minOf(z.measures.last().x1 + 2.6f, q.pages[0].w - 2), z.staves[0].y + 2) }
        if (Engraver(saved()).layout().pages.size == 1) { stylus(view, plus()); until(20000) { saved().measures.size == bars + 4 }; assertEquals(Barline.FINAL, saved().measures.last().barline) }
        rule.onNodeWithContentDescription("Mais opções").performClick(); rule.onNodeWithText("Instrumentos e volumes").performClick(); shot("5-partes")
        rule.onNodeWithText("Fechar").performClick()
        rule.onNodeWithContentDescription("Voltar").performClick()
        until(20000) { rule.onAllNodesWithText("Prelúdio").fetchSemanticsNodes().isNotEmpty() }
        shot("6-biblioteca")
    }

    @Test fun `biblioteca com obras e pastas`() {
        val ids = Ids(); val ed = Edits(ids)
        fun work(t: String, c: String, inst: List<String>, key: Int, time: TimeSig, folder: String, vararg music: List<String>) {
            var s = ed.newScore(t, c, inst, time, key, bars = 16); val st = s.parts.flatMapIndexed { p, x -> x.staves.indices.map { p to it } }
            music.forEachIndexed { i, m -> s = s.fill(st[i].first, st[i].second, m, ids) }; library.create(s, folder); Thread.sleep(20)
        }
        work("Minueto em sol", "C. Petzold", listOf("piano"), 1, TimeSig(3, 4), "Barroco", listOf("d5:q g4:e a4:e b4:e c5:e", "d5:q g4:q g4:q", "e5:q c5:e d5:e e5:e f#5:e", "g5:q g4:q g4:q"), listOf("g3:h a3:q", "b3:h.", "c4:h.", "b3:h."))
        work("Hino à alegria", "L. van Beethoven", listOf("violin", "violin", "viola", "cello"), 2, TimeSig(4, 4), "Quarteto", listOf("f#5:q f#5:q g5:q a5:q", "a5:q g5:q f#5:q e5:q", "d5:q d5:q e5:q f#5:q", "f#5:q. e5:e e5:h"), listOf("d5:h e5:h", "e5:h d5:h", "a4:h b4:q d5:q", "d5:q. c#5:e c#5:h"), listOf("a4:w", "c#4:h a4:h", "f#4:h g4:h", "a4:w"), listOf("d3:w", "a2:h d3:h", "d3:h g2:q b2:q", "a2:w"))
        work("Canção do mar", "", listOf("soprano", "piano"), -1, TimeSig(6, 8), "", listOf("c5:q. a4:q.", "bb4:e a4:e g4:e f4:q."), listOf("a4+c5:q. f4+a4:q.", "g4+bb4:q. f4+a4:q."), listOf("f2:e c3:e f3:e f2:e c3:e f3:e", "c3:e g3:e bb3:e f2:e c3:e f3:e"))
        work("Tema para dois", "Rascunho", listOf("flute", "clarinet"), 0, TimeSig(4, 4), "", listOf("e5:q g5:e a5:e b5:h", "c6:q b5:q g5:h"), listOf("f#4:h a4:h", "b4:h a4:h"))
        work("Estudo em lá menor", "", listOf("guitar"), 0, TimeSig(4, 4), "", listOf("a4:e c5:e e5:e a5:e e5:e c5:e a4:q", "g#4:e b4:e e5:e g#5:e e5:e b4:e g#4:q"))
        rule.activityRule.scenario.recreate()
        until(20000) { rule.onAllNodesWithText("Minueto em sol").fetchSemanticsNodes().isNotEmpty() }
        until(20000) { rule.onAllNodesWithContentDescription("Começo de ", substring = true).fetchSemanticsNodes().size >= 4 }; shot("a-biblioteca")
        rule.onNodeWithText("Barroco").performClick(); rule.waitForIdle()
        rule.onNodeWithText("Minueto em sol").assertExists(); rule.onNodeWithText("Hino à alegria").assertDoesNotExist(); shot("b-pasta")
        rule.onNodeWithText("Todas").performClick()
        rule.onNodeWithText("Nova partitura").performClick(); rule.onNodeWithText("Título").performTextInput("Noturno"); rule.onNodeWithText("Compositor").performTextInput("Autor da música")
        repeat(10) { until(5000) { true }; Thread.sleep(100) }; shot("c-nova"); rule.onNodeWithText("Cancelar").performClick()
        rule.onNodeWithText("Hino à alegria").performClick()
        until(20000) { find(rule.activity.window.decorView)?.width?.let { it > 0 } == true }; repeat(10) { until(5000) { true }; Thread.sleep(100) }
        val view = find(rule.activity.window.decorView)!!; val s = library.list().first { it.title == "Hino à alegria" }.let { library.load(it.id) }
        val e = Engraver(s).layout().events.getValue(s.bar(0, 0, 0).voices[0][2].id)
        rule.onNodeWithContentDescription("Selecionar").performClick(); rule.waitForIdle()
        (view.width / 124f).let { k -> val at = (e.x + 2.6f) * k to (e.heads[0].y + 2) * k; stylus(view, listOf(at, at)) }; shot("d-editor")
        rule.onNodeWithText("Expressão").performClick(); shot("e-menu"); rule.onNodeWithContentDescription("Acento").performClick(); rule.onNodeWithText("Edição").performClick(); shot("e-edicao"); dismiss()
        rule.onNodeWithContentDescription("Inserir notas").performClick(); shot("f-inserir")
    }

    /** Correção do que foi lido errado, transposição, saltos, reprodução, envio e chegada de arquivos. */
    @Test fun `corrigir, transpor, tocar, compartilhar e receber`() {
        val ids = Ids(); val id = library.create(Edits(ids).newScore("Ensaio", "", listOf("piano"), bars = 8))
        rule.activityRule.scenario.recreate()
        until(20000) { rule.onAllNodesWithText("Ensaio").fetchSemanticsNodes().isNotEmpty() }; rule.onNodeWithText("Ensaio").performClick()
        until(20000) { find(rule.activity.window.decorView)?.width?.let { it > 0 } == true }; repeat(5) { until(5000) { true }; Thread.sleep(100) }
        fun now() = library.load(id)
        fun voice() = now().bar(0, 0, 0).voices[0]
        val view = find(rule.activity.window.decorView)!!; val l = Engraver(now()).layout(); val y = l.systems[0].staves[0].y; val x = l.systems[0].measures[0].contentX + 1.5f
        pen(view, (0..72).map { i -> x + .65f * (.4f + .6f * (i % 7) / 6) * cos(i * PI / 12).toFloat() to y + 3 + .45f * (.4f + .6f * (i % 5) / 4) * sin(i * PI / 12).toFloat() })
        pen(view, (0..10).map { x + .6f to y + 2.9f - it * .33f })
        until(20000) { voice().map { it.dur } == listOf(Duration(Base.QUARTER)) }; shot("h-reconheci-errado")
        rule.onNodeWithText("Reconheci errado").performClick(); rule.onNodeWithText("Corrigir").assertIsNotEnabled()
        rule.onNodeWithText("Mínima").performScrollTo().performClick(); rule.onNodeWithText("Um ponto").performScrollTo().performClick(); shot("i-corrigir")
        rule.onNodeWithText("Corrigir").performClick()
        until(20000) { voice().map { it.dur to it.notes.single().pitch.midi } == listOf(Duration(Base.HALF, 1) to 67) }
        val store = HandStore(File(rule.activity.filesDir, "letra")); until(20000) { store.samples().size == 1 }; assertEquals("minima-cima", store.samples()[0].exercicio)
        rule.onNodeWithContentDescription("Desfazer").performClick(); until(20000) { voice().isEmpty() }; rule.onNodeWithText("Reconheci errado").assertDoesNotExist()
        rule.onNodeWithContentDescription("Refazer").performClick(); until(20000) { voice().size == 1 }

        rule.onNodeWithContentDescription("Mais opções").performClick(); rule.onNodeWithText("Transpor a partitura").performClick()
        repeat(2) { rule.onNodeWithContentDescription("Subir um semitom").performClick() }; rule.onNodeWithText("2ª maior acima (2 semitons)").assertExists(); shot("j-transpor"); rule.onNodeWithText("Transpor").performClick()
        until(20000) { voice()[0].notes[0].pitch.midi == 69 && now().keys[0] == 2 }

        rule.onNodeWithContentDescription("Selecionar").performClick(); rule.waitForIdle(); until(5000) { true }
        Engraver(now()).layout().events.getValue(voice()[0].id).let { e -> (view.width / 124f).let { k -> val at = (e.x + 2.6f) * k to (e.heads[0].y + 2) * k; SystemClock.sleep(400); stylus(view, listOf(at, at)) } }
        until(20000) { rule.onAllNodesWithText("Compasso 1").fetchSemanticsNodes().isNotEmpty() }; rule.onNodeWithContentDescription("Tocar o trecho selecionado").assertExists()
        rule.onNodeWithText("Compasso 1").performClick(); rule.onNodeWithText("Letra de ensaio").performClick(); rule.onNodeWithText("Letra de ensaio: A").assertExists(); shot("k-compasso"); rule.onNodeWithText("Repetições").performClick(); rule.onNodeWithText("Fine no fim").performScrollTo().performClick()
        rule.onNodeWithText("Nenhum").performScrollTo().performClick(); rule.onNodeWithText("D.S. al Fine, volta ao segno").performClick(); rule.onNodeWithText("Falta marcar o segno", substring = true).assertExists(); shot("k-saltos"); rule.onNodeWithText("Básico").performClick()
        rule.onNodeWithContentDescription("Alargar o compasso").performScrollTo().performClick(); rule.onNodeWithText("Largura: 25% a mais").assertExists(); shot("k-largura")
        until(20000) { now().measures[0].let { it.fine && it.jump == Jump.DS_FINE && it.wide == 1 && it.rehearsal == "A" } }; rule.onNodeWithText("Fechar").performClick()
        // várias cifras no mesmo compasso, sem sair da tela
        rule.onNodeWithText("Texto").performClick(); rule.onNodeWithText("Cifra").performClick(); for (c in listOf("Am", "D7", "G")) { rule.onNode(hasSetTextAction()).performTextReplacement(c); rule.onNodeWithText("Salvar e pôr outra neste compasso").performScrollTo().performClick(); rule.waitForIdle() }
        rule.onNode(hasSetTextAction()).performTextReplacement("Em"); shot("k-cifras"); rule.onNodeWithText("Salvar").performClick(); until(20000) { now().bar(0, 0, 0).chords.size == 4 }; shot("k-quatro-cifras")
        rule.onNodeWithContentDescription("Opções de reprodução").performClick(); rule.onNodeWithText("Contar um compasso antes").performClick(); repeat(3) { rule.onNodeWithContentDescription("Mais devagar").performClick() }; rule.onNodeWithText("Andamento: 85%").assertExists(); shot("l-reproducao"); dismiss(); rule.onNodeWithText("85%").assertExists()

        rule.onNodeWithContentDescription("Compartilhar").performClick(); shot("m-compartilhar"); rule.onAllNodesWithText("Compartilhar")[1].performClick()
        var sent: android.content.Intent? = null; until(30000) { sent = shadowOf(rule.activity).nextStartedActivity ?: sent; sent != null }
        val i = androidx.core.content.IntentCompat.getParcelableExtra(sent!!, android.content.Intent.EXTRA_INTENT, android.content.Intent::class.java)!!
        val uri = androidx.core.content.IntentCompat.getParcelableExtra(i, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals("application/vnd.recordare.musicxml+xml", i.type); assertEquals("Ensaio.musicxml", uri.lastPathSegment)
        // o mesmo arquivo, vindo de outro aparelho: o app avisa que a música já está aqui
        rule.runOnUiThread { rule.activity.onNewIntent(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
        until(30000) { rule.onAllNodesWithText("Uma partitura repetida").fetchSemanticsNodes().isNotEmpty() }; rule.onNodeWithText("Mesma música.").assertExists(); rule.onNodeWithText("Pular").assertIsSelected(); shot("n-repetida")
        assertEquals(1, library.list().size); rule.onNodeWithText("Manter as duas").performClick(); last("Importar")
        until(30000) { library.list().size == 2 }; val got = library.list().first { it.id != id }.let { library.load(it.id) }
        assertEquals(69, got.bar(0, 0, 0).voices[0][0].notes[0].pitch.midi); assertEquals(Jump.DS_FINE, got.measures[0].jump); assertTrue(got.measures[0].fine)
        val zip = File(rule.activity.cacheDir, "tudo.zip").also { f -> f.outputStream().use(library::pack) }
        rule.runOnUiThread { rule.activity.onNewIntent(android.content.Intent(android.content.Intent.ACTION_SEND).putExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri.fromFile(zip))) }
        until(30000) { rule.onAllNodesWithText("2 partituras repetidas").fetchSemanticsNodes().isNotEmpty() }; rule.onAllNodesWithText("Manter as duas")[0].performClick(); shot("o-repetidas"); last("Importar")
        until(30000) { rule.onAllNodesWithText("2 partituras importadas.").fetchSemanticsNodes().isNotEmpty() }; assertEquals(setOf("Ensaio", "Ensaio (2)", "Ensaio (3)", "Ensaio (4)"), library.list().map { it.title }.toSet())
        rule.onNodeWithText("Entendi").performClick(); rule.onNodeWithText("Enviar ou copiar").performClick(); rule.onNodeWithText("Guardar um backup completo").assertExists(); shot("p-enviar-ou-copiar")
    }

    /** Pasta com muitas partituras: enviar, trocar o que mudou e pegar várias de uma vez. */
    @Test fun `enviar para uma pasta e importar varias, com repetidas`() {
        val ids = Ids(); val ed = Edits(ids); fun new(title: String, notes: String) = ed.newScore(title, "", listOf("flute"), bars = 4).fill(0, 0, listOf(notes), ids)
        val valsa = library.create(new("Valsa", "c5:q d5:q")); library.create(new("Choro", "e5:q")); library.create(new("Samba", "g5:q"))
        // a pasta já tem a Valsa antiga e o mesmo Choro
        val dir = File(rule.activity.cacheDir, "pasta").apply { mkdirs() }
        fun put(name: String, s: Score) = File(dir, "$name.musicxml").also { it.writeBytes(Library.xml(s)) }.let { android.net.Uri.fromFile(it) }
        val old = put("Valsa", new("Valsa", "c5:q")); val same = put("Choro", library.list().first { it.title == "Choro" }.let { library.load(it.id) }); val fresh = put("Baião", new("Baião", "a5:q"))
        fun choose(vararg uris: android.net.Uri) { val i = shadowOf(rule.activity).nextStartedActivityForResult
            rule.runOnUiThread { shadowOf(rule.activity).receiveResult(i.intent, android.app.Activity.RESULT_OK, android.content.Intent().apply { clipData = android.content.ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } } }) } }
        fun wait(t: String) = until(30000) { rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }
        rule.activityRule.scenario.recreate(); wait("Enviar ou copiar")
        rule.onNodeWithText("Enviar ou copiar").performClick(); rule.onNodeWithText("Enviar partituras").performClick(); rule.onNodeWithText("3 escolhidas").assertExists(); shot("q-enviar")
        rule.onNodeWithText("Enviar").performClick(); rule.waitForIdle(); choose(old, same); wait("2 partituras repetidas")
        rule.onNodeWithText("Mesma música.").assertExists(); rule.onNodeWithText("Mesmo título, música diferente.").assertExists(); shot("r-enviar-repetidas")
        rule.onAllNodesWithText("Substituir")[if (library.list().map { it.title }.let { it.indexOf("Valsa") < it.indexOf("Choro") }) 1 else 2].performClick(); rule.onNodeWithText("Enviar").performClick()
        wait("1 arquivo substituído na pasta, 1 repetida pulada.")
        assertEquals(2, Library.read(File(dir, "Valsa.musicxml").readBytes(), "").first.single().score.bar(0, 0, 0).voices[0].count { it.notes.isNotEmpty() })
        val i = androidx.core.content.IntentCompat.getParcelableExtra(shadowOf(rule.activity).nextStartedActivity, android.content.Intent.EXTRA_INTENT, android.content.Intent::class.java)!!
        assertEquals("Samba.musicxml", i.clipData!!.getItemAt(0).uri.lastPathSegment); assertEquals(1, i.clipData!!.itemCount)
        // a Valsa muda na pasta e volta com o Baião novo; o Choro continua igual
        rule.onNodeWithText("Entendi").performClick(); put("Valsa", new("Valsa", "c5:q d5:q e5:q"))
        rule.onNodeWithText("Importar").performClick(); rule.waitForIdle(); choose(old, same, fresh); wait("2 partituras repetidas"); rule.onAllNodesWithText("Substituir")[1].performClick(); shot("s-importar-repetidas")
        last("Importar")
        wait("1 partitura importada, 1 substituída, 1 repetida pulada.")
        assertEquals(3, library.load(valsa).bar(0, 0, 0).voices[0].count { it.notes.isNotEmpty() }); assertEquals(2, library.loadVersion(library.versions(valsa).single()).bar(0, 0, 0).voices[0].size)
        assertEquals(setOf("Valsa", "Choro", "Samba", "Baião"), library.list().map { it.title }.toSet())
    }

    /** Excluir manda para a lixeira; dela se recupera com tudo. */
    @Test fun `lixeira`() {
        val id = library.create(Edits(Ids()).newScore("", "", listOf("flute"), bars = 4))
        rule.activityRule.scenario.recreate(); fun wait(t: String) = until(20000) { rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }
        wait("Sem título"); rule.onNodeWithText("Lixeira").assertDoesNotExist()
        rule.onNodeWithContentDescription("Opções de Sem título").performClick(); rule.onNodeWithText("Excluir").performClick(); shot("t-excluir"); last("Excluir")
        wait("Lixeira"); assertEquals(0, library.list().size); last("Lixeira"); shot("t-lixeira"); rule.onNodeWithText("Recuperar").performClick()
        until(20000) { library.list().map { it.id } == listOf(id) }; wait("Sem título"); rule.onNodeWithText("Lixeira").assertDoesNotExist()
    }

    /** Teclado, cores de anotação e leitura com pedal, no tema escuro. */
    @Test @Config(qualifiers = "w1280dp-h800dp-land-night-xhdpi") fun `teclado, leitura e tema escuro`() {
        val ids = Ids(); val ed = Edits(ids); val bar = "c5:q d5:q e5:q f5:q"
        val id = library.create(ed.newScore("Longa", "Alguém", listOf("piano"), bars = 90).fill(0, 0, List(90) { bar }, ids)); library.create(ed.newScore("Outra", "", listOf("flute"), bars = 4))
        rule.activityRule.scenario.recreate(); until(20000) { rule.onAllNodesWithContentDescription("Começo de ", substring = true).fetchSemanticsNodes().size == 2 }; shot("u-biblioteca-escura")
        rule.onNodeWithText("Longa").performClick(); until(20000) { find(rule.activity.window.decorView)?.width?.let { it > 0 } == true }; repeat(5) { until(5000) { true }; Thread.sleep(100) }
        val view = find(rule.activity.window.decorView)!!; val l = Engraver(library.load(id)).layout(); fun voice() = library.load(id).bar(0, 0, 0).voices[0]
        fun key(k: Int, meta: Int = 0) { rule.runOnUiThread { val t = SystemClock.uptimeMillis(); for (a in 0..1) rule.activity.dispatchKeyEvent(android.view.KeyEvent(t, t, a, k, 0, meta)) }; rule.waitForIdle() }
        val ctrl = android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_CTRL_LEFT_ON
        l.events.getValue(voice()[0].id).let { e -> (view.width / 124f).let { k -> val at = (e.x + 2.6f) * k to (e.heads[0].y + 2) * k; SystemClock.sleep(400); stylus(view, listOf(at, at), MotionEvent.TOOL_TYPE_FINGER) } }
        rule.waitForIdle(); key(android.view.KeyEvent.KEYCODE_DPAD_UP); until(20000) { voice()[0].notes[0].pitch.midi == 74 }
        key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT); key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, ctrl); until(20000) { voice()[1].notes[0].pitch.midi == 62 }; shot("u-editor-escuro")
        key(android.view.KeyEvent.KEYCODE_Z, ctrl); key(android.view.KeyEvent.KEYCODE_Z, ctrl); until(20000) { voice().take(2).map { it.notes[0].pitch.midi } == listOf(72, 74) }
        rule.onNodeWithText("Compasso 1").performClick(); shot("u-compasso-escuro"); rule.onNodeWithText("Fechar").performClick()
        // três cores
        rule.onNodeWithContentDescription("Anotar à mão").performClick(); for ((i, c) in listOf("Azul", "Vermelho", "Marca-texto").withIndex()) { rule.onNodeWithContentDescription(c).performClick(); rule.waitForIdle()
            val y = l.systems[0].staves[0].y; pen(view, (0..40).map { p -> 20f + i * 25 + p * .5f to if (i == 2) y + 2 else y - 3 }) }
        until(20000) { library.load(id).drawings.map { it.pen } == Pen.entries }; until(20000) { true }; repeat(5) { until(5000) { true }; Thread.sleep(100) }; shot("u-cores")
        // leitura: as barras somem e o pedal vira
        rule.onNodeWithContentDescription("Modo de leitura").performClick(); rule.waitForIdle(); rule.onNodeWithContentDescription("Desfazer").assertDoesNotExist(); shot("u-leitura-1")
        val at = ScoreView::class.java.getDeclaredField("ty").apply { isAccessible = true }; val seen = mutableListOf(at.getFloat(view))
        repeat(3) { key(android.view.KeyEvent.KEYCODE_PAGE_DOWN); seen += at.getFloat(view) }; assertEquals(seen.sortedDescending(), seen); assertEquals(4, seen.distinct().size); shot("u-leitura-4")
        repeat(3) { key(android.view.KeyEvent.KEYCODE_PAGE_UP) }; assertEquals(seen[0], at.getFloat(view), 1f)
        SystemClock.sleep(400); stylus(view, listOf(view.width * .8f to 600f, view.width * .8f to 600f), MotionEvent.TOOL_TYPE_FINGER); assertEquals(seen[1], at.getFloat(view), 1f); assertEquals(90 * 4, library.load(id).locate().count { it.second.notes.isNotEmpty() })
        key(android.view.KeyEvent.KEYCODE_ESCAPE); rule.onNodeWithContentDescription("Desfazer").assertExists()
    }

    /** Em pé a folha cabe inteira: a leitura vira de página em página. */
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi") fun `tablet em pe`() {
        val ids = Ids(); val id = library.create(Edits(ids).newScore("Longa", "", listOf("piano"), bars = 90).fill(0, 0, List(90) { "c5:q d5:q e5:q f5:q" }, ids))
        rule.activityRule.scenario.recreate(); until(20000) { rule.onAllNodesWithText("Longa").fetchSemanticsNodes().isNotEmpty() }; rule.onNodeWithText("Longa").performClick()
        until(20000) { find(rule.activity.window.decorView)?.width?.let { it > 0 } == true }; repeat(5) { until(5000) { true }; Thread.sleep(100) }
        val view = find(rule.activity.window.decorView)!!; val e = Engraver(library.load(id)).layout().events.getValue(library.load(id).bar(0, 0, 0).voices[0][0].id)
        shot("v-em-pe"); (view.width / 124f).let { k -> val at = (e.x + 2.6f) * k to (e.heads[0].y + 2) * k; SystemClock.sleep(400); stylus(view, listOf(at, at), MotionEvent.TOOL_TYPE_FINGER) }; shot("v-em-pe-selecao")
        rule.onNodeWithContentDescription("Mais opções").performClick(); rule.onNodeWithText("Modo de leitura").performClick(); rule.waitForIdle()
        val ty = ScoreView::class.java.getDeclaredField("ty").apply { isAccessible = true }; val k = view.width / 124f; val a = ty.getFloat(view); rule.runOnUiThread { view.turn(1) }; shot("v-em-pe-leitura")
        assertEquals((Engraver(library.load(id)).layout().pages[0].h + 2) * k, a - ty.getFloat(view), 2f)
    }

    private fun pad(v: View): TrainingPad? = v as? TrainingPad ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { pad(g.getChildAt(it)) } }

    @Test fun `andamento digitado desfaz de uma vez e traco apagado antes da leitura nao derruba`() {
        val id = library.create(app.pautas.core.edit.Edits { 1L }.newScore("x", "", listOf("flute"), bars = 2)); val m = app.pautas.ui.EditorModel(rule.activity, library, id); until(10_000) { m.doc != null }
        val old = m.score!!.measures[0].tempoText; fun type(t: String) = m.type("x") { s -> editMeasure(s, 0) { it.copy(tempoText = t) } }
        type("L"); type("Le"); type("Lento"); m.undo(); assertEquals(old, m.score!!.measures[0].tempoText); assertEquals(false, m.canUndo)
        until(10_000) { m.doc!!.score === m.score }
        m.penEnd(app.pautas.ui.PageStroke(0, app.pautas.core.recognition.Stroke(FloatArray(9) { 30f + it * .1f }, FloatArray(9) { 30f }))); m.pending.clear()
        repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS) }
        assertEquals(0, m.rejected.size); m.close()
    }

    @Test fun `treinar com a propria letra`() {
        rule.onNodeWithText("Treinar com minha letra").performClick()
        until(20000) { rule.onAllNodesWithText("Começar").fetchSemanticsNodes().isNotEmpty() }
        shot("7-treino"); rule.onNodeWithText("Ajustar o reconhecimento").assertIsNotEnabled()
        rule.onNodeWithText("Começar").performClick(); rule.waitForIdle()
        val v = pad(rule.activity.window.decorView)!!; val k = 14 * rule.activity.resources.displayMetrics.density
        val left = (v.width / k - 55) / 2; val top = v.height / k / 2 - 3
        for (c in 1..4) stylus(v, (0..24).map { i -> (left + c * 11 + 5 + .75f * cos(i * PI / 12).toFloat()) * k to (top + 2 + .5f * sin(i * PI / 12).toFloat()) * k })
        shot("8-exercicio")
        rule.onNodeWithText("Guardar e seguir").performClick()
        until(20000) { rule.onAllNodesWithText("Mínima, haste para cima").fetchSemanticsNodes().isNotEmpty() }
        val l = HandStore(File(rule.activity.filesDir, "letra")).samples()
        assertEquals(List(4) { "Whole-Note" }, l.map { it.simbolo }); assertEquals(List(4) { 1 }, l.map { it.strokes.size })
        assertTrue(l.all { s -> Trainer.reads(s, SymbolNet.default, 1f)!! && s.strokes[0].let { it.x0 in 4f..4.5f && it.y0 in 1.3f..1.7f } })
        rule.onNodeWithContentDescription("Voltar à lista").performClick()
        until(20000) { rule.onAllNodesWithText("4 amostras").fetchSemanticsNodes().size == 1 }
        shot("9-treino-com-amostras")
        rule.onNodeWithText("Apagar tudo").performClick(); rule.onNodeWithText("Apagar").performClick()
        until(20000) { rule.onAllNodesWithText("4 amostras").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithContentDescription("Voltar").performClick(); rule.onNodeWithText("Nova partitura").assertExists()
    }
}
