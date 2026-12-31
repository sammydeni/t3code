package dev.t3.mobile.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Mirrors `packages/shared/src/remote.ts` and the mobile app's `pairing.ts`. */
internal data class PairingTarget(val baseUrl: HttpUrl, val credential: String) {
    // The generated toString would put the one-time code in logs.
    override fun toString() = "PairingTarget($baseUrl)"

    companion object {
        private val APP_LINK = Regex("^t3(?:code|nitro)(?:-[a-z]+)?://", RegexOption.IGNORE_CASE)
        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z\\d+.-]*://")
        private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        fun fromPayload(payload: String): PairingTarget {
            var text = payload.trim()
            if (text.isEmpty()) throw invalid("The code did not contain a pairing link.")
            if (APP_LINK.containsMatchIn(text)) {
                // HttpUrl reads only http(s), and only the query of an app link matters.
                text = text.replaceFirst(APP_LINK, "http://").toHttpUrlOrNull()
                    ?.queryParameter("pairingUrl")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw invalid("This link does not contain a pairing address.")
            }
            val url = httpScheme(text)?.toHttpUrlOrNull()
                ?: throw invalid("This is not a T3 Code pairing link.")
            val token = fragmentParameter(url, "token") ?: parameter(url, "token")
                ?: throw invalid("This pairing link is missing its code.")
            val hosted = parameter(url, "host")
            return PairingTarget(if (hosted != null) parseHost(hosted) else origin(url), token)
        }

        fun fromHost(host: String, code: String): PairingTarget {
            val credential = code.trim()
            if (credential.isEmpty()) throw invalid("Enter a pairing code.")
            return PairingTarget(parseHost(host), credential)
        }

        fun parseHost(host: String): HttpUrl {
            val text = host.trim().trimStart('/')
            if (text.isEmpty()) throw invalid("Enter a server address.")
            val url = if (SCHEME.containsMatchIn(text)) {
                httpScheme(text)
            } else {
                // A bare IP address is a LAN or Tailscale server, which has no certificate.
                val name = "http://$text".toHttpUrlOrNull()?.host.orEmpty()
                val scheme = if (IPV4.matches(name) || ':' in name) "http" else "https"
                "$scheme://$text"
            }
            return url?.toHttpUrlOrNull()?.let(::origin) ?: throw invalid("The server address is invalid.")
        }

        private fun httpScheme(text: String): String? = when {
            text.startsWith("ws://", ignoreCase = true) -> "http://" + text.drop(5)
            text.startsWith("wss://", ignoreCase = true) -> "https://" + text.drop(6)
            text.startsWith("http://", ignoreCase = true) -> text
            text.startsWith("https://", ignoreCase = true) -> text
            else -> null
        }

        private fun origin(url: HttpUrl): HttpUrl =
            HttpUrl.Builder().scheme(url.scheme).host(url.host).port(url.port).build()

        private fun parameter(url: HttpUrl, name: String): String? =
            url.queryParameter(name)?.trim()?.takeIf { it.isNotEmpty() }

        private fun fragmentParameter(url: HttpUrl, name: String): String? =
            url.encodedFragment?.let { "http://x/?$it".toHttpUrlOrNull() }?.let { parameter(it, name) }

        private fun invalid(message: String) = T3Exception(T3Exception.Kind.INVALID_INPUT, message)
    }
}
