package com.dedoom.app

/*
 * The words of Activity's entries. Plain Kotlin, unit-tested in EventTextTest (which also reads the source:
 * every type the app logs must have a title here).
 */

/** An entry's title, by its type. */
object EventText {
    /** A type this version doesn't know (from a newer partner phone). */
    const val UNKNOWN = "Something changed"
    const val NOT_KEPT = "Not kept any more: this phone only keeps the newest entries."
    const val NOTHING_YET = "Nothing received for this day yet."

    /** Types whose detail would only repeat the title, or name apps and times (no app-by-app breakdown here). */
    val PLAIN = setOf(
        "QUICK_PASS", "PEEK", "GUARD_ON", "GUARD_OFF", "NIGHT_START", "WOKE_UP", "ALARMS_ON", "ALARMS_OFF",
        "COLLEGE_OFF", "COLLEGE_BACK", "COLLEGE_SET", "BONUS", "UNLINK", "APP_SHARE_OFF", "RESTORE_SKIP",
    )

    /** [theirs]: an entry from the partner's phone, so a title that names a side says the other one. */
    fun title(type: String, theirs: Boolean = false): String = (if (theirs) THEIRS[type] else null) ?: MINE[type] ?: UNKNOWN

    private val UNIT_GAP = Regex("(?<=\\d) (?=(?:am|pm|d|h|m|min)\\b)|(?<=\\d [dh]) (?=\\d+ (?:h|m|min)\\b)")

    /** As shown on a row: a time or length ("6 h 45 min") never breaks over two lines, a long code breaks at a "_". */
    fun unbroken(s: String): String = s.replace(UNIT_GAP, "\u00A0").replace("_", "_\u200B")

    private val MINE = mapOf(
        "NIGHT_START" to "Night Lock started",
        "WOKE_UP" to "Woke up",
        "WOKE_EARLY" to "Woke up early",
        "SLEEP" to "Slept",
        "EXCUSED" to "Excused",
        "EXCUSE_OFF" to "Excuse undone",
        "SCHEDULE" to "Schedule changed",
        "GOAL" to "Goal changed",
        "SHARE" to "Sharing changed",
        "WAKE_ON_TIME" to "Up on time",
        "WAKE_LATE" to "Wake check late",
        "WAKE_MISSED" to "Wake check missed",
        "WAKE_DONE" to "Morning check complete",
        "QUICK_PASS" to "Quick Peek used",
        "PEEK" to "Limit peek used",
        "GUARD_ON" to "Guard on",
        "GUARD_OFF" to "Guard turned off",
        "CLOCK_CHANGED" to "Phone clock changed",
        "BREAK" to "Rule broken",
        "REPORT_NO" to "Report not counted",
        "APPEAL" to "Appeal sent",
        "APPEAL_OK" to "Appeal accepted",
        "APPEAL_NO" to "Appeal denied",
        "MORE_ASKED" to "More time asked",
        "PENALTY_PICKED" to "Penalty picked",
        "PENALTY_ON" to "Penalty started",
        "PENALTY_ENDED" to "Penalty ended early",
        "SICK" to "Sick day",
        "UNLOCK" to "Emergency unlock",
        "UNLOCK_GIVEN" to "Unlocked by your partner",
        "BONUS" to "Bonus hour used",
        "SKIP" to "Skip pass used",
        "EXAM" to "Exam night",
        "REQUEST_OK" to "Request approved",
        "REQUEST_NO" to "Request declined",
        "REWARD" to "Reward",
        "STUDY_START" to "Study started",
        "STUDY_DONE" to "Study session complete",
        "STUDY_BREAK" to "Study break",
        "STUDY_RESUME" to "Study resumed",
        "STUDY_STOP" to "Study stopped early",
        "WORKOUT_START" to "Workout started",
        "WORKOUT" to "Workout complete",
        "WORKOUT_STOPPED" to "Workout stopped",
        "COLLEGE_IN" to "At college",
        "COLLEGE_OFF" to "No college today",
        "COLLEGE_BACK" to "College is on after all",
        "COLLEGE_SET" to "College spot saved",
        "CALL_BLOCKED" to "Call blocked",
        "CALL_EMERGENCY" to "Emergency call let through",
        "RESTORE" to "Restored from backup",
        "RESTORE_ON" to "Restored routines turned on",
        "RESTORE_SKIP" to "Restored routines not used",
        "FITNESS" to "Fitness test",
        "UNLINK" to "Unlinked",
        "EXTRA_TIME" to "Extra time from partner",
        "EXTRA_GIVEN" to "Extra time given",
        "MORE_OK" to "More time approved",
        "MORE_NO" to "More time declined",
        "ALARMS_ON" to "Alarms on",
        "ALARMS_OFF" to "Alarms off",
        "ALARM_SET" to "Alarm set",
        "ALARM_ON" to "Alarm turned on",
        "ALARM_OFF" to "Alarm turned off",
        "ALARM_DELETED" to "Alarm deleted",
        "ALARM_RANG" to "Alarm rang",
        "WAKE_ALARM_SET" to "Wake alarm changed",
        "LIMIT_SET" to "App limit set",
        "LIMIT_OFF" to "App limit removed",
        "WINDOW_SET" to "Lock window set",
        "WINDOW_OFF" to "Lock window removed",
        "PAUSED" to "Routine paused",
        "RESUMED" to "Routine resumed",
        "RULE_LOOSENED" to "Rule loosened during Night Lock",
        "APP_SHARE_ON" to "App time sharing on",
        "APP_SHARE_ALL" to "Sharing all app time",
        "APP_SHARE_EDIT" to "Shared apps changed",
        "APP_SHARE_OFF" to "App time sharing off",
        "UNLOCK_SHARE_ON" to "Sharing last phone unlock",
        "UNLOCK_SHARE_OFF" to "Phone unlock sharing off",
        "APP_UPDATE_START" to "Installing update",
        "APP_UPDATED" to "App updated",
        "APP_INSTALLED" to "Installed a new version",
        "APP_UPDATE_DOWNLOADED" to "Update downloaded",
        "APP_UPDATE_FAILED" to "Update not installed",
        "BACKUP_SAVED" to "Backup saved",
        "BACKUP_FAILED" to "Backup not saved",
        "BACKUP_SERVER" to "Server backups",
        "SYNC_FIRST" to "First update from partner",
        "SYNC_LOST" to "Partner sync interrupted",
        "SYNC_OFFLINE" to "Sync offline",
        "PARTNER_GAP" to "No updates from partner",
        "SYNC_BACK" to "Partner sync working again",
        "SYNC_ERROR" to "Sync error",
        "SYNC_REVOKED" to "Old link cleared",
        "LINK_CANCEL" to "Partner code cancelled",
        "ERROR" to "Error",
        "GREY_OFF" to "Black & white removed",
        "EXPORT" to "Data exported",
        "GUARD_GAP" to "Guard wasn't running",
        "APP_LOCKS_ON" to "App locks shared with partner",
        "APP_LOCKS_EDIT" to "Apps your partner can lock changed",
        "APP_LOCKS_OFF" to "App locks no longer shared",
        "PARTNER_LOCKS" to "Partner changed app locks",
        "PARTNER_LOCKS_NO" to "Partner's app lock change not applied",
        "PARTNER_NIGHT" to "Partner changed your Night Lock",
        "PARTNER_NIGHT_NO" to "Partner's Night Lock change not applied",
        "NIGHT_TONIGHT" to "Tonight's Night Lock changed",
        "NIGHT_PLAN" to "Night Lock schedule changed",
        "CTL_ACCESS" to "Partner permissions changed",
        "CTL_ASKED" to "Partner asked for a change",
        "CTL_APPLIED" to "Partner's change applied",
        "CTL_REFUSED" to "Partner's change not applied",
        "CTL_DECLINED" to "Partner's change declined",
        "CTL_SENT" to "Change sent to partner",
    )

    private val THEIRS = mapOf(
        "UNLOCK_GIVEN" to "Unlocked by you",
        "EXTRA_TIME" to "Extra time from you",
        "SYNC_FIRST" to "First update from you",
        "APP_LOCKS_ON" to "App locks shared with you",
        "APP_LOCKS_EDIT" to "Apps you can lock changed",
        "PARTNER_LOCKS" to "You changed app locks",
        "PARTNER_LOCKS_NO" to "Your app lock change not applied",
        "PARTNER_NIGHT" to "You changed their Night Lock",
        "PARTNER_NIGHT_NO" to "Your Night Lock change not applied",
        "CTL_ACCESS" to "Your permissions changed",
        "CTL_ASKED" to "You asked for a change",
        "CTL_APPLIED" to "Your change applied",
        "CTL_REFUSED" to "Your change not applied",
        "CTL_DECLINED" to "Your change declined",
        "CTL_SENT" to "Change sent to you",
    )
}

/**
 * Each phone writes its log from its own side ("You set …", "… set by your partner"). On the other phone the
 * sides are the other way round. Only the app's own words are swapped, at the start and the end of a line: a
 * reason someone typed, an appeal, a note or a name in the middle stays as written.
 */
object Sides {
    private const val REASON = "Reason: "
    /** The whole detail after the rule's name is what someone typed. */
    private val TYPED = setOf("APPEAL")

    fun swap(type: String, detail: String): String {
        if (type in TYPED) return detail
        // The app always puts a typed reason last.
        val at = detail.indexOf(REASON).let { if (it > 0 && detail[it - 1] == ' ') it else -1 }
        val own = if (at < 0) detail else detail.substring(0, at)
        val typed = if (at < 0) "" else detail.substring(at)
        REPORTED.find(own)?.let { m -> return m.groupValues[1] + "Reported by you: " + own.substring(m.range.last + 1) + typed }
        return tail(head(own.trimEnd()), type) + (if (typed.isEmpty()) "" else " ") + typed
    }

    private val REPORTED = Regex("^([^:]+: )Reported by [Yy]our partner: ")

    /** The first that fits, the longer ones first. */
    private val STARTS = listOf(
        "Your partner unlocked your phone " to "You unlocked their phone ",
        "Your partner asks: " to "You asked: ",
        "Your partner's " to "Your ",
        "Your partner " to "You ",
        "You sent your partner a change: " to "They sent you a change: ",
        "You turned off your partner's access to " to "They turned off your access to ",
        "You " to "They ",
        "Your " to "Their ",
        "Received your partner's first update" to "Received your first update",
    )

    private val ENDS = listOf(
        "; you approve each change" to "; they approve each change",
        " can no longer change your app locks" to " can no longer change their app locks",
        "set by you for tonight" to "set by them for tonight",
        " by your partner" to " by you",
        " with your partner" to " with you",
        "needs partner's OK" to "needs your OK",
        "without your app time" to "without their app time",
        "Saved to your account" to "Saved to their account",
        "Couldn't read an update from your partner. Check you both use the same code." to "Couldn't read an update from you. Check you both use the same code.",
        // Why a change wasn't applied (CtlCore.ownerReason, LockShareCore.ownerReason).
        "you haven't allowed this" to "they haven't allowed this",
        "made before you turned this access off" to "made before they turned this access off",
        "the time your Night Lock ends" to "the time their Night Lock ends",
        "a time your Night Lock starts" to "a time their Night Lock starts",
        "you have too many" to "they have too many",
        "made before you turned app locks off and on again" to "made before they turned app locks off and on again",
        "made before you turned app locks off and on again)" to "made before they turned app locks off and on again)",
        "you changed it after they last saw it" to "they changed it after you last saw it",
        "you changed it after they last saw it)" to "they changed it after you last saw it)",
    )

    /** Fixed words in the middle, only in the entries that have them. */
    private val INSIDE = mapOf(
        "EXTRA_GIVEN" to listOf(" min for your partner, until " to " min for you, until "),
        "EXAM" to listOf("Exam night set by your partner: " to "Exam night set by you: "),
        "NIGHT_TONIGHT" to listOf("back to your weekly plan" to "back to their weekly plan"),
        "CTL_APPLIED" to listOf(
            " on this phone, so none of these ring until you turn " to " on their phone, so none of these ring until they turn ",
            " on this phone: alarms can't show" to " on their phone: alarms can't show",
            " on this phone: alarms may ring late" to " on their phone: alarms may ring late",
            " on this phone: the alarm shows" to " on their phone: the alarm shows",
        ),
    )

    private fun head(s: String): String = STARTS.firstOrNull { s.startsWith(it.first) }?.let { it.second + s.substring(it.first.length) } ?: s

    private fun tail(s: String, type: String): String {
        val x = INSIDE[type].orEmpty().fold(s) { a, (from, to) -> a.replaceFirst(from, to) }
        val stop = if (x.endsWith(".") && ENDS.none { x.endsWith(it.first) }) "." else ""
        val y = x.removeSuffix(stop)
        return (ENDS.firstOrNull { y.endsWith(it.first) }?.let { y.removeSuffix(it.first) + it.second } ?: y) + stop
    }
}
