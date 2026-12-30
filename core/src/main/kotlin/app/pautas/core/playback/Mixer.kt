package app.pautas.core.playback

import app.pautas.core.model.Score
import app.pautas.core.model.TPQ

/** Sintetizador que o [Mixer] comanda. Canal = índice da parte; depois delas, o do metrônomo e o das cifras. */
interface Synth {
    val sampleRate: Int
    fun program(ch: Int, program: Int, drums: Boolean)
    fun mix(ch: Int, volume: Float, pan: Float)
    fun noteOn(ch: Int, key: Int, velocity: Int)
    fun noteOff(ch: Int, key: Int)
    fun silence()
    /** Escreve [frames] quadros estéreo intercalados em [out] a partir do quadro [offset]. */
    fun render(out: FloatArray, offset: Int, frames: Int)
}

/** Toca a [perf] no [synth] com precisão de amostra; serve à reprodução ao vivo e à exportação de áudio. */
class Mixer(score: Score, val perf: Performance, private val synth: Synth) {
    private class Ev(val time: Double, val on: Boolean, val ch: Int, val key: Int, val vel: Int)

    private val clickCh = score.parts.size; private val chordCh = clickCh + 1
    private val evs: List<Ev>
    private var next = 0
    /** Contagem antes de tocar, em tempos anteriores ao ponto de partida. */
    private var count = ArrayDeque<Ev>()
    private var from = 0.0; private var until: Double? = null; private var over = false

    /** Posição em segundos no andamento escrito. */
    @Volatile var position = 0.0
        private set
    @Volatile var speed = 1.0
    @Volatile var metronome = false
    @Volatile var chords = true
    /** Ao chegar ao fim do trecho, volta ao começo dele; sem trecho, repete a música inteira. */
    @Volatile var loop = false
    val duration = perf.seconds(perf.length)
    val done get() = over || !loop && next >= evs.size && position >= duration

    init {
        score.parts.forEachIndexed { i, p -> synth.program(i, p.inst.program, p.inst.drums) }
        synth.program(clickCh, 0, true); synth.mix(clickCh, .8f, .5f); synth.program(chordCh, 0, false)
        balance(score)
        evs = ((perf.notes + perf.chords).flatMap { n -> listOf(Ev(perf.seconds(n.start), true, n.part, n.key, n.velocity), Ev(perf.seconds(maxOf(n.end, n.start + TPQ / 32)), false, n.part, n.key, 0)) } +
            perf.clicks.flatMap { c -> val t = perf.seconds(c.tick); val k = if (c.strong) 76 else 77
                listOf(Ev(t, true, clickCh, k, if (c.strong) 120 else 85), Ev(t + .05, false, clickCh, k, 0)) })
            .sortedWith(compareBy({ it.time }, { it.on }))      // soltar antes de atacar de novo a mesma nota
    }

    /** Aplica volume, panorama, mudo e solo das partes. */
    fun balance(score: Score) {
        val solo = score.parts.any { it.solo }
        score.parts.forEachIndexed { i, p -> if (i < clickCh) synth.mix(i, if (p.mute || solo && !p.solo) 0f else p.volume, p.pan) }
        synth.mix(chordCh, if (solo) 0f else .55f, .5f)
    }

    /** Prepara para tocar de [a] até [b] segundos (ou até o fim), com um compasso de contagem se [counted]. */
    fun start(a: Double, b: Double? = null, counted: Boolean = false) {
        seek(a); from = position; until = b; over = false; count.clear()
        val tick = perf.tick(position + 1e-6); val bar = perf.barAt(tick)
        if (!counted || bar == null) return
        // um compasso inteiro, mais os tempos que faltam na anacruse ou que já passaram quando se parte do meio
        val beat = 60.0 / (TPQ * perf.tempos.last { it.tick <= tick }.bpm); val passed = bar.full - bar.length + (tick - bar.start).coerceAtLeast(0)
        for (t in 0 until bar.full + passed step bar.beat) { val at = from - (bar.full + passed - t) * beat; val k = if (t % bar.full == 0) 76 else 77
            count += Ev(at, true, clickCh, k, if (k == 76) 120 else 85); count += Ev(at + .05, false, clickCh, k, 0) }
        position = count.first().time
    }

    /** Onde a música começou a tocar: durante a contagem, a posição ainda está antes daqui. */
    val origin get() = from

    fun seek(seconds: Double) {
        synth.silence(); position = seconds.coerceIn(0.0, duration)
        next = evs.indexOfFirst { it.time >= position - 1e-9 }.let { if (it < 0) evs.size else it }
    }

    fun render(out: FloatArray, frames: Int) {
        var done = 0
        while (done < frames) {
            val part = until; val end = part ?: duration.takeIf { loop && it > 0 }
            if (end != null && !over && position >= end - 1e-9) if (part == null) seek(0.0) else if (loop && end > from) seek(from) else { synth.silence(); over = true }
            while (!over && (count.firstOrNull()?.time ?: Double.MAX_VALUE) <= position + 1e-9) count.removeFirst().let { if (it.on) synth.noteOn(it.ch, it.key, it.vel) else synth.noteOff(it.ch, it.key) }
            while (!over && next < evs.size && evs[next].time <= position + 1e-9) {
                val e = evs[next++]
                if (e.ch == clickCh && !metronome || e.on && e.ch == chordCh && !chords) continue
                if (e.on) synth.noteOn(e.ch, e.key, e.vel) else synth.noteOff(e.ch, e.key)
            }
            val step = speed / synth.sampleRate
            val wake = if (over) null else listOfNotNull(evs.getOrNull(next)?.time, count.firstOrNull()?.time, end).minOrNull()
            val n = minOf(frames - done, wake?.let { Math.ceil((it - position) / step - 1e-6).toInt().coerceAtLeast(1) } ?: Int.MAX_VALUE)
            synth.render(out, done, n)
            done += n; if (!over) position += n * step
        }
    }
}

/** WAV PCM 16 bits estéreo. [write] recebe o cabeçalho e depois os blocos; [tail] segundos de ressonância no fim. */
fun exportWav(mixer: Mixer, sampleRate: Int, tail: Double = 2.5, progress: (Float) -> Unit = {}, write: (ByteArray) -> Unit) {
    val total = ((mixer.duration + tail) * sampleRate).toLong()
    val bytes = total * 4
    require(bytes < Int.MAX_VALUE) { "Música longa demais para WAV" }
    val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    h.put("RIFF".toByteArray()).putInt((36 + bytes).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
        .putInt(sampleRate).putInt(sampleRate * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(bytes.toInt())
    write(h.array())
    val buf = FloatArray(4096 * 2)
    var left = total
    while (left > 0) {
        val n = minOf(left, 4096L).toInt()
        mixer.render(buf, n)
        val b = java.nio.ByteBuffer.allocate(n * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n * 2) b.putShort((buf[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
        write(b.array()); left -= n; progress(1 - left.toFloat() / total)
    }
}
