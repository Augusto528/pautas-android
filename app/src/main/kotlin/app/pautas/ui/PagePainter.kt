package app.pautas.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import app.pautas.R
import app.pautas.core.layout.*
import app.pautas.core.model.Pen

/** Desenha as primitivas da gravação num Canvas (tela, PDF). Unidade: espaço de pauta. */
class PagePainter(context: Context) {
    private val music: Typeface = context.resources.getFont(R.font.bravura)
    private val glyph = Paint(FLAGS).apply { typeface = music; isLinearText = true }
    private val text = Paint(FLAGS).apply { isLinearText = true }
    private val ink = Paint(FLAGS).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = .28f }
    private val line = Paint(FLAGS).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val fill = Paint(FLAGS)
    private val path = Path()

    fun draw(c: Canvas, prims: List<Prim>, color: Int = INK, ghost: Int = GHOST) {
        glyph.color = color; text.color = color; line.color = color; fill.color = color
        for (p in prims) when (p) {
            is Glyph -> {
                glyph.textSize = 4f * p.scale
                if (p.ghost) glyph.color = ghost
                c.drawText(String(Character.toChars(p.cp)), p.x, p.y, glyph)
                if (p.ghost) glyph.color = color
            }
            is Line -> { line.strokeWidth = p.w; c.drawLine(p.x1, p.y1, p.x2, p.y2, line) }
            is Beam -> { path.rewind(); path.moveTo(p.x1, p.y1); path.lineTo(p.x2, p.y2); path.lineTo(p.x2, p.y2 + p.h); path.lineTo(p.x1, p.y1 + p.h); path.close(); c.drawPath(path, fill) }
            is Curve -> {
                val d = (p.x2 - p.x1) * .25f
                val inner = p.bow * .85f - .1f * Math.signum(p.bow)
                path.rewind(); path.moveTo(p.x1, p.y1)
                path.cubicTo(p.x1 + d, p.y1 + p.bow, p.x2 - d, p.y2 + p.bow, p.x2, p.y2)
                path.cubicTo(p.x2 - d, p.y2 + inner, p.x1 + d, p.y1 + inner, p.x1, p.y1)
                c.drawPath(path, fill)
            }
            is Ink -> {
                ink.color = if (color == INK || color == PRINT) color(p.pen) else color; ink.strokeWidth = width(p.pen)
                path.rewind(); path.moveTo(p.xs[0], p.ys[0]); if (p.xs.size == 1) path.lineTo(p.xs[0] + .01f, p.ys[0])
                for (i in 1 until p.xs.size) path.lineTo(p.xs[i], p.ys[i])
                c.drawPath(path, ink)
            }
            is Text -> if (p.s.isNotEmpty()) {
                text.textSize = p.size
                text.typeface = Typeface.create(Typeface.SERIF, (if (p.bold) Typeface.BOLD else 0) or (if (p.italic) Typeface.ITALIC else 0))
                text.textAlign = when (p.align) { Align.LEFT -> Paint.Align.LEFT; Align.CENTER -> Paint.Align.CENTER; Align.RIGHT -> Paint.Align.RIGHT }
                c.drawText(p.s, p.x, p.y, text)
            }
        }
    }

    companion object {
        private const val FLAGS = Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        const val INK = 0xFF10131F.toInt()
        const val PRINT = 0xFF000000.toInt()
        /** Anotações à mão. */
        const val NOTE = 0xFF2140C8.toInt()
        fun color(p: Pen) = when (p) { Pen.BLUE -> NOTE; Pen.RED -> 0xFFD3302B.toInt(); Pen.MARKER -> 0x66FFC800 }
        fun width(p: Pen) = if (p == Pen.MARKER) 1.6f else .28f
        const val GHOST = 0xFFCDD4E0.toInt()
    }
}
