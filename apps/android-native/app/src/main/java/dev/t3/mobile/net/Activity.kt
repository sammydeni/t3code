package dev.t3.mobile.net

import org.json.JSONObject

private val SHOWN = setOf(
    "user_message", "assistant_message", "reasoning", "compaction", "command_execution",
    "file_change", "file_search", "web_search", "dynamic_tool", "subagent",
)
private val UNFINISHED = setOf("pending", "running", "waiting")

/**
 * The line under the agent's last text while a turn runs, worded as in the web timeline.
 * [items] are the live run's own turn items, oldest first. Null while the answer streams.
 */
internal fun activityLabel(items: List<JSONObject>): String? {
    val shown = items.filter { it.str("type") in SHOWN }
    val last = shown.lastOrNull() ?: return "Thinking"
    val running = shown.filter { it.str("status") in UNFINISHED }
    if (running.any { it.str("type") == "compaction" }) return "Compacting context"
    val tools = running.filter { it.str("type") !in setOf("user_message", "assistant_message", "reasoning") }
    val commands = tools.count { it.str("type") == "command_execution" }
    if (commands > 1) return "Running $commands commands"
    // Children run beside the agent's own tools, which say more about what it is doing.
    tools.lastOrNull { it.str("type") != "subagent" }?.let { return toolLabel(it, running = true) }
    if (tools.isNotEmpty()) {
        return if (tools.size == 1) "Waiting on a subagent" else "Waiting on ${tools.size} subagents"
    }
    return when (last.str("type")) {
        "assistant_message" -> if (last.bool("streaming")) null else "Thinking"
        "user_message", "reasoning", "compaction", "subagent" -> "Thinking"
        // A finished tool stays on the line until the agent does something else.
        else -> if (last.str("status") == "completed") toolLabel(last, running = false) else "Thinking"
    }
}

private fun toolLabel(item: JSONObject, running: Boolean): String {
    fun verb(now: String, then: String) = if (running) now else then
    val title = item.str("title")?.trim()?.takeIf { it.isNotEmpty() }
    return when (item.str("type")) {
        "command_execution" -> {
            val description = item.str("description")?.trim().orEmpty()
            val program = programName(item.str("input"))
            when {
                description.isNotEmpty() -> if (running) "Running · ${short(description)}" else short(description)
                program != null -> "${verb("Running", "Ran")} $program"
                else -> "${verb("Running", "Ran")} command"
            }
        }
        "file_change" -> {
            val file = item.str("fileName")?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
            "${verb("Editing", "Edited")} ${file?.let(::short) ?: "file"}"
        }
        "file_search" -> verb("Searching files", "Searched files")
        "web_search" -> verb("Searching the web", "Searched the web")
        else -> {
            val name = item.str("toolName")?.substringAfterLast("__")?.takeIf { it.isNotBlank() }
            title?.let(::short) ?: "${verb("Using", "Used")} ${name?.let(::short) ?: "tool"}"
        }
    }
}

private fun short(text: String): String {
    val line = text.lineSequence().first().trim()
    return if (line.length <= 60) line else line.take(59).trimEnd() + "…"
}

private val SHELL_WRAPPER = Regex("""^(?:\S*/)?(?:ba|z|da)?sh\s+-l?c\s+(['"])(.*)\1$""", RegexOption.DOT_MATCHES_ALL)
private val LEADING_CD = Regex("""^cd\s+[^;&|]+(?:&&|;)\s*""")
private val ASSIGNMENT = Regex("""^[A-Za-z_]\w*=.*""")
private val PROGRAM = Regex("""[\w.+-]+""")

/** A simple reading of the web's `commandProgramName`; null when unsure. */
private fun programName(command: String?): String? {
    var text = command?.trim() ?: return null
    SHELL_WRAPPER.find(text)?.let { text = it.groupValues[2].trim() }
    text = text.replaceFirst(LEADING_CD, "")
    val word = text.split(Regex("""\s+""")).firstOrNull { !ASSIGNMENT.matches(it) } ?: return null
    return word.substringAfterLast('/').takeIf { PROGRAM.matches(it) }
}
