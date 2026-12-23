package app.pautas.core.layout

import app.pautas.core.model.Clef
import app.pautas.core.model.Loc
import app.pautas.core.model.Sign

/** Primitivas de desenho em espaços de pauta, y para baixo. [ref] = id do evento (0 = nenhum). */
sealed class Prim(val ref: Long) {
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

class Layout(val pages: List<Page>, val systems: List<SystemPos>, val events: Map<Long, EventPos>, val clefs: List<ClefPos>) {
    /** Clave que vale em [x] na pauta [sp] do sistema [sys]: a última desenhada à esquerda. */
    fun clefAt(sys: SystemPos, sp: StaffPos, x: Float): Clef = clefs.filter { it.page == sys.page && it.staffY == sp.y && it.part == sp.part && it.staff == sp.staff }.let { l -> l.lastOrNull { it.x + it.scale * 1.3f <= x } ?: l.first() }.clef

    /** Clave sob o ponto. */
    fun clefHit(page: Int, x: Float, y: Float) = clefs.firstOrNull { it.page == page && x > it.x - .3f && x < it.x + 2.7f * it.scale + .3f && y > it.staffY - 1 && y < it.staffY + 5 }

    fun systemOf(measure: Int) = systems.firstOrNull { measure <= it.measures.last().index }

    /** Pauta mais próxima do ponto. */
    fun staffAt(page: Int, y: Float): Pair<SystemPos, StaffPos>? = systems.filter { it.page == page }
        .flatMap { s -> s.staves.map { s to it } }.minByOrNull { (_, st) -> kotlin.math.abs(y - (st.y + 2)) }
}

object Smufl {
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
        0xE4E5 -> 1.5f; in 0xE240..0xE24F -> if (cp % 2 == 0) .1f else 3.2f; in 0xE520..0xE54F -> 1.1f; 0xE4C0 -> 1.4f; 0xE566 -> 1.6f
        else -> 1f
    }
    fun below(cp: Int) = when (cp) {
        0xE050, 0xE053 -> 2.6f; 0xE052 -> 3.5f; 0xE062, 0xE065 -> 2.5f; 0xE064 -> 3.5f; 0xE05C -> 2f; 0xE05D -> 3f; 0xE260, 0xE264 -> .7f; 0xE261, 0xE262 -> 1.4f
        0xE4E5 -> 1.5f; in 0xE240..0xE24F -> if (cp % 2 == 0) 3.2f else .1f; in 0xE520..0xE54F -> .6f
        else -> if (cp in 0xE4A0..0xE4C1) .1f else 1f
    }
}
