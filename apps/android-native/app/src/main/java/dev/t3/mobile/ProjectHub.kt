package dev.t3.mobile

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.t3.mobile.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject

private data class Entry(
    val title: String,
    val subtitle: String,
    val time: Long = 0,
    val link: String? = null,
    val archiveId: String? = null,
    val task: JSONObject? = null,
)

private enum class HubPage(val title: String) {
    PR("Pull request"),
    ISSUES("Issue"),
    ARCHIVE(tr("Archivio", "Archive")),
    TASKS(tr("Attività", "Tasks")),
    WORKFLOWS("Workflow"),
}

@Composable
internal fun ProjectHub(
    client: T3ClientImpl,
    server: String,
    project: T3Project,
    session: Session,
    close: () -> Unit,
) {
    BackHandler { close() }
    val tools = remember(server) { ProjectTools(client, server) }
    val context = LocalContext.current
    var newTask by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(HubPage.PR) }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("open") }
    var reload by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf(emptyList<Entry>()) }
    var cursor by remember { mutableStateOf(emptyMap<String, String>()) }
    var next by remember { mutableStateOf(emptyMap<String, String>()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, JSONObject>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val isTracker = page == HubPage.PR || page == HubPage.ISSUES
    fun refresh() {
        cursor = emptyMap()
        reload++
    }
    fun change(action: suspend () -> Unit) {
        busy = true
        session.runAction {
            try {
                action()
                refresh()
            } finally {
                busy = false
            }
        }
    }
    if (newTask)
        TaskDialog(client, server, project) {
            newTask = false
            refresh()
        }
    LaunchedEffect(page, search, filter, reload, cursor) {
        loading = true
        error = null
        next = emptyMap()
        if (cursor.isEmpty()) rows = emptyList()
        try {
            if (search.isNotBlank()) delay(300)
            fun <T> read(result: ToolPage<T>, convert: (T) -> Entry): List<Entry> {
                next = result.nextCursors
                error = result.errors.takeIf { it.isNotEmpty() }?.joinToString("\n")
                return result.entries.map(convert)
            }
            val incoming =
                when (page) {
                    HubPage.PR ->
                        read(
                            tools.pullRequests(
                                project.id,
                                PullRequestFilter.entries.first { it.wire == filter },
                                search,
                                cursor,
                            )
                        ) {
                            Entry(
                                "#${it.number}  ${it.title}",
                                listOfNotNull(
                                        it.repository,
                                        it.author,
                                        it.state,
                                        it.checks,
                                        it.review,
                                    )
                                    .joinToString(" · "),
                                it.updatedAt,
                                it.url,
                            )
                        }
                    HubPage.ISSUES ->
                        read(
                            tools.issues(
                                project.id,
                                IssueFilter.entries.first { it.wire == filter },
                                search,
                                cursor,
                            )
                        ) {
                            Entry(
                                "${it.displayKey}  ${it.title}",
                                listOfNotNull(it.scope, it.author, it.stateName)
                                    .joinToString(" · "),
                                it.updatedAt,
                                it.url,
                            )
                        }
                    HubPage.ARCHIVE ->
                        tools.archivedThreads(project.id).map {
                            Entry(
                                it.thread.title,
                                it.thread.preview.orEmpty(),
                                it.archivedAt,
                                archiveId = it.thread.id,
                            )
                        }
                    HubPage.WORKFLOWS ->
                        tools.workflows().map {
                            Entry(it.name, "v${it.version} · " + it.triggers.joinToString())
                        }
                    HubPage.TASKS -> {
                        val data =
                            withTimeoutOrNull(15000) {
                                client
                                    .workspaceSession(server)
                                    .stream("scheduledTasks.subscribe", JSONObject())
                                    .first { it.isNotEmpty() }
                                    .first()
                            } ?: error(tr("Tempo scaduto", "Timed out"))
                        data
                            .arr("tasks")
                            .objects()
                            .filter { it.str("projectId") == project.id }
                            .map { task ->
                                val nextRun =
                                    task.time("nextRunAt")?.let {
                                        java.text.DateFormat.getDateTimeInstance()
                                            .format(java.util.Date(it))
                                    }
                                Entry(
                                    task.getString("title"),
                                    listOfNotNull(
                                            task.str("prompt"),
                                            nextRun,
                                            task.str("lastRunError"),
                                        )
                                        .joinToString("\n"),
                                    task = task,
                                )
                            }
                    }
                }
            rows = (rows + incoming).distinct().sortedByDescending { it.time }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: tr("Impossibile caricare", "Could not load")
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.AutoMirrored.Rounded.ArrowBack, tr("Indietro", "Back"), close)
            Text(project.title, Modifier.weight(1f), style = type.titleLarge)
            Glyph(Icons.Rounded.Refresh, tr("Aggiorna", "Refresh")) { refresh() }
        }
        Choices(HubPage.entries, page, { it.title }) {
            page = it
            search = ""
            filter = "open"
            cursor = emptyMap()
        }
        Spacer(Modifier.height(12.dp))
        if (isTracker) {
            TextField(
                search,
                {
                    search = it
                    cursor = emptyMap()
                },
                Modifier.fillMaxWidth(),
                placeholder = { Text(tr("Cerca", "Search")) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                singleLine = true,
                shape = pill,
                colors = fieldColors(),
            )
            Spacer(Modifier.height(10.dp))
            Choices(
                if (page == HubPage.PR) PullRequestFilter.entries.map { it.wire }
                else IssueFilter.entries.map { it.wire },
                filter,
                {
                    when (it) {
                        "open" -> tr("Aperte", "Open")
                        "closed" -> tr("Chiuse", "Closed")
                        "merged" -> tr("Unite", "Merged")
                        else -> tr("Tutte", "All")
                    }
                },
            ) {
                filter = it
                cursor = emptyMap()
            }
        }
        if (page == HubPage.TASKS)
            Button({ newTask = true }) {
                Icon(Icons.Rounded.Add, null)
                Text(tr("Pianifica attività", "Schedule task"))
            }
        if (page == HubPage.WORKFLOWS)
            Text(tr("Workflow del computer", "Computer workflows"), style = type.titleMedium)
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            error?.let { item { Text(it, color = colors.error) } }
            if (rows.isEmpty() && !loading && error == null)
                item { Text(tr("Nessun risultato", "No results"), Modifier.padding(20.dp)) }
            items(rows) { entry ->
                Surface(shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerLowest) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(entry.title, style = type.titleMedium)
                        if (entry.subtitle.isNotBlank())
                            Text(
                                entry.subtitle,
                                style = type.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        entry.link?.let { url ->
                            FilledTonalButton({
                                runCatching {
                                    CustomTabsIntent.Builder()
                                        .setShowTitle(true)
                                        .build()
                                        .launchUrl(context, Uri.parse(url))
                                }
                                    .onFailure {
                                        session.report(
                                            tr("Browser non disponibile", "Browser unavailable")
                                        )
                                    }
                            }) {
                                Text(tr("Apri", "Open"))
                            }
                        }
                        entry.archiveId?.let { id ->
                            FilledTonalButton({ change { tools.restore(id) } }, enabled = !busy) {
                                Text(tr("Ripristina", "Restore"))
                            }
                        }
                        entry.task?.let { task ->
                            val active = task.bool("enabled")
                            ToggleRow(tr("Attiva", "Enabled"), active) {
                                if (!busy) confirm = "setEnabled" to task
                            }
                            FilledTonalButton({ confirm = "runNow" to task }, enabled = !busy) {
                                Text(tr("Esegui ora", "Run now"))
                            }
                        }
                    }
                }
            }
            if (next.isNotEmpty() && !loading)
                item { TextButton({ cursor = next }) { Text(tr("Carica altre", "Load more")) } }
        }
    }
    confirm?.let { (method, task) ->
        val title =
            if (method == "runNow") tr("Eseguire ora?", "Run now?")
            else if (task.bool("enabled")) tr("Sospendere?", "Pause task?")
            else tr("Attivare?", "Enable task?")
        AlertDialog(
            { confirm = null },
            title = { Text(title) },
            text = { Text(task.getString("title") + "\n" + task.getString("prompt")) },
            confirmButton = {
                Button({
                    confirm = null
                    change {
                        val input = jsonOf("id" to task.getString("id"))
                        if (method == "setEnabled") input.put("enabled", !task.bool("enabled"))
                        client.workspaceSession(server).call("scheduledTasks." + method, input)
                        session.report(tr("Richiesta inviata", "Request sent"))
                    }
                }) {
                    Text(tr("Conferma", "Confirm"))
                }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(tr("Annulla", "Cancel")) } },
        )
    }
}

internal fun newTask(
    projectId: String,
    title: String,
    prompt: String,
    model: ModelChoice,
    minutes: Int,
    repeat: Boolean,
    now: java.time.Instant = java.time.Instant.now(),
): JSONObject {
    require(minutes in 1..525600)
    val schedule =
        if (repeat) jsonOf("type" to "interval", "everyMs" to minutes * 60000L)
        else jsonOf("type" to "once", "runAt" to now.plusSeconds(minutes * 60L).toString())
    return jsonOf(
        "commandId" to java.util.UUID.randomUUID().toString(),
        "projectId" to projectId,
        "title" to title.trim(),
        "prompt" to prompt.trim(),
        "modelSelection" to model.toJson(),
        "workspaceStrategy" to jsonOf("type" to "root"),
        "runtimeMode" to RuntimeMode.SUPERVISED.wire,
        "interactionMode" to "default",
        "creationSource" to "mobile",
        "enabled" to true,
        "schedule" to schedule,
    )
}

@Composable
private fun TaskDialog(
    client: T3ClientImpl,
    server: String,
    project: T3Project,
    close: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("60") }
    var repeat by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val providers by client.providers.collectAsState()
    val models =
        providers
            .filter {
                it.usable &&
                    (it.runtimeModes.isEmpty() || RuntimeMode.SUPERVISED in it.runtimeModes)
            }
            .flatMap { p ->
                p.models.map { ModelChoice(p.instanceId, it.slug) to (p.name + " · " + it.name) }
            }
    var chosen by remember { mutableStateOf<ModelChoice?>(null) }
    val model =
        chosen
            ?: models
                .firstOrNull {
                    it.first.model == project.defaultModel?.model &&
                        it.first.instanceId == project.defaultModel?.instanceId
                }
                ?.first
            ?: models.firstOrNull()?.first
    var picker by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        { if (!saving) close() },
        title = { Text(tr("Pianifica attività", "Schedule task")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    project.title + " · " + RuntimeMode.SUPERVISED.label(),
                    style = type.labelLarge,
                )
                OutlinedTextField(
                    title,
                    { title = it },
                    label = { Text(tr("Titolo", "Title")) },
                    singleLine = true,
                )
                OutlinedTextField(
                    prompt,
                    { prompt = it },
                    label = { Text(tr("Istruzioni", "Prompt")) },
                    minLines = 2,
                    maxLines = 5,
                )
                ToggleRow(tr("Ripeti", "Repeat"), repeat) { repeat = it }
                OutlinedTextField(
                    minutes,
                    { minutes = it.filter(Char::isDigit).take(6) },
                    label = {
                        Text(
                            if (repeat) tr("Ogni quanti minuti", "Every (minutes)")
                            else tr("Tra quanti minuti", "In (minutes)")
                        )
                    },
                    singleLine = true,
                )
                Box {
                    FilledTonalButton({ picker = true }) {
                        Text(
                            models.find { it.first == model }?.second
                                ?: tr("Seleziona modello", "Choose model")
                        )
                    }
                    var group by remember(picker) { mutableStateOf<String?>(null) }
                    DropdownMenu(picker, { picker = false }) {
                        providers
                            .filter { p -> models.any { it.first.instanceId == p.instanceId } }
                            .forEach { p ->
                                val expanded = group == p.instanceId
                                DropdownMenuItem(
                                    { Text(p.name) },
                                    { group = if (expanded) null else p.instanceId },
                                    leadingIcon = { AgentMark(p.driver, p.name) },
                                    trailingIcon = {
                                        Icon(
                                            if (expanded) Icons.Rounded.ExpandLess
                                            else Icons.Rounded.ExpandMore,
                                            null,
                                        )
                                    },
                                )
                                if (expanded)
                                    p.models.forEach { item ->
                                        DropdownMenuItem(
                                            { Text(item.name) },
                                            {
                                                chosen = ModelChoice(p.instanceId, item.slug)
                                                picker = false
                                            },
                                        )
                                    }
                            }
                    }
                }
                error?.let { Text(it, color = colors.error) }
            }
        },
        confirmButton = {
            Button(
                {
                    val data =
                        newTask(
                            project.id,
                            title,
                            prompt,
                            requireNotNull(model),
                            minutes.toInt(),
                            repeat,
                        )
                    saving = true
                    scope.launch {
                        try {
                            client.workspaceSession(server).call("scheduledTasks.upsert", data)
                            close()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled =
                    !saving &&
                        title.isNotBlank() &&
                        prompt.isNotBlank() &&
                        (minutes.toIntOrNull() ?: 0) in 1..525600 &&
                        model != null,
            ) {
                Text(tr("Pianifica", "Schedule"))
            }
        },
        dismissButton = { TextButton(close, enabled = !saving) { Text(tr("Annulla", "Cancel")) } },
    )
}
