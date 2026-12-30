package app.pautas.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.annotation.VisibleForTesting
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.input.motionprediction.MotionEventPredictor
import app.pautas.core.layout.Page
import app.pautas.core.layout.SystemPos
import app.pautas.core.model.Mark
import app.pautas.core.model.Pen
import app.pautas.core.recognition.Stroke
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.ink.strokes.Stroke as InkStroke

/**
 * Página da partitura com zoom, rolagem e caneta. A caneta usa o renderizador de baixa latência do Jetpack Ink
 * (buffer frontal e predição de movimento); os dedos navegam, a menos que "escrever com o dedo" esteja ligado.
 */
@SuppressLint("ViewConstructor")
class ScoreView(context: Context, private val model: EditorModel) : FrameLayout(context), InProgressStrokesFinishedListener {
    private val painter = PagePainter(context)
    private val density = resources.displayMetrics.density
    private var scale = 0f
    private var tx = 0f
    private var ty = 0f
    private var doc: Doc? = null
    private val pictures = HashMap<Int, Picture>()

    private val paper = Paint().apply { color = 0xFFFFFFFF.toInt(); setShadowLayer(.5f, 0f, .15f, 0x38141A2E) }
    private val spotPaint = Paint().apply { color = 0x122140C8 }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x262140C8 }
    private val lasso = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = ACCENT; strokeWidth = .12f }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x992140C8.toInt() }
    private val path = Path()

    private val wet = if (!wetInk) null else InProgressStrokesView(context).also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)); it.addFinishedStrokesListener(this) }
    // sem tela associada (alguns contextos) não há predição; o traço funciona igual, só com mais atraso
    private val predictor = try { MotionEventPredictor.newInstance(this) } catch (_: UnsupportedOperationException) { null }
    private val brush = Brush.createWithColorIntArgb(StockBrushes.pressurePen(), INK, 2.6f * density, .1f)

    private fun noteBrush(p: Pen) = Brush.createWithColorIntArgb(if (p == Pen.MARKER) StockBrushes.highlighter() else StockBrushes.marker(), PagePainter.color(p), if (p == Pen.MARKER) PagePainter.width(p) * scale else 2.2f * density, .1f)
    /** Cor em volta da folha. */
    var desk = 0xFFDEE4EC.toInt()
    /** Anotações já soltas, enquanto a nova gravação da página não chega. */
    private val drying = ArrayList<Pair<PageStroke, Pen>>()

    init { setWillNotDraw(false); isFocusable = true; contentDescription = "Partitura" }

    /** Chamado pela tela quando o estado observado muda. */
    fun update(d: Doc?) {
        if (d !== doc) { doc = d; pictures.clear(); if (d?.score === model.score) drying.clear(); if (scale == 0f) fit() else clamp(); if (model.grew && d?.score === model.score) { model.grew = false; showEnd() } }
        if (reading != model.reading) { reading = model.reading; keepScreenOn = reading; val s = top(); fit(); go(s) }
        invalidate()
    }

    // ---------------------------------------------------------------- leitura

    private var reading = false
    /** Onde a tela deve começar para mostrar o sistema [s]; o primeiro da página traz junto o título e a margem. */
    private fun start(s: SystemPos) = s.page * stride + if (doc!!.layout.systems.first { it.page == s.page } === s) -GAP / 2 else s.top - 2
    private fun top(): SystemPos? = doc?.layout?.systems?.let { l -> l.firstOrNull { it.page * stride + it.bottom > -ty / scale } ?: l.lastOrNull() }
    private fun go(s: SystemPos?) { if (s != null) { ty = -start(s) * scale; clamp() }; invalidate() }

    /** Vira para a frente ou para trás: a página, se ela cabe inteira; senão, até o primeiro sistema que ainda não apareceu por completo. */
    fun turn(by: Int) {
        val l = doc?.layout?.systems?.ifEmpty { null } ?: return; scroller.forceFinished(true); val high = height / scale
        if (page0!!.h <= high) { val p = floor(-ty / scale / stride + .5f).toInt() + by; return go(l.firstOrNull { it.page == p } ?: return) }
        val y = -ty / scale
        if (by > 0) go(l.firstOrNull { start(it) > y + .1f && it.page * stride + it.bottom > y + high } ?: return)
        else { val now = l.firstOrNull { it.page * stride + it.top > y - .1f } ?: l.last(); val before = l.takeWhile { it !== now }.ifEmpty { return go(l[0]) }
            val end = before.last().let { it.page * stride + it.bottom }; go(before.firstOrNull { end - start(it) <= high } ?: before.last()) }
    }

    // ---------------------------------------------------------------- coordenadas

    private val page0: Page? get() = doc?.layout?.pages?.firstOrNull()
    private val stride get() = (page0?.h ?: 1f) + GAP

    private fun fit() {
        val p = page0 ?: return
        if (width == 0) return
        scale = width / (p.w + 2 * GAP); tx = GAP * scale; ty = GAP * scale
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); val s = if (reading) top() else null; if (scale == 0f || reading) fit() else clamp(); go(s) }

    private fun clamp() {
        val p = page0 ?: return
        val w = p.w * scale; val h = stride * doc!!.layout.pages.size * scale
        tx = if (w < width) (width - w) / 2 else tx.coerceIn(width - w - GAP * scale * 2, GAP * scale * 2)
        ty = if (h < height) GAP * scale else ty.coerceIn(height - h - GAP * scale, GAP * scale)
    }

    private inner class Pt(sx: Float, sy: Float) {
        val x = (sx - tx) / scale
        val page = floor((sy - ty) / scale / stride).toInt().coerceIn(0, max(0, (doc?.layout?.pages?.size ?: 1) - 1))
        val y = (sy - ty) / scale - page * stride
    }

    // ---------------------------------------------------------------- desenho

    override fun onDraw(c: Canvas) {
        c.clipRect(0, 0, width, height)     // o Compose não recorta a View: sem isto a página cobre as barras
        c.drawColor(desk)
        val d = doc ?: return
        if (scale == 0f) return
        val head = if (model.playing) model.playhead() else null
        head?.let { follow(it.first) }
        c.save(); c.translate(tx, ty); c.scale(scale, scale)
        val first = floor(-ty / scale / stride).toInt().coerceAtLeast(0)
        val last = floor((height - ty) / scale / stride).toInt().coerceAtMost(d.layout.pages.size - 1)
        pictures.keys.retainAll { it in first - 1..last + 1 }
        for (i in first..last) {
            val p = d.layout.pages[i]
            c.save(); c.translate(0f, i * stride)
            c.drawRect(0f, 0f, p.w, p.h, paper)
            drawSpot(c, d, i)
            c.drawPicture(pictures.getOrPut(i) { Picture().apply { painter.draw(beginRecording(p.w.toInt() + 1, p.h.toInt() + 1), p.prims); endRecording() } })
            if (model.selection.isNotEmpty()) {
                for (id in model.selection) d.layout.events[id]?.takeIf { it.page == i }?.let { e -> c.drawRoundRect(e.x - .5f, e.top - .5f, e.x + 1.7f, e.bottom + .5f, .5f, .5f, selPaint) }
                painter.draw(c, p.prims.filter { it.ref in model.selection }, ACCENT)
            }
            if (erased.isNotEmpty()) painter.draw(c, p.prims.filter { it.mark in erased }, REJECT)     // o que vai sair ao levantar a borracha
            for (s in model.pending) if (s.page == i) drawInk(c, s.stroke, INK)
            for ((s, p) in drying) if (s.page == i) drawInk(c, s.stroke, PagePainter.color(p), if (p == Pen.MARKER) PagePainter.width(p) else 0f)
            for (s in model.rejected) if (s.page == i) drawInk(c, s.stroke, REJECT)
            if (!reading) plus(i)?.let { (x, y) -> drawPlus(c, x, y) }
            overlay(c, i)
            head?.let { drawHead(c, d, i, it) }
            c.restore()
        }
        c.restore()
        if (model.playing) postInvalidateOnAnimation()
    }

    // ---------------------------------------------------------------- "+" no fim da partitura

    /** Centro do botão, na margem à direita da última barra; nulo se ela não está na página [page]. */
    private fun plus(page: Int): Pair<Float, Float>? {
        val l = doc?.layout ?: return null; val s = l.systems.lastOrNull()?.takeIf { it.page == page } ?: return null
        return min(s.measures.last().x1 + 2.6f, l.pages[page].w - 2f) to s.staves.first().y + 2
    }

    private fun drawPlus(c: Canvas, x: Float, y: Float) {
        lasso.strokeWidth = .16f
        c.drawCircle(x, y, 1.5f, selPaint); c.drawCircle(x, y, 1.5f, lasso)
        lasso.strokeWidth = .26f; c.drawLine(x - .75f, y, x + .75f, y, lasso); c.drawLine(x, y - .75f, x, y + .75f, lasso); lasso.strokeWidth = .12f
    }

    /** Toque no "+": quatro compassos no fim ou, se [long], pergunta quantos. */
    private fun grow(p: Pt, long: Boolean): Boolean {
        val (x, y) = plus(p.page) ?: return false; val r = max(1.8f, 24 * density / scale)
        if (abs(p.x - x) > r || abs(p.y - y) > r || doc?.score !== model.score) return false
        if (long) model.askMeasures = true else model.addMeasures(4)
        return true
    }

    private fun showEnd() { val s = doc!!.layout.systems.last(); val b = (s.page * stride + s.bottom + 3) * scale + ty; if (b > height) { ty -= b - height; clamp() } }

    private fun drawInk(c: Canvas, s: Stroke, color: Int, wide: Float = 0f) {
        inkPaint.color = color; inkPaint.strokeWidth = if (wide > 0) wide else 2.2f * density / scale
        path.rewind(); path.moveTo(s.xs[0], s.ys[0])
        if (s.xs.size == 1) path.lineTo(s.xs[0] + .01f, s.ys[0])
        for (i in 1 until s.xs.size) path.lineTo(s.xs[i], s.ys[i])
        c.drawPath(path, inkPaint)
    }

    private fun drawSpot(c: Canvas, d: Doc, page: Int) {
        val s = model.spot ?: return
        val sys = d.layout.systemOf(s.measure)?.takeIf { it.page == page } ?: return
        val m = sys.measures.first { it.index == s.measure }
        val y = sys.staves.firstOrNull { it.part == s.part && it.staff == s.staff }?.y ?: return
        c.drawRect(m.x0, y - 1.5f, m.x1, y + 5.5f, spotPaint)
    }

    private fun drawHead(c: Canvas, d: Doc, page: Int, at: Pair<Int, Int>) {
        val sys = d.layout.systemOf(at.first)?.takeIf { it.page == page } ?: return
        val m = sys.measures.firstOrNull { it.index == at.first } ?: return
        val x = m.xAt(at.second, d.score.capacity(at.first)) + .5f
        c.drawRect(x - .12f, sys.staves.first().y - 2, x + .12f, sys.staves.last().y + 6, headPaint)
    }

    private fun follow(measure: Int) {
        if (touching) return
        val sys = doc!!.layout.systemOf(measure) ?: return
        val top = (sys.page * stride + sys.top - 3) * scale + ty; val bottom = (sys.page * stride + sys.bottom + 2) * scale + ty
        if (top < 0 || bottom > height && top > height * .15f) { ty -= top - height * .05f; clamp() }
    }

    // ---------------------------------------------------------------- gestos

    private var touching = false
    private var penId = -1                  // ponteiro que está desenhando
    private var stroke: InProgressStrokeId? = null
    private var mode = Tool.PEN
    private var start: Pt? = null
    private var now: Pt? = null
    private var dragging: Long? = null
    private var moved = 0
    private val erased = LinkedHashSet<Mark>()
    private val xs = ArrayList<Float>(); private val ys = ArrayList<Float>()
    private var lastPen = 0L

    private fun overlay(c: Canvas, page: Int) {
        val a = start; val b = now
        if (penId < 0 || a == null || b == null || a.page != page) return
        if (mode == Tool.SELECT && dragging == null) c.drawRect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y), lasso)
        if (mode == Tool.INSERT && !model.restMode) doc?.layout?.staffAt(page, b.y)?.second?.let { s ->
            val y = s.y + ((b.y - s.y) * 2).roundToInt() / 2f
            c.drawOval(b.x - .6f, y - .45f, b.x + .6f, y + .45f, headPaint)
            var l = -1; while (l >= y - s.y) { c.drawLine(b.x - 1, s.y + l, b.x + 1, s.y + l, lasso); l-- }
            l = 5; while (l <= y - s.y) { c.drawLine(b.x - 1, s.y + l, b.x + 1, s.y + l, lasso); l++ }
        }
        if (mode == Tool.ERASER) c.drawCircle(b.x, b.y, .7f, lasso)
    }

    private val scroller = OverScroller(context)
    private val zoom = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean {
            val fitScale = width / ((page0?.w ?: return false) + 2 * GAP)
            val s = (scale * g.scaleFactor).coerceIn(fitScale * .4f, fitScale * 6)
            tx = g.focusX - (g.focusX - tx) * s / scale; ty = g.focusY - (g.focusY - ty) * s / scale; scale = s
            clamp(); invalidate(); return true
        }
    }).apply { isQuickScaleEnabled = false }
    private val fingers = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true.also { scroller.forceFinished(true) }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean { tx -= dx; ty -= dy; clamp(); invalidate(); return true }
        override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
            val p = page0 ?: return false
            val g = (GAP * scale * 2).toInt()
            scroller.fling(tx.toInt(), ty.toInt(), vx.toInt(), vy.toInt(), min(g, (width - p.w * scale).toInt() - g), max(g, 0), (height - stride * scale * doc!!.layout.pages.size).toInt() - g, g)
            postInvalidateOnAnimation(); return true
        }
        override fun onLongPress(e: MotionEvent) { if (!reading) grow(Pt(e.x, e.y), true) }
        override fun onSingleTapUp(e: MotionEvent): Boolean { if (reading) { performClick(); if (e.y < height * .12f) model.peeks++ else turn(if (e.x < width * .3f) -1 else 1); return true }; if (!grow(Pt(e.x, e.y), false)) tapped(Pt(e.x, e.y), model.tool) else performClick(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { if (reading) return onSingleTapUp(e); Pt(e.x, e.y).let { if (model.tool != Tool.INSERT) model.selectMeasure(it.page, it.x, it.y) }; return true }
    })

    override fun computeScroll() { if (scroller.computeScrollOffset()) { tx = scroller.currX.toFloat(); ty = scroller.currY.toFloat(); clamp(); postInvalidateOnAnimation() } }

    private fun tapped(p: Pt, t: Tool) {
        performClick()
        when (t) {
            Tool.INSERT -> model.insertAt(p.page, p.x, p.y)
            Tool.ERASER -> { erased.clear(); erase(p, .9f); eraseMarks() }
            else -> model.tap(p.page, p.x, p.y)
        }
    }

    private fun isPen(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER || it == MotionEvent.TOOL_TYPE_MOUSE }

    override fun onInterceptTouchEvent(e: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (doc == null) return false
        predictor?.record(e)
        val act = e.actionMasked; val i = e.actionIndex
        touching = act != MotionEvent.ACTION_UP && act != MotionEvent.ACTION_CANCEL
        if (!reading && (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN)) {
            if (penId < 0 && isPen(e, i)) { stopFingers(e); return penDown(e, i) }
            if (penId < 0 && model.fingerWrites && act == MotionEvent.ACTION_DOWN) return penDown(e, i)
            // segundo dedo enquanto o primeiro escrevia: vira zoom
            if (penId >= 0 && !isPen(e, e.findPointerIndex(penId)) && !isPen(e, i)) { cancelPen(e); val d = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_DOWN }; feed(d); d.recycle() }
        }
        if (penId >= 0) {
            val pi = e.findPointerIndex(penId)
            when {
                act == MotionEvent.ACTION_CANCEL || pi < 0 -> cancelPen(e)
                (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_POINTER_UP) && i == pi ->
                    if (e.flags and MotionEvent.FLAG_CANCELED != 0) cancelPen(e) else penUp(e, pi)
                act == MotionEvent.ACTION_MOVE -> penMove(e, pi)
            }
            return true
        }
        // palma da mão logo depois da caneta não navega
        if (act == MotionEvent.ACTION_DOWN && e.eventTime - lastPen < 350) return false
        feed(e)
        return true
    }

    override fun dispatchHoverEvent(e: MotionEvent): Boolean {
        if (isPen(e, 0)) model.penHover(e.actionMasked != MotionEvent.ACTION_HOVER_EXIT)
        return super.dispatchHoverEvent(e)
    }

    private fun feed(e: MotionEvent) { zoom.onTouchEvent(e); if (!zoom.isInProgress) fingers.onTouchEvent(e) }
    private fun stopFingers(e: MotionEvent) { scroller.forceFinished(true); val c = MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }; fingers.onTouchEvent(c); zoom.onTouchEvent(c); c.recycle() }

    private fun penDown(e: MotionEvent, i: Int): Boolean {
        penId = e.getPointerId(i)
        mode = when {
            e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER -> Tool.ERASER
            e.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY) || e.isButtonPressed(MotionEvent.BUTTON_SECONDARY) -> Tool.SELECT
            else -> model.tool
        }
        val p = Pt(e.getX(i), e.getY(i)); start = p; now = p; moved = 0; erased.clear(); dragging = null
        when (mode) {
            Tool.PEN, Tool.ANNOTATE -> {
                requestUnbufferedDispatch(e)
                xs.clear(); ys.clear(); xs += p.x; ys += p.y
                if (mode == Tool.PEN) model.penStart()
                stroke = wet?.startStroke(e, penId, if (mode == Tool.PEN) brush else noteBrush(model.pen))
            }
            Tool.SELECT -> dragging = model.hit(p.page, p.x, p.y)
            Tool.ERASER -> erase(p)
            Tool.INSERT -> {}
        }
        invalidate(); return true
    }

    private fun penMove(e: MotionEvent, i: Int) {
        val a = start!!
        val p = Pt(e.getX(i), e.getY(i)); now = p
        when (mode) {
            Tool.PEN, Tool.ANNOTATE -> {
                for (h in 0 until e.historySize) add(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                add(e.getX(i), e.getY(i))
                val pr = predictor?.predict()
                try { stroke?.let { wet?.addToStroke(e, penId, it, pr) } } finally { pr?.recycle() }
                return      // o traço molhado é desenhado por [wet]
            }
            Tool.SELECT -> dragging?.let { id ->
                val steps = ((a.y - p.y) * 2).roundToInt()
                if (steps != moved && a.page == p.page) {
                    if (id !in model.selection) model.selection = setOf(id)
                    model.move(steps - moved, merge = moved != 0 || steps == 0); moved = steps
                }
            }
            Tool.ERASER -> erase(p)
            Tool.INSERT -> {}
        }
        invalidate()
    }

    /** Pontos relativos à página onde o traço começou. */
    private fun add(sx: Float, sy: Float) {
        val x = (sx - tx) / scale; val y = (sy - ty) / scale - start!!.page * stride
        if (abs(x - xs.last()) + abs(y - ys.last()) > .03f) { xs += x; ys += y }
    }

    private fun penUp(e: MotionEvent, i: Int) {
        val a = start!!; val p = Pt(e.getX(i), e.getY(i))
        lastPen = e.eventTime
        val tap = abs(a.x - p.x) + abs(a.y - p.y) < .6f
        if (tap && dragging == null && (mode != Tool.PEN && mode != Tool.ANNOTATE || xs.max() - xs.min() < .6f && ys.max() - ys.min() < .6f) && grow(p, e.eventTime - e.downTime > 500)) { performClick(); return cancelPen(e) }
        when (mode) {
            // toque da caneta em cima de uma clave ou cifra, sem nada por reconhecer: é para mudá-la, não um ponto
            Tool.PEN -> if (tap && model.pending.isEmpty() && xs.max() - xs.min() < .6f && ys.max() - ys.min() < .6f && model.openSign(p.page, p.x, p.y)) return cancelPen(e) else {
                add(e.getX(i), e.getY(i))
                stroke?.let { wet?.finishStroke(e, penId, it) }
                model.penEnd(PageStroke(a.page, Stroke(xs.toFloatArray(), ys.toFloatArray())))
            }
            Tool.ANNOTATE -> {
                add(e.getX(i), e.getY(i))
                stroke?.let { wet?.finishStroke(e, penId, it) }
                val s = PageStroke(a.page, Stroke(xs.toFloatArray(), ys.toFloatArray()))
                if (model.annotate(s)) drying += s to model.pen
            }
            Tool.SELECT -> if (tap && moved == 0) model.tap(p.page, p.x, p.y) else if (dragging == null) model.selectRect(a.page, min(a.x, p.x), min(a.y, p.y), max(a.x, p.x), max(a.y, p.y))
            Tool.ERASER -> { if (tap && erased.isEmpty()) erase(p, .9f); eraseMarks() }
            Tool.INSERT -> model.insertAt(p.page, p.x, p.y)
        }
        end()
    }

    private fun eraseMarks() { if (erased.isNotEmpty()) model.erase(erased.toSet()); erased.clear(); invalidate() }

    /** [reach] menor ao arrastar, para não levar o vizinho. */
    private fun erase(p: Pt, reach: Float = .4f) {
        model.markAt(p.page, p.x, p.y, reach)?.let { erased += it }
        fun near(s: PageStroke) = s.page == p.page && s.stroke.xs.indices.any { abs(s.stroke.xs[it] - p.x) < .8f && abs(s.stroke.ys[it] - p.y) < .8f }
        model.rejected.removeAll(::near); model.pending.removeAll(::near)
    }

    private fun cancelPen(e: MotionEvent) { stroke?.let { wet?.cancelStroke(it, e) }; if (mode == Tool.PEN) model.penEnd(null); end() }
    private fun end() { stroke = null; penId = -1; start = null; now = null; dragging = null; invalidate() }

    /** O traço seco já está em [EditorModel.pending]; o molhado pode sair no mesmo quadro. */
    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) { invalidate(); wet?.removeFinishedStrokes(strokes.keys) }

    override fun performClick(): Boolean { super.performClick(); return true }

    companion object {
        /** O Ink pede quadros sem parar e trava o Robolectric; só os testes locais desligam. */
        @VisibleForTesting var wetInk = true

        private const val GAP = 2f
        private const val ACCENT = 0xFF2140C8.toInt()
        private const val INK = 0xFF10131F.toInt()
        private const val REJECT = 0xFFD3302B.toInt()
    }
}
