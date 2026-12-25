package com.dedoom.app

/** Why locks are open and until when (My rules › Unlocked). Plain Kotlin, unit-tested in UnlockWhyTest. */
data class UnlockWhy(val reason: Reason, val until: Long) {
    enum class Reason(val title: String, val detail: String) {
        EMERGENCY("Emergency unlock", "Every app and call is open. Your partner reviews it later."),
        GIVEN("Unlocked by your partner", "Every app and call is open. No review."),
        EXTRA("Extra time from your partner", "Night and study locks are open."),
        BONUS("Bonus hour", "Night and study locks are open."),
    }

    companion object {
        /**
         * The unlocks running now, each with its end (0: not running). [unlock] holds both the partner's
         * [extra] time and a bonus hour, so it is a bonus hour only when it runs longer than the extra time.
         * [given]: the emergency unlock came from the partner, so nothing is reviewed later.
         */
        fun of(sos: Long, extra: Long, unlock: Long, given: Boolean = false): List<UnlockWhy> = buildList {
            if (sos > 0) add(UnlockWhy(if (given) Reason.GIVEN else Reason.EMERGENCY, sos))
            if (extra > 0) add(UnlockWhy(Reason.EXTRA, extra))
            if (unlock > extra) add(UnlockWhy(Reason.BONUS, unlock))
        }
    }
}
