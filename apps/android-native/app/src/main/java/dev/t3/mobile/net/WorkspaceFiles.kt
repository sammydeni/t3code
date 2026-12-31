package dev.t3.mobile.net

import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * File management inside one project folder of one server, over the project file RPCs. Paths are
 * relative to [cwd], `/`-separated, and a destination includes the new name.
 *
 * The read RPC is capped at 1 MiB. Signed assets stream larger downloads. The server has no
 * exclusive create, and its write replaces what is there. Every write is preceded by an existence
 * check, which cannot stop another writer creating the same path in between. A failed or cancelled
 * [copy] leaves the files it already wrote. The server authorizes each asset separately. `.git` and
 * broken links are not listed by the server, so they are left out.
 */
internal class WorkspaceFiles(
    private val session: () -> RpcSession,
    /** Whether the server reads and writes exact bytes. Older ones silently ignore the request. */
    private val binary: suspend () -> Boolean,
    private val cwd: String,
    private val fetch: suspend (String, OutputStream, Long) -> Unit,
) {
    constructor(
        client: T3ClientImpl,
        serverId: String,
        cwd: String,
    ) : this(
        { client.workspaceSession(serverId) },
        { client.workspaceCapability(serverId, "base64FileTransfer") },
        cwd,
        { url, out, size -> client.downloadAsset(serverId, url, out, size) },
    )

    private class Tree(val folders: List<String>, val files: List<String>)

    /** Copies a file or folder to [destination], which must not exist. */
    suspend fun copy(source: String, directory: Boolean, destination: String): Unit =
        withContext(Dispatchers.IO) {
            checkPath(source)
            checkPath(destination)
            // Without case, as the computer's file system may be.
            if (destination.equals(source, true) || destination.startsWith("$source/", true)) {
                throw invalid(
                    "Non puoi copiare un elemento dentro se stesso.",
                    "You cannot copy an item into itself.",
                )
            }
            val exact = binary()
            requireSource(source, directory)
            requireMissing(destination)
            val tree = if (directory) scan(source) else Tree(emptyList(), listOf(source))
            // The server creates folders only along with a file in them.
            (if (directory) listOf(source) + tree.folders else emptyList())
                .firstOrNull { folder -> tree.files.none { it.startsWith("$folder/") } }
                ?.let {
                    throw rejected(
                        "Impossibile copiare la cartella vuota \"$it\".",
                        "The empty folder \"$it\" cannot be copied.",
                    )
                }
            val sizes = checkSizes(tree.files, MAX_UPLOAD_BYTES.toLong())
            var copied = 0
            try {
                for (file in tree.files) {
                    coroutineContext.ensureActive()
                    val size = sizes.getValue(file)
                    val bytes =
                        if (exact && size <= MAX_READ_BYTES) read(file)
                        else
                            ByteArrayOutputStream()
                                .also { streamAsset(file, size, it) }
                                .toByteArray()
                    if (!exact && utf8(bytes) == null) throw outdated()
                    val target = destination + file.removePrefix(source)
                    requireMissing(target)
                    write(target, bytes, exact)
                    copied++
                }
            } catch (error: T3Exception) {
                if (copied == 0) throw error
                throw T3Exception(
                    error.kind,
                    text(
                        "Copiati $copied file su ${tree.files.size}; sono rimasti in \"$destination\". ",
                        "Copied $copied of ${tree.files.size} files; they were left in \"$destination\". ",
                    ) + error.message,
                    error,
                )
            }
        }

    /**
     * Writes a file's bytes, or a folder as a zip holding that folder, to [out]. [out] is flushed,
     * not closed. After a failure or cancellation its contents are incomplete and must be
     * discarded.
     */
    suspend fun download(source: String, directory: Boolean, out: OutputStream): Unit =
        withContext(Dispatchers.IO) {
            checkPath(source)
            requireSource(source, directory)
            if (!directory) {
                val size =
                    metadata(listOf(source)).single()?.long("byteLength") ?: throw unreadable()
                streamAsset(source, size, out)
                out.flush()
                return@withContext
            }
            val tree = scan(source)
            val sizes = checkSizes(tree.files, MAX_TOTAL_BYTES)
            val parent =
                source.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            // Release the compressor on errors too, without closing the caller's stream.
            ZipOutputStream(
                    object : FilterOutputStream(out) {
                        override fun close() = flush()

                        override fun write(b: ByteArray, off: Int, len: Int) =
                            out.write(b, off, len)
                    }
                )
                .use { zip ->
                    for (folder in listOf(source) + tree.folders) {
                        zip.putNextEntry(ZipEntry(folder.removePrefix(parent) + "/"))
                        zip.closeEntry()
                    }
                    for (file in tree.files) {
                        coroutineContext.ensureActive()
                        zip.putNextEntry(ZipEntry(file.removePrefix(parent)))
                        streamAsset(file, sizes.getValue(file), zip)
                        zip.closeEntry()
                    }
                }
        }

    private suspend fun streamAsset(file: String, size: Long, out: OutputStream) {
        val resource =
            jsonOf(
                "_tag" to "draft-workspace-file",
                "cwd" to cwd,
                "path" to file,
                "disposition" to "attachment",
            )
        val url =
            call("assets.createUrl", jsonOf("resource" to resource)).str("relativeUrl")
                ?: throw unreadable()
        fetch.invoke(url, out, size)
    }

    /** Creates a new file, text or uploaded bytes, at [path], which must not exist. */
    suspend fun create(path: String, bytes: ByteArray): Unit =
        withContext(Dispatchers.IO) {
            checkPath(path)
            if (bytes.size > MAX_UPLOAD_BYTES) {
                throw invalid(
                    "Il file può essere al massimo di 8 MB.",
                    "The file can be up to 8 MB.",
                )
            }
            val exact = binary()
            // An older server can still take text, which it writes as it is.
            if (!exact && utf8(bytes) == null) throw outdated()
            requireMissing(path)
            write(path, bytes, exact)
        }

    private suspend fun requireSource(source: String, directory: Boolean) {
        val kind = metadata(listOf(source)).single()?.str("kind")
        if (kind != if (directory) "directory" else "file") {
            throw rejected("\"$source\" non esiste più.", "\"$source\" no longer exists.")
        }
    }

    private suspend fun requireMissing(path: String) {
        if (metadata(listOf(path)).single() != null) {
            throw rejected("\"$path\" esiste già.", "\"$path\" already exists.")
        }
    }

    /** Null for each missing path. */
    private suspend fun metadata(paths: List<String>): List<JSONObject?> {
        val root = cwd.trimEnd('/', '\\')
        // The server also answers null for what it will not look at, such as a network share.
        // Asking
        // for the project folder too tells that apart from a free name.
        val input = jsonOf("paths" to JSONArray(listOf(cwd) + paths.map { "$root/$it" }))
        val entries = call("filesystem.getMetadata", input).arr("entries")
        if (entries == null || entries.length() != paths.size + 1) throw unreadable()
        if ((entries.opt(0) as? JSONObject)?.str("kind") != "directory") {
            throw rejected(
                "Il computer non può controllare i file di questo progetto.",
                "The computer cannot check this project's files.",
            )
        }
        return (1..paths.size).map { entries.opt(it) as? JSONObject }
    }

    private suspend fun scan(source: String): Tree {
        val folders = mutableListOf<String>()
        val files = mutableListOf<String>()
        val pending = ArrayDeque(listOf(source))
        while (pending.isNotEmpty()) {
            coroutineContext.ensureActive()
            val folder = pending.removeFirst()
            val result =
                call("projects.listEntries", jsonOf("cwd" to cwd, "directoryPath" to folder))
            if (result.bool("truncated")) {
                throw rejected(
                    "L'elenco di \"$folder\" è incompleto.",
                    "The listing of \"$folder\" is incomplete.",
                )
            }
            for (entry in (result.arr("entries") ?: throw unreadable()).objects()) {
                val path = entry.str("path") ?: throw unreadable()
                // An older server ignores the folder and lists the whole project.
                if (path.substringBeforeLast('/', "") != folder) throw outdated()
                checkPath(path)
                if (entry.str("kind") == "directory") {
                    if (path != source) folders.add(path)
                    pending.add(path)
                } else {
                    files.add(path)
                }
                if (folders.size + files.size > MAX_ENTRIES) {
                    throw rejected(
                        "La cartella supera il limite di $MAX_ENTRIES elementi.",
                        "The folder has more than $MAX_ENTRIES items.",
                    )
                }
            }
        }
        return Tree(folders, files)
    }

    /** Fails on a file or total that is too large before anything is written. */
    private suspend fun checkSizes(files: List<String>, limit: Long): Map<String, Long> {
        val sizes = mutableMapOf<String, Long>()
        var total = 0L
        for (batch in files.chunked(METADATA_BATCH - 1)) {
            coroutineContext.ensureActive()
            metadata(batch).forEachIndexed { index, entry ->
                val size =
                    entry?.takeIf { it.str("kind") == "file" }?.long("byteLength")
                        ?: throw rejected(
                            "\"${batch[index]}\" non è un file leggibile.",
                            "\"${batch[index]}\" is not a readable file.",
                        )
                if (size > limit) throw tooLarge(batch[index], limit)
                sizes[batch[index]] = size
                total += size
            }
        }
        if (total > MAX_TOTAL_BYTES) {
            throw rejected("La cartella supera i 64 MB.", "The folder is larger than 64 MB.")
        }
        return sizes
    }

    private suspend fun read(path: String): ByteArray {
        val input = jsonOf("cwd" to cwd, "relativePath" to path, "encoding" to "base64")
        val result = call("projects.readFile", input)
        if (result.bool("readOnly")) {
            throw rejected(
                "\"$path\" è un collegamento che esce dal progetto.",
                "\"$path\" is a link that leads out of the project.",
            )
        }
        if (result.bool("truncated")) throw tooLarge(path)
        val bytes =
            result.str("contents")?.let {
                runCatching { Base64.getDecoder().decode(it) }.getOrNull()
            }
        if (bytes == null || bytes.size.toLong() != result.long("byteLength")) throw unreadable()
        return bytes
    }

    private suspend fun write(path: String, bytes: ByteArray, exact: Boolean) {
        val input =
            jsonOf(
                "cwd" to cwd,
                "relativePath" to path,
                "contents" to if (exact) Base64.getEncoder().encodeToString(bytes) else utf8(bytes),
                "encoding" to "base64".takeIf { exact },
            )
        call("projects.writeFile", input, writing = true)
    }

    private suspend fun call(tag: String, input: JSONObject, writing: Boolean = false): JSONObject =
        try {
            session().call(tag, input) as? JSONObject ?: throw unreadable()
        } catch (error: CancellationException) {
            throw error
        } catch (error: RpcException) {
            val kind =
                if (error.tag == "EnvironmentAuthorizationError") {
                    T3Exception.Kind.PERMISSION
                } else T3Exception.Kind.REJECTED
            val about = input.str("relativePath") ?: input.str("directoryPath")
            throw T3Exception(
                kind,
                text(
                    "Il computer ha rifiutato l'operazione",
                    "The computer refused the operation",
                ) + (about?.let { " (\"$it\")" } ?: "") + ": ${error.message}",
                error,
            )
        } catch (error: SocketClosedException) {
            throw T3Exception(
                if (writing) T3Exception.Kind.UNCONFIRMED else T3Exception.Kind.OFFLINE,
                if (writing) {
                    text(
                        "Connessione persa. Controlla la destinazione prima di riprovare.",
                        "The connection dropped. Check the destination before trying again.",
                    )
                } else text("Connessione persa.", "The connection dropped."),
                error,
            )
        }

    /** Refuses anything that could leave the project or reach into Git's own files. */
    private fun checkPath(path: String) {
        val safe =
            path.length <= MAX_PATH_LENGTH &&
                '\\' !in path &&
                '\u0000' !in path &&
                !path.startsWith("~") &&
                !DRIVE.containsMatchIn(path) &&
                path.split('/').all { segment ->
                    // NTFS reaches .git through trailing dots and spaces, streams and GIT~1.
                    val name = segment.substringBefore(':').trimEnd('.', ' ')
                    segment.isNotEmpty() &&
                        segment != "." &&
                        segment != ".." &&
                        !name.equals(".git", true) &&
                        !name.equals("git~1", true)
                }
        if (!safe) throw invalid("Percorso non valido: \"$path\".", "Invalid path: \"$path\".")
    }

    private fun utf8(bytes: ByteArray): String? =
        if (0.toByte() in bytes) null
        else
            try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (error: CharacterCodingException) {
                null
            }

    private fun tooLarge(path: String, limit: Long = MAX_READ_BYTES) =
        rejected(
            "\"$path\" supera il limite di ${limit/1048576} MB per la copia.",
            "\"$path\" is over the ${limit/1048576} MB copy limit.",
        )

    private fun outdated() =
        T3Exception(
            T3Exception.Kind.INCOMPATIBLE,
            text(
                "Aggiorna T3 Code sul computer per gestire questi file.",
                "Update T3 Code on the computer to manage these files.",
            ),
        )

    private fun unreadable() =
        rejected(
            "Il computer ha inviato dati non leggibili.",
            "The computer sent something unreadable.",
        )

    private fun invalid(it: String, en: String) =
        T3Exception(T3Exception.Kind.INVALID_INPUT, text(it, en))

    private fun rejected(it: String, en: String) =
        T3Exception(T3Exception.Kind.REJECTED, text(it, en))

    private fun text(it: String, en: String) = if (Locale.getDefault().language == "it") it else en

    private companion object {
        const val MAX_READ_BYTES = 1024L * 1024
        // Base64 of this stays under the 16 MiB OkHttp queues on a socket before closing it.
        const val MAX_UPLOAD_BYTES = 8 * 1024 * 1024
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
        const val MAX_ENTRIES = 2_000
        const val MAX_PATH_LENGTH = 4_096
        const val METADATA_BATCH = 64
        val DRIVE = Regex("^[A-Za-z]:")
    }
}
