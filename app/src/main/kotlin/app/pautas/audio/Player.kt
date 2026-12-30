package app.pautas.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import app.pautas.core.model.Score
import app.pautas.core.playback.Mixer
import app.pautas.core.playback.Performance
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Abre o banco de timbres embutido sem copiá-lo para o heap. */
fun loadFont(context: Context): ByteBuffer = context.assets.openFd("soundfont.sf2").use { fd ->
    FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
}

/** Reprodução ao vivo numa linha própria. Métodos chamados pela tela; o áudio roda em [run]. */
class Player(private val context: Context, private val onEnd: () -> Unit) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener { if (it < 0) { pause(); onEnd() } }.build()

    // fone tirado no meio da música: para, em vez de passar a tocar alto pelo tablet
    private val noisy = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { pause(); onEnd() } }
    private var listening = false

    private class Session(val mixer: Mixer, val synth: SoundFont) { @Volatile var run = true; @Volatile var heard = 0.0 }
    @Volatile private var session: Session? = null
    /** Linha que pode tocar; a que deixou de ser esta para sozinha, mesmo ainda preparando o som. */
    @Volatile private var thread: Thread? = null

    var speed = 1.0
        set(v) { field = v; session?.mixer?.speed = v }
    var metronome = false
        set(v) { field = v; session?.mixer?.metronome = v }

    var chords = true
        set(v) { field = v; session?.mixer?.chords = v }
    var loop = false
        set(v) { field = v; session?.mixer?.loop = v }

    val performance get() = session?.mixer?.perf

    /** Posição que está soando agora, em segundos do andamento escrito. */
    val position get() = session?.heard ?: 0.0

    /** [range]: começo e, para tocar só um trecho, fim, em segundos. [count]: um compasso de contagem antes. */
    fun play(score: Score, count: Boolean = false, range: (Performance) -> Pair<Double, Double?>) {
        pause()
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { onEnd(); return }
        context.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); listening = true
        Thread({ run(score, count, range) }, "pautas-audio").also { thread = it; it.start() }
    }

    fun balance(score: Score) { session?.let { s -> synchronized(s) { s.mixer.balance(score) } } }

    fun pause() {
        val t = thread; thread = null
        session?.run = false
        t?.join(2000)
        am.abandonAudioFocusRequest(focus)
        if (listening) { context.unregisterReceiver(noisy); listening = false }
    }

    private fun run(score: Score, count: Boolean, range: (Performance) -> Pair<Double, Double?>) {
        // sem saída de som, por exemplo: a tela volta ao botão de tocar, em vez de o app fechar
        try { sound(score, count, range) } catch (e: Exception) { Log.e("Pautas", "tocar", e) }
        if (thread === Thread.currentThread()) { am.abandonAudioFocusRequest(focus); onEnd() }
    }

    private fun sound(score: Score, count: Boolean, range: (Performance) -> Pair<Double, Double?>) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val synth = SoundFont(loadFont(context), RATE)
        try {
            val m = Mixer(score, Performance.of(score), synth).also { it.speed = speed; it.metronome = metronome; it.chords = chords; it.loop = loop }
            range(m.perf).let { (a, b) -> m.start(a, b, count) }
            val s = Session(m, synth).also { it.heard = m.origin; session = it }
            if (thread !== Thread.currentThread()) s.run = false          // pausaram enquanto o som era preparado
            val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val size = maxOf(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT), BLOCK * 8 * 6)
            val track = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt).setBufferSizeInBytes(size).build()
            try {
                val buf = FloatArray(BLOCK * 2)
                var written = 0L; var tail = RATE * 2
                track.play()
                while (s.run && tail > 0) {
                    synchronized(s) { m.render(buf, BLOCK) }
                    if (track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING) < 0) break
                    written += BLOCK
                    val queued = written - (track.playbackHeadPosition.toLong() and 0xFFFFFFFFL)
                    s.heard = (m.position - queued * m.speed / RATE).coerceIn(m.origin, maxOf(m.origin, m.duration))
                    if (m.done) tail -= BLOCK
                }
                track.pause(); track.flush()
            } finally { track.release() }
        } finally { synth.close() }
    }

    private companion object { const val RATE = 48000; const val BLOCK = 512 }
}
