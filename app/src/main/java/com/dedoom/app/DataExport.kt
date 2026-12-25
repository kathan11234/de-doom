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
 * Privacy › Export my data: one JSON file the user saves where they like, with settings, routines, logs,
 * requests, penalties, app time counts and the look. Left out: private tasks and the saved daily app-time
 * history (each in its own file, never exported), what the partner sent (their data, not mine), and the PIN, the link code (the key to the partner link)
 * and the account's sign-in, which would let someone else in.
 */
object DataExport {
    internal val FILES = listOf("dedoom_db", "dedoom", "dedoom_usage", "dedoom_look")
    internal val SECRET = setOf("pair_code", "revoke_code", "pin_hash")

    /** What came from the partner: their name for me to see, their last update, and what they shared before. */
    private val PARTNER = listOf("partner_wire", "partner_nick", "link_segs")

    /** Also a kept unreadable copy ("….unreadable") and one kept per link ("partner_nick@…"). */
    internal fun left(key: String): Boolean =
        SECRET.any { key == it || key.startsWith("$it.") } || PARTNER.any { key == it || key.startsWith("$it.") || key.startsWith("$it@") }

    /** Privacy › Export my data: what the file has and what it leaves out. Keep in step with [FILES] and [left]. */
    const val INCLUDED = "Settings, routines, logs, requests, penalties and app time counts. " +
        "Includes contacts on your penalty list and your college place. The file is not encrypted."
    const val EXCLUDED = "Not included: your partner's data, private tasks, saved daily app-time history, PIN, link code and account sign-in."
    const val DONE = "Exported. $EXCLUDED"

    /** In discreet mode without the app's name, like the home screen icon. */
    fun fileName(discreet: Boolean): String = (if (discreet) "planner" else "de-doom") + "-export-${Clock.today()}.json"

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
                put(f, JsonObject(all.filterKeys { !left(it) }.toSortedMap().mapValues { (_, v) -> value(v) }))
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
