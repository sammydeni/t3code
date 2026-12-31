package dev.t3.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.t3.mobile.net.*
import kotlinx.coroutines.*
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject

internal enum class Panel {
    FILES,
    DIFF,
    TERMINAL,
}

@Composable
internal fun WorkspacePanel(
    client: T3Client,
    thread: T3Thread?,
    cwd: String,
    panel: Panel,
    close: () -> Unit,
) {
    var path by rememberSaveable { mutableStateOf("") }
    var file by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var writable by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var newText by remember { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(emptyList<Pair<String, Boolean>>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var input by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val server = remember { client.activeServerId.value }
    var selected by remember { mutableStateOf<FileEntry?>(null) }
    var transferring by remember { mutableStateOf(false) }
    val context = LocalContext.current
    fun report(message: String) {
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }
    val files =
        remember(server, cwd) { server?.let { WorkspaceFiles(client as T3ClientImpl, it, cwd) } }
    fun rpc() = (client as T3ClientImpl).workspaceSession(server)
    fun terminal() = jsonOf("threadId" to requireNotNull(thread).id, "terminalId" to "cadenza")
    fun write(data: String) {
        scope.launch {
            try {
                rpc().call("terminal.write", terminal().put("data", data))
                if (data.endsWith("\r") && input == data.dropLast(1)) input = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message
            }
        }
    }
    fun back() {
        if (saving || transferring) return
        if (editing) {
            if (newText != output) discard = true else editing = false
            return
        }
        if (path.isBlank()) close()
        else {
            path = path.substringBeforeLast('/', "")
            file = false
        }
    }
    BackHandler { back() }
    LaunchedEffect(path, reload) {
        writable = false
        loading = true
        output = ""
        error = null
        entries = emptyList()
        try {
            val payload = jsonOf("cwd" to cwd)
            when (panel) {
                Panel.FILES ->
                    if (file) {
                        val result =
                            rpc().call("projects.readFile", payload.put("relativePath", path))
                                as JSONObject
                        writable =
                            !result.optBoolean("truncated") &&
                                !result.optBoolean("readOnly") &&
                                result.getInt("byteLength") <= 524288
                        output =
                            result.getString("contents") +
                                if (result.optBoolean("truncated")) "\n[…]" else ""
                    } else {
                        val result =
                            rpc().call("projects.listEntries", payload.put("directoryPath", path))
                                as JSONObject
                        entries =
                            result
                                .getJSONArray("entries")
                                .objects()
                                .map {
                                    it.getString("path") to (it.getString("kind") == "directory")
                                }
                                .sortedByDescending { it.second }
                    }
                Panel.DIFF -> {
                    val result =
                        rpc()
                            .call(
                                "review.getDiffPreview",
                                payload.put("sourceKind", "working-tree"),
                            ) as JSONObject
                    output =
                        result
                            .getJSONArray("sources")
                            .objects()
                            .joinToString("\n") { it.getString("diff") }
                            .ifBlank { tr("Nessuna modifica", "No changes") }
                }
                Panel.TERMINAL -> {
                    running = false
                    val request =
                        terminal()
                            .put("cwd", cwd)
                            .put("maxHistoryBytes", 65536)
                            .put("cols", 80)
                            .put("rows", 30)
                    thread?.worktreePath?.let { request.put("worktreePath", it) }
                    rpc().stream("terminal.attach", request).collect { batch ->
                        loading = false
                        for (event in batch) when (event.optString("type")) {
                            "snapshot",
                            "restarted" -> {
                                val snapshot = event.getJSONObject("snapshot")
                                output = snapshot.optString("history")
                                running = snapshot.optString("status") == "running"
                            }
                            "output" -> {
                                running = true
                                output = (output + event.optString("data")).takeLast(65536)
                            }
                            "cleared" -> output = ""
                            "exited",
                            "closed" -> running = false
                            "error" -> error = event.optString("message")
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "RPC"
        } finally {
            loading = false
            running = false
        }
    }
    if (discard)
        AlertDialog(
            { discard = false },
            title = { Text(tr("Scartare le modifiche?", "Discard changes?")) },
            confirmButton = {
                TextButton({
                    editing = false
                    discard = false
                    error = null
                }) {
                    Text(tr("Scarta", "Discard"))
                }
            },
            dismissButton = {
                TextButton({ discard = false }) {
                    Text(tr("Continua a modificare", "Keep editing"))
                }
            },
        )
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.AutoMirrored.Rounded.ArrowBack, tr("Indietro", "Back"), ::back)
            Text(
                path.ifBlank {
                    when (panel) {
                        Panel.FILES -> "File"
                        Panel.DIFF -> tr("Modifiche", "Changes")
                        Panel.TERMINAL -> tr("Terminale", "Terminal")
                    }
                },
                Modifier.weight(1f),
                style = type.titleMedium,
                maxLines = 2,
            )
            if (editing) {
                Button(
                    {
                        saving = true
                        error = null
                        scope.launch {
                            try {
                                val current =
                                    rpc()
                                        .call(
                                            "projects.readFile",
                                            jsonOf("cwd" to cwd, "relativePath" to path),
                                        ) as JSONObject
                                check(
                                    !current.optBoolean("truncated") &&
                                        !current.optBoolean("readOnly") &&
                                        current.getString("contents") == output
                                ) {
                                    tr(
                                        "File cambiato sul computer. Copia le modifiche e ricarica.",
                                        "The file changed on the host. Copy your edits and reload.",
                                    )
                                }
                                rpc()
                                    .call(
                                        "projects.writeFile",
                                        fileWrite(cwd, path, output, newText),
                                    )
                                output = newText
                                editing = false
                                reload++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: tr("Salvataggio non riuscito", "Save failed")
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving && newText != output,
                ) {
                    Text(tr("Salva", "Save"))
                }
            } else {
                if (writable && file && !transferring)
                    Glyph(Icons.Rounded.Edit, tr("Modifica", "Edit")) {
                        newText = output
                        editing = true
                    }
                if (file && files != null)
                    IconButton({ selected = FileEntry(path, false) }, enabled = !transferring) {
                        Icon(Icons.Rounded.MoreVert, tr("Azioni file", "File actions"))
                    }
                IconButton({ reload++ }, enabled = !transferring) {
                    Icon(Icons.Rounded.Refresh, tr("Aggiorna", "Refresh"))
                }
            }
        }
        if (panel == Panel.FILES && files != null && !editing) {
            FileActions(
                files,
                path,
                file,
                selected,
                { selected = it },
                transferring,
                { transferring = it },
                { reload++ },
                ::report,
                ::report,
            )
        }
        if (loading || transferring) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = colors.error) }
        if (editing) {
            TextField(
                newText,
                { newText = it },
                Modifier.fillMaxWidth().weight(1f),
                readOnly = saving,
                textStyle = type.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                colors = fieldColors(),
            )
        } else if (panel == Panel.FILES && !file)
            LazyColumn(Modifier.weight(1f)) {
                if (entries.isEmpty() && !loading && error == null)
                    item {
                        Text(
                            tr("Cartella vuota", "Empty folder"),
                            Modifier.padding(16.dp),
                            color = colors.onSurfaceVariant,
                        )
                    }
                items(entries, key = { it.first }) { (name, folder) ->
                    val entry = FileEntry(name, folder)
                    ListItem(
                        { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        Modifier.combinedClickable(
                            enabled = !transferring,
                            onClick = {
                                path = name
                                file = !folder
                            },
                            onLongClick = { selected = entry },
                        ),
                        trailingContent = {
                            IconButton({ selected = entry }, enabled = !transferring) {
                                Icon(
                                    Icons.Rounded.MoreVert,
                                    tr("Azioni", "Actions") + " · " + entry.name,
                                )
                            }
                        },
                        leadingContent = {
                            Icon(
                                if (folder) Icons.Rounded.Folder else Icons.Rounded.Description,
                                null,
                                tint = colors.primary,
                            )
                        },
                    )
                }
            }
        else {
            val scroll = rememberScrollState()
            if (panel == Panel.TERMINAL)
                LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
            val text =
                remember(output) { if (panel == Panel.TERMINAL) cleanTerminal(output) else output }
            val palette = colors
            val styled =
                remember(text, palette, panel) {
                    buildAnnotatedString {
                        if (panel != Panel.DIFF) append(text)
                        else
                            text.lineSequence().forEach { line ->
                                val color =
                                    when {
                                        line.startsWith("+") -> palette.onSecondaryContainer
                                        line.startsWith("-") -> palette.error
                                        line.startsWith("@@") || line.startsWith("diff ") ->
                                            palette.primary
                                        else -> palette.onSurface
                                    }
                                withStyle(SpanStyle(color = color)) { appendLine(line) }
                            }
                    }
                }
            SelectionContainer(
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .horizontalScroll(rememberScrollState())
            ) {
                Text(
                    styled,
                    fontFamily = FontFamily.Monospace,
                    style = type.bodySmall,
                    softWrap = false,
                )
            }
        }
        if (panel == Panel.TERMINAL)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ write("\u0003") }, enabled = running) { Text("Ctrl C") }
                OutlinedTextField(
                    input,
                    { input = it },
                    Modifier.weight(1f),
                    enabled = running,
                    singleLine = true,
                    textStyle = type.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
                IconButton({ write(input + "\r") }, enabled = running) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardReturn, tr("Esegui", "Run"))
                }
            }
    }
}

private val escape = Regex("""\x1B(?:\][^\x07\x1B]*(?:\x07|\x1B\\)|\[[0-?]*[ -/]*[@-~]|[@-_])""")

internal fun cleanTerminal(value: String) =
    escape.replace(value, "").replace("\r\n", "\n").replace("\r", "")

internal fun fileWrite(cwd: String, path: String, original: String, updated: String) =
    jsonOf(
        "cwd" to cwd,
        "relativePath" to path,
        "contents" to updated,
        "ifRevisions" to
            JSONArray().put("${original.length}:${original.encodeUtf8().sha256().hex()}"),
    )
