package com.dedoom.app

import android.content.Context
import android.net.Uri
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Privacy › Export my data: everything de-doom keeps on this phone, as one JSON file the user saves where
 * they like. Settings, routines, logs, requests, penalties, app time and the look. Left out: the PIN, the
 * link code (the key to the partner link) and the account's sign-in, which would let someone else in.
 */
object DataExport {
    private val FILES = listOf("dedoom_db", "dedoom", "dedoom_usage", "dedoom_look")
    private val SECRET = setOf("pair_code", "revoke_code", "pin_hash")

    fun fileName(): String = "de-doom-export-${Clock.today()}.json"

    /** A stored value as JSON: lists and objects stored as JSON text are embedded as they are. */
    private fun value(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is String -> if (v.startsWith("[") || v.startsWith("{")) runCatching { JsonCfg.parseToJsonElement(v) }.getOrElse { JsonPrimitive(v) } else JsonPrimitive(v)
        is Set<*> -> kotlinx.serialization.json.JsonArray(v.map { JsonPrimitive(it?.toString()) })
        else -> JsonPrimitive(v.toString())
    }

    fun json(c: Context): String {
        val root = buildJsonObject {
            put("app", "de-doom")
            put("version", BuildConfig.VERSION_NAME)
            put("exported_at", Clock.ms())
            for (f in FILES) {
                val all = c.getSharedPreferences(f, Context.MODE_PRIVATE).all
                put(f, JsonObject(all.filterKeys { it !in SECRET }.toSortedMap().mapValues { (_, v) -> value(v) }))
            }
        }
        return JsonCfg.encodeToString(JsonObject.serializer(), root)
    }

    /** Writes the export to [uri] (from the system's save dialog). */
    fun write(c: Context, uri: Uri) {
        val text = json(c)
        c.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("Couldn't open the file")
        Store.log(c, "EXPORT", "Data exported (${text.length / 1024} KB)")
    }
}
