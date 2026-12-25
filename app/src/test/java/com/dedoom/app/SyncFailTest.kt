package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncFailTest {
    @Test fun eachFaultHasItsOwnSentence() {
        assertEquals(SyncFail.NO_INTERNET, SyncFail.text(0, online = false))
        assertEquals(SyncFail.SERVER, SyncFail.text(0, online = true))
        for (code in listOf(500, 502, 507)) assertEquals(SyncFail.SERVER, SyncFail.text(code, online = true))
        assertEquals(SyncFail.CODE_FULL, SyncFail.text(403, online = true))
    }
}
