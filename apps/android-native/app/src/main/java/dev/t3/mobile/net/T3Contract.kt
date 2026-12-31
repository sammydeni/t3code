package dev.t3.mobile.net

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.StateFlow

/**
 * The only file the UI needs. Get one instance from [T3.client] and keep it for the process.
 *
 * Every StateFlow is safe to collect from Compose and always has a value. Suspend functions are
 * main-safe and throw [T3Exception], whose message can be shown as is. Actions are never replayed
 * after a dropped socket: if one fails with [T3Exception.Kind.UNCONFIRMED], check the thread first.
 */
interface T3Client {
    /** Saved servers, without their credentials. */
    val servers: StateFlow<List<T3Server>>
    val activeServerId: StateFlow<String?>
    val connection: StateFlow<T3Connection>

    /** Null until the first shell snapshot. Kept on screen while reconnecting. */
    val shell: StateFlow<T3Shell?>
    /** Provider instances with their models. Offer those with [T3Provider.usable]. */
    val providers: StateFlow<List<T3Provider>>
    /** The thread opened with [openThread]. */
    val thread: StateFlow<T3ThreadDetail?>

    /** Pairs from a scanned QR payload, a `t3code://pair` link or a pairing URL, then connects. */
    suspend fun pair(payload: String): T3Server
    /** Pairs with a server address and the one-time code it shows, then connects. */
    suspend fun pair(host: String, pairingCode: String): T3Server
    suspend fun pairDiscovered(host: String, environmentId: String, code: String): T3Server
    /** Uses an access token that was already issued, without a pairing exchange. */
    suspend fun connectWithToken(host: String, accessToken: String): T3Server

    /** Connects to a saved server; also the way to retry after [T3Connection.Blocked]. */
    fun connect(serverId: String)
    /** Reconnects to the last used server, if any. Call once at startup. */
    fun resume()
    fun disconnect()
    /** Forgets the server and its credential on this device. */
    suspend fun forget(serverId: String)
    /** Call from ON_START / ON_STOP. The socket closes shortly after going to the background. */
    fun setForeground(foreground: Boolean)

    /** Streams this thread into [thread]. Replaces any thread already open. */
    fun openThread(threadId: String)
    fun closeThread()
    /** Loads older timeline rows when [T3ThreadDetail.hasMoreHistory]. */
    suspend fun loadMoreHistory()

    /** Creates a thread and sends its first message. Returns the thread id. */
    suspend fun startThread(request: NewThread): String
    /** Sends to an existing thread, starting or steering a turn as [delivery] says. */
    suspend fun send(
        threadId: String,
        text: String,
        delivery: Delivery = Delivery.AUTO,
        model: ModelChoice? = null,
        attachments: List<T3Attachment> = emptyList(),
    )
    /** Uploads bytes for [send] or [NewThread.attachments]. Images up to 10 MB, files up to 50 MB. */
    suspend fun upload(name: String, mimeType: String, bytes: ByteArray): T3Attachment
    suspend fun stop(threadId: String)
    /** Sends a queued message now. Needed after [stop], which holds the queue. */
    suspend fun startQueued(threadId: String, runId: String)
    suspend fun cancelQueued(threadId: String, runId: String)
    /** Fetches a tool's output when [TimelineItem.Tool.outputOmitted]. Null when there is none. */
    suspend fun loadToolOutput(threadId: String, itemId: String): String?

    suspend fun respondToApproval(
        threadId: String,
        requestId: String,
        decision: ApprovalDecision,
        feedback: String? = null,
    )
    /** [answers] maps question id to its chosen values or typed text. */
    suspend fun answerQuestions(
        threadId: String,
        requestId: String,
        answers: Map<String, List<String>>,
    )
    suspend fun dismissQuestions(threadId: String, requestId: String)

    suspend fun setModel(threadId: String, model: ModelChoice)
    suspend fun setRuntimeMode(threadId: String, mode: RuntimeMode)
    suspend fun setInteractionMode(threadId: String, mode: InteractionMode)

    suspend fun renameThread(threadId: String, title: String)
    suspend fun setPinned(threadId: String, pinned: Boolean)
    suspend fun setSettled(threadId: String, settled: Boolean)
    suspend fun setArchived(threadId: String, archived: Boolean)
    suspend fun markRead(threadId: String)
    suspend fun deleteThread(threadId: String)

    /** Adds an existing folder on the server as a project. Returns the project id. */
    suspend fun addProject(title: String, workspaceRoot: String): String
    /** Creates a new project folder where the server keeps new projects. Returns the project id. */
    suspend fun createProject(name: String): String
}

object T3 {
    @Volatile private var instance: T3Client? = null

    fun client(context: Context): T3Client = instance ?: synchronized(this) {
        instance ?: T3ClientImpl(
            store = KeystoreServerStore(context.applicationContext),
            deviceLabel = Build.MODEL,
        ).also { instance = it }
    }
}

class T3Exception(
    val kind: Kind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Kind {
        /** The link, address or code could not be read. */
        INVALID_INPUT,
        /** The server refused this device. Pair again. */
        AUTH,
        /** The credential lacks the permission this action needs. */
        PERMISSION,
        /** App and server speak different protocol versions. */
        INCOMPATIBLE,
        /** No connection; nothing was sent. */
        OFFLINE,
        /** The connection dropped after sending. The action may have happened. */
        UNCONFIRMED,
        /** The server answered with an error. */
        REJECTED,
    }
}

data class T3Server(
    val id: String,
    val label: String,
    val httpBaseUrl: String,
    /** Epoch millis, or null when unknown. After this, pair again. */
    val expiresAt: Long?,
) {
    /** True for plain HTTP: traffic, credential included, is readable on the network. */
    val insecure: Boolean get() = httpBaseUrl.startsWith("http://")
}

sealed interface T3Connection {
    /** Not connected and not trying. */
    data object Idle : T3Connection
    data class Connecting(val serverId: String) : T3Connection
    data class Connected(val serverId: String) : T3Connection
    /** Retries by itself. */
    data class Reconnecting(val serverId: String, val attempt: Int, val message: String) : T3Connection
    /** Does not retry: needs the user, usually to pair again. */
    data class Blocked(val serverId: String, val kind: T3Exception.Kind, val message: String) : T3Connection
}

data class T3Shell(val projects: List<T3Project>, val threads: List<T3Thread>) {
    fun threadsOf(projectId: String): List<T3Thread> = threads.filter { it.projectId == projectId }
}

data class T3Project(
    val id: String,
    val title: String,
    val workspaceRoot: String,
    val defaultModel: ModelChoice?,
    val pinned: Boolean,
    val archived: Boolean,
    val updatedAt: Long,
)

/** One sidebar row. Lists are ordered pinned first, then by newest user message. */
data class T3Thread(
    val id: String,
    val projectId: String,
    val title: String,
    val status: RunStatus,
    val model: ModelChoice,
    val runtimeMode: RuntimeMode,
    val interactionMode: InteractionMode,
    val branch: String?,
    val worktreePath: String?,
    val preview: String?,
    val lastError: String?,
    /** Set while the agent waits for an approval or an answer. */
    val pendingRequestId: String?,
    val hasProposedPlan: Boolean,
    val unread: Boolean,
    val pinned: Boolean,
    val settled: Boolean,
    /** Set for a subagent's thread; hide these from the main list. */
    val parentThreadId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    /**
     * Provider instance ids of the agents on this thread and its child threads, the selected one
     * first. Earlier ones come from the server's history or from opening the thread here.
     */
    val providerIds: List<String> = listOf(model.instanceId),
) {
    val working: Boolean get() = status.active
    val needsAttention: Boolean get() = pendingRequestId != null
}

enum class RunStatus(internal val wire: String) {
    IDLE("idle"), PREPARING("preparing"), QUEUED("queued"), STARTING("starting"),
    RUNNING("running"), WAITING("waiting"), COMPLETED("completed"), INTERRUPTED("interrupted"),
    FAILED("failed"), CANCELLED("cancelled"), ROLLED_BACK("rolled_back"), UNKNOWN("");

    val active: Boolean get() = this in setOf(PREPARING, QUEUED, STARTING, RUNNING, WAITING)
}

data class T3ThreadDetail(
    val id: String,
    /** False until the first snapshot arrives; the lists are empty until then. */
    val loaded: Boolean,
    /** True while the content may be behind the server. */
    val stale: Boolean,
    val title: String,
    val projectId: String,
    val model: ModelChoice?,
    val runtimeMode: RuntimeMode,
    val interactionMode: InteractionMode,
    val status: RunStatus,
    /** Oldest first. Ids are stable, so use them as LazyColumn keys. */
    val timeline: List<TimelineItem>,
    val approvals: List<PendingApproval>,
    val questions: List<PendingQuestions>,
    val queued: List<QueuedMessage>,
    val hasMoreHistory: Boolean,
    /** Why the thread cannot be shown, such as when it was deleted. */
    val error: String? = null,
    /** What the agent is doing now, in English. Null when idle, stale, waiting or answering. */
    val activityLabel: String? = null,
) {
    val working: Boolean get() = status.active
}

sealed interface TimelineItem {
    val id: String
    val createdAt: Long?

    data class UserMessage(
        override val id: String,
        override val createdAt: Long?,
        val text: String,
        val attachments: List<T3Attachment>,
    ) : TimelineItem

    /** Markdown. Grows in place while [streaming]. */
    data class AssistantMessage(
        override val id: String,
        override val createdAt: Long?,
        val text: String,
        val streaming: Boolean,
    ) : TimelineItem

    data class Reasoning(
        override val id: String,
        override val createdAt: Long?,
        val text: String,
        val streaming: Boolean,
    ) : TimelineItem

    data class Plan(
        override val id: String,
        override val createdAt: Long?,
        val markdown: String,
        val streaming: Boolean,
    ) : TimelineItem

    data class Todo(
        override val id: String,
        override val createdAt: Long?,
        val steps: List<TodoStep>,
    ) : TimelineItem

    /** Commands, file edits, searches, subagents and other tools. */
    data class Tool(
        override val id: String,
        override val createdAt: Long?,
        val kind: ToolKind,
        val title: String,
        /** Command, path, query or prompt. */
        val input: String?,
        val output: String?,
        /** The output exists but was too large to stream; see [T3Client.loadToolOutput]. */
        val outputOmitted: Boolean,
        /** Unified diff for a file change, when the provider sent one. */
        val diff: String?,
        val additions: Int?,
        val deletions: Int?,
        val exitCode: Int?,
        val status: ToolStatus,
        val childThreadId: String?,
    ) : TimelineItem

    data class Notice(
        override val id: String,
        override val createdAt: Long?,
        val level: NoticeLevel,
        val text: String,
    ) : TimelineItem
}

data class TodoStep(val text: String, val status: ToolStatus)
enum class ToolKind { COMMAND, FILE_CHANGE, FILE_SEARCH, WEB_SEARCH, SUBAGENT, OTHER }
enum class ToolStatus { PENDING, RUNNING, DONE, FAILED, CANCELLED }
enum class NoticeLevel { INFO, WARNING, ERROR }

data class PendingApproval(
    val requestId: String,
    /** command, file-read, file-change, mcp-elicitation or permission. */
    val kind: String,
    val title: String?,
    /** The command, path or question to allow. Null only when the agent gave none. */
    val prompt: String?,
    val reason: String?,
    /** What to offer, in order. Never empty. */
    val options: List<ApprovalOption>,
    val supportsFeedback: Boolean,
    /** False when the agent that asked is gone, so an answer has no effect. */
    val answerable: Boolean,
)

data class ApprovalOption(val decision: ApprovalDecision, val label: String, val warning: String? = null)

enum class ApprovalDecision(internal val wire: String) {
    ACCEPT("accept"), ACCEPT_FOR_SESSION("acceptForSession"), ACCEPT_ALWAYS("acceptAlways"),
    DECLINE("decline"), CANCEL("cancel"),
}

data class PendingQuestions(
    val requestId: String,
    val questions: List<Question>,
    val answerable: Boolean,
)

data class Question(
    val id: String,
    val header: String,
    val text: String,
    val options: List<QuestionOption>,
    val multiSelect: Boolean,
    val allowCustomAnswer: Boolean,
    val required: Boolean,
)

/** Send [value], not [label], in the answer. */
data class QuestionOption(val value: String, val label: String, val description: String)

data class QueuedMessage(val runId: String, val text: String)

data class T3Provider(
    /** Goes into [ModelChoice.instanceId]. */
    val instanceId: String,
    val driver: String,
    val name: String,
    val usable: Boolean,
    /** Why it is unavailable, or a warning to show with it. */
    val message: String?,
    val models: List<T3Model>,
    val supportsPlanMode: Boolean,
    /** Empty means every mode. */
    val runtimeModes: List<RuntimeMode>,
)

data class T3Model(
    val slug: String,
    val name: String,
    /** Backend the model runs on, for grouping. */
    val group: String?,
    val isDefault: Boolean,
    val options: List<ModelOption>,
)

/** A model setting such as reasoning effort. Values go into [ModelChoice.options] by [id]. */
sealed interface ModelOption {
    val id: String
    val label: String

    data class Select(
        override val id: String,
        override val label: String,
        val choices: List<Choice>,
        val current: String?,
    ) : ModelOption

    data class Toggle(
        override val id: String,
        override val label: String,
        val current: Boolean,
    ) : ModelOption

    data class Choice(val id: String, val label: String)
}

/** [options] values are String for [ModelOption.Select] and Boolean for [ModelOption.Toggle]. */
data class ModelChoice(
    val instanceId: String,
    val model: String,
    val options: Map<String, Any> = emptyMap(),
)

enum class RuntimeMode(internal val wire: String) {
    SUPERVISED("approval-required"), AUTO_ACCEPT_EDITS("auto-accept-edits"),
    AUTO("auto"), FULL_ACCESS("full-access"),
}

enum class InteractionMode(internal val wire: String) { DEFAULT("default"), PLAN("plan") }

/** What a message does when a turn is already running. */
enum class Delivery {
    /** The server decides. */
    AUTO,
    STEER,
    QUEUE,
    /** Interrupts the running turn and starts over with this message. */
    RESTART,
}

sealed interface Workspace {
    /** The project folder itself. */
    data object ProjectRoot : Workspace
    data class NewWorktree(val baseRef: String, val startFromOrigin: Boolean = false) : Workspace
}

data class NewThread(
    val projectId: String,
    val text: String,
    val model: ModelChoice,
    /** Null lets the server name it from the message. */
    val title: String? = null,
    val runtimeMode: RuntimeMode = RuntimeMode.SUPERVISED,
    val interactionMode: InteractionMode = InteractionMode.DEFAULT,
    val workspace: Workspace = Workspace.ProjectRoot,
    val attachments: List<T3Attachment> = emptyList(),
)

data class T3Attachment(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isImage: Boolean,
)
