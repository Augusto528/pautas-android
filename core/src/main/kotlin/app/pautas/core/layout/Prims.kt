package app.pautas.core.layout

import app.pautas.core.model.Dynamic
import app.pautas.core.model.Clef
import app.pautas.core.model.Loc
import app.pautas.core.model.Mark
import app.pautas.core.model.Pen
import app.pautas.core.model.Sign
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Primitivas de desenho em espaços de pauta, y para baixo. [ref] = id do evento (0 = nenhum). */
sealed class Prim(val ref: Long) {
    /** O que a borracha apaga ao tocar aqui; nulo = nada. */
    var mark: Mark? = null
    abstract fun shift(dy: Float)
    abstract val top: Float
    abstract val bottom: Float
}

/** Glifo SMuFL. [ghost]: pausa implícita, clara na tela e normal na impressão. */
class Glyph(val cp: Int, val x: Float, var y: Float, ref: Long = 0, val scale: Float = 1f, val ghost: Boolean = false) : Prim(ref) {
    override fun shift(dy: Float) { y += dy }
    override val top get() = y - Smufl.above(cp) * scale
    override val bottom get() = y + Smufl.below(cp) * scale
}

class Line(val x1: Float, var y1: Float, val x2: Float, var y2: Float, val w: Float, ref: Long = 0) : Prim(ref) {
    override fun shift(dy: Float) { y1 += dy; y2 += dy }
    override val top get() = minOf(y1, y2)
    override val bottom get() = maxOf(y1, y2)
}

/** Barra de ligação: paralelogramo de espessura [h] para baixo. */
class Beam(val x1: Float, var y1: Float, val x2: Float, var y2: Float, val h: Float) : Prim(0) {
    override fun shift(dy: Float) { y1 += dy; y2 += dy }
    override val top get() = minOf(y1, y2)
    override val bottom get() = maxOf(y1, y2) + h
}

/** Ligadura simétrica entre dois pontos; [bow] < 0 curva para cima. */
class Curve(val x1: Float, var y1: Float, val x2: Float, var y2: Float, val bow: Float) : Prim(0) {
    override fun shift(dy: Float) { y1 += dy; y2 += dy }
    override val top get() = minOf(y1, y2, minOf(y1, y2) + bow * .75f)
    override val bottom get() = maxOf(y1, y2, maxOf(y1, y2) + bow * .75f)
}

/** Traço livre de uma anotação. */
class Ink(val xs: FloatArray, val ys: FloatArray, val pen: Pen = Pen.BLUE) : Prim(0) {
    override fun shift(dy: Float) { for (i in ys.indices) ys[i] += dy }
    override val top get() = ys.min()
    override val bottom get() = ys.max()
}

enum class Align { LEFT, CENTER, RIGHT }

class Text(val s: String, val x: Float, var y: Float, val size: Float, val align: Align = Align.LEFT,
           val italic: Boolean = false, val bold: Boolean = false, ref: Long = 0) : Prim(ref) {
    override fun shift(dy: Float) { y += dy }
    override val top get() = y - size * .8f
    override val bottom get() = y + size * .25f
}

class Page(val w: Float, val h: Float, val prims: MutableList<Prim> = mutableListOf())

/** Posição de uma cabeça de nota. */
class HeadPos(val diatonic: Int, val x: Float, val y: Float)

class EventPos(val id: Long, val loc: Loc, val tick: Int, val page: Int, val x: Float, val heads: List<HeadPos>,
               val top: Float, val bottom: Float, val stemX: Float?, val tipY: Float, val up: Boolean, val right: Float)

class MeasurePos(val index: Int, val x0: Float, val contentX: Float, val x1: Float, val ticks: IntArray, val xs: FloatArray) {
    /** x do instante [t] do compasso, interpolado entre colunas. */
    fun xAt(t: Int, cap: Int): Float {
        if (ticks.isEmpty()) return contentX + (x1 - contentX) * t / cap
        val i = ticks.indexOfLast { it <= t }
        if (i < 0) return xs[0]
        val nt = ticks.getOrElse(i + 1) { cap }; val nx = xs.getOrElse(i + 1) { x1 }
        return if (nt <= ticks[i]) xs[i] else xs[i] + (nx - xs[i]) * (t - ticks[i]) / (nt - ticks[i])
    }
}

class StaffPos(val part: Int, val staff: Int, val y: Float)
class SystemPos(val page: Int, val top: Float, val bottom: Float, val staves: List<StaffPos>, val measures: List<MeasurePos>)

/** Clave desenhada; [tick] = 0 é a do início do compasso [measure], mesmo quando só repete a vigente no começo do sistema. */
class ClefPos(val part: Int, val staff: Int, val measure: Int, val tick: Int, val clef: Clef, val page: Int, val x: Float, val staffY: Float, val scale: Float)

/** Trecho desenhado de uma linha de oitava. */
class OttavaPos(val part: Int, val staff: Int, val octave: Int, val page: Int, val x0: Float, val x1: Float, val staffY: Float)

class Layout(val pages: List<Page>, val systems: List<SystemPos>, val events: Map<Long, EventPos>, val clefs: List<ClefPos>, val ottavas: List<OttavaPos> = emptyList()) {
    /** Altura diatônica da linha de cima em [x], com a clave [clef] e a linha de oitava que houver ali. */
    fun topAt(sys: SystemPos, sp: StaffPos, x: Float, clef: Clef = clefAt(sys, sp, x)) = clef.top + 7 * (ottavas.firstOrNull { it.page == sys.page && it.staffY == sp.y && it.part == sp.part && it.staff == sp.staff && x in it.x0..it.x1 }?.octave ?: 0)

    /** Clave que vale em [x] na pauta [sp] do sistema [sys]: a última desenhada à esquerda. */
    fun clefAt(sys: SystemPos, sp: StaffPos, x: Float): Clef = clefs.filter { it.page == sys.page && it.staffY == sp.y && it.part == sp.part && it.staff == sp.staff }.let { l -> l.lastOrNull { it.x + it.scale * 1.3f <= x } ?: l.first() }.clef

    /** Clave sob o ponto. */
    fun clefHit(page: Int, x: Float, y: Float) = clefs.firstOrNull { it.page == page && x > it.x - .3f && x < it.x + 2.7f * it.scale + .3f && y > it.staffY - 1 && y < it.staffY + 5 }

    fun systemOf(measure: Int) = systems.firstOrNull { measure <= it.measures.last().index }

    /** Símbolo apagável mais próximo do ponto, a no máximo [reach]. */
    fun markAt(page: Int, x: Float, y: Float, reach: Float): Mark? = pages.getOrNull(page)?.prims.orEmpty().filter { it.mark != null }
        .map { it to away(it, x, y) }.filter { it.second <= reach }.minWithOrNull(compareBy({ it.second }, { (p, _) -> box(p).let { (it[2] - it[0]) * (it[3] - it[1]) } }))?.first?.mark

    /** Símbolos cujo centro está no retângulo; das barras de compasso basta um trecho. */
    fun marksIn(page: Int, x0: Float, y0: Float, x1: Float, y1: Float): Set<Mark> = pages.getOrNull(page)?.prims.orEmpty().filter { p ->
        val b = box(p); val m = p.mark
        m != null && (b[0] + b[2]) / 2 in x0..x1 && if (m is Mark.Bar || m is Mark.Repeat) min(b[3], y1) - max(b[1], y0) > 1.5f else (b[1] + b[3]) / 2 in y0..y1
    }.mapNotNull { it.mark }.toSet()

    /** Retângulo da cifra [k] na página dela. */
    fun chordBox(k: Mark.Chord): FloatArray? = systemOf(k.measure)?.let { s -> pages[s.page].prims.filter { it.mark == k }.map(::box) }?.takeIf { it.isNotEmpty() }
        ?.let { l -> floatArrayOf(l.minOf { it[0] }, l.minOf { it[1] }, l.maxOf { it[2] }, l.maxOf { it[3] }) }

    /** Pauta mais próxima do ponto. */
    fun staffAt(page: Int, y: Float): Pair<SystemPos, StaffPos>? = systems.filter { it.page == page }
        .flatMap { s -> s.staves.map { s to it } }.minByOrNull { (_, st) -> kotlin.math.abs(y - (st.y + 2)) }
}

object Smufl {
    fun dynamic(d: Dynamic) = when (d) {
        Dynamic.PPP -> 0xE52A; Dynamic.PP -> 0xE52B; Dynamic.P -> 0xE520; Dynamic.MP -> 0xE52C; Dynamic.MF -> 0xE52D; Dynamic.F -> 0xE522
        Dynamic.FF -> 0xE52F; Dynamic.FFF -> 0xE530; Dynamic.SF -> 0xE536; Dynamic.SFZ -> 0xE539; Dynamic.FP -> 0xE534
    }
    const val REST_WHOLE = 0xE4E3
    const val DOT = 0xE1E7
    const val HEAD_WHOLE = 0xE0A2
    const val HEAD_HALF = 0xE0A3
    const val HEAD_BLACK = 0xE0A4
    const val HEAD_X = 0xE0A9
    fun rest(ordinal: Int) = REST_WHOLE + ordinal
    fun accidental(alter: Int) = when (alter) { -2 -> 0xE264; -1 -> 0xE260; 0 -> 0xE261; 1 -> 0xE262; else -> 0xE263 }
    fun accidentalWidth(alter: Int) = when (alter) { -2 -> 1.65f; -1 -> .9f; 0 -> .67f; else -> 1f }

    fun clef(c: Clef) = when (c.sign) {
        Sign.G -> if (c.octave < 0) 0xE052 else if (c.octave > 0) 0xE053 else 0xE050
        Sign.F -> if (c.octave < 0) 0xE064 else if (c.octave > 0) 0xE065 else 0xE062
        Sign.C -> if (c.octave < 0) 0xE05D else 0xE05C
        Sign.PERCUSSION -> 0xE069
    }

    // Extensão vertical (tabela do Bravura) dos glifos que influem na distância entre pautas.
    fun above(cp: Int) = when (cp) {
        0xE050, 0xE052 -> 4.4f; 0xE053 -> 5.3f; 0xE062, 0xE064 -> 1.05f; 0xE065 -> 2f; 0xE05C, 0xE05D -> 2f; 0xE260, 0xE264 -> 1.76f; 0xE261, 0xE262 -> 1.4f
        0xE4E5 -> 1.5f; in 0xE240..0xE24F -> if (cp % 2 == 0) .1f else 3.2f; in 0xE520..0xE54F -> 1.1f; 0xE4C0 -> 1.4f; 0xE566 -> 1.6f; 0xE047 -> 3.1f; 0xE048 -> 3.6f
        else -> 1f
    }
    fun below(cp: Int) = when (cp) {
        0xE050, 0xE053 -> 2.6f; 0xE052 -> 3.5f; 0xE062, 0xE065 -> 2.5f; 0xE064 -> 3.5f; 0xE05C -> 2f; 0xE05D -> 3f; 0xE260, 0xE264 -> .7f; 0xE261, 0xE262 -> 1.4f
        0xE4E5 -> 1.5f; in 0xE240..0xE24F -> if (cp % 2 == 0) 3.2f else .1f; in 0xE520..0xE54F -> .6f
        else -> if (cp in 0xE4A0..0xE4C1) .1f else 1f
    }
}

/** Retângulo ocupado: esquerda, topo, direita, base. */
internal fun box(p: Prim): FloatArray = when (p) {
    is Glyph -> (BOXES[p.cp] ?: floatArrayOf(0f, -1f, 1f, 1f)).let { b -> floatArrayOf(p.x + b[0] * p.scale, p.y + b[1] * p.scale, p.x + b[2] * p.scale, p.y + b[3] * p.scale) }
    is Line -> floatArrayOf(min(p.x1, p.x2), p.top, max(p.x1, p.x2), p.bottom)
    is Beam -> floatArrayOf(p.x1, p.top, p.x2, p.bottom)
    is Curve -> floatArrayOf(p.x1, p.top, p.x2, p.bottom)
    is Text -> (p.s.length * p.size * .5f).let { w -> val x = when (p.align) { Align.LEFT -> p.x; Align.CENTER -> p.x - w / 2; Align.RIGHT -> p.x - w }; floatArrayOf(x, p.top, x + w, p.bottom) }
    is Ink -> floatArrayOf(p.xs.min(), p.top, p.xs.max(), p.bottom)
}

private fun away(p: Prim, x: Float, y: Float): Float {
    fun toLine(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1; val n = dx * dx + dy * dy
        val t = if (n == 0f) 0f else (((x - x1) * dx + (y - y1) * dy) / n).coerceIn(0f, 1f)
        return hypot(x - x1 - t * dx, y - y1 - t * dy)
    }
    return when (p) {
        is Line -> toLine(p.x1, p.y1, p.x2, p.y2)
        is Beam -> toLine(p.x1, p.y1 + p.h / 2, p.x2, p.y2 + p.h / 2)
        is Curve -> (0 until 12).minOf { i ->
            fun at(k: Int): Pair<Float, Float> { val t = k / 12f; return p.x1 + (p.x2 - p.x1) * t to p.y1 + (p.y2 - p.y1) * t + p.bow * 3 * t * (1 - t) }
            val a = at(i); val b = at(i + 1); toLine(a.first, a.second, b.first, b.second)
        }
        is Ink -> (0..max(0, p.xs.size - 2)).minOf { i -> val j = min(i + 1, p.xs.size - 1); toLine(p.xs[i], p.ys[i], p.xs[j], p.ys[j]) }
        else -> box(p).let { hypot(max(0f, max(it[0] - x, x - it[2])), max(0f, max(it[1] - y, y - it[3]))) }
    }
}

/** Contornos dos glifos do Bravura que a borracha alcança, em décimos de espaço. */
private val BOXES = ("""
    E047:0,-31,22,1 E048:0,-36,38,6 E050:0,-44,27,26 E052:0,-44,27,35 E053:0,-53,27,26 E062:0,-10,27,25 E064:0,-10,27,30 E065:0,-20,27,25 E05C:0,-20,28,20 E05D:0,-20,28,30 E069:0,-10,15,10 E08A:0,-10,17,10 E08B:0,-14,17,14 E080:1,-10,18,10
    E081:1,-10,13,10 E082:1,-10,17,10 E083:1,-10,16,10 E084:1,-10,18,10 E085:1,-10,15,10 E086:1,-10,17,10 E087:1,-10,17,10 E088:1,-10,17,10 E089:1,-10,17,10 E0A2:0,-5,17,5 E0A3:0,-5,12,5 E0A4:0,-5,12,5
    E0A9:0,-5,12,5 E1E7:0,-2,4,2 E240:0,0,11,32 E241:0,-32,12,1 E242:0,0,11,33 E243:0,-32,12,0 E244:0,-6,10,32 E245:0,-32,11,7 E246:0,-14,10,32 E247:0,-32,11,15 E260:0,-18,9,7 E261:0,-14,7,13
    E262:0,-14,10,14 E263:0,-5,10,5 E264:0,-17,16,7 E4A0:0,-10,14,0 E4A1:0,0,14,10 E4A2:0,-3,3,0 E4A3:0,0,3,3 E4A4:0,-2,14,0 E4A5:0,0,14,2 E4A6:0,-12,4,0 E4A7:0,0,4,12 E4AC:0,-10,9,0
    E4AD:0,0,9,10 E4C0:0,-13,24,0 E4C1:0,0,24,13 E566:0,-16,21,0 E4E3:0,0,11,5 E4E4:0,-6,11,0 E4E5:0,-15,11,15 E4E6:0,-7,10,10 E4E7:0,-7,13,20 E4E8:0,-17,15,20 E4E9:0,-17,17,30 E520:-4,-11,15,6
    E522:-6,-18,15,6 E52A:-4,-11,43,6 E52B:-3,-11,29,6 E52C:-1,-11,33,6 E52D:-1,-17,33,7 E52F:-5,-18,24,6 E530:-6,-18,33,6 E534:-6,-18,25,6 E536:0,-18,24,6 E539:0,-18,29,6 E880:0,-15,13,0 E881:0,-15,10,0
    E882:0,-15,13,0 E883:0,-15,12,0 E884:0,-15,13,0 E885:0,-15,13,0 E886:0,-15,13,0 E887:1,-15,13,0 E888:0,-15,13,0 E889:0,-15,13,0
""").trim().split(Regex("\\s+")).associate { e -> val (cp, b) = e.split(":"); cp.toInt(16) to b.split(",").map { it.toInt() / 10f }.toFloatArray() }
