package dev.t3.mobile.net

import java.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentUsageTest {
    private val sent = mutableListOf<JSONObject>()
    private val session = RpcSession { sent.add(JSONObject(it)) }

    private fun read(vararg events: String): List<AgentUsage> = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { agentUsage({ session }, refresh = false) }
        events.forEach { session.onText("""{"_tag":"Chunk","requestId":"0","values":[$it]}""") }
        result.await()
    }

    private fun snapshot(providers: String) = """{"version":1,"type":"snapshot","config":{
        "environment":{"capabilities":{"usageLimitSources":true}},"providers":[$providers]}}"""

    private fun sources(value: String) =
        """{"version":1,"type":"usageLimitSourcesUpdated","payload":{"sources":[$value]}}"""

    private fun provider(id: String, driver: String, limits: String, extra: String = "") =
        """{"instanceId":"$id","driver":"$driver","enabled":true,"installed":true,
           "auth":{"status":"authenticated","email":"a@example.com","label":"Pro"},$extra"usageLimits":$limits}"""

    private fun limits(checkedAt: String, windows: String) = """{"checkedAt":"$checkedAt","windows":[$windows]}"""

    private fun window(id: String, kind: String, used: String, extra: String = "") =
        """{"id":"$id","kind":"$kind","label":"$id","usedPercent":$used$extra}"""

    @Test
    fun readsAProvidersReportedWindowsSessionFirst() {
        val windows = window("seven_day", "weekly", "40.5") + "," +
            window("five_hour", "session", "12", ""","resetsAt":"2026-01-01T05:00:00.000Z"""")
        val accounts = read(
            snapshot(provider("claudeAgent", "claudeAgent", limits("2026-01-01T00:00:00.000Z", windows))),
            sources(""),
        )
        val account = accounts.single()
        assertEquals("Claude" to "Pro", account.name to account.plan)
        assertEquals(listOf("five_hour", "seven_day"), account.windows.map { it.label })
        assertEquals(listOf(12.0, 40.5), account.windows.map { it.usedPercent })
        assertEquals(Instant.parse("2026-01-01T05:00:00Z").toEpochMilli(), account.windows[0].resetsAt)
        assertNull(account.windows[1].resetsAt)
        assertEquals("subscribeServerConfig", sent.first().getString("tag"))
    }

    @Test
    fun aSharedAccountShowsOnceWithItsFreshestReading() {
        val old = limits("2026-01-01T00:00:00.000Z", window("primary", "session", "10"))
        val new = limits("2026-01-02T00:00:00.000Z", window("primary", "session", "70"))
        val hub = """{"id":"hub","kind":"cliproxy","label":"Hub","checkedAt":"2026-01-02T00:00:00.000Z",
            "accounts":[{"id":"a.json","driver":"codex","email":"A@example.com","usageLimits":$new}]}"""
        val accounts = read(snapshot(provider("codex", "codex", old, """"displayName":"Work",""")), sources(hub))
        assertEquals("Work", accounts.single().name)
        assertEquals(70.0, accounts.single().windows.single().usedPercent, 0.0)
    }

    @Test
    fun unreadableAccountsAreLeftOutRatherThanShownAsZero() {
        val failed = """{"checkedAt":"2026-01-01T00:00:00.000Z","windows":[],"needsUsageAccess":true}"""
        val quota = """{"id":"q","kind":"http","label":"Quota","checkedAt":"2026-01-01T00:00:00.000Z",
            "accounts":[],"quotaAccounts":[{"id":"x","label":"Team","windows":[${window("m", "monthly", "5")}]},
            {"id":"y","label":"Empty","windows":[]}]}"""
        val accounts = read(snapshot(provider("claudeAgent", "claudeAgent", failed)), sources(quota))
        assertEquals(listOf("Team"), accounts.map { it.name })
        assertNull(accounts.single().driver)
    }
}
