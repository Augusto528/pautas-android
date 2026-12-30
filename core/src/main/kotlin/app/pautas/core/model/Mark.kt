package app.pautas.core.model

/** Símbolo da partitura que se apaga sozinho, como a borracha o vê. */
sealed interface Mark {
    /** Sinal que pertence à figura [id]. */
    sealed interface OfEvent : Mark { val id: Long }
    /** Nota, acorde ou pausa por inteiro. */
    data class Whole(override val id: Long) : OfEvent
    /** Uma cabeça do acorde. */
    data class Head(override val id: Long, val diatonic: Int) : OfEvent
    data class Accidental(override val id: Long, val diatonic: Int) : OfEvent
    data class Dot(override val id: Long) : OfEvent
    data class Art(override val id: Long, val a: Articulation) : OfEvent
    data class Dyn(override val id: Long) : OfEvent
    data class Words(override val id: Long) : OfEvent
    data class Tie(override val id: Long, val diatonic: Int) : OfEvent
    data class Grace(override val id: Long, val index: Int) : OfEvent
    data class Lyric(override val id: Long, val verse: Int) : OfEvent
    data class Tremolo(override val id: Long) : OfEvent
    /** Quiáltera de que [id] faz parte. */
    data class Group(override val id: Long) : OfEvent
    /** Bandeirola ou barra de ligação: uma a menos em cada figura. */
    data class Flag(val ids: List<Long>) : Mark
    data class Line(val span: Span) : Mark
    data class ClefAt(val part: Int, val staff: Int, val measure: Int, val tick: Int) : Mark
    data class Chord(val part: Int, val staff: Int, val measure: Int, val tick: Int) : Mark
    data class Drawn(val id: Long) : Mark
    data class Key(val measure: Int) : Mark
    data class Time(val measure: Int) : Mark
    /** Barra no fim do compasso, com a repetição que houver. */
    data class Bar(val measure: Int) : Mark
    data class Repeat(val measure: Int) : Mark
    /** Segno ou coda no começo do compasso. */
    data class Sign(val measure: Int, val coda: Boolean) : Mark
    data class Rehearsal(val measure: Int) : Mark
    /** Fine, "para a coda" e salto no fim do compasso. */
    data class Jump(val measure: Int) : Mark
}
