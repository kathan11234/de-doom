package com.dedoom.app

/**
 * The penalty after an emergency unlock the partner judged not an emergency: at most one, picked by
 * the partner from the list the other person agreed to. Nothing is ever picked or made up for them,
 * so with an empty list there is no penalty. No Android here: covered by EmergencyPenaltyTest.
 */
object EmergencyPenalty {
    /** Id prefix of the break a denied emergency unlock leaves (also on breaks older versions stored). */
    const val PREFIX = "UNLOCK_"

    /** At most this many penalties for one denied emergency unlock. */
    const val MAX = 1

    fun isDenial(breakId: String) = breakId.startsWith(PREFIX)

    /**
     * How many penalties may be picked for a break. A denied emergency unlock: at most [MAX], also for
     * breaks older versions stored with 3. Every other break keeps its own number.
     */
    fun limit(breakId: String, needed: Int): Int = if (isDenial(breakId)) needed.coerceIn(0, MAX) else needed

    /**
     * The option ids a pick for [breakId] may start, in the order picked: only ids on the agreed list
     * [agreed], at most [limit]. For a denied emergency unlock a repeated id counts once, so a retry or a
     * repeat can never add a second penalty. An empty list gives nothing.
     */
    fun allowed(breakId: String, needed: Int, picked: List<String>, agreed: List<String>): List<String> {
        val ids = if (isDenial(breakId)) picked.distinct() else picked
        return ids.filter { it in agreed }.take(limit(breakId, needed))
    }
}
