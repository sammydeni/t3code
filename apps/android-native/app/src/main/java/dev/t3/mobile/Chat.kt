@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.t3.mobile

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    val cwd = row?.worktreePath ?: shell?.projects?.find { it.id == row?.projectId }?.workspaceRoot
    val connection by client.connection.collectAsStateWithLifecycle()
    val activeServer by client.activeServerId.collectAsStateWithLifecycle()
    val draftKey = "$activeServer/${id ?: project?.id}"
    val draft = session.drafts[draftKey].orEmpty()
    fun edit(text: String) {
        session.drafts[draftKey] = text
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
    var options by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(RuntimeMode.SUPERVISED) }
    var plan by remember { mutableStateOf(InteractionMode.DEFAULT) }
    var delivery by remember { mutableStateOf(Delivery.AUTO) }
    var branch by remember { mutableStateOf("") }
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
    if (panel != null && row != null && cwd != null) {
        WorkspacePanel(client, row, cwd, requireNotNull(panel)) { panel = null }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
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
            if (row != null)
                Box {
                    Glyph(Icons.Rounded.MoreVert, tr("Azioni", "Actions")) { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        if (cwd != null) {
                            DropdownMenuItem(
                                { Text(tr("File del progetto", "Project files")) },
                                {
                                    menu = false
                                    panel = Panel.FILES
                                },
                            )
                            DropdownMenuItem(
                                { Text(tr("Modifiche Git", "Git changes")) },
                                {
                                    menu = false
                                    panel = Panel.DIFF
                                },
                            )
                            DropdownMenuItem(
                                { Text(tr("Terminale", "Terminal")) },
                                {
                                    menu = false
                                    panel = Panel.TERMINAL
                                },
                            )
                        }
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
        if (detail?.working == true || sending) LinearProgressIndicator(Modifier.fillMaxWidth())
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
                items(detail.timeline.asReversed(), key = { it.id }) {
                    TimelineRow(it, open) { item -> client.loadToolOutput(id, item) }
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
                    draft,
                    ::edit,
                    Modifier.fillMaxWidth(),
                    maxLines = 5,
                    colors = fieldColors(),
                    placeholder = { Text(tr("Scrivi un messaggio…", "Message the agent…")) },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ picker.launch(arrayOf("*/*")) }, enabled = !sending) {
                        Icon(Icons.Rounded.AttachFile, tr("Allega", "Attach"))
                    }
                    TextButton(
                        { options = true },
                        Modifier.weight(1f),
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        Text(
                            model?.model ?: tr("Modello", "Model"),
                            Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Rounded.ExpandMore, tr("Opzioni", "Options"))
                    }
                    VoiceControls(!sending, { edit(draft.appendSpeech(it)) }, session::report)
                    Spacer(Modifier.width(4.dp))
                    if (detail?.working == true && draft.isBlank() && attachments.isEmpty()) {
                        FilledIconButton({ session.runAction { client.stop(detail.id) } }) {
                            Icon(Icons.Rounded.Stop, tr("Interrompi", "Stop"))
                        }
                    } else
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
                                                    else Workspace.NewWorktree(branch.trim())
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
                                                client.send(id, draft, delivery, selected, files)
                                                null
                                            }
                                        if (session.drafts[draftKey] == draft)
                                            session.drafts.remove(draftKey)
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
    if (options)
        ModalBottomSheet({ options = false }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                Heading(tr("Sessione", "Session"))
                val provider = providers.find { it.instanceId == model?.instanceId }
                if (provider?.supportsPlanMode == true) {
                    FilterChip(
                        (detail?.interactionMode ?: plan) == InteractionMode.PLAN,
                        {
                            val next =
                                if ((detail?.interactionMode ?: plan) == InteractionMode.PLAN)
                                    InteractionMode.DEFAULT
                                else InteractionMode.PLAN
                            if (id == null) plan = next
                            else session.runAction { client.setInteractionMode(id, next) }
                        },
                        { Text(tr("Pianifica", "Plan mode")) },
                    )
                }
                Text(tr("Permessi", "Permissions"), style = type.titleMedium)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    provider
                        ?.runtimeModes
                        .orEmpty()
                        .ifEmpty { RuntimeMode.entries }
                        .forEach { m ->
                            FilterChip(
                                (detail?.runtimeMode ?: mode) == m,
                                {
                                    if (id == null) mode = m
                                    else session.runAction { client.setRuntimeMode(id, m) }
                                },
                                { Text(m.wire) },
                            )
                        }
                }
                if (id == null)
                    OutlinedTextField(
                        branch,
                        { branch = it },
                        label = { Text(tr("Nuovo worktree dal ramo", "New worktree from branch")) },
                        singleLine = true,
                    )
                if (detail?.working == true)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Delivery.entries.forEach { d ->
                            FilterChip(delivery == d, { delivery = d }, { Text(d.name) })
                        }
                    }
                val currentModel = provider?.models?.find { it.slug == model?.model }
                if (model != null && currentModel != null)
                    currentModel.options.forEach { option ->
                        Text(option.label, Modifier.padding(top = 10.dp), style = type.titleMedium)
                        when (option) {
                            is ModelOption.Select ->
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    option.choices.forEach { c ->
                                        FilterChip(
                                            (model.options[option.id] ?: option.current) == c.id,
                                            {
                                                selected =
                                                    model.copy(
                                                        options =
                                                            model.options + (option.id to c.id)
                                                    )
                                            },
                                            { Text(c.label) },
                                        )
                                    }
                                }
                            is ModelOption.Toggle ->
                                Switch(
                                    (model.options[option.id] as? Boolean) ?: option.current,
                                    {
                                        selected =
                                            model.copy(options = model.options + (option.id to it))
                                    },
                                )
                        }
                    }
                providers.forEach { p ->
                    Text(p.name, Modifier.padding(top = 16.dp), style = type.titleMedium)
                    p.message?.let { Text(it, style = type.bodySmall) }
                    p.models.forEach { m ->
                        val choice = ModelChoice(p.instanceId, m.slug)
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = p.usable) {
                                selected = choice
                                options = false
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                model?.instanceId == p.instanceId && model.model == m.slug,
                                null,
                                enabled = p.usable,
                                modifier = Modifier.padding(14.dp),
                            )
                            Text(m.name)
                        }
                    }
                }
            }
        }
}
