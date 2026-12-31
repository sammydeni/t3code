package dev.t3.mobile

import androidx.test.platform.app.InstrumentationRegistry
import dev.t3.mobile.net.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only runs against a disposable server, forwarded via adb reverse, with a fresh pairing code. */
class WorkspaceTest {
    @Test
    fun loopbackServer() {
        val args = InstrumentationRegistry.getArguments()
        val code = args.getString("loopbackCode")
        assumeTrue(!code.isNullOrBlank())
        val store =
            object : ServerStore {
                override var activeId: String? = null

                override fun load() = emptyList<SavedServer>()

                override fun save(servers: List<SavedServer>) {}
            }
        val client = T3ClientImpl(store, "Emulator test")
        runBlocking {
            try {
                withTimeout(20_000) {
                    val server = client.pair("http://127.0.0.1:39421", requireNotNull(code))
                    val projects =
                        client.shell.filterNotNull().first { it.projects.isNotEmpty() }.projects
                    val root = projects.first { it.title == "Atlas" }.workspaceRoot
                    val rpc = client.workspaceSession(server.id)
                    val entries =
                        rpc.call(
                            "projects.listEntries",
                            jsonOf("cwd" to root, "directoryPath" to ""),
                        ) as JSONObject
                    assertTrue(
                        entries.getJSONArray("entries").objects().any {
                            it.str("path") == "sample.txt"
                        }
                    )
                    val file =
                        rpc.call(
                            "projects.readFile",
                            jsonOf("cwd" to root, "relativePath" to "sample.txt"),
                        ) as JSONObject
                    assertEquals("Cadenza", file.getString("contents").trim())
                    val project = projects.first { it.title == "Atlas" }
                    val tools = ProjectTools(client, server.id)
                    tools.archivedThreads(project.id)
                    tools.pullRequests(project.id)
                    tools.issues(project.id)
                    tools.workflows()
                    val tasks =
                        rpc.stream("scheduledTasks.subscribe", JSONObject()).first {
                            it.isNotEmpty()
                        }
                    assertTrue(tasks.first().has("tasks"))
                    val changes =
                        rpc.call(
                            "review.getDiffPreview",
                            jsonOf("cwd" to root, "sourceKind" to "working-tree"),
                        ) as JSONObject
                    assertTrue(
                        changes.getJSONArray("sources").objects().any {
                            it.getString("diff").contains("Cadenza")
                        }
                    )
                }
            } finally {
                client.disconnect()
            }
        }
    }
}
