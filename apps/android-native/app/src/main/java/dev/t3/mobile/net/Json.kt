package dev.t3.mobile.net

import java.time.Instant
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject

// Android's optString turns a JSON null into "null", so reads go through these instead.
internal fun JSONObject.str(key: String): String? = opt(key) as? String
internal fun JSONObject.obj(key: String): JSONObject? = opt(key) as? JSONObject
internal fun JSONObject.arr(key: String): JSONArray? = opt(key) as? JSONArray
internal fun JSONObject.long(key: String): Long? = (opt(key) as? Number)?.toLong()
internal fun JSONObject.int(key: String): Int? = (opt(key) as? Number)?.toInt()
internal fun JSONObject.bool(key: String): Boolean = opt(key) == true
internal fun JSONObject.time(key: String): Long? = str(key)?.let(::parseTime)

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? JSONObject }

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? String }

internal fun parseTime(value: String): Long? = runCatching {
    Instant.parse(value).toEpochMilli()
}.recoverCatching {
    OffsetDateTime.parse(value).toInstant().toEpochMilli()
}.getOrNull()

/** Skips null values, so optional fields are absent on the wire rather than null. */
internal fun jsonOf(vararg entries: Pair<String, Any?>): JSONObject = JSONObject().apply {
    for ((key, value) in entries) if (value != null) put(key, value)
}

internal inline fun <reified T : Enum<T>> wireEnum(value: String?, wire: (T) -> String, default: T): T =
    enumValues<T>().firstOrNull { wire(it) == value } ?: default
