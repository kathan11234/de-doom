package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class PrivateTasksTest {
    private val today = LocalDate.of(2026, 12, 12)
    private val yesterday = today.minusDays(1)
    private var clock = 1_000L
    private var ids = 0
    private fun TaskBook.addOk(title: String, day: LocalDate = today, note: String = ""): PrivateTask =
        (add(title, note, day, "t${ids++}", clock++) as TaskBook.Result.Ok).task
    private fun TaskBook.Result.undo() = (this as TaskBook.Result.Ok).undo!!

    @Test
    fun addTakesATitleOnlyAndCleansIt() {
        val b = TaskBook()
        val t = b.addOk("  Send\n  assignment  ")
        assertEquals("Send assignment", t.title)
        assertEquals("", t.note)
        assertEquals(today.toEpochDay(), t.day)
        assertFalse(t.done)
        assertEquals(TaskBook.Result.Invalid(TaskBook.TITLE_MISSING), b.add("   ", "", today, "x", 0))
        assertEquals(TaskBook.TITLE_MAX, b.addOk("a".repeat(300)).title.length)
        assertEquals(TaskBook.NOTE_MAX, b.addOk("n", note = "b".repeat(900)).note.length)
    }

    @Test
    fun openTasksComeFirstAndOnlyTheSelectedDayCounts() {
        val b = TaskBook()
        val a = b.addOk("A"); val c = b.addOk("C"); b.addOk("Other day", today.plusDays(2))
        b.toggle(a.id, clock++)
        assertEquals(listOf("C"), b.open(today).map { it.title })
        assertEquals(listOf("A"), b.completed(today).map { it.title })
        assertEquals(2, b.forDay(today).size)
        assertEquals(1, b.forDay(today.plusDays(2)).size)
        assertTrue(b.forDay(yesterday).isEmpty())
        c.hashCode()
    }

    @Test
    fun toggleCompletesAndReopensAndUndoPutsItBack() {
        val b = TaskBook()
        val t = b.addOk("Pack bag")
        val done = b.toggle(t.id, 50)
        assertTrue(b.get(t.id)!!.done)
        assertEquals("Task completed.", done.undo().message)
        b.undo(done.undo())
        assertEquals(t, b.get(t.id))
        b.toggle(t.id, 60)
        val reopen = b.toggle(t.id, 70)
        assertFalse(b.get(t.id)!!.done)
        assertEquals("Task reopened.", reopen.undo().message)
        b.undo(reopen.undo())
        assertTrue(b.get(t.id)!!.done)
    }

    @Test
    fun editChangesTitleNoteAndDateAndCanBeUndone() {
        val b = TaskBook()
        val t = b.addOk("Old")
        val r = b.edit(t.id, " New ", " a note ", today.plusDays(1))
        val e = b.get(t.id)!!
        assertEquals("New", e.title); assertEquals("a note", e.note); assertEquals(today.plusDays(1).toEpochDay(), e.day)
        assertTrue(b.forDay(today).isEmpty())
        b.undo(r.undo())
        assertEquals(t, b.get(t.id))
        assertEquals(TaskBook.Result.Invalid(TaskBook.TITLE_MISSING), b.edit(t.id, "", "", today))
        assertEquals(t, b.get(t.id))
    }

    @Test
    fun deleteRemovesAndUndoRestoresInPlace() {
        val b = TaskBook()
        val a = b.addOk("A"); val m = b.addOk("M"); val z = b.addOk("Z")
        val r = b.delete(m.id)
        assertNull(b.get(m.id))
        b.undo(r.undo())
        assertEquals(listOf(a, m, z), b.tasks)
    }

    @Test
    fun yesterdaysUnfinishedTasksShowOnlyWhenThereAreAnyAndMoveOnlyOnATap() {
        val b = TaskBook()
        assertTrue(b.leftFrom(today).isEmpty())
        val y = b.addOk("Print notes", yesterday)
        val yDone = b.addOk("Done already", yesterday).also { b.toggle(it.id, clock++) }
        b.addOk("Two days ago", today.minusDays(2))
        assertEquals(listOf(y.id), b.leftFrom(today).map { it.id })
        // Nothing moves by itself: still on yesterday until moveToToday.
        assertEquals(yesterday.toEpochDay(), b.get(y.id)!!.day)
        val r = b.moveToToday(y.id, today)
        assertEquals(today.toEpochDay(), b.get(y.id)!!.day)
        assertTrue(b.leftFrom(today).isEmpty())
        assertTrue(b.moveToToday(yDone.id, today) is TaskBook.Result.Invalid)
        b.undo(r.undo())
        assertEquals(yesterday.toEpochDay(), b.get(y.id)!!.day)
    }

    @Test
    fun theFileRoundTripsAndDropsNonsense() {
        val b = TaskBook()
        b.addOk("One", note = "n"); b.addOk("Two", yesterday)
        val back = TaskBook.decode(b.encode())
        assertEquals(b.tasks, back.tasks)
        val messy = """{"v":1,"tasks":[{"id":"a","title":"ok","day":1},{"id":"a","title":"dup","day":1},
            |{"id":"","title":"no id","day":1},{"id":"b","title":"  ","day":1},{"id":"c","title":"x","day":1,"extra":true}]}""".trimMargin()
        assertEquals(listOf("a", "c"), TaskBook.decode(messy).tasks.map { it.id })
    }

    /** The 5 am boundary is the app's: a task added at 1 am belongs to the day before. */
    @Test
    fun appDayRollsOverAtFiveAm() {
        assertEquals(yesterday, Rules.activityDay(LocalDateTime.of(2026, 12, 12, 4, 59)))
        assertEquals(today, Rules.activityDay(LocalDateTime.of(2026, 12, 12, 5, 0)))
    }

    // ------------------------------------------------------------ privacy guards

    @Test
    fun tasksAreNeverPartOfTheAccountBackup() {
        assertEquals(listOf("dedoom", "dedoom_db"), BackupSchema.FILES)
        assertNull(BackupSchema.kind("private_tasks", "tasks"))
        assertNull(BackupSchema.kind("dedoom", "private_tasks"))
        assertNull(BackupSchema.kind("dedoom_db", "tasks"))
    }

    private val main = File("src/main/java/com/dedoom/app").takeIf { it.isDirectory }
        ?: File("app/src/main/java/com/dedoom/app")

    /** Only the task files and the screens that show tasks may touch them; sync, backup, rules and logs never do. */
    @Test
    fun onlyTheTaskScreensReadTasks() {
        val allowed = setOf("PrivateTasks.kt", "PrivateTasksCore.kt", "Today.kt", "TaskSheets.kt", "MyTasksPage.kt", "MainActivity.kt")
        val users = main.listFiles()!!.filter { it.extension == "kt" && it.readText().contains(Regex("\\bPrivateTasks\\b|\\bTaskBook\\b|\\bPrivateTask\\b")) }
            .map { it.name }.toSet()
        assertTrue("unexpected readers: ${users - allowed}", (users - allowed).isEmpty())
        for (f in listOf("PrivateTasks.kt", "PrivateTasksCore.kt", "TaskSheets.kt", "MyTasksPage.kt")) {
            val text = File(main, f).takeIf { it.exists() }?.readText() ?: continue
            assertFalse("$f logs", text.contains("Store.log") || text.contains("Log.") || text.contains("println"))
            assertFalse("$f syncs", text.contains("Sync.") || text.contains("Account.") || text.contains("Rules.evaluate"))
        }
        val manifest = File(main.parentFile.parentFile.parentFile.parentFile, "AndroidManifest.xml").readText()
        assertTrue("system backup stays off", manifest.contains("android:allowBackup=\"false\""))
    }
    // ---------------------------------------------------------------- My Tasks page

    @Test fun upcomingAndOverdueSplitEveryUnfinishedTask() {
        val d = java.time.LocalDate.of(2026, 12, 25)
        val b = TaskBook()
        fun add(id: String, day: java.time.LocalDate, due: Int = -1) { b.add(id, "", day, id, 1L, due) }
        add("old", d.minusDays(9)); add("morning", d, 9 * 60); add("evening", d, 20 * 60)
        add("anytime", d); add("afterMidnight", d, 60); add("next", d.plusDays(3)); add("done", d.minusDays(1))
        b.toggle("done", 2L)
        val noon = 12 * 60
        assertEquals(listOf("old", "morning"), b.overdue(d, noon).map { it.id })
        // 1:00 am belongs to the end of this app day, so it is still ahead at noon.
        assertEquals(listOf("evening", "afterMidnight", "anytime", "next"), b.upcoming(d, noon).map { it.id })
        // At 2:00 am, still the same app day, it is late.
        assertEquals(listOf("old", "morning", "evening", "afterMidnight"), b.overdue(d, 2 * 60).map { it.id })
    }

    @Test fun anOverdueTaskCanBeMovedAndUndone() {
        val d = java.time.LocalDate.of(2026, 12, 25)
        val b = TaskBook()
        b.add("a", "", d.minusDays(4), "a", 1L)
        val r = b.edit("a", "a", "", d.plusDays(2)) as TaskBook.Result.Ok
        assertTrue(b.overdue(d, 600).isEmpty())
        assertEquals(listOf("a"), b.upcoming(d, 600).map { it.id })
        b.undo(r.undo!!)
        assertEquals(listOf("a"), b.overdue(d, 600).map { it.id })
    }

    @Test fun tasksAndSecretsStayOutOfTheExportAndItSaysSo() {
        assertTrue(DataExport.FILES.none { "task" in it || "history" in it || "account" in it })
        assertTrue(DataExport.SECRET.containsAll(listOf("pair_code", "revoke_code", "pin_hash")))
        for (left in listOf("private tasks", "app-time history", "PIN", "link code", "sign-in")) assertTrue(left, left in DataExport.EXCLUDED)
        assertTrue(DataExport.EXCLUDED in DataExport.DONE)
        assertTrue("everything" !in DataExport.DONE)
    }

    /** H1: a task older than yesterday was counted nowhere on Home. */
    @Test fun everyEarlierOpenTaskIsLeftAndCanBeMoved() {
        val b = TaskBook()
        val old = b.addOk("Old", today.minusDays(3))
        val y = b.addOk("Yesterday", yesterday)
        b.addOk("Today")
        b.toggle(b.addOk("Done", today.minusDays(5)).id, clock++)
        assertEquals(listOf(old.id, y.id), b.leftEarlier(today).map { it.id })
        assertTrue(b.moveToToday(old.id, today) is TaskBook.Result.Ok)
        assertEquals(listOf(y.id), b.leftEarlier(today).map { it.id })
        assertTrue("already today's", b.moveToToday(old.id, today) is TaskBook.Result.Invalid)
    }

    /** H7: Home puts the earliest due time first, like the My Tasks page. */
    @Test fun openTasksComeEarliestDueTimeFirst() {
        val b = TaskBook()
        b.add("A", "", today, "a", 1L)
        b.add("B", "", today, "b", 2L, 17 * 60)
        b.add("C", "", today, "c", 3L, 9 * 60)
        b.add("D", "", today, "d", 4L, 60)
        assertEquals(listOf("c", "b", "d", "a"), b.open(today).map { it.id })
        assertTrue(b.late(b.get("b")!!, today, 17 * 60 + 30))
        assertFalse(b.late(b.get("a")!!, today, 17 * 60 + 30))
    }
}
