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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.t3.mobile.net.*

@Composable
fun Home(
    client: T3Client,
    session: Session,
    active: T3Server?,
    servers: List<T3Server>,
    shell: T3Shell?,
    pair: () -> Unit,
    create: (String) -> Unit,
    open: (String) -> Unit,
) {
    var hub by remember(active?.id) { mutableStateOf<T3Project?>(null) }
    if (active != null && hub != null) {
        ProjectHub(client as T3ClientImpl, active.id, requireNotNull(hub), session) { hub = null }
        return
    }
    var sheet by remember(active?.id) { mutableStateOf("") }
    val providers by client.providers.collectAsStateWithLifecycle()
    var workspace by remember(active?.id) { mutableStateOf<Pair<T3Project, Panel>?>(null) }
    workspace?.let { (p, panel) ->
        val thread =
            remember(p.id, panel) {
                shell?.threads?.firstOrNull {
                    it.projectId == p.id && it.worktreePath == null && it.parentThreadId == null
                }
            }
        WorkspacePanel(client, thread, p.workspaceRoot, panel) { workspace = null }
        return
    }
    var tab by rememberSaveable(active?.id) { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val running =
        remember(shell) {
            shell
                ?.threads
                .orEmpty()
                .filter { it.parentThreadId == null && it.working && !it.needsAttention }
                .groupingBy { it.projectId }
                .eachCount()
        }
    val projects =
        shell?.projects.orEmpty().filterNot { it.archived }.sortedByDescending { it.id in running }
    val folded = remember(active?.id) { mutableStateMapOf<String, Boolean>() }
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
            .sortedByDescending { it.working && !it.needsAttention }
            .groupBy { it.projectId }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                1 ->
                    if (active != null) UsageScreen(client as T3ClientImpl, active) { tab = 0 }
                    else
                        Text(
                            tr(
                                "Collega un computer per vedere le quote.",
                                "Connect a computer to see usage.",
                            )
                        )
                2 -> Settings { tab = 0 }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 110.dp)
                    ) {
                        item {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    { sheet = "servers" },
                                    Modifier.weight(1f),
                                    contentPadding = PaddingValues(0.dp),
                                ) {
                                    Mark(36.dp)
                                    Spacer(Modifier.width(7.dp))
                                    Text(
                                        active?.label ?: "Cadenza",
                                        Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = colors.onSurface,
                                    )
                                    Icon(Icons.Rounded.ExpandMore, null)
                                }
                                Glyph(Icons.Rounded.Search, tr("Cerca", "Search")) {
                                    search = !search
                                    query = ""
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Heading(tr("Progetti", "Projects"), Modifier.weight(1f))
                                if (LocalDensity.current.fontScale < 1.24f) ProjectWave()
                            }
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
                            var menu by remember { mutableStateOf(false) }
                            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                val compact =
                                    maxWidth < 312.dp || LocalDensity.current.fontScale > 1.08f
                                val quick =
                                    if (compact) listOf(0, maxOf(1, filter))
                                    else listOf(0, 1, maxOf(2, filter))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(Modifier.weight(1f)) {
                                        Choices(quick, filter, { filters[it] }, fitLabels = true) {
                                            filter = it
                                            folded.clear()
                                        }
                                    }
                                    FilledTonalIconButton({ menu = true }) {
                                        Icon(
                                            Icons.Rounded.FilterList,
                                            tr("Filtra chat", "Filter chats"),
                                        )
                                    }
                                }
                                if (menu)
                                    ChoiceMenu(
                                        filters.indices.toList(),
                                        filter,
                                        { filters[it] },
                                        { menu = false },
                                    ) {
                                        filter = it
                                        menu = false
                                        folded.clear()
                                    }
                            }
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
                            if (
                                matches.isEmpty() &&
                                    (filter != 0 || !project.title.contains(query, true))
                            )
                                return@forEach
                            item("p-" + project.id) {
                                Row(
                                    Modifier.padding(top = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        Modifier.weight(1f).heightIn(min = 48.dp).clickable {
                                            workspace = project to Panel.FILES
                                        },
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Rounded.Folder,
                                            tr("File del progetto", "Project files"),
                                            tint = colors.primary,
                                        )
                                        Text(
                                            project.title,
                                            Modifier.weight(1f, fill = false)
                                                .padding(horizontal = 7.dp),
                                            style = type.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        running[project.id]?.let { count ->
                                            Row(
                                                Modifier.background(colors.secondaryContainer, pill)
                                                    .padding(horizontal = 7.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Beats()
                                                Text(
                                                    count.toString(),
                                                    Modifier.padding(start = 3.dp),
                                                    style = type.labelSmall,
                                                    color = colors.onSecondaryContainer,
                                                )
                                            }
                                        }
                                    }
                                    var tools by remember { mutableStateOf(false) }
                                    Box {
                                        Glyph(
                                            Icons.Rounded.MoreHoriz,
                                            tr("Strumenti progetto", "Project tools"),
                                        ) {
                                            tools = true
                                        }
                                        DropdownMenu(tools, { tools = false }) {
                                            DropdownMenuItem(
                                                { Text(tr("File del progetto", "Project files")) },
                                                {
                                                    tools = false
                                                    workspace = project to Panel.FILES
                                                },
                                                leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                                            )
                                            DropdownMenuItem(
                                                { Text("Git") },
                                                {
                                                    tools = false
                                                    workspace = project to Panel.DIFF
                                                },
                                                leadingIcon = {
                                                    Icon(Icons.Rounded.AccountTree, null)
                                                },
                                            )
                                            DropdownMenuItem(
                                                { Text(tr("Terminale", "Terminal")) },
                                                {
                                                    tools = false
                                                    workspace = project to Panel.TERMINAL
                                                },
                                                leadingIcon = {
                                                    Icon(Icons.Rounded.Terminal, null)
                                                },
                                                enabled =
                                                    shell?.threads.orEmpty().any {
                                                        it.projectId == project.id &&
                                                            it.worktreePath == null &&
                                                            it.parentThreadId == null
                                                    },
                                            )
                                            DropdownMenuItem(
                                                { Text(tr("Altri strumenti", "More tools")) },
                                                {
                                                    tools = false
                                                    hub = project
                                                },
                                                leadingIcon = {
                                                    Icon(Icons.Rounded.DashboardCustomize, null)
                                                },
                                            )
                                        }
                                    }
                                    Glyph(Icons.Rounded.Add, tr("Nuova chat", "New chat")) {
                                        create(project.id)
                                    }
                                    Glyph(
                                        if (folded[project.id] == true) Icons.Rounded.ChevronRight
                                        else Icons.Rounded.ExpandMore,
                                        tr("Mostra o nascondi", "Toggle chats"),
                                    ) {
                                        folded[project.id] = folded[project.id] != true
                                    }
                                }
                            }
                            if (folded[project.id] == true) return@forEach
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
                                            Icon(
                                                Icons.Rounded.EditNote,
                                                null,
                                                tint = colors.primary,
                                            )
                                            Column(
                                                Modifier.weight(1f).padding(horizontal = 14.dp)
                                            ) {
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
                                    color =
                                        if (t.working && !t.needsAttention)
                                            androidx.compose.ui.graphics.lerp(
                                                colors.surfaceContainer,
                                                colors.secondaryContainer,
                                                .23f,
                                            )
                                        else colors.surfaceContainer,
                                ) {
                                    Row(
                                        Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        ProjectMark(project)
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                t.title,
                                                fontWeight =
                                                    if (t.unread) FontWeight.Bold
                                                    else FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            (t.lastError ?: t.preview ?: t.branch)?.let {
                                                Text(
                                                    it,
                                                    style = type.bodySmall,
                                                    color =
                                                        if (t.lastError != null) colors.error
                                                        else if (t.working && !t.needsAttention)
                                                            colors.onSecondaryContainer
                                                        else colors.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Column(
                                            Modifier.padding(start = 6.dp).widthIn(max = 90.dp),
                                            horizontalAlignment = Alignment.End,
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                DateUtils.getRelativeTimeSpanString(
                                                        t.updatedAt,
                                                        System.currentTimeMillis(),
                                                        60000,
                                                        DateUtils.FORMAT_ABBREV_RELATIVE,
                                                    )
                                                    .toString(),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = type.labelSmall,
                                                color = colors.onSurfaceVariant,
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                val drivers =
                                                    t.providerIds
                                                        .map { id ->
                                                            providers
                                                                .firstOrNull { it.instanceId == id }
                                                                ?.driver ?: id
                                                        }
                                                        .distinct()
                                                drivers.take(2).forEach { AgentMark(it) }
                                                when {
                                                    t.needsAttention ->
                                                        Icon(
                                                            Icons.Rounded.PanTool,
                                                            tr("Da rivedere", "Review"),
                                                            Modifier.size(16.dp),
                                                            tint = colors.tertiary,
                                                        )
                                                    t.working -> Beats()
                                                    t.unread ->
                                                        Icon(
                                                            Icons.Rounded.Circle,
                                                            tr("Non letta", "Unread"),
                                                            Modifier.size(10.dp),
                                                            tint = colors.primary,
                                                        )
                                                    t.pinned ->
                                                        Icon(
                                                            Icons.Rounded.PushPin,
                                                            tr("Fissata", "Pinned"),
                                                            Modifier.size(16.dp),
                                                        )
                                                    else ->
                                                        Icon(
                                                            Icons.Rounded.CheckCircleOutline,
                                                            null,
                                                            Modifier.size(16.dp),
                                                            tint = colors.onSurfaceVariant,
                                                        )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (shell != null && projects.isEmpty())
                            item {
                                Text(
                                    tr(
                                        "Aggiungi una cartella per iniziare.",
                                        "Add a folder to get started.",
                                    ),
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
            }
        }
        AppTabs(tab) { tab = it }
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
