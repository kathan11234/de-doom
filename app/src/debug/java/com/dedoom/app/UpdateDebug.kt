package com.dedoom.app

import android.content.Context
import android.content.Intent
import java.io.File

/** Debug builds: the update test feed ([QaFeed]) from files/update_fixture in the app's private folder. */
object UpdateDebug {
    fun hop(c: Context): Hop? = QaFeed.hop(c, File(c.filesDir, "update_fixture"))
    fun forcePrompt(c: Context): Boolean = QaFeed.forcePrompt(c)
    fun read(c: Context, intent: Intent?) = QaFeed.read(c, intent)
}
