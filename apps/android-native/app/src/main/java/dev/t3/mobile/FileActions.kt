@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.t3.mobile

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.t3.mobile.net.WorkspaceFiles
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.*

internal const val UPLOAD_LIMIT = 8 * 1024 * 1024

internal fun InputStream.uploadBytes(): ByteArray {
    val buffer = ByteArray(65536)
    val output = ByteArrayOutputStream()
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(output.size() + count <= UPLOAD_LIMIT) {
            tr("File oltre il limite di 8 MB.", "File exceeds 8 MB.")
        }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal data class FileEntry(val path: String, val directory: Boolean) {
    val name
        get() = path.substringAfterLast('/')
}

internal fun childPath(directory: String, name: String): String {
    require(
        name.isNotBlank() &&
            name != "." &&
            name != ".." &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }
    ) {
        tr("Inserisci un nome valido, senza separatori.", "Enter a valid name without separators.")
    }
    return if (directory.isEmpty()) name else "$directory/$name"
}

private enum class Action {
    PASTE,
    NEW,
    UPLOAD,
}

@Composable
internal fun FileActions(
    files: WorkspaceFiles,
    path: String,
    file: Boolean,
    selected: FileEntry?,
    select: (FileEntry?) -> Unit,
    busy: Boolean,
    setBusy: (Boolean) -> Unit,
    refresh: () -> Unit,
    report: (String) -> Unit,
    onFailure: (String) -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val systemClipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copiedPath by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedDirectory by rememberSaveable { mutableStateOf(false) }
    val copied = copiedPath?.let { FileEntry(it, copiedDirectory) }
    var pendingPath by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDirectory by rememberSaveable { mutableStateOf(false) }
    var uploadUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var action by remember { mutableStateOf<Action?>(null) }
    var name by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    fun transfer(success: String, write: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        setBusy(true)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                report(success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e.message ?: tr("Trasferimento non riuscito", "Transfer failed"))
            } finally {
                setBusy(false)
                if (write) refresh()
            }
        }
    }
    val save =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream")
        ) { uri ->
            val source = pendingPath
            val folder = pendingDirectory
            pendingPath = null
            if (uri != null && source != null)
                transfer(tr("Download completato", "Download complete")) {
                    try {
                        val out =
                            resolver.openOutputStream(uri, "wt")
                                ?: error(
                                    tr("Destinazione non disponibile", "Destination unavailable")
                                )
                        out.use { files.download(source, folder, it) }
                    } catch (e: Exception) {
                        // ACTION_CREATE_DOCUMENT creates a fresh destination, never an existing
                        // document.
                        runCatching {
                            android.provider.DocumentsContract.deleteDocument(resolver, uri)
                        }
                        throw e
                    }
                }
        }
    fun download(entry: FileEntry) {
        pendingPath = entry.path
        pendingDirectory = entry.directory
        save.launch(entry.name + if (entry.directory) ".zip" else "")
    }
    val upload =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    uploadUri = uri
                    name =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                resolver
                                    .query(
                                        uri,
                                        arrayOf(OpenableColumns.DISPLAY_NAME),
                                        null,
                                        null,
                                        null,
                                    )
                                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                            }
                                .getOrNull() ?: ""
                        }
                    action = Action.UPLOAD
                }
        }
    fun copyText(value: String) {
        scope.launch {
            systemClipboard.setClipEntry(
                ClipEntry(android.content.ClipData.newPlainText("Cadenza", value))
            )
            report(tr("Copiato", "Copied"))
        }
    }
    if (!file) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledTonalButton(
                {
                    name = ""
                    body = ""
                    folder = ""
                    action = Action.NEW
                },
                Modifier.weight(1f),
                enabled = !busy,
                contentPadding = PaddingValues(8.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.NoteAdd, null, Modifier.size(19.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Nuovo file", "New file"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                { upload.launch(arrayOf("*/*")) },
                Modifier.weight(1f),
                enabled = !busy,
                contentPadding = PaddingValues(8.dp),
            ) {
                Icon(Icons.Rounded.UploadFile, null, Modifier.size(19.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Carica", "Upload"))
            }
        }
        if (copied != null) {
            Surface(color = colors.primaryContainer, shape = RoundedCornerShape(18.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        copied.name,
                        Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = type.bodySmall,
                    )
                    TextButton(
                        {
                            name = copied.name
                            action = Action.PASTE
                        },
                        enabled = !busy,
                    ) {
                        Icon(Icons.Rounded.ContentPaste, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(tr("Incolla", "Paste"))
                    }
                    IconButton({ copiedPath = null }, enabled = !busy) {
                        Icon(Icons.Rounded.Close, tr("Svuota appunti", "Clear selection"))
                    }
                }
            }
        }
    }
    if (selected != null && !busy) {
        ModalBottomSheet(
            { select(null) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    selected.name,
                    Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                    style = type.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                @Composable
                fun option(icon: ImageVector, label: String, click: () -> Unit) {
                    Surface(
                        {
                            select(null)
                            click()
                        },
                        Modifier.fillMaxWidth(),
                        color = colors.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(icon, null, tint = colors.primary)
                            Text(label)
                        }
                    }
                }
                option(
                    Icons.Rounded.ContentCopy,
                    if (selected.directory) tr("Copia cartella", "Copy folder")
                    else tr("Copia file", "Copy file"),
                ) {
                    copiedPath = selected.path
                    copiedDirectory = selected.directory
                    report(
                        tr(
                            "Apri la destinazione e tocca Incolla.",
                            "Open the destination and tap Paste.",
                        )
                    )
                }
                option(
                    Icons.Rounded.Download,
                    if (selected.directory) tr("Scarica in ZIP", "Download ZIP")
                    else tr("Scarica", "Download"),
                ) {
                    download(selected)
                }
                option(Icons.Rounded.Link, tr("Copia percorso relativo", "Copy relative path")) {
                    copyText(selected.path)
                }
                option(Icons.Rounded.TextFields, tr("Copia nome", "Copy name")) {
                    copyText(selected.name)
                }
            }
        }
    }
    action?.let { operation ->
        val title =
            when (operation) {
                Action.NEW -> tr("Nuovo file", "New file")
                Action.PASTE -> tr("Incolla", "Paste")
                Action.UPLOAD -> tr("Carica", "Upload")
            }
        val destination = runCatching {
            val parent =
                if (operation == Action.NEW && folder.isNotEmpty()) childPath(path, folder)
                else path
            childPath(parent, name)
        }
            .getOrNull()
        val from = copied?.path
        val conflict =
            operation == Action.PASTE &&
                from != null &&
                destination != null &&
                (destination.equals(from, true) || destination.startsWith("$from/", true))
        AlertDialog(
            { action = null },
            title = { Text(title) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("/$path", color = colors.onSurfaceVariant, style = type.bodySmall)
                    if (operation == Action.NEW)
                        OutlinedTextField(
                            folder,
                            { folder = it },
                            singleLine = true,
                            label = {
                                Text(tr("Sottocartella (facoltativa)", "Subfolder (optional)"))
                            },
                            supportingText = {
                                Text(
                                    tr(
                                        "Se manca, verrà creata con il file.",
                                        "Created with the file if missing.",
                                    )
                                )
                            },
                        )
                    OutlinedTextField(
                        name,
                        { name = it },
                        singleLine = true,
                        label = { Text(tr("Nome", "Name")) },
                        isError = conflict || name.isNotEmpty() && destination == null,
                    )
                    if (conflict)
                        Text(
                            tr(
                                "Cambia nome o scegli un’altra cartella.",
                                "Change the name or pick another folder.",
                            ),
                            color = colors.error,
                        )
                    if (operation == Action.NEW)
                        OutlinedTextField(
                            body,
                            { body = it },
                            minLines = 3,
                            maxLines = 7,
                            placeholder = {
                                Text(tr("Scrivi o incolla del testo", "Type or paste text"))
                            },
                        )
                }
            },
            confirmButton = {
                Button(
                    {
                        val dest = destination ?: return@Button
                        val uri = uploadUri
                        val text = body
                        action = null
                        transfer(tr("Salvato", "Saved") + " · " + dest, true) {
                            when (operation) {
                                Action.PASTE -> {
                                    val entry = requireNotNull(copied)
                                    files.copy(entry.path, entry.directory, dest)
                                }
                                Action.NEW -> files.create(dest, text.toByteArray())
                                Action.UPLOAD -> {
                                    val bytes =
                                        resolver.openInputStream(requireNotNull(uri))?.use {
                                            it.uploadBytes()
                                        } ?: error(tr("File non disponibile", "File unavailable"))
                                    files.create(dest, bytes)
                                }
                            }
                        }
                    },
                    enabled = destination != null && !conflict && !busy,
                ) {
                    Text(title)
                }
            },
            dismissButton = { TextButton({ action = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
}
