package app.pautas

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.pautas.core.io.CloudException
import app.pautas.core.io.Drive
import app.pautas.core.io.Library
import app.pautas.core.io.Sync
import app.pautas.ui.EditorModel
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Conta do Google e sincronização da biblioteca com a pasta "Pautas" do Drive. */
object DriveSync {
    /** Sobrevive à tela: abrir uma partitura no meio não interrompe o que está sendo enviado. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Deferred<Sync.Result>? = null
    private fun prefs(c: Context) = c.getSharedPreferences("drive", Context.MODE_PRIVATE)
    /** Já deu certo uma vez neste tablet: daí em diante sincroniza sozinho. */
    fun on(c: Context) = prefs(c).getBoolean("on", false)

    /** Permissão para falar com o Drive. [ask] abre a tela do Google e devolve a resposta; sem ela, ou se a pessoa desistir, nulo. */
    suspend fun token(a: Activity, ask: (suspend (PendingIntent) -> Intent?)?): String? = try {
        val client = Identity.getAuthorizationClient(a)
        val r = client.authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.file"))).build()).await()
        if (!r.hasResolution()) r.accessToken else ask?.invoke(r.pendingIntent!!)?.let { client.getAuthorizationResultFromIntent(it).accessToken }
    } catch (e: ApiException) {
        if (e.statusCode == CommonStatusCodes.CANCELED) null else throw IOException(when (e.statusCode) {
            CommonStatusCodes.NETWORK_ERROR -> "Sem conexão com o Google. Confira a internet"
            CommonStatusCodes.DEVELOPER_ERROR -> "O Pautas ainda não foi cadastrado no Google Cloud com a chave deste APK"
            CommonStatusCodes.API_NOT_CONNECTED, ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID -> "Este aparelho não tem os serviços do Google"
            else -> "O Google recusou a permissão (código ${e.statusCode})"
        }, e)
    }

    suspend fun run(a: Activity, library: Library, token: String, progress: (Float) -> Unit): Sync.Result {
        val app = a.applicationContext
        val job = running?.takeIf { it.isActive } ?: scope.async {
            EditorModel.awaitSaves()
            Sync(library, File(app.filesDir, "drive.json"), Drive(token)).run(progress).also { prefs(app).edit().putBoolean("on", true).apply() }
        }.also { running = it }
        // o Google guarda a permissão vencida; sem esquecê-la, a próxima tentativa falharia igual
        return try { job.await() } catch (e: CloudException) { if (e.denied) runCatching { Identity.getAuthorizationClient(a).clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }; throw e }
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c -> addOnSuccessListener { c.resume(it) }; addOnFailureListener { c.resumeWithException(it) }; addOnCanceledListener { c.cancel() } }
}
