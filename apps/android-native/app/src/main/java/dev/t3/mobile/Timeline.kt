package dev.t3.mobile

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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.t3.mobile.net.*
import io.noties.markwon.Markwon

@Composable
fun Markdown(text: String) {
    val ink = colors.onSurface.toArgb()
    val link = colors.primary.toArgb()
    AndroidView(
        factory = { context ->
            TextView(context).apply {
                textSize = 16f
                setLineSpacing(0f, 1.22f)
                setTextIsSelectable(true)
                tag = Markwon.create(context)
            }
        },
        modifier = Modifier.fillMaxWidth(),
        update = {
            it.setTextColor(ink)
            it.setLinkTextColor(link)
            (it.tag as Markwon).setMarkdown(it, text)
        },
    )
}

@Composable
fun TimelineRow(row: TimelineItem, open: (String) -> Unit, load: suspend (String) -> String?) {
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
                    SelectionContainer {
                        Text(
                            (row.attachments.map { it.name } + row.text).joinToString("\n"),
                            Modifier.padding(16.dp),
                            color = colors.onPrimaryContainer,
                        )
                    }
                }
            }
        is TimelineItem.AssistantMessage ->
            if (row.streaming) Text(row.text)
            else
                Column {
                    Markdown(row.text)
                    if (row.text.isNotBlank()) MessageActions(row.text)
                }
        is TimelineItem.Plan ->
            Column {
                Text(tr("Piano", "Plan"), style = type.titleLarge, color = colors.primary)
                Markdown(row.markdown)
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
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                )
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
            }
            if (expanded) Column(Modifier.padding(14.dp)) { content() }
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
