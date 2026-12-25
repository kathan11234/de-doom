package com.dedoom.app

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.serialization.Serializable

/** One kept update. [text] may be empty (a partner line says it all in [title]). [icon]: a [Glyph]'s name, if known.
 * [need]: it is also a [Need], which stays in the list until dealt with, so it is not counted a second time. */
@Serializable
data class InboxItem(
    val id: String,
    val at: Long,
    val title: String,
    val text: String = "",
    val seen: Boolean = false,
    val icon: String = "",
    val need: Boolean = false,
)

/** The inbox's rules. Plain Kotlin, unit-tested in InboxCoreTest. Lists are newest first. */
object InboxCore {
    const val MAX = 100
    const val KEEP_MS = 14 * 24 * 3600_000L

    /** [fresh] in the order they were told, put on top of [old]; then the old ones go ([prune]). */
    fun add(old: List<InboxItem>, fresh: List<InboxItem>, now: Long): List<InboxItem> = prune(fresh + old, now)

    fun prune(items: List<InboxItem>, now: Long): List<InboxItem> = items.filter { now - it.at < KEEP_MS }.take(MAX)

    fun unread(items: List<InboxItem>): Int = items.count { !it.seen }

    /** [id] read; the others stay as they are. */
    fun seen(items: List<InboxItem>, id: String): List<InboxItem> = items.map { if (it.id == id && !it.seen) it.copy(seen = true) else it }

    /** The unread item (or [Need]) the droplet has not moved for yet: newer than [shown]. Reading one never makes an older one news. */
    fun news(items: List<InboxItem>, shown: String): String? {
        val at = items.indexOfFirst { !it.seen || it.need }
        val last = items.indexOfFirst { it.id == shown }
        return if (at >= 0 && (last < 0 || at < last)) items[at].id else null
    }

    /** What the red badge says; empty: no badge. */
    fun badge(unread: Int): String = if (unread <= 0) "" else if (unread > 99) "99+" else "$unread"

    /** [age] as the list says it: "5 min ago". */
    fun ago(at: Long, now: Long): String = age(at, now).let { if (it == "Now") it else "$it ago" }

    /** "Now", "5 min", "3 h", "2 d". */
    fun age(at: Long, now: Long): String {
        val m = (now - at) / 60_000
        return when {
            m < 1 -> "Now"
            m < 60 -> "$m min"
            m < 24 * 60 -> "${m / 60} h"
            else -> "${m / 1440} d"
        }
    }
}

/**
 * The notification history (from the droplet beside the dock, NowBell.kt): every notification de-doom shows
 * ([Notif.show]) is kept here too, even with notifications off. Not the live countdowns: those are what the
 * droplet shows. An item is read once it is tapped in the list ([InboxPanel]). Stays on this phone: the key is not on
 * the backup's list ([BackupSchema]).
 */
object Inbox {
    private const val KEY = "inbox"
    /** The newest update the droplet has already grown for, so each arrival plays once. */
    private const val SHOWN = "inbox_shown"

    fun shown(c: Context): String = Db.str(c, SHOWN)
    fun setShown(c: Context, id: String) = Db.setStr(c, SHOWN, id)

    /** Bumped when the list changes, so the bell and the page read it again. */
    val version = mutableIntStateOf(0)

    fun items(c: Context): List<InboxItem> = InboxCore.prune(Db.getList(c, KEY, InboxItem.serializer()), Clock.ms())

    /** Adds one entry per row (title to text). [seen]: already dealt with (an alarm), so it is not counted.
     * [needs]: the titles of those that are a [Need] too. */
    fun add(c: Context, rows: List<Pair<String, String>>, seen: Boolean = false, icon: Glyph? = null, needs: Set<String> = emptySet()) {
        if (rows.isEmpty()) return
        val now = Clock.ms()
        val fresh = rows.map { (title, text) -> InboxItem(Db.newId(), now, title, text, seen || title in needs, icon?.name.orEmpty(), title in needs) }
        Db.update(c, KEY, InboxItem.serializer()) { InboxCore.add(it, fresh, now) }
        version.intValue++
    }

    fun markSeen(c: Context, id: String) {
        if (items(c).none { it.id == id && !it.seen }) return
        Db.update(c, KEY, InboxItem.serializer()) { InboxCore.seen(it, id) }
        version.intValue++
    }
}
