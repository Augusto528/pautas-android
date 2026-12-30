package app.pautas.core.io

import app.pautas.core.model.Score
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** Arquivo de partitura na nuvem. [score] e [folder]: a identificação e a pasta que os aparelhos combinam entre si. */
class Remote(val file: String, val name: String, val md5: String, val score: String?, val folder: String)

interface Cloud {
    fun list(): List<Remote>
    fun read(file: String): ByteArray
    /** Cria ou, com [file], troca o conteúdo; devolve como ficou. */
    fun write(file: String?, name: String, score: String, folder: String, data: ByteArray): Remote
}

/**
 * Deixa a biblioteca e a nuvem iguais. Mudou só de um lado, vale o lado que mudou; mudou dos dois, ficam as duas.
 * Nada é apagado: nem aqui o que sumiu de lá, nem lá o que foi apagado aqui. O mesmo combinado vale no app do iPad.
 */
class Sync(private val library: Library, private val state: File, private val cloud: Cloud) {
    /** Como a partitura local e o arquivo [file] estavam na última vez em que ficaram iguais. */
    @Serializable private data class Link(val file: String, val score: String, val md5: String, val local: String, val folder: String)
    class Result(val sent: Int, val received: Int, val copies: List<String>, val problems: List<String>)

    private val json = Json { ignoreUnknownKeys = true }
    private val links: MutableMap<String, Link> = runCatching { json.decodeFromString<Map<String, Link>>(state.readText()) }.getOrDefault(emptyMap()).toMutableMap()
    private fun remember(id: String, l: Link) { links[id] = l; val tmp = File(state.path + ".tmp"); tmp.writeText(json.encodeToString<Map<String, Link>>(links)); if (!tmp.renameTo(state)) throw IOException("Não foi possível gravar a sincronização") }

    fun run(progress: (Float) -> Unit = {}): Result {
        var sent = 0; var received = 0; val copies = mutableListOf<String>(); val problems = mutableListOf<String>()
        val there = cloud.list(); val byFile = there.associateBy { it.file }; val names = FileNames(there.map { it.name.substringBeforeLast('.') })
        val here = library.list(); val total = (here.size + there.size).coerceAtLeast(1); var done = 0
        fun name(title: String, old: Remote?): String { val now = old?.name?.substringBeforeLast('.'); val want = FileNames().next(title)
            return (if (now != null && (now == want || now.matches(Regex(Regex.escape(want) + " \\(\\d+\\)")))) now else names.next(title)) + ".musicxml" }
        fun send(id: String, info: ScoreInfo, data: ByteArray, old: Remote?, key: String) { val r = cloud.write(old?.file, name(info.title, old), key, info.folder, data); remember(id, Link(r.file, key, r.md5, md5(data), info.folder)); sent++ }
        fun parse(r: Remote): Score = Library.read(cloud.read(r.file), r.name.substringBeforeLast('.')).first.singleOrNull()?.score ?: throw IOException("arquivo sem partitura")
        fun each(what: String, f: () -> Unit) { try { f() } catch (e: CloudException) { throw e } catch (e: IOException) { problems += "${what.ifBlank { "Sem título" }}: ${e.message}" }; progress(++done / total.toFloat()) }

        // 1. o que está lá e ainda não tem par aqui
        val known = links.values.map { it.file }.toMutableSet(); val print = HashMap<String, String?>()
        for (r in there) each(r.name) {
            if (r.file in known) return@each
            val s = parse(r); val mark = Shelf.print(s); val alone = library.list().filter { it.id !in links }
            val twin = alone.firstOrNull { it.id == r.score } ?: alone.firstOrNull { i -> print.getOrPut("${i.id} ${i.modified}") { runCatching { Shelf.print(library.load(i.id)) }.getOrNull() } == mark }
            val id = twin?.id ?: library.create(s, r.folder, r.score).also { received++ }
            // o par de mesma identificação, mas com outra música, é resolvido como mudança dos dois lados
            val same = twin == null || Shelf.print(library.load(id)) == mark
            remember(id, Link(r.file, r.score ?: id, if (same) r.md5 else "", if (same) md5(Library.xml(library.load(id))) else "", library.info(id)?.folder ?: r.folder))
        }

        // 2. o que está aqui
        for (i in library.list()) each(i.title) {
            val data = Library.xml(library.load(i.id)); val now = md5(data); val link = links[i.id]; val r = link?.let { byFile[it.file] }
            if (link == null) return@each send(i.id, i, data, null, i.id)
            val mine = now != link.local || i.folder != link.folder
            if (r == null) { if (now != link.local) send(i.id, i, data, null, link.score); return@each }       // apagado lá: só volta se mudou aqui
            val theirs = r.md5 != link.md5
            if (!theirs) { if (mine) send(i.id, i, data, r, link.score) else if (r.folder != link.folder) { library.move(i.id, r.folder); remember(i.id, link.copy(folder = r.folder)) }; return@each }
            val s = parse(r)
            if (now == link.local) {
                var after = ""
                val ok = library.ifClosed(i.id) { val old = library.load(i.id)
                    (md5(Library.xml(old)) == now).also { if (it) { library.replace(i.id, dress(s, old)); library.move(i.id, r.folder); after = md5(Library.xml(library.load(i.id))) } } }
                if (ok) { remember(i.id, link.copy(md5 = r.md5, local = after, folder = r.folder)); received++ }        // aberta agora: fica para a próxima vez
            } else if (Shelf.print(s) == Shelf.print(library.load(i.id))) remember(i.id, link.copy(md5 = r.md5, local = now))
            else {
                val title = "${s.title.ifBlank { "Sem título" }} (outro aparelho)"; val copy = library.create(s.copy(title = title), r.folder)
                send(copy, library.info(copy)!!, Library.xml(library.load(copy)), null, copy)
                send(i.id, i, data, r, link.score); copies += title
            }
        }
        return Result(sent, received, copies, problems)
    }

    /** O MusicXML não leva volumes, anotações nem o tamanho da pauta: ficam os que a partitura já tinha aqui, se as partes são as mesmas. */
    private fun dress(new: Score, old: Score): Score = if (new.parts.map { it.instrument to it.staves.size } != old.parts.map { it.instrument to it.staves.size }) new
        else new.copy(parts = new.parts.zip(old.parts) { n, o -> n.copy(id = o.id, volume = o.volume, pan = o.pan, mute = o.mute, solo = o.solo) }, spaceMm = old.spaceMm, landscape = old.landscape, courtesy = old.courtesy,
            drawings = old.drawings.filter { it.measure < new.measures.size }).inConcert(old.concert)

    private fun md5(d: ByteArray) = MessageDigest.getInstance("MD5").digest(d).joinToString("") { "%02x".format(it) }
}

/** Falha que impede a sincronização inteira, e não só uma partitura: sem internet, sem permissão, sem espaço. */
class CloudException(message: String, val denied: Boolean = false, cause: Throwable? = null) : IOException(message, cause)

/** Pasta "Pautas" do Google Drive, com a permissão que só enxerga os arquivos criados pelo próprio Pautas (drive.file). */
class Drive(private val token: String, private val host: String = "https://www.googleapis.com") : Cloud {
    private val fields = "id,name,md5Checksum,appProperties"
    private val folder: String by lazy {
        find("name='Pautas' and mimeType='$FOLDER' and 'root' in parents and trashed=false").firstOrNull()?.str("id")
            ?: call("POST", "/drive/v3/files?fields=id", buildJsonObject { put("name", "Pautas"); put("mimeType", FOLDER) }.toString().toByteArray(), "application/json").obj().str("id")!!
    }

    override fun list() = find("'$folder' in parents and mimeType!='$FOLDER' and trashed=false").filter { it.str("name").orEmpty().substringAfterLast('.').lowercase() in setOf("musicxml", "xml") }.map(::remote)
    override fun read(file: String) = call("GET", "/drive/v3/files/$file?alt=media")
    override fun write(file: String?, name: String, score: String, folder: String, data: ByteArray): Remote {
        val about = buildJsonObject { put("name", name); put("mimeType", TYPE); put("appProperties", buildJsonObject { put("pautasId", score); put("pautasPasta", folder) }); if (file == null) put("parents", buildJsonArray { add(this@Drive.folder) }) }
        // em duas etapas, porque o envio numa só tem limite de 5 MB
        var to = ""
        call(if (file == null) "POST" else "PATCH", "/upload/drive/v3/files${file?.let { "/$it" } ?: ""}?uploadType=resumable&fields=$fields", about.toString().toByteArray(), "application/json; charset=UTF-8") { to = it.getHeaderField("Location") ?: throw CloudException("O Drive não aceitou o envio") }
        return remote(call("PUT", to, data, TYPE).obj())
    }

    private fun remote(o: JsonObject) = (o["appProperties"] as? JsonObject).let { p -> Remote(o.str("id")!!, o.str("name").orEmpty(), o.str("md5Checksum").orEmpty(), p?.str("pautasId"), p?.str("pautasPasta").orEmpty()) }
    private fun find(q: String): List<JsonObject> = buildList { var next: String? = null
        do { val o = call("GET", "/drive/v3/files?q=${URLEncoder.encode(q, "UTF-8")}&pageSize=1000&fields=${URLEncoder.encode("nextPageToken,files($fields)", "UTF-8")}" + (next?.let { "&pageToken=$it" } ?: "")).obj()
            addAll(o["files"]!!.jsonArray.map { it.jsonObject }); next = o.str("nextPageToken") } while (next != null) }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun ByteArray.obj() = try { Json.parseToJsonElement(decodeToString()).jsonObject } catch (e: IllegalArgumentException) { throw CloudException("Resposta inesperada do Drive", cause = e) }

    private fun call(method: String, path: String, body: ByteArray? = null, type: String? = null, see: (HttpURLConnection) -> Unit = {}): ByteArray {
        val url = if (path.startsWith("/")) host + path else path
        // o endereço de envio vem na resposta: a permissão só vai para o próprio Google
        if (!url.startsWith("$host/")) throw CloudException("Endereço de envio inesperado")
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 60_000; c.setRequestProperty("Authorization", "Bearer $token")
            c.requestMethod = if (method == "PATCH") "POST" else method; if (method == "PATCH") c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", type); c.setFixedLengthStreamingMode(body.size); c.outputStream.use { it.write(body) } }
            val code = c.responseCode
            if (code !in 200..299) { val why = c.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
                throw when {
                    code == 401 -> CloudException("A permissão do Google venceu. Tente de novo", true)
                    code == 403 && "storageQuota" in why -> CloudException("O seu Google Drive está sem espaço")
                    code == 403 && ("accessNotConfigured" in why || "SERVICE_DISABLED" in why) -> CloudException("Falta ativar a Google Drive API no projeto do Google Cloud")
                    code == 404 && "/drive/v3/files/" in url -> IOException("o arquivo sumiu do Drive")
                    else -> CloudException("O Drive respondeu com o erro $code")
                } }
            see(c); return c.inputStream.use { it.readBytes() }
        } catch (e: CloudException) { throw e } catch (e: IOException) { if (e.message == "o arquivo sumiu do Drive") throw e; throw CloudException("Sem conexão com o Drive. Confira a internet", cause = e) }
        finally { c.disconnect() }
    }

    private companion object { const val FOLDER = "application/vnd.google-apps.folder"; const val TYPE = "application/vnd.recordare.musicxml+xml" }
}
