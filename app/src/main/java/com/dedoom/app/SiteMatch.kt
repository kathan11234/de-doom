package com.dedoom.app

/** Whether an address-bar text is on a locked site. No phone needed, so it is unit tested. */
object SiteMatch {
    /**
     * The host in [url], lower case: without the scheme, a "user@" part, the port, the path, a query or a
     * fragment, and without a trailing dot. "https://me@m.YouTube.com:443/watch?v=1" gives "m.youtube.com".
     */
    fun hostOf(url: String): String =
        url.trim().lowercase()
            .substringAfter("://")
            .substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
            .substringBefore(':')
            .trimEnd('.')

    /** True when [url]'s host is [site] or one of its subdomains ("m.youtube.com" for "youtube.com"). */
    fun matches(url: String, site: String): Boolean {
        val s = site.trim().lowercase().trimEnd('.')
        if (s.isEmpty()) return false
        val host = hostOf(url)
        return host == s || host.endsWith(".$s")
    }
}
