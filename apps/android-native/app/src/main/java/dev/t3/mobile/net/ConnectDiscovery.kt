package dev.t3.mobile.net

import dev.t3.mobile.tr
import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class CloudHost(val id: String, val name: String, val url: HttpUrl)

internal class Verification(val url: HttpUrl, val code: String)

/** Use T3's public device authorization grant for discovery only. No account tokens on disk. */
internal class ConnectDiscovery(
    private val http: OkHttpClient = OkHttpClient.Builder().followRedirects(false).build(),
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val issuer = "https://clerk.t3.codes/oauth/"
    private val clientId = "hzxSgY2cH10sDU2r" // T3CODE_CLERK_CLI_OAUTH_CLIENT_ID in .env.example

    private suspend fun request(request: Request): JSONObject =
        withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                val json = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
                if (response.code >= 500) throw IOException()
                if (json == null || (!response.isSuccessful && !json.has("error"))) {
                    error(
                        tr("Accesso non disponibile. Riprova.", "Sign-in unavailable. Try again.")
                    )
                }
                json
            }
        }

    private fun form(path: String, vararg fields: Pair<String, String>): Request {
        val body = FormBody.Builder().add("client_id", clientId)
        for ((key, value) in fields) body.add(key, value)
        return Request.Builder().url(issuer + path).post(body.build()).build()
    }

    suspend fun discover(onReady: (Verification) -> Unit): List<CloudHost> {
        val grant = request(form("device_authorization", "scope" to "openid profile email"))
        val url =
            (grant.str("verification_uri_complete") ?: grant.str("verification_uri"))
                ?.toHttpUrlOrNull()
        check(
            url != null &&
                url.isHttps &&
                url.host == "accounts.t3.codes" &&
                url.port == 443 &&
                url.username.isEmpty() &&
                url.password.isEmpty() &&
                url.encodedPath == "/device"
        ) {
            tr("Pagina di accesso non riconosciuta.", "Unrecognized verification page.")
        }
        val poll =
            form(
                "token",
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                "device_code" to grant.getString("device_code"),
            )
        var interval = grant.optLong("interval", 5).coerceIn(1, 60) * 1000
        val token =
            withTimeoutOrNull(grant.getLong("expires_in").coerceIn(1, 900) * 1000) {
                onReady(Verification(url, grant.getString("user_code")))
                var access: String? = null
                while (access == null) {
                    pause(interval)
                    val result =
                        try {
                            request(poll)
                        } catch (e: IOException) {
                            interval += 5000
                            continue
                        }
                    when (result.str("error")) {
                        "authorization_pending" -> continue
                        "slow_down" -> interval += 5000
                        "access_denied" -> error(tr("Accesso annullato.", "Sign-in declined."))
                        "expired_token" -> return@withTimeoutOrNull null
                        null -> access = result.getString("access_token")
                        else -> error(tr("Autorizzazione non riuscita.", "Authorization failed."))
                    }
                }
                access
            } ?: error(tr("Codice scaduto. Accedi di nuovo.", "Code expired. Sign in again."))
        val response =
            request(
                Request.Builder()
                    .url("https://relay.t3.codes/v1/environments")
                    .header("Authorization", "Bearer $token")
                    .build()
            )
        return response.getJSONArray("environments").objects().mapNotNull { item ->
            val endpoint = item.obj("endpoint") ?: return@mapNotNull null
            if (endpoint.str("providerKind") !in setOf("cloudflare_tunnel", "t3_relay"))
                return@mapNotNull null
            val base = endpoint.str("httpBaseUrl")?.toHttpUrlOrNull() ?: return@mapNotNull null
            if (
                !base.isHttps ||
                    base.username.isNotEmpty() ||
                    base.password.isNotEmpty() ||
                    base.port != 443 ||
                    base.encodedPath != "/" ||
                    base.query != null ||
                    base.fragment != null
            )
                return@mapNotNull null
            CloudHost(item.getString("environmentId"), item.getString("label"), base)
        }
    }
}
