package app.pautas.core

import app.pautas.core.layout.*
import java.awt.*
import java.awt.geom.*
import java.awt.image.BufferedImage
import java.io.File

/** Desenha páginas em PNG para conferência visual (build/render). */
object Render {
    private val bravura = Font.createFont(Font.TRUETYPE_FONT, File("../app/src/main/res/font/bravura.otf"))

    fun png(page: Page, name: String, px: Float = 9f): File {
        val img = BufferedImage((page.w * px).toInt(), (page.h * px).toInt(), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.color = Color.WHITE; g.fillRect(0, 0, img.width, img.height)
        g.scale(px.toDouble(), px.toDouble())
        for (p in page.prims) {
            g.color = if (p is Glyph && p.ghost) Color.LIGHT_GRAY else Color.BLACK
            when (p) {
                is Glyph -> { g.font = bravura.deriveFont(4f * p.scale); g.drawString(String(Character.toChars(p.cp)), p.x, p.y) }
                is Line -> { g.stroke = BasicStroke(p.w, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER); g.draw(Line2D.Float(p.x1, p.y1, p.x2, p.y2)) }
                is Beam -> g.fill(Path2D.Float().apply { moveTo(p.x1, p.y1); lineTo(p.x2, p.y2); lineTo(p.x2, p.y2 + p.h); lineTo(p.x1, p.y1 + p.h); closePath() })
                is Curve -> {
                    val d = (p.x2 - p.x1) * .25f
                    g.fill(Path2D.Float().apply {
                        moveTo(p.x1, p.y1); curveTo(p.x1 + d, p.y1 + p.bow, p.x2 - d, p.y2 + p.bow, p.x2, p.y2)
                        curveTo(p.x2 - d, p.y2 + p.bow * .85f - .1f * Math.signum(p.bow), p.x1 + d, p.y1 + p.bow * .85f - .1f * Math.signum(p.bow), p.x1, p.y1)
                    })
                }
                is Ink -> { g.stroke = BasicStroke(.22f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(Path2D.Float().apply { moveTo(p.xs[0], p.ys[0]); for (i in p.xs.indices) lineTo(p.xs[i], p.ys[i]) }) }
                is Text -> if (p.s.isNotEmpty()) {
                    g.font = Font(Font.SERIF, (if (p.italic) Font.ITALIC else 0) or (if (p.bold) Font.BOLD else 0), 1).deriveFont(p.size)
                    val w = g.fontMetrics.stringWidth(p.s)
                    g.drawString(p.s, p.x - when (p.align) { Align.LEFT -> 0f; Align.CENTER -> w / 2f; Align.RIGHT -> w.toFloat() }, p.y)
                }
            }
        }
        val f = File("build/render/$name.png"); f.parentFile.mkdirs()
        javax.imageio.ImageIO.write(img, "png", f)
        return f
    }
}
