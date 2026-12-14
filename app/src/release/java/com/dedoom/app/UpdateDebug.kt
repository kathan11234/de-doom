package com.dedoom.app

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Release builds: always the real de-doom server; launch extras are ignored. The one exception is a QA
 * build made with -Pdedoom.qaFeed=true (never published), which may use the update test feed
 * ([QaFeed]) from <external app files>/update_fixture. (Debug builds: src/debug.)
 */
object UpdateDebug {
    fun hop(c: Context): Hop? =
        if (BuildConfig.QA_FEED) QaFeed.hop(c, File(c.getExternalFilesDir(null), "update_fixture")) else null

    fun forcePrompt(c: Context): Boolean = BuildConfig.QA_FEED && QaFeed.forcePrompt(c)

    fun read(c: Context, intent: Intent?) {
        if (BuildConfig.QA_FEED) QaFeed.read(c, intent)
    }
}
