package app.pautas.core.recognition

import kotlin.math.exp
import kotlin.math.ln

/** Lê uma cifra escrita à mão: escolhe a divisão dos traços em letras que a rede acha mais provável entre as que formam uma cifra. */
class ChordReader(private val net: SymbolNet = default) {
    /** [size]: altura da tônica; [p]: segurança média por traço, de 0 a 1. */
    class Read(val text: String, val p: Float, val size: Float)

    /** Com [prefix], lê só a continuação de uma cifra já escrita, cuja letra tem altura [size]. */
    fun read(strokes: List<Stroke>, prefix: String = "", size: Float = 0f): Read? {
        if (strokes.size > MAX) return null
        val s = strokes.sortedBy { it.x0 + it.x1 }; val n = s.size
        var best: Read? = null; var top = -1e9f
        for (first in 1..minOf(PER, n)) {
            // a tônica dá a medida: na rede, maiúsculas têm 2,5 espaços
            val h = if (prefix.isEmpty()) s.subList(0, first).let { l -> l.maxOf { it.y1 } - l.minOf { it.y0 } } else size
            if (h < .7f) continue
            val seen = HashMap<Int, List<Pair<Char, Float>>>()
            fun letters(i: Int, j: Int) = seen.getOrPut(i * 64 + j) {
                val p = net.classify(s.subList(i, j).map { it.scale(2.5f / h) })
                CLASSES.indices.filter { CLASSES[it].length == 1 && CLASSES[it] != "M" }.map { CLASSES[it][0] to p[it] + if (CLASSES[it] == "m") p[CLASSES.indexOf("M")] else 0f }.filter { it.second > .004f }
            }
            fun go(i: Int, raw: String, score: Float) {
                if (score <= top) return
                if (i == n) { if (whole(raw)) { top = score; best = Read(spell(raw), exp(score / n), h) }; return }
                for (j in i + 1..minOf(i + PER, n)) if (prefix.isNotEmpty() || i > 0 || j == first)
                    for ((c, p) in letters(i, j)) (raw + c).let { r -> if (begins(r) && (i > 0 || prefix.isNotEmpty() || p > .2f)) go(j, r, score + (ln(p) + rare(r)) * (j - i)) }
            }
            go(0, raw(prefix), 0f)
            if (prefix.isNotEmpty()) break
        }
        return best
    }

    /** Traços de cada letra de uma cifra que já se sabe qual é, com a classe dela; nulo se o texto tem letra que a rede não conhece. */
    fun align(strokes: List<Stroke>, text: String): List<Pair<List<Stroke>, Int>>? {
        val t = raw(text); val s = strokes.sortedBy { it.x0 + it.x1 }; val n = s.size
        if (n > MAX || t.length > n || t.any { "$it" !in CLASSES }) return null
        var best: List<Pair<List<Stroke>, Int>>? = null; var top = -1e9f
        for (first in 1..minOf(PER, n - t.length + 1)) {
            val h = s.subList(0, first).let { l -> l.maxOf { it.y1 } - l.minOf { it.y0 } }; if (h < .3f) continue
            val seen = HashMap<Int, FloatArray>()
            fun go(i: Int, k: Int, score: Float, l: List<Pair<List<Stroke>, Int>>) {
                if (score <= top) return
                if (k == t.length) { if (i == n) { top = score; best = l }; return }
                for (j in i + 1..minOf(i + PER, n - (t.length - k - 1))) if (i > 0 || j == first) { val g = s.subList(i, j)
                    val p = seen.getOrPut(i * 64 + j) { net.classify(g.map { it.scale(2.5f / h) }) }
                    val y = CLASSES.indexOf("${t[k]}").let { if (t[k] == 'm' && p[CLASSES.indexOf("M")] > p[it]) CLASSES.indexOf("M") else it }
                    go(j, k + 1, score + ln(p[y] + 1e-6f) * (j - i), l + (g to y)) }
            }
            go(0, 0, 0f, emptyList())
        }
        return best
    }

    private fun raw(t: String) = t.replace('M', 'm').replace('°', '0')
    private fun spell(r: String) = r.replace("7m", "7M").replace('0', '°')
    private fun split(r: String): Triple<String, String, String?> {
        val i = if (r.length > 1 && r[1] in "#b") 2 else 1
        return r.indexOf('/').let { b -> if (b < 0) Triple(r.take(i), r.drop(i), null) else Triple(r.take(i), r.substring(minOf(i, b), b), r.substring(b + 1)) }
    }
    private fun note(t: String) = t[0] in 'A'..'G' && (t.length == 1 || t.length == 2 && t[1] in "#b")
    private fun begins(r: String) = r[0] in 'A'..'G' && split(r).let { (_, k, b) -> if (b == null) SUFFIXES.any { it.startsWith(k) } else k in SUFFIXES && (b.isEmpty() || note(b)) }
    private fun whole(r: String) = r.isNotEmpty() && begins(r) && split(r).let { (_, k, b) -> k in SUFFIXES && b != "" }
    /** Dó bemol, fá bemol, mi e si sustenidos quase não aparecem; seis, sim. */
    private fun rare(r: String) = if (r.takeLast(2) in listOf("Cb", "Fb", "E#", "B#")) -1.5f else 0f

    companion object {
        /** Traços por letra e por cifra. */
        private const val PER = 4
        private const val MAX = 24
        // shortcut: sufixos entre parênteses, sus e dim só pelo teclado; treinar mais letras se fizerem falta
        private val SUFFIXES = listOf("", "m", "7", "m7", "7m", "6", "m6", "9", "m9", "2", "4", "5", "11", "m11", "13", "0", "07", "+", "m7b5", "7b5", "7#5", "7b9", "7#9", "7#11", "7b13", "74", "79", "7m9")
        val CLASSES = "ABCDEFG#bmM012345679/+".map { "$it" } + "Junk"
        val bytes by lazy { SymbolNet::class.java.getResourceAsStream("/chords.bin")!!.readBytes() }
        val default by lazy { SymbolNet(bytes, null, CLASSES.size) }
    }
}
