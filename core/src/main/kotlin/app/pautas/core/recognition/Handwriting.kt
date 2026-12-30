package app.pautas.core.recognition

import app.pautas.core.edit.Edits
import app.pautas.core.layout.*
import app.pautas.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.*
import java.util.zip.CRC32
import kotlin.math.*
import kotlin.random.Random

/** [figura]: 1, 2, 4, 8, 16 ou 32. [posicoes]: meios espaços abaixo da linha de cima, do agudo ao grave; vazio = pausa. */
@Serializable
data class Expected(val figura: Int, val pontos: Int = 0, val posicoes: List<Int> = emptyList()) {
    val dur get() = Duration(Base.entries[figura.countTrailingZeroBits()], pontos)
}

/**
 * Um desenho feito num exercício. [simbolo]: nome da classe, para símbolos sozinhos; [esperado]: o que se pediu, para notas e grupos.
 * [tracos]: x0, y0, x1, y1... em espaços de pauta, com y = 0 na linha de cima. É o mesmo formato do Pautas para iPad.
 */
@Serializable
data class Sample(val exercicio: String, val simbolo: String? = null, val esperado: List<Expected> = emptyList(), val tracos: List<List<Float>>, val data: String) {
    val strokes get() = tracos.map { t -> Stroke(FloatArray(t.size / 2) { t[2 * it] }, FloatArray(t.size / 2) { t[2 * it + 1] }) }
}

object Samples {
    @Serializable private data class Pack(val formato: String, val versao: Int, val amostras: List<Sample>)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun encode(l: List<Sample>): String = json.encodeToString(Pack("pautas-amostras", 1, l))
    fun decode(text: String): List<Sample> = json.decodeFromString<Pack>(text).also { require(it.formato == "pautas-amostras" && it.versao == 1) { "Não é um arquivo de amostras do Pautas" } }.amostras
        .filter { s -> s.tracos.isNotEmpty() && s.tracos.size < 100 && s.tracos.all { t -> t.size in 2..20_000 && t.size % 2 == 0 && t.all { abs(it) < 500 } } && s.esperado.all { e -> e.figura in 1..64 && e.figura.countOneBits() == 1 && e.pontos in 0..2 && e.posicoes.all { it in -30..38 } } }

    fun of(e: Exercise, ink: List<Stroke>, date: String) = Sample(e.id, e.symbol, e.expected, pack(ink), date)
    private fun pack(ink: List<Stroke>, dx: Float = 0f, dy: Float = 0f) = ink.map { s -> s.xs.indices.flatMap { listOf(s.xs[it] - dx, s.ys[it] - dy) }.map { (it * 1000).roundToInt() / 1000f } }

    /** O que uma correção ensina: a figura e, à parte, os pontos dela. [top]: y da linha de cima da pauta; [hand]: tamanho da letra. */
    fun of(what: Reading, dots: Int, text: String?, ink: List<Stroke>, top: Float, hand: Float, date: String): List<Sample> {
        val left = ink.minOf { it.x0 }
        val small = if (dots == 0) emptyList() else ink.filter { max(it.w, it.h) < .8f * hand }.sortedByDescending { it.x0 }.take(dots).takeIf { it.size == dots && ink.size > dots }.orEmpty()
        val body = ink - small.toSet(); val split = small.size == dots
        val shape = if (what.section != "Notas") null else if (what.base == Base.WHOLE) NoteShape(0f, (body.minOf { it.y0 } + body.maxOf { it.y1 }) / 2, true) else HeadFinder.find(body.map { it.scale(1 / hand) }, what.base!!.flags > 0).let { NoteShape(it.headX * hand, it.headY * hand, it.up) }
        val id = if (shape != null && what.id in setOf("minima", "seminima", "colcheia", "semicolcheia")) what.id + if (shape.up) "-cima" else "-baixo" else what.id
        val expected = what.base?.let { listOf(Expected(1 shl it.ordinal, if (split) 0 else dots, listOfNotNull(shape?.let { s -> ((s.headY - top) * 2).roundToInt() }))) }.orEmpty()
        // com os pontos no meio da tinta, só o conjunto tem nome certo, não a figura
        return listOf(Sample(id, text ?: what.kind.takeIf { split }, expected, pack(if (split) body else ink, left, top), date)) + small.map { Sample("ponto", "Dot", tracos = pack(listOf(it), left, top), data = date) }
    }
}

/** O que um desenho pode ser, para quem corrige uma leitura. [kind] como em [Fix]; [cp]: glifo que o representa. */
class Reading(val id: String, val section: String, val label: String, val kind: String, val cp: Int = 0, val base: Base? = null) {
    companion object {
        private fun sign(id: String, label: String, kind: String, cp: Int = 0) = Reading(id, "Sinais", label, kind, cp)
        val all = listOf("semibreve" to "Whole", "minima" to "Half", "seminima" to "Quarter", "colcheia" to "Eighth", "semicolcheia" to "Sixteenth", "fusa" to "Thirty-Two", "semifusa" to "Sixty-Four").withIndex().flatMap { (i, k) ->
            val label = listOf("Semibreve", "Mínima", "Semínima", "Colcheia", "Semicolcheia", "Fusa", "Semifusa")[i]
            listOf(Reading(k.first, "Notas", label, "${k.second}-Note", if (i == 0) 0xE1D2 else 0xE1D1 + 2 * i, Base.entries[i]),
                Reading("pausa-${k.first}", "Pausas", "Pausa de ${label.lowercase()}", if (i < 2) "Whole-Half-Rest" else "${k.second}-Rest", 0xE4E3 + i, Base.entries[i])) } + listOf(
            sign("cabeca", "Cabeça a mais no acorde", "Notehead", 0xE0A4), sign("ponto", "Ponto", "Dot", 0xE1E7), sign("barra-ligacao", "Barra que une as figuras", Found.BEAM),
            sign("sustenido", "Sustenido", "Sharp", 0xE262), sign("bemol", "Bemol", "Flat", 0xE260), sign("bequadro", "Bequadro", "Natural", 0xE261), sign("dobrado-sustenido", "Dobrado sustenido", "Double-Sharp", 0xE263),
            sign("barra", "Barra de compasso", "Barline"), sign("clave-sol", "Clave de sol", "G-Clef", 0xE050), sign("clave-fa", "Clave de fá", "F-Clef", 0xE062), sign("clave-do", "Clave de dó", "C-Clef", 0xE05C),
            sign("compasso-c", "Quaternário (C)", "Common-Time", 0xE08A), sign("compasso-c-cortado", "C cortado", "Cut-Time", 0xE08B)) +
            listOf(4 to 4, 3 to 4, 2 to 4, 6 to 8, 2 to 2, 3 to 8, 9 to 8, 12 to 8).map { (n, u) -> sign("compasso-$n-$u", "Compasso $n/$u", "$n-$u-Time") } + listOf(
            sign("acento", "Acento", "Accent", 0xE4A0), sign("marcato", "Marcato", "Marcato", 0xE4AC), sign("fermata", "Fermata", "Fermata", 0xE4C0), sign("tres", "Três de tercina", "Digit-3", 0xE883),
            sign("ligadura", "Ligadura", Found.ARC), sign("crescendo", "Crescendo", Found.CRESC, 0xE53E), sign("diminuendo", "Diminuendo", Found.DIM, 0xE53F)) +
            listOf("p" to 0xE520, "f" to 0xE522, "m" to 0xE521, "s" to 0xE524, "z" to 0xE525).map { (l, cp) -> sign("letra-$l", "Letra $l", "Letter-${l.uppercase()}", cp) } +
            sign("nada", "Nada, foi sem querer", "Junk") + Reading("cifra", "Cifra", "Cifra", "Cifra")

        fun of(kind: String) = all.firstOrNull { it.kind == kind }
    }
}

/** Desenho a copiar algumas vezes. [marks]: modelo dos sinais que não são nota nem pausa. */
class Exercise(val id: String, val section: String, val title: String, val symbol: String?, val expected: List<Expected> = emptyList(), private val marks: List<Prim> = emptyList()) {
    /** Modelo gravado, com x a partir de 0 e y = 0 na linha de cima da pauta. */
    fun model(): List<Prim> {
        if (expected.isEmpty()) return marks
        var n = 0L; val ids = { ++n }; val ed = Edits(ids)
        val s = expected.foldIndexed(ed.newScore("", "", listOf("violin"), bars = 1)) { i, s, e ->
            ed.insert(s, Loc(0, 0, 0, 0, i), Event(ids(), e.dur, e.posicoes.map { Note(Pitch.ofDiatonic(TOP - it)) }.sortedBy { it.pitch })) }
        val l = Engraver(s).layout(); val y = l.systems[0].staves[0].y; val own = s.bar(0, 0, 0).voices[0].map { it.id }.toSet(); val x = l.events.filterKeys { it in own }.values.minOf { it.x }
        return l.pages[0].prims.mapNotNull { p -> when {
            p is Beam -> Beam(p.x1 - x, p.y1 - y, p.x2 - x, p.y2 - y, p.h)
            p.ref !in own -> null
            p is Glyph -> Glyph(p.cp, p.x - x, p.y - y, 0, p.scale)
            p is Line -> Line(p.x1 - x, p.y1 - y, p.x2 - x, p.y2 - y, p.w)
            else -> null
        } }
    }

    companion object {
        /** Altura da linha de cima na clave de sol (Fá 5). */
        const val TOP = 38

        private fun note(id: String, title: String, symbol: String, figure: Int, vararg at: Int) = Exercise(id, "Notas", title, symbol, listOf(Expected(figure, 0, at.toList())))
        private fun rest(id: String, title: String, symbol: String, figure: Int) = Exercise(id, "Pausas", title, symbol, listOf(Expected(figure)))
        private fun mark(id: String, title: String, symbol: String, vararg g: Glyph) = Exercise(id, "Sinais", title, symbol, marks = g.toList())
        private fun time(n: Int, u: Int) = mark("compasso-$n-$u", "Compasso $n/$u", "$n-$u-Time", Glyph(0xE080 + n, 0f, 1f), Glyph(0xE080 + u, 0f, 3f))
        private fun group(id: String, title: String, vararg e: Expected) = Exercise(id, "Figuras juntas", title, null, e.toList())
        private fun n(figure: Int, vararg at: Int, dots: Int = 0) = Expected(figure, dots, at.toList())

        val all = listOf(
            note("semibreve", "Semibreve", "Whole-Note", 1, 4),
            note("minima-cima", "Mínima, haste para cima", "Half-Note", 2, 6), note("minima-baixo", "Mínima, haste para baixo", "Half-Note", 2, 2),
            note("seminima-cima", "Semínima, haste para cima", "Quarter-Note", 4, 6), note("seminima-baixo", "Semínima, haste para baixo", "Quarter-Note", 4, 2),
            note("colcheia-cima", "Colcheia, haste para cima", "Eighth-Note", 8, 6), note("colcheia-baixo", "Colcheia, haste para baixo", "Eighth-Note", 8, 2),
            note("semicolcheia-cima", "Semicolcheia, haste para cima", "Sixteenth-Note", 16, 6), note("semicolcheia-baixo", "Semicolcheia, haste para baixo", "Sixteenth-Note", 16, 2),
            note("fusa", "Fusa", "Thirty-Two-Note", 32, 6),

            group("colcheias-2-cima", "Duas colcheias ligadas", n(8, 6), n(8, 5)), group("colcheias-2-baixo", "Duas colcheias ligadas, para baixo", n(8, 2), n(8, 1)),
            group("colcheias-4", "Quatro colcheias ligadas", n(8, 7), n(8, 6), n(8, 5), n(8, 6)), group("semicolcheias-4", "Quatro semicolcheias ligadas", n(16, 7), n(16, 6), n(16, 5), n(16, 6)),
            group("colcheia-semicolcheias", "Colcheia e duas semicolcheias", n(8, 6), n(16, 5), n(16, 6)),
            group("acorde-2", "Acorde de duas notas", n(4, 5, 7)), group("acorde-3", "Acorde de três notas", n(4, 3, 5, 7)), group("acorde-minima", "Acorde de mínimas", n(2, 5, 7)),
            group("acordes-ligados", "Acordes ligados", n(8, 5, 7), n(8, 5, 7)), group("seminimas-juntas", "Semínimas bem próximas", n(4, 6), n(4, 5), n(4, 7)),

            Exercise("ponto", "Pontos", "Só o ponto de aumento", "Dot", marks = listOf(Glyph(Smufl.DOT, .4f, 1.5f))),
            Exercise("seminima-pontuada", "Pontos", "Semínima pontuada", null, listOf(n(4, 5, dots = 1))), Exercise("minima-pontuada", "Pontos", "Mínima pontuada", null, listOf(n(2, 5, dots = 1))),

            rest("pausa-semibreve", "Pausa de semibreve", "Whole-Half-Rest", 1), rest("pausa-minima", "Pausa de mínima", "Whole-Half-Rest", 2),
            rest("pausa-seminima", "Pausa de semínima", "Quarter-Rest", 4), rest("pausa-colcheia", "Pausa de colcheia", "Eighth-Rest", 8),
            rest("pausa-semicolcheia", "Pausa de semicolcheia", "Sixteenth-Rest", 16), rest("pausa-fusa", "Pausa de fusa", "Thirty-Two-Rest", 32),

            mark("sustenido", "Sustenido", "Sharp", Glyph(0xE262, 0f, 2f)), mark("bemol", "Bemol", "Flat", Glyph(0xE260, 0f, 2f)),
            mark("bequadro", "Bequadro", "Natural", Glyph(0xE261, 0f, 2f)), mark("dobrado-sustenido", "Dobrado sustenido", "Double-Sharp", Glyph(0xE263, 0f, 2f)),
            Exercise("barra", "Sinais", "Barra de compasso", "Barline", marks = listOf(Line(.5f, 0f, .5f, 4f, .16f))),
            mark("clave-sol", "Clave de sol", "G-Clef", Glyph(0xE050, 0f, 3f)), mark("clave-fa", "Clave de fá", "F-Clef", Glyph(0xE062, 0f, 1f)), mark("clave-do", "Clave de dó", "C-Clef", Glyph(0xE05C, 0f, 2f)),
            time(4, 4), time(3, 4), time(2, 4), time(6, 8),
            mark("compasso-c", "Compasso quaternário (C)", "Common-Time", Glyph(0xE08A, 0f, 2f)), mark("compasso-c-cortado", "Compasso alla breve (C cortado)", "Cut-Time", Glyph(0xE08B, 0f, 2f)),
            mark("letra-p", "Letra p (piano)", "Letter-P", Glyph(0xE520, 0f, 2.5f)), mark("letra-f", "Letra f (forte)", "Letter-F", Glyph(0xE522, 0f, 2.5f)), mark("letra-m", "Letra m (mezzo)", "Letter-M", Glyph(0xE521, 0f, 2.5f)),
            mark("letra-s", "Letra s (sforzando)", "Letter-S", Glyph(0xE524, 0f, 2.5f)), mark("letra-z", "Letra z (sforzando)", "Letter-Z", Glyph(0xE525, 0f, 2.5f)), mark("tres", "Três de tercina", "Digit-3", Glyph(0xE883, 0f, 2.5f)),
            mark("acento", "Acento", "Accent", Glyph(0xE4A0, 0f, 2.5f)), mark("marcato", "Marcato", "Marcato", Glyph(0xE4AC, 0f, 2.5f)), mark("fermata", "Fermata", "Fermata", Glyph(0xE4C0, 0f, 2.5f)),
        )
    }
}

/** [last]: última camada ajustada. [before] e [after]: quantas de [total] amostras são lidas certo sem e com o ajuste, sempre em amostras que ficaram fora dele. */
class Fit(val last: FloatArray, val hand: Float, val before: Int, val after: Int, val total: Int) { val better get() = after > before }

/**
 * Ajusta o reconhecimento à letra de uma pessoa: só a última camada muda, puxada de volta para os pesos de fábrica
 * para que poucas amostras não estraguem o que já funciona.
 */
class Trainer(private val samples: List<Sample>, private val rate: Float = .003f, private val pull: Float = .02f, private val steps: Int = 120) {
    private val base = SymbolNet.default
    val hand = handOf(samples)

    private val fold = IntArray(samples.size).also { f -> val seen = HashMap<String, Int>(); samples.forEachIndexed { i, s -> f[i] = seen.merge(s.exercicio, 1, Int::plus)!! % FOLDS } }

    fun fit(progress: (Float) -> Unit = {}): Fit {
        val rnd = Random(1)
        val rows = samples.flatMapIndexed { i, s ->
            progress(.5f * i / samples.size)
            parts(s).flatMap { (ink, y) -> List(COPIES) { c -> Row(fold[i], base.features(if (c == 0) ink else vary(ink, rnd)), y) } }
        }.let { good ->
            // nos agrupamentos errados a rede deve responder como antes; sem isso ela passaria a aceitar qualquer mistura de traços
            val whole = samples.indices.filter { samples[it].simbolo in SymbolNet.CLASSES }.groupBy { fold[it] }.mapValues { (_, l) -> l.map { i -> samples[i].simbolo!! to samples[i].strokes.map { it.scale(1 / hand) } } }
            good + whole.flatMap { (k, l) -> List((good.count { it.fold == k } * JUNK).toInt()) { val ink = vary(junk(l, rnd), rnd); Row(k, base.features(ink), -1, base.classify(ink)) } }
        }
        var before = 0; var after = 0; var total = 0
        for (k in 0 until FOLDS) {
            val out = samples.indices.filter { fold[it] == k }
            if (out.isEmpty()) continue
            val net = SymbolNet(SymbolNet.bytes, solve(base, rows.filter { it.fold != k }, rate, pull, steps))
            for (i in out) { val a = reads(samples[i], base, 1f) ?: continue; total++; if (a) before++; if (reads(samples[i], net, hand)!!) after++ }
            progress(.5f + .4f * (k + 1) / FOLDS)
        }
        return Fit(solve(base, rows, rate, pull, steps), hand, before, after, total).also { progress(1f) }
    }

    /** Desenhos com classe conhecida dentro de uma amostra: o símbolo inteiro e as cabeças escritas à parte. */
    private fun parts(s: Sample): List<Pair<List<Stroke>, Int>> = buildList {
        val ink = s.strokes.map { it.scale(1 / hand) }
        SymbolNet.CLASSES.indexOf(s.simbolo).takeIf { it >= 0 }?.let { add(ink to it) }
        val heads = ink.filter { it.w in .5f..2.3f && it.h in .4f..1.8f && HeadFinder.blob(it) }
        val open = s.esperado.all { it.figura == 2 }
        if (ink.size > 1 && s.esperado.isNotEmpty() && s.esperado.all { it.pontos == 0 && it.posicoes.isNotEmpty() } && heads.size == s.esperado.sumOf { it.posicoes.size })
            for (h in heads) add(listOf(h) to SymbolNet.CLASSES.indexOf(if (open) "Whole-Note" else "Notehead"))
    }

    companion object {
        private const val FOLDS = 4
        private const val COPIES = 8
        private const val JUNK = 1f

        /** Exemplo para a rede: características de um desenho e a sua classe ou, sem ela, a resposta de fábrica, a manter. */
        private class Row(val fold: Int, val x: FloatArray, val y: Int, val keep: FloatArray? = null)

        /** Descida pelo gradiente (Adam) na entropia cruzada mais a distância aos pesos de fábrica. */
        private fun solve(base: SymbolNet, rows: List<Row>, rate: Float = .003f, pull: Float = .02f, steps: Int = 120): FloatArray {
            val w0 = base.last; val n = w0.size / (SymbolNet.FEATURES + 1); if (rows.isEmpty()) return w0
            val w = w0.copyOf(); val g = FloatArray(w.size); val m = FloatArray(w.size); val v = FloatArray(w.size); val o = FloatArray(n); val f = SymbolNet.FEATURES
            for (t in 1..steps) {
                for (i in g.indices) g[i] = pull * (w[i] - w0[i])
                for (r in rows) {
                    for (j in 0 until n) o[j] = w[f * n + j]
                    for (i in 0 until f) { val x = r.x[i]; if (x != 0f) for (j in 0 until n) o[j] += x * w[i * n + j] }
                    SymbolNet.softmax(o); if (r.keep == null) o[r.y] -= 1f else for (j in 0 until n) o[j] -= r.keep[j]
                    for (j in 0 until n) o[j] /= rows.size.toFloat()
                    for (i in 0 until f) { val x = r.x[i]; if (x != 0f) for (j in 0 until n) g[i * n + j] += x * o[j] }
                    for (j in 0 until n) g[f * n + j] += o[j]
                }
                val a = rate * sqrt(1 - .999f.pow(t)) / (1 - .9f.pow(t))
                for (i in w.indices) { m[i] = .9f * m[i] + .1f * g[i]; v[i] = .999f * v[i] + .001f * g[i] * g[i]; w[i] -= a * m[i] / (sqrt(v[i]) + 1e-8f) }
            }
            return w
        }

        /**
         * O mesmo ajuste para as letras das cifras, a partir das cifras corrigidas no editor. O texto certo diz quais traços são cada letra;
         * as divisões erradas dos mesmos traços continuam com a resposta de fábrica. Nulo quando nenhuma amostra serve.
         */
        fun chords(samples: List<Sample>): Fit? {
            val base = ChordReader.default; val rnd = Random(1)
            val l = samples.filter { it.exercicio == "cifra" && it.simbolo != null }.mapNotNull { s -> ChordReader(base).align(s.strokes, s.simbolo!!)?.let { s to it } }
            if (l.isEmpty()) return null
            val rows = l.flatMapIndexed { i, (s, a) -> val h = a[0].first.let { g -> g.maxOf { it.y1 } - g.minOf { it.y0 } }.coerceAtLeast(.1f)
                fun fit(g: List<Stroke>) = g.map { it.scale(2.5f / h) }
                val right = a.map { it.first.toSet() }.toSet(); val all = s.strokes.sortedBy { it.x0 + it.x1 }
                a.flatMap { (g, y) -> List(COPIES) { c -> Row(i % FOLDS, base.features(if (c == 0) fit(g) else vary(fit(g), rnd)), y) } } +
                    all.indices.flatMap { p -> (p + 1..min(p + 3, all.size)).map { all.subList(p, it) } }.filter { it.toSet() !in right }.map { g -> Row(i % FOLDS, base.features(fit(g)), -1, base.classify(fit(g))) } }
            fun reads(net: SymbolNet, s: Sample) = ChordReader(net).read(s.strokes)?.text == s.simbolo
            var before = 0; var after = 0
            for (k in 0 until FOLDS) { val out = l.filterIndexed { i, _ -> i % FOLDS == k }; if (out.isEmpty()) continue
                val net = SymbolNet(ChordReader.bytes, solve(base, rows.filter { it.fold != k }), ChordReader.CLASSES.size)
                for ((s) in out) { if (reads(base, s)) before++; if (reads(net, s)) after++ } }
            return Fit(solve(base, rows), 1f, before, after, l.size)
        }

        /** Grupo errado de traços: parte de um símbolo ou dois símbolos vizinhos, como no treino original (tools/recognizer/train.py). */
        private fun junk(l: List<Pair<String, List<Stroke>>>, rnd: Random): List<Stroke> {
            val notes = l.filter { it.first.endsWith("-Note") }.ifEmpty { l }
            if (rnd.nextFloat() < .35f) l.filter { (k, s) -> s.size > 1 && !k.endsWith("-Note") && !k.endsWith("Clef") && k !in setOf("Dot", "Whole-Half-Rest", "Barline", "Double-Sharp") }.randomOrNull(rnd)?.let { (_, s) ->
                val part = s.shuffled(rnd).take(rnd.nextInt(1, s.size)); if (part.maxOf { it.x1 } - part.minOf { it.x0 } > 1 || part.maxOf { it.y1 } - part.minOf { it.y0 } > 1) return part }
            val from = if (rnd.nextFloat() < .3f) notes else l
            val a = from.random(rnd).second; val b = from.random(rnd).second.let { if (rnd.nextFloat() < .4f) listOf(it.random(rnd)) else it }
            fun mid(s: List<Stroke>) = (s.minOf { it.y0 } + s.maxOf { it.y1 }) / 2
            val gap = .15f + rnd.nextFloat() * 1.15f; val dx: Float; val dy: Float
            if (rnd.nextFloat() < .75f) { dx = a.maxOf { it.x1 } + gap - b.minOf { it.x0 }; dy = mid(a) - mid(b) + (rnd.nextFloat() + rnd.nextFloat() - 1) * 3 }
            else { dx = a.minOf { it.x0 } - b.minOf { it.x0 } + rnd.nextFloat() - .5f; dy = a.maxOf { it.y1 } + gap - b.minOf { it.y0 } }
            return a + b.map { s -> Stroke(FloatArray(s.xs.size) { s.xs[it] + dx }, FloatArray(s.ys.size) { s.ys[it] + dy }) }
        }

        /** Tamanho da letra: 1 = nota com 3,5 espaços de altura. */
        fun handOf(l: List<Sample>): Float = l.filter { it.simbolo == "Quarter-Note" || it.simbolo == "Half-Note" }.map { s -> s.strokes.let { t -> t.maxOf { it.y1 } - t.minOf { it.y0 } } / 3.5f }.sorted()
            .let { if (it.isEmpty()) 1f else it[it.size / 2].coerceIn(.7f, 2.5f) }

        /** A amostra é lida como pedido? Nulo quando não há como conferir. */
        fun reads(s: Sample, net: SymbolNet, hand: Float): Boolean? {
            val ink = s.strokes
            if (s.simbolo != null) {
                val y = SymbolNet.CLASSES.indexOf(s.simbolo); if (y < 0) return null
                return net.classify(ink.map { it.scale(1 / hand) }).let { p -> p.indices.maxBy { p[it] } } == y
            }
            if (s.esperado.isEmpty()) return null
            var n = 0L; val ids = { ++n }; val ed = Edits(ids); val sc = ed.newScore("", "", listOf("violin"), TimeSig(6, 4), bars = 1)
            val l = Engraver(sc).layout(); val dx = l.systems[0].measures[0].contentX + 1.5f - ink.minOf { it.x0 }; val dy = l.systems[0].staves[0].y
            val r = InkInterpreter(ed, ids, net, hand).apply(sc, l, 0, ink.map { t -> Stroke(FloatArray(t.xs.size) { t.xs[it] + dx }, FloatArray(t.ys.size) { t.ys[it] + dy }) })
            val got = r.score.bar(0, 0, 0).voices[0].map { e -> Expected(1 shl e.dur.base.ordinal, e.dur.dots, e.notes.map { Exercise.TOP - it.pitch.diatonic }.sorted()) }
            return got.dropLastWhile { it.posicoes.isEmpty() } == s.esperado
        }

        /** O mesmo desenho um pouco girado, inclinado e esticado. */
        private fun vary(ink: List<Stroke>, rnd: Random): List<Stroke> {
            fun j(a: Float) = (rnd.nextFloat() * 2 - 1) * a
            val sx = 1 + j(.15f); val sy = 1 + j(.15f); val t = j(.1f); val sh = j(.15f)
            val a = sx * cos(t); val b = sh - sy * sin(t); val c = sx * sin(t); val d = sy * cos(t)
            return ink.map { s -> val ox = j(.06f); val oy = j(.06f); Stroke(FloatArray(s.xs.size) { a * s.xs[it] + b * s.ys[it] + ox }, FloatArray(s.xs.size) { c * s.xs[it] + d * s.ys[it] + oy }) }
        }
    }
}

/**
 * Amostras e ajuste guardados em [dir]: `amostras.json`, no mesmo formato da exportação, e `ajuste.bin`.
 * O ajuste só vale para os pesos de fábrica com que foi feito; numa versão com pesos novos, [refresh] o refaz.
 */
class HandStore(private val dir: File) {
    private val file = File(dir, "amostras.json"); private val fit = File(dir, "ajuste.bin")
    private val crc by lazy { CRC32().apply { update(SymbolNet.bytes) }.value }

    @Synchronized fun samples(): List<Sample> = if (file.exists()) Samples.decode(file.readText()) else emptyList()
    @Synchronized fun add(l: List<Sample>) = save(samples() + l)
    /** Junta amostras vindas de um arquivo, sem repetir as que já estão aqui; devolve quantas entraram. */
    @Synchronized fun merge(l: List<Sample>): Int { val old = samples(); val all = (old + l).distinct(); save(all); return all.size - old.distinct().size }
    @Synchronized fun remove(exercise: String) = save(samples().filter { it.exercicio != exercise })
    @Synchronized fun clear() { file.delete(); reset() }

    private fun save(l: List<Sample>) = write(file) { it.write(Samples.encode(l).toByteArray()) }

    /** Grava ao lado e troca, para uma interrupção não perder o que já havia. */
    private fun write(f: File, block: (DataOutputStream) -> Unit) {
        dir.mkdirs(); val tmp = File(f.path + ".tmp")
        FileOutputStream(tmp).use { o -> DataOutputStream(o.buffered()).let { block(it); it.flush() }; o.fd.sync() }
        if (!tmp.renameTo(f)) throw IOException("Não foi possível gravar ${f.name}")
    }

    val adjusted get() = fit.exists() || letters.exists()
    @Synchronized fun adopt(f: Fit) = write(fit) { o -> o.writeLong(crc); o.writeFloat(f.hand); f.last.forEach(o::writeFloat) }
    @Synchronized fun reset() { fit.delete(); letters.delete() }

    private val letters = File(dir, "ajuste-cifras.bin"); private val lettersCrc by lazy { CRC32().apply { update(ChordReader.bytes) }.value }
    @Synchronized fun adoptChords(f: Fit) = write(letters) { o -> o.writeLong(lettersCrc); f.last.forEach(o::writeFloat) }
    /** Leitor de cifras em uso; o ajuste de uma rede antiga não vale para a nova e espera ser refeito. */
    @Synchronized fun chords(): ChordReader = (if (!letters.exists()) null else runCatching { DataInputStream(letters.inputStream().buffered()).use { i ->
        if (i.readLong() != lettersCrc) null else ChordReader(SymbolNet(ChordReader.bytes, FloatArray(ChordReader.default.last.size) { i.readFloat() }, ChordReader.CLASSES.size)) } }.getOrNull()) ?: ChordReader()

    /** Rede e tamanho da letra em uso; sem ajuste válido, os de fábrica. */
    @Synchronized fun current(): Pair<SymbolNet, Float> = read() ?: (SymbolNet.default to 1f)

    private fun read(): Pair<SymbolNet, Float>? = if (!fit.exists()) null else runCatching { DataInputStream(fit.inputStream().buffered()).use { i ->
        if (i.readLong() != crc) return null
        val hand = i.readFloat(); SymbolNet(SymbolNet.bytes, FloatArray(SymbolNet.default.last.size) { i.readFloat() }) to hand
    } }.getOrNull()

    /** Refaz o ajuste depois de uma atualização que trouxe pesos novos. */
    fun refresh() { if (fit.exists() && synchronized(this) { read() } == null) Trainer(samples()).fit().let { if (it.better) adopt(it) else synchronized(this) { fit.delete() } } }
}
