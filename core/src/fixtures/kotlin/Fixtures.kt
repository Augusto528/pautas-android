package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.model.*

class Ids(var n: Long = 0) : () -> Long { override fun invoke() = ++n }

/** "c4 q" → dó4 semínima; "c4+e4" acorde; "r" pausa; w h q e s t; ponto "."; # e b depois do nome. */
fun parse(s: String, id: () -> Long): List<Event> = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { tok ->
    val (n, d) = tok.split(":")
    val base = mapOf('w' to Base.WHOLE, 'h' to Base.HALF, 'q' to Base.QUARTER, 'e' to Base.EIGHTH, 's' to Base.N16, 't' to Base.N32)[d[0]]!!
    val notes = if (n == "r") emptyList() else n.split("+").map { p ->
        val m = Regex("([a-g])(#*|b*)(\\d)").matchEntire(p)!!.groupValues
        Note(Pitch("cdefgab".indexOf(m[1]), m[3].toInt(), if (m[2].startsWith("#")) m[2].length else -m[2].length))
    }.sortedBy { it.pitch }
    Event(id(), Duration(base, d.count { it == '.' }), notes)
}

fun Score.fill(part: Int, staff: Int, bars: List<String>, id: () -> Long, voice: Int = 0): Score = copy(parts = parts.mapIndexed { p, pt ->
    if (p != part) pt else pt.copy(staves = pt.staves.mapIndexed { s, st ->
        if (s != staff) st else st.copy(bars = st.bars.mapIndexed { i, b ->
            if (i >= bars.size) b else b.copy(voices = (b.voices + List(2) { emptyList() }).take(maxOf(b.voices.size, voice + 1)).mapIndexed { v, old -> if (v == voice) parse(bars[i], id) else old })
        })
    })
})

/** Partitura que exercita a maior parte da notação. */
fun sample(ids: Ids = Ids()): Score {
    val ed = Edits(ids)
    var s = ed.newScore("Estudo nº 1", "A. Compositor", listOf("flute", "clarinet", "piano", "cello"), TimeSig(4, 4), -2, 96.0, 12)
    s = s.fill(0, 0, listOf("d5:q f5:e g5:e bb5:h", "a5:s g5:s f5:s eb5:s d5:e. c5:s bb4:h", "f#5:q g5:q r:h", "c6:e d6:e eb6:e d6:e c6:w".replace("c6:w", "c6:h"), "bb5:w"), ids)
    s = s.fill(1, 0, listOf("e4:h g4:h", "c5:q b4:q a4:h", "r:q c5+e5:q c5+d5+g5:h"), ids)
    s = s.fill(2, 0, listOf("bb4+d5+f5:q bb4+d5+f5:q r:e d5:e f5:q", "c5:t d5:t eb5:t f5:t g5:e a5:q b5:h", "c5+d5:h f#4+c#5:h"), ids)
    s = s.fill(2, 0, listOf("", "e4:h d4:h"), ids, 1)
    s = s.fill(2, 1, listOf("bb2:h f3:h", "g2:w", "c3+g3:h d3:h"), ids)
    s = s.fill(3, 0, listOf("bb2:h. c3:q", "c3:w", "d3:w", "d3:q. e3:e f3:h"), ids)
    fun id(p: Int, st: Int, m: Int, i: Int) = s.bar(p, st, m).voices[0][i].id
    s = ed.setDynamic(s, setOf(id(0, 0, 0, 0)), Dynamic.MF)
    s = ed.toggleSpan(s, setOf(id(0, 0, 0, 0), id(0, 0, 0, 3)), SpanType.SLUR)
    s = ed.toggleArticulation(s, setOf(id(0, 0, 1, 0), id(0, 0, 1, 1)), Articulation.STACCATO)
    s = ed.toggleArticulation(s, setOf(id(0, 0, 2, 0)), Articulation.ACCENT)
    s = ed.toggleArticulation(s, setOf(id(0, 0, 4, 0)), Articulation.FERMATA)
    s = ed.setText(s, id(0, 0, 2, 0), "dolce")
    s = ed.toggleTie(s, setOf(id(3, 0, 1, 0)).let { setOf(id(3, 0, 2, 0)) })
    s = ed.toggleSpan(s, setOf(id(3, 0, 0, 0), id(3, 0, 1, 0)), SpanType.CRESCENDO)
    val trip = parse("bb4:e c5:e d5:e", ids)
    s = s.copy(parts = s.parts) // tercina no compasso 4 do clarinete
    trip.forEachIndexed { i, e -> s = ed.insert(s, Loc(1, 0, 3, 0, i), e) }
    s = ed.toggleTuplet(s, trip.map { it.id }.toSet(), 3, 2)
    s = ed.toggleGrace(s, id(0, 0, 0, 0), Pitch(2, 5, -1)); s = ed.toggleGrace(s, id(2, 0, 0, 1), Pitch(0, 5)); s = ed.toggleGrace(s, id(2, 0, 0, 1), Pitch(1, 5, 1))
    s = ed.setLyrics(s, id(1, 0, 0, 0), 0, "Can-ta _ co-ra-ção"); s = ed.setLyrics(s, id(1, 0, 0, 0), 1, "Vem * ver")
    s = ed.toggleSpan(s, setOf(id(0, 0, 3, 0), id(0, 0, 4, 0)), SpanType.OTTAVA_UP)
    s = ed.draw(s, 3, 0, 2, listOf(1f, 3f, 5f), listOf(6f, 7f, 6f))
    s = ed.setKey(s, 5, 2)
    s = ed.setTime(s, 6, TimeSig(6, 8))
    s = ed.setClef(s, 3, 0, 4, Clef.TENOR)
    s = ed.setClef(s, 3, 0, 1, Clef(Sign.C, 2), 2 * TPQ)
    s = ed.setClef(s, 3, 0, 2, Clef(Sign.F, 3))
    s = ed.setClef(s, 0, 0, 1, Clef(Sign.G, octave = 1), TPQ)
    return ed.editMeasure(s, 7) { it.copy(repeatStart = true) }.let { ed.editMeasure(it, 8) { m -> m.copy(repeatEnd = true, volta = 1) } }
}
