package app.pautas.core.io

import app.pautas.core.edit.Edits
import app.pautas.core.model.*
import app.pautas.core.playback.Performance
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

object Midi {
    private const val DIV = 480
    private const val SCALE = TPQ / DIV
    private const val MAX_BEATS = 20_000        // mais de duas horas de música

    // ------------------------------------------------------------ exportação

    fun write(score: Score): ByteArray {
        val perf = Performance.of(score)
        val tracks = mutableListOf<ByteArray>()
        val cond = Track()
        cond.meta(0, 3, score.title.toByteArray())
        for (t in perf.tempos) (60_000_000 / t.bpm).toInt().coerceAtMost(0xFFFFFF).let { cond.meta(t.tick / SCALE, 0x51, byteArrayOf((it shr 16).toByte(), (it shr 8).toByte(), it.toByte())) }
        var last: Pair<TimeSig, Int>? = null
        for (b in perf.bars) {
            val now = score.times[b.measure] to score.keys[b.measure]
            if (now.first != last?.first) cond.meta(b.start / SCALE, 0x58, byteArrayOf(now.first.beats.toByte(), Integer.numberOfTrailingZeros(now.first.unit).toByte(), 24, 8))
            if (now.second != last?.second) cond.meta(b.start / SCALE, 0x59, byteArrayOf(now.second.toByte(), 0))
            last = now
        }
        tracks += cond.bytes()
        var ch = 0
        score.parts.forEachIndexed { p, part ->
            // shortcut: 15 canais melódicos por porta MIDI; além disso as partes compartilham canais
            val c = if (part.inst.drums) 9 else { if (ch % 16 == 9) ch++; ch++ % 16 }
            val t = Track()
            t.meta(0, 3, part.name.toByteArray())
            if (!part.inst.drums) t.add(0, byteArrayOf((0xC0 + c).toByte(), part.inst.program.toByte()))
            t.add(0, byteArrayOf((0xB0 + c).toByte(), 7, (part.volume * 127).toInt().toByte()))
            t.add(0, byteArrayOf((0xB0 + c).toByte(), 10, (part.pan * 127).toInt().toByte()))
            for (n in perf.notes) if (n.part == p) {
                t.add(n.start / SCALE, byteArrayOf((0x90 + c).toByte(), n.key.toByte(), n.velocity.toByte()), 1)
                t.add(maxOf(n.end / SCALE, n.start / SCALE + 1), byteArrayOf((0x80 + c).toByte(), n.key.toByte(), 0), 0)
            }
            tracks += t.bytes()
        }
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeBytes("MThd"); writeInt(6); writeShort(1); writeShort(tracks.size); writeShort(DIV)
            for (t in tracks) { writeBytes("MTrk"); writeInt(t.size); write(t) }
        }
        return out.toByteArray()
    }

    private class Track {
        private class Ev(val t: Int, val order: Int, val data: ByteArray)
        private val evs = mutableListOf<Ev>()
        fun add(t: Int, data: ByteArray, order: Int = -1) { evs += Ev(t, order, data) }
        fun meta(t: Int, type: Int, data: ByteArray) = add(t, byteArrayOf(0xFF.toByte(), type.toByte()) + varLen(data.size) + data)
        fun bytes(): ByteArray {
            meta((evs.maxOfOrNull { it.t } ?: 0) + 1, 0x2F, ByteArray(0))
            val out = ByteArrayOutputStream(); var now = 0
            for (e in evs.sortedWith(compareBy({ it.t }, { it.order }))) { out.write(varLen(e.t - now)); out.write(e.data); now = e.t }
            return out.toByteArray()
        }
    }

    private fun varLen(n: Int): ByteArray {
        var v = n
        val l = mutableListOf((v and 0x7F).toByte())
        while (v > 0x7F) { v = v shr 7; l.add(0, ((v and 0x7F) or 0x80).toByte()) }
        return l.toByteArray()
    }

    // ------------------------------------------------------------ importação

    private class N(val key: Int, val start: Int, var end: Int)
    private class Src(var name: String = "", val byChannel: MutableMap<Int, MutableList<N>> = sortedMapOf(), val program: MutableMap<Int, Int> = HashMap())

    /** Lê um SMF e quantiza em semicolcheias ou tercinas de colcheia, uma voz por pauta. */
    fun read(data: ByteArray, title: String, ids: () -> Long): Score {
        val times = sortedMapOf<Int, TimeSig>(); val keys = sortedMapOf<Int, Int>(); val tempos = sortedMapOf<Int, Double>()
        val tracks = parse(data, times, keys, tempos)
        val edits = Edits(ids)
        val end = tracks.maxOfOrNull { t -> t.byChannel.values.maxOfOrNull { l -> l.maxOf { it.end } } ?: 0 } ?: 0
        if (end == 0) throw IOException("O arquivo MIDI não tem notas")
        // compassos a partir das fórmulas
        val ms = mutableListOf<Measure>(); val starts = mutableListOf<Int>()
        var t = 0
        var sig = times.headMap(1).values.lastOrNull() ?: TimeSig(4, 4)
        while (t < end) {
            val new = times.headMap(t + 1).values.lastOrNull() ?: sig
            val next = t + new.ticks
            ms += Measure(new.takeIf { ms.isEmpty() || new != sig }, keys.subMap(t, next).values.firstOrNull() ?: if (ms.isEmpty()) 0 else null,
                tempos.subMap(t, next).values.firstOrNull() ?: if (ms.isEmpty()) 120.0 else null)
            sig = new; starts += t; t = next
        }
        ms[ms.lastIndex] = ms.last().copy(barline = Barline.FINAL)
        var score = Score(title, "", ms, emptyList())
        val caps = ms.indices.map { score.capacity(it) }
        for (tr in tracks) for ((ch, notes) in tr.byChannel) {
            val prog = tr.program[ch] ?: 0
            val inst = if (ch == 9) Instrument.byId("drums") else
                Instrument.all.filter { !it.drums && it.semis % 12 == 0 }.minBy { Math.abs(it.program - prog) * 10 + Math.abs(it.semis) }
                    .let { near -> Instrument.all.firstOrNull { it.program == prog && !it.drums } ?: near }
            val part = Part(ids(), inst.id, tr.name.ifBlank { inst.label }, inst.clefs.mapIndexed { i, clef ->
                val mine = if (inst.clefs.size == 1) notes else notes.filter { (it.key >= 60) == (i == 0) }
                val stream = quantize(mine, starts, caps, ids) { m, key ->
                    if (inst.drums) Instrument.drumPitch(key) else Pitch.ofMidi((key - inst.semis).coerceIn(12, 120), inst.writtenKey(score.keys[m]))
                }
                Staff(clef, edits.rebar(stream, caps).map { Bar(listOf(it)) })
            })
            score = score.copy(parts = score.parts + part)
        }
        return score
    }

    private fun quantize(notes: List<N>, starts: List<Int>, caps: List<Int>, ids: () -> Long, spell: (Int, Int) -> Pitch): List<Event> {
        val total = starts.last() + caps.last()
        val beats = total / TPQ + if (total % TPQ == 0) 0 else 1
        val by = notes.groupBy { (it.start + TPQ / 8) / TPQ }
        fun err(l: List<N>, g: Int) = l.sumOf { val r = it.start.mod(g); minOf(r, g - r) }
        val trip = BooleanArray(beats + 1) { b -> by[b]?.let { it.size > 1 && err(it, TPQ / 3) * 3 < err(it, TPQ / 4) * 2 } ?: false }
        val barSet = starts.toHashSet()
        fun snap(t: Int): Int { val b = (t / TPQ).coerceAtMost(beats); val g = if (trip[b]) TPQ / 3 else TPQ / 4; return b * TPQ + Math.round((t % TPQ).toFloat() / g) * g }
        val chords = notes.groupBy { snap(it.start) }.toSortedMap()
        val on = chords.keys.toList()
        class Seg(val a: Int, val b: Int, val notes: List<N>)
        val segs = mutableListOf<Seg>()
        var at = 0
        on.forEachIndexed { i, s ->
            if (s >= total) return@forEachIndexed
            if (s > at) segs += Seg(at, s, emptyList())
            val lim = on.getOrElse(i + 1) { total }.coerceAtMost(total)
            var e = snap(chords.getValue(s).maxOf { it.end })
            if (e <= s) e = s + if (trip[s / TPQ]) TPQ / 3 else TPQ / 4
            // pequenas folgas entre notas não viram pausas
            if (e > lim || lim - e <= TPQ / 4) e = lim
            segs += Seg(s, e, chords.getValue(s)); at = e
        }
        if (at < total) segs += Seg(at, total, emptyList())
        val out = mutableListOf<Event>()
        var group = 0L; var gBeat = -1
        for (s in segs) {
            var a = s.a
            while (a < s.b) {
                val beat = a / TPQ
                val inTrip = trip[beat]
                // fora de tercinas, a figura vai até o fim ou até a próxima tercina/barra
                var b = if (inTrip) minOf(s.b, (beat + 1) * TPQ) else (beat + 1..beats).firstOrNull { trip[it] }?.let { minOf(s.b, it * TPQ) } ?: s.b
                for (x in a + 1 until b) if (x in barSet) { b = x; break }
                val m = starts.indexOfLast { it <= a }
                val pitches = s.notes.map { spell(m, it.key) }.distinctBy { it.diatonic }.sorted()
                val durs = if (inTrip) {
                    if (gBeat != beat) { gBeat = beat; group = ids() }
                    val tp = Tuplet(3, 2, group)
                    when ((b - a) / (TPQ / 3)) { 3 -> { gBeat = -1; listOf(Duration(Base.QUARTER)) }; 2 -> listOf(Duration(Base.QUARTER, 0, tp)); else -> listOf(Duration(Base.EIGHTH, 0, tp)) }
                } else Duration.split(b - a)
                durs.forEachIndexed { i, d ->
                    val tie = i < durs.lastIndex || b < s.b
                    out += Event(ids(), d, pitches.map { Note(it, tie) })
                }
                a = b
            }
        }
        return out
    }

    private fun parse(data: ByteArray, times: MutableMap<Int, TimeSig>, keys: MutableMap<Int, Int>, tempos: MutableMap<Int, Double>): List<Src> {
        val inp = DataInputStream(data.inputStream())
        fun tag() = ByteArray(4).also { inp.readFully(it) }.decodeToString()
        try {
            if (tag() != "MThd") throw IOException("Não é um arquivo MIDI")
            val hl = inp.readInt(); inp.readShort(); val n = inp.readUnsignedShort(); val div = inp.readShort().toInt()
            if (div <= 0) throw IOException("MIDI com tempo SMPTE não é aceito")
            inp.skipBytes(hl - 6)
            return List(n) {
                val src = Src()
                while (tag() != "MTrk") inp.skipBytes(inp.readInt())
                val len = inp.readInt()
                if (len < 0 || len > data.size) throw IOException("Arquivo MIDI corrompido")
                val d = ByteArray(len).also { inp.readFully(it) }
                var i = 0; var now = 0L; var st = 0
                val on = HashMap<Int, N>()
                fun u() = d[i++].toInt() and 0xFF
                fun vl(): Int { var v = 0; do { val b = u(); v = (v shl 7) or (b and 0x7F) } while (b and 0x80 != 0); if (v < 0) throw IOException("Arquivo MIDI corrompido"); return v }
                while (i < d.size) {
                    now += vl(); if (now / div > MAX_BEATS) throw IOException("Arquivo MIDI longo demais"); val t = (now * TPQ / div).toInt()
                    if (d[i].toInt() and 0x80 != 0) st = u()
                    val c = st and 15
                    when (st shr 4) {
                        8, 9 -> { val k = u(); val v = u(); on.remove(c * 128 + k)?.end = t
                            if (st shr 4 == 9 && v > 0) N(k, t, t + TPQ / 4).let { x -> on[c * 128 + k] = x; src.byChannel.getOrPut(c) { mutableListOf() }.add(x) } }
                        10, 11, 14 -> i += 2
                        12 -> { val p = u(); src.program.putIfAbsent(c, p) }
                        13 -> i++
                        else -> if (st == 0xFF) {
                            val type = u(); val l = vl(); val b = d.copyOfRange(i, i + l); i += l
                            when (type) {
                                3 -> if (src.name.isEmpty()) src.name = b.decodeToString()
                                0x51 -> tempos[t] = Math.round(6e8 / ((b[0].toInt() and 255 shl 16) or (b[1].toInt() and 255 shl 8) or (b[2].toInt() and 255)).coerceAtLeast(1)).div(10.0).coerceIn(10.0, 400.0)
                                0x58 -> if (b[1] in 0..5 && b[0] in 1..32) times[t] = TimeSig(b[0].toInt(), 1 shl b[1].toInt())
                                0x59 -> keys[t] = b[0].toInt().coerceIn(-7, 7)
                            }
                        } else { val l = vl(); i += l }
                    }
                }
                src
            }
        } catch (e: java.io.EOFException) { throw IOException("Arquivo MIDI incompleto", e) }
        catch (e: IndexOutOfBoundsException) { throw IOException("Arquivo MIDI corrompido", e) }
    }
}
