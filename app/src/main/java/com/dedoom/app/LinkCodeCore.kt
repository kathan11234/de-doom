package com.dedoom.app

/*
 * Partner codes (plain Kotlin, no Android; unit-tested in LinkCodeCoreTest). The format is the one the
 * app has always used: 16 characters from an alphabet without 0/O or 1/I, typed with any spacing, dashes
 * or case. [Link] makes and stores codes with these rules.
 *
 * Codes never expire and the server can't check one: a well-formed code is a mailbox, and a link is
 * confirmed only when the partner's state arrives (see linkState). So the only errors the app can tell
 * apart before joining are the format ones below.
 */
object LinkCode {
    const val CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val LEN = 16

    enum class Problem { EMPTY, TOO_SHORT, TOO_LONG, BAD_CHARS }

    /** The code without spacing or dashes, upper case, or null if it can't be a code. */
    fun normalize(input: String): String? = if (problem(input) == null) clean(input) else null

    /** Why [input] can't be a code, or null when it can. */
    fun problem(input: String): Problem? {
        val s = clean(input)
        return when {
            s.isEmpty() -> Problem.EMPTY
            // A typo'd character is the likelier mistake, so it wins over the length.
            s.any { it !in CHARS } -> Problem.BAD_CHARS
            s.length < LEN -> Problem.TOO_SHORT
            s.length > LEN -> Problem.TOO_LONG
            else -> null
        }
    }

    fun message(p: Problem): String = when (p) {
        Problem.EMPTY -> "Type or paste your partner's code."
        Problem.TOO_SHORT -> "That code is too short. Partner codes have $LEN letters and numbers."
        Problem.TOO_LONG -> "That code is too long. Partner codes have $LEN letters and numbers."
        Problem.BAD_CHARS -> "That isn't a de-doom code. Codes never use 0, 1, O or I, so check for a typo."
    }

    /** Shown in groups of four (TEST-C2DE-...). Copying always gives the plain code. */
    fun pretty(code: String) = code.chunked(4).joinToString("-")

    private fun clean(input: String) = input.uppercase().filter { it.isLetterOrDigit() }

    // ---------------- old links that still get their last state ----------------

    /** The codes waiting in [stored] (one code alone, as before 0.6.1, reads the same). */
    fun waiting(stored: String): List<String> = stored.split(',').filter { it.isNotEmpty() }

    /** [stored] with [code] waiting too; the newest [MAX_WAITING] stay. */
    fun addWaiting(stored: String, code: String): String =
        if (code.isEmpty()) stored else (waiting(stored) - code + code).takeLast(MAX_WAITING).joinToString(",")

    /** [stored] once [code] got its last state, or is in use again. */
    fun doneWaiting(stored: String, code: String): String = (waiting(stored) - code).joinToString(",")

    private const val MAX_WAITING = 12

    /**
     * Cancelling a code nobody answered: the practice week starts at the first link (paired_at), so a
     * paired_at set by this unanswered code ([linkAt], same moment) goes back to 0. An older one stays.
     */
    fun pairedAtAfterCancel(pairedAt: Long, linkAt: Long): Long = if (pairedAt > 0L && pairedAt == linkAt) 0L else pairedAt
}
