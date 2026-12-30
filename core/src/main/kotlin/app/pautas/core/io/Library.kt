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

/** Partitura lida de um arquivo, ainda fora da biblioteca, com as ressalvas da leitura. */
class Found(val score: Score, val folder: String = "", val warnings: List<String> = emptyList(), /** No backup completo: a identificação e as versões guardadas, pelo nome do arquivo. */ val id: String? = null, val versions: Map<String, String> = emptyMap())

class Version(val file: File, val time: Long, val name: String)

/**
 * Biblioteca em disco: uma pasta por partitura, com `score.json`, `info.json` e `versions/`.
 * Cada gravação vai para um arquivo temporário e só então substitui o anterior, que fica como `.bak`;
 * assim um encerramento no meio da gravação nunca perde a última versão boa.
 */
class Library(private val root: File) {
    private fun dir(id: String) = File(root, id)

    fun list(): List<ScoreInfo> = root.listFiles().orEmpty().filter { it.isDirectory && it.name != TRASH }.mapNotNull { d ->
        runCatching { json.decodeFromString<ScoreInfo>(File(d, "info.json").readText()) }.getOrNull()
            // info perdido: recupera a partir da própria partitura
            ?: runCatching { load(d.name).let { ScoreInfo(d.name, it.title, it.composer, "", d.lastModified()) } }.getOrNull()
    }.sortedByDescending { it.modified }

    /** [id]: a identificação que a partitura já tinha em outro lugar, usada se estiver livre aqui. */
    fun create(score: Score, folder: String = "", id: String? = null): String =
        (id?.takeIf { UUID_RX.matches(it) && !dir(it).exists() && !File(bin, it).exists() } ?: UUID.randomUUID().toString()).also { save(it, score, folder) }

    /** Guarda o que veio de um arquivo, com as versões que o backup trouxe. */
    fun create(f: Found, title: String, folder: String): String = create(f.score.copy(title = title), folder, f.id).also { id ->
        if (f.versions.isNotEmpty()) File(dir(id), "versions").let { d -> d.mkdirs(); for ((n, t) in f.versions) if (VERSION_RX.matches(n)) write(File(d, n), t) }
    }

    /** Partituras abertas no editor: a sincronização não mexe nelas por trás dele. */
    private val busy = HashMap<String, Int>()      // quantas vezes: ao recriar a tela, a nova abre antes de a antiga fechar
    fun open(id: String) { synchronized(busy) { busy[id] = (busy[id] ?: 0) + 1 } }
    fun closed(id: String) { synchronized(busy) { busy[id]?.let { if (it > 1) busy[id] = it - 1 else busy -= id } } }
    /** Faz [f] só se a partitura não estiver aberta nem for aberta enquanto isso. */
    fun ifClosed(id: String, f: () -> Boolean): Boolean = synchronized(busy) { id !in busy && dir(id).exists() && f() }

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

    private val bin = File(root, TRASH)
    /** Vai para a lixeira, de onde ainda dá para voltar. */
    fun delete(id: String) { bin.mkdirs(); val to = File(bin, id); to.deleteRecursively()
        if (dir(id).exists() && !dir(id).renameTo(to)) throw IOException("Não foi possível mover para a lixeira"); to.setLastModified(System.currentTimeMillis()) }
    /** O que está na lixeira, com a data em que foi para lá; o que passou de [days] dias sai de vez. */
    fun trash(days: Int = 30): List<ScoreInfo> = bin.listFiles().orEmpty().mapNotNull { d ->
        if (System.currentTimeMillis() - d.lastModified() > days * 86_400_000L) { d.deleteRecursively(); null }
        else (runCatching { json.decodeFromString<ScoreInfo>(File(d, "info.json").readText()) }.getOrNull() ?: ScoreInfo(d.name, "")).copy(modified = d.lastModified())
    }.sortedByDescending { it.modified }
    fun untrash(id: String) { if (dir(id).exists() || !File(bin, id).renameTo(dir(id))) throw IOException("Não foi possível recuperar a partitura") }
    fun destroy(id: String) { File(bin, id).deleteRecursively() }

    fun saveVersion(id: String, name: String) {
        val d = File(dir(id), "versions").apply { mkdirs() }
        val safe = name.replace(Regex("[^\\p{L}\\p{N} _.-]"), "").trim().take(60).ifEmpty { "Versão" }
        write(File(d, "${System.currentTimeMillis()}~$safe.json"), encode(load(id)))
    }

    fun versions(id: String): List<Version> = File(dir(id), "versions").listFiles().orEmpty().filter { it.name.endsWith(".json") }
        .map { Version(it, it.name.substringBefore('~').toLongOrNull() ?: 0, it.name.substringAfter('~').removeSuffix(".json")) }.sortedByDescending { it.time }

    fun loadVersion(v: Version): Score = decode(v.file.readText())

    /** Todas as partituras em MusicXML, uma por arquivo, nas pastas em que estão: o formato que o Pautas de outro aparelho lê. Devolve os títulos das que não abriram. */
    fun pack(out: java.io.OutputStream): List<String> = java.util.zip.ZipOutputStream(out).use { z ->
        val names = FileNames()
        val bad = mutableListOf<String>()
        for (i in list()) { val s = try { load(i.id) } catch (e: IOException) { bad += i.title; continue }; z.putNextEntry(java.util.zip.ZipEntry("${names.next(s.title, i.folder)}.musicxml")); z.write(xml(s)); z.closeEntry() }
        bad
    }

    /** Cópia fiel da biblioteca, com volumes, anotações, tamanho da pauta e versões; só o Pautas do Android a lê. Devolve os títulos das que não abriram. */
    fun backup(out: java.io.OutputStream): List<String> = java.util.zip.ZipOutputStream(out).use { z ->
        val bad = mutableListOf<String>(); var size = 0L
        fun put(name: String, text: ByteArray) { z.putNextEntry(java.util.zip.ZipEntry(name)); z.write(text); z.closeEntry(); size += text.size }
        put(BACKUP, "1".toByteArray()); val all = list()
        for (i in all) try { put("${i.id}/score.json", encode(load(i.id)).toByteArray()); put("${i.id}/info.json", json.encodeToString(i).toByteArray()) } catch (e: IOException) { bad += i.title }
        // as versões mais novas primeiro, até onde outro tablet consegue ler o arquivo de volta
        for ((id, v) in all.flatMap { i -> versions(i.id).map { i.id to it } }.sortedByDescending { it.second.time }) if (size + v.file.length() < 150_000_000) put("$id/versions/${v.file.name}", v.file.readBytes())
        bad
    }

    /** Põe [score] no lugar da partitura [id]; a anterior fica nas versões dela. */
    fun replace(id: String, score: Score) { saveVersion(id, "Antes de substituir"); save(id, score) }

    private fun write(f: File, text: String, backup: Boolean = false) {
        val tmp = File(f.path + ".tmp")
        FileOutputStream(tmp).use { o -> o.write(text.toByteArray()); o.fd.sync() }
        if (backup && f.exists()) f.copyTo(File(f.path + ".bak"), overwrite = true)
        if (!tmp.renameTo(f)) throw IOException("Não foi possível gravar ${f.name}")
    }

    companion object {
        private const val TRASH = ".lixeira"
        private const val BACKUP = "pautas-backup"
        private val UUID_RX = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val VERSION_RX = Regex("\\d+~[\\p{L}\\p{N} _.-]+\\.json")
        private val json = Json { ignoreUnknownKeys = true }
        private fun isScore(path: String) = !path.startsWith("__MACOSX") && !path.substringAfterLast('/').startsWith(".") && path.substringAfterLast('.').lowercase() in setOf("musicxml", "xml", "mxl")

        /** Zip com várias partituras, e não um .mxl, que é uma só compactada. */
        private fun pack(data: ByteArray): Map<String, ByteArray>? = if (data.size > 2 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte()) MusicXml.entries(data).takeIf { "META-INF/container.xml" !in it && it.keys.any(::isScore) } else null

        fun xml(s: Score): ByteArray { var n = maxId(s); return MusicXml.write(s) { ++n }.toByteArray() }

        /** Lê .musicxml, .xml, .mxl, .mid, .pautas ou um zip com várias partituras; devolve também o que ficou de fora do zip. */
        fun read(data: ByteArray, title: String): Pair<List<Found>, List<String>> {
            var n = 0L; val ids = { ++n }
            fun xml(d: ByteArray, title: String, folder: String = "") = MusicXml.read(d, ids).let { r -> Found(if (r.score.title.isBlank()) r.score.copy(title = title) else r.score, folder, r.warnings) }
            val head = data.copyOf(minOf(64, data.size)).decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t')
            if (data.size > 2 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte()) MusicXml.entries(data).takeIf { BACKUP in it }?.let { all ->
                val out = mutableListOf<String>()
                return all.keys.filter { it.endsWith("/score.json") }.mapNotNull { k -> val id = k.substringBefore('/')
                    val info = runCatching { json.decodeFromString<ScoreInfo>(all.getValue("$id/info.json").decodeToString()) }.getOrNull()
                    try { Found(decode(all.getValue(k).decodeToString()), info?.folder.orEmpty(), id = id, versions = all.filterKeys { it.startsWith("$id/versions/") }.map { (n, d) -> n.substringAfterLast('/') to d.decodeToString() }.toMap()) }
                    catch (e: IOException) { out += "${info?.title ?: id}: ${e.message}"; null }
                } to out
            }
            pack(data)?.let { pack ->
                val out = mutableListOf<String>()
                return pack.filter { (k, _) -> isScore(k) }.mapNotNull { (path, d) -> n = 0
                    val name = path.substringAfterLast('/').substringBeforeLast('.')
                    try { xml(d, name, path.substringBeforeLast('/', "").substringAfterLast('/')) } catch (e: IOException) { out += "$name: ${e.message}"; null } catch (e: RuntimeException) { out += "$name: arquivo ilegível"; null }
                } to out
            }
            return listOf(when {
                head.startsWith("MThd") -> Found(Midi.read(data, title, ids))
                head.startsWith("{") -> Found(decode(data.decodeToString()))
                else -> xml(data, title)
            }) to emptyList()
        }

        fun encode(s: Score): String = json.encodeToString(s)

        /** Valida o que as outras camadas supõem, para um arquivo alheio não derrubar o app. */
        fun decode(text: String): Score = try {
            json.decodeFromString<Score>(text).also { s ->
                require(s.version <= 1) { "Arquivo criado por uma versão mais nova do Pautas" }
                require(s.measures.isNotEmpty() && s.parts.all { p -> p.staves.isNotEmpty() && p.staves.all { st -> st.bars.size == s.measures.size && st.bars.all { b -> b.voices.isNotEmpty() && b.changes.all { it.tick > 0 } && b.changes.zipWithNext().all { (a, c) -> a.tick < c.tick } && b.chords.all { it.tick >= 0 && Chords.clean(it.text) == it.text } && b.chords.zipWithNext().all { (a, c) -> a.tick < c.tick } } } } && s.drawings.all { it.xs.size == it.ys.size && it.xs.isNotEmpty() && it.measure in s.measures.indices }) { "Partitura inconsistente" }
                require(s.spaceMm > 0 && s.measures.all { m -> (m.bpm ?: 1.0) > 0 && (m.length ?: 1) > 0 && m.time.let { it == null || it.beats in 1..64 && it.unit in listOf(1, 2, 4, 8, 16, 32) } } &&
                    s.locate().all { (_, e) -> e.tremolo in 0..3 && e.dur.dots in 0..4 && e.dur.tuplet.let { it == null || it.actual > 0 && it.normal > 0 } }) { "Partitura com valores impossíveis" }
            }
        } catch (e: IllegalArgumentException) { throw IOException(e.message, e) }

        /** Maior identificador em uso, para continuar a numeração. */
        fun maxId(s: Score): Long = maxOf(s.parts.maxOfOrNull { it.id } ?: 0, s.locate().maxOfOrNull { (_, e) -> maxOf(e.id, e.dur.tuplet?.id ?: 0) } ?: 0, s.drawings.maxOfOrNull { it.id } ?: 0)
    }
}
