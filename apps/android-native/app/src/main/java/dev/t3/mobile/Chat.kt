@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.t3.mobile

import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.t3.mobile.net.*
import kotlinx.coroutines.*

@Composable
fun Chat(
    client: T3Client,
    session: Session,
    id: String?,
    project: T3Project?,
    back: () -> Unit,
    open: (String) -> Unit,
) {
    val live by client.thread.collectAsStateWithLifecycle()
    val detail = live?.takeIf { it.id == id }
    val providers by client.providers.collectAsStateWithLifecycle()
    val shell by client.shell.collectAsStateWithLifecycle()
    val row = shell?.threads?.find { it.id == id }
    var panel by remember { mutableStateOf<Panel?>(null) }
    val cwd =
        row?.worktreePath
            ?: project?.workspaceRoot
            ?: shell?.projects?.find { it.id == row?.projectId }?.workspaceRoot
    val connection by client.connection.collectAsStateWithLifecycle()
    val activeServer by client.activeServerId.collectAsStateWithLifecycle()
    val draftKey = "$activeServer/${id ?: project?.id}"
    val draft = session.drafts[draftKey].orEmpty()
    var field by
        remember(draftKey) { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    var partial by remember { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    fun setField(value: TextFieldValue) {
        field = value
        session.drafts[draftKey] = value.text
    }
    fun edit(text: String) = setField(TextFieldValue(text, TextRange(text.length)))
    var options by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun showOptions() {
        if (recording) return
        focus.clearFocus()
        options = true
    }
    var selected by remember { mutableStateOf<ModelChoice?>(null) }
    val model =
        selected
            ?: detail?.model
            ?: row?.model
            ?: project?.defaultModel
            ?: providers.firstNotNullOfOrNull { p ->
                if (!p.usable) null
                else
                    (p.models.find { it.isDefault } ?: p.models.firstOrNull())?.let {
                        ModelChoice(p.instanceId, it.slug)
                    }
            }
    var tools by remember { mutableStateOf(false) }
    BackHandler(tools) { tools = false }
    var menu by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf(false) }
    var term by remember { mutableStateOf("") }
    var archive by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(RuntimeMode.SUPERVISED) }
    var plan by remember { mutableStateOf(InteractionMode.DEFAULT) }
    var delivery by remember { mutableStateOf(Delivery.AUTO) }
    var branch by remember { mutableStateOf("") }
    var fromOrigin by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val currentScreen = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    DisposableEffect(Unit) { onDispose { currentScreen.set(false) } }
    val attachments = remember { mutableStateListOf<T3Attachment>() }
    val resolver = LocalContext.current.contentResolver
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                sending = true
                session.runAction {
                    try {
                        val file =
                            withContext(Dispatchers.IO) {
                                val name =
                                    resolver
                                        .query(
                                            uri,
                                            arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null,
                                            null,
                                            null,
                                        )
                                        ?.use {
                                            if (it.moveToFirst()) it.getString(0) else null
                                        } ?: "file"
                                val mime = resolver.getType(uri) ?: "application/octet-stream"
                                val limit =
                                    (if (mime.startsWith("image/")) 10 else 50) * 1024 * 1024
                                val data = java.io.ByteArrayOutputStream()
                                requireNotNull(resolver.openInputStream(uri)).use { input ->
                                    val buffer = ByteArray(65536)
                                    while (true) {
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        require(data.size() + n <= limit) {
                                            tr("File troppo grande", "File too large")
                                        }
                                        data.write(buffer, 0, n)
                                    }
                                }
                                client.upload(name, mime, data.toByteArray())
                            }
                        attachments.add(file)
                    } finally {
                        sending = false
                    }
                }
            }
        }
    val scroll = rememberLazyListState()
    LaunchedEffect(detail?.loaded) {
        if (id != null && detail?.loaded == true) session.runAction { client.markRead(id) }
    }
    if (panel != null && cwd != null && (panel != Panel.TERMINAL || row != null)) {
        WorkspacePanel(client, row, cwd, requireNotNull(panel)) { panel = null }
        return
    }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().then(if (options) Modifier.clearAndSetSemantics {} else Modifier)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(Icons.AutoMirrored.Rounded.ArrowBack, tr("Indietro", "Back"), back)
                Column(Modifier.weight(1f)) {
                    Text(
                        detail?.title ?: row?.title ?: project?.title.orEmpty(),
                        style = type.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = row?.branch ?: project?.workspaceRoot
                    if (subtitle != null)
                        Text(
                            subtitle,
                            style = type.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
                if (cwd != null)
                    Glyph(
                        if (tools) Icons.Rounded.Close else Icons.Rounded.FolderOpen,
                        tr("Strumenti progetto", "Project tools"),
                    ) {
                        tools = !tools
                    }
                Glyph(Icons.Rounded.Tune, tr("Sessione", "Session")) { showOptions() }
                if (row != null)
                    Box {
                        Glyph(Icons.Rounded.MoreVert, tr("Azioni", "Actions")) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(
                                { Text(tr("Cerca nella chat", "Search conversation")) },
                                {
                                    menu = false
                                    find = true
                                },
                                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                            )
                            DropdownMenuItem(
                                { Text(tr("Archivia", "Archive")) },
                                {
                                    menu = false
                                    archive = true
                                },
                                leadingIcon = { Icon(Icons.Rounded.Archive, null) },
                            )
                            DropdownMenuItem(
                                { Text(tr("Rinomina", "Rename")) },
                                {
                                    menu = false
                                    rename = true
                                },
                            )
                            DropdownMenuItem(
                                {
                                    Text(
                                        if (row.pinned) tr("Rimuovi dai preferiti", "Unpin")
                                        else tr("Fissa", "Pin")
                                    )
                                },
                                {
                                    menu = false
                                    session.runAction { client.setPinned(row.id, !row.pinned) }
                                },
                            )
                            DropdownMenuItem(
                                {
                                    Text(
                                        if (row.settled) tr("Riapri", "Reopen")
                                        else tr("Concludi", "Settle")
                                    )
                                },
                                {
                                    menu = false
                                    session.runAction { client.setSettled(row.id, !row.settled) }
                                },
                            )
                        }
                    }
            }
            AnimatedVisibility(
                tools && cwd != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    listOf(
                            Triple(Panel.FILES, Icons.Rounded.Folder, "File"),
                            Triple(
                                Panel.TERMINAL,
                                Icons.Rounded.Terminal,
                                tr("Terminale", "Terminal"),
                            ),
                            Triple(Panel.DIFF, Icons.Rounded.AccountTree, "Git"),
                        )
                        .forEach { (kind, image, name) ->
                            Surface(
                                {
                                    if (kind == Panel.TERMINAL && row == null) {
                                        session.report(
                                            tr(
                                                "Invia il primo messaggio per aprire il terminale della chat.",
                                                "Send a first message to open this chat’s terminal.",
                                            )
                                        )
                                    } else {
                                        panel = kind
                                        tools = false
                                    }
                                },
                                Modifier.weight(1f),
                                shape = RoundedCornerShape(20.dp),
                                color = colors.surfaceContainerHigh,
                            ) {
                                Column(
                                    Modifier.padding(vertical = 11.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(image, null, tint = colors.primary)
                                    Text(
                                        name,
                                        style = type.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                }
            }
            if (find)
                TextField(
                    term,
                    { term = it },
                    Modifier.fillMaxWidth().padding(8.dp),
                    shape = pill,
                    colors = fieldColors(),
                    placeholder = {
                        Text(tr("Cerca nei messaggi caricati", "Search loaded messages"))
                    },
                    singleLine = true,
                    trailingIcon = {
                        Glyph(Icons.Rounded.Close, tr("Chiudi", "Close")) {
                            find = false
                            term = ""
                        }
                    },
                )
            if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (id == null) {
                Column(
                    Modifier.weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(26.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Mark(60.dp)
                    Spacer(Modifier.height(20.dp))
                    Heading(tr("Da dove iniziamo?", "Where shall we start?"))
                    Text(
                        tr(
                            "Scrivi o detta una richiesta per il progetto ",
                            "Type or dictate a request for ",
                        ) + project?.title.orEmpty() + ".",
                        color = colors.onSurfaceVariant,
                    )
                }
            } else if (detail?.loaded != true) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (detail?.error != null) Text(detail.error) else CircularProgressIndicator()
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    state = scroll,
                    reverseLayout = true,
                    contentPadding = PaddingValues(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
                ) {
                    if (detail.approvals.isNotEmpty() || detail.questions.isNotEmpty())
                        item("requests") {
                            Column { Requests(detail, client, session) }
                        }
                    items(detail.queued, key = { "queued-" + it.runId }) { q ->
                        ListItem(
                            { Text(q.text) },
                            trailingContent = {
                                Row {
                                    Glyph(Icons.Rounded.PlayArrow, tr("Avvia", "Start")) {
                                        session.runAction { client.startQueued(id, q.runId) }
                                    }
                                    Glyph(Icons.Rounded.Close, tr("Annulla", "Cancel")) {
                                        session.runAction { client.cancelQueued(id, q.runId) }
                                    }
                                }
                            },
                        )
                    }
                    if (term.isBlank() && !detail.stale && connection is T3Connection.Connected)
                        detail.activityLabel?.let { label ->
                            item("current-activity") {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        if (label == "Thinking") Icons.Rounded.Psychology
                                        else Icons.Rounded.Terminal,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = colors.onSurfaceVariant,
                                    )
                                    Text(
                                        label,
                                        style = type.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    val matches =
                        if (term.isBlank()) detail.timeline.asReversed()
                        else
                            detail.timeline.asReversed().filter {
                                it.searchText().contains(term, true)
                            }
                    if (matches.isEmpty() && (!detail.working || term.isNotBlank()))
                        item("empty-state") {
                            Text(
                                if (term.isBlank())
                                    tr("Scrivi il primo messaggio", "Write the first message")
                                else
                                    tr(
                                        "Nessun risultato nei messaggi caricati",
                                        "No matches in loaded messages",
                                    ),
                                color = colors.onSurfaceVariant,
                            )
                        }
                    items(
                        matches,
                        key = { it.id },
                    ) {
                        TimelineRow(
                            it,
                            open,
                            { text -> edit(if (draft.isBlank()) text else draft + "\n" + text) },
                        ) { item ->
                            client.loadToolOutput(id, item)
                        }
                    }
                    if (detail.hasMoreHistory)
                        item("more") {
                            TextButton({ session.runAction { client.loadMoreHistory() } }) {
                                Text(tr("Carica precedenti", "Load earlier"))
                            }
                        }
                }
            }
            Surface(
                Modifier.fillMaxWidth().padding(10.dp),
                shape = RoundedCornerShape(30.dp),
                color = colors.surfaceContainer,
            ) {
                Column(Modifier.padding(6.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        attachments.forEach { file ->
                            InputChip(
                                true,
                                { attachments.remove(file) },
                                { Text(file.name) },
                                trailingIcon = { Icon(Icons.Rounded.Close, null) },
                            )
                        }
                        if (!session.drafts["offline"].isNullOrBlank()) {
                            AssistChip(
                                { edit(draft.appendSpeech(session.drafts["offline"].orEmpty())) },
                                { Text(tr("Inserisci bozza", "Insert draft")) },
                            )
                        }
                    }
                    TextField(
                        if (recording) field.withSpeech(partial) else field,
                        { if (!recording) setField(it) },
                        Modifier.fillMaxWidth(),
                        readOnly = recording,
                        maxLines = 5,
                        colors = fieldColors(),
                        placeholder = { Text(tr("Scrivi un messaggio…", "Message the agent…")) },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!recording)
                            IconButton({ picker.launch(arrayOf("*/*")) }, enabled = !sending) {
                                Icon(Icons.Rounded.AttachFile, tr("Allega", "Attach"))
                            }
                        if (recording)
                            Row(
                                Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Beats()
                            }
                        else
                            TextButton(
                                { showOptions() },
                                Modifier.weight(1f),
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text(
                                    providers
                                        .find { it.instanceId == model?.instanceId }
                                        ?.models
                                        ?.find { it.slug == model?.model }
                                        ?.name ?: model?.model ?: tr("Modello", "Model"),
                                    Modifier.weight(1f, fill = false),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(Icons.Rounded.ExpandMore, tr("Opzioni", "Options"))
                            }
                        VoiceControls(
                            !sending,
                            { setField(field.withSpeech(it)) },
                            session::report,
                            preview = { partial = it },
                            listening = {
                                recording = it
                                if (it) focus.clearFocus()
                            },
                        )
                        Spacer(Modifier.width(4.dp))
                        if (detail?.working == true) {
                            FilledIconButton({ session.runAction { client.stop(detail.id) } }) {
                                Icon(Icons.Rounded.Stop, tr("Interrompi", "Stop"))
                            }
                        }
                        if (
                            !recording &&
                                (detail?.working != true ||
                                    draft.isNotBlank() ||
                                    attachments.isNotEmpty())
                        )
                            FilledIconButton(
                                {
                                    sending = true
                                    val files = attachments.toList()
                                    session.runAction {
                                        try {
                                            val newId =
                                                if (id == null) {
                                                    val workspace =
                                                        if (branch.isBlank()) Workspace.ProjectRoot
                                                        else
                                                            Workspace.NewWorktree(
                                                                branch.trim(),
                                                                fromOrigin,
                                                            )
                                                    client.startThread(
                                                        NewThread(
                                                            requireNotNull(project).id,
                                                            draft,
                                                            requireNotNull(model),
                                                            runtimeMode = mode,
                                                            interactionMode = plan,
                                                            workspace = workspace,
                                                            attachments = files,
                                                        )
                                                    )
                                                } else {
                                                    client.send(
                                                        id,
                                                        draft,
                                                        delivery,
                                                        selected,
                                                        files,
                                                    )
                                                    null
                                                }
                                            if (session.drafts[draftKey] == draft) {
                                                session.drafts.remove(draftKey)
                                                field = TextFieldValue()
                                            }
                                            attachments.clear()
                                            if (currentScreen.get()) {
                                                if (newId != null) open(newId)
                                                else scroll.scrollToItem(0)
                                            }
                                        } finally {
                                            sending = false
                                        }
                                    }
                                },
                                enabled =
                                    !sending &&
                                        (draft.isNotBlank() || attachments.isNotEmpty()) &&
                                        connection is T3Connection.Connected &&
                                        (if (id == null) model != null && project != null
                                        else detail?.loaded == true && !detail.stale),
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, tr("Invia", "Send"))
                            }
                    }
                }
            }
        }
        if (archive && row != null)
            AlertDialog(
                { archive = false },
                title = { Text(tr("Archiviare la chat?", "Archive conversation?")) },
                text = { Text(row.title) },
                confirmButton = {
                    Button({
                        archive = false
                        session.runAction {
                            client.setArchived(row.id, true)
                            if (currentScreen.get()) back()
                        }
                    }) {
                        Text(tr("Archivia", "Archive"))
                    }
                },
                dismissButton = {
                    TextButton({ archive = false }) { Text(tr("Annulla", "Cancel")) }
                },
            )
        if (rename && row != null) {
            var title by remember { mutableStateOf(row.title) }
            AlertDialog(
                { rename = false },
                text = { OutlinedTextField(title, { title = it }) },
                confirmButton = {
                    Button(
                        {
                            rename = false
                            session.runAction { client.renameThread(row.id, title) }
                        },
                        enabled = title.isNotBlank(),
                    ) {
                        Text(tr("Salva", "Save"))
                    }
                },
            )
        }
        if (options) {
            val initial =
                SessionSettings(
                    model,
                    detail?.runtimeMode ?: row?.runtimeMode ?: mode,
                    detail?.interactionMode ?: row?.interactionMode ?: plan,
                    delivery,
                    branch,
                    fromOrigin,
                )
            SessionSheet(
                initial,
                providers,
                id == null,
                detail?.working == true,
                { options = false },
            ) { result ->
                if (id != null) {
                    if (result.model != initial.model && result.model != null)
                        client.setModel(id, result.model)
                    if (result.mode != initial.mode) client.setRuntimeMode(id, result.mode)
                    if (result.plan != initial.plan) client.setInteractionMode(id, result.plan)
                }
                selected = if (id == null) result.model else null
                mode = result.mode
                plan = result.plan
                delivery = result.delivery
                branch = result.branch
                fromOrigin = result.fromOrigin
            }
        }
    }
}

internal fun TextFieldValue.withSpeech(heard: String): TextFieldValue {
    val phrase = heard.trim()
    if (phrase.isEmpty()) return this
    val left = text.substring(0, selection.min)
    val right = text.substring(selection.max)
    val prefix =
        if (left.isNotEmpty() && !left.last().isWhitespace() && phrase.first() !in ",.!?;:") " "
        else ""
    val suffix =
        if (right.isNotEmpty() && !right.first().isWhitespace() && right.first() !in ",.!?;:") " "
        else ""
    val spoken = left + prefix + phrase
    return TextFieldValue(spoken + suffix + right, TextRange(spoken.length))
}

private fun TimelineItem.searchText() =
    when (this) {
        is TimelineItem.UserMessage -> text
        is TimelineItem.AssistantMessage -> text
        is TimelineItem.Reasoning -> text
        is TimelineItem.Plan -> markdown
        is TimelineItem.Todo -> steps.joinToString { it.text }
        is TimelineItem.Tool -> listOfNotNull(title, input, output, diff).joinToString()
        is TimelineItem.Notice -> text
    }
