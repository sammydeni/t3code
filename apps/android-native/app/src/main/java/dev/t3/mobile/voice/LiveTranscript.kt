package dev.t3.mobile.voice

import org.json.JSONArray
import org.json.JSONObject

/** Folds TinyASR streaming events into the text heard so far. */
internal class LiveTranscript {
    private val committed = StringBuilder()
    private var open = JSONArray()
    private var tail = JSONArray()

    fun accept(events: String): String {
        val array = JSONArray(events)
        for (i in 0 until array.length()) {
            val event: JSONObject = array.getJSONObject(i)
            when (event.getString("type")) {
                // Final words are sent once; they also leave the provisional region.
                "commit" -> {
                    committed.appendWords(event.getJSONArray("words"))
                    open = JSONArray()
                    tail = JSONArray()
                }
                // Each partial replaces the previous one.
                "partial" -> {
                    open = event.getJSONArray("open")
                    tail = event.getJSONArray("tail")
                }
            }
        }
        return StringBuilder(committed).appendWords(open).appendWords(tail).toString()
    }
}

internal fun StringBuilder.appendWords(words: JSONArray): StringBuilder {
    for (i in 0 until words.length()) {
        val word = words.getJSONObject(i)
        if (isNotEmpty() && !word.optBoolean("join")) append(' ')
        append(word.getString("text"))
    }
    return this
}
