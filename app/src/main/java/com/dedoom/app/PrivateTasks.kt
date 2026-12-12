package com.dedoom.app

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.mutableIntStateOf
import java.io.File
import java.time.LocalDate
import java.util.UUID

/**
 * Stores [TaskBook] on this phone only: one file in the app's no-backup folder (Android leaves it out of
 * cloud backups and device-to-device transfer), outside the two files the account backup reads
 * (BackupSchema.FILES). Sync, the rules and the Log never read it, and nothing here logs a task.
 */
object PrivateTasks {
    private const val FILE = "private_tasks.json"

    /** Bumped on every change, so screens showing tasks recompose. */
    val version = mutableIntStateOf(0)

    /** True when the file could not be read or written: changes then last until the app closes. */
    @Volatile var unavailable = false
        private set

    private var book: TaskBook? = null

    private fun file(c: Context) = AtomicFile(File(c.applicationContext.noBackupFilesDir, FILE))

    @Synchronized
    fun book(c: Context): TaskBook {
        book?.let { return it }
        val f = file(c)
        val loaded = if (!f.baseFile.exists()) TaskBook() else try {
            TaskBook.decode(String(f.readFully(), Charsets.UTF_8))
        } catch (e: Exception) {
            // Keep the unreadable file aside (never deleted) and start empty, without logging its contents.
            runCatching { f.baseFile.copyTo(File(f.baseFile.parentFile, "$FILE.unreadable"), overwrite = true) }
            unavailable = true
            TaskBook()
        }
        book = loaded
        return loaded
    }

    /** Runs [change] on the book and saves it. Returns what the change returned. */
    @Synchronized
    fun <T> change(c: Context, change: (TaskBook) -> T): T {
        val b = book(c)
        val r = change(b)
        save(c, b)
        version.intValue++
        return r
    }

    private fun save(c: Context, b: TaskBook) {
        val f = file(c)
        val out = try { f.startWrite() } catch (e: Exception) { unavailable = true; return }
        try {
            out.write(b.encode().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
            unavailable = false
        } catch (e: Exception) {
            f.failWrite(out)
            unavailable = true
        }
    }

    fun newId(): String = UUID.randomUUID().toString()

    /** The current app day: before 5 am still counts as the day before (same rule as the routines). */
    fun appDay(): LocalDate = Rules.activityDay(Clock.now())
}
