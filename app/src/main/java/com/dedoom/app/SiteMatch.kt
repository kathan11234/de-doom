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

    /**
     * What the user typed, as a site to lock: its host without "www.", or null when it isn't a web
     * address ("you tube", "localhost"). "https://www.Reddit.com/r/x" gives "reddit.com".
     */
    fun site(input: String): String? {
        val h = hostOf(input).removePrefix("www.")
        val ok = h.contains('.') && h.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' } &&
            h.split('.').none { it.isEmpty() || it.startsWith('-') || it.endsWith('-') }
        return h.takeIf { ok }
    }

    /** [list] with [site] added once, at the end. */
    fun plus(list: List<String>, site: String): List<String> = if (site in list) list else list + site

    /** True when [url]'s host is [site] or one of its subdomains ("m.youtube.com" for "youtube.com"). */
    fun matches(url: String, site: String): Boolean {
        val s = site.trim().lowercase().trimEnd('.')
        if (s.isEmpty()) return false
        val host = hostOf(url)
        return host == s || host.endsWith(".$s")
    }
}
