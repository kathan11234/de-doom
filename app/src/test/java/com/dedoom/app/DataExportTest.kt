package com.dedoom.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The export holds this person's data only: nothing the partner sent, and nothing that lets someone in. */
class DataExportTest {
    @Test fun partnerDataAndSecretsStayOut() {
        for (k in listOf(
            Db.K_PARTNER, Db.K_PARTNER + ".unreadable", "partner_nick", "partner_nick@dd_ab12", "link_segs", "link_segs.unreadable",
            "pair_code", "revoke_code", "pin_hash",
        )) assertTrue(k, DataExport.left(k))
        for (k in listOf("my_name", "options", "penalties", "partner_gap", "link_open_from", "college_lat", "events", "study_goal")) assertFalse(k, DataExport.left(k))
        assertTrue("your partner's data" in DataExport.EXCLUDED)
        for (t in listOf("contacts", "college place", "not encrypted")) assertTrue(t, t in DataExport.INCLUDED)
    }

    @Test fun theFileIsNeutralInDiscreetMode() {
        assertFalse("doom" in DataExport.fileName(discreet = true))
        assertTrue(DataExport.fileName(discreet = false).startsWith("de-doom-export-"))
    }
}
