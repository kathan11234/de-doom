package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EventTextTest {
    @Test fun lengthsAndTimesStayOnOneLine() {
        val g = "\u00A0"
        assertEquals("6:09${g}am–12:55${g}pm (6${g}h${g}45${g}min)", EventText.unbroken("6:09 am–12:55 pm (6 h 45 min)"))
        assertEquals("Slept 8${g}h${g}21${g}m, up 3 times (12${g}m)", EventText.unbroken("Slept 8 h 21 m, up 3 times (12 m)"))
        assertEquals("1${g}d${g}3${g}h", EventText.unbroken("1 d 3 h"))
        assertEquals("2 apps, 5 minutes on 24 Dec", EventText.unbroken("2 apps, 5 minutes on 24 Dec"))
        assertEquals("INSTALL_\u200BFAILED", EventText.unbroken("INSTALL_FAILED"))
    }

    /** Written as a variable or a constant at the call. Add a new one here with the types it can hold. */
    private val named = mapOf(
        "type" to listOf("WAKE_DONE", "WAKE_ON_TIME", "WAKE_LATE"),
        "SpanRec.SYNC_OFFLINE" to listOf(SpanRec.SYNC_OFFLINE),
        "SpanRec.PARTNER_GAP" to listOf(SpanRec.PARTNER_GAP),
    )

    /** The second argument of every Store.log and Store.logTech call in the app. */
    private fun calls(): List<Pair<String, String>> = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { f ->
        // "MORE_${if (x) "OK" else "NO"}" is two whole words.
        val src = f.readText().replace(Regex("""\"([A-Z_]+)\$\{if \([^)]*\) "([A-Z_]+)" else "([A-Z_]+)"\}\"""")) { m -> m.groupValues.let { "\"${it[1]}${it[2]}\" \"${it[1]}${it[3]}\"" } }
        Regex("""Store\.log(Tech)?\(""").findAll(src).filter { src[it.range.first - 1] != '[' }.map { m ->
            var depth = 0
            var i = m.range.last + 1
            val commas = mutableListOf(i)
            while (depth >= 0 && commas.size < 3) {
                when (src[i]) { '(' -> depth++; ')' -> depth--; ',' -> if (depth == 0) commas += i }
                i++
            }
            f.name to src.substring(commas[1] + 1, if (commas.size > 2) commas[2] else i - 1).trim()
        }
    }.toList()

    private val types by lazy {
        calls().flatMap { (file, arg) ->
            val found = Regex(""""([A-Z][A-Z_]+)"""").findAll(arg).map { it.groupValues[1] }.toList().ifEmpty { named[arg].orEmpty() }
            assertTrue("$file logs $arg: which types are those?", found.isNotEmpty())
            found
        }.toSet()
    }

    @Test fun everyTypeTheAppLogsHasATitleAndAnIcon() {
        assertTrue("only ${types.size} found", types.size > 90)
        assertEquals(emptyList<String>(), types.filter { EventText.title(it) == EventText.UNKNOWN })
        assertEquals(emptyList<String>(), types.filter { logGlyph(it).first == Glyph.HISTORY })
    }

    @Test fun anUnknownTypeIsNoCodeWord() {
        assertEquals("Something changed", EventText.title("FROM_THE_FUTURE"))
        assertEquals("Something changed", EventText.title("FROM_THE_FUTURE", theirs = true))
    }

    @Test fun titlesThatNameASideTurnRound() {
        assertEquals("Unlocked by your partner", EventText.title("UNLOCK_GIVEN"))
        assertEquals("Unlocked by you", EventText.title("UNLOCK_GIVEN", theirs = true))
        assertEquals("Workout complete", EventText.title("WORKOUT", theirs = true))
        for (t in types) if (Regex("partner", RegexOption.IGNORE_CASE).containsMatchIn(EventText.title(t)) && t !in setOf("PARTNER_GAP", "LINK_CANCEL"))
            assertNotEquals(t, EventText.title(t), EventText.title(t, theirs = true))
    }

    private fun swaps(type: String, mine: String, theirs: String) = assertEquals(theirs, Sides.swap(type, mine))

    @Test fun whoDidIt() {
        swaps("NIGHT_TONIGHT", "You set tonight's Night Lock to start at 11:00 pm (tonight only)", "They set tonight's Night Lock to start at 11:00 pm (tonight only)")
        swaps("NIGHT_TONIGHT", "You set tonight's Night Lock back to your weekly plan (11:00 pm)", "They set tonight's Night Lock back to their weekly plan (11:00 pm)")
        swaps("NIGHT_PLAN", "You restarted the Night Lock weekly plan from week 1", "They restarted the Night Lock weekly plan from week 1")
        swaps("UNLOCK_GIVEN", "Your partner unlocked your phone for 30 min, until 9:00 pm", "You unlocked their phone for 30 min, until 9:00 pm")
        swaps("LIMIT_SET", "YouTube: 15 min a day, set by your partner", "YouTube: 15 min a day, set by you")
        swaps("LIMIT_OFF", "YouTube: daily limit removed by your partner", "YouTube: daily limit removed by you")
        swaps("NIGHT_START", "Started at 11:00 pm, set by you for tonight", "Started at 11:00 pm, set by them for tonight")
        swaps("NIGHT_START", "Started at 11:00 pm, set by your partner", "Started at 11:00 pm, set by you")
        swaps("EXAM", "Exam night set by your partner: study until 1:00 am", "Exam night set by you: study until 1:00 am")
        swaps("PENALTY_ENDED", "Ended early by your partner", "Ended early by you")
        swaps("EXTRA_GIVEN", "30 min for your partner, until 9:00 pm", "30 min for you, until 9:00 pm")
        swaps("SHARE", "Sharing Workout with your partner", "Sharing Workout with you")
        swaps("SICK", "Sick day asked: needs partner's OK", "Sick day asked: needs your OK")
        swaps("SYNC_ERROR", "Your update was too large to send (70 KB)", "Their update was too large to send (70 KB)")
        swaps("SYNC_FIRST", "Received your partner's first update on this link", "Received your first update on this link")
        swaps("WORKOUT", "20 push-ups (today 20 push-ups)", "20 push-ups (today 20 push-ups)")
    }

    @Test fun permissionsAndChanges() {
        swaps("CTL_ACCESS", "You turned off your partner's access to Night Lock", "They turned off your access to Night Lock")
        swaps("CTL_ACCESS", "Your partner can ask to change Alarms; you approve each change", "You can ask to change Alarms; they approve each change")
        swaps("APP_LOCKS_ON", "Your partner can set Night Lock rules for all apps", "You can set Night Lock rules for all apps")
        swaps("APP_LOCKS_OFF", "Your partner can no longer change your app locks", "You can no longer change their app locks")
        swaps("CTL_DECLINED", "You declined: Study goal: 60 min a day", "They declined: Study goal: 60 min a day")
        swaps("CTL_REFUSED", "Your partner's change wasn't applied (Delete alarm): you haven't allowed this", "Your change wasn't applied (Delete alarm): they haven't allowed this")
        swaps("PARTNER_LOCKS_NO", "Your partner's change to Locked at night wasn't applied: YouTube (you changed it after they last saw it)", "Your change to Locked at night wasn't applied: YouTube (they changed it after you last saw it)")
    }

    @Test fun nothingSomeoneTypedChanges() {
        swaps("CTL_SENT", "You sent your partner a change: Night Lock off. Reason: You asked your partner, set by you", "They sent you a change: Night Lock off. Reason: You asked your partner, set by you")
        swaps("UNLOCK_GIVEN", "Your partner unlocked your phone for 5 min, until 9:00 pm. Reason: Your partner said so", "You unlocked their phone for 5 min, until 9:00 pm. Reason: Your partner said so")
        swaps("APPEAL", "Workout: You know I was ill, ask your partner", "Workout: You know I was ill, ask your partner")
        swaps("BREAK", "Workout: Reported by Your partner: You skipped it, set by your partner", "Workout: Reported by you: You skipped it, set by your partner")
        swaps("CTL_APPLIED", "Your partner changed: Alarm 7:00 am · Every day · Call your partner. Next ring: Tomorrow, 7:00 am", "You changed: Alarm 7:00 am · Every day · Call your partner. Next ring: Tomorrow, 7:00 am")
    }

    /** Every line the app itself writes about a side is turned round: none is left as it was. */
    @Test fun everyLoggedLineThatNamesTheOtherSideIsTurned() {
        val lines = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().filter { "Store.log(" in it && "Roles.PARTNER" in it }.flatMap { l ->
                Regex(""""((?:[^"\\]|\\.)*\$\{Roles\.PARTNER(?:_MID)?\}[^"]*)"""").findAll(l.substringAfter("Store.log(")).map { it.groupValues[1] }
            }
        }.map { it.replace("\${Roles.PARTNER}", Roles.PARTNER).replace("\${Roles.PARTNER_MID}", Roles.PARTNER_MID) }.toList()
        assertTrue("found $lines", lines.size > 10)
        for (l in lines) {
            val type = if ("min for your partner" in l) "EXTRA_GIVEN" else if (l.startsWith("Exam night")) "EXAM" else "X"
            assertNotEquals(l, l, Sides.swap(type, l))
            assertFalse(Sides.swap(type, l), "your partner" in Sides.swap(type, l).lowercase())
        }
    }

    @Test fun aReportThatWasNotCounted() {
        swaps("REPORT_NO", "Your partner reported workout for Sun 27 Dec, but it wasn't scheduled that day", "You reported workout for Sun 27 Dec, but it wasn't scheduled that day")
        assertEquals("Report not counted", EventText.title("REPORT_NO"))
    }
}
