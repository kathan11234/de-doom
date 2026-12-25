package com.dedoom.app

/**
 * A break inside a study session (0.6.0). Plain Kotlin, unit-tested in StudyBreakTest. The session stops
 * counting at [at] with [left] to go; the break ends at [until], and then the session waits, still paused, until
 * the person resumes it. Study's own lock is open meanwhile; Night Lock, lock windows and limits are not touched.
 */
data class StudyBreak(val at: Long, val left: Long, val until: Long) {
    /** The session goes on at [now]: its start moves along by the pause, so its minutes and progress stay right. */
    fun resume(start: Long, now: Long): Pair<Long, Long> = (start + (now - at).coerceAtLeast(0)) to now + left

    /** What was studied before the break, for a session that began (or last resumed) at [start]. */
    fun studied(start: Long): Long = (at - start).coerceAtLeast(0)

    companion object {
        const val MS = 5 * 60_000L

        fun begin(now: Long, sessionEnd: Long): StudyBreak? =
            if (sessionEnd <= now) null else StudyBreak(now, sessionEnd - now, now + MS)

        /**
         * Left paused past [dayEnd], the 5:00 am its study day ends at: it ends as stopped early, so the day can be
         * judged. The Night Lock starting never ends it.
         */
        fun expired(now: Long, breakOver: Boolean, dayEnd: Long) = breakOver && now >= dayEnd
    }
}
