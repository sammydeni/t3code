package dev.t3.mobile.net

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class ConnectDiscoveryTest {
    private val prompt =
        """{"verification_uri_complete":"https://accounts.t3.codes/device?user_code=TEST","user_code":"TEST","device_code":"test-device","expires_in":600,"interval":5}"""

    private fun scripted(
        vararg responses: String,
        check: (Int, Request) -> Unit = { _, _ -> },
    ): OkHttpClient {
        var index = 0
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                check(index, request)
                val body = responses[index++]
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (body.contains("\"error\"")) 400 else 200)
                    .message("Test")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()
    }

    @Test
    fun findsOnlyManagedHttpsHostsAfterVerification() = runBlocking {
        val delays = mutableListOf<Long>()
        val client =
            scripted(
                prompt,
                """{"error":"authorization_pending"}""",
                """{"error":"slow_down"}""",
                """{"access_token":"sample"}""",
                """{"environments":[
              {"environmentId":"pc","label":"Atlas","endpoint":{"providerKind":"cloudflare_tunnel","httpBaseUrl":"https://atlas.example.org"}},
              {"environmentId":"other","label":"Other","endpoint":{"providerKind":"manual","httpBaseUrl":"https://test.example.org"}},
              {"environmentId":"unsafe","label":"Unsafe","endpoint":{"providerKind":"cloudflare_tunnel","httpBaseUrl":"http://test.example.org"}}
            ]}""",
            ) { i, request ->
                if (i == 4) {
                    assertEquals("https://relay.t3.codes/v1/environments", request.url.toString())
                    assertEquals("Bearer sample", request.header("Authorization"))
                } else {
                    assertEquals("clerk.t3.codes", request.url.host)
                    assertNull(request.header("Authorization"))
                }
            }
        val hosts =
            ConnectDiscovery(client) { delays.add(it) }.discover { assertEquals("TEST", it.code) }
        assertEquals("pc", hosts.single().id)
        assertEquals(listOf(5000L, 5000L, 10000L), delays)
    }

    @Test
    fun rejectsUntrustedVerificationPage() {
        val client = scripted(prompt.replace("accounts.t3.codes", "example.org"))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { ConnectDiscovery(client) {}.discover { fail() } }
        }
    }

    @Test
    fun denialStopsDiscovery() {
        val client = scripted(prompt, """{"error":"access_denied"}""")
        assertThrows(IllegalStateException::class.java) {
            runBlocking { ConnectDiscovery(client) {}.discover {} }
        }
    }
}
