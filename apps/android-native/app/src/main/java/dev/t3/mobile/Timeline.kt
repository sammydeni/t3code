@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.t3.mobile

import android.content.Intent
import android.widget.TextView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.t3.mobile.net.*
import io.noties.markwon.Markwon
import kotlinx.coroutines.launch

@Composable
fun Markdown(text: String, actions: (() -> Unit)? = null) {
    val ink = colors.onSurface.toArgb()
    val link = colors.primary.toArgb()
    AndroidView(
        factory = { context ->
            TextView(context).apply {
                textSize = 16f
                setLineSpacing(0f, 1.22f)
                setTextIsSelectable(actions == null)
                tag = Markwon.create(context)
            }
        },
        modifier = Modifier.fillMaxWidth(),
        update = {
            it.setTextColor(ink)
            it.setLinkTextColor(link)
            (it.tag as Markwon).setMarkdown(it, text)
            if (actions != null)
                it.setOnLongClickListener {
                    actions()
                    true
                }
        },
    )
}

@Composable
fun TimelineRow(
    row: TimelineItem,
    open: (String) -> Unit,
    insert: (String) -> Unit,
    load: suspend (String) -> String?,
) {
    var selected by remember(row.id) { mutableStateOf<String?>(null) }
    selected?.let { text -> MessageSheet(text, insert) { selected = null } }
    when (row) {
        is TimelineItem.UserMessage ->
            Row(
                Modifier.fillMaxWidth().padding(start = 32.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp, 24.dp, 6.dp, 24.dp),
                    color = colors.primaryContainer,
                ) {
                    val body = (row.attachments.map { it.name } + row.text).joinToString("\n")
                    Text(
                        body,
                        Modifier.combinedClickable(onClick = {}, onLongClick = { selected = body })
                            .padding(16.dp),
                        color = colors.onPrimaryContainer,
                    )
                }
            }
        is TimelineItem.AssistantMessage ->
            if (row.streaming)
                Text(
                    row.text,
                    Modifier.combinedClickable(onClick = {}, onLongClick = { selected = row.text }),
                )
            else
                Column {
                    Markdown(row.text) { selected = row.text }
                    if (row.text.isNotBlank()) MessageActions(row.text)
                }
        is TimelineItem.Plan ->
            Column {
                Text(tr("Piano", "Plan"), style = type.titleLarge, color = colors.primary)
                Markdown(row.markdown) { selected = row.markdown }
            }
        is TimelineItem.Todo ->
            Column {
                row.steps.forEach {
                    ListItem(
                        { Text(it.text) },
                        leadingContent = {
                            Icon(
                                if (it.status == ToolStatus.DONE) Icons.Rounded.CheckCircle
                                else Icons.Rounded.RadioButtonUnchecked,
                                null,
                            )
                        },
                    )
                }
            }
        is TimelineItem.Notice ->
            Text(
                row.text,
                style = type.bodySmall,
                color =
                    if (row.level == NoticeLevel.ERROR) colors.error else colors.onSurfaceVariant,
            )
        is TimelineItem.Reasoning ->
            Expandable(tr("Ragionamento", "Reasoning")) { Markdown(row.text) }
        is TimelineItem.Tool ->
            Expandable(
                row.title +
                    if (row.additions != null) "   +${row.additions}  −${row.deletions ?: 0}"
                    else ""
            ) {
                var extra by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(row.id, row.outputOmitted) {
                    if (row.outputOmitted)
                        try {
                            extra = load(row.id)
                        } catch (e: dev.t3.mobile.net.T3Exception) {
                            extra = e.message
                        }
                }
                SelectionContainer {
                    Column {
                        listOfNotNull(row.input, extra ?: row.output, row.diff).forEach {
                            Text(it, style = type.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
                row.childThreadId?.let {
                    TextButton({ open(it) }) { Text(tr("Apri chat", "Open thread")) }
                }
            }
    }
}

@Composable
fun Expandable(title: String, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(18.dp), color = colors.surfaceContainer) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Terminal, null, tint = colors.primary)
                Text(
                    title,
                    Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = type.labelLarge,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (expanded) {
                val limit =
                    with(LocalDensity.current) {
                        (LocalWindowInfo.current.containerSize.height * .34f).toDp()
                    }
                Column(
                    Modifier.heightIn(max = limit)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp)
                ) {
                    content()
                }
                TextButton({ expanded = false }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.ExpandLess, null)
                    Text(tr("Comprimi output", "Collapse output"))
                }
            }
        }
    }
}

@Composable
fun Requests(detail: T3ThreadDetail, client: T3Client, session: Session) {
    detail.approvals.forEach { a ->
        key(a.requestId) {
            var feedback by remember { mutableStateOf("") }
            Text(a.title ?: a.kind, style = type.titleMedium)
            if (a.prompt.isNullOrBlank()) {
                Text(
                    tr(
                        "L’agente non ha fornito dettagli sulla richiesta.",
                        "The agent provided no details about this request.",
                    ),
                    color = colors.error,
                )
            }
            listOfNotNull(a.prompt, a.reason).forEach { SelectionContainer { Text(it) } }
            if (a.supportsFeedback)
                OutlinedTextField(feedback, { feedback = it }, label = { Text("Feedback") })
            a.options.forEach { o ->
                o.warning?.let { Text(it, color = colors.error) }
                OutlinedButton(
                    {
                        session.runAction {
                            client.respondToApproval(
                                detail.id,
                                a.requestId,
                                o.decision,
                                feedback.ifBlank { null },
                            )
                        }
                    },
                    enabled = a.answerable,
                ) {
                    Text(o.label)
                }
            }
        }
    }
    detail.questions.forEach { request ->
        key(request.requestId) {
            val answers = remember { mutableStateMapOf<String, List<String>>() }
            val custom = remember { mutableStateMapOf<String, String>() }
            request.questions.forEach { q ->
                Text(q.header, style = type.titleMedium)
                Text(q.text)
                val selected = answers[q.id].orEmpty()
                q.options.forEach { o ->
                    FilterChip(
                        o.value in selected,
                        {
                            answers[q.id] =
                                when {
                                    o.value in selected -> selected - o.value
                                    q.multiSelect -> selected + o.value
                                    else -> listOf(o.value)
                                }
                            if (!q.multiSelect) custom.remove(q.id)
                        },
                        { Text(o.label) },
                    )
                    if (o.description.isNotBlank()) Text(o.description, style = type.bodySmall)
                }
                if (q.allowCustomAnswer || q.options.isEmpty())
                    OutlinedTextField(
                        custom[q.id].orEmpty(),
                        {
                            custom[q.id] = it
                            if (!q.multiSelect) answers.remove(q.id)
                        },
                        label = { Text(tr("Risposta", "Answer")) },
                    )
            }
            val result =
                request.questions.associate { q ->
                    q.id to
                        (answers[q.id].orEmpty() +
                            listOfNotNull(custom[q.id]?.takeIf { it.isNotBlank() }))
                }
            Row {
                Button(
                    {
                        session.runAction {
                            client.answerQuestions(detail.id, request.requestId, result)
                        }
                    },
                    enabled =
                        request.answerable &&
                            request.questions.all {
                                !it.required || result[it.id]?.isNotEmpty() == true
                            },
                ) {
                    Text(tr("Rispondi", "Answer"))
                }
                TextButton({
                    session.runAction { client.dismissQuestions(detail.id, request.requestId) }
                }) {
                    Text(tr("Salta", "Skip"))
                }
            }
        }
    }
}

@Composable
private fun MessageSheet(text: String, insert: (String) -> Unit, close: () -> Unit) {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var select by remember { mutableStateOf(false) }
    ModalBottomSheet(
        close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                tr("Messaggio", "Message"),
                Modifier.padding(bottom = 12.dp),
                style = type.headlineSmall,
            )
            if (select) {
                SelectionContainer { Text(text, Modifier.fillMaxWidth().padding(vertical = 10.dp)) }
            } else {
                @Composable
                fun action(icon: ImageVector, label: String, click: () -> Unit) {
                    Surface(
                        click,
                        Modifier.fillMaxWidth(),
                        color = colors.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(icon, null, tint = colors.primary)
                            Text(label)
                        }
                    }
                }
                action(Icons.Rounded.FormatQuote, tr("Cita nella risposta", "Quote in reply")) {
                    insert(text.lineSequence().joinToString("\n") { "> $it" } + "\n\n")
                    close()
                }
                action(Icons.Rounded.ContentCopy, tr("Copia", "Copy")) {
                    scope.launch {
                        clipboard.setClipEntry(
                            ClipEntry(android.content.ClipData.newPlainText("Cadenza", text))
                        )
                        close()
                    }
                }
                action(Icons.Rounded.SelectAll, tr("Seleziona testo", "Select text")) {
                    select = true
                }
                action(Icons.Rounded.EditNote, tr("Inserisci in bozza", "Insert in draft")) {
                    insert(text)
                    close()
                }
                action(Icons.Rounded.Share, tr("Condividi", "Share")) {
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, text.take(100000)),
                            null,
                        )
                    )
                    close()
                }
            }
        }
    }
}
