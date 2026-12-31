package dev.t3.mobile.net

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadStateTest {
    private val state = ThreadState("t")

    private fun item(id: String, ordinal: Int, type: String, run: String, vararg more: Pair<String, Any?>) =
        jsonOf("id" to id, "threadId" to "t", "ordinal" to ordinal, "type" to type, "runId" to run, *more)

    private fun row(item: JSONObject, source: String = "t") = jsonOf(
        "visibility" to if (source == "t") "local" else "inherited",
        "sourceThreadId" to source, "sourceItemId" to item.getString("id"), "item" to item,
    )

    private fun run(id: String, ordinal: Int, status: String, vararg more: Pair<String, Any?>) =
        jsonOf("id" to id, "ordinal" to ordinal, "status" to status, "userMessageId" to "m-$id", *more)

    private fun snapshot(
        rows: List<JSONObject>,
        runs: List<JSONObject> = emptyList(),
        turnItems: List<JSONObject> = emptyList(),
        messages: List<JSONObject> = emptyList(),
        cursor: String? = null,
    ) = assertTrue(
        state.apply(
            jsonOf(
                "kind" to "snapshot", "snapshotSequence" to 10, "historyCursor" to cursor,
                "hasMoreHistory" to (cursor != null),
                "projection" to jsonOf(
                    "thread" to jsonOf("id" to "t", "title" to "Title", "runtimeMode" to "full-access"),
                    "visibleTurnItems" to JSONArray(rows), "runs" to JSONArray(runs),
                    "turnItems" to JSONArray(turnItems), "messages" to JSONArray(messages),
                ),
            ),
        ),
    )

    private fun event(sequence: Int, type: String, payload: JSONObject) = state.apply(
        jsonOf(
            "kind" to "event", "sequence" to sequence,
            "event" to jsonOf("type" to type, "threadId" to "t", "payload" to payload),
        ),
    )

    private fun delta(sequence: Int, offset: Int, chunk: String) = state.apply(
        jsonOf(
            "kind" to "text-delta", "sequence" to sequence, "target" to "message", "id" to "m",
            "mirrorItemId" to "a", "offset" to offset, "chunk" to chunk,
        ),
    )

    private fun view() = state.view(stale = false, error = null)
    private fun ids() = view().timeline.map { it.id }

    @Test
    fun holdsALiveApprovalUntilItSaysWhatItAllows() {
        snapshot(emptyList(), listOf(run("r", 1, "running")))
        fun ask(sequence: Int, id: String) =
            event(sequence, "runtime-request.updated", jsonOf("id" to id, "kind" to "command", "status" to "pending"))
        ask(11, "q1")
        assertTrue(view().approvals.isEmpty())
        assertTrue(state.holdsApprovals)
        event(12, "turn-item.updated", item("i", 2, "approval_request", "r", "requestId" to "q1", "prompt" to "rm a"))
        assertEquals(listOf("rm a"), view().approvals.map { it.prompt })
        assertFalse(state.holdsApprovals)
        // An agent that never describes its request must still be answerable.
        ask(13, "q2")
        state.releaseApprovals()
        assertEquals(listOf("q1", "q2"), view().approvals.map { it.requestId })
    }

    @Test
    fun saysWhatTheLiveRunIsDoing() {
        fun command(id: String, ordinal: Int, status: String, input: String) =
            item(id, ordinal, "command_execution", "r", "status" to status, "input" to input)
        snapshot(emptyList(), listOf(run("r", 1, "running")))
        fun put(sequence: Int, item: JSONObject): String? {
            event(sequence, "turn-item.updated", item)
            return view().activityLabel
        }
        assertEquals("Thinking", view().activityLabel)
        assertEquals("Running cat", put(11, command("c", 1, "running", "/bin/bash -lc 'cd /w && cat a.txt'")))
        assertEquals("Running 2 commands", put(12, command("d", 2, "running", "ls")))
        put(13, command("c", 1, "completed", "cat a.txt"))
        assertEquals("Ran ls", put(14, command("d", 2, "completed", "ls")))
        assertNull(put(15, item("a", 3, "assistant_message", "r", "text" to "Hi", "streaming" to true)))
        assertEquals("Thinking", put(16, item("a", 3, "assistant_message", "r", "text" to "Hi", "streaming" to false)))
        assertEquals("Using Read", put(17, item("t", 4, "dynamic_tool", "r", "status" to "running", "toolName" to "Read")))
        event(18, "runtime-request.updated", jsonOf("id" to "q", "kind" to "command", "status" to "pending"))
        assertNull(view().activityLabel)
        event(19, "runtime-request.updated", jsonOf("id" to "q", "kind" to "command", "status" to "resolved"))
        assertNull(state.view(stale = true, error = null).activityLabel)
        event(20, "run.updated", run("r", 1, "waiting"))
        assertNull(view().activityLabel)
    }

    @Test
    fun streamsTextInPlace() {
        snapshot(listOf(row(item("u", 1, "user_message", "r", "text" to "Hi"))), listOf(run("r", 1, "running")))
        event(11, "turn-item.updated", item("a", 2, "assistant_message", "r", "text" to "He", "streaming" to true))
        assertTrue(delta(12, 2, "llo"))
        // A replayed delta changes nothing.
        assertTrue(delta(12, 2, "llo"))
        assertEquals("Hello", (view().timeline.last() as TimelineItem.AssistantMessage).text)
        assertEquals(RunStatus.RUNNING, view().status)
        // A gap in the text asks for a snapshot and does not move the cursor.
        assertFalse(delta(14, 9, "!"))
        assertEquals(12L, state.sequence)
    }

    @Test
    fun ordersLateItemsAndIgnoresRepeats() {
        snapshot(listOf(row(item("a", 1, "reasoning", "r", "text" to "x")), row(item("c", 3, "reasoning", "r", "text" to "z"))))
        event(11, "turn-item.updated", item("b", 2, "reasoning", "r", "text" to "y"))
        event(11, "turn-item.updated", item("d", 4, "reasoning", "r", "text" to "ignored"))
        assertEquals(listOf("a", "b", "c"), ids())
    }

    @Test
    fun queuedMessageAppearsWhenItsRunStarts() {
        val queued = item("q", 2, "user_message", "r2", "text" to "Next", "inputIntent" to "queued_turn")
        snapshot(
            rows = listOf(row(item("u", 1, "user_message", "r1", "text" to "Hi"))),
            runs = listOf(run("r1", 1, "running"), run("r2", 2, "queued")),
            turnItems = listOf(queued),
            messages = listOf(jsonOf("id" to "m-r2", "role" to "user", "text" to "Next")),
        )
        assertEquals(listOf("u"), ids())
        assertEquals(listOf(QueuedMessage("r2", "Next")), view().queued)
        event(11, "run.updated", run("r2", 2, "running"))
        assertEquals(listOf("u", "q"), ids())
        assertTrue(view().queued.isEmpty())
        event(12, "run.updated", run("r2", 2, "rolled_back"))
        assertEquals(listOf("u"), ids())
    }

    @Test
    fun heldQueueDoesNotLookBusy() {
        snapshot(emptyList(), listOf(run("r1", 1, "interrupted"), run("r2", 2, "queued", "queueHeld" to true)))
        assertEquals(RunStatus.INTERRUPTED, view().status)
    }

    @Test
    fun olderRowsJoinOnlyThroughHistory() {
        val done = listOf(run("r1", 1, "completed"), run("r2", 2, "completed"))
        snapshot(listOf(row(item("b", 5, "reasoning", "r2", "text" to "b"))), done, cursor = "c1")
        event(11, "turn-item.updated", item("a", 1, "reasoning", "r1", "text" to "a"))
        assertEquals(listOf("b"), ids())
        val page = jsonOf(
            "items" to JSONArray(
                listOf(
                    row(item("p", 9, "reasoning", "r0", "text" to "p"), source = "parent"),
                    row(item("a", 1, "reasoning", "r1", "text" to "a")),
                    row(item("b", 5, "reasoning", "r2", "text" to "b")),
                ),
            ),
            "hasMoreHistory" to false,
        )
        state.prependHistory("stale", page)
        assertEquals(listOf("b"), ids())
        state.prependHistory("c1", page)
        assertEquals(listOf("parent:p", "a", "b"), ids())
        assertEquals("parent" to "p", state.sourceOf("parent:p"))
        assertFalse(view().hasMoreHistory)
    }

    @Test
    fun requestsComeAndGo() {
        snapshot(emptyList(), listOf(run("r", 1, "waiting")))
        event(11, "turn-item.updated", item("x", 1, "approval_request", "r", "requestId" to "q1", "prompt" to "rm -rf build"))
        val request = jsonOf(
            "id" to "q1", "kind" to "command", "status" to "pending",
            "responseCapability" to jsonOf("type" to "live", "supportsFeedback" to true),
        )
        event(12, "runtime-request.updated", request)
        val approval = view().approvals.single()
        assertEquals("rm -rf build", approval.prompt)
        assertEquals(ApprovalDecision.ACCEPT, approval.options.first().decision)
        assertTrue(approval.answerable && approval.supportsFeedback)
        event(13, "runtime-request.updated", JSONObject(request.toString()).put("status", "resolved"))
        assertTrue(view().approvals.isEmpty())
    }

    @Test
    fun answersFollowTheQuestionsShape() {
        val options = listOf(QuestionOption("1", "One", ""), QuestionOption("2", "Two", ""))
        val many = Question("many", "", "", options, multiSelect = true, allowCustomAnswer = true, required = true)
        val one = many.copy(id = "one", multiSelect = false)
        val json = answersJson(
            listOf(many, one), mapOf("many" to listOf("1"), "one" to listOf("2")),
        )
        assertEquals("1", json.getJSONArray("many").getString(0))
        assertEquals("2", json.getString("one"))
        assertEquals("typed", answersJson(listOf(many), mapOf("many" to listOf("typed"))).getString("many"))
    }
}

class ShellStateTest {
    private val state = ShellState()

    private fun thread(id: String, at: String, vararg more: Pair<String, Any?>) = jsonOf(
        "id" to id, "projectId" to "p", "title" to id, "status" to "idle", "runtimeMode" to "full-access",
        "modelSelection" to jsonOf("instanceId" to "codex", "model" to "m"), "createdAt" to at, "updatedAt" to at, *more,
    )

    private fun load(vararg threads: JSONObject) = assertTrue(
        state.apply(
            jsonOf(
                "kind" to "snapshot",
                "snapshot" to jsonOf(
                    "snapshotSequence" to 5, "eventLogId" to "log", "threads" to JSONArray(threads.toList()),
                ),
            ),
        ),
    )

    @Test
    fun sortsPatchesAndRemoves() {
        load(
            thread("old", "2026-01-01T00:00:00.000Z"),
            thread("new", "2026-01-02T00:00:00.000Z"),
            thread("pin", "2025-01-01T00:00:00.000Z", "pinnedAt" to "2026-01-01T00:00:00.000Z"),
        )
        assertEquals(listOf("pin", "new", "old"), state.view().threads.map { it.id })
        val patch = JSONObject("""{"status":"running","pinnedAt":null}""")
        assertTrue(
            state.apply(
                jsonOf(
                    "kind" to "thread.patched", "sequence" to 6, "location" to "active", "threadId" to "pin", "patch" to patch,
                ),
            ),
        )
        val patched = state.view().threads.last()
        assertEquals("pin", patched.id)
        assertTrue(patched.working)
        assertFalse(patched.pinned)
        assertNull(patched.branch)
        state.apply(jsonOf("kind" to "thread.removed", "sequence" to 7, "location" to "active", "threadId" to "pin"))
        assertEquals(listOf("new", "old"), state.view().threads.map { it.id })
        assertEquals(7L, state.sequence)
    }

    @Test
    fun namesEveryAgentOfAThreadAndItsChildren() {
        fun row(id: String, instance: String, vararg more: Pair<String, Any?>) =
            thread(id, "2026-01-01T00:00:00.000Z", *more)
                .put("modelSelection", jsonOf("instanceId" to instance, "model" to "m"))
        val child = jsonOf("parentThreadId" to "p", "relationshipToParent" to "subagent")
        load(row("p", "claudeAgent"), row("c", "codex", "lineage" to child))
        fun ids(id: String) = state.view().threads.single { it.id == id }.providerIds
        assertEquals(listOf("claudeAgent", "codex"), ids("p"))
        assertEquals(listOf("codex"), ids("c"))
        assertTrue(state.observe("c", listOf("work")))
        assertFalse(state.observe("c", listOf("work")))
        assertEquals(listOf("claudeAgent", "codex", "work"), ids("p"))
    }

    @Test
    fun repositoryIdentityRefreshKeepsThreadsAndCursor() {
        load(thread("a", "2026-01-01T00:00:00.000Z"))
        val refresh = jsonOf(
            "kind" to "snapshot", "resolvedRepositoryIdentityRoots" to JSONArray(listOf("/repo")),
            "snapshot" to jsonOf("snapshotSequence" to 9, "threads" to JSONArray()),
        )
        assertTrue(state.apply(refresh))
        val renamed = thread("a", "2026-01-01T00:00:00.000Z").put("title", "Renamed")
        state.apply(jsonOf("kind" to "thread.updated", "sequence" to 8, "location" to "active", "thread" to renamed))
        assertEquals(listOf("Renamed"), state.view().threads.map { it.title })
    }

    @Test
    fun patchForAnUnknownThreadAsksForASnapshot() {
        load()
        val patch = jsonOf(
            "kind" to "thread.patched", "sequence" to 6, "location" to "active", "threadId" to "x", "patch" to JSONObject(),
        )
        assertFalse(state.apply(patch))
        assertEquals(5L, state.sequence)
    }

    @Test
    fun providerDeltasKeepTheirModels() {
        val providers = ProviderState()
        fun send(type: String, key: String, row: JSONObject) =
            providers.apply(jsonOf("type" to type, key to jsonOf("providers" to JSONArray(listOf(row)))))
        val base = jsonOf("instanceId" to "codex", "driver" to "codex", "enabled" to true, "status" to "ready")
        send("snapshot", "config", JSONObject(base.toString()).put("models", JSONArray(listOf(jsonOf("slug" to "m")))))
        assertTrue(providers.view().single().usable)
        send("providerStatusDeltas", "payload", base.put("status", "error"))
        val provider = providers.view().single()
        assertEquals("m", provider.models.single().slug)
        assertFalse(provider.usable)
    }
}
