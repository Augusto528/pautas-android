package app.pautas.core.model

import kotlinx.serialization.Serializable

/** Cifra [text] a partir de [tick], no formato de [Chords.clean]. */
@Serializable
data class ChordAt(val tick: Int, val text: String)

/** Grafia das cifras: tônica de A a G com # ou b, sufixo e baixo depois da barra. */
object Chords {
    private const val ROOT = "[A-G](?:##|bb(?!\\d)|#|b)?"
    private val RX = Regex("($ROOT)((?:maj|min|dim|aug|sus|add|omit|alt|[mM°ø+\\-(),]|[#b]?(?:1[0-3]|[2-9])|/(?:[#b]?(?:1[0-3]|[2-9])))*)(?:/($ROOT))?")

    /** Tônica, sufixo e baixo; nulo se [t] não é uma cifra. */
    fun parts(t: String): Triple<String, String, String?>? = RX.matchEntire(t)?.takeIf { t.length <= 20 }?.let { m -> Triple(m.groupValues[1], m.groupValues[2], m.groupValues[3].ifEmpty { null }) }

    /** Aceita o que se digita (♯, ♭, º, espaços, minúscula no começo) e devolve a grafia guardada, ou nulo se não é cifra. */
    fun clean(t: String): String? = t.filter { !it.isWhitespace() }.replace('♯', '#').replace('♭', 'b').replace('º', '°').replace('–', '-').replace("Maj", "maj").replace("Δ", "7M")
        .replaceFirstChar { it.uppercaseChar() }.replace(Regex("/([a-g][#b]?)$")) { "/" + it.groupValues[1].replaceFirstChar { c -> c.uppercaseChar() } }.takeIf { parts(it) != null }

    /** A mesma cifra com a tônica e o baixo trocados por [f]. */
    fun map(t: String, f: (Pitch) -> Pitch): String {
        val (root, kind, bass) = parts(t) ?: return t
        fun n(s: String): String { val p = f(pitch(s)); return "CDEFGAB"[p.step] + if (p.alter < 0) "b".repeat(-p.alter) else "#".repeat(p.alter) }
        return n(root) + kind + (bass?.let { "/" + n(it) } ?: "")
    }

    private val TOKEN = Regex("maj|min|dim|aug|sus|add|omit|alt|[mM°ø+-]|([#b]?)(1[0-3]|[2-9])([+-](?!\\d))?")

    /**
     * Semitons acima da tônica que a cifra pede. Segue o uso brasileiro: sem o 7 escrito, 9, 11 e 13 só acrescentam a nota;
     * 4 e 2 sozinhos substituem a terça; "7+" é a sétima maior e "5-", a quinta diminuta.
     */
    fun tones(text: String): Set<Int> {
        val kind = parts(text)?.second ?: return emptySet()
        var third: Int? = 4; var fifth: Int? = 7; var seventh: Int? = null; val more = sortedSetOf<Int>()
        var major = false; var dim = false; var word = ""; var sign = 0
        val ts = TOKEN.findAll(kind).toList()
        for ((i, t) in ts.withIndex()) {
            val n = t.groupValues[2].toIntOrNull()
            if (n == null) {
                when (t.value) {
                    "m", "min" -> third = 3
                    "M", "maj" -> if (seventh != null) seventh = 11 else major = true
                    "dim", "°" -> { third = 3; fifth = 6; dim = true }
                    "ø" -> { third = 3; fifth = 6; seventh = 10 }
                    "aug" -> fifth = 8
                    // no começo, "+" é aumentado e "-" é menor; depois, alteram o número seguinte
                    "+" -> if (i == 0) fifth = 8 else sign = 1
                    "-" -> if (i == 0) third = 3 else sign = -1
                    "sus" -> { third = 5; word = "sus" }
                    "alt" -> { fifth = 8; seventh = 10; more += 1 }
                    else -> word = t.value
                }
                continue
            }
            val a = when { t.groupValues[1] == "#" || t.groupValues[3] == "+" -> 1; t.groupValues[1] == "b" || t.groupValues[3] == "-" -> -1; else -> sign }; sign = 0
            if (word == "omit") when (n) { 3 -> third = null; 5 -> fifth = null }
            else when (n) {
                2 -> if (word == "add") more += 2 else third = 2
                3 -> third = 4 + a
                4 -> if (word == "add") more += 5 else third = 5
                5 -> if (kind == "5") third = null else fifth = 7 + a
                6 -> more += 9 + a
                7 -> seventh = if (major || a > 0) 11 else if (dim) 9 else 10
                else -> { more += when (n) { 9 -> 2; 10 -> 4; 11 -> 5; 12 -> 7; else -> 9 } + a; if (major && word != "add") seventh = 11 }
            }
            if (word != "omit") word = ""
        }
        return (listOfNotNull(0, third, fifth, seventh) + more).map { it.mod(12) }.toSet()
    }

    fun pitch(s: String) = Pitch("CDEFGAB".indexOf(s[0]), 4, s.drop(1).sumOf { (if (it == '#') 1 else -1).toInt() })
}
