package app.pautas.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Ticks por semínima. Divisível por 2^5·3²·5·7: fusas de tercina, quintina e septina são exatas. */
const val TPQ = 10080

@Serializable
enum class Base(val ticks: Int, val flags: Int, val xml: String) {
    WHOLE(TPQ * 4, 0, "whole"), HALF(TPQ * 2, 0, "half"), QUARTER(TPQ, 0, "quarter"),
    EIGHTH(TPQ / 2, 1, "eighth"), N16(TPQ / 4, 2, "16th"), N32(TPQ / 8, 3, "32nd"), N64(TPQ / 16, 4, "64th");

    val shorter get() = entries.getOrNull(ordinal + 1)
}

/** [actual] figuras no tempo de [normal]; [id] agrupa os eventos da mesma quiáltera. */
@Serializable
data class Tuplet(val actual: Int, val normal: Int, val id: Long)

@Serializable
data class Duration(val base: Base, val dots: Int = 0, val tuplet: Tuplet? = null) {
    val ticks: Int
        get() {
            val t = base.ticks * 2 - (base.ticks shr dots)
            return if (tuplet == null) t else t * tuplet.normal / tuplet.actual
        }

    companion object {
        private val plain = Base.entries.flatMap { b -> listOf(Duration(b, 1), Duration(b)) }.sortedByDescending { it.ticks }

        /** Decompõe [ticks] em figuras simples ou pontuadas; o resto menor que uma semifusa é descartado. */
        fun split(ticks: Int): List<Duration> {
            var left = ticks
            return buildList {
                for (d in plain) while (left >= d.ticks) { add(d); left -= d.ticks }
            }
        }
    }
}

/** Altura escrita. [step]: 0 = Dó … 6 = Si. */
@Serializable
data class Pitch(val step: Int, val octave: Int, val alter: Int = 0) : Comparable<Pitch> {
    val diatonic get() = octave * 7 + step
    val midi get() = (octave + 1) * 12 + SEMIS[step] + alter
    override fun compareTo(other: Pitch) = compareValuesBy(this, other, { it.diatonic }, { it.alter })

    companion object {
        val SEMIS = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        fun ofDiatonic(d: Int, alter: Int = 0) = Pitch(d.mod(7), d.floorDiv(7), alter)

        /** Grafia mais simples de uma nota MIDI na armadura [key]. */
        fun ofMidi(midi: Int, key: Int = 0): Pitch {
            val pc = midi.mod(12)
            val s = SEMIS.indexOf(pc)
            if (s >= 0 && keyAlter(s, key) == 0) return Pitch(s, midi / 12 - 1)
            for (st in 0..6) {
                val a = keyAlter(st, key)
                if (a != 0 && (SEMIS[st] + a).mod(12) == pc) return Pitch(st, (midi - a) / 12 - 1, a)
            }
            if (s >= 0) return Pitch(s, midi / 12 - 1)
            val a = if (key < 0) -1 else 1
            return Pitch(SEMIS.indexOf((pc - a).mod(12)), (midi - a) / 12 - 1, a)
        }
    }
}

/** Alteração que a armadura [key] (quintas; negativo = bemóis) impõe ao grau [step]. */
fun keyAlter(step: Int, key: Int): Int {
    val sharpOrder = intArrayOf(3, 0, 4, 1, 5, 2, 6).indexOf(step)
    return if (key > 0 && sharpOrder < key) 1 else if (key < 0 && 6 - sharpOrder < -key) -1 else 0
}

/** [tie]: ligada à mesma altura do evento seguinte. */
@Serializable
data class Note(val pitch: Pitch, val tie: Boolean = false)

@Serializable
enum class Articulation(val xml: String) {
    STACCATO("staccato"), TENUTO("tenuto"), ACCENT("accent"), MARCATO("strong-accent"), STACCATISSIMO("staccatissimo"),
    FERMATA("fermata"), TRILL("trill-mark"),
}

@Serializable
enum class Dynamic(val velocity: Int) {
    PPP(22), PP(34), P(48), MP(62), MF(76), F(92), FF(108), FFF(122), SF(112), SFZ(116), FP(96);

    val xml get() = name.lowercase()
}

/** Nota, acorde ou (sem [notes]) pausa. */
@Serializable
data class Event(
    val id: Long,
    val dur: Duration,
    val notes: List<Note> = emptyList(),
    val articulations: Set<Articulation> = emptySet(),
    val dynamic: Dynamic? = null,
    val text: String? = null,
    /** Apoggiaturas antes da nota, na ordem em que soam. */
    val graces: List<Pitch> = emptyList(),
    /** Uma sílaba por estrofe. "-" no fim: a palavra continua na próxima; "_": a sílaba anterior se prolonga até aqui. */
    val lyrics: List<String> = emptyList(),
    /** Traços de trêmulo na haste: a nota se repete em colcheias, semicolcheias ou fusas. */
    val tremolo: Int = 0,
) {
    val isRest get() = notes.isEmpty()
    val ticks get() = dur.ticks
}

enum class Sign(val label: String, val xml: String, internal val pitch: Int, val usual: Int) {
    G("Sol", "G", 32, 2), F("Fá", "F", 24, 4), C("Dó", "C", 28, 3), PERCUSSION("Percussão", "percussion", 32, 2)
}

/** [line]: linha da pauta (1 = de baixo) onde fica a nota de referência do sinal. [octave]: -1 e 1 são as claves oitavadas (8 embaixo ou em cima). */
@Serializable(ClefName::class)
data class Clef(val sign: Sign, val line: Int = sign.usual, val octave: Int = 0) {
    /** Altura diatônica da nota de referência. */
    val diatonic get() = sign.pitch + 7 * octave

    /** Altura diatônica da linha superior. */
    val top get() = diatonic + (5 - line) * 2

    companion object {
        val TREBLE = Clef(Sign.G); val BASS = Clef(Sign.F); val ALTO = Clef(Sign.C); val TENOR = Clef(Sign.C, 4)
        val TREBLE_8VB = Clef(Sign.G, octave = -1); val PERCUSSION = Clef(Sign.PERCUSSION)
    }
}

/** As seis claves das primeiras versões continuam com o nome que tinham nos arquivos; as outras viram, por exemplo, "C1" ou "F4-1". */
private object ClefName : KSerializer<Clef> {
    private val old = mapOf("TREBLE" to Clef.TREBLE, "BASS" to Clef.BASS, "ALTO" to Clef.ALTO, "TENOR" to Clef.TENOR, "TREBLE_8VB" to Clef.TREBLE_8VB, "PERCUSSION" to Clef.PERCUSSION)
    override val descriptor = PrimitiveSerialDescriptor("Clef", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Clef) =
        encoder.encodeString(old.entries.firstOrNull { it.value == value }?.key ?: "${value.sign}${value.line}${if (value.octave == 0) "" else "${value.octave}"}")
    override fun deserialize(decoder: Decoder): Clef { val s = decoder.decodeString()
        return old[s] ?: Regex("([GFC])([1-5])(-?1)?").matchEntire(s)?.destructured?.let { (g, l, o) -> Clef(Sign.valueOf(g), l.toInt(), o.toIntOrNull() ?: 0) } ?: throw SerializationException("Clave desconhecida: $s") }
}

/** Clave nova no meio do compasso, [tick] depois do início dele; vale até a próxima mudança, em todas as vozes da pauta. */
@Serializable
data class ClefChange(val tick: Int, val clef: Clef)

@Serializable
enum class SpanType(val octave: Int = 0) { SLUR, CRESCENDO, DIMINUENDO, OTTAVA_UP(1), OTTAVA_DOWN(-1);
    val wedge get() = this == CRESCENDO || this == DIMINUENDO
}

/** Ligadura de expressão, garfo de dinâmica ou linha de oitava (vale para todas as vozes; as alturas guardadas são as que soam) entre dois eventos da mesma pauta. */
@Serializable
data class Span(val type: SpanType, val start: Long, val end: Long)

@Serializable
data class TimeSig(val beats: Int, val unit: Int, val symbol: Boolean = false) {
    val ticks get() = TPQ * 4 / unit * beats
    val compound get() = unit >= 8 && beats % 3 == 0 && beats > 3

    /** Duração de um tempo (pulso) para barras de ligação e metrônomo. */
    val beat get() = when {
        compound || (unit == 8 && beats == 3) -> TPQ * 4 / unit * 3
        unit == 2 -> TPQ * 2
        else -> TPQ
    }
}

@Serializable
enum class Barline { NORMAL, DOUBLE, FINAL }

/** Salto no fim do compasso: ao começo (D.C.) ou ao segno (D.S.), e dali até o fim, o Fine ou o "para a coda". */
@Serializable
enum class Jump(val label: String, val segno: Boolean) {
    DC("D.C.", false), DC_FINE("D.C. al Fine", false), DC_CODA("D.C. al Coda", false), DS("D.S.", true), DS_FINE("D.S. al Fine", true), DS_CODA("D.S. al Coda", true);
    val coda get() = this == DC_CODA || this == DS_CODA
}

/** Informações de compasso comuns a todas as pautas. `null` = igual ao compasso anterior. */
@Serializable
data class Measure(
    val time: TimeSig? = null,
    /** Armadura em som real (quintas). */
    val key: Int? = null,
    /** Semínimas por minuto. */
    val bpm: Double? = null,
    val tempoText: String? = null,
    val repeatStart: Boolean = false,
    val repeatEnd: Boolean = false,
    val volta: Int? = null,
    val barline: Barline = Barline.NORMAL,
    /** Duração real quando difere da fórmula (anacruse). */
    val length: Int? = null,
    /** Segno e coda ficam no começo do compasso; os outros três, no fim. */
    val segno: Boolean = false,
    val coda: Boolean = false,
    val toCoda: Boolean = false,
    val fine: Boolean = false,
    val jump: Jump? = null,
    /** Quanto a pessoa alargou o compasso, em passos de um quarto da largura. */
    val wide: Int = 0,
    /** Letra de ensaio no começo do compasso. */
    val rehearsal: String? = null,
    /** Colcheias tocadas em suingue (longa e curta) a partir daqui. */
    val swing: Boolean? = null,
)

/** Conteúdo de um compasso em uma pauta. As vozes podem estar incompletas: o que falta soa como pausa. */
@Serializable
data class Bar(val voices: List<List<Event>> = listOf(emptyList()), /** Clave nova já no início. */ val clef: Clef? = null, /** Claves no meio, em ordem. */ val changes: List<ClefChange> = emptyList(), /** Cifras acima da pauta, em ordem. */ val chords: List<ChordAt> = emptyList()) {
    val isEmpty get() = voices.all { it.isEmpty() }
}

@Serializable
data class Staff(val clef: Clef, val bars: List<Bar>, val spans: List<Span> = emptyList()) {
    /** Clave vigente no início de cada compasso. */
    @Transient
    val clefs: List<Clef> = buildList { var c = clef; for (b in bars) { c = b.clef ?: c; add(c); c = b.changes.lastOrNull()?.clef ?: c } }

    /** Clave vigente [tick] depois do início do compasso [m]. */
    fun clefAt(m: Int, tick: Int): Clef = bars[m].changes.lastOrNull { it.tick <= tick }?.clef ?: clefs[m]

    /** Trechos sob linha de oitava: início e fim, com o fim incluído. */
    private val octaves by lazy {
        if (spans.none { it.type.octave != 0 }) emptyList() else {
            val at = HashMap<Long, Long>()
            bars.forEachIndexed { m, b -> for (v in b.voices) { var t = 0; for (e in v) { at[e.id] = place(m, t); t += e.ticks } } }
            spans.filter { it.type.octave != 0 }.mapNotNull { s -> Triple(at[s.start] ?: return@mapNotNull null, at[s.end] ?: return@mapNotNull null, s) }
        }
    }
    fun ottavaAt(m: Int, tick: Int): Span? = place(m, tick).let { p -> octaves.firstOrNull { p >= it.first && p <= it.second }?.third }

    /** Altura diatônica que fica na linha de cima da pauta nesse instante. */
    fun topAt(m: Int, tick: Int) = clefAt(m, tick).top + 7 * (ottavaAt(m, tick)?.type?.octave ?: 0)

    private fun place(m: Int, t: Int) = m.toLong() shl 32 or t.toLong()
}

@Serializable
data class Part(
    val id: Long,
    val instrument: String,
    val name: String,
    val staves: List<Staff>,
    val volume: Float = 0.8f,
    val pan: Float = 0.5f,
    val mute: Boolean = false,
    val solo: Boolean = false,
) {
    val inst get() = Instrument.byId(instrument)
}

/** Anotação livre, presa a um compasso da pauta: [xs] a partir do início do compasso, [ys] a partir da linha de cima. */
@Serializable
data class Drawing(val id: Long, val part: Long, val staff: Int, val measure: Int, val xs: List<Float>, val ys: List<Float>, /** Uma das canetas de [Pen]. */ val pen: Pen = Pen.BLUE)

@Serializable
enum class Pen(val label: String) { BLUE("Azul"), RED("Vermelho"), MARKER("Marca-texto") }

@Serializable
data class Score(
    val title: String = "",
    val composer: String = "",
    val measures: List<Measure>,
    val parts: List<Part>,
    /** Altura de um espaço da pauta impressa, em mm. */
    val spaceMm: Float = 1.75f,
    val landscape: Boolean = false,
    val version: Int = 1,
    /** Partitura em som real: as alturas dos instrumentos transpositores estão guardadas como soam. */
    val concert: Boolean = false,
    val drawings: List<Drawing> = emptyList(),
    /** Repete entre parênteses, no compasso seguinte, o acidente que deixou de valer. */
    val courtesy: Boolean = true,
) {
    @Transient
    val times: List<TimeSig> = measures.runningFold(TimeSig(4, 4)) { t, m -> m.time ?: t }.drop(1)

    @Transient
    val keys: List<Int> = measures.runningFold(0) { k, m -> m.key ?: k }.drop(1)

    @Transient
    val swings: List<Boolean> = measures.runningFold(false) { s, m -> m.swing ?: s }.drop(1)

    /** Só os primeiros [n] compassos, para mostrar o começo sem gravar a obra inteira. */
    fun start(n: Int): Score = if (n >= measures.size) this else copy(measures = measures.take(n), drawings = drawings.filter { it.measure < n }, parts = parts.map { p -> p.copy(staves = p.staves.map { it.copy(bars = it.bars.take(n)) }) })

    /** Capacidade do compasso em ticks. */
    fun capacity(m: Int) = measures[m].length ?: times[m].ticks

    /** Lugares para cifras no compasso [m], dos tempos e figuras às divisões cada vez menores: não há limite de cifras por compasso. */
    fun chordGrid(part: Int, staff: Int, m: Int): List<List<Int>> {
        val cap = capacity(m); val beat = times[m].beat
        val first = (bar(part, staff, m).voices.flatMap { v -> v.runningFold(0) { t, e -> t + e.ticks } } + (0 until cap step beat)).filter { it < cap }.distinct().sorted()
        val steps = generateSequence(if (beat == TPQ * 12 / times[m].unit) beat / 3 else beat / 2) { it / 2 }.takeWhile { it >= TPQ / 16 }
        return listOf(first) + steps.map { (0 until cap step it).toList() }
    }

    /** Os tempos, as figuras e a primeira divisão; as menores só quando o resto está ocupado. */
    fun chordPlaces(part: Int, staff: Int, m: Int): List<Int> { val taken = bar(part, staff, m).chords.map { it.tick }; val g = chordGrid(part, staff, m)
        return g.runningReduce { a, b -> (a + b).distinct().sorted() }.drop(1).let { l -> l.firstOrNull { p -> p.any { it !in taken } } ?: l.last() } }

    /** Lugar livre para mais uma cifra: de preferência depois de [tick] e num tempo. */
    fun nextChord(part: Int, staff: Int, m: Int, tick: Int): Int? { val taken = bar(part, staff, m).chords.map { it.tick }; val g = chordGrid(part, staff, m).map { l -> l.filter { it !in taken } }
        return g[0].firstOrNull { it > tick } ?: g[0].firstOrNull() ?: g.firstNotNullOfOrNull { l -> l.firstOrNull { it > tick } } ?: g.firstNotNullOfOrNull { it.firstOrNull() } }

    fun writtenKey(part: Part, m: Int) = if (concert && !part.inst.drums) keys[m] else part.inst.writtenKey(keys[m])

    /** Nota MIDI que soa. */
    fun sounding(part: Part, p: Pitch) = if (concert && part.inst.transposing) p.midi else part.inst.sounding(p)

    /** Passa a partitura para som real ou de volta às alturas escritas. Instrumentos que só mudam de oitava ficam como estão. */
    fun inConcert(on: Boolean): Score = if (on == concert) this else copy(concert = on, parts = parts.map { p ->
        if (!p.inst.transposing) p else { val d = if (on) 1 else -1
            p.copy(staves = p.staves.map { st -> st.copy(bars = st.bars.mapIndexed { m, b ->
                val written = p.inst.writtenKey(keys[m]); val key = if (on) keys[m] else written
                // armadura trocada pela enarmônica: a grafia segue a nova
                val same = keyFits(p.inst, keys[m], written)
                fun move(q: Pitch): Pitch { val midi = q.midi + d * p.inst.semis; val n = Pitch.ofDiatonic(q.diatonic + d * p.inst.steps); val a = midi - n.midi
                    return if (same && a in -2..2) n.copy(alter = a) else Pitch.ofMidi(midi, key) }
                b.copy(voices = b.voices.map { v -> v.map { e -> e.copy(notes = e.notes.map { it.copy(pitch = move(it.pitch)) }.sortedBy { it.pitch }, graces = e.graces.map(::move)) } }, chords = b.chords.map { it.copy(text = Chords.map(it.text, ::move)) })
            }) }) }
    })

    private fun keyFits(i: Instrument, key: Int, written: Int) = (0..6).all { s -> val n = Pitch(s, 4, keyAlter(s, written)); val r = Pitch.ofDiatonic(n.diatonic + i.steps)
        n.midi + i.semis == r.midi + keyAlter(r.step, key) }
}

/** Endereço de um evento. */
data class Loc(val part: Int, val staff: Int, val measure: Int, val voice: Int, val index: Int)

fun Score.bar(p: Int, s: Int, m: Int) = parts[p].staves[s].bars[m]
fun Score.voice(l: Loc): List<Event> = bar(l.part, l.staff, l.measure).voices.getOrElse(l.voice) { emptyList() }
fun Score.event(l: Loc): Event = voice(l)[l.index]

/** Todos os eventos com seus endereços, em ordem de pauta, compasso e voz. */
fun Score.locate(): Sequence<Pair<Loc, Event>> = sequence {
    parts.forEachIndexed { p, part ->
        part.staves.forEachIndexed { s, st ->
            st.bars.forEachIndexed { m, b ->
                b.voices.forEachIndexed { v, evs -> evs.forEachIndexed { i, e -> yield(Loc(p, s, m, v, i) to e) } }
            }
        }
    }
}

/** Completa com pausas as vozes incompletas (usado ao exportar). Compassos vazios continuam vazios. */
fun Score.completed(newId: () -> Long): Score = copy(parts = parts.map { part ->
    part.copy(staves = part.staves.map { st ->
        st.copy(bars = st.bars.mapIndexed { m, b ->
            if (b.isEmpty) b else b.copy(voices = b.voices.map { v ->
                if (v.isEmpty()) v else v + restsAt(v.sumOf { it.ticks }, capacity(m), newId)
            })
        })
    })
})

/** Pausas de [from] até [to], das menores para as maiores, como se escreve depois de notas. */
fun restsAt(from: Int, to: Int, newId: () -> Long): List<Event> {
    val durs = Base.entries.map { Duration(it) } + Base.entries.map { Duration(it, 1) }
    durs.firstOrNull { it.ticks == to - from }?.let { return listOf(Event(newId(), it)) }
    var left = to - from
    val out = mutableListOf<Event>()
    for (b in Base.entries) while (left >= b.ticks) { out += Event(newId(), Duration(b)); left -= b.ticks }
    return out.reversed()
}
