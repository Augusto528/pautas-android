package app.pautas.core.playback

import app.pautas.core.model.*

/** Nota a tocar. Tempos em ticks da execução (repetições já desdobradas). */
class PlayNote(val part: Int, val key: Int, val velocity: Int, val start: Int, val end: Int)

/** [full]: duração pela fórmula, maior que [length] na anacruse; [beat]: duração de um tempo. */
class PlayBar(val measure: Int, val start: Int, val length: Int, val full: Int = length, val beat: Int = TPQ)
class Tempo(val tick: Int, val bpm: Double)
class Click(val tick: Int, val strong: Boolean)

/** Execução da partitura: repetições, dinâmicas, articulações, ligaduras e fermatas interpretadas. */
class Performance(val notes: List<PlayNote>, val bars: List<PlayBar>, val tempos: List<Tempo>, val clicks: List<Click>,
                  /** Cifras tocadas como acompanhamento, no canal depois do metrônomo. */ val chords: List<PlayNote> = emptyList()) {
    val length = bars.lastOrNull()?.let { it.start + it.length } ?: 0
    private val at = DoubleArray(tempos.size).also { a ->
        for (i in 1 until a.size) a[i] = a[i - 1] + (tempos[i].tick - tempos[i - 1].tick) * 60.0 / (TPQ * tempos[i - 1].bpm)
    }

    fun seconds(tick: Int): Double {
        val i = tempos.indexOfLast { it.tick <= tick }.coerceAtLeast(0)
        return at[i] + (tick - tempos[i].tick) * 60.0 / (TPQ * tempos[i].bpm)
    }

    fun tick(seconds: Double): Int {
        val i = at.indexOfLast { it <= seconds }.coerceAtLeast(0)
        return (tempos[i].tick + (seconds - at[i]) * TPQ * tempos[i].bpm / 60).toInt()
    }

    fun barAt(tick: Int) = bars.lastOrNull { it.start <= tick }

    companion object {
        /** Ordem de execução dos compassos: ritornelos, casas e saltos. Depois do salto nada se repete e só a última casa toca. */
        fun order(ms: List<Measure>): List<Int> {
            val out = mutableListOf<Int>()
            var i = 0; var from = 0; var pass = 1; var jump: Jump? = null
            fun last(i: Int): Boolean { val v = ms[i].volta ?: return true; return (i downTo 0).takeWhile { ms[it].volta != null }.plus((i until ms.size).takeWhile { ms[it].volta != null }).all { ms[it].volta!! <= v } }
            while (i < ms.size) {
                val m = ms[i]
                if (jump != null) {
                    if (!last(i)) { i++; continue }
                    out += i
                    if (m.fine && !jump.coda) break
                    val to = if (m.toCoda && jump.coda) (i + 1 until ms.size).firstOrNull { ms[it].coda } else null
                    if (to != null) jump = Jump.DC          // já na coda: segue até o fim
                    i = to ?: (i + 1); continue
                }
                if (m.repeatStart && from != i) { from = i; pass = 1 }
                if (m.volta != null && m.volta != pass) {
                    if (ms.drop(i).takeWhile { it.volta != null }.any { it.volta == pass }) { i++; continue }
                    // sem casa para esta passagem: segue para depois das casas
                    while (i < ms.size && ms[i].volta != null) i++
                    from = i; pass = 1
                    continue
                }
                if (m.volta == null && i > 0 && ms[i - 1].volta != null && from != i) { from = i; pass = 1 }
                out += i
                if (m.repeatEnd) {
                    // a última casa não volta: não há outra para a passagem seguinte
                    val again = if (m.volta == null) pass == 1 else m.volta == 1 || ms.drop(i + 1).takeWhile { it.volta != null }.any { it.volta!! > m.volta }
                    if (again) { pass++; i = from; continue }
                    from = i + 1; pass = 1
                }
                if (m.jump != null) { jump = m.jump; i = if (jump.segno) (i downTo 0).firstOrNull { ms[it].segno } ?: 0 else 0; continue }
                i++
            }
            return out.ifEmpty { ms.indices.toList() }
        }

        fun of(score: Score): Performance {
            val order = order(score.measures)
            val bars = mutableListOf<PlayBar>(); val tempos = mutableListOf<Tempo>(); val clicks = mutableListOf<Click>()
            val bpmAt = score.measures.runningFold(100.0) { b, m -> m.bpm ?: b }.drop(1)
            var t = 0
            for (m in order) {
                val cap = score.capacity(m)
                bars += PlayBar(m, t, cap, maxOf(cap, score.times[m].ticks), score.times[m].beat)
                if (tempos.lastOrNull()?.bpm != bpmAt[m]) tempos += Tempo(t, bpmAt[m])
                val beat = score.times[m].beat; val pick = (score.times[m].ticks - cap).coerceAtLeast(0)
                for (b in 0 until score.times[m].ticks step beat) if (b >= pick) clicks += Click(t + b - pick, b == 0)
                t += cap
            }
            val notes = mutableListOf<PlayNote>()
            val holds = mutableMapOf<Int, Int>()    // fermatas: início → fim
            score.parts.forEachIndexed { p, part ->
                for (st in part.staves) staff(score, p, part, st, bars, notes, holds)
            }
            // A fermata estica o andamento do trecho em que ocorre.
            var held = 0        // fermatas que se sobrepõem são uma só
            for ((a, b) in holds.toSortedMap()) {
                if (a < held) continue
                val i = tempos.indexOfLast { it.tick <= a }
                val base = tempos[i].bpm
                if (tempos.any { it.tick in (a + 1) until b }) continue
                held = b
                if (tempos[i].tick == a) tempos[i] = Tempo(a, base / 1.8) else tempos.add(i + 1, Tempo(a, base / 1.8))
                val j = tempos.indexOfLast { it.tick <= a } + 1
                if (tempos.getOrNull(j)?.tick != b) tempos.add(j, Tempo(b, base))
            }
            return Performance(notes.sortedBy { it.start }, bars, tempos, clicks, chords(score, bars))
        }

        /** Baixo na oitava do Dó 2 e o resto perto do Dó central. Cada cifra dura até a próxima, de qualquer pauta, e é atacada de novo em cada compasso. */
        private fun chords(score: Score, bars: List<PlayBar>): List<PlayNote> {
            /** Teclas de cada instante escrito do compasso; a mesma cifra em duas pautas soma as mesmas teclas. */
            val written = score.measures.indices.map { m -> java.util.TreeMap<Int, Set<Int>>().also { at ->
                for (part in score.parts) for (st in part.staves) for (c in st.bars[m].chords) if (c.tick < score.capacity(m)) {
                    val up = if (score.concert || part.inst.drums) 0 else part.inst.semis
                    val (r, _, bass) = Chords.parts(c.text) ?: continue
                    val root = Chords.pitch(r).midi + up; val low = bass?.let { Chords.pitch(it).midi + up } ?: root
                    at.merge(c.tick, setOf(36 + low.mod(12)) + Chords.tones(c.text).map { 55 + (root + it - 55).mod(12) }) { a, b -> a + b }
                } } }
            val before = written.runningFold(emptySet<Int>()) { k, at -> at.lastEntry()?.value ?: k }
            return bars.flatMap { b -> val l = (if (0 in written[b.measure]) emptyList() else listOf(0 to before[b.measure])) + written[b.measure].map { it.key to it.value }
                l.flatMapIndexed { i, (t, keys) -> keys.map { PlayNote(score.parts.size + 1, it, 58, b.start + t, b.start + (l.getOrNull(i + 1)?.first ?: b.length) - TPQ / 16) } } }
        }

        private fun staff(score: Score, p: Int, part: Part, st: Staff, bars: List<PlayBar>, out: MutableList<PlayNote>, holds: MutableMap<Int, Int>) {
            // Dinâmica escrita: velocidade por posição (compasso, tick), com garfos interpolados.
            data class Pos(val m: Int, val t: Int)
            fun Event.lasting() = dynamic != null && dynamic != Dynamic.SF && dynamic != Dynamic.SFZ
            // a pauta sem dinâmica própria, como a da mão esquerda, segue a outra da mesma parte
            fun marked(s: Staff) = s.spans.any { it.type.wedge } || s.bars.any { b -> b.voices.any { v -> v.any { it.lasting() } } }
            val lead = if (marked(st)) st else part.staves.firstOrNull(::marked) ?: st
            val pos = HashMap<Long, Pos>()
            val hits = HashMap<Int, Int>()          // ataques que não mudam a dinâmica do que vem depois
            val marks = sortedMapOf<Int, Int>()      // posição absoluta escrita → velocidade
            val starts = score.measures.indices.runningFold(0) { a, m -> a + score.capacity(m) }
            for (s in setOf(st, lead)) s.bars.forEachIndexed { m, b -> for (v in b.voices) { var t = 0; for (e in v) {
                pos[e.id] = Pos(m, t)
                e.dynamic?.let { d -> val at = starts[m] + t
                    if (s === lead && e.lasting()) marks[at] = (if (d == Dynamic.FP) Dynamic.P else d).velocity
                    if (s === st && (!e.lasting() || d == Dynamic.FP)) hits[at] = d.velocity }
                t += e.ticks
            } } }
            fun abs(id: Long) = pos[id]?.let { starts[it.m] + it.t }
            class Ramp(val a: Int, val b: Int, val v0: Int, val v1: Int)
            val ramps = lead.spans.filter { it.type.wedge }.mapNotNull { s ->
                val a = abs(s.start) ?: return@mapNotNull null; val b = abs(s.end) ?: return@mapNotNull null
                val v0 = marks.headMap(a + 1).values.lastOrNull() ?: 76
                val target = marks.tailMap(a + 1).entries.firstOrNull { it.key <= b + TPQ }?.value
                Ramp(a, b, v0, target ?: (v0 + if (s.type == SpanType.CRESCENDO) 24 else -24).coerceIn(15, 125))
            }.sortedBy { it.a }
            for (r in ramps) marks.putIfAbsent(r.b, r.v1)
            fun vel(at: Int): Int {
                hits[at]?.let { return it }
                val r = ramps.lastOrNull { at in it.a..it.b }
                if (r != null && r.b > r.a) return r.v0 + (r.v1 - r.v0) * (at - r.a) / (r.b - r.a)
                return marks.headMap(at + 1).values.lastOrNull() ?: 76
            }
            val slurs = st.spans.filter { it.type == SpanType.SLUR }.mapNotNull { s -> val a = abs(s.start); val b = abs(s.end); if (a != null && b != null) a until b else null }

            val nv = st.bars.maxOf { it.voices.size }
            for (v in 0 until nv) {
                var open = HashMap<Int, PlayNote>()          // notas ligadas à espera do próximo evento
                for (bar in bars) {
                    var t = 0
                    val key = score.writtenKey(part, bar.measure); val evs = st.bars[bar.measure].voices.getOrElse(v) { emptyList() }
                    // suingue: a segunda colcheia do tempo atrasa um terço; tempos com figuras menores ou quiálteras ficam retos
                    val pick = (score.times[bar.measure].ticks - bar.length).coerceAtLeast(0); val swing = score.swings[bar.measure] && score.times[bar.measure].unit <= 4
                    val straight = if (swing) evs.runningFold(pick) { a, e -> a + e.ticks }.filter { it % (TPQ / 2) != 0 }.map { it / TPQ }.toSet() else emptySet()
                    fun swung(at: Int) = bar.start + at + if (swing && (at + pick) % TPQ == TPQ / 2 && (at + pick) / TPQ !in straight) TPQ / 6 else 0
                    for (e in evs) {
                        val s = swung(t); val end = swung(t + e.ticks); val len = end - s
                        val w = starts[bar.measure] + t
                        val a = e.articulations
                        if (Articulation.FERMATA in a) holds[s] = maxOf(end, holds[s] ?: 0)
                        val gate = when {
                            Articulation.STACCATISSIMO in a -> .3
                            Articulation.STACCATO in a -> .5
                            Articulation.MARCATO in a -> .8
                            slurs.any { w in it } -> 1.0
                            Articulation.TENUTO in a -> 1.0
                            else -> .92
                        }
                        val vl = (vel(w) + (if (Articulation.ACCENT in a) 18 else 0) + (if (Articulation.MARCATO in a) 26 else 0)).coerceIn(1, 127)
                        val next = HashMap<Int, PlayNote>()
                        // apoggiaturas: antes do tempo; no começo da música, atrasam a nota
                        val gl = minOf(TPQ / 8, len / 8); val gs = if (e.graces.isEmpty() || s >= gl * e.graces.size) s else s + gl * e.graces.size
                        e.graces.forEachIndexed { i, g -> val a0 = gs - gl * (e.graces.size - i); out += PlayNote(p, score.sounding(part, g).coerceIn(0, 127), (vl * .85).toInt().coerceAtLeast(1), a0, a0 + gl) }
                        for (n in e.notes) {
                            val k = score.sounding(part, n.pitch).coerceIn(0, 127)
                            val before = open.remove(k); val held = before?.takeIf { it.end == s }
                            if (held == null) before?.let { out += it }     // o compasso acabou antes da continuação
                            val cut = if (n.tie) end else s + (len * gate).toInt()
                            if (Articulation.TRILL in a && !part.inst.drums) {
                                val d = n.pitch.diatonic + 1
                                val up = score.sounding(part, Pitch.ofDiatonic(d, keyAlter(d.mod(7), key)))
                                val step = minOf(TPQ / 8, len)
                                held?.let { out += it }
                                for (q in 0 until len / step) out += PlayNote(p, if (q % 2 == 0) k else up, vl, s + q * step, s + (q + 1) * step)
                                continue
                            }
                            if (e.tremolo > 0) {
                                val step = (TPQ shr (e.dur.base.flags + e.tremolo)).coerceAtMost(len); val times = len / step
                                held?.let { out += it }
                                for (q in 0 until times) out += PlayNote(p, k, vl, s + q * step, if (q == times - 1) end else s + (q + 1) * step)
                                continue
                            }
                            val pn = PlayNote(p, k, held?.velocity ?: vl, held?.start ?: gs, cut)
                            if (n.tie) next[k] = pn else out += pn
                        }
                        out += open.values      // ligadura sem continuação
                        open = next
                        t += e.ticks
                    }
                }
                out += open.values
            }
        }
    }
}
