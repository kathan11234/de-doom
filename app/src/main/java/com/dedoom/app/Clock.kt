package com.dedoom.app

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The app's one source of "now". */
object Clock {
    fun ms(): Long = System.currentTimeMillis()
    fun now(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms()), ZoneId.systemDefault())
    fun today(): LocalDate = now().toLocalDate()
}
