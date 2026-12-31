@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.t3.mobile

import android.text.format.DateUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.t3.mobile.net.*

@Composable
fun Home(
    client: T3Client,
    session: Session,
    active: T3Server?,
    servers: List<T3Server>,
    shell: T3Shell?,
    pair: () -> Unit,
    notes: () -> Unit,
    create: (String) -> Unit,
    open: (String) -> Unit,
) {
    var hub by remember(active?.id) { mutableStateOf<T3Project?>(null) }
    if (active != null && hub != null) {
        ProjectHub(client as T3ClientImpl, active.id, requireNotNull(hub), session) { hub = null }
        return
    }
    var sheet by remember { mutableStateOf("") }
    if (sheet == "settings") {
        Settings { sheet = "" }
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val projects = shell?.projects.orEmpty().filterNot { it.archived }
    val rows =
        shell
            ?.threads
            .orEmpty()
            .filter {
                it.parentThreadId == null &&
                    when (filter) {
                        1 -> it.working
                        2 -> it.needsAttention
                        3 -> it.settled
                        4 -> it.unread
                        else -> true
                    }
            }
            .groupBy { it.projectId }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 110.dp)) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(Icons.Rounded.Settings, tr("Impostazioni", "Settings")) {
                        sheet = "settings"
                    }
                    TextButton({ sheet = "servers" }, Modifier.weight(1f)) {
                        Text(
                            active?.label ?: "Cadenza",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Rounded.ExpandMore, null)
                    }
                    Glyph(Icons.Rounded.GraphicEq, tr("Bozza vocale", "Voice draft"), notes)
                    Glyph(Icons.Rounded.Search, tr("Cerca", "Search")) {
                        search = !search
                        query = ""
                    }
                }
                Heading(tr("Progetti", "Projects"), Modifier.padding(vertical = 12.dp))
                if (search)
                    TextField(
                        query,
                        { query = it },
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text(tr("Cerca progetto o chat", "Find a project or chat"))
                        },
                        shape = pill,
                        colors = fieldColors(),
                    )
                val filters =
                    listOf(
                        tr("Tutti", "All"),
                        tr("In corso", "Working"),
                        tr("Da rivedere", "Review"),
                        tr("Conclusi", "Settled"),
                        tr("Non lette", "Unread"),
                    )
                Choices(filters.indices.toList(), filter, { filters[it] }) { filter = it }
                if (
                    shell != null &&
                        (filter != 0 || query.isNotBlank()) &&
                        projects.none { p ->
                            rows[p.id].orEmpty().any {
                                p.title.contains(query, true) ||
                                    it.title.contains(query, true) ||
                                    it.preview?.contains(query, true) == true
                            }
                        }
                )
                    Text(
                        tr("Nessuna chat corrispondente", "No matching conversations"),
                        Modifier.padding(vertical = 18.dp),
                        color = colors.onSurfaceVariant,
                    )
                if (shell == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            projects.forEach { project ->
                val matches =
                    rows[project.id].orEmpty().filter {
                        project.title.contains(query, true) ||
                            it.title.contains(query, true) ||
                            it.preview?.contains(query, true) == true
                    }
                if (matches.isEmpty() && (filter != 0 || !project.title.contains(query, true)))
                    return@forEach
                item("p-" + project.id) {
                    Row(
                        Modifier.padding(top = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Folder, null, tint = colors.primary)
                        Text(
                            project.title,
                            Modifier.weight(1f).padding(horizontal = 10.dp),
                            style = type.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Glyph(
                            Icons.Rounded.DashboardCustomize,
                            tr("Strumenti progetto", "Project tools"),
                        ) {
                            hub = project
                        }
                        Glyph(Icons.Rounded.Add, tr("Nuova chat", "New chat")) {
                            create(project.id)
                        }
                    }
                }
                if (matches.isEmpty())
                    item("empty-" + project.id) {
                        Surface(
                            { create(project.id) },
                            Modifier.fillMaxWidth(),
                            color = colors.surfaceContainer,
                            shape = RoundedCornerShape(24.dp),
                        ) {
                            Row(
                                Modifier.padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Rounded.EditNote, null, tint = colors.primary)
                                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                    Text(
                                        tr("Inizia una chat", "Start a chat"),
                                        style = type.titleMedium,
                                    )
                                    Text(
                                        project.workspaceRoot,
                                        style = type.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(Icons.Rounded.ChevronRight, null)
                            }
                        }
                    }
                itemsIndexed(matches, key = { _, t -> t.id }) { i, t ->
                    val top = if (i == 0) 24.dp else 5.dp
                    val bottom = if (i == matches.lastIndex) 24.dp else 5.dp
                    Surface(
                        { open(t.id) },
                        Modifier.fillMaxWidth().padding(bottom = 3.dp),
                        shape = RoundedCornerShape(top, top, bottom, bottom),
                        color = colors.surfaceContainerLowest,
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (t.needsAttention || t.working || t.pinned || t.unread) {
                                Icon(
                                    when {
                                        t.needsAttention -> Icons.Rounded.PanTool
                                        t.working -> Icons.Rounded.GraphicEq
                                        t.pinned -> Icons.Rounded.PushPin
                                        else -> Icons.Rounded.Circle
                                    },
                                    t.status.name,
                                    Modifier.size(18.dp),
                                    tint = colors.primary,
                                )
                                Spacer(Modifier.width(10.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    t.title,
                                    fontWeight =
                                        if (t.unread) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                (t.lastError ?: t.preview ?: t.branch)?.let {
                                    Text(
                                        it,
                                        style = type.bodySmall,
                                        color =
                                            if (t.lastError != null) colors.error
                                            else colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                DateUtils.getRelativeTimeSpanString(
                                        t.updatedAt,
                                        System.currentTimeMillis(),
                                        60000,
                                        DateUtils.FORMAT_ABBREV_RELATIVE,
                                    )
                                    .toString(),
                                Modifier.padding(start = 8.dp),
                                style = type.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (shell != null && projects.isEmpty())
                item {
                    Text(
                        tr("Aggiungi una cartella per iniziare.", "Add a folder to get started."),
                        Modifier.padding(vertical = 28.dp),
                    )
                }
        }
        ExtendedFloatingActionButton(
            { sheet = "project" },
            Modifier.align(Alignment.BottomEnd).padding(20.dp),
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
        ) {
            Icon(Icons.Rounded.CreateNewFolder, null)
            Spacer(Modifier.width(10.dp))
            Text(tr("Aggiungi progetto", "Add project"))
        }
    }
    when (sheet) {
        "servers" ->
            ModalBottomSheet({ sheet = "" }) {
                LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
                    item { Heading(tr("Computer", "Computers")) }
                    items(servers) { s ->
                        ListItem(
                            { Text(s.label) },
                            Modifier.clickable {
                                client.connect(s.id)
                                sheet = ""
                            },
                            supportingContent = { Text(s.httpBaseUrl) },
                            leadingContent = {
                                Icon(
                                    if (s.insecure) Icons.Rounded.NoEncryption
                                    else Icons.Rounded.Computer,
                                    null,
                                )
                            },
                            trailingContent = {
                                Glyph(Icons.Rounded.LinkOff, tr("Rimuovi", "Remove")) {
                                    sheet = "forget" + s.id
                                }
                            },
                        )
                    }
                    item {
                        Button({
                            sheet = ""
                            pair()
                        }) {
                            Text(tr("Collega computer", "Pair computer"))
                        }
                    }
                }
            }
        "project" -> {
            var name by remember { mutableStateOf("") }
            var path by remember { mutableStateOf("") }
            AlertDialog(
                { sheet = "" },
                title = { Text(tr("Aggiungi progetto", "Add project")) },
                text = {
                    Column {
                        OutlinedTextField(
                            name,
                            { name = it },
                            label = { Text(tr("Nome", "Name")) },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            path,
                            { path = it },
                            label = { Text(tr("Percorso sul server", "Server path")) },
                            singleLine = true,
                        )
                        Text(
                            tr(
                                "Lascia vuoto il percorso per creare una cartella.",
                                "Leave the path empty to create a folder.",
                            ),
                            style = type.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        {
                            sheet = ""
                            session.runAction {
                                if (path.isBlank()) client.createProject(name.trim())
                                else client.addProject(name.trim(), path.trim())
                            }
                        },
                        enabled = name.isNotBlank(),
                    ) {
                        Text(tr("Aggiungi", "Add"))
                    }
                },
            )
        }
        else ->
            if (sheet.startsWith("forget")) {
                AlertDialog(
                    { sheet = "" },
                    title = { Text(tr("Rimuovere il computer?", "Forget computer?")) },
                    text = {
                        Text(tr("Dovrai abbinarlo di nuovo.", "You will need to pair again."))
                    },
                    confirmButton = {
                        TextButton({
                            val id = sheet.removePrefix("forget")
                            sheet = ""
                            session.runAction { client.forget(id) }
                        }) {
                            Text(tr("Rimuovi", "Forget"))
                        }
                    },
                )
            }
    }
}
