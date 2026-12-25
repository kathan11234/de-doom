package com.dedoom.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.mutableIntStateOf
import java.time.LocalDate

/**
 * App-time history on this phone (rules in AppHistoryCore.kt): the days this phone shared, and the days the
 * partner's phone sent. Its own database, never in a backup, the account or an export.
 */
object AppHistory {
    /** Bumped when rows change, so an open page reads them again. */
    val version = mutableIntStateOf(0)

    @Volatile private var db: Store0? = null
    private fun store(c: Context): Store0 = db ?: synchronized(this) { db ?: Store0(c.applicationContext).also { db = it } }

    /** One count at a time (a send and a switch turned off can meet). */
    private val counting = Any()

    /**
     * Brings the spans of [link] in line with the consent in force (null: off). Called when sharing
     * changes, on unlink, and before every count, so a consent from an older version is taken over too.
     */
    fun align(c: Context, link: String, consent: AppShareConsent?) {
        val s = store(c)
        synchronized(s) {
            val m = s.meta(link)
            if (m == null && consent == null) return
            val was = m ?: HistMeta(Db.newId(12))
            val next = was.copy(spans = AppHistoryCore.align(was.spans, consent, Clock.ms()))
            if (m == null || next != was) s.setMeta(link, next)
        }
    }

    /** Works out and keeps every day that isn't final, for every link (also one just unlinked). Not on the main thread. */
    fun record(c: Context) {
        val s = store(c)
        AppShare.linkId(c)?.let { align(c, it, AppShare.active(c)) }
        if (!AppUsage.hasAccess(c)) return
        synchronized(counting) {
            for (link in s.links()) AppHistoryCore.record(
                s, link, Clock.today(), Clock.ms(), AppUsage::usageDayStart, { Limits.appLabel(c, it) },
            ) { from, to -> AppUsage.totals(c, from, to) }
        }
    }

    /** What goes in [Wire.hist]: null while sharing is off. [maxBytes]: see [AppHistoryCore.page]. */
    fun page(c: Context, maxBytes: Int): HistPage? {
        val link = AppShare.linkId(c) ?: return null
        if (AppShare.active(c) == null) return null
        val w = Sync.partner(c)
        val can = (w?.histV ?: 0) >= AppHistoryCore.V
        return AppHistoryCore.page(store(c), link, w?.histAck, Clock.today(), Clock.ms(), if (can) maxBytes else 0, noAccess = !AppUsage.hasAccess(c))
    }

    /** What goes in [Wire.histAck]: how much of the partner's history is here. */
    fun ack(c: Context): HistAck? {
        val link = AppShare.linkId(c) ?: return null
        val src = Sync.partner(c)?.hist?.src ?: return null
        return HistAck(src, store(c).ack(link, src))
    }

    /**
     * The partner's new state [w] on [link], before it is saved ([was]: the one saved until now): keeps its
     * rows. True: send my state soon (my answer, or my next page).
     */
    fun receive(c: Context, link: String, was: Wire?, w: Wire): Boolean {
        val s = store(c)
        val answer = w.hist?.let { AppHistoryCore.receive(s, link, it) } == true
        if (w.hist != null) version.intValue++
        val next = AppShare.active(c) != null && (AppHistoryCore.sendNext(s, link, was?.histAck, w.histAck) || ((was?.histV ?: 0) < AppHistoryCore.V && w.histV >= AppHistoryCore.V))
        return answer || next
    }

    /** Days shared with this link before are still kept here (sharing on again brings them back). */
    fun hasHistory(c: Context): Boolean = runCatching { AppShare.linkId(c)?.let { store(c).mineRev(it) > 0 } }.getOrNull() == true

    /** Whether days shared before [since] (an earlier time of sharing with this partner) are shown to them too. */
    fun sharedBefore(c: Context, since: Long): Boolean =
        runCatching { AppShare.linkId(c)?.let { l -> store(c).meta(l)?.spans?.any { it.from < since } } }.getOrNull() == true

    /** What the partner's phone sent for [day] on this link. Not on the main thread. */
    fun theirs(c: Context, day: LocalDate): List<HistDay> {
        val link = AppShare.linkId(c) ?: return emptyList()
        return store(c).theirs(link, day.toString()).values.toList()
    }

    /** [HistStore] in SQLite. Rows are JSON: they are only ever read whole, by link and day or by revision. */
    private class Store0(c: Context) : SQLiteOpenHelper(c, "app_history.db", null, 1), HistStore {
        override fun onCreate(d: SQLiteDatabase) {
            d.execSQL("CREATE TABLE link(link TEXT PRIMARY KEY, meta TEXT NOT NULL)")
            d.execSQL("CREATE TABLE mine(link TEXT NOT NULL, day TEXT NOT NULL, rev INTEGER NOT NULL, json TEXT NOT NULL, PRIMARY KEY(link, day))")
            d.execSQL("CREATE INDEX mine_rev ON mine(link, rev)")
            d.execSQL("CREATE TABLE theirs(link TEXT NOT NULL, src TEXT NOT NULL, day TEXT NOT NULL, json TEXT NOT NULL, PRIMARY KEY(link, day, src))")
            d.execSQL("CREATE TABLE ack(link TEXT NOT NULL, src TEXT NOT NULL, rev INTEGER NOT NULL, PRIMARY KEY(link, src))")
        }

        override fun onUpgrade(d: SQLiteDatabase, from: Int, to: Int) {}

        private fun <T> rows(sql: String, vararg args: String, read: (android.database.Cursor) -> T): List<T> =
            readableDatabase.rawQuery(sql, args).use { q -> buildList { while (q.moveToNext()) add(read(q)) } }

        private fun day(s: String): HistDay? = runCatching { JsonCfg.decodeFromString(HistDay.serializer(), s) }.getOrNull()
        private fun json(d: HistDay) = JsonCfg.encodeToString(HistDay.serializer(), d)

        private fun put(d: SQLiteDatabase, table: String, vararg v: Pair<String, Any>) {
            val cv = ContentValues()
            v.forEach { (k, x) -> if (x is Int) cv.put(k, x) else cv.put(k, x.toString()) }
            d.insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }

        override fun meta(link: String): HistMeta? =
            rows("SELECT meta FROM link WHERE link=?", link) { it.getString(0) }.firstOrNull()
                ?.let { s -> runCatching { JsonCfg.decodeFromString(HistMeta.serializer(), s) }.getOrNull() }

        override fun setMeta(link: String, m: HistMeta) = put(writableDatabase, "link", "link" to link, "meta" to JsonCfg.encodeToString(HistMeta.serializer(), m))
        override fun links(): List<String> = rows("SELECT link FROM link") { it.getString(0) }

        override fun mine(link: String, day: String): HistDay? =
            rows("SELECT json FROM mine WHERE link=? AND day=?", link, day) { it.getString(0) }.firstOrNull()?.let(::day)

        override fun putMine(link: String, d: HistDay) = put(writableDatabase, "mine", "link" to link, "day" to d.day, "rev" to d.rev, "json" to json(d))

        override fun mineAfter(link: String, rev: Int): List<HistDay> =
            rows("SELECT json FROM mine WHERE link=? AND rev>CAST(? AS INTEGER) ORDER BY rev", link, rev.toString()) { it.getString(0) }.mapNotNull(::day)

        override fun mineRev(link: String): Int = rows("SELECT MAX(rev) FROM mine WHERE link=?", link) { it.getInt(0) }.firstOrNull() ?: 0

        override fun theirs(link: String, day: String): Map<String, HistDay> =
            rows("SELECT src, json FROM theirs WHERE link=? AND day=?", link, day) { it.getString(0) to day(it.getString(1)) }
                .mapNotNull { (src, d) -> d?.let { src to it } }.toMap()

        override fun putTheirs(link: String, src: String, days: List<HistDay>) {
            val d = writableDatabase
            d.beginTransaction()
            try {
                days.forEach { put(d, "theirs", "link" to link, "src" to src, "day" to it.day, "json" to json(it)) }
                d.setTransactionSuccessful()
            } finally {
                d.endTransaction()
            }
        }

        override fun ack(link: String, src: String): Int =
            rows("SELECT rev FROM ack WHERE link=? AND src=?", link, src) { it.getInt(0) }.firstOrNull() ?: 0

        override fun setAck(link: String, src: String, rev: Int) = put(writableDatabase, "ack", "link" to link, "src" to src, "rev" to rev)
    }
}
