package app.pautas.core.playback

import app.pautas.core.model.Score
import app.pautas.core.model.TPQ

/** Sintetizador que o [Mixer] comanda. Canal = índice da parte; o último é o metrônomo. */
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
    private class Ev(val time: Double, val on: Boolean, val ch: Int, val key: Int, val vel: Int, val click: Boolean = false)

    private val clickCh = score.parts.size
    private val evs: List<Ev>
    private var next = 0

    /** Posição em segundos no andamento escrito. */
    @Volatile var position = 0.0
        private set
    @Volatile var speed = 1.0
    @Volatile var metronome = false
    val duration = perf.seconds(perf.length)
    val done get() = next >= evs.size && position >= duration

    init {
        score.parts.forEachIndexed { i, p -> synth.program(i, p.inst.program, p.inst.drums) }
        synth.program(clickCh, 0, true); synth.mix(clickCh, .8f, .5f)
        balance(score)
        evs = (perf.notes.flatMap { n -> listOf(Ev(perf.seconds(n.start), true, n.part, n.key, n.velocity), Ev(perf.seconds(maxOf(n.end, n.start + TPQ / 32)), false, n.part, n.key, 0)) } +
            perf.clicks.flatMap { c -> val t = perf.seconds(c.tick); val k = if (c.strong) 76 else 77
                listOf(Ev(t, true, clickCh, k, if (c.strong) 120 else 85, true), Ev(t + .05, false, clickCh, k, 0, true)) })
            .sortedWith(compareBy({ it.time }, { it.on }))      // soltar antes de atacar de novo a mesma nota
    }

    /** Aplica volume, panorama, mudo e solo das partes. */
    fun balance(score: Score) {
        val solo = score.parts.any { it.solo }
        score.parts.forEachIndexed { i, p -> if (i < clickCh) synth.mix(i, if (p.mute || solo && !p.solo) 0f else p.volume, p.pan) }
    }

    fun seek(seconds: Double) {
        synth.silence(); position = seconds.coerceIn(0.0, duration)
        next = evs.indexOfFirst { it.time >= position - 1e-9 }.let { if (it < 0) evs.size else it }
    }

    fun render(out: FloatArray, frames: Int) {
        var done = 0
        while (done < frames) {
            while (next < evs.size && evs[next].time <= position + 1e-9) {
                val e = evs[next++]
                if (e.click && !metronome) continue
                if (e.on) synth.noteOn(e.ch, e.key, e.vel) else synth.noteOff(e.ch, e.key)
            }
            val step = speed / synth.sampleRate
            val until = if (next < evs.size) Math.ceil((evs[next].time - position) / step - 1e-6).toInt().coerceAtLeast(1) else Int.MAX_VALUE
            val n = minOf(frames - done, until)
            synth.render(out, done, n)
            done += n; position += n * step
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
