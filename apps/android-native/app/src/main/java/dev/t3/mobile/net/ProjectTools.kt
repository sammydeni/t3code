package dev.t3.mobile.net

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Archive, pull requests, issues and workflows of one server. Every call checks that [serverId][T3Server.id]
 * is still the connected server and fails with a [T3Exception]:
 * ```
 * val tools = ProjectTools(client as T3ClientImpl, server.id)
 * tools.archivedThreads(projectId); tools.archive(threadId); tools.restore(threadId)
 * var page = tools.pullRequests(projectId)                          // or tools.issues(projectId)
 * if (page.hasMore) tools.pullRequests(projectId, cursors = page.nextCursors)
 * tools.workflows()                                                 // read-only, server-wide
 * ```
 */
internal class ProjectTools(private val session: () -> RpcSession) {
    constructor(client: T3ClientImpl, serverId: String) : this({ client.workspaceSession(serverId) })

    /** Newest archived first, without subagent threads. A null [projectId] lists every project. */
    suspend fun archivedThreads(projectId: String? = null): List<ArchivedThread> =
        read("orchestration.getArchivedShellSnapshot", JSONObject()).let { snapshot ->
            val titles = snapshot.arr("projects").objects().associate { it.str("id") to it.str("title") }
            snapshot.arr("threads").objects().mapNotNull { json ->
                val thread = threadRow(json) ?: return@mapNotNull null
                if (thread.parentThreadId != null || (projectId != null && thread.projectId != projectId)) null
                else ArchivedThread(thread, titles[thread.projectId], json.time("archivedAt") ?: thread.updatedAt)
            }.sortedByDescending { it.archivedAt }
        }

    suspend fun archive(threadId: String) = setArchived("thread.archive", threadId)

    suspend fun restore(threadId: String) = setArchived("thread.unarchive", threadId)

    /**
     * Newest update first. Pass [ToolPage.nextCursors] with the same filters for the next page, then
     * sort again after appending: a page can hold rows newer than ones already shown.
     */
    suspend fun pullRequests(
        projectId: String,
        state: PullRequestFilter = PullRequestFilter.OPEN,
        query: String? = null,
        cursors: Map<String, String> = emptyMap(),
    ): ToolPage<ProjectPullRequest> =
        page("pullRequests.list", projectId, state.wire, query, cursors, ::pullRequest) { it.updatedAt }

    /** Pages like [pullRequests]. A project can list issues of several trackers, not only GitHub. */
    suspend fun issues(
        projectId: String,
        state: IssueFilter = IssueFilter.OPEN,
        query: String? = null,
        cursors: Map<String, String> = emptyMap(),
    ): ToolPage<ProjectIssue> =
        page("issues.list", projectId, state.wire, query, cursors, ::issue) { it.updatedAt }

    /**
     * The workflows registered on the server. They belong to no project, and the server has no
     * method that starts one, so there is nothing to run from here.
     */
    suspend fun workflows(): List<WorkflowInfo> = guarded(T3Exception.Kind.OFFLINE) {
        val update = try {
            withTimeout(TIMEOUT_MS) {
                session().stream("workflows.subscribe", JSONObject()).first { it.isNotEmpty() }.first()
            }
        } catch (timeout: TimeoutCancellationException) {
            throw SocketClosedException("The server did not answer in time.")
        } catch (empty: NoSuchElementException) {
            throw unreadable()
        }
        (update.arr("workflows") ?: throw unreadable()).objects().mapNotNull {
            WorkflowInfo(it.str("name") ?: return@mapNotNull null, it.int("version") ?: 0, it.arr("triggers").strings())
        }
    }

    private suspend fun setArchived(type: String, threadId: String) {
        val command = jsonOf(
            "type" to type,
            "commandId" to java.util.UUID.randomUUID().toString(),
            "threadId" to threadId,
        )
        guarded(T3Exception.Kind.UNCONFIRMED) { session().call("orchestration.dispatchCommand", command) }
    }

    private suspend fun <T> page(
        tag: String,
        projectId: String,
        state: String,
        query: String?,
        cursors: Map<String, String>,
        parse: (JSONObject) -> T?,
        updatedAt: (T) -> Long,
    ): ToolPage<T> {
        val input = jsonOf(
            "projectId" to projectId,
            "state" to state,
            "limit" to PAGE_SIZE,
            "query" to query?.trim()?.take(200)?.trim()?.ifEmpty { null },
            "cursors" to cursors.takeIf { it.isNotEmpty() }?.let { JSONObject(it) },
        )
        val result = read(tag, input)
        val next = result.obj("nextCursors")
        return ToolPage(
            entries = (result.arr("entries") ?: throw unreadable()).objects().mapNotNull(parse)
                .sortedByDescending(updatedAt),
            errors = result.arr("errors").objects().mapNotNull { it.str("message") },
            nextCursors = next?.keys()?.asSequence()?.mapNotNull { key -> next.str(key)?.let { key to it } }
                ?.toMap().orEmpty(),
        )
    }

    private suspend fun read(tag: String, input: JSONObject): JSONObject = guarded(T3Exception.Kind.OFFLINE) {
        session().call(tag, input, TIMEOUT_MS) as? JSONObject ?: throw unreadable()
    }

    private suspend fun <T> guarded(dropped: T3Exception.Kind, block: suspend () -> T): T = try {
        block()
    } catch (error: RpcException) {
        val denied = error.tag == "EnvironmentAuthorizationError"
        throw T3Exception(
            if (denied) T3Exception.Kind.PERMISSION else T3Exception.Kind.REJECTED, error.message.orEmpty(), error,
        )
    } catch (error: SocketClosedException) {
        val message = if (dropped == T3Exception.Kind.UNCONFIRMED) {
            "The connection dropped. Check the thread before trying again."
        } else error.message.orEmpty()
        throw T3Exception(dropped, message, error)
    }

    private fun unreadable() =
        T3Exception(T3Exception.Kind.REJECTED, "The server sent something unreadable.")

    private companion object {
        const val PAGE_SIZE = 50
        const val TIMEOUT_MS = 60_000L
    }
}

internal data class ArchivedThread(val thread: T3Thread, val projectTitle: String?, val archivedAt: Long)

internal enum class PullRequestFilter(val wire: String) {
    OPEN("open"), CLOSED("closed"), MERGED("merged"), ALL("all")
}

internal enum class IssueFilter(val wire: String) { OPEN("open"), CLOSED("closed"), ALL("all") }

/** [errors] says what could not be read; it can come with entries from other repositories. */
internal data class ToolPage<T>(
    val entries: List<T>,
    val errors: List<String>,
    val nextCursors: Map<String, String>,
) {
    val hasMore: Boolean get() = nextCursors.isNotEmpty()
}

internal data class ProjectPullRequest(
    /** `github`, `gitlab` and so on. */
    val provider: String,
    val repository: String,
    val number: Int,
    val title: String,
    /** Null unless it is a web address, so it is safe to open. */
    val url: String?,
    val author: String?,
    val headBranch: String,
    val baseBranch: String,
    /** `open`, `closed` or `merged`. */
    val state: String,
    val draft: Boolean,
    /** `approved`, `changes-requested` or `review-required`. */
    val review: String?,
    /** `passing`, `failing` or `pending`. */
    val checks: String?,
    val labels: List<String>,
    val updatedAt: Long,
)

internal data class ProjectIssue(
    /** `github`, `linear` and so on. */
    val tracker: String,
    val scope: String,
    val key: String,
    /** The key as people write it, such as `#123`. */
    val displayKey: String,
    val title: String,
    /** Null unless it is a web address, so it is safe to open. */
    val url: String?,
    val author: String?,
    val open: Boolean,
    /** The tracker's own name for the state. */
    val stateName: String,
    val assignees: List<String>,
    val labels: List<String>,
    val commentCount: Int,
    val updatedAt: Long,
)

/** [triggers] is in words, such as "every 1h"; empty when only started by hand on the server. */
internal data class WorkflowInfo(val name: String, val version: Int, val triggers: List<String>)

private fun pullRequest(json: JSONObject): ProjectPullRequest? {
    return ProjectPullRequest(
        provider = json.str("provider").orEmpty(),
        repository = json.str("repository") ?: return null,
        number = json.int("number") ?: return null,
        title = json.str("title").orEmpty(),
        url = json.webUrl(),
        author = json.obj("author")?.str("login"),
        headBranch = json.str("headBranch").orEmpty(),
        baseBranch = json.str("baseBranch").orEmpty(),
        state = json.str("state").orEmpty(),
        draft = json.bool("isDraft"),
        review = json.str("reviewDecision"),
        checks = json.str("checksState"),
        labels = json.arr("labels").objects().mapNotNull { it.str("name") },
        updatedAt = json.time("updatedAt") ?: 0,
    )
}

private fun issue(json: JSONObject): ProjectIssue? {
    val key = json.str("key") ?: return null
    val state = json.obj("state")
    return ProjectIssue(
        tracker = json.str("tracker").orEmpty(),
        scope = json.str("scope") ?: return null,
        key = key,
        displayKey = json.str("displayKey") ?: key,
        title = json.str("title").orEmpty(),
        url = json.webUrl(),
        author = json.obj("author")?.str("login"),
        open = state?.str("category") == "open",
        stateName = state?.str("name").orEmpty(),
        assignees = json.arr("assignees").objects().mapNotNull { it.str("login") },
        labels = json.arr("labels").objects().mapNotNull { it.str("name") },
        commentCount = json.int("commentCount") ?: 0,
        updatedAt = json.time("updatedAt") ?: 0,
    )
}

private fun JSONObject.webUrl(): String? =
    str("url")?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
