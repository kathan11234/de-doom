package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledAppsTest {
    private fun refresh(action: String?, pkg: String? = "com.x", replacing: Boolean = false) =
        InstalledAppsCore.refresh(action, pkg, replacing, own = "com.dedoom.app")

    @Test fun installsRemovalsAndUpdatesRefreshTheList() {
        assertTrue(refresh(InstalledAppsCore.ADDED))
        assertTrue(refresh(InstalledAppsCore.REMOVED))
        assertTrue(refresh(InstalledAppsCore.REPLACED))
        assertTrue(refresh(InstalledAppsCore.CHANGED))
    }

    @Test fun anUpdateRefreshesOnce() {
        val steps = listOf(InstalledAppsCore.REMOVED to true, InstalledAppsCore.ADDED to true, InstalledAppsCore.REPLACED to false)
        assertEquals(1, steps.count { refresh(it.first, replacing = it.second) })
    }

    @Test fun ownAndUnknownChangesAreIgnored() {
        assertFalse(refresh(InstalledAppsCore.CHANGED, "com.dedoom.app"))
        assertFalse(refresh(InstalledAppsCore.ADDED, null))
        assertFalse(refresh("other"))
    }

    @Test fun onlyThatAppsIconsAreForgotten() {
        assertTrue(InstalledAppsCore.iconOf("com.x@96", "com.x"))
        assertFalse(InstalledAppsCore.iconOf("com.x.y@96", "com.x"))
    }

    @Test fun searchFindsNamesFirst() {
        val apps = listOf("Calendar" to "com.android.calendar", "YouTube" to "com.google.android.youtube", "Compass" to "org.compass")
        fun find(q: String) = InstalledAppsCore.search(apps, q, { it.first }, { it.second }).map { it.first }
        assertEquals(listOf("YouTube"), find("you"))
        // "com" is in nearly every technical name: only the app called so.
        assertEquals(listOf("Compass"), find("com"))
        // No name fits: the technical names do.
        assertEquals(listOf("YouTube"), find("google"))
    }
}
