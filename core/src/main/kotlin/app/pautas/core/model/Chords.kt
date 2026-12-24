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

    fun pitch(s: String) = Pitch("CDEFGAB".indexOf(s[0]), 4, s.drop(1).sumOf { (if (it == '#') 1 else -1).toInt() })
}
