package app.pautas.audio

import app.pautas.core.playback.Synth
import java.nio.ByteBuffer

/** Sintetizador nativo (app/src/main/cpp/synth.cpp). Não é seguro entre threads: quem usa sincroniza. */
class SoundFont(font: ByteBuffer, override val sampleRate: Int, voices: Int = 192) : Synth, AutoCloseable {
    private var h = nOpen(font, font.capacity(), sampleRate, voices).also { check(it != 0L) { "SoundFont inválido" } }

    override fun program(ch: Int, program: Int, drums: Boolean) = nProgram(h, ch, program, drums)
    override fun mix(ch: Int, volume: Float, pan: Float) = nMix(h, ch, volume, pan)
    override fun noteOn(ch: Int, key: Int, velocity: Int) = nOn(h, ch, key, velocity)
    override fun noteOff(ch: Int, key: Int) = nOff(h, ch, key)
    override fun silence() = nSilence(h)
    override fun render(out: FloatArray, offset: Int, frames: Int) = nRender(h, out, offset, frames)
    override fun close() { if (h != 0L) nClose(h); h = 0 }

    private companion object {
        init { System.loadLibrary("pautas_synth") }
        @JvmStatic external fun nOpen(font: ByteBuffer, len: Int, rate: Int, voices: Int): Long
        @JvmStatic external fun nClose(h: Long)
        @JvmStatic external fun nProgram(h: Long, ch: Int, program: Int, drums: Boolean)
        @JvmStatic external fun nMix(h: Long, ch: Int, volume: Float, pan: Float)
        @JvmStatic external fun nOn(h: Long, ch: Int, key: Int, velocity: Int)
        @JvmStatic external fun nOff(h: Long, ch: Int, key: Int)
        @JvmStatic external fun nSilence(h: Long)
        @JvmStatic external fun nRender(h: Long, out: FloatArray, offset: Int, frames: Int)
    }
}
