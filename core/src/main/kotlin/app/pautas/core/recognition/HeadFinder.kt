package app.pautas.core.recognition

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/** Cabeça e haste de uma nota manuscrita. */
class NoteShape(val headX: Float, val headY: Float, val up: Boolean)

/** Localiza a cabeça da nota nos traços: a haste é a maior coluna vertical, a cabeça a tinta restante numa das pontas. */
object HeadFinder {
    /** Traço miúdo e rabiscado ou fechado, como uma cabeça; bandeirolas são riscos simples. */
    fun blob(s: Stroke) = s.h < 1.7f && s.w in .3f..2.3f && max(s.w, s.h) > .42f && s.length > 1.6f * Stroke.hyp(s.w, s.h)

    fun find(strokes: List<Stroke>, flagged: Boolean): NoteShape {
        // cabeça em traço próprio, com a haste noutro: não há o que adivinhar
        val stem = strokes.maxBy { it.h - 2 * it.w }
        if (strokes.size > 1 && stem.h > 1.9f) strokes.filter { it !== stem && blob(it) }.maxByOrNull { it.length / max(it.w, it.h) }?.let { h ->
            val y = middle(h); return NoteShape((h.x0 + h.x1) / 2, y, y > (stem.y0 + stem.y1) / 2)
        }
        // pontos igualmente espaçados: (x, y, é vertical?)
        val px = ArrayList<Float>(); val py = ArrayList<Float>(); val vert = ArrayList<Boolean>()
        for (s in strokes) for (i in 1 until s.xs.size) {
            val dx = s.xs[i] - s.xs[i - 1]; val dy = s.ys[i] - s.ys[i - 1]
            val n = ceil(Stroke.hyp(dx, dy) / STEP).toInt()
            for (j in 0 until n) { px += s.xs[i - 1] + dx * (j + .5f) / n; py += s.ys[i - 1] + dy * (j + .5f) / n; vert += abs(dy) > 1.8f * abs(dx) }
        }
        val y0 = strokes.minOf { it.y0 }; val y1 = strokes.maxOf { it.y1 }
        if (px.isEmpty()) return NoteShape(strokes[0].xs[0], strokes[0].ys[0], true)
        // Reta da haste, permitindo inclinação: maior extensão vertical coberta por tinta vertical.
        var bx = 0f; var bk = 0f; var best = -1
        val xs0 = strokes.minOf { it.x0 }; val xs1 = strokes.maxOf { it.x1 }
        for (k in -4..4) {
            val slope = k * .1f          // dx/dy
            var x = xs0 - .5f
            while (x <= xs1 + .5f) {
                val rows = HashSet<Int>()
                for (i in px.indices) if (vert[i] && abs(px[i] - (x + slope * (py[i] - (y0 + y1) / 2))) < .22f) rows += (py[i] / .15f).toInt()
                val sc = rows.size * 10 - abs(k)
                if (sc > best) { best = sc; bx = x; bk = slope }
                x += .12f
            }
        }
        fun stem(y: Float) = bx + bk * (y - (y0 + y1) / 2)
        class Side(val idx: List<Int>)
        val r = ((y1 - y0) * .42f).coerceAtMost(1.7f)
        val off = px.indices.filter { abs(px[it] - stem(py[it])) > .2f }
        val low = Side(off.filter { py[it] > y1 - r }); val high = Side(off.filter { py[it] < y0 + r })
        val up = if (!flagged) low.idx.size >= high.idx.size
        else {
            // haste para cima: cabeça embaixo à esquerda e bandeirola em cima à direita
            val lowLeft = low.idx.count { px[it] < stem(py[it]) }; val lowRight = low.idx.size - lowLeft
            lowLeft > lowRight && lowLeft * STEP > .25f || high.idx.isEmpty()
        }
        val side = (if (up) low else high).idx.let { all ->
            if (flagged && up) all.filter { px[it] < stem(py[it]) + .3f } else if (flagged) all.filter { py[it] < y0 + r * .7f } else all
        }.ifEmpty { return NoteShape(stem(if (up) y1 else y0), if (up) y1 else y0, up) }
        // meio entre os percentis 8 e 92: resiste a rabiscos que escapam da cabeça
        fun mid(v: List<Float>) = v.sorted().let { (it[(it.size * .08f).toInt()] + it[((it.size - 1) * .92f).toInt()]) / 2 }
        return NoteShape(mid(side.map { px[it] }), mid(side.map { py[it] }), up)
    }

    /** Altura do meio de uma cabeça, sem contar os riscos que escapam dela. */
    fun middle(vararg s: Stroke) = s.flatMap { it.even().second }.sorted().let { (it[(it.size * .08f).toInt()] + it[((it.size - 1) * .92f).toInt()]) / 2 }

    private const val STEP = .06f
}
