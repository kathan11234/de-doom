package com.dedoom.app

/** Why the partner sync doesn't get through, as a sentence. Plain Kotlin, unit-tested in SyncFailTest. */
object SyncFail {
    const val NO_INTERNET = "Couldn't connect. Check your internet."
    const val SERVER = "Can't reach the partner server. It catches up by itself."
    const val CODE_FULL = "This code was used on too many phones. Create a new one."

    /** Every one of them is over with the first check that works. */
    val ALL = setOf(NO_INTERNET, SERVER, CODE_FULL)

    /** [code]: the server's answer, 0 when none came. [online]: this phone has internet. */
    fun text(code: Int, online: Boolean): String = when {
        code == 403 -> CODE_FULL
        code == 0 && !online -> NO_INTERNET
        else -> SERVER
    }
}
