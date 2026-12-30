package app.pautas.core.edit

import app.pautas.core.model.*
import kotlin.math.max

/** Edição recusada; a mensagem vai para a tela. */
class EditException(message: String) : Exception(message)

/**
 * Trecho copiado: para cada pauta selecionada, os eventos de cada compasso, com as ligaduras e os garfos entre eles e as cifras acima deles
 * (as do primeiro compasso contam a partir da primeira nota copiada). [from]: instrumento de cada pauta, para a música soar igual em outro.
 */
data class Clip(val staves: List<List<List<List<Event>>>>, val spans: List<List<Span>> = emptyList(), val chords: List<List<List<ChordAt>>> = emptyList(), val from: List<Instrument> = emptyList())

/**
 * Operações de edição. Todas são puras: recebem a partitura e devolvem outra (estrutura compartilhada),
 * o que torna desfazer/refazer uma simples pilha de referências.
 */
class Edits(private val newId: () -> Long) {

    // ---- criação ----

    fun newScore(
        title: String, composer: String, instruments: List<String>,
        time: TimeSig = TimeSig(4, 4), key: Int = 0, bpm: Double = 100.0, bars: Int = 16, pickup: Int? = null,
    ): Score {
        val measures = List(bars) { i ->
            if (i == 0) Measure(time, key, bpm, length = pickup?.takeIf { it < time.ticks })
            else Measure(barline = if (i == bars - 1) Barline.FINAL else Barline.NORMAL)
        }
        return instruments.fold(Score(title, composer, measures, emptyList())) { s, id -> addPart(s, id) }
    }

    fun addPart(score: Score, instrument: String): Score {
        val inst = Instrument.byId(instrument)
        val same = score.parts.count { it.instrument == inst.id }
        val names = score.parts.map { it.name }.toSet()
        val part = Part(newId(), inst.id, if (same == 0) inst.label else generateSequence(same + 1) { it + 1 }.map { "${inst.label} $it" }.first { it !in names },
            inst.clefs.map { c -> Staff(c, List(score.measures.size) { Bar() }) })
        return score.copy(parts = score.parts.map { p ->
            if (same == 1 && p.instrument == inst.id && p.name == inst.label) p.copy(name = "${inst.label} 1") else p
        } + part)
    }

    // ---- acesso ----

    private fun Score.editStaff(p: Int, s: Int, f: (Staff) -> Staff) = copy(parts = parts.mapAt(p) { part ->
        part.copy(staves = part.staves.mapAt(s, f))
    })

    private fun Score.editVoice(l: Loc, f: (List<Event>) -> List<Event>) = editStaff(l.part, l.staff) { st ->
        st.copy(bars = st.bars.mapAt(l.measure) { b ->
            val vs = b.voices + List(maxOf(0, l.voice + 1 - b.voices.size)) { emptyList() }
            b.copy(voices = vs.mapAt(l.voice, f).dropLastWhile { it.isEmpty() }.ifEmpty { listOf(emptyList()) })
        })
    }

    /** Aplica [f] aos eventos de [ids]. */
    fun mapEvents(score: Score, ids: Set<Long>, f: (Event, Part, Int) -> Event): Score = score.copy(parts = score.parts.map { part ->
        part.copy(staves = part.staves.map { st ->
            var hit = false
            val bars = st.bars.mapIndexed { m, b ->
                if (b.voices.none { v -> v.any { it.id in ids } }) b
                else { hit = true; b.copy(voices = b.voices.map { v -> v.map { if (it.id in ids) f(it, part, m) else it } }) }
            }
            if (hit) st.copy(bars = bars) else st
        })
    })

    fun find(score: Score, id: Long): Loc? = score.locate().firstOrNull { it.second.id == id }?.first

    // ---- notas ----

    /** Alteração de uma nota nova na linha/espaço [diatonic]: acidente anterior no compasso ou armadura. */
    fun defaultAlter(score: Score, l: Loc, diatonic: Int): Int {
        val part = score.parts[l.part]
        if (part.inst.drums) return 0
        var t = 0
        val at = score.voice(l).take(l.index).sumOf { it.ticks }
        var best: Pair<Int, Int>? = null
        for (v in score.bar(l.part, l.staff, l.measure).voices) {
            t = 0
            for (e in v) {
                if (t < at) (e.notes.firstOrNull { it.pitch.diatonic == diatonic }?.pitch ?: e.graces.lastOrNull { it.diatonic == diatonic })?.let { p -> if (best == null || t >= best!!.first) best = t to p.alter }
                t += e.ticks
            }
        }
        return best?.second ?: keyAlter(diatonic.mod(7), score.writtenKey(part, l.measure))
    }

    /** Insere [e] na posição [l]; o que vem depois é deslocado. Cedem espaço as pausas finais e, se não bastarem, as que vêm logo depois. */
    fun insert(score: Score, l: Loc, e: Event): Score {
        val cap = score.capacity(l.measure)
        return cleanSpans(score.editVoice(l) { v ->
            val i = l.index.coerceIn(0, v.size); val inside = v.getOrNull(i - 1)?.dur?.tuplet?.id
            if (inside != null && inside == v.getOrNull(i)?.dur?.tuplet?.id) throw EditException("Não dá para pôr outra figura no meio de uma quiáltera. Troque uma pausa dela por uma nota do mesmo valor")
            val out = v.toMutableList().apply { add(i, e) }
            while (out.sumOf { it.ticks } > cap && out.last().isRest && out.last().dur.tuplet == null && out.last().id != e.id) out.removeAt(out.lastIndex)
            val next = out.indexOfFirst { it.id == e.id } + 1
            while (out.sumOf { it.ticks } > cap && out.getOrNull(next)?.let { it.isRest && it.dur.tuplet == null } == true) {
                out.removeAt(next)
                val left = cap - out.sumOf { it.ticks }
                if (left > 0 && next < out.size) out.addAll(next, restsAt(0, left, newId))
            }
            if (out.sumOf { it.ticks } > cap) throw EditException("Não cabe no compasso ${l.measure + 1}")
            out
        }, score)
    }

    /** Põe [e] no lugar da pausa [id] e, se ela for curta, das pausas seguintes; null quando não cabe ali. */
    fun over(score: Score, id: Long, e: Event): Score? {
        val l = find(score, id) ?: return null; val v = score.voice(l); val r = v[l.index]
        if (!r.isRest) return null
        if (r.dur.tuplet != null) return if (e.dur == r.dur.copy(tuplet = null)) cleanSpans(score.editVoice(l) { v.map { if (it.id == id) e.copy(dur = r.dur) else it } }, score) else null
        var need = e.ticks; var k = l.index
        while (need > 0 && k < v.size && v[k].isRest && v[k].dur.tuplet == null) need -= v[k++].ticks
        if (need > 0 && (k < v.size || v.sumOf { it.ticks } + need > score.capacity(l.measure))) return null
        return cleanSpans(score.editVoice(l) { v.take(l.index) + e + (if (need < 0) restsAt(0, -need, newId) else emptyList()) + v.drop(k) }, score)
    }

    /** Acrescenta (ou retira, se já existe) a altura no acorde. Numa pausa, transforma-a em nota. */
    fun toggleNote(score: Score, id: Long, pitch: Pitch): Score = cleanTies(mapEvents(score, setOf(id)) { e, _, _ ->
        val has = e.notes.any { it.pitch.diatonic == pitch.diatonic }
        if (has && e.notes.size == 1) e
        else if (has) e.copy(notes = e.notes.filter { it.pitch.diatonic != pitch.diatonic })
        else e.copy(notes = (e.notes + Note(pitch)).sortedBy { it.pitch })
    }, score)

    /** Notas viram pausas (removidas se no fim da voz); pausas são removidas. Uma quiáltera só some inteira, para não sobrar fração de tempo. */
    fun delete(score: Score, ids: Set<Long>): Score = cleanSpans(score.copy(parts = score.parts.map { part ->
        part.copy(staves = part.staves.map { st ->
            st.copy(bars = st.bars.map { b ->
                if (b.voices.none { v -> v.any { it.id in ids } }) b
                else b.copy(voices = b.voices.map { v ->
                    val groups = v.filter { it.dur.tuplet != null }.groupBy { it.dur.tuplet!!.id }.values
                    val gone = groups.filter { g -> g.any { it.id in ids } && g.all { it.id in ids || it.isRest } }
                    val dead = ids + gone.flatten().map { it.id }; val first = gone.associateBy { it[0].id }
                    val kept = groups.filter { it !in gone }.flatten().map { it.id }.toSet()
                    val lastKept = v.indexOfLast { it.id !in dead || it.id in kept }
                    v.take(lastKept + 1).flatMap { e ->
                        first[e.id]?.let { g -> return@flatMap restsAt(0, g.sumOf { it.ticks }, newId) }
                        if (gone.any { e in it }) emptyList() else listOfNotNull(if (e.id !in ids) e
                        else if (e.isRest && e.dur.tuplet == null) null
                        else Event(e.id, e.dur))
                    }
                }.dropLastWhile { it.isEmpty() }.ifEmpty { listOf(emptyList()) })
            })
        })
    }), score)

    /**
     * Apaga cada símbolo de [marks] sozinho, sem levar os vizinhos. O que não pode sair (por exemplo, a única clave da pauta)
     * vira mensagem quando nada mais foi apagado.
     */
    fun erase(score: Score, marks: Collection<Mark>): Score {
        var out = score; var done = false; var refused: EditException? = null
        fun attempt(f: () -> Score) { try { out = f(); done = true } catch (e: EditException) { refused = refused ?: e } }
        val heads = marks.filterIsInstance<Mark.Head>().groupBy { it.id }
        val gone = marks.filterIsInstance<Mark.Whole>().map { it.id } + heads.filter { (id, l) -> find(score, id)?.let { score.event(it).notes.size <= l.size } == true }.keys
        // fórmula e compassos por último: mudam o endereço do resto
        val (late, early) = marks.partition { it is Mark.Time || it is Mark.Bar }
        // de trás para a frente: apagar uma apoggiatura renumera as seguintes
        for (k in early.sortedByDescending { (it as? Mark.Grace)?.index ?: 0 }) when {
            k is Mark.Whole || k is Mark.OfEvent && k.id in gone -> {}
            k is Mark.Flag -> k.ids.filter { it !in gone }.let { l -> if (l.isNotEmpty()) attempt { l.fold(out) { s, id -> longer(s, id) } } }
            else -> attempt { erase(out, k) }
        }
        if (gone.isNotEmpty()) attempt { delete(out, gone.toSet()) }
        late.sortedByDescending { if (it is Mark.Bar) it.measure + out.measures.size else (it as Mark.Time).measure }.forEach { k -> attempt { erase(out, k) } }
        refused?.let { if (!done) throw it }
        return out
    }

    /** A figura sem uma das bandeirolas. */
    private fun longer(s: Score, id: Long): Score { val d = s.event(find(s, id) ?: return s).dur; return if (d.base.flags == 0) s else setDuration(s, id, Base.entries[d.base.ordinal - 1], d.dots) }

    private fun erase(s: Score, k: Mark): Score {
        fun event(f: (Event) -> Event) = mapEvents(s, setOf((k as Mark.OfEvent).id)) { e, _, _ -> f(e) }
        return when (k) {
            is Mark.Head -> cleanTies(event { e -> e.copy(notes = e.notes.filter { it.pitch.diatonic != k.diatonic }) }, s)
            is Mark.Accidental -> { val l = find(s, k.id) ?: return s
                setAlter(s, setOf(k.id), s.event(l).graces.lastOrNull { it.diatonic == k.diatonic }?.alter ?: defaultAlter(s, l, k.diatonic), k.diatonic) }
            is Mark.Dot -> s.event(find(s, k.id) ?: return s).dur.let { setDuration(s, k.id, it.base, max(0, it.dots - 1)) }
            is Mark.Art -> event { it.copy(articulations = it.articulations - k.a) }
            is Mark.Dyn -> event { it.copy(dynamic = null) }
            is Mark.Tremolo -> event { it.copy(tremolo = 0) }
            is Mark.Words -> event { it.copy(text = null) }
            is Mark.Tie -> event { e -> e.copy(notes = e.notes.map { if (it.pitch.diatonic == k.diatonic) it.copy(tie = false) else it }) }
            is Mark.Group -> toggleTuplet(s, setOf(k.id), 3, 2)
            is Mark.Grace -> event { e -> e.copy(graces = e.graces.filterIndexed { i, _ -> i != k.index }) }
            is Mark.Lyric -> event { e -> e.copy(lyrics = e.lyrics.mapIndexed { i, t -> if (i == k.verse) "" else t }.dropLastWhile { it.isEmpty() }) }
            is Mark.Chord -> setChord(s, k.part, k.staff, k.measure, k.tick, "")
            is Mark.Drawn -> s.copy(drawings = s.drawings.filter { it.id != k.id })
            is Mark.Line -> if (k.span.type.octave != 0) dropOttava(s, k.span) else s.copy(parts = s.parts.map { p -> p.copy(staves = p.staves.map { st -> if (k.span in st.spans) st.copy(spans = st.spans - k.span) else st }) })
            is Mark.ClefAt -> {
                val part = s.parts[k.part]; val st = part.staves[k.staff]; val first = part.inst.clefs.getOrElse(k.staff) { st.clef }
                when {
                    k.tick > 0 || k.measure > 0 && st.bars[k.measure].clef != null -> removeClef(s, k.part, k.staff, k.measure, k.tick)
                    k.measure > 0 -> throw EditException("Esta clave repete a que vem de antes. Apague a do compasso ${1 + (st.bars.take(k.measure).indexOfLast { it.clef != null || it.changes.isNotEmpty() }).coerceAtLeast(0)}")
                    st.clef != first -> setClef(s, k.part, k.staff, 0, first)
                    else -> throw EditException("A pauta precisa de uma clave. Toque nela com a caneta para trocá-la")
                }
            }
            is Mark.Key -> when {
                s.measures[k.measure].key == null -> throw EditException("Esta armadura repete a que vem de antes. Apague a do compasso ${1 + s.measures.take(k.measure).indexOfLast { it.key != null }.coerceAtLeast(0)}")
                k.measure == 0 -> setKey(s, 0, 0)
                else -> editMeasure(s, k.measure) { it.copy(key = null) }
            }
            is Mark.Time -> when {
                k.measure > 0 -> editMeasure(setTime(s, k.measure, s.times[k.measure - 1]), k.measure) { it.copy(time = null) }
                s.times[0].let { it.beats == 4 && it.unit == 4 } -> throw EditException("A partitura precisa de uma fórmula de compasso. Para trocá-la, use o botão Compasso")
                else -> setTime(s, 0, TimeSig(4, 4))
            }
            is Mark.Bar -> s.measures[k.measure].let { m -> when {
                m.repeatEnd -> editMeasure(s, k.measure) { it.copy(repeatEnd = false) }
                m.barline != Barline.NORMAL -> editMeasure(s, k.measure) { it.copy(barline = Barline.NORMAL) }
                // a barra escrita no fim da partitura criou um compasso, ainda vazio
                k.measure == s.measures.size - 2 && s.measures.last().let { it.time == null && it.key == null } && s.parts.all { p -> p.staves.all { st -> st.bars.last().let { it.isEmpty && it.clef == null && it.changes.isEmpty() && it.chords.isEmpty() } } } ->
                    deleteMeasures(s, k.measure + 1, k.measure + 1)
                else -> throw EditException("A barra simples separa os compassos. Para tirar um compasso, use o botão Compasso")
            } }
            is Mark.Repeat -> editMeasure(s, k.measure) { it.copy(repeatStart = false) }
            is Mark.Sign -> editMeasure(s, k.measure) { if (k.coda) it.copy(coda = false) else it.copy(segno = false) }
            is Mark.Rehearsal -> toggleRehearsal(s, k.measure)
            is Mark.Jump -> editMeasure(s, k.measure) { it.copy(toCoda = false, fine = false, jump = null) }
            is Mark.Whole, is Mark.Flag -> s
        }
    }

    /** Desfaz a ligadura de valor das notas que a edição afastou da continuação; confere também os eventos de [new], que não estavam em [old]. */
    private fun cleanTies(score: Score, old: Score, new: Collection<Long> = emptyList()): Score {
        val was = HashMap<Long, Pair<Event, Event?>>()
        eachVoice(old) { v -> v.forEachIndexed { i, e -> if (e.notes.any { it.tie }) was[e.id] = e to v.getOrNull(i + 1) } }
        val next = HashMap<Long, Set<Int>>()
        eachVoice(score) { v -> v.forEachIndexed { i, e -> val b = v.getOrNull(i + 1)
            if (e.notes.any { it.tie } && (e.id in new || was[e.id]?.let { (a, z) -> a !== e || z !== b } == true)) next[e.id] = b?.notes.orEmpty().map { it.pitch.midi }.toSet() } }
        return if (next.isEmpty()) score else mapEvents(score, next.keys) { e, _, _ -> e.copy(notes = e.notes.map { it.copy(tie = it.tie && it.pitch.midi in next.getValue(e.id)) }) }
    }

    /** Linha que perdeu uma ponta vai até a nota mais próxima que sobrou; sem notas para ligar, some. O mesmo cuidado com as ligaduras de valor. */
    private fun cleanSpans(edited: Score, old: Score, new: Collection<Long> = emptyList()): Score {
        val score = cleanTies(edited, old, new)
        val live = score.locate().filter { !it.second.isRest }.map { it.second.id }.toHashSet()
        val all = score.locate().map { it.second.id }.toHashSet()
        return score.copy(parts = score.parts.mapIndexed { pi, p -> p.copy(staves = p.staves.mapIndexed { si, st ->
            if (st.spans.isEmpty()) st else st.copy(spans = st.spans.mapNotNull { sp ->
                val ok = if (sp.type == SpanType.SLUR) live else all
                if (sp.start in ok && sp.end in ok) return@mapNotNull sp
                val bars = old.parts[pi].staves[si].bars
                val v = (0 until bars.maxOf { it.voices.size }).map { v -> bars.flatMap { it.voices.getOrElse(v) { emptyList() } }.map { it.id } }.firstOrNull { sp.start in it && sp.end in it } ?: return@mapNotNull null
                val left = v.subList(v.indexOf(sp.start), max(v.indexOf(sp.start), v.indexOf(sp.end)) + 1).filter { it in ok }
                if (left.size < (if (sp.type.octave != 0) 1 else 2)) null else sp.copy(start = left.first(), end = left.last())
            }.distinct())
        }) })
    }

    /** Muda a figura de [id]. Ao encurtar, completa com pausas; ao alongar, consome as pausas seguintes. */
    fun setDuration(score: Score, id: Long, base: Base, dots: Int): Score {
        val l = find(score, id) ?: return score
        val v = score.voice(l)
        val old = v[l.index]
        if (base.ordinal + dots > Base.N64.ordinal) throw EditException("Figura curta demais para esse ponto")
        val e = old.copy(dur = Duration(base, dots, old.dur.tuplet))
        var diff = e.ticks - old.ticks
        if (diff == 0) return score
        if (old.dur.tuplet != null) throw EditException("Desfaça a quiáltera antes de mudar a figura")
        val after = v.drop(l.index + 1).toMutableList()
        if (diff < 0) {
            if (after.isNotEmpty()) after.addAll(0, restsAt(0, -diff, newId))
        } else {
            while (diff > 0 && after.firstOrNull()?.isRest == true && after[0].dur.tuplet == null) diff -= after.removeAt(0).ticks
            if (diff < 0) after.addAll(0, restsAt(0, -diff, newId))
        }
        val out = v.take(l.index) + e + after
        if (out.sumOf { it.ticks } > score.capacity(l.measure)) throw EditException("Não cabe no compasso ${l.measure + 1}")
        return cleanSpans(score.editVoice(l) { out }, score)
    }

    /** Move por graus da escala, respeitando a armadura. */
    fun moveSteps(score: Score, ids: Set<Long>, steps: Int): Score = cleanTies(mapEvents(score, ids) { e, part, m ->
        e.copy(notes = e.notes.map { n ->
            val d = (n.pitch.diatonic + steps).coerceIn(5, 65)
            n.copy(pitch = Pitch.ofDiatonic(d, if (part.inst.drums) 0 else keyAlter(d.mod(7), score.writtenKey(part, m))))
        }, graces = e.graces.map { g -> (g.diatonic + steps).coerceIn(5, 65).let { d -> Pitch.ofDiatonic(d, if (part.inst.drums) 0 else keyAlter(d.mod(7), score.writtenKey(part, m))) } })
    }, score)

    fun transpose(score: Score, ids: Set<Long>, semitones: Int): Score = cleanTies(mapEvents(score, ids) { e, part, m ->
        fun move(p: Pitch) = if (semitones % 12 == 0) p.copy(octave = p.octave + semitones / 12) else Pitch.ofMidi((p.midi + semitones).coerceIn(12, 120), score.writtenKey(part, m))
        if (part.inst.drums) e else e.copy(notes = e.notes.map { it.copy(pitch = move(it.pitch)) }, graces = e.graces.map(::move))
    }, score)

    /** Muda a música inteira de tom: notas, armaduras e cifras. A grafia segue a distância entre as armaduras. */
    fun transposeAll(score: Score, semitones: Int): Score {
        if (semitones == 0) return score
        val r = (7 * semitones).mod(12)
        // entre tons enarmônicos, o de menos acidentes; as mudanças de armadura no meio seguem a mesma conta
        fun key(k: Int) = listOf(k + r, k + r - 12, k + r - 24).minBy { kotlin.math.abs(it) }
        val out = score.copy(measures = score.measures.mapIndexed { m, x -> if (m == 0 || x.key != null) x.copy(key = key(score.keys[m])) else x })
        return out.copy(parts = score.parts.map { p -> p.copy(staves = p.staves.map { st -> st.copy(bars = st.bars.mapIndexed { m, b ->
            fun mover(a: Int, z: Int): (Pitch) -> Pitch = { q -> val f = z - a; val n = Pitch.ofDiatonic(q.diatonic + 4 * f + 7 * ((semitones - 7 * f) / 12)); val alter = q.midi + semitones - n.midi
                if (alter in -2..2) n.copy(alter = alter) else Pitch.ofMidi(q.midi + semitones, z) }
            val move = if (p.inst.drums) mover(score.keys[m], out.keys[m]) else mover(score.writtenKey(p, m), out.writtenKey(p, m))
            fun note(q: Pitch) = if (p.inst.drums) q else move(q).also { if (it.midi !in 12..120) throw EditException("No compasso ${m + 1} há notas que sairiam do alcance. Escolha um intervalo menor") }
            b.copy(voices = b.voices.map { v -> v.map { e -> e.copy(notes = e.notes.map { it.copy(pitch = note(it.pitch)) }, graces = e.graces.map(::note)) } }, chords = b.chords.map { it.copy(text = Chords.map(it.text, move)) })
        }) }) })
    }

    /** Aplica o acidente às notas de [ids] ([diatonic] restringe a uma nota do acorde) e às que estão ligadas a elas. */
    fun setAlter(score: Score, ids: Set<Long>, alter: Int, diatonic: Int? = null): Score {
        val hit = HashSet<Pair<Long, Int>>()
        for ((_, e) in score.locate()) if (e.id in ids) for (n in e.notes) if (diatonic == null || n.pitch.diatonic == diatonic) hit += e.id to n.pitch.diatonic
        eachVoice(score) { v ->
            val ties = v.zipWithNext().flatMap { (a, b) -> a.notes.filter { n -> n.tie && b.notes.any { it.pitch == n.pitch } }.map { n -> n.pitch.diatonic.let { (a.id to it) to (b.id to it) } } }
            for ((a, b) in ties) if (a in hit) hit += b
            for ((a, b) in ties.asReversed()) if (b in hit) hit += a
        }
        return mapEvents(score, hit.map { it.first }.toSet()) { e, _, _ -> e.copy(notes = e.notes.map { n -> if (e.id to n.pitch.diatonic in hit) n.copy(pitch = n.pitch.copy(alter = alter)) else n }) }
    }

    fun toggleArticulation(score: Score, ids: Set<Long>, a: Articulation): Score {
        val on = score.locate().any { it.second.id in ids && (!it.second.isRest || a == Articulation.FERMATA) && a !in it.second.articulations }
        return mapEvents(score, ids) { e, _, _ ->
            if (e.isRest && a != Articulation.FERMATA) e
            else e.copy(articulations = if (on) e.articulations + a else e.articulations - a)
        }
    }

    /** Põe [strokes] traços de trêmulo nas notas ou os retira, se todas já os têm. */
    fun toggleTremolo(score: Score, ids: Set<Long>, strokes: Int): Score {
        val off = score.locate().filter { it.second.id in ids && !it.second.isRest }.all { it.second.tremolo == strokes }
        return mapEvents(score, ids) { e, _, _ -> if (e.isRest) e else e.copy(tremolo = if (off) 0 else strokes) }
    }

    fun setDynamic(score: Score, ids: Set<Long>, d: Dynamic?) = mapEvents(score, ids) { e, _, _ -> e.copy(dynamic = d) }
    fun setText(score: Score, id: Long, t: String?) = mapEvents(score, setOf(id)) { e, _, _ -> e.copy(text = t?.trim()?.ifEmpty { null }) }

    /** Acrescenta uma apoggiatura antes da nota [id], depois das que já houver; a mesma altura de novo a retira. */
    fun toggleGrace(score: Score, id: Long, pitch: Pitch): Score = mapEvents(score, setOf(id)) { e, _, _ ->
        if (e.isRest) throw EditException("A apoggiatura precisa de uma nota depois dela")
        val has = e.graces.any { it.diatonic == pitch.diatonic }
        if (!has && e.graces.size >= 6) throw EditException("No máximo seis apoggiaturas por nota")
        e.copy(graces = if (has) e.graces.filter { it.diatonic != pitch.diatonic } else e.graces + pitch)
    }

    // ---- letra ----

    /** Notas que recebem sílaba a partir de [id], na mesma voz: as que não são continuação de uma ligadura. */
    private fun singable(score: Score, id: Long): List<Event> {
        val l = find(score, id) ?: return emptyList()
        var tied = false
        return score.parts[l.part].staves[l.staff].bars.flatMap { it.voices.getOrElse(l.voice) { emptyList() } }
            .filter { e -> val sing = !e.isRest && !tied; tied = !e.isRest && e.notes.all { it.tie }; sing }.dropWhile { it.id != id }
    }

    /** Letra da [verse]ª estrofe a partir da nota [id], como se digita. */
    fun lyrics(score: Score, id: Long, verse: Int): String = buildString {
        for (e in singable(score, id)) { val s = e.lyrics.getOrElse(verse) { "" }.ifEmpty { "*" }; if (isNotEmpty() && !endsWith("-")) append(' '); append(s) }
    }.trimEnd('*', ' ')

    /** Distribui [text] a partir da nota [id]: espaço separa palavras, "-" separa sílabas, "_" prolonga a anterior e "*" pula uma nota. */
    fun setLyrics(score: Score, id: Long, verse: Int, text: String): Score {
        val to = singable(score, id)
        if (to.isEmpty()) throw EditException("Escolha uma nota, e não uma pausa ou o fim de uma ligadura")
        val syl = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { w -> w.split("-").filter { it.isNotEmpty() }.let { l -> l.mapIndexed { i, s -> if (i < l.lastIndex || w.endsWith("-")) "$s-" else s } } }
        if (syl.size > to.size) throw EditException("Faltam notas para ${syl.size - to.size} sílaba(s) no fim da letra")
        val new = to.withIndex().associate { (i, e) -> e.id to syl.getOrElse(i) { "" }.let { if (it == "*") "" else it } }
        return mapEvents(score, new.keys) { e, _, _ -> e.copy(lyrics = List(maxOf(verse + 1, e.lyrics.size)) { if (it == verse) new.getValue(e.id) else e.lyrics.getOrElse(it) { "" } }.dropLastWhile { it.isEmpty() }) }
    }

    // ---- linha de oitava ----

    /** As notas ficam no lugar em que estão escritas e passam a soar uma oitava acima ou abaixo; sem a linha, voltam. */
    private fun shiftUnder(score: Score, part: Int, staff: Int, span: Span, sign: Int): Score {
        val st = score.parts[part].staves[staff]; val ids = HashSet<Long>()
        val with = if (span in st.spans) st else st.copy(spans = listOf(span))
        st.bars.forEachIndexed { m, b -> for (v in b.voices) { var t = 0; for (e in v) { if (with.ottavaAt(m, t) == span) ids += e.id; t += e.ticks } } }
        return transpose(score, ids, 12 * sign * span.type.octave)
    }

    private fun toggleOttava(score: Score, ids: Set<Long>, type: SpanType): Score {
        var out = score; var done = false
        score.parts.forEachIndexed { p, part -> if (!part.inst.drums) part.staves.forEachIndexed { s, st ->
            val evs = st.bars.flatMap { b -> b.voices.firstOrNull { v -> v.any { it.id in ids } }.orEmpty() }.filter { it.id in ids }
            if (evs.isNotEmpty()) { done = true
                val span = Span(type, evs.first().id, evs.last().id)
                if (span in st.spans) out = dropOttava(out, span)
                else {
                    val new = st.copy(spans = listOf(span))
                    st.bars.forEachIndexed { m, b -> for (v in b.voices) { var t = 0; for (e in v) { if (new.ottavaAt(m, t) != null && st.ottavaAt(m, t) != null) throw EditException("Já existe uma linha de oitava nesse trecho. Apague-a antes"); t += e.ticks } } }
                    out = shiftUnder(out, p, s, span, 1).editStaff(p, s) { it.copy(spans = it.spans + span) }
                }
            }
        } }
        if (!done) throw EditException("Selecione notas primeiro")
        return out
    }

    private fun dropOttava(score: Score, span: Span): Score {
        score.parts.forEachIndexed { p, part -> part.staves.forEachIndexed { s, st -> if (span in st.spans) return shiftUnder(score, p, s, span, -1).editStaff(p, s) { it.copy(spans = it.spans - span) } } }
        return score
    }

    // ---- anotações ----

    fun draw(score: Score, part: Int, staff: Int, measure: Int, xs: List<Float>, ys: List<Float>, pen: Pen = Pen.BLUE): Score =
        score.copy(drawings = score.drawings + Drawing(newId(), score.parts[part].id, staff, measure, xs, ys, pen))

    /** Liga cada nota à mesma altura do evento seguinte (ou desliga, se todas já estão ligadas). */
    fun toggleTie(score: Score, ids: Set<Long>): Score {
        val can = HashMap<Long, Set<Pitch>>()
        eachVoice(score) { evs -> evs.zipWithNext { a, b -> if (a.id in ids) can[a.id] = b.notes.map { it.pitch }.toSet() } }
        val on = score.locate().any { (_, e) -> e.id in ids && e.notes.any { !it.tie && it.pitch in can[e.id].orEmpty() } }
        if (!on && score.locate().none { (_, e) -> e.id in ids && e.notes.any { it.tie } })
            throw EditException("A nota seguinte precisa ter a mesma altura")
        return mapEvents(score, ids) { e, _, _ -> e.copy(notes = e.notes.map { it.copy(tie = on && (it.tie || it.pitch in can[e.id].orEmpty())) }) }
    }

    /** Percorre cada voz de cada pauta como uma sequência contínua. */
    private fun eachVoice(score: Score, f: (List<Event>) -> Unit) {
        for (p in score.parts) for (st in p.staves) for (v in 0 until (st.bars.maxOfOrNull { it.voices.size } ?: 0))
            f(st.bars.flatMap { it.voices.getOrElse(v) { emptyList() } })
    }

    /** Cria a ligadura/garfo entre o primeiro e o último evento de [ids] em cada pauta, ou remove se já existe. */
    fun toggleSpan(score: Score, ids: Set<Long>, type: SpanType): Score {
        if (type.octave != 0) return toggleOttava(score, ids, type)
        var done = false
        val out = score.copy(parts = score.parts.map { p -> p.copy(staves = p.staves.map { st ->
            val evs = st.bars.flatMap { b -> b.voices.firstOrNull { v -> v.any { it.id in ids } }.orEmpty() }
                .filter { it.id in ids && (type != SpanType.SLUR || !it.isRest) }
            if (evs.size < 2) st else {
                done = true
                val sp = Span(type, evs.first().id, evs.last().id)
                st.copy(spans = if (sp in st.spans) st.spans - sp
                else st.spans.filterNot { type.wedge && it.type.wedge && it.start == sp.start } + sp)
            }
        }) })
        if (!done) throw EditException("Selecione pelo menos duas notas da mesma pauta")
        return out
    }

    /** Transforma [ids] (mesma voz, contíguos) em quiáltera [actual]:[normal], ou desfaz a que já existe. */
    fun toggleTuplet(score: Score, ids: Set<Long>, actual: Int, normal: Int): Score {
        val locs = score.locate().filter { it.second.id in ids }.toList()
        if (locs.isEmpty()) return score
        val l = locs[0].first
        if (locs.any { it.first.copy(index = 0) != l.copy(index = 0) } || locs.last().first.index - l.index != locs.size - 1)
            throw EditException("Selecione notas seguidas do mesmo compasso")
        val v = score.voice(l)
        val group = locs.firstNotNullOfOrNull { it.second.dur.tuplet }?.id
        val next = if (group != null) v.map { if (it.dur.tuplet?.id == group) it.copy(dur = it.dur.copy(tuplet = null)) else it }
        else {
            val sum = locs.sumOf { it.second.ticks }
            val unit = Base.entries.firstOrNull { it.ticks * actual == sum }
                ?: throw EditException("A seleção precisa somar $actual figuras iguais")
            val t = Tuplet(actual, normal, newId())
            v.map { if (it.id in ids) it.copy(dur = it.dur.copy(tuplet = t)) else it }
        }
        if (next.sumOf { it.ticks } > score.capacity(l.measure)) throw EditException("Não cabe no compasso ${l.measure + 1}")
        return score.editVoice(l) { next }
    }

    // ---- área de transferência ----

    fun copy(score: Score, ids: Set<Long>): Clip {
        val from = score.parts.flatMap { p -> p.staves.map { it to p.inst } }.filter { (st) -> st.bars.any { b -> b.voices.any { v -> v.any { it.id in ids } } } }
        val staves = from.map { (st) -> st.bars.map { b -> b.voices.map { v ->
            // pedaço de quiáltera leva a figura comum: sozinho, deixaria uma fração de tempo
            val part = v.filter { it.id !in ids }.mapNotNull { it.dur.tuplet?.id }.toSet()
            v.filter { it.id in ids }.map { if (it.dur.tuplet?.id in part) it.copy(dur = it.dur.copy(tuplet = null)) else it }
        } } }
        if (staves.isEmpty()) return Clip(emptyList())
        val first = staves.minOf { st -> st.indexOfFirst { b -> b.any { it.isNotEmpty() } } }
        val last = staves.maxOf { st -> st.indexOfLast { b -> b.any { it.isNotEmpty() } } }
        val chords = from.map { (st) -> (first..last).map { m ->
            val on = st.bars[m].voices.flatMap { v -> v.zip(v.runningFold(0) { t, e -> t + e.ticks }) }.filter { it.first.id in ids }
            val a = on.minOfOrNull { it.second } ?: 0; val b = on.maxOfOrNull { (e, t) -> t + e.ticks } ?: if (m in first + 1 until last) Int.MAX_VALUE else 0
            st.bars[m].chords.filter { it.tick in a until b }.map { if (m == first) it.copy(tick = it.tick - a) else it }
        } }
        return Clip(staves.map { it.subList(first, last + 1) }, from.map { (st) -> st.spans.filter { it.type.octave == 0 && it.start in ids && it.end in ids } }, chords, from.map { it.second })
    }

    /** Só as cifras do compasso [m]. */
    fun copyChords(score: Score, part: Int, staff: Int, m: Int) = Clip(listOf(listOf(emptyList())), chords = listOf(listOf(score.bar(part, staff, m).chords)), from = listOf(score.parts[part].inst))

    /** Leva a música escrita para [from] ao instrumento de [to] sem mudar o som, na oitava que couber melhor nele. Quem só muda de oitava conta como não transpositor. */
    private fun mover(score: Score, clip: List<List<List<Event>>>, from: Instrument?, to: Part): ((Pitch, Int) -> Pitch)? {
        fun Instrument.semi() = if (transposing) semis else 0
        fun Instrument.step() = if (transposing) steps else 0
        if (from == null || score.concert || from.drums || to.inst.drums || from.semi() == to.inst.semi()) return null
        val semis = from.semi() - to.inst.semi(); val steps = from.step() - to.inst.step()
        val all = clip.flatten().flatten().flatMap { it.notes }.map { it.pitch.midi + semis + to.inst.semis }
        val up = listOf(0, 1, -1, 2, -2).minBy { o -> all.count { it + 12 * o !in to.inst.low..to.inst.high } }
        return { p, m -> val midi = p.midi + semis + 12 * up; val n = Pitch.ofDiatonic(p.diatonic + steps + 7 * up); val a = midi - n.midi
            if (a in -2..2) n.copy(alter = a) else Pitch.ofMidi(midi, score.writtenKey(to, m)) }
    }

    /** Cola a partir de [at]: o primeiro compasso entra na posição, os do meio são substituídos e, no último, fica o que vem depois do trecho colado. */
    fun paste(score: Score, clip: Clip, at: Loc): Score {
        if (clip.staves.isEmpty()) return score
        val flat = score.parts.flatMapIndexed { p, part -> part.staves.indices.map { p to it } }
        val start = flat.indexOf(at.part to at.staff)
        val need = at.measure + clip.staves[0].size
        var out = if (need > score.measures.size) addMeasures(score, score.measures.size, need - score.measures.size) else score
        val pasted = mutableListOf<Long>()
        clip.staves.forEachIndexed { i, bars ->
            val (p, s) = flat.getOrNull(start + i) ?: return@forEachIndexed
            val new = HashMap<Long, Long>()
            val move = mover(score, bars, clip.from.getOrNull(i), out.parts[p])
            val spot = out.bar(p, s, at.measure).voices.getOrElse(at.voice) { emptyList() }.take(at.index).sumOf { it.ticks }
            bars.forEachIndexed { b, voices ->
                val m = at.measure + b
                clip.chords.getOrNull(i)?.takeIf { l -> l.any { it.isNotEmpty() } }?.get(b)?.let { l ->
                    val lead = if (b == 0) spot else 0; val len = voices.maxOfOrNull { v -> v.sumOf { it.ticks } } ?: 0; val cap = out.capacity(m)
                    val new = l.map { c -> ChordAt(c.tick + lead, move?.let { f -> Chords.map(c.text) { f(it, m) } } ?: c.text) }.filter { it.tick < cap }
                    val over = if (b < bars.lastIndex || len == 0) lead until cap else lead until lead + len
                    out = out.editStaff(p, s) { st -> st.copy(bars = st.bars.mapAt(m) { x -> x.copy(chords = (x.chords.filter { c -> c.tick !in over && new.none { it.tick == c.tick } } + new).sortedBy { it.tick }) }) }
                }
                voices.forEachIndexed { v, evs ->
                    if (evs.isNotEmpty()) {
                        val fresh = refresh(evs, new).map { e -> if (move == null) e else e.copy(notes = e.notes.map { it.copy(pitch = move(it.pitch, m)) }.sortedBy { it.pitch }, graces = e.graces.map { move(it, m) }) }
                        val l = Loc(p, s, at.measure + b, v, if (b == 0) at.index else 0)
                        out = if (b == 0) fresh.foldIndexed(out) { k, sc, e -> insert(sc, l.copy(index = l.index.coerceAtMost(sc.voice(l).size - k) + k), e) }
                        else out.editVoice(l) { old ->
                            val len = fresh.sumOf { it.ticks }
                            if (len > out.capacity(l.measure)) throw EditException("Não cabe no compasso ${l.measure + 1}")
                            if (b < bars.lastIndex) return@editVoice fresh
                            val on = old.runningFold(0) { t, e -> t + e.ticks }
                            val cut = old.filterIndexed { k, e -> on[k] < len && e.dur.tuplet != null }.map { it.dur.tuplet!!.id }
                            val rest = old.filterIndexed { k, e -> on[k] >= len && e.dur.tuplet?.id !in cut }
                            fresh + (if (rest.isEmpty()) emptyList() else restsAt(len, on[old.indexOf(rest[0])], newId) + rest)
                        }
                    }
                }
            }
            clip.spans.getOrNull(i)?.let { l -> out = out.editStaff(p, s) { st -> st.copy(spans = st.spans + l.map { it.copy(start = new.getValue(it.start), end = new.getValue(it.end)) }) } }
            pasted += new.values
        }
        return cleanSpans(out, score, pasted)
    }

    /** Copia com identificadores novos, anotados em [new], mantendo os grupos de quiálteras. */
    private fun refresh(evs: List<Event>, new: MutableMap<Long, Long>): List<Event> {
        val groups = HashMap<Long, Long>()
        return evs.map { e -> e.copy(id = newId().also { new[e.id] = it }, dur = e.dur.copy(tuplet = e.dur.tuplet?.let { t -> t.copy(id = groups.getOrPut(t.id) { newId() }) })) }
    }

    // ---- compassos ----

    fun addMeasures(score: Score, at: Int, n: Int = 1): Score {
        val end = at == score.measures.size
        val old = score.measures
        val final = end && old.lastOrNull()?.barline == Barline.FINAL
        val ms = (if (final) old.dropLast(1) + old.last().copy(barline = Barline.NORMAL) else old).toMutableList()
        ms.addAll(at, List(n) { Measure(barline = if (final && it == n - 1) Barline.FINAL else Barline.NORMAL) })
        // Ao inserir antes do primeiro compasso, fórmula, armadura e andamento passam para o novo início.
        if (at == 0 && old.isNotEmpty()) {
            ms[0] = Measure(old[0].time, old[0].key, old[0].bpm, old[0].tempoText, swing = old[0].swing)
            ms[n] = old[0].copy(time = null, key = null, bpm = null, tempoText = null, swing = null)
        }
        return score.copy(measures = ms, drawings = score.drawings.map { if (it.measure >= at) it.copy(measure = it.measure + n) else it }, parts = score.parts.map { p -> p.copy(staves = p.staves.map { st ->
            st.copy(bars = st.bars.toMutableList().apply { addAll(at, List(n) { Bar() }) })
        }) })
    }

    fun deleteMeasures(score: Score, from: Int, to: Int): Score {
        if (to - from + 1 >= score.measures.size) throw EditException("A partitura precisa de pelo menos um compasso")
        val ms = score.measures.toMutableList()
        // O compasso seguinte herda fórmula/armadura vigentes no trecho apagado.
        if (to + 1 < ms.size) {
            val t = (from..to).mapNotNull { ms[it].time }.lastOrNull()
            val k = (from..to).mapNotNull { ms[it].key }.lastOrNull()
            val sw = (from..to).mapNotNull { ms[it].swing }.lastOrNull()
            val b = ms.subList(from, to + 1).lastOrNull { it.bpm != null }
            ms[to + 1] = ms[to + 1].let { it.copy(time = it.time ?: t, key = it.key ?: k, swing = it.swing ?: sw, bpm = it.bpm ?: b?.bpm, tempoText = it.tempoText ?: b?.tempoText?.takeIf { _ -> it.bpm == null }) }
        } else ms[from - 1] = ms[from - 1].copy(barline = ms[to].barline)
        ms.subList(from, to + 1).clear()
        return cleanSpans(score.copy(measures = ms, drawings = score.drawings.filter { it.measure !in from..to }.map { if (it.measure > to) it.copy(measure = it.measure - (to - from + 1)) else it }, parts = score.parts.map { p -> p.copy(staves = p.staves.map { st ->
            val clef = st.bars.subList(from, to + 1).mapNotNull { it.changes.lastOrNull()?.clef ?: it.clef }.lastOrNull()
            val bars = st.bars.toMutableList().apply { subList(from, to + 1).clear() }
            if (clef != null && from < bars.size && bars[from].clef == null) bars[from] = bars[from].copy(clef = clef)
            // a clave do primeiro compasso é a da pauta
            val start = bars[0].clef
            if (from == 0 && start != null) st.copy(clef = start, bars = bars.mapAt(0) { it.copy(clef = null) }) else st.copy(bars = bars)
        }) }), score)
    }

    fun editMeasure(score: Score, m: Int, f: (Measure) -> Measure) = score.copy(measures = score.measures.mapAt(m, f))

    /** Põe ou tira a letra de ensaio do compasso [m]. Enquanto todas seguem a ordem A, B, C..., as outras se acertam sozinhas. */
    fun toggleRehearsal(score: Score, m: Int): Score {
        fun letter(i: Int): String = (if (i >= 26) letter(i / 26 - 1) else "") + ('A' + i % 26)
        val old = score.measures.mapNotNull { it.rehearsal }; val auto = old == old.indices.map(::letter); val on = score.measures[m].rehearsal == null
        var i = 0
        return score.copy(measures = score.measures.mapIndexed { k, x -> val has = if (k == m) on else x.rehearsal != null
            if (!has) x.copy(rehearsal = null) else { val t = letter(i++); x.copy(rehearsal = if (auto || k == m) t else x.rehearsal) } })
    }

    fun setKey(score: Score, m: Int, key: Int) = editMeasure(score, m) { it.copy(key = key) }

    /** Clave nova a partir de [tick] no compasso [m]. As notas já escritas mantêm o som; muda a posição delas na pauta. */
    fun setClef(score: Score, part: Int, staff: Int, m: Int, clef: Clef, tick: Int = 0): Score {
        if (score.parts[part].inst.drums) throw EditException("A pauta de percussão usa só a clave de percussão")
        if (tick !in 0 until score.capacity(m)) throw EditException("A clave ficaria fora do compasso ${m + 1}")
        return score.editStaff(part, staff) { st ->
            if (tick > 0) { val l = st.bars[m].changes.filter { it.tick != tick }; val before = l.lastOrNull { it.tick < tick }?.clef ?: st.clefs[m]
                st.copy(bars = st.bars.mapAt(m) { it.copy(changes = (l + listOfNotNull(ClefChange(tick, clef).takeIf { clef != before })).sortedBy { c -> c.tick }) }) }
            else if (m == 0) st.copy(clef = clef, bars = st.bars.mapAt(0) { it.copy(clef = null) })
            else st.copy(bars = st.bars.mapAt(m) { it.copy(clef = clef.takeIf { c -> c != st.clefAt(m - 1, Int.MAX_VALUE) }) })
        }
    }

    /** Retira a mudança de clave em [tick] do compasso [m]: volta a valer a anterior. A primeira clave da pauta não sai. */
    fun removeClef(score: Score, part: Int, staff: Int, m: Int, tick: Int): Score = score.editStaff(part, staff) { st ->
        st.copy(bars = st.bars.mapAt(m) { if (tick > 0) it.copy(changes = it.changes.filter { c -> c.tick != tick }) else it.copy(clef = null) })
    }

    /** Escreve, troca ou, com [text] vazio, retira a cifra em [tick] do compasso [m]. */
    fun setChord(score: Score, part: Int, staff: Int, m: Int, tick: Int, text: String): Score {
        if (tick !in 0 until score.capacity(m)) throw EditException("A cifra ficaria fora do compasso ${m + 1}")
        val t = if (text.isBlank()) null else Chords.clean(text) ?: throw EditException("\"${text.trim()}\" não é uma cifra. Comece com uma letra de A a G, como em F#m7 ou Bb/D")
        return score.editStaff(part, staff) { st -> st.copy(bars = st.bars.mapAt(m) { b -> b.copy(chords = (b.chords.filter { it.tick != tick } + listOfNotNull(t?.let { ChordAt(tick, it) })).sortedBy { it.tick }) }) }
    }

    /** Passa para o compasso seguinte as claves que não cabem mais no seu. */
    private fun carryClefs(score: Score): Score = score.copy(parts = score.parts.map { p -> p.copy(staves = p.staves.map { st ->
        if (st.bars.indices.all { m -> st.bars[m].changes.all { it.tick < score.capacity(m) } }) st
        else { var over: Clef? = null; st.copy(bars = st.bars.mapIndexed { m, b ->
            val out = b.copy(clef = b.clef ?: over, changes = b.changes.filter { it.tick < score.capacity(m) }); over = b.changes.lastOrNull()?.takeIf { it.tick >= score.capacity(m) }?.clef; out
        }) }
    }) })

    /** Muda a fórmula em [m] e redistribui a música até a próxima mudança de fórmula. */
    fun setTime(score: Score, m: Int, time: TimeSig): Score {
        if (score.times[m].let { it.beats == time.beats && it.unit == time.unit }) return editMeasure(score, m) { it.copy(time = time) }
        val end = ((m + 1) until score.measures.size).firstOrNull { score.measures[it].time != null } ?: score.measures.size
        val lens = { s: Score, r: IntRange -> r.map { s.capacity(it) } }
        val old = lens(score, m until end)
        val keepPickup = score.measures[m].length?.takeIf { it < time.ticks }
        val music = score.parts.any { p -> p.staves.any { st -> st.bars.subList(m, end).any { !it.isEmpty || it.chords.isNotEmpty() } } }
        if (!music) return carryClefs(editMeasure(score, m) { it.copy(time = time, length = keepPickup) })

        val lastUsed = (m until end).last { i -> score.parts.any { p -> p.staves.any { !it.bars[i].isEmpty || it.bars[i].chords.isNotEmpty() } } }
        val total = old.take(lastUsed - m + 1).sum()
        val first = keepPickup ?: time.ticks
        val need = 1 + (maxOf(0, total - first) + time.ticks - 1) / time.ticks
        var s = score
        if (need > end - m) s = addMeasures(s, end, need - (end - m))
        val count = maxOf(need, end - m)
        s = editMeasure(s, m) { it.copy(time = time, length = keepPickup) }
        val caps = List(count) { if (it == 0) first else time.ticks }
        return carryClefs(cleanSpans(s.copy(parts = s.parts.map { p -> p.copy(staves = p.staves.map { st ->
            val src = st.bars.subList(m, m + (end - m))
            val nv = src.maxOf { it.voices.size }
            val voices = List(nv) { v ->
                val stream = src.flatMapIndexed { i, b ->
                    val evs = b.voices.getOrElse(v) { emptyList() }
                    evs + restsAt(evs.sumOf { it.ticks }, old[i], newId)
                }
                if (stream.all { it.isRest }) List(count) { emptyList() } else rebar(stream, caps)
            }
            // as claves e cifras acompanham a música para os compassos novos
            val starts = old.runningFold(0, Int::plus); val news = caps.runningFold(0, Int::plus)
            val clefs = src.flatMapIndexed { i, b -> listOfNotNull(b.clef?.let { starts[i] to it }) + b.changes.map { starts[i] + it.tick to it.clef } }
            val chords = src.flatMapIndexed { i, b -> b.chords.map { starts[i] + it.tick to it.text } }
            st.copy(bars = st.bars.subList(0, m) + List(count) { i ->
                val vs = voices.map { it[i] }.dropLastWhile { v -> v.all { it.isRest } }.ifEmpty { listOf(emptyList()) }
                val mine = clefs.filter { (t, _) -> t >= news[i] && (t < news[i + 1] || i == count - 1) }.map { (t, c) -> ClefChange(t - news[i], c) }
                Bar(vs, mine.firstOrNull { it.tick == 0 }?.clef, mine.filter { it.tick > 0 }, chords.filter { (t, _) -> t >= news[i] && t < news[i + 1] }.map { (t, c) -> ChordAt(t - news[i], c) })
            } + st.bars.drop(m + count))
        }) }), s))
    }

    /** Distribui [stream] em compassos de capacidade [caps], partindo e ligando notas que atravessam a barra. */
    fun rebar(stream: List<Event>, caps: List<Int>): List<List<Event>> {
        val out = List(caps.size) { mutableListOf<Event>() }
        var m = 0
        var used = 0
        for (e in stream) {
            if (m >= caps.size) { if (e.isRest) continue else throw EditException("Faltam compassos para a música") }
            if (used + e.ticks <= caps[m]) { out[m] += e; used += e.ticks }
            else if (e.dur.tuplet != null) throw EditException("Uma quiáltera atravessaria a barra de compasso")
            else {
                var left = e.ticks
                var id = e.id
                var first = true
                while (left > 0 && m < caps.size) {
                    val here = minOf(left, caps[m] - used)
                    val durs = Duration.split(here)
                    durs.forEachIndexed { i, d ->
                        val last = i == durs.lastIndex && here == left
                        out[m] += Event(id, d, e.notes.map { it.copy(tie = if (last) it.tie else true) },
                            if (first) e.articulations else emptySet(), if (first) e.dynamic else null, if (first) e.text else null, if (first) e.graces else emptyList(), if (first) e.lyrics else emptyList(), e.tremolo)
                        id = newId(); first = false
                    }
                    left -= here; used += here
                    if (used >= caps[m]) { m++; used = 0 }
                }
                continue
            }
            if (used >= caps[m]) { m++; used = 0 }
        }
        // Pausas no fim da voz são implícitas.
        return out.map { b -> if (b.all { it.isRest }) emptyList() else b }
    }

    private fun <T> List<T>.mapAt(i: Int, f: (T) -> T) = toMutableList().apply { this[i] = f(this[i]) }
}
