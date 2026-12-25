package com.dedoom.app

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The app's one source of "now". */
object Clock {
    /** Unit tests only: a chosen time instead of the phone's. Always null in the app. */
    internal var test: (() -> Long)? = null

    fun ms(): Long = test?.invoke() ?: System.currentTimeMillis()
    fun now(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms()), ZoneId.systemDefault())
    fun today(): LocalDate = now().toLocalDate()
}
