package app.pautas.core.recognition

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** Traço da caneta em espaços de pauta (y para baixo). */
class Stroke(val xs: FloatArray, val ys: FloatArray) {
    val x0 = xs.min(); val x1 = xs.max(); val y0 = ys.min(); val y1 = ys.max()
    val w get() = x1 - x0
    val h get() = y1 - y0
    val length: Float = (1 until xs.size).sumOf { hyp(xs[it] - xs[it - 1], ys[it] - ys[it - 1]).toDouble() }.toFloat()

    fun scale(k: Float) = Stroke(FloatArray(xs.size) { xs[it] * k }, FloatArray(ys.size) { ys[it] * k })

    /** Pontos igualmente espaçados ao longo do traço. */
    fun even(step: Float = .06f): Pair<List<Float>, List<Float>> {
        val px = mutableListOf(xs[0]); val py = mutableListOf(ys[0])
        for (i in 1 until xs.size) { val n = ceil(hyp(xs[i] - xs[i - 1], ys[i] - ys[i - 1]) / step).toInt()
            for (j in 1..n) { px += xs[i - 1] + (xs[i] - xs[i - 1]) * j / n; py += ys[i - 1] + (ys[i] - ys[i - 1]) * j / n } }
        return px to py
    }

    companion object { fun hyp(a: Float, b: Float) = sqrt(a * a + b * b) }
}

/**
 * Rede convolucional pequena que classifica um grupo de traços em um símbolo musical.
 * Treinada por tools/recognizer/train.py; a rasterização aqui deve ser idêntica à de lá.
 * [last]: pesos e vieses da última camada ajustados para a letra de alguém; sem eles valem os de fábrica.
 */
class SymbolNet(bytes: ByteArray, last: FloatArray? = null, classes: Int = CLASSES.size) {
    private class Layer(val w: FloatArray, val b: FloatArray)
    private val c1: Layer; private val c2: Layer; private val c3: Layer; private val d1: Layer; private val d2: Layer

    init {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun layer(n: Int, out: Int): Layer {
            val s = buf.float
            return Layer(FloatArray(n) { buf.get() * s }, FloatArray(out) { buf.float })
        }
        c1 = layer(3 * 3 * 3 * 16, 16); c2 = layer(3 * 3 * 16 * 32, 32); c3 = layer(3 * 3 * 32 * 48, 48)
        d1 = layer((4 * 4 * 48 + 3) * FEATURES, FEATURES); layer(FEATURES * classes, classes).let { l -> d2 = if (last == null) l else Layer(last.copyOf(l.w.size), last.copyOfRange(l.w.size, l.w.size + l.b.size)) }
        require(!buf.hasRemaining()) { "Pesos incompatíveis com a rede" }
    }

    /** Pesos (característica x classe) e, no fim, vieses da última camada. */
    val last get() = d2.w + d2.b

    /** Probabilidade de cada classe: as de [CLASSES] ou, na rede das cifras, as de [ChordReader.CLASSES]. */
    fun classify(strokes: List<Stroke>): FloatArray = dense(features(strokes), d2).also(::softmax)

    /** O que a rede vê num desenho, antes de decidir a classe. */
    fun features(strokes: List<Stroke>): FloatArray {
        val x0 = strokes.minOf { it.x0 }; val x1 = strokes.maxOf { it.x1 }; val y0 = strokes.minOf { it.y0 }; val y1 = strokes.maxOf { it.y1 }
        var t = raster(strokes, x0, x1, y0, y1)
        t = conv(t, 32, 3, 16, c1); t = conv(t, 16, 16, 32, c2); t = conv(t, 8, 32, 48, c3)
        val f = t.copyOf(t.size + 3)
        f[t.size] = log2(x1 - x0 + .1f); f[t.size + 1] = log2(y1 - y0 + .1f); f[t.size + 2] = strokes.size / 4f
        return dense(f, d1).also { h -> for (i in h.indices) if (h[i] < 0) h[i] = 0f }
    }

    private fun log2(v: Float) = (ln(v) / ln(2f))

    private fun raster(strokes: List<Stroke>, x0: Float, x1: Float, y0: Float, y1: Float): FloatArray {
        val img = FloatArray(G * G * 3)
        val k = 26 / max(max(x1 - x0, y1 - y0), 1e-3f)
        val ox = (G - 1) / 2f - k * (x0 + x1) / 2; val oy = (G - 1) / 2f - k * (y0 + y1) / 2
        fun splat(x: Float, y: Float, w: Float, dx: Float, dy: Float) {
            val fx = floor(x).toInt(); val fy = floor(y).toInt(); val rx = x - fx; val ry = y - fy
            for (a in 0..1) for (b in 0..1) {
                val g = w * (if (a == 1) rx else 1 - rx) * (if (b == 1) ry else 1 - ry)
                val i = ((fy + b) * G + fx + a) * 3
                img[i] += g; img[i + 1] += g * dx * dx; img[i + 2] += g * dx * dy
            }
        }
        for (s in strokes) {
            var any = false
            for (i in 1 until s.xs.size) {
                val ax = s.xs[i - 1] * k + ox; val ay = s.ys[i - 1] * k + oy
                val dx = s.xs[i] * k + ox - ax; val dy = s.ys[i] * k + oy - ay
                val l = Stroke.hyp(dx, dy)
                if (l <= 1e-6f) continue
                any = true
                val n = ceil(l / .5f).toInt()
                for (j in 0 until n) splat(ax + dx * (j + .5f) / n, ay + dy * (j + .5f) / n, l / n, dx / l, dy / l)
            }
            if (!any) splat(s.xs[0] * k + ox, s.ys[0] * k + oy, 1f, 0f, 0f)
        }
        // mesmo arredondamento de 8 bits usado no treino
        for (i in img.indices) img[i] = (img[i].coerceIn(-1f, 1f) * 127).toInt() / 127f
        return img
    }

    /** Convolução 3x3 + ReLU + max-pool 2x2, em (y, x, canal). */
    private fun conv(x: FloatArray, n: Int, ci: Int, co: Int, l: Layer): FloatArray {
        val h = n / 2
        val out = FloatArray(h * h * co)
        val acc = FloatArray(co)
        for (y in 0 until n) for (xx in 0 until n) {
            l.b.copyInto(acc)
            for (ky in 0..2) {
                val sy = y + ky - 1; if (sy < 0 || sy >= n) continue
                for (kx in 0..2) {
                    val sx = xx + kx - 1; if (sx < 0 || sx >= n) continue
                    val si = (sy * n + sx) * ci; val wi = (ky * 3 + kx) * ci
                    for (c in 0 until ci) {
                        val v = x[si + c]
                        if (v != 0f) { val wo = (wi + c) * co; for (o in 0 until co) acc[o] += v * l.w[wo + o] }
                    }
                }
            }
            val oi = ((y / 2) * h + xx / 2) * co
            for (o in 0 until co) if (acc[o] > out[oi + o]) out[oi + o] = acc[o]
        }
        return out
    }

    private fun dense(x: FloatArray, l: Layer): FloatArray {
        val o = l.b.copyOf()
        for (i in x.indices) { val v = x[i]; if (v != 0f) for (j in o.indices) o[j] += v * l.w[i * o.size + j] }
        return o
    }

    companion object {
        private const val G = 32
        const val FEATURES = 96
        val CLASSES = listOf("12-8-Time", "2-2-Time", "2-4-Time", "3-4-Time", "3-8-Time", "4-4-Time", "6-8-Time", "9-8-Time",
            "Barline", "C-Clef", "Common-Time", "Cut-Time", "Dot", "Double-Sharp", "Eighth-Note", "Eighth-Rest", "F-Clef", "Flat",
            "G-Clef", "Half-Note", "Natural", "Quarter-Note", "Quarter-Rest", "Sharp", "Sixteenth-Note", "Sixteenth-Rest",
            "Sixty-Four-Note", "Sixty-Four-Rest", "Thirty-Two-Note", "Thirty-Two-Rest", "Whole-Half-Rest", "Whole-Note",
            "Notehead", "Letter-P", "Letter-F", "Letter-M", "Letter-S", "Letter-Z", "Digit-3", "Accent", "Marcato", "Fermata", "Junk")

        /** Pesos de fábrica. */
        val bytes by lazy { SymbolNet::class.java.getResourceAsStream("/symbols.bin")!!.readBytes() }
        val default by lazy { SymbolNet(bytes) }

        fun softmax(o: FloatArray) {
            val m = o.max(); var sum = 0f
            for (i in o.indices) { o[i] = exp(o[i] - m); sum += o[i] }
            for (i in o.indices) o[i] /= sum
        }
    }
}
