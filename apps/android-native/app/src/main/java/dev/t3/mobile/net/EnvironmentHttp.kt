package dev.t3.mobile.net

import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal data class EnvironmentDescriptor(
    val environmentId: String,
    val label: String,
    val protocolVersion: Int,
) {
    fun requireCompatible() {
        if (protocolVersion == PROTOCOL_VERSION) return
        throw T3Exception(
            T3Exception.Kind.INCOMPATIBLE,
            if (protocolVersion > PROTOCOL_VERSION) "Update this app to connect to $label."
            else "Update T3 Code on $label to connect.",
        )
    }

    companion object {
        const val PROTOCOL_VERSION = 2
    }
}

internal data class AccessToken(val token: String, val expiresAt: Long?) {
    override fun toString() = "AccessToken(expiresAt=$expiresAt)"
}

/** The environment's plain HTTP routes; see `packages/contracts/src/environmentHttp.ts`. */
internal class EnvironmentHttp(client: OkHttpClient) {
    // Following a redirect could hand a pairing code or an upload to another host.
    private val client = client.newBuilder().followRedirects(false).build()

    suspend fun descriptor(base: HttpUrl): EnvironmentDescriptor {
        val body = json(Request.Builder().url(base.path("/.well-known/t3/environment")).build())
        return EnvironmentDescriptor(
            environmentId = body.str("environmentId") ?: throw notT3(),
            label = body.str("label") ?: base.host,
            // Servers from before negotiation speak the first version.
            protocolVersion = body.int("orchestrationProtocolVersion") ?: 1,
        )
    }

    suspend fun exchangePairingCode(base: HttpUrl, code: String, deviceLabel: String): AccessToken {
        val form = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
            .add("subject_token", code)
            .add("subject_token_type", "urn:t3:params:oauth:token-type:environment-bootstrap")
            .add("requested_token_type", "urn:ietf:params:oauth:token-type:access_token")
            .add("client_label", deviceLabel)
            .add("client_device_type", "mobile")
            .add("client_os", "Android")
            .build()
        val body = json(
            Request.Builder().url(base.path("/oauth/token")).post(form).build(),
            unauthorized = "The pairing code is wrong, used or expired. Create a new one.",
        )
        val expiresIn = body.long("expires_in")
        return AccessToken(
            token = body.str("access_token") ?: throw notT3(),
            expiresAt = expiresIn?.let { System.currentTimeMillis() + it * 1000 },
        )
    }

    /** Checks an access token the user already has. */
    suspend fun session(base: HttpUrl, token: String): AccessToken {
        val body = json(authorized(base.path("/api/auth/session"), token).build())
        if (!body.bool("authenticated")) {
            throw T3Exception(T3Exception.Kind.AUTH, "The server did not accept this access token.")
        }
        return AccessToken(token, body.time("expiresAt"))
    }

    suspend fun historyPage(base: HttpUrl, token: String, threadId: String, cursor: String): JSONObject {
        val url = base.newBuilder()
            .addPathSegments("api/orchestration/threads")
            .addPathSegment(threadId)
            .addPathSegment("history")
            .addQueryParameter("cursor", cursor)
            .build()
        return json(
            authorized(url, token)
                .header("x-t3-orchestration-protocol", EnvironmentDescriptor.PROTOCOL_VERSION.toString())
                .build(),
        )
    }

    /** [relativeUrl] is signed by the server, so the request carries no credential. */
    suspend fun upload(base: HttpUrl, relativeUrl: String, bytes: ByteArray) {
        val url = base.resolve(relativeUrl)
        if (url == null || url.host != base.host || url.port != base.port) throw notT3()
        execute(Request.Builder().url(url).post(bytes.toRequestBody()).build()).use { response ->
            if (!response.isSuccessful) throw failure(response, bodyOf(response), null)
        }
    }

    /** Asset links are already signed. Never attach credentials or follow redirects. */
    suspend fun download(base:HttpUrl, relativeUrl:String, out:OutputStream, expected:Long){
        val url=base.resolve(relativeUrl)
        if (!relativeUrl.startsWith("/api/assets/") || url==null || url.scheme!=base.scheme ||
            url.host!=base.host || url.port!=base.port || !url.encodedPath.startsWith("/api/assets/")) throw notT3()
        execute(Request.Builder().url(url).build()).use { response->
            if(!response.isSuccessful)throw failure(response,bodyOf(response),null)
            val source=response.body?.byteStream()?:throw notT3()
            val buffer=ByteArray(65536)
            var remaining=expected
            while(true){
                coroutineContext.ensureActive()
                val count=source.read(buffer)
                if(count<0)break
                remaining-=count
                if(remaining<0)break
                out.write(buffer,0,count)
            }
            if(remaining!=0L)throw T3Exception(T3Exception.Kind.REJECTED,"File size changed during download.")
        }
    }

    private fun authorized(url: HttpUrl, token: String) =
        Request.Builder().url(url).header("Authorization", "Bearer $token")

    private suspend fun json(request: Request, unauthorized: String? = null): JSONObject =
        execute(request).use { response ->
            val body = bodyOf(response)
            if (!response.isSuccessful) throw failure(response, body, unauthorized)
            runCatching { JSONObject(body) }.getOrElse { throw notT3() }
        }

    private suspend fun execute(request: Request): Response = try {
        client.newCall(request).await()
    } catch (error: IOException) {
        throw T3Exception(
            T3Exception.Kind.OFFLINE,
            "Could not reach ${request.url.host}. Check the address and your network.",
            error,
        )
    }

    private fun bodyOf(response: Response): String = try {
        response.body?.string().orEmpty()
    } catch (error: IOException) {
        throw T3Exception(T3Exception.Kind.OFFLINE, "The connection dropped.", error)
    }

    private fun failure(response: Response, body: String, unauthorized: String?): T3Exception {
        val location = response.header("Location")
        if (response.isRedirect && location != null) {
            val target = response.request.url.resolve(location)?.host ?: "another address"
            return T3Exception(
                T3Exception.Kind.INVALID_INPUT,
                "This address redirects to $target. Use the final address instead.",
            )
        }
        val error = runCatching { JSONObject(body) }.getOrNull()
        return when (response.code) {
            401 -> T3Exception(T3Exception.Kind.AUTH, unauthorized ?: authMessage(error))
            403 -> T3Exception(T3Exception.Kind.PERMISSION, "This device may not do that on the server.")
            else -> T3Exception(
                T3Exception.Kind.REJECTED,
                error?.str("message") ?: "The server answered with error ${response.code}.",
            )
        }
    }

    private fun notT3() =
        T3Exception(T3Exception.Kind.INVALID_INPUT, "No T3 Code server answered at this address.")

    companion object {
        fun authMessage(error: JSONObject?): String = when (error?.str("credentialFailureReason")) {
            "session_expired" -> "This device's access expired. Pair it again."
            "session_revoked" -> "This device was signed out on the server. Pair it again."
            else -> "The server did not accept this device. Pair it again."
        }

        fun parseBase(url: String): HttpUrl = url.toHttpUrl()
    }
}

private fun HttpUrl.path(path: String): HttpUrl = newBuilder().encodedPath(path).build()

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) continuation.resume(response) else response.close()
        }
    })
}
