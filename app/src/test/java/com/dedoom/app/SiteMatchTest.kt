package com.dedoom.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteMatchTest {
    @Test fun hostIgnoresSchemeUserPortPathAndCase() {
        assertEquals("m.youtube.com", SiteMatch.hostOf("https://me@m.YouTube.com:443/watch?v=1"))
        assertEquals("youtube.com", SiteMatch.hostOf("youtube.com/shorts/abc"))
        assertEquals("youtube.com", SiteMatch.hostOf("youtube.com"))
        assertEquals("youtube.com", SiteMatch.hostOf("youtube.com?x=1"))
        assertEquals("youtube.com", SiteMatch.hostOf("youtube.com#top"))
        assertEquals("youtube.com", SiteMatch.hostOf("  http://youtube.com.:8080  "))
    }

    @Test fun matchesTheSiteAndItsSubdomainsOnly() {
        assertTrue(SiteMatch.matches("https://www.youtube.com/", "youtube.com"))
        assertTrue(SiteMatch.matches("youtube.com:443", "youtube.com"))
        assertTrue(SiteMatch.matches("https://user:pw@youtube.com/", "youtube.com"))
        assertFalse(SiteMatch.matches("https://notyoutube.com/", "youtube.com"))
        assertFalse(SiteMatch.matches("https://youtube.com.evil.example/", "youtube.com"))
        // A site name in the path or query is not the site.
        assertFalse(SiteMatch.matches("https://google.com/search?q=youtube.com", "youtube.com"))
        assertFalse(SiteMatch.matches("https://youtube.com/", ""))
    }

    @Test fun typedAddressesBecomeSites() {
        assertEquals("reddit.com", SiteMatch.site("https://www.Reddit.com/r/x"))
        assertEquals("m.youtube.com", SiteMatch.site(" m.youtube.com "))
        assertNull(SiteMatch.site("you tube"))
        assertNull(SiteMatch.site("localhost"))
        assertNull(SiteMatch.site("bad..com"))
        assertNull(SiteMatch.site("-x.com"))
        assertEquals(listOf("a.com", "b.com"), SiteMatch.plus(listOf("a.com", "b.com"), "a.com"))
        assertEquals(listOf("a.com", "b.com"), SiteMatch.plus(listOf("a.com"), "b.com"))
    }
}
