package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unsaved edits outlive their page (H7, H13, G10, G23). */
class DraftsTest {
    @Test fun keptUntilSavedOrTheStoredValueChanges() {
        Drafts.put("k", "20, 25", "30")
        assertEquals("30", Drafts.get("k", "20, 25"))
        assertNull("changed elsewhere since", Drafts.get("k", "40"))
        Drafts.put("k", "20, 25", "20, 25")
        assertNull("nothing unsaved", Drafts.get("k", "20, 25"))
        Drafts.put("k", "a", "b")
        Drafts.drop("k")
        assertNull(Drafts.get("k", "a"))
    }
}
