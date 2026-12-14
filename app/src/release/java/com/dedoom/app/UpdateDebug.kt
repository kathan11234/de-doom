package com.dedoom.app

import android.content.Context
import android.content.Intent

/** Release builds: always the real de-doom server; launch extras are ignored. (Debug builds: src/debug.) */
object UpdateDebug {
    @Suppress("UNUSED_PARAMETER")
    fun hop(c: Context): Hop? = null

    @Suppress("UNUSED_PARAMETER")
    fun read(c: Context, intent: Intent?) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun forcePrompt(c: Context): Boolean = false
}
