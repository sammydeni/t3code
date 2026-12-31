package dev.t3.mobile.net

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Subscription limits of every account one server knows, across all projects and threads: its own
 * provider logins and its usage limit sources. Accounts without a readable limit are left out, so
 * an empty list means the server reports none.
 *
 * The values are the server's last reading ([AgentUsage.checkedAt]). [refresh] asks it to read them
 * again first, which is for a refresh the user asked for. Fails with a [T3Exception].
 */
internal suspend fun T3ClientImpl.agentUsage(serverId: String, refresh: Boolean = false): List<AgentUsage> =
    agentUsage({ workspaceSession(serverId) }, refresh)

internal data class AgentUsage(
    val name: String,
    /** Session, then weekly, monthly and other. Never empty. */
    val windows: List<UsageWindow>,
    /** `codex`, `claudeAgent` and so on. Null for an account of an HTTP quota source. */
    val driver: String? = null,
    val email: String? = null,
    val plan: String? = null,
    /** When the server read these numbers, epoch ms. */
    val checkedAt: Long? = null,
)

internal data class UsageWindow(
    val label: String,
    /** 0 to 100, as reported. */
    val usedPercent: Double,
    /** Epoch ms, or null when the provider gave none. It can be in the past on an old reading. */
    val resetsAt: Long?,
    val id: String = "",
    /** `session`, `weekly`, `monthly` or `other`. */
    val kind: String = "other",
)

internal suspend fun agentUsage(session: () -> RpcSession, refresh: Boolean): List<AgentUsage> {
    try {
        if (refresh) refreshLimits(session())
        return readUsage(session())
    } catch (error: RpcException) {
        val denied = error.tag == "EnvironmentAuthorizationError"
        throw T3Exception(
            if (denied) T3Exception.Kind.PERMISSION else T3Exception.Kind.REJECTED, error.message.orEmpty(), error,
        )
    } catch (error: SocketClosedException) {
        throw T3Exception(T3Exception.Kind.OFFLINE, error.message.orEmpty(), error)
    }
}

/** A failed refresh still leaves the last reading to show. */
private suspend fun refreshLimits(session: RpcSession) {
    try {
        session.call("server.refreshProviders", jsonOf("limitsOnly" to true, "fresh" to true), TIMEOUT_MS)
    } catch (error: RpcException) {
    } catch (error: SocketClosedException) {
    }
}

/**
 * The provider logins are in the config snapshot; the usage limit sources follow as their own
 * event. The app's standing config subscription does not ask for sources, so this opens one.
 */
private suspend fun readUsage(session: RpcSession): List<AgentUsage> {
    var config: JSONObject? = null
    var sources: List<JSONObject>? = null
    val input = jsonOf(
        "usageLimitSources" to true,
        "omitKeybindings" to true,
        "workspaceSnapshotsOnDemand" to true,
        "providerCatalogsOnDemand" to true,
    )
    try {
        withTimeout(TIMEOUT_MS) {
            session.stream("subscribeServerConfig", input).first { events ->
                for (event in events) {
                    when (event.str("type")) {
                        "snapshot" -> config = event.obj("config")
                        "usageLimitSourcesUpdated" ->
                            sources = event.obj("payload")?.arr("sources").objects()
                    }
                }
                val snapshot = config ?: return@first false
                // A server without the capability never sends the sources event.
                sources != null ||
                    snapshot.obj("environment")?.obj("capabilities")?.bool("usageLimitSources") != true
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        throw SocketClosedException("The server did not answer in time.")
    } catch (empty: NoSuchElementException) {
        throw T3Exception(T3Exception.Kind.REJECTED, "The server sent something unreadable.")
    }
    return usageAccounts(config?.arr("providers").objects(), sources.orEmpty())
}

private class Report(
    val driver: String,
    val email: String?,
    val workspaceId: String?,
    val limits: JSONObject?,
    val instanceName: String?,
    val fallbackName: String,
    val plan: String?,
    /** Keeps accounts without a known identity apart. */
    val ownKey: String,
) {
    /** Null when nothing tells who signed in. Matches `accountKey` in `packages/shared`. */
    val identity: String? = email?.trim()?.lowercase()?.ifEmpty { null }?.let { "$driver:$it" }
        ?: limits?.str("credentialFingerprint")?.let { "$driver:credential:$it" }
}

/** One row per account, following `collectLimitAccounts` in `packages/shared` for one server. */
internal fun usageAccounts(providers: List<JSONObject>, sources: List<JSONObject>): List<AgentUsage> {
    val enabled = providers.filter { it.bool("enabled") }
    val native = enabled.mapNotNull(::nativeReport)
    val hub = sources.flatMap { source ->
        source.arr("accounts").objects().mapNotNull { hubReport(source.str("id").orEmpty(), it) }
    }

    // One e-mail can sign into several workspaces, each with its own limits.
    val workspaces = (native + hub).filter { it.identity != null && it.workspaceId != null }
        .groupBy({ it.identity }, { it.workspaceId })
        .mapValues { it.value.toSet() }

    fun key(report: Report): String {
        val identity = report.identity ?: return report.ownKey
        if (report.workspaceId != null) return "$identity:${report.workspaceId}"
        val known = workspaces[identity] ?: return identity
        return if (known.size == 1) "$identity:${known.single()}" else report.ownKey
    }

    val listed = enabled.filter { it.bool("installed") && it.str("availability") != "unavailable" }
        .mapNotNull { it.str("instanceId") }.toSet()
    val accounts = (native.filter { it.ownKey in listed } + hub)
        .mapNotNull { report -> windows(report)?.let { report to it } }
        .groupBy { key(it.first) }
        .values.map { rows ->
            val (freshest, windows) = rows.maxBy { it.first.limits?.time("checkedAt") ?: 0 }
            val reports = rows.map { it.first }
            AgentUsage(
                // A name the user gave an instance says more than the provider's own.
                name = reports.firstNotNullOfOrNull { report ->
                    report.instanceName?.takeIf { !it.equals(driverName(report.driver), ignoreCase = true) }
                } ?: reports.firstNotNullOfOrNull { it.instanceName } ?: freshest.fallbackName,
                windows = windows,
                driver = freshest.driver,
                email = reports.firstNotNullOfOrNull { it.email },
                plan = freshest.plan ?: reports.firstNotNullOfOrNull { it.plan },
                checkedAt = freshest.limits?.time("checkedAt"),
            )
        }

    // HTTP quota sources name their own accounts, which belong to no provider login.
    val quotas = sources.flatMap { source ->
        source.arr("quotaAccounts").objects().mapNotNull { account ->
            val windows = account.arr("windows").objects().mapNotNull(::window).sortedByKind()
            if (windows.isEmpty()) return@mapNotNull null
            AgentUsage(
                name = account.str("label") ?: return@mapNotNull null,
                windows = windows,
                checkedAt = source.time("checkedAt"),
            )
        }
    }
    return accounts + quotas
}

private fun nativeReport(provider: JSONObject): Report? {
    val instanceId = provider.str("instanceId") ?: return null
    val driver = provider.str("driver") ?: return null
    val auth = provider.obj("auth")
    return Report(
        driver = driver,
        email = auth?.str("email"),
        workspaceId = auth?.str("workspaceId"),
        limits = provider.obj("usageLimits"),
        instanceName = provider.str("displayName")?.trim()?.ifEmpty { null },
        fallbackName = driverName(driver),
        plan = auth?.str("label"),
        ownKey = instanceId,
    )
}

private fun hubReport(sourceId: String, account: JSONObject): Report? {
    val id = account.str("id") ?: return null
    val driver = account.str("driver") ?: return null
    val email = account.str("email")
    val workspaceId = account.str("workspaceId")
    return Report(
        driver = driver,
        email = email,
        workspaceId = workspaceId,
        limits = account.obj("usageLimits"),
        instanceName = null,
        fallbackName = email ?: id.replace(Regex("\\.json$", RegexOption.IGNORE_CASE), ""),
        plan = account.str("plan"),
        ownKey = "$sourceId:$id:${workspaceId.orEmpty()}",
    )
}

/** Null when there is nothing to show: usage access is missing, the probe failed or no limits. */
private fun windows(report: Report): List<UsageWindow>? {
    val limits = report.limits ?: return null
    if (limits.bool("needsUsageAccess") || limits.obj("unavailable") != null) return null
    var windows = limits.arr("windows").objects().mapNotNull(::window)
    // Seat-based Codex plans spend credits only after their plan windows.
    if (report.driver == "codex" && windows.any { it.id == "primary" || it.id == "secondary" }) {
        windows = windows.filter { it.id != "individual" }
    }
    return windows.sortedByKind().ifEmpty { null }
}

private fun window(json: JSONObject): UsageWindow? {
    val used = (json.opt("usedPercent") as? Number)?.toDouble()?.takeIf { it in 0.0..100.0 }
    return UsageWindow(
        label = json.str("label") ?: return null,
        usedPercent = used ?: return null,
        resetsAt = json.time("resetsAt"),
        id = json.str("id").orEmpty(),
        kind = json.str("kind") ?: "other",
    )
}

private fun List<UsageWindow>.sortedByKind() = sortedBy {
    when (it.kind) {
        "session" -> 0
        "weekly" -> 1
        "monthly" -> 2
        else -> 3
    }
}

// PROVIDER_DISPLAY_NAMES in packages/contracts/src/model.ts.
private fun driverName(driver: String): String = when (driver) {
    "antigravity" -> "Antigravity"
    "codex" -> "Codex"
    "claudeAgent" -> "Claude"
    "cursor" -> "Grok Build"
    "githubCopilot" -> "GitHub Copilot"
    "grok" -> "Grok Build (legacy ACP)"
    "fx" -> "fx"
    "kiro" -> "Kiro"
    "muse" -> "Muse Code"
    "acpRegistry" -> "ACP Registry"
    "pi" -> "Pi"
    "opencode" -> "OpenCode"
    else -> driver
}

private const val TIMEOUT_MS = 60_000L
