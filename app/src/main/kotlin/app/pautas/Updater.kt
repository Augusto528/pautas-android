package app.pautas

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Versão publicada no GitHub mais nova que a instalada. */
class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String)

/** Procura, baixa e instala versões novas. Quem garante a autoria é o Android: só aceita APK assinado com a mesma chave. */
object Updater {
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val c = open(BuildConfig.UPDATE_URL)
        try {
            if (c.responseCode == 404) null        // ainda não há versão publicada
            else parse(c.ok().inputStream.use { it.readBytes().decodeToString() }, BuildConfig.VERSION_NAME)
        } finally { c.disconnect() }
    }

    /** Resposta de `releases/latest`; nulo se não há APK mais novo que [installed]. */
    internal fun parse(json: String, installed: String): Release? {
        val r = Json.parseToJsonElement(json).jsonObject
        val version = r.getValue("tag_name").jsonPrimitive.content.removePrefix("v")
        if (!newer(version, installed)) return null
        val a = r.getValue("assets").jsonArray.map { it.jsonObject }.firstOrNull { it.getValue("name").jsonPrimitive.content.endsWith(".apk") } ?: return null
        val sha = a["digest"]?.jsonPrimitive?.content?.takeIf { it.startsWith("sha256:") } ?: return null
        return Release(version, r["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(), a.getValue("browser_download_url").jsonPrimitive.content, a.getValue("size").jsonPrimitive.long, sha.removePrefix("sha256:"))
    }

    internal fun newer(a: String, b: String): Boolean {
        fun n(s: String): List<Int>? = s.split('.').map { it.toIntOrNull() ?: return null }
        val x = n(a) ?: return false; val y = n(b) ?: return false
        for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0); if (d != 0) return d > 0 }
        return false
    }

    /** Baixa, confere e entrega ao instalador do Android. Se der certo, o sistema encerra o app e troca a versão. */
    suspend fun install(context: Context, r: Release, progress: (Float) -> Unit) {
        val apk = File(context.cacheDir, "atualizacao.apk")
        try {
            withContext(Dispatchers.IO) { download(r, apk) { ensureActive(); progress(it) } }
            commit(context, apk)
        } finally { apk.delete() }
    }

    private fun download(r: Release, to: File, progress: (Float) -> Unit) {
        val sha = MessageDigest.getInstance("SHA-256")
        var n = 0L
        val c = open(r.url)
        try {
            c.ok().inputStream.use { i -> to.outputStream().use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val k = i.read(buf); if (k < 0) break
                    n += k; if (n > r.size) break
                    o.write(buf, 0, k); sha.update(buf, 0, k); progress(n.toFloat() / r.size)
                }
            } }
        } finally { c.disconnect() }
        if (n != r.size || sha.digest().joinToString("") { "%02x".format(it) } != r.sha256) throw IOException("o arquivo chegou incompleto; tente de novo")
    }

    private suspend fun commit(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val action = "${context.packageName}.ATUALIZACAO"
        val done = CompletableDeferred<String?>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent::class.java)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    PackageInstaller.STATUS_SUCCESS -> done.complete(null)
                    PackageInstaller.STATUS_FAILURE_ABORTED -> done.complete("a instalação foi cancelada")
                    PackageInstaller.STATUS_FAILURE_STORAGE -> done.complete("falta espaço no tablet")
                    else -> done.complete(i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "o Android recusou a instalação")
                }
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val id = withContext(Dispatchers.IO) {
                val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                p.setAppPackageName(context.packageName); p.setSize(apk.length())
                // a partir da segunda atualização o Android pode dispensar a confirmação
                if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                installer.createSession(p).also { id -> installer.openSession(id).use { s -> s.openWrite("apk", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o) }; s.fsync(o) } } }
            }
            @SuppressLint("InlinedApi") // o instalador preenche o resultado no Intent
            val pi = PendingIntent.getBroadcast(context, id, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            installer.openSession(id).use { it.commit(pi.intentSender) }
            done.await()?.let { throw IOException(it) }
        } finally { context.unregisterReceiver(receiver) }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 10000; readTimeout = 20000; setRequestProperty("User-Agent", "Pautas") }
    private fun HttpURLConnection.ok() = apply { if (responseCode != 200) throw IOException("o GitHub respondeu $responseCode") }
}
