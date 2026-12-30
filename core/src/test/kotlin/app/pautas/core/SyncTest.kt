package app.pautas.core

import app.pautas.core.edit.Edits
import app.pautas.core.io.*
import app.pautas.core.model.*
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.*

/** Lixeira, backup completo e sincronização. */
class SyncTest {
    private val ids = Ids(); private val ed = Edits(ids); private val tmp = createTempDirectory().toFile()
    @AfterTest fun clean() { tmp.deleteRecursively() }
    private fun new(title: String, notes: String = "c5:q") = ed.newScore(title, "", listOf("flute"), bars = 2).fill(0, 0, listOf(notes), ids)
    private fun lib(name: String) = Library(File(tmp, name).apply { mkdirs() })
    private fun Library.notes(id: String) = load(id).bar(0, 0, 0).voices[0].filter { !it.isRest }.map { it.notes[0].pitch.midi }
    private fun Library.titles() = list().map { it.title }.sorted()

    private class Fake : Cloud { val files = LinkedHashMap<String, Pair<Remote, ByteArray>>(); private var n = 0
        override fun list() = files.values.map { it.first }
        override fun read(file: String) = files.getValue(file).second
        override fun write(file: String?, name: String, score: String, folder: String, data: ByteArray): Remote { val id = file ?: "f${++n}"
            return Remote(id, name, MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }, score, folder).also { files[id] = it to data } } }

    @Test fun `lixeira guarda, devolve e esvazia sozinha`() {
        val l = lib("a"); val id = l.create(new("Valsa")); l.saveVersion(id, "v"); l.delete(id)
        assertEquals(emptyList(), l.list()); assertEquals(listOf("Valsa"), l.trash().map { it.title }); assertNotEquals(id, l.create(new("Outra"), id = id))
        l.untrash(id); assertEquals(1, l.versions(id).size); assertEquals(2, l.list().size); assertEquals(0, l.trash().size)
        l.delete(id); File(tmp, "a/.lixeira/$id").setLastModified(System.currentTimeMillis() - 31 * 86_400_000L); assertEquals(0, l.trash().size); assertFails { l.untrash(id) }
    }

    @Test fun `backup completo volta igual, com volumes, anotacoes e versoes`() {
        val a = lib("a"); var s = new("Valsa").let { it.copy(spaceMm = 1.35f, parts = it.parts.map { p -> p.copy(volume = .3f) }) }
        s = ed.draw(s, 0, 0, 0, listOf(1f, 2f), listOf(1f, 2f), Pen.MARKER); val id = a.create(s, "Danças"); a.saveVersion(id, "Antes")
        val zip = ByteArrayOutputStream().also { assertEquals(emptyList(), a.backup(it)) }.toByteArray()
        val (found, bad) = Library.read(zip, "x"); assertEquals(emptyList(), bad); val b = lib("b"); val got = b.create(found.single(), "Valsa", found[0].folder)
        assertEquals(id, got); assertEquals(s, b.load(got)); assertEquals("Danças", b.info(got)!!.folder); assertEquals(listOf("Antes"), b.versions(got).map { it.name })
        assertEquals(0, b.versions(b.create(Found(s, versions = mapOf("../../x" to "{}")), "z", "")).size)
    }

    @Test fun `sincroniza dois aparelhos sem perder nada`() {
        val cloud = Fake(); val a = lib("a"); val b = lib("b"); val sa = File(tmp, "a.json"); val sb = File(tmp, "b.json")
        fun a() = Sync(a, sa, cloud).run()
        fun b() = Sync(b, sb, cloud).run()
        val id = a.create(new("Valsa").let { it.copy(parts = it.parts.map { p -> p.copy(volume = .3f) }) }, "Danças"); b.create(new("Choro", "e5:q"))
        assertEquals(1, a().sent); b().let { assertEquals(1 to 1, it.sent to it.received) }; assertEquals("Danças", b.info(id)!!.folder); a()
        assertEquals(listOf("Choro", "Valsa"), a.titles()); assertEquals(a.titles(), b.titles()); a().let { assertEquals(0 to 0, it.sent to it.received) }
        // só um lado muda: chega ao outro, que guarda a versão anterior e o volume daqui
        b.save(id, b.load(id).fill(0, 0, listOf("d5:q e5:q"), ids)); b(); a(); assertEquals(listOf(74, 76), a.notes(id)); assertEquals(.3f, a.load(id).parts[0].volume); assertEquals(1, a.versions(id).size)
        // os dois mudam: ficam as duas, nos dois
        a.save(id, a.load(id).fill(0, 0, listOf("f5:q"), ids)); b.save(id, b.load(id).fill(0, 0, listOf("g5:q"), ids)); a(); assertEquals(listOf("Valsa (outro aparelho)"), b().copies); a(); b()
        assertEquals(listOf("Choro", "Valsa", "Valsa (outro aparelho)"), a.titles()); assertEquals(a.titles(), b.titles()); assertEquals(a.notes(id), b.notes(id))
        // aberta no editor: espera
        a.save(id, a.load(id).fill(0, 0, listOf("a5:q"), ids)); a(); b.open(id); assertEquals(0, b().received); b.closed(id); assertEquals(1, b().received); assertEquals(listOf(81), b.notes(id))
        // apagar aqui não apaga lá nem volta para cá; pasta e título mudam sem criar outro arquivo
        val n = cloud.files.size; b.delete(id); b(); a(); assertEquals(n, cloud.files.size); assertTrue(a.titles().contains("Valsa")); assertFalse(b.titles().contains("Valsa"))
        a.save(id, a.load(id).copy(title = "Valsinha")); a.move(id, "Outras"); a(); assertEquals(n, cloud.files.size); assertTrue(cloud.list().any { it.name == "Valsinha.musicxml" && it.folder == "Outras" && it.score == id })
        // aparelho que perdeu o registro liga pelo conteúdo, sem duplicar
        sa.delete(); val c = lib("c"); c.create(new("Choro", "e5:q")); a().let { assertEquals(0, it.received) }; Sync(c, File(tmp, "c.json"), cloud).run(); assertEquals(1, c.titles().count { it == "Choro" }); assertEquals(n, cloud.files.size)
    }

    @Test fun `fala com o Drive como ele espera`() {
        val saved = ArrayList<Pair<JsonObject, ByteArray>>(); var folder: JsonObject? = null; var pending: Pair<Int, JsonObject>? = null; val seen = mutableListOf<String>()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0); val host = "http://127.0.0.1:${srv.address.port}"
        srv.createContext("/") { x -> try { val m = x.requestHeaders.getFirst("X-HTTP-Method-Override") ?: x.requestMethod; val path = x.requestURI.path; val q = x.requestURI.query.orEmpty().replace('+', ' '); val body = x.requestBody.readBytes(); seen += "$m $path"
            assertEquals("Bearer t", x.requestHeaders.getFirst("Authorization"))
            fun file(i: Int) = JsonObject(saved[i].first + ("id" to JsonPrimitive("$i")) + ("md5Checksum" to JsonPrimitive("m${saved[i].second.size}")))
            val out = when { path == "/drive/v3/files" && m == "GET" -> buildJsonObject { put("files", JsonArray(if ("name='Pautas'" in q) listOfNotNull(folder) else { assertTrue("'pasta' in parents" in q, q); saved.indices.map(::file) })) }.toString()
                path == "/drive/v3/files" -> JsonObject(Json.parseToJsonElement(body.decodeToString()).jsonObject + ("id" to JsonPrimitive("pasta"))).also { folder = it }.toString()
                path.startsWith("/upload") && m != "PUT" -> { val at = path.substringAfterLast('/').toIntOrNull() ?: saved.size; pending = at to Json.parseToJsonElement(body.decodeToString()).jsonObject; x.responseHeaders.add("Location", "$host/upload/x"); "" }
                m == "PUT" -> pending!!.let { (i, o) -> if (i == saved.size) saved += o to body else saved[i] = o to body; file(i).toString() }
                else -> { x.sendResponseHeaders(200, 0); x.responseBody.use { it.write(saved[path.substringAfterLast('/').toInt()].second) }; return@createContext } }
            x.sendResponseHeaders(200, out.length.toLong().let { if (it == 0L) -1 else out.toByteArray().size.toLong() }); if (out.isNotEmpty()) x.responseBody.use { it.write(out.toByteArray()) } } catch (e: Throwable) { e.printStackTrace(); throw e } }
        srv.start(); try {
            val a = lib("a"); val id = a.create(new("Canção"), "Mar"); val state = File(tmp, "s.json"); assertEquals(1, Sync(a, state, Drive("t", host)).run().sent)
            assertEquals("Canção.musicxml", saved.single().first["name"]!!.jsonPrimitive.content); assertEquals(id, saved[0].first["appProperties"]!!.jsonObject["pautasId"]!!.jsonPrimitive.content); assertEquals("pasta", saved[0].first["parents"]!!.jsonArray[0].jsonPrimitive.content)
            a.save(id, a.load(id).copy(composer = "Alguém")); assertEquals(1, Sync(a, state, Drive("t", host)).run().sent); assertEquals(1, saved.size); assertTrue("PATCH /upload/drive/v3/files/0" in seen); assertNull(saved[0].first["parents"])
            val b = lib("b"); assertEquals(1, Sync(b, File(tmp, "s2.json"), Drive("t", host)).run().received); assertEquals("Alguém", b.load(id).composer)
        } finally { srv.stop(0) }
        assertFailsWith<CloudException> { Drive("t", host).list() }
    }
}
