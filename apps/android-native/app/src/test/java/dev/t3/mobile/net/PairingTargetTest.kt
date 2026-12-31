package dev.t3.mobile.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class PairingTargetTest {
    private fun read(payload: String) =
        PairingTarget.fromPayload(payload).let { it.baseUrl.toString() to it.credential }

    @Test
    fun readsEveryLinkForm() {
        val direct = "http://192.168.1.5:3773/" to "ABCD2345"
        assertEquals(direct, read("http://192.168.1.5:3773/pair#token=ABCD2345"))
        assertEquals(direct, read(" http://192.168.1.5:3773/?token=ABCD2345 "))
        assertEquals(direct, read("ws://192.168.1.5:3773/#token=ABCD2345"))
        assertEquals(
            direct,
            read("t3code://pair?pairingUrl=http%3A%2F%2F192.168.1.5%3A3773%2Fpair%23token%3DABCD2345"),
        )
        assertEquals(
            direct,
            read("https://app.t3.codes/pair?host=http%3A%2F%2F192.168.1.5%3A3773&label=Desk#token=ABCD2345"),
        )
    }

    @Test
    fun bareIpAddressesUseHttpAndNamesUseHttps() {
        fun base(host: String) = PairingTarget.fromHost(host, "CODE").baseUrl.toString()
        assertEquals("http://100.64.0.2:3773/", base("100.64.0.2:3773"))
        assertEquals("http://[fd00::1]:3773/", base("[fd00::1]:3773"))
        assertEquals("https://desk.tail1234.ts.net/", base("desk.tail1234.ts.net/some/path?x=1"))
        assertEquals("http://desk:3773/", base("http://desk:3773"))
    }

    @Test
    fun refusesWhatIsNotAPairingLink() {
        val inputs = listOf("", "hello", "https://example.com/", "t3code://pair", "ftp://host/#token=A")
        for (input in inputs) {
            val error = assertThrows(input, T3Exception::class.java) { PairingTarget.fromPayload(input) }
            assertEquals(T3Exception.Kind.INVALID_INPUT, error.kind)
        }
    }

    @Test
    fun neverPrintsTheCode() {
        assertFalse(PairingTarget.fromHost("desk", "SECRET").toString().contains("SECRET"))
    }
}
