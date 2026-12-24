package app.pautas.core.io

import app.pautas.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

@Serializable
data class ScoreInfo(val id: String, val title: String, val composer: String = "", val folder: String = "", val modified: Long = 0, val parts: List<String> = emptyList())

class Version(val file: File, val time: Long, val name: String)

/**
 * Biblioteca em disco: uma pasta por partitura, com `score.json`, `info.json` e `versions/`.
 * Cada gravação vai para um arquivo temporário e só então substitui o anterior, que fica como `.bak`;
 * assim um encerramento no meio da gravação nunca perde a última versão boa.
 */
class Library(private val root: File) {
    private fun dir(id: String) = File(root, id)

    fun list(): List<ScoreInfo> = root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { d ->
        runCatching { json.decodeFromString<ScoreInfo>(File(d, "info.json").readText()) }.getOrNull()
            // info perdido: recupera a partir da própria partitura
            ?: runCatching { load(d.name).let { ScoreInfo(d.name, it.title, it.composer, "", d.lastModified()) } }.getOrNull()
    }.sortedByDescending { it.modified }

    fun create(score: Score, folder: String = ""): String = UUID.randomUUID().toString().also { save(it, score, folder) }

    fun load(id: String): Score {
        val f = File(dir(id), "score.json"); val bak = File(dir(id), "score.json.bak")
        return runCatching { decode(f.readText()) }.recoverCatching { decode(bak.readText()) }.getOrElse { throw IOException("Não foi possível abrir a partitura", it) }
    }

    @Synchronized
    fun save(id: String, score: Score, folder: String? = null) {
        val d = dir(id).apply { mkdirs() }
        write(File(d, "score.json"), encode(score), backup = true)
        val f = folder ?: info(id)?.folder ?: ""
        write(File(d, "info.json"), json.encodeToString(ScoreInfo(id, score.title, score.composer, f, System.currentTimeMillis(), score.parts.map { it.name })))
    }

    fun info(id: String): ScoreInfo? = runCatching { json.decodeFromString<ScoreInfo>(File(dir(id), "info.json").readText()) }.getOrNull()
    fun move(id: String, folder: String) { info(id)?.let { write(File(dir(id), "info.json"), json.encodeToString(it.copy(folder = folder.trim()))) } }
    fun duplicate(id: String): String = load(id).let { create(it.copy(title = "${it.title} (cópia)"), info(id)?.folder ?: "") }
    fun delete(id: String) { dir(id).deleteRecursively() }

    fun saveVersion(id: String, name: String) {
        val d = File(dir(id), "versions").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\p{L}\\p{N} _.-]"), "").trim().take(60).ifEmpty { "Versão" }
        write(File(d, "${System.currentTimeMillis()}~$safe.json"), encode(load(id)))
    }

    fun versions(id: String): List<Version> = File(dir(id), "versions").listFiles().orEmpty().filter { it.name.endsWith(".json") }
        .map { Version(it, it.name.substringBefore('~').toLongOrNull() ?: 0, it.name.substringAfter('~').removeSuffix(".json")) }.sortedByDescending { it.time }

    fun loadVersion(v: Version): Score = decode(v.file.readText())

    private fun write(f: File, text: String, backup: Boolean = false) {
        val tmp = File(f.path + ".tmp")
        FileOutputStream(tmp).use { o -> o.write(text.toByteArray()); o.fd.sync() }
        if (backup && f.exists()) f.copyTo(File(f.path + ".bak"), overwrite = true)
        if (!tmp.renameTo(f)) throw IOException("Não foi possível gravar ${f.name}")
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun encode(s: Score): String = json.encodeToString(s)

        /** Valida o que as outras camadas supõem, para um arquivo alheio não derrubar o app. */
        fun decode(text: String): Score = try {
            json.decodeFromString<Score>(text).also { s ->
                require(s.version <= 1) { "Arquivo criado por uma versão mais nova do Pautas" }
                require(s.measures.isNotEmpty() && s.parts.all { p -> p.staves.isNotEmpty() && p.staves.all { st -> st.bars.size == s.measures.size && st.bars.all { b -> b.voices.isNotEmpty() && b.changes.all { it.tick > 0 } && b.changes.zipWithNext().all { (a, c) -> a.tick < c.tick } && b.chords.all { it.tick >= 0 && Chords.clean(it.text) == it.text } && b.chords.zipWithNext().all { (a, c) -> a.tick < c.tick } } } } && s.drawings.all { it.xs.size == it.ys.size && it.xs.isNotEmpty() && it.measure in s.measures.indices }) { "Partitura inconsistente" }
            }
        } catch (e: IllegalArgumentException) { throw IOException(e.message, e) }

        /** Maior identificador em uso, para continuar a numeração. */
        fun maxId(s: Score): Long = maxOf(s.parts.maxOfOrNull { it.id } ?: 0, s.locate().maxOfOrNull { (_, e) -> maxOf(e.id, e.dur.tuplet?.id ?: 0) } ?: 0, s.drawings.maxOfOrNull { it.id } ?: 0)
    }
}
