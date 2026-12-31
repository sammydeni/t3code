package dev.t3.mobile.net

import org.json.JSONArray
import org.json.JSONObject

// Unknown enum values from a newer server fall back to the most restrictive or neutral choice.
internal fun runStatus(value: String?) = wireEnum(value, RunStatus::wire, RunStatus.UNKNOWN)
internal fun runtimeMode(value: String?) = wireEnum(value, RuntimeMode::wire, RuntimeMode.SUPERVISED)
internal fun interactionMode(value: String?) =
    wireEnum(value, InteractionMode::wire, InteractionMode.DEFAULT)

internal fun modelChoice(json: JSONObject?): ModelChoice? {
    val model = json?.str("model") ?: return null
    val instance = json.str("instanceId") ?: json.str("provider") ?: return null
    val options = LinkedHashMap<String, Any>()
    fun add(id: String, value: Any?) {
        if (value is String || value is Boolean) options[id] = value
    }
    json.arr("options").objects().forEach { option -> option.str("id")?.let { add(it, option.opt("value")) } }
    // Older records hold a plain object instead of a list.
    json.obj("options")?.let { map -> map.keys().forEach { add(it, map.opt(it)) } }
    return ModelChoice(instance, model, options)
}

internal fun ModelChoice.toJson(): JSONObject = jsonOf(
    "instanceId" to instanceId,
    "model" to model,
    "options" to options.takeIf { it.isNotEmpty() }?.let { selected ->
        JSONArray().apply { selected.forEach { (id, value) -> put(jsonOf("id" to id, "value" to value)) } }
    },
)

internal fun attachment(json: JSONObject): T3Attachment? {
    return T3Attachment(
        id = json.str("id") ?: return null,
        name = json.str("name") ?: "Attachment",
        mimeType = json.str("mimeType") ?: "application/octet-stream",
        sizeBytes = json.long("fullSizeBytes") ?: json.long("sizeBytes") ?: 0,
        isImage = json.str("type") == "image",
    )
}

internal fun List<T3Attachment>.toJson() = JSONArray().also { array ->
    forEach {
        array.put(
            jsonOf(
                "type" to if (it.isImage) "image" else "file",
                "id" to it.id,
                "name" to it.name,
                "mimeType" to it.mimeType,
                "sizeBytes" to it.sizeBytes,
            ),
        )
    }
}

internal fun project(json: JSONObject): T3Project? {
    return T3Project(
        id = json.str("id") ?: return null,
        title = json.str("title").orEmpty(),
        workspaceRoot = json.str("workspaceRoot").orEmpty(),
        defaultModel = modelChoice(json.obj("defaultModelSelection")),
        pinned = json.str("pinnedAt") != null,
        archived = json.str("archivedAt") != null,
        updatedAt = json.time("updatedAt") ?: 0,
    )
}

internal fun threadRow(json: JSONObject): T3Thread? {
    val status = runStatus(json.str("status"))
    val lineage = json.obj("lineage")
    val nested = lineage?.str("relationshipToParent") == "subagent" ||
        lineage?.bool("sideChat") == true || lineage?.bool("workflowStep") == true
    val resultAt = json.time(if (json.bool("latestRunQuiet")) "lastResultAt" else "latestRunCompletedAt")
    val visitedAt = json.time("lastVisitedAt")
    val model = modelChoice(json.obj("modelSelection")) ?: return null
    return T3Thread(
        id = json.str("id") ?: return null,
        projectId = json.str("projectId") ?: return null,
        title = json.str("title").orEmpty(),
        status = status,
        model = model,
        runtimeMode = runtimeMode(json.str("runtimeMode")),
        interactionMode = interactionMode(json.str("interactionMode")),
        branch = json.str("branch"),
        worktreePath = json.str("worktreePath"),
        preview = json.obj("latestVisibleMessage")?.str("text"),
        lastError = json.str("lastError"),
        pendingRequestId = json.obj("pendingRuntimeRequest")?.str("id"),
        hasProposedPlan = json.bool("hasActionableProposedPlan"),
        unread = resultAt != null && visitedAt != null && resultAt > visitedAt &&
            status != RunStatus.INTERRUPTED && status != RunStatus.CANCELLED,
        pinned = json.str("pinnedAt") != null,
        settled = json.str("settledOverride") == "settled",
        parentThreadId = lineage?.str("parentThreadId")?.takeIf { nested },
        createdAt = json.time("createdAt") ?: 0,
        updatedAt = json.time("updatedAt") ?: 0,
        providerIds = (listOf(model.instanceId) + json.arr("providerInstanceHistory").strings()).distinct(),
    )
}

internal fun provider(json: JSONObject): T3Provider? {
    val models = json.arr("models").objects().mapNotNull(::providerModel)
    val status = json.str("status")
    val ready = status == "ready" || status == "warning" || json.bool("modelsRetained")
    return T3Provider(
        instanceId = json.str("instanceId") ?: return null,
        driver = json.str("driver").orEmpty(),
        name = json.str("displayName") ?: driverName(json.str("driver").orEmpty()),
        usable = json.bool("enabled") && json.str("availability") != "unavailable" && ready && models.isNotEmpty(),
        message = json.str("unavailableReason") ?: json.str("message"),
        models = models,
        supportsPlanMode = json.opt("showInteractionModeToggle") != false,
        runtimeModes = json.arr("supportedRuntimeModes").strings()
            .mapNotNull { wire -> RuntimeMode.entries.firstOrNull { it.wire == wire } },
    )
}

private fun driverName(driver: String) = when (driver) {
    "codex" -> "Codex"
    "claudeAgent" -> "Claude"
    "githubCopilot" -> "GitHub Copilot"
    "opencode" -> "OpenCode"
    else -> driver.replaceFirstChar(Char::uppercase)
}

private fun providerModel(json: JSONObject): T3Model? {
    val slug = json.str("slug") ?: return null
    return T3Model(
        slug = slug,
        name = json.str("name") ?: slug,
        group = json.str("subProvider"),
        isDefault = json.bool("isDefault"),
        options = json.obj("capabilities")?.arr("optionDescriptors").objects().mapNotNull(::modelOption),
    )
}

private fun modelOption(json: JSONObject): ModelOption? {
    val id = json.str("id") ?: return null
    val label = json.str("label") ?: id
    return when (json.str("type")) {
        "select" -> {
            val options = json.arr("options").objects()
            ModelOption.Select(
                id = id,
                label = label,
                choices = options.mapNotNull { choice ->
                    choice.str("id")?.let { ModelOption.Choice(it, choice.str("label") ?: it) }
                },
                current = json.str("currentValue")
                    ?: options.firstOrNull { it.bool("isDefault") }?.str("id"),
            )
        }
        "boolean" -> ModelOption.Toggle(id, label, json.bool("currentValue"))
        else -> null
    }
}

internal fun toolStatus(value: String?): ToolStatus = when (value) {
    "completed" -> ToolStatus.DONE
    "failed" -> ToolStatus.FAILED
    "cancelled", "interrupted" -> ToolStatus.CANCELLED
    "running", "waiting" -> ToolStatus.RUNNING
    else -> ToolStatus.PENDING
}

/** Null for items shown elsewhere (approvals, questions) or that mean nothing on a phone. */
internal fun timelineItem(id: String, json: JSONObject): TimelineItem? {
    val at = json.time("startedAt") ?: json.time("updatedAt")
    fun notice(level: NoticeLevel, text: String?) =
        text?.takeIf { it.isNotBlank() }?.let { TimelineItem.Notice(id, at, level, it) }
    fun tool(
        kind: ToolKind,
        title: String,
        input: String?,
        output: String? = null,
        childThreadId: String? = null,
    ) = TimelineItem.Tool(
        id = id,
        createdAt = at,
        kind = kind,
        title = json.str("title") ?: title,
        input = input,
        output = output,
        outputOmitted = json.bool("outputOmitted"),
        diff = json.str("diffStr"),
        additions = json.int("additions"),
        deletions = json.int("deletions"),
        exitCode = json.int("exitCode"),
        status = toolStatus(json.str("status")),
        childThreadId = childThreadId,
    )
    return when (json.str("type")) {
        "user_message" -> TimelineItem.UserMessage(
            id, at, json.str("text").orEmpty(), json.arr("attachments").objects().mapNotNull(::attachment),
        )
        "assistant_message" ->
            TimelineItem.AssistantMessage(id, at, json.str("text").orEmpty(), json.bool("streaming"))
        "reasoning" -> json.str("text")?.takeIf { it.isNotBlank() }
            ?.let { TimelineItem.Reasoning(id, at, it, json.bool("streaming")) }
        "proposed_plan" ->
            TimelineItem.Plan(id, at, json.str("markdown").orEmpty(), json.bool("streaming"))
        "todo_list" -> TimelineItem.Todo(
            id, at,
            json.arr("steps").objects().map { TodoStep(it.str("text").orEmpty(), toolStatus(it.str("status"))) },
        )
        "command_execution" -> tool(ToolKind.COMMAND, "Command", json.str("input"), json.str("output"))
        "file_change" -> tool(ToolKind.FILE_CHANGE, "Edit", json.str("fileName"))
        "file_search" -> tool(
            ToolKind.FILE_SEARCH, "Search files", json.str("pattern"),
            json.arr("results").objects().mapNotNull { it.str("fileName") ?: it.str("path") }
                .joinToString("\n").ifEmpty { null },
        )
        "web_search" -> tool(
            ToolKind.WEB_SEARCH, "Web search", json.arr("patterns").strings().joinToString("\n").ifEmpty { null },
            json.arr("results").objects().mapNotNull { it.str("url") }.joinToString("\n").ifEmpty { null },
        )
        "subagent" -> tool(
            ToolKind.SUBAGENT, "Subagent", json.str("prompt"),
            json.str("result") ?: json.str("progress"), json.str("childThreadId"),
        )
        "dynamic_tool" -> tool(
            ToolKind.OTHER, json.str("toolName") ?: "Tool", displayValue(json.opt("input")),
            displayValue(json.opt("output")),
        )
        "thread_created" ->
            tool(ToolKind.OTHER, "Started a thread", json.str("targetModel"), childThreadId = json.str("targetThreadId"))
        "notification" -> notice(
            if (json.str("outcome") == "failed") NoticeLevel.WARNING else NoticeLevel.INFO, json.str("summary"),
        )
        "system_notice" -> notice(
            when (json.str("level")) {
                "info" -> NoticeLevel.INFO
                "error" -> NoticeLevel.ERROR
                else -> NoticeLevel.WARNING
            },
            json.str("message"),
        )
        "error" -> notice(NoticeLevel.ERROR, json.obj("failure")?.str("message"))
        "run_interrupt_result" -> notice(NoticeLevel.INFO, json.str("message"))
        "compaction" -> notice(NoticeLevel.INFO, "Context compacted")
        "handoff" -> notice(NoticeLevel.INFO, "Moved to ${json.str("toModel") ?: "another provider"}")
        "secret_request", "link_request", "handoff_request", "feedback_request" -> {
            val pending = listOf("secretStatus", "linkStatus", "handoffStatus", "feedbackStatus")
                .any { json.str(it) == "pending" }
            if (pending) notice(NoticeLevel.WARNING, "The agent needs an answer in the T3 Code desktop or web app.") else null
        }
        else -> null
    }
}

private fun displayValue(value: Any?): String? = when (value) {
    null, JSONObject.NULL -> null
    is String -> value
    is JSONObject -> if (value.length() == 0) null else value.toString(2)
    is JSONArray -> value.toString(2)
    else -> value.toString()
}?.ifEmpty { null }
