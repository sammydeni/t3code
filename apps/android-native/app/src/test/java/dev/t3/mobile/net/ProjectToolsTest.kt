package dev.t3.mobile.net

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectToolsTest {
    private val sent = mutableListOf<JSONObject>()
    private val session = RpcSession { sent.add(JSONObject(it)) }
    private val tools = ProjectTools { session }

    private fun <T> run(vararg replies: String, block: suspend ProjectTools.() -> T): Result<T> = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { runCatching { tools.block() } }
        replies.forEach(session::onText)
        result.await()
    }

    private fun success(value: String) =
        """{"_tag":"Exit","requestId":"0","exit":{"_tag":"Success","value":$value}}"""

    private fun payload() = sent.first().getJSONObject("payload")

    private fun thread(id: String, project: String, archivedAt: String, lineage: String = "{}") =
        """{"id":"$id","projectId":"$project","title":"$id","status":"idle","archivedAt":"$archivedAt",
           "modelSelection":{"instanceId":"codex","model":"m"},"lineage":$lineage}"""

    @Test
    fun archiveListsTheProjectsOwnThreadsNewestFirst() {
        val child = """{"parentThreadId":"a","relationshipToParent":"subagent"}"""
        val rows = listOf(
            thread("a", "p", "2026-01-01T00:00:00.000Z"),
            thread("b", "p", "2026-01-02T00:00:00.000Z"),
            thread("c", "other", "2026-01-03T00:00:00.000Z"),
            thread("d", "p", "2026-01-04T00:00:00.000Z", child),
        )
        val reply = success("""{"projects":[{"id":"p","title":"App"}],"threads":$rows}""")
        val threads = run(reply) { archivedThreads("p") }.getOrThrow()
        assertEquals(listOf("b", "a"), threads.map { it.thread.id })
        assertEquals("App", threads.first().projectTitle)
        assertEquals("orchestration.getArchivedShellSnapshot", sent.single().getString("tag"))
        assertEquals(0, payload().length())
    }

    @Test
    fun restoreDispatchesUnarchive() {
        run(success("""{"sequence":1}""")) { restore("t") }.getOrThrow()
        assertEquals("orchestration.dispatchCommand", sent.single().getString("tag"))
        assertEquals("thread.unarchive" to "t", payload().getString("type") to payload().getString("threadId"))
        assertTrue(payload().getString("commandId").isNotEmpty())
    }

    @Test
    fun aDroppedArchiveIsUnconfirmed() = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) { runCatching { tools.archive("t") } }
        assertEquals("thread.archive", payload().getString("type"))
        session.close(SocketClosedException("gone"))
        assertEquals(T3Exception.Kind.UNCONFIRMED, (result.await().exceptionOrNull() as T3Exception).kind)
    }

    @Test
    fun pullRequestsKeepPartialErrorsAndContinueFromCursors() {
        val reply = success(
            """{"viewers":{},"providers":[],"truncated":true,"nextCursors":{"github.com o/r":"next"},
               "errors":[{"projectId":"p","projectTitle":"App","message":"No access"}],
               "entries":[{"provider":"github","repository":"o/r","number":7,"title":"Fix","url":"javascript:x",
                 "author":null,"headBranch":"fix","baseBranch":"main","state":"open","isDraft":true,
                 "checksState":"failing","labels":[{"name":"bug","color":null}],
                 "updatedAt":"2026-01-01T00:00:00.000Z"}]}""",
        )
        val page = run(reply) {
            pullRequests("p", PullRequestFilter.ALL, "  ", mapOf("github.com o/r" to "here"))
        }.getOrThrow()
        val row = page.entries.single()
        assertEquals(7 to "failing", row.number to row.checks)
        assertTrue(row.draft)
        assertNull(row.author)
        assertNull(row.url)
        assertEquals(listOf("No access"), page.errors)
        assertEquals(mapOf("github.com o/r" to "next"), page.nextCursors)
        assertEquals("p" to "all", payload().getString("projectId") to payload().getString("state"))
        assertEquals("here", payload().getJSONObject("cursors").getString("github.com o/r"))
        assertFalse(payload().has("query"))
    }

    @Test
    fun issuesReadTheTrackersState() {
        val reply = success(
            """{"entries":[{"tracker":"github","scope":"o/r","key":"3","displayKey":"#3","title":"Bug",
                 "url":"https://github.com/o/r/issues/3","author":{"login":"ann"},
                 "state":{"category":"closed","name":"Closed as not planned"},"assignees":[{"login":"bo"}],
                 "labels":[],"commentCount":2,"updatedAt":"2026-01-01T00:00:00.000Z"}],
               "errors":[],"nextCursors":{}}""",
        )
        val page = run(reply) { issues("p", query = " crash ") }.getOrThrow()
        val row = page.entries.single()
        assertFalse(row.open || page.hasMore)
        assertEquals("Closed as not planned", row.stateName)
        assertEquals(listOf("bo"), row.assignees)
        assertEquals("https://github.com/o/r/issues/3", row.url)
        assertEquals("issues.list", sent.single().getString("tag"))
        assertEquals("open" to "crash", payload().getString("state") to payload().getString("query"))
    }

    @Test
    fun workflowsTakesOneListAndLeavesTheStream() {
        val chunk = """{"_tag":"Chunk","requestId":"0","values":[
            {"workflows":[{"name":"triage","version":2,"triggers":["every 1h"]}],"runs":[],"questions":[]}]}"""
        assertEquals(listOf(WorkflowInfo("triage", 2, listOf("every 1h"))), run(chunk) { workflows() }.getOrThrow())
        assertEquals("Interrupt", sent.last().getString("_tag"))
    }

    @Test
    fun missingPermissionIsReportedAsSuch() {
        val reply = """{"_tag":"Exit","requestId":"0","exit":{"_tag":"Failure","cause":[
            {"_tag":"Fail","error":{"_tag":"EnvironmentAuthorizationError","message":"No"}}]}}"""
        val error = run(reply) { issues("p") }.exceptionOrNull() as T3Exception
        assertEquals(T3Exception.Kind.PERMISSION, error.kind)
    }
}
