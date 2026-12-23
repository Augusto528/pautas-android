package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.io.Library
import app.pautas.core.model.*
import app.pautas.core.playback.*
import java.io.File
import java.io.IOException
import kotlin.test.*

class PlaybackTest {
    private class Fake : Synth {
        override val sampleRate = 1000
        var frame = 0; val log = mutableListOf<String>(); val vol = HashMap<Int, Float>()
        override fun program(ch: Int, program: Int, drums: Boolean) {}
        override fun mix(ch: Int, volume: Float, pan: Float) { vol[ch] = volume }
        override fun noteOn(ch: Int, key: Int, velocity: Int) { log += "$frame+$ch:$key" }
        override fun noteOff(ch: Int, key: Int) { log += "$frame-$ch:$key" }
        override fun silence() {}
        override fun render(out: FloatArray, offset: Int, frames: Int) { frame += frames }
    }
    private val ids = Ids()

    @Test fun `ataques com precisao de amostra, metronomo, solo e busca`() {
        val s = Edits(ids).newScore("", "", listOf("flute", "cello"), bpm = 60.0, bars = 1).fill(0, 0, listOf("c5:q d5:q r:h"), ids)
        val f = Fake(); val m = Mixer(s, Performance.of(s), f)
        m.render(FloatArray(8192), 4000)
        assertEquals(listOf("0+0:72", "920-0:72", "1000+0:74", "1920-0:74"), f.log); assertTrue(m.done)
        f.log.clear(); f.frame = 0; m.seek(1.0); m.metronome = true; m.speed = 2.0; m.render(FloatArray(8192), 1500)
        assertEquals(listOf("0+0:74", "0+2:77", "500+2:77", "1000+2:77"), f.log.filter { "+" in it })
        m.balance(s.copy(parts = listOf(s.parts[0], s.parts[1].copy(solo = true)))); assertEquals(0f, f.vol[0]); assertTrue(f.vol[1]!! > 0)
        var n = 0; exportWav(Mixer(s, Performance.of(s), Fake()), 1000, 1.0) { n += it.size }; assertEquals(44 + 5000 * 4, n)
    }

    @Test fun `biblioteca salva, recupera do backup, duplica e versiona`() {
        val root = File("build/lib-test").apply { deleteRecursively() }; val lib = Library(root); val s = sample(ids)
        val id = lib.create(s, "Aulas"); assertEquals(s, lib.load(id))
        lib.saveVersion(id, "antes/../x"); lib.save(id, s.copy(title = "Novo"))
        assertEquals("Aulas", lib.info(id)!!.folder); assertEquals("Novo", lib.list().single().title)
        File(root, "$id/score.json").writeText("{ truncad"); assertEquals(s.title, lib.load(id).title)
        val v = lib.versions(id).single(); assertEquals("antes..x", v.name); assertEquals(s, lib.loadVersion(v))
        lib.duplicate(id); assertEquals(2, lib.list().size)
        lib.move(id, "Outra"); assertEquals("Outra", lib.info(id)!!.folder); lib.delete(id); assertEquals(1, lib.list().size)
        assertFailsWith<IOException> { Library.decode("{\"measures\":[],\"parts\":[]}") }
        assertTrue(s.locate().all { it.second.id <= Library.maxId(s) })
    }
}
