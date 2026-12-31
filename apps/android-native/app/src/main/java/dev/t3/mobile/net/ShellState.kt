package dev.t3.mobile.net

import org.json.JSONObject

/** Folds `orchestration.subscribeShell` items into [T3Shell]; see `state/shellReducer.ts`. */
internal class ShellState {
    private class Row(val json: JSONObject, val thread: T3Thread?, val sortAt: Long)

    private val projects = LinkedHashMap<String, T3Project>()
    private val threads = LinkedHashMap<String, Row>()
    /** Kept across snapshots: an older server's rows name only the selected instance. */
    private val observed = HashMap<String, Set<String>>()
    var sequence: Long? = null
        private set
    var eventLogId: String? = null
        private set

    fun thread(id: String): JSONObject? = threads[id]?.json

    /** Remembers agents seen in an opened thread. True when that adds one. */
    fun observe(threadId: String, providerIds: List<String>): Boolean {
        val held = observed[threadId].orEmpty()
        if (held.containsAll(providerIds)) return false
        observed[threadId] = held + providerIds
        return true
    }

    /** False when a patch names an unknown thread: subscribe again from a snapshot. */
    fun apply(item: JSONObject): Boolean {
        val kind = item.str("kind")
        when (kind) {
            "snapshot" -> {
                // Only refreshes repository identities, which this app does not show. Its thread
                // list is empty, and on a resume its sequence is ahead of the rows that follow.
                if (item.has("resolvedRepositoryIdentityRoots")) return true
                val snapshot = item.obj("snapshot") ?: return false
                projects.clear()
                threads.clear()
                snapshot.arr("projects").objects().forEach(::putProject)
                snapshot.arr("threads").objects().forEach(::putThread)
                sequence = snapshot.long("snapshotSequence")
                eventLogId = snapshot.str("eventLogId") ?: eventLogId
                return true
            }
            "synchronized" -> {
                eventLogId = item.str("eventLogId") ?: eventLogId
                return true
            }
        }
        val next = item.long("sequence") ?: return true
        if (next <= (sequence ?: return false)) return true
        val active = item.str("location") == "active"
        when (kind) {
            "project.updated" -> item.obj("project")?.let(::putProject)
            "project.removed" -> projects.remove(item.str("projectId"))
            "thread.updated" -> item.obj("thread")?.let {
                if (active) putThread(it) else threads.remove(it.str("id"))
            }
            "thread.patched" -> {
                val id = item.str("threadId")
                if (!active) threads.remove(id)
                else {
                    val json = threads[id]?.json ?: return false
                    item.obj("patch")?.let { patch -> patch.keys().forEach { json.put(it, patch.get(it)) } }
                    putThread(json)
                }
            }
            "thread.removed" -> threads.remove(item.str("threadId"))
        }
        sequence = next
        return true
    }

    /** The next subscription starts from a snapshot. Rows stay until it arrives. */
    fun invalidate() {
        sequence = null
    }

    fun clear() {
        projects.clear()
        threads.clear()
        observed.clear()
        sequence = null
        eventLogId = null
    }

    fun view() = T3Shell(
        projects = projects.values.sortedWith(compareByDescending<T3Project> { it.pinned }.thenBy { it.title.lowercase() }),
        threads = withFamilyProviders(
            threads.values
                .sortedWith(compareByDescending<Row> { it.thread?.pinned == true }.thenByDescending { it.sortAt })
                .mapNotNull { it.thread },
        ),
    )

    /** Adds the agents of child threads to every thread above them. */
    private fun withFamilyProviders(list: List<T3Thread>): List<T3Thread> {
        val byId = list.associateBy { it.id }
        val ids = HashMap<String, LinkedHashSet<String>>()
        for (thread in list) {
            val own = thread.providerIds + observed[thread.id].orEmpty()
            val visited = HashSet<String>()
            var at: T3Thread? = thread
            while (at != null && visited.add(at.id)) {
                // Seed with the thread's own selection so it stays first.
                ids.getOrPut(at.id) { LinkedHashSet(byId.getValue(at.id).providerIds) }.addAll(own)
                at = at.parentThreadId?.let(byId::get)
            }
        }
        return list.map { thread ->
            val all = ids.getValue(thread.id).toList()
            if (all == thread.providerIds) thread else thread.copy(providerIds = all)
        }
    }

    private fun putProject(json: JSONObject) {
        project(json)?.let { projects[it.id] = it }
    }

    private fun putThread(json: JSONObject) {
        val id = json.str("id") ?: return
        // Streaming moves updatedAt, which would shuffle the list while agents work.
        val sortAt = json.time("latestUserAuthoredMessageAt") ?: json.time("latestUserMessageAt")
            ?: json.time("createdAt") ?: 0
        threads[id] = Row(json, threadRow(json), sortAt)
    }
}

/** Folds the config stream's provider lists. */
internal class ProviderState {
    private var providers = LinkedHashMap<String, JSONObject>()

    /** True when the providers changed. */
    fun apply(event: JSONObject): Boolean {
        val next = when (event.str("type")) {
            "snapshot", "compactSnapshot" -> event.obj("config")?.arr("providers")
            "providerStatuses", "providerStatusDeltas" -> event.obj("payload")?.arr("providers")
            else -> null
        } ?: return false
        val rows = LinkedHashMap<String, JSONObject>()
        for (row in next.objects()) {
            val id = row.str("instanceId") ?: continue
            // A delta leaves out models equal to the ones last sent.
            if (!row.has("models")) providers[id]?.arr("models")?.let { row.put("models", it) }
            rows[id] = row
        }
        providers = rows
        return true
    }

    fun clear() = providers.clear()

    fun view(): List<T3Provider> = providers.values.mapNotNull(::provider)
}
