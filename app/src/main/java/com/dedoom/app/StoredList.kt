package com.dedoom.app

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/*
 * Stored JSON lists that never lose entries. Plain Kotlin, unit-tested in StoredListTest.
 *
 * Up to 0.4.9 (build 63), one entry this version couldn't read (a newer kind of rule, a downgrade, a restore)
 * made the whole list read as empty, and the next write saved that empty list over it: every break or
 * penalty gone. Now each entry is read on its own. Entries this version can't read are kept as they are
 * and written back after the rest, so a version that knows them still finds them. A value that isn't a
 * list at all is never overwritten unseen: [Db] moves it aside first.
 */
object StoredList {
    class Read<T>(
        /** The entries this version understands, in stored order. */
        val items: List<T>,
        /** Entries it can't read, exactly as stored. */
        val unread: List<JsonElement>,
        /** True when the stored text isn't a JSON list at all. */
        val broken: Boolean,
    )

    fun <T> read(stored: String?, ser: KSerializer<T>): Read<T> {
        if (stored == null) return Read(emptyList(), emptyList(), false)
        // The usual case: every entry reads, at the same cost as before.
        runCatching { JsonCfg.decodeFromString(ListSerializer(ser), stored) }
            .onSuccess { return Read(it, emptyList(), false) }
        val arr = runCatching { JsonCfg.parseToJsonElement(stored) }.getOrNull() as? JsonArray
            ?: return Read(emptyList(), emptyList(), true)
        val items = ArrayList<T>(arr.size)
        val unread = ArrayList<JsonElement>()
        for (e in arr) {
            runCatching { JsonCfg.decodeFromJsonElement(ser, e) }
                .onSuccess { items += it }
                .onFailure { unread += e }
        }
        return Read(items, unread, false)
    }

    /** [items] as stored text, followed by the [unread] entries kept from before. */
    fun <T> write(items: List<T>, ser: KSerializer<T>, unread: List<JsonElement> = emptyList()): String =
        if (unread.isEmpty()) JsonCfg.encodeToString(ListSerializer(ser), items)
        else JsonArray(items.map { JsonCfg.encodeToJsonElement(ser, it) } + unread).toString()
}
