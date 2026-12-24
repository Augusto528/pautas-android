package app.pautas.core.model

enum class Family(val label: String) {
    WOODWIND("Madeiras"), BRASS("Metais"), PERCUSSION("Percussão"), PLUCKED("Cordas dedilhadas"),
    KEYBOARD("Teclas"), VOICE("Vozes"), STRINGS("Cordas"),
}

/**
 * [semis]/[steps]: som real menos escrito, em semitons e graus (clarinete em Si♭ = -2, -1).
 * [program]: timbre General MIDI (0–127). [low]..[high]: extensão em som real (MIDI).
 */
class Instrument(
    val id: String, val label: String, val abbr: String, val family: Family, val program: Int,
    val clefs: List<Clef>, val low: Int, val high: Int, val semis: Int = 0, val steps: Int = 0,
) {
    val drums get() = clefs[0] == Clef.PERCUSSION
    /** Muda de nota, e não só de oitava. */
    val transposing get() = !drums && semis % 12 != 0

    /** Armadura escrita para a armadura real [key]. */
    fun writtenKey(key: Int) = if (drums) 0 else writtenKey(key, semis)

    /** Nota MIDI que soa para a altura escrita [p]. */
    fun sounding(p: Pitch) = if (drums) drumKey(p) else p.midi + semis

    companion object {
        fun writtenKey(key: Int, semis: Int): Int {
            val shift = (-semis * 7).mod(12).let { if (it > 6) it - 12 else it }
            return (key + shift).let { if (it > 7) it - 12 else if (it < -7) it + 12 else it }
        }

        private val T = listOf(Clef.TREBLE)
        private val B = listOf(Clef.BASS)
        private val GRAND = listOf(Clef.TREBLE, Clef.BASS)
        private val DR = listOf(Clef.PERCUSSION)

        /** Na ordem de partitura orquestral. */
        val all = listOf(
            Instrument("piccolo", "Flautim", "Ftm.", Family.WOODWIND, 72, T, 74, 108, 12, 7),
            Instrument("flute", "Flauta", "Fl.", Family.WOODWIND, 73, T, 59, 98),
            Instrument("oboe", "Oboé", "Ob.", Family.WOODWIND, 68, T, 58, 93),
            Instrument("english-horn", "Corne inglês", "C. ing.", Family.WOODWIND, 69, T, 52, 81, -7, -4),
            Instrument("clarinet", "Clarinete em Si♭", "Cl.", Family.WOODWIND, 71, T, 50, 94, -2, -1),
            Instrument("bass-clarinet", "Clarone em Si♭", "Clar.", Family.WOODWIND, 71, T, 34, 75, -14, -8),
            Instrument("bassoon", "Fagote", "Fg.", Family.WOODWIND, 70, B, 34, 75),
            Instrument("soprano-sax", "Sax soprano", "Sx. S.", Family.WOODWIND, 64, T, 56, 88, -2, -1),
            Instrument("alto-sax", "Sax alto", "Sx. A.", Family.WOODWIND, 65, T, 49, 81, -9, -5),
            Instrument("tenor-sax", "Sax tenor", "Sx. T.", Family.WOODWIND, 66, T, 44, 76, -14, -8),
            Instrument("baritone-sax", "Sax barítono", "Sx. B.", Family.WOODWIND, 67, T, 36, 69, -21, -12),
            Instrument("horn", "Trompa em Fá", "Tpa.", Family.BRASS, 60, T, 34, 77, -7, -4),
            Instrument("trumpet", "Trompete em Si♭", "Tpt.", Family.BRASS, 56, T, 52, 84, -2, -1),
            Instrument("trombone", "Trombone", "Tbn.", Family.BRASS, 57, B, 34, 77),
            Instrument("euphonium", "Bombardino", "Bomb.", Family.BRASS, 58, B, 34, 72),
            Instrument("tuba", "Tuba", "Tb.", Family.BRASS, 58, B, 24, 65),
            Instrument("timpani", "Tímpanos", "Timp.", Family.PERCUSSION, 47, B, 38, 57),
            Instrument("glockenspiel", "Glockenspiel", "Glock.", Family.PERCUSSION, 9, T, 79, 108, 24, 14),
            Instrument("xylophone", "Xilofone", "Xil.", Family.PERCUSSION, 13, T, 65, 108, 12, 7),
            Instrument("vibraphone", "Vibrafone", "Vib.", Family.PERCUSSION, 11, T, 53, 89),
            Instrument("marimba", "Marimba", "Mar.", Family.PERCUSSION, 12, GRAND, 36, 96),
            Instrument("drums", "Bateria", "Bat.", Family.PERCUSSION, 0, DR, 0, 127),
            Instrument("harp", "Harpa", "Hpa.", Family.PLUCKED, 46, GRAND, 23, 103),
            Instrument("guitar", "Violão", "Vlão.", Family.PLUCKED, 24, listOf(Clef.TREBLE_8VB), 40, 83),
            Instrument("electric-guitar", "Guitarra", "Guit.", Family.PLUCKED, 27, listOf(Clef.TREBLE_8VB), 40, 88),
            Instrument("electric-bass", "Baixo elétrico", "Bx.", Family.PLUCKED, 33, B, 28, 67, -12, -7),
            Instrument("piano", "Piano", "Pno.", Family.KEYBOARD, 0, GRAND, 21, 108),
            Instrument("organ", "Órgão", "Órg.", Family.KEYBOARD, 19, GRAND, 24, 108),
            Instrument("soprano", "Soprano", "S.", Family.VOICE, 52, T, 60, 84),
            Instrument("alto", "Contralto", "A.", Family.VOICE, 52, T, 53, 77),
            Instrument("tenor", "Tenor", "T.", Family.VOICE, 52, listOf(Clef.TREBLE_8VB), 48, 72),
            Instrument("bass", "Baixo", "B.", Family.VOICE, 52, B, 40, 64),
            Instrument("violin", "Violino", "Vln.", Family.STRINGS, 40, T, 55, 103),
            Instrument("viola", "Viola", "Vla.", Family.STRINGS, 41, listOf(Clef.ALTO), 48, 91),
            Instrument("cello", "Violoncelo", "Vc.", Family.STRINGS, 42, B, 36, 84),
            Instrument("contrabass", "Contrabaixo", "Cb.", Family.STRINGS, 43, B, 28, 67, -12, -7),
        )
        private val map = all.associateBy { it.id }
        fun byId(id: String) = map[id] ?: map.getValue("piano")

        /** Peça de bateria (General MIDI) pela posição na pauta: bumbo no 1º espaço, caixa no 3º etc. */
        private val DRUM = mapOf(29 to 44, 30 to 35, 31 to 36, 32 to 41, 33 to 43, 34 to 45, 35 to 38, 36 to 47, 37 to 48, 38 to 51, 39 to 42, 40 to 49)
        fun drumKey(p: Pitch) = DRUM[p.diatonic.coerceIn(29, 40)]!! + if (p.diatonic == 39 && p.alter > 0) 4 else 0
        fun drumPitch(key: Int): Pitch = when (key) {
            37, 39, 40 -> Pitch.ofDiatonic(35)
            46 -> Pitch.ofDiatonic(39, 1)
            50 -> Pitch.ofDiatonic(37)
            52, 55, 57 -> Pitch.ofDiatonic(40)
            53, 59 -> Pitch.ofDiatonic(38)
            else -> Pitch.ofDiatonic(DRUM.entries.firstOrNull { it.value == key }?.key ?: 35)
        }
        fun drumCross(p: Pitch) = p.diatonic >= 38 || p.diatonic <= 29
    }
}

/** Formações prontas para o diálogo de nova partitura. */
val TEMPLATES: List<Pair<String, List<String>>> = listOf(
    "Piano solo" to listOf("piano"),
    "Violão solo" to listOf("guitar"),
    "Voz e piano" to listOf("soprano", "piano"),
    "Violino e piano" to listOf("violin", "piano"),
    "Trio com piano" to listOf("violin", "cello", "piano"),
    "Quarteto de cordas" to listOf("violin", "violin", "viola", "cello"),
    "Quinteto de sopros" to listOf("flute", "oboe", "clarinet", "horn", "bassoon"),
    "Quinteto de metais" to listOf("trumpet", "trumpet", "horn", "trombone", "tuba"),
    "Coro SATB" to listOf("soprano", "alto", "tenor", "bass"),
    "Banda (combo)" to listOf("alto-sax", "trumpet", "electric-guitar", "piano", "electric-bass", "drums"),
    "Banda sinfônica" to listOf("piccolo", "flute", "oboe", "clarinet", "clarinet", "bass-clarinet", "bassoon", "alto-sax", "tenor-sax",
        "baritone-sax", "horn", "trumpet", "trumpet", "trombone", "euphonium", "tuba", "timpani", "drums"),
    "Orquestra de cordas" to listOf("violin", "violin", "viola", "cello", "contrabass"),
    "Orquestra sinfônica" to listOf("flute", "flute", "oboe", "oboe", "clarinet", "clarinet", "bassoon", "bassoon", "horn", "horn",
        "trumpet", "trumpet", "trombone", "trombone", "tuba", "timpani", "drums", "harp", "violin", "violin", "viola", "cello", "contrabass"),
)
