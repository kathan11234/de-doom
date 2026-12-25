package com.dedoom.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * "My Tasks": a private checklist that only lives on this phone.
 *
 * Pure Kotlin (no Android), so the rules are unit tested. [PrivateTasks] stores it in one file in the
 * app's no-backup folder. Nothing here is ever logged, synced to the partner or the server, included in
 * the account backup, or read by the rules: tasks never affect streaks, penalties, routines or app locks.
 */
@Serializable
data class PrivateTask(
    val id: String,
    val title: String,
    val note: String = "",
    /** The app day (5 am to 5 am) the task is for, as an epoch day. */
    val day: Long,
    val done: Boolean = false,
    val created: Long = 0,
    val doneAt: Long = 0,
    /** Optional due time, minutes after midnight (-1 = none). Older files have none. */
    val due: Int = -1,
)

/** What one change replaced, so it can be put back: [before] null = the change added [id]. */
data class TaskUndo(val message: String, val id: String, val before: PrivateTask?, val index: Int = -1)

@Serializable
private data class TaskFile(val v: Int = 1, val tasks: List<PrivateTask> = emptyList())

class TaskBook(tasks: List<PrivateTask> = emptyList()) {
    var tasks: List<PrivateTask> = tasks
        private set

    sealed interface Result {
        data class Ok(val task: PrivateTask, val undo: TaskUndo? = null) : Result
        data class Invalid(val message: String) : Result
    }

    fun forDay(day: LocalDate): List<PrivateTask> = tasks.filter { it.day == day.toEpochDay() }

    /** Open tasks first (earliest due time first, then oldest first), then completed ones (most recently completed first). */
    fun open(day: LocalDate) = forDay(day).filter { !it.done }.sortedWith(BY_TIME)
    fun completed(day: LocalDate) = forDay(day).filter { it.done }.sortedByDescending { it.doneAt }

    /** Unfinished tasks from the app day before [today]. Shown only when there are any; never moved by themselves. */
    fun leftFrom(today: LocalDate) = open(today.minusDays(1))

    /** Unfinished tasks from every app day before [today], oldest first: a task forgotten for days still counts. */
    fun leftEarlier(today: LocalDate) = tasks.filter { !it.done && it.day < today.toEpochDay() }.sortedWith(BY_TIME)

    /**
     * Unfinished and past their time at [nowMin] (minutes after midnight) on the app day [today]: from an
     * earlier day, or due earlier today. Oldest first.
     */
    fun overdue(today: LocalDate, nowMin: Int): List<PrivateTask> = tasks.filter { !it.done && late(it, today, nowMin) }.sortedWith(BY_TIME)

    /** Unfinished and still ahead: today's that aren't overdue, then every later day's. */
    fun upcoming(today: LocalDate, nowMin: Int): List<PrivateTask> =
        tasks.filter { !it.done && it.day >= today.toEpochDay() && !late(it, today, nowMin) }.sortedWith(BY_TIME)

    fun late(t: PrivateTask, today: LocalDate, nowMin: Int): Boolean =
        t.day < today.toEpochDay() || t.day == today.toEpochDay() && t.due >= 0 && inDay(t.due) < inDay(nowMin)

    fun get(id: String) = tasks.firstOrNull { it.id == id }

    fun add(title: String, note: String, day: LocalDate, id: String, now: Long, due: Int = -1): Result {
        val t = cleanTitle(title) ?: return Result.Invalid(TITLE_MISSING)
        if (get(id) != null) return Result.Invalid("Couldn't add the task. Try again.")
        val task = PrivateTask(id, t, cleanNote(note), day.toEpochDay(), created = now, due = cleanDue(due))
        tasks = tasks + task
        return Result.Ok(task)
    }

    /** [due] null keeps the task's due time. */
    fun edit(id: String, title: String, note: String, day: LocalDate, due: Int? = null): Result {
        val old = get(id) ?: return Result.Invalid(GONE)
        val t = cleanTitle(title) ?: return Result.Invalid(TITLE_MISSING)
        val new = old.copy(title = t, note = cleanNote(note), day = day.toEpochDay(), due = if (due == null) old.due else cleanDue(due))
        replace(new)
        return Result.Ok(new, TaskUndo("Task saved.", id, old))
    }

    /** Completes an open task or reopens a completed one. */
    fun toggle(id: String, now: Long): Result {
        val old = get(id) ?: return Result.Invalid(GONE)
        val new = if (old.done) old.copy(done = false, doneAt = 0) else old.copy(done = true, doneAt = now)
        replace(new)
        return Result.Ok(new, TaskUndo(if (new.done) "Task completed." else "Task reopened.", id, old))
    }

    fun delete(id: String): Result {
        val i = tasks.indexOfFirst { it.id == id }
        if (i < 0) return Result.Invalid(GONE)
        val old = tasks[i]
        tasks = tasks.filterIndexed { k, _ -> k != i }
        return Result.Ok(old, TaskUndo("Task deleted.", id, old, i))
    }

    /** Moves an unfinished task from an earlier day to [today]. Only on an explicit tap. */
    fun moveToToday(id: String, today: LocalDate): Result {
        val old = get(id) ?: return Result.Invalid(GONE)
        if (old.done || old.day >= today.toEpochDay()) return Result.Invalid("This task can't be moved.")
        val new = old.copy(day = today.toEpochDay())
        replace(new)
        return Result.Ok(new, TaskUndo("Moved to today.", id, old))
    }

    fun undo(u: TaskUndo) {
        val before = u.before
        if (before == null) { tasks = tasks.filter { it.id != u.id }; return }
        tasks = if (get(u.id) != null) tasks.map { if (it.id == u.id) before else it }
        else tasks.toMutableList().apply { add(u.index.coerceIn(0, size), before) }
    }

    private fun replace(t: PrivateTask) { tasks = tasks.map { if (it.id == t.id) t else it } }

    fun encode(): String = json.encodeToString(TaskFile.serializer(), TaskFile(tasks = tasks))

    companion object {
        /** An app day starts at 5 am: 1:00 am is late in it, not early. */
        private fun inDay(min: Int) = (min - Limits.RESET_MIN).mod(24 * 60)
        private val BY_TIME = compareBy<PrivateTask>({ it.day }, { if (it.due < 0) Int.MAX_VALUE else inDay(it.due) }, { it.created })

        const val TITLE_MAX = 100
        const val NOTE_MAX = 500
        const val TITLE_MISSING = "Enter a task title."
        private const val GONE = "This task no longer exists."
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun cleanTitle(s: String): String? =
            s.replace(Regex("\\s+"), " ").trim().take(TITLE_MAX).trim().ifEmpty { null }

        fun cleanNote(s: String): String = s.trim().take(NOTE_MAX)

        /** A due time in minutes after midnight, or -1 for none. */
        fun cleanDue(m: Int): Int = if (m in 0 until 24 * 60) m else -1

        /** Reads a stored file; tasks that don't make sense are dropped. Throws on a file that isn't ours. */
        fun decode(text: String): TaskBook {
            val f = json.decodeFromString(TaskFile.serializer(), text)
            val seen = HashSet<String>()
            val ok = f.tasks.filter { t ->
                t.id.isNotBlank() && cleanTitle(t.title) != null && t.day in -100_000L..1_000_000L && seen.add(t.id)
            }
            return TaskBook(ok)
        }
    }
}
