package dev.t3.mobile.net

import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Supervises one connection and folds its streams into the public flows. All mutable state is
 * touched only on [dispatcher], which runs one coroutine at a time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class T3ClientImpl(
    private val store: ServerStore,
    private val deviceLabel: String,
    okHttp: OkHttpClient = OkHttpClient(),
    private val backgroundGraceMs: Long = 30_000,
) : T3Client {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val httpClient = okHttp.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
    // The session has its own liveness check, and an idle socket is normal.
    private val socketClient = okHttp.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private val http = EnvironmentHttp(httpClient)

    private class Live(val rpc: RpcSession, val saved: SavedServer, val config: CompletableDeferred<JSONObject>) {
        val base: HttpUrl = EnvironmentHttp.parseBase(saved.server.httpBaseUrl)
        val token: String get() = saved.token.orEmpty()
    }

    private var saved: List<SavedServer> = emptyList()
    private val live = MutableStateFlow<Live?>(null)
    internal fun workspaceSession(server: String?): RpcSession =
        live.value?.takeIf { it.saved.server.id == server }?.rpc
            ?: throw T3Exception(T3Exception.Kind.OFFLINE, "Not connected to the server.")

    internal suspend fun downloadAsset(server:String,url:String,out:java.io.OutputStream,size:Long){
        val current=live.value?.takeIf{it.saved.server.id==server}?:throw T3Exception(T3Exception.Kind.OFFLINE,"Disconnected")
        http.download(current.base,url,out,size)
    }

    internal suspend fun workspaceCapability(server: String, name: String): Boolean {
        val current = live.value?.takeIf { it.saved.server.id == server }
        val config = current?.let { withTimeoutOrNull(5_000) { it.config.await() } }
            ?: throw T3Exception(T3Exception.Kind.OFFLINE, "Not connected to the server.")
        return config.obj("environment")?.obj("capabilities")?.bool(name) == true
    }

    private val foreground = MutableStateFlow(true)
    /** False once the app has been in the background longer than the grace period. */
    private val awake = MutableStateFlow(true)
    private var supervisor: Job? = null
    private var pendingRelease: ThreadState? = null

    private val shellState = ShellState()
    private val providerState = ProviderState()
    private val openThread = MutableStateFlow<ThreadState?>(null)

    override val servers = MutableStateFlow<List<T3Server>>(emptyList())
    override val activeServerId = MutableStateFlow<String?>(null)
    override val connection = MutableStateFlow<T3Connection>(T3Connection.Idle)
    override val shell = MutableStateFlow<T3Shell?>(null)
    override val providers = MutableStateFlow<List<T3Provider>>(emptyList())
    override val thread = MutableStateFlow<T3ThreadDetail?>(null)

    private val storeLoaded: Job = scope.launch {
        saved = withContext(Dispatchers.IO) { store.load() }
        servers.value = saved.map { it.server }
    }

    init {
        scope.launch {
            foreground.collectLatest { visible ->
                if (!visible) delay(backgroundGraceMs)
                awake.value = visible
            }
        }
    }

    // Pairing and connection

    override suspend fun pair(payload: String): T3Server = pair { PairingTarget.fromPayload(payload) }

    override suspend fun pair(host: String, pairingCode: String): T3Server =
        pair { PairingTarget.fromHost(host, pairingCode) }

    override suspend fun pairDiscovered(host: String, environmentId: String, code: String): T3Server = action {
        val base = PairingTarget.parseHost(host)
        if (!base.isHttps) throw T3Exception(T3Exception.Kind.INVALID_INPUT, "HTTPS required.")
        val credential = if (code.contains("://")) PairingTarget.fromPayload(code).credential else code.trim()
        register(base, environmentId) { http.exchangePairingCode(base, credential, deviceLabel) }
    }

    private suspend fun pair(target: () -> PairingTarget): T3Server = action {
        val (base, code) = target()
        register(base) { http.exchangePairingCode(base, code, deviceLabel) }
    }

    override suspend fun connectWithToken(host: String, accessToken: String): T3Server = action {
        val token = accessToken.trim()
        if (token.isEmpty() || token.any { it.code !in 0x21..0x7e }) {
            throw T3Exception(T3Exception.Kind.INVALID_INPUT, "Enter a valid access token.")
        }
        val base = PairingTarget.parseHost(host)
        register(base) { http.session(base, token) }
    }

    private suspend fun register(base: HttpUrl, expectedId: String? = null, authorize: suspend () -> AccessToken): T3Server {
        // Checked before a one-time code is spent on a server this app cannot use.
        val descriptor = http.descriptor(base).also { it.requireCompatible() }
        if (expectedId != null && descriptor.environmentId != expectedId) {
            throw T3Exception(T3Exception.Kind.AUTH, "This address no longer belongs to the selected computer.")
        }
        val access = authorize()
        // The address is part of the id: an environment id is public, so another host claiming it
        // must not replace the saved server.
        val server = T3Server(
            id = "${descriptor.environmentId}@$base",
            label = descriptor.label,
            httpBaseUrl = base.toString(),
            expiresAt = access.expiresAt,
        )
        val entry = SavedServer(server, descriptor.environmentId, access.token)
        persist(saved.filter { it.server.id != server.id } + entry)
        start(server.id)
        return server
    }

    private suspend fun persist(next: List<SavedServer>) {
        withContext(Dispatchers.IO) { store.save(next) }
        saved = next
        servers.value = next.map { it.server }
    }

    override fun connect(serverId: String) = launchAction { start(serverId) }

    override fun resume() = launchAction {
        if (supervisor?.isActive == true) return@launchAction
        val last = withContext(Dispatchers.IO) { store.activeId } ?: return@launchAction
        if (saved.any { it.server.id == last }) start(last)
    }

    override fun disconnect() = launchAction { halt(clear = true) }

    override suspend fun forget(serverId: String): Unit = action {
        if (activeServerId.value == serverId) halt(clear = true)
        persist(saved.filter { it.server.id != serverId })
    }

    override fun setForeground(foreground: Boolean) {
        this.foreground.value = foreground
    }

    private suspend fun start(serverId: String) {
        val entry = saved.firstOrNull { it.server.id == serverId } ?: return
        halt(clear = activeServerId.value != serverId)
        activeServerId.value = serverId
        connection.value = T3Connection.Connecting(serverId)
        store.activeId = serverId
        supervisor = scope.launch { supervise(entry) }
    }

    private suspend fun halt(clear: Boolean) {
        supervisor?.cancelAndJoin()
        supervisor = null
        connection.value = T3Connection.Idle
        if (!clear) return
        store.activeId = null
        activeServerId.value = null
        shellState.clear()
        providerState.clear()
        providers.value = emptyList()
        shell.value = null
        openThread.value = null
        thread.value = null
    }

    private suspend fun supervise(entry: SavedServer) {
        val id = entry.server.id
        var attempt = 0
        while (true) {
            if (!awake.value) {
                connection.value = T3Connection.Reconnecting(id, 0, "Paused in the background.")
                awake.first { it }
            }
            var connected = false
            val failure: Exception = try {
                session(entry) {
                    connected = true
                    connection.value = T3Connection.Connected(id)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                error
            }
            if (!awake.value) continue
            blocked(failure)?.let {
                connection.value = T3Connection.Blocked(id, it.kind, it.message.orEmpty())
                return
            }
            attempt = if (connected) 1 else attempt + 1
            connection.value = T3Connection.Reconnecting(id, attempt, failure.message ?: "Lost the connection.")
            val backoff = (500L shl attempt.coerceAtMost(5)) + Random.nextLong(500)
            // Coming back to the app is a good moment to try again at once.
            withTimeoutOrNull(backoff) {
                if (foreground.value) foreground.first { !it }
                foreground.first { it }
            }
        }
    }

    /** Failures that trying again cannot fix. */
    private fun blocked(failure: Exception): T3Exception? = when (failure) {
        is SocketClosedException -> when (failure.status) {
            401 -> T3Exception(T3Exception.Kind.AUTH, EnvironmentHttp.authMessage(failure.body))
            403 -> T3Exception(T3Exception.Kind.PERMISSION, "This device may not connect to the server.")
            426 -> T3Exception(
                T3Exception.Kind.INCOMPATIBLE, "This app and the server use different versions of T3 Code.",
            )
            else -> null
        }
        is T3Exception -> failure.takeIf {
            it.kind in setOf(
                T3Exception.Kind.AUTH, T3Exception.Kind.PERMISSION,
                T3Exception.Kind.INCOMPATIBLE, T3Exception.Kind.INVALID_INPUT,
            )
        }
        else -> null
    }

    /** Runs one socket to its end and returns why it ended. */
    private suspend fun session(entry: SavedServer, onConnected: () -> Unit): Exception {
        val base = EnvironmentHttp.parseBase(entry.server.httpBaseUrl)
        val token = entry.token
            ?: throw T3Exception(T3Exception.Kind.AUTH, "This device's access was lost. Pair it again.")
        // The address may have been reused, so check who answers before showing it the credential.
        val descriptor = http.descriptor(base)
        if (descriptor.environmentId != entry.environmentId) {
            throw T3Exception(
                T3Exception.Kind.AUTH, "A different T3 Code server now answers at this address. Pair again.",
            )
        }
        descriptor.requireCompatible()
        val url = base.newBuilder().encodedPath("/ws")
            .addQueryParameter("orchestrationProtocol", EnvironmentDescriptor.PROTOCOL_VERSION.toString())
            .addQueryParameter("frameParts", "1")
            .build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        val (rpc, socket) = RpcSession.connect(socketClient, request)
        val current = Live(rpc, entry, CompletableDeferred())
        try {
            return coroutineScope {
                val end = CompletableDeferred<Exception>()
                live.value = current
                onConnected()
                val work = launch {
                    launch { end.complete(rpc.awaitClose()) }
                    launch {
                        rpc.awaitSilence()
                        end.complete(SocketClosedException("The server stopped responding."))
                    }
                    launch {
                        awake.first { !it }
                        end.complete(SocketClosedException("Paused in the background."))
                    }
                    launch { keep(end) { configStream(current) } }
                    launch { keep(end) { shellStream(current) } }
                    launch { openThread.collectLatest { open -> if (open != null) threadStream(rpc, open) } }
                }
                end.await().also { work.cancelAndJoin() }
            }
        } finally {
            live.value = null
            openThread.value?.takeIf { it.loaded }?.let { publish(it, stale = true) }
            rpc.close(SocketClosedException("The connection closed."))
            socket.close(1000, null)
        }
    }

    /** Subscribes again when a stream ends on its own; a refusal ends the session instead. */
    private suspend fun keep(end: CompletableDeferred<Exception>, stream: suspend () -> Unit) {
        var wait = 1_000L
        while (true) {
            try {
                stream()
                wait = 1_000L
            } catch (error: RpcException) {
                if (error.tag == AUTHORIZATION_ERROR) {
                    end.complete(T3Exception(T3Exception.Kind.PERMISSION, error.message.orEmpty()))
                    return
                }
            } catch (error: SocketClosedException) {
                return
            } catch (error: T3Exception) {
                return
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(30_000)
        }
    }

    private suspend fun configStream(current: Live) {
        val input = jsonOf(
            "omitKeybindings" to true,
            "workspaceSnapshotsOnDemand" to true,
            "providerCatalogsOnDemand" to true,
            "providerStatusDeltas" to true,
            "discoveryDeltas" to true,
            "checkStampDeltas" to true,
        )
        current.rpc.stream("subscribeServerConfig", input).collect { events ->
            var changed = false
            for (event in events) {
                event.obj("config")?.let { current.config.complete(it) }
                changed = providerState.apply(event) || changed
            }
            if (changed) providers.value = providerState.view()
        }
    }

    private suspend fun shellStream(current: Live) {
        // Only servers that advertise families can serve the rows this leaves out.
        val config = withTimeoutOrNull(10_000) { current.config.await() }
        val input = jsonOf(
            "acceptShellDeltas" to true,
            "requestCompletionMarker" to true,
            "omitIdleSubagents" to true.takeIf { config?.bool("shellThreadFamilies") == true },
            "afterSequence" to shellState.sequence,
            "eventLogId" to shellState.eventLogId,
        )
        try {
            current.rpc.stream("orchestration.subscribeShell", input).collect { items ->
                for (item in items) if (!shellState.apply(item)) throw Resync()
                if (shellState.sequence != null) shell.value = shellState.view()
            }
        } catch (error: Resync) {
            shellState.invalidate()
        }
    }

    private suspend fun threadStream(rpc: RpcSession, state: ThreadState) {
        var wait = 1_000L
        while (true) {
            val input = jsonOf(
                "threadId" to state.threadId,
                "acceptBoundedSnapshot" to true,
                "acceptPrunedOffWindowMessages" to true,
                "acceptCompactTurnItems" to true,
                "acceptTextDeltas" to true,
                // Without the marker, an idle thread would stay marked stale after a resume.
                "requestCompletionMarker" to true,
                "afterSequence" to state.sequence,
                "eventLogId" to state.eventLogId,
            )
            try {
                rpc.stream("orchestration.subscribeThread", input).collect { items ->
                    for (item in items) if (!state.apply(item)) throw Resync()
                    wait = 1_000L
                    publish(state, stale = false)
                }
            } catch (error: Resync) {
                state.invalidate()
            } catch (error: RpcException) {
                publish(state, stale = true, error = error.message)
            } catch (error: SocketClosedException) {
                return
            } catch (error: T3Exception) {
                return
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(30_000)
        }
    }

    private class Resync : Exception()

    private fun publish(state: ThreadState, stale: Boolean, error: String? = null) {
        if (openThread.value !== state) return
        thread.value = state.view(stale, error)
        if (shellState.observe(state.threadId, state.providerIds()) && shell.value != null) {
            shell.value = shellState.view()
        }
        if (!state.holdsApprovals || pendingRelease === state) return
        pendingRelease = state
        scope.launch {
            delay(1_000)
            if (pendingRelease !== state) return@launch
            pendingRelease = null
            if (openThread.value !== state) return@launch
            state.releaseApprovals()
            thread.value = thread.value?.let { state.view(it.stale, it.error) }
        }
    }

    // Threads

    override fun openThread(threadId: String) = launchAction {
        if (openThread.value?.threadId == threadId) return@launchAction
        val state = ThreadState(threadId)
        thread.value = state.view(stale = true, error = null)
        openThread.value = state
    }

    override fun closeThread() = launchAction {
        openThread.value = null
        thread.value = null
    }

    override suspend fun loadMoreHistory(): Unit = action {
        val state = openThread.value ?: return@action
        val cursor = state.historyCursor ?: return@action
        val current = requireLive()
        val page = http.historyPage(current.base, current.token, state.threadId, cursor)
        state.prependHistory(cursor, page)
        publish(state, stale = live.value == null)
    }

    override suspend fun startThread(request: NewThread): String = action {
        val threadId = newId()
        val workspace = when (val chosen = request.workspace) {
            Workspace.ProjectRoot -> jsonOf("type" to "root")
            is Workspace.NewWorktree -> jsonOf(
                "type" to "worktree",
                "baseRef" to chosen.baseRef,
                "startFromOrigin" to true.takeIf { chosen.startFromOrigin },
            )
        }
        val input = jsonOf(
            "commandId" to newId(),
            "creationSource" to "mobile",
            "threadId" to threadId,
            "projectId" to request.projectId,
            "title" to (request.title?.trim()?.ifEmpty { null } ?: titleSeed(request)),
            "generateTitle" to request.title.isNullOrBlank(),
            "modelSelection" to request.model.toJson(),
            "runtimeMode" to request.runtimeMode.wire,
            "interactionMode" to request.interactionMode.wire,
            "workspaceStrategy" to workspace,
            "initialMessage" to jsonOf(
                "messageId" to newId(),
                "text" to request.text,
                "attachments" to request.attachments.toJson(),
            ),
        )
        // The server creates a worktree before it answers.
        val result = call("orchestration.launchThread", input, timeoutMs = 300_000) as? JSONObject
        result?.str("threadId") ?: threadId
    }

    private fun titleSeed(request: NewThread): String {
        val line = request.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        return line?.take(60)?.trim() ?: request.attachments.firstOrNull()?.name ?: "New thread"
    }

    override suspend fun send(
        threadId: String,
        text: String,
        delivery: Delivery,
        model: ModelChoice?,
        attachments: List<T3Attachment>,
    ): Unit = action {
        if (text.isBlank() && attachments.isEmpty()) {
            throw T3Exception(T3Exception.Kind.INVALID_INPUT, "Write a message first.")
        }
        dispatch(
            "message.dispatch", threadId,
            "createdBy" to "user",
            "creationSource" to "mobile",
            "messageId" to newId(),
            "text" to text,
            "attachments" to attachments.toJson(),
            "modelSelection" to model?.toJson(),
            "deliveryIntent" to when (delivery) {
                Delivery.AUTO -> "auto"
                Delivery.STEER -> "steer"
                Delivery.RESTART -> "restart"
                Delivery.QUEUE -> null
            },
            "dispatchMode" to jsonOf(
                "type" to if (delivery == Delivery.QUEUE) "queue_after_active" else "start_immediately",
            ),
        )
    }

    override suspend fun upload(name: String, mimeType: String, bytes: ByteArray): T3Attachment = action {
        val isImage = mimeType.lowercase() in IMAGE_TYPES && bytes.size <= MAX_IMAGE_BYTES
        if (bytes.isEmpty()) throw T3Exception(T3Exception.Kind.INVALID_INPUT, "This file is empty.")
        if (bytes.size > MAX_FILE_BYTES) {
            throw T3Exception(T3Exception.Kind.INVALID_INPUT, "Files can be up to 50 MB.")
        }
        val current = requireLive()
        val type = if (isImage) mimeType.lowercase() else mimeType.ifBlank { "application/octet-stream" }
        val fileName = name.trim().take(255).ifEmpty { "Attachment" }
        val result = call(
            "attachments.createUploadUrl",
            jsonOf(
                "type" to if (isImage) "image" else "file",
                "name" to fileName,
                "mimeType" to type,
                "sizeBytes" to bytes.size,
            ),
        ) as? JSONObject
        val id = result?.str("attachmentId")
        val url = result?.str("relativeUrl")
        if (id == null || url == null) throw T3Exception(T3Exception.Kind.REJECTED, "The server refused the upload.")
        http.upload(current.base, url, bytes)
        T3Attachment(id, fileName, type, bytes.size.toLong(), isImage)
    }

    override suspend fun stop(threadId: String): Unit = action {
        val current = requireLive()
        val config = withTimeoutOrNull(5_000) { current.config.await() }
        if (config?.obj("environment")?.obj("capabilities")?.bool("threadStop") == true) {
            dispatch("thread.stop", threadId)
            return@action
        }
        val runId = openThread.value?.takeIf { it.threadId == threadId }?.activeRunId()
            ?: shellState.thread(threadId)?.str("activeRunId") ?: return@action
        dispatch("run.interrupt", threadId, "runId" to runId, "holdQueue" to true)
    }

    override suspend fun startQueued(threadId: String, runId: String): Unit =
        action { dispatch("queued-run.start", threadId, "runId" to runId) }

    override suspend fun cancelQueued(threadId: String, runId: String): Unit =
        action { dispatch("queued-run.cancel", threadId, "runId" to runId) }

    override suspend fun loadToolOutput(threadId: String, itemId: String): String? = action {
        // Rows a fork inherited are keyed "sourceThread:item"; see ThreadState.rowKey.
        val source = openThread.value?.sourceOf(itemId)
        val input = jsonOf("threadId" to (source?.first ?: threadId), "itemId" to (source?.second ?: itemId))
        val item = (call("orchestration.getTurnItem", input) as? JSONObject)?.obj("item") ?: return@action null
        (timelineItem(itemId, item) as? TimelineItem.Tool)?.output
    }

    override suspend fun respondToApproval(
        threadId: String,
        requestId: String,
        decision: ApprovalDecision,
        feedback: String?,
    ): Unit = action {
        dispatch(
            "runtime-request.respond", threadId,
            "requestId" to requestId,
            "decision" to decision.wire,
            "feedback" to feedback?.trim()?.ifEmpty { null },
        )
    }

    override suspend fun answerQuestions(
        threadId: String,
        requestId: String,
        answers: Map<String, List<String>>,
    ): Unit = action {
        val questions = openThread.value?.takeIf { it.threadId == threadId }?.questionsOf(requestId).orEmpty()
        dispatch(
            "runtime-request.respond", threadId,
            "requestId" to requestId,
            "answers" to answersJson(questions, answers),
        )
    }

    override suspend fun dismissQuestions(threadId: String, requestId: String): Unit =
        action { dispatch("thread.user-input.dismiss", threadId, "requestId" to requestId) }

    override suspend fun setModel(threadId: String, model: ModelChoice): Unit =
        action { dispatch("thread.model-selection.set", threadId, "modelSelection" to model.toJson()) }

    override suspend fun setRuntimeMode(threadId: String, mode: RuntimeMode): Unit =
        action { dispatch("thread.runtime-mode.set", threadId, "runtimeMode" to mode.wire) }

    override suspend fun setInteractionMode(threadId: String, mode: InteractionMode): Unit =
        action { dispatch("thread.interaction-mode.set", threadId, "interactionMode" to mode.wire) }

    override suspend fun renameThread(threadId: String, title: String): Unit = action {
        val name = title.trim().ifEmpty { throw T3Exception(T3Exception.Kind.INVALID_INPUT, "Enter a name.") }
        dispatch("thread.metadata.update", threadId, "title" to name)
    }

    override suspend fun setPinned(threadId: String, pinned: Boolean): Unit =
        action { dispatch(if (pinned) "thread.pin" else "thread.unpin", threadId) }

    override suspend fun setSettled(threadId: String, settled: Boolean): Unit = action {
        if (settled) dispatch("thread.settle", threadId)
        else dispatch("thread.unsettle", threadId, "reason" to "user")
    }

    override suspend fun setArchived(threadId: String, archived: Boolean): Unit =
        action { dispatch(if (archived) "thread.archive" else "thread.unarchive", threadId) }

    override suspend fun markRead(threadId: String): Unit = action {
        // Completion times come from the server's clock, which can be ahead of the phone's.
        val completedAt = shellState.thread(threadId)?.time("latestRunCompletedAt") ?: 0
        val visitedAt = Instant.ofEpochMilli(maxOf(System.currentTimeMillis(), completedAt))
        dispatch("thread.visit", threadId, "visitedAt" to visitedAt.toString(), "opened" to true)
    }

    override suspend fun deleteThread(threadId: String): Unit =
        action { dispatch("thread.delete", threadId) }

    override suspend fun addProject(title: String, workspaceRoot: String): String = action {
        val projectId = newId()
        val input = jsonOf(
            "type" to "project.create",
            "commandId" to newId(),
            "projectId" to projectId,
            "title" to title.trim(),
            "workspaceRoot" to workspaceRoot.trim(),
        )
        (call("projects.mutate", input) as? JSONObject)?.str("id") ?: projectId
    }

    override suspend fun createProject(name: String): String = action {
        val result = call("projects.createNew", jsonOf("name" to name.trim())) as? JSONObject
        result?.str("projectId") ?: throw T3Exception(T3Exception.Kind.REJECTED, "The project was not created.")
    }

    // Plumbing

    private fun newId() = UUID.randomUUID().toString()

    private suspend fun dispatch(type: String, threadId: String, vararg fields: Pair<String, Any?>) {
        val command = jsonOf("type" to type, "commandId" to newId(), "threadId" to threadId, *fields)
        call("orchestration.dispatchCommand", command)
    }

    private suspend fun call(tag: String, input: JSONObject, timeoutMs: Long = 60_000): Any? {
        val rpc = requireLive().rpc
        return try {
            rpc.call(tag, input, timeoutMs)
        } catch (error: RpcException) {
            val kind = if (error.tag == AUTHORIZATION_ERROR) T3Exception.Kind.PERMISSION else T3Exception.Kind.REJECTED
            throw T3Exception(kind, error.message.orEmpty(), error)
        } catch (error: SocketClosedException) {
            throw T3Exception(
                T3Exception.Kind.UNCONFIRMED, "The connection dropped. Check the thread before trying again.", error,
            )
        }
    }

    /** Waits briefly, so an action right after opening the app does not fail. */
    private suspend fun requireLive(): Live {
        live.value?.let { return it }
        val state = connection.value
        if (state is T3Connection.Connecting || state is T3Connection.Reconnecting) {
            withTimeoutOrNull(10_000) { live.first { it != null } }?.let { return it }
        }
        throw T3Exception(T3Exception.Kind.OFFLINE, "Not connected to the server.")
    }

    /** Finishes even when the caller's screen goes away, so a change is never left half sent. */
    private suspend fun <T> action(block: suspend () -> T): T = scope.async {
        storeLoaded.join()
        block()
    }.await()

    private fun launchAction(block: suspend () -> Unit) {
        scope.launch {
            storeLoaded.join()
            block()
        }
    }

    private companion object {
        const val AUTHORIZATION_ERROR = "EnvironmentAuthorizationError"
        const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
        const val MAX_FILE_BYTES = 50 * 1024 * 1024
        val IMAGE_TYPES = setOf("image/gif", "image/jpeg", "image/png", "image/webp")
    }
}

/** A multi-select answer is a list of option values; every other answer is one string. */
internal fun answersJson(questions: List<Question>, answers: Map<String, List<String>>): JSONObject {
    val json = JSONObject()
    for ((id, values) in answers) {
        val question = questions.firstOrNull { it.id == id }
        val picked = question != null && question.multiSelect &&
            values.all { value -> question.options.any { it.value == value } }
        val list = picked || (question == null && values.size != 1)
        json.put(id, if (list) JSONArray(values) else values.joinToString("\n"))
    }
    return json
}
