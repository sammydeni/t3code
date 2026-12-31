package dev.t3.mobile.net

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceFilesTest {
    /** `/p` is the project; files are keyed by relative path and folders follow from them. */
    private val disk = linkedMapOf<String, ByteArray>()
    private val writes = mutableListOf<JSONObject>()
    private lateinit var session: RpcSession

    init {
        session = RpcSession { text ->
            val request = JSONObject(text)
            if (request.getString("_tag") == "Request") {
                val value = answer(request.getString("tag"), request.getJSONObject("payload"))
                val exit = JSONObject().put("_tag", "Success").put("value", value)
                session.onText(
                    JSONObject()
                        .put("_tag", "Exit")
                        .put("requestId", request.getString("id"))
                        .put("exit", exit)
                        .toString()
                )
            }
            true
        }
    }

    private fun files(binary: Boolean = true) =
        WorkspaceFiles({ session }, { binary }, "/p") { url, out, _ ->
            out.write(disk.getValue(url))
        }

    private fun isFolder(path: String) = disk.keys.any { it.startsWith("$path/") }

    private fun answer(tag: String, input: JSONObject): JSONObject =
        when (tag) {
            "filesystem.getMetadata" -> {
                val paths = input.getJSONArray("paths")
                val entries =
                    (0 until paths.length()).map { index ->
                        val path = paths.getString(index).removePrefix("/p").removePrefix("/")
                        when {
                            path.isEmpty() || isFolder(path) ->
                                JSONObject().put("kind", "directory")
                            path in disk ->
                                JSONObject()
                                    .put("kind", "file")
                                    .put("byteLength", disk.getValue(path).size)
                            else -> JSONObject.NULL
                        }
                    }
                JSONObject().put("entries", JSONArray(entries))
            }
            "projects.listEntries" -> {
                val folder = input.getString("directoryPath")
                val children =
                    disk.keys
                        .filter { it.startsWith("$folder/") }
                        .map { "$folder/" + it.removePrefix("$folder/").substringBefore('/') }
                        .distinct()
                val entries = children.map {
                    JSONObject()
                        .put("path", it)
                        .put("kind", if (it in disk) "file" else "directory")
                }
                JSONObject().put("entries", JSONArray(entries)).put("truncated", false)
            }
            "assets.createUrl" ->
                JSONObject().put("relativeUrl", input.getJSONObject("resource").getString("path"))
            "projects.readFile" -> {
                val bytes = disk.getValue(input.getString("relativePath"))
                JSONObject()
                    .put("contents", Base64.getEncoder().encodeToString(bytes))
                    .put("byteLength", bytes.size)
                    .put("truncated", false)
            }
            else -> {
                writes.add(input)
                JSONObject().put("relativePath", input.getString("relativePath"))
            }
        }

    private fun failure(block: suspend () -> Unit): T3Exception.Kind =
        (runBlocking { runCatching { block() } }.exceptionOrNull() as T3Exception).kind

    private fun written() = writes.associate {
        it.getString("relativePath") to String(Base64.getDecoder().decode(it.getString("contents")))
    }

    @Test
    fun copiesAFolderByteForByte() = runBlocking {
        disk["a/one"] = "1".toByteArray()
        disk["a/sub/two"] = "2".toByteArray()
        files().copy("a", true, "b")
        assertEquals(mapOf("b/one" to "1", "b/sub/two" to "2"), written())
    }

    @Test
    fun neverWritesOverAnExistingPath() {
        disk["a"] = "1".toByteArray()
        disk["b"] = "2".toByteArray()
        assertEquals(T3Exception.Kind.REJECTED, failure { files().copy("a", false, "b") })
        assertEquals(T3Exception.Kind.REJECTED, failure { files().create("b", byteArrayOf()) })
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aLargeFileStopsTheCopyBeforeAnyWrite() {
        disk["a/one"] = "1".toByteArray()
        disk["a/two"] = ByteArray(8 * 1024 * 1024 + 1)
        assertEquals(T3Exception.Kind.REJECTED, failure { files().copy("a", true, "b") })
        assertTrue(writes.isEmpty())
    }

    @Test
    fun anOlderServerGetsTextButNoBytes() = runBlocking {
        assertEquals(
            T3Exception.Kind.INCOMPATIBLE,
            failure { files(false).create("x", byteArrayOf(0, 1)) },
        )
        files(false).create("y", "ciao".toByteArray())
        assertEquals("ciao", writes.single().getString("contents"))
        assertTrue(!writes.single().has("encoding"))
        disk["src/sample.bin"] = byteArrayOf(0, 1, -1)
        assertEquals(
            T3Exception.Kind.INCOMPATIBLE,
            failure { files(false).copy("src/sample.bin", false, "x.bin") },
        )
        assertEquals(1, writes.size)
        val out = ByteArrayOutputStream()
        files(false).download("src/sample.bin", false, out)
        assertArrayEquals(disk.getValue("src/sample.bin"), out.toByteArray())
    }

    @Test
    fun refusesPathsOutsideTheProject() {
        for (path in listOf("../x", "/x", "a//b", "~/x", "C:/x", "a/.git/config", "a\\b", "")) {
            assertEquals(
                path,
                T3Exception.Kind.INVALID_INPUT,
                failure { files().create(path, byteArrayOf()) },
            )
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun rejectsCopyInsideSource() {
        disk["a/two"] = "text".toByteArray()
        assertEquals(T3Exception.Kind.INVALID_INPUT, failure { files().copy("a", true, "a/new") })
        assertTrue(writes.isEmpty())
    }

    @Test
    fun zipsAFolderUnderItsOwnName() = runBlocking {
        disk["x/a/one"] = "1".toByteArray()
        val out = ByteArrayOutputStream()
        files().download("x/a", true, out)
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entries[it.name] = zip.readBytes() }
        }
        assertEquals(setOf("a/", "a/one"), entries.keys)
        assertArrayEquals("1".toByteArray(), entries["a/one"])
    }
}
