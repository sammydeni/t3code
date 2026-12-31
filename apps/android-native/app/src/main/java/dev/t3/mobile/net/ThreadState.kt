package dev.t3.mobile.net

import org.json.JSONObject

/**
 * Folds `orchestration.subscribeThread` items into [T3ThreadDetail]. Follows the web and mobile
 * reducer in `state/orchestrationV2Projection.ts`, except that hidden rows stay in [rows] and are
 * left out by [view], so a message that leaves the queue appears without being looked up again.
 */
internal class ThreadState(val threadId: String) {
    private class Row(
        val id: String,
        val key: String,
        val source: String,
        val local: Boolean,
        val item: JSONObject,
    ) {
        val ordinal = item.long("ordinal") ?: 0
        val ui = timelineItem(key, item)
    }

    private var thread: JSONObject? = null
    private val runs = LinkedHashMap<String, JSONObject>()
    private val attempts = LinkedHashMap<String, JSONObject>()
    private val requests = LinkedHashMap<String, JSONObject>()
    private val messages = HashMap<String, String>()
    /** Approval and question items by request id; they can lie outside the loaded window. */
    private val requestItems = HashMap<String, JSONObject>()
    /** Live approvals whose item, which says what they allow, comes in a later event. */
    private val undescribed = HashSet<String>()
    private val rows = ArrayList<Row>()
    private var latestLocalOrdinal: Long? = null

    var historyCursor: String? = null
        private set
    var sequence: Long? = null
        private set
    var eventLogId: String? = null
        private set
    val loaded: Boolean get() = thread != null
    val holdsApprovals: Boolean get() = undescribed.isNotEmpty()

    /** False when the update does not fit what is held: subscribe again from a snapshot. */
    fun apply(item: JSONObject): Boolean {
        when (item.str("kind")) {
            "snapshot" -> return snapshot(item)
            "synchronized" -> {
                eventLogId = item.str("eventLogId") ?: eventLogId
                return true
            }
        }
        val next = item.long("sequence") ?: return true
        val current = sequence ?: return false
        if (next <= current) return true
        val applied = if (item.str("kind") == "text-delta") textDelta(item) else {
            item.obj("event")?.let(::event)
            true
        }
        if (applied) sequence = next
        return applied
    }

    /** The next subscription starts from a snapshot. Rows stay until it arrives. */
    fun invalidate() {
        sequence = null
    }

    /** Shows approvals whose description never came, so the agent does not wait unseen. */
    fun releaseApprovals() = undescribed.clear()

    fun prependHistory(cursor: String, page: JSONObject) {
        // A snapshot may have replaced the window while the page loaded.
        if (cursor != historyCursor) return
        val held = rows.mapTo(HashSet()) { it.key }
        rows.addAll(0, page.arr("items").objects().mapNotNull(::projectedRow).filter { it.key !in held })
        historyCursor = page.str("nextCursor")?.takeIf { page.bool("hasMoreHistory") }
    }

    fun questionsOf(requestId: String): List<Question> =
        requestItems[requestId]?.arr("questions").objects().mapNotNull(::question)

    /** The thread and item a timeline id stands for. */
    fun sourceOf(timelineId: String): Pair<String, String>? =
        rows.firstOrNull { it.key == timelineId }?.let { it.source to it.id }

    fun activeRunId(): String? = runs.values.lastOrNull { it.str("status") in ACTIVE }?.str("id")

    /** Instances that ran a turn here, for servers whose shell carries no history. */
    fun providerIds(): List<String> = runs.values
        .filter { it.str("startedAt") != null }
        .mapNotNull { it.str("providerInstanceId") }
        .distinct()

    private fun activity(): String? {
        if (requests.values.any { it.str("status") == "pending" }) return null
        // A "waiting" run has ended its turn and only awaits its checkpoint.
        val run = runs.values.lastOrNull { it.str("status") in WORKING } ?: return null
        val id = run.str("id")
        return activityLabel(rows.filter { it.local && it.item.str("runId") == id }.map { it.item })
    }

    fun view(stale: Boolean, error: String?): T3ThreadDetail {
        val thread = thread
        val visible = visibility()
        val pending = requests.values.filter { it.str("status") == "pending" }
        return T3ThreadDetail(
            id = threadId,
            loaded = thread != null,
            stale = stale,
            title = thread?.str("title").orEmpty(),
            projectId = thread?.str("projectId").orEmpty(),
            model = modelChoice(thread?.obj("modelSelection")),
            runtimeMode = runtimeMode(thread?.str("runtimeMode")),
            interactionMode = interactionMode(thread?.str("interactionMode")),
            status = status(),
            timeline = rows.mapNotNull { row -> row.ui?.takeIf { !row.local || visible(row.item) } },
            approvals = pending.filter { it.str("id") !in undescribed }.mapNotNull(::approval),
            questions = pending.mapNotNull(::questions),
            queued = runs.values.filter { it.str("status") == "queued" }
                .sortedWith(compareBy({ it.long("queuePosition") ?: Long.MAX_VALUE }, { it.long("ordinal") }))
                .mapNotNull { run ->
                    val id = run.str("id") ?: return@mapNotNull null
                    QueuedMessage(id, messages[run.str("userMessageId")].orEmpty())
                },
            hasMoreHistory = historyCursor != null,
            error = error,
            activityLabel = if (stale || error != null) null else activity(),
        )
    }

    private fun snapshot(item: JSONObject): Boolean {
        val projection = item.obj("projection") ?: return false
        thread = projection.obj("thread")
        listOf(runs, attempts, requests, messages, requestItems).forEach { it.clear() }
        rows.clear()
        undescribed.clear()
        projection.arr("runs").objects().forEach { put(runs, it) }
        projection.arr("attempts").objects().forEach { put(attempts, it) }
        projection.arr("runtimeRequests").objects().forEach { put(requests, it) }
        projection.arr("messages").objects().forEach(::keepMessage)
        projection.arr("visibleTurnItems").objects().mapNotNullTo(rows, ::projectedRow)
        latestLocalOrdinal = item.long("latestLocalTurnOrdinal")
        historyCursor = item.str("historyCursor")?.takeIf { item.bool("hasMoreHistory") }
        rows.forEach { keepRequest(it.item) }
        for (turnItem in projection.arr("turnItems").objects()) {
            keepRequest(turnItem)
            // A queued message is not visible yet but takes its place once its run starts.
            val queued = turnItem.str("inputIntent") == "queued_turn" &&
                runs[turnItem.str("runId")]?.str("status") == "queued"
            if (queued && rows.none { it.local && it.id == turnItem.str("id") }) upsertRow(turnItem)
        }
        sequence = item.long("snapshotSequence")
        eventLogId = item.str("eventLogId") ?: eventLogId
        return thread != null
    }

    private fun event(event: JSONObject) {
        if (event.str("threadId") != threadId) return
        val payload = event.obj("payload") ?: return
        when (val type = event.str("type").orEmpty()) {
            "run.created", "run.updated" -> put(runs, payload)
            "run-attempt.created", "run-attempt.updated" -> put(attempts, payload)
            "runtime-request.updated" -> {
                val id = payload.str("id")
                if (id != null && id !in requests && id !in requestItems) undescribed += id
                if (id != null && payload.str("status") != "pending") undescribed -= id
                put(requests, payload)
            }
            "message.updated" -> keepMessage(payload)
            "turn-item.updated" -> {
                keepRequest(payload)
                upsertRow(payload)
                val ordinal = payload.long("ordinal") ?: 0
                latestLocalOrdinal = latestLocalOrdinal?.let { maxOf(it, ordinal) }
            }
            "thread.pull-request-link-updated", "thread.visit-recorded" -> Unit
            // Every other thread event carries the whole thread.
            else -> if (type.startsWith("thread.") && payload.str("id") == threadId) thread = payload
        }
    }

    private fun textDelta(delta: JSONObject): Boolean {
        val chunk = delta.str("chunk").orEmpty()
        val offset = delta.long("offset")?.toInt() ?: return false
        val itemId = if (delta.str("target") == "turn-item") delta.str("id") else delta.str("mirrorItemId")
        // Without a row, only the message or plan record changes, and neither is shown.
        if (itemId == null) return true
        val index = rows.indexOfLast { it.local && it.id == itemId }
        if (index == -1) return false
        val item = rows[index].item
        val field = if (item.str("type") == "proposed_plan") "markdown" else "text"
        val text = item.str(field).orEmpty()
        if (text.length != offset) return false
        item.put(field, text + chunk)
        if (delta.bool("done")) item.put("streaming", false).put("status", "completed")
        rows[index] = localRow(item) ?: return false
        return true
    }

    private fun upsertRow(item: JSONObject) {
        val row = localRow(item) ?: return
        val index = rows.indexOfLast { it.id == row.id }
        if (index != -1) {
            if (rows[index].local && rows[index].ordinal == row.ordinal) {
                rows[index] = row
                return
            }
            rows.removeAt(index)
        } else if (belongsToUnloadedHistory(row)) return
        val before = rows.indexOfFirst {
            it.local && (it.ordinal > row.ordinal || (it.ordinal == row.ordinal && it.id > row.id))
        }
        if (before == -1) rows.add(row) else rows.add(before, row)
    }

    /** An update to a row before the loaded window; showing it would put it out of place. */
    private fun belongsToUnloadedHistory(row: Row): Boolean {
        if (historyCursor == null) return false
        val runId = row.item.str("runId")
        if (runId != null) {
            val status = runs[runId]?.str("status")
            if (status == "queued" || status in ACTIVE) return false
            if (rows.any { it.local && it.item.str("runId") == runId && it.ordinal <= row.ordinal }) return false
        }
        latestLocalOrdinal?.let { if (row.ordinal <= it) return true }
        val oldest = rows.filter { it.local }.minOfOrNull { it.ordinal } ?: return false
        return row.ordinal < oldest
    }

    /** The rule of `createOrchestrationV2TurnItemVisibility`. */
    private fun visibility(): (JSONObject) -> Boolean {
        val superseded = attempts.values.filter { it.str("status") == "superseded" }
            .mapTo(HashSet()) { it.str("runId") to it.str("rootNodeId") }
        val interrupted = rows.filter {
            it.item.str("type") == "run_interrupt_request" && it.item.str("status") != "cancelled"
        }.mapTo(HashSet()) { it.item.str("runId") }
        return visible@{ item ->
            val runId = item.str("runId") ?: return@visible true
            val run = runs[runId]
            val status = run?.str("status")
            if (status == "rolled_back") return@visible false
            val held = status == "queued" || (status == "cancelled" && run.str("startedAt") == null)
            if (held && item.str("inputIntent") == "queued_turn") return@visible false
            !(item.str("type") == "run_interrupt_result" && (runId to item.str("nodeId")) in superseded &&
                runId !in interrupted)
        }
    }

    private fun status(): RunStatus {
        val started = runs.values.filter { it.str("status") != "queued" }
        val run = started.lastOrNull { it.str("status") in ACTIVE }
            ?: runs.values.firstOrNull { it.str("status") == "queued" && !it.bool("queueHeld") }
            ?: started.maxByOrNull { it.long("ordinal") ?: 0 }
        return if (run == null) RunStatus.IDLE else runStatus(run.str("status"))
    }

    private fun approval(request: JSONObject): PendingApproval? {
        val kind = request.str("kind") ?: return null
        if (kind in setOf("user_input", "auth_refresh", "dynamic_tool_call")) return null
        val id = request.str("id") ?: return null
        val item = requestItems[id]
        val options = item?.arr("options").objects().mapNotNull { option ->
            val decision = ApprovalDecision.entries.firstOrNull { it.wire == option.str("decision") }
            decision?.let { ApprovalOption(it, option.str("label") ?: it.wire, option.str("warning")) }
        }
        val capability = request.obj("responseCapability")
        return PendingApproval(
            requestId = id,
            kind = kind,
            title = item?.str("title"),
            prompt = item?.str("prompt"),
            reason = item?.str("reason"),
            options = options.ifEmpty { DEFAULT_OPTIONS },
            supportsFeedback = capability?.bool("supportsFeedback") == true,
            answerable = capability?.str("type") == "live",
        )
    }

    private fun questions(request: JSONObject): PendingQuestions? {
        if (request.str("kind") != "user_input") return null
        val id = request.str("id") ?: return null
        val questions = questionsOf(id).ifEmpty { return null }
        val capability = request.obj("responseCapability")?.str("type")
        return PendingQuestions(id, questions, answerable = capability == "live" || capability == "message")
    }

    private fun question(json: JSONObject): Question? {
        return Question(
            id = json.str("id") ?: return null,
            header = json.str("header").orEmpty(),
            text = json.str("question").orEmpty(),
            options = json.arr("options").objects().map {
                val label = it.str("label").orEmpty()
                QuestionOption(it.str("value") ?: label, label, it.str("description").orEmpty())
            },
            multiSelect = json.bool("multiSelect"),
            allowCustomAnswer = json.opt("allowCustomAnswer") != false,
            required = json.opt("required") != false,
        )
    }

    private fun put(into: MutableMap<String, JSONObject>, json: JSONObject) {
        json.str("id")?.let { into[it] = json }
    }

    private fun keepMessage(json: JSONObject) {
        // Only prompts are read back, to label queued runs; assistant text lives in its row.
        if (json.str("role") == "user") json.str("id")?.let { messages[it] = json.str("text").orEmpty() }
    }

    private fun keepRequest(item: JSONObject) {
        item.str("requestId")?.let {
            requestItems[it] = item
            undescribed -= it
        }
    }

    private fun projectedRow(json: JSONObject): Row? {
        val item = json.obj("item") ?: return null
        val id = json.str("sourceItemId") ?: return null
        val source = json.str("sourceThreadId") ?: threadId
        return Row(id, rowKey(source, id), source, json.str("visibility") == "local", item)
    }

    private fun localRow(item: JSONObject): Row? =
        item.str("id")?.let { Row(it, rowKey(threadId, it), threadId, true, item) }

    // A fork shows its parent's rows, whose ids are unique only within that thread.
    private fun rowKey(source: String, id: String) = if (source == threadId) id else "$source:$id"

    private companion object {
        val WORKING = setOf("preparing", "starting", "running")
        val ACTIVE = WORKING + "waiting"
        val DEFAULT_OPTIONS = listOf(
            ApprovalOption(ApprovalDecision.ACCEPT, "Allow once"),
            ApprovalOption(ApprovalDecision.ACCEPT_FOR_SESSION, "Allow session"),
            ApprovalOption(ApprovalDecision.DECLINE, "Decline"),
        )
    }
}
