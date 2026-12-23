package app.plasmatv.tv.data

/** Only canonicalize a recognizable credential for the chosen provider. Unknown values are
 * retained (apart from surrounding whitespace), so an invalid stored override never becomes
 * the built-in key or another provider's credential by accident. */
internal object CatalogCredentials {
    private val hex32 = Regex("[0-9a-fA-F]{32}")
    private val jwt = Regex("eyJ[A-Za-z0-9_-]*\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
    private val bearerPrefix = Regex("^Bearer\\s+", RegexOption.IGNORE_CASE)

    private fun hex(value: String): String? =
        value.filterNot { it == '-' || it in '\u2010'..'\u2015' || it == '\u2212' || it.isWhitespace() }.takeIf(hex32::matches)

    fun tmdb(value: String): String {
        val trimmed = value.trim()
        val token = trimmed.replaceFirst(bearerPrefix, "")
        if (jwt.matches(token)) return token
        return hex(trimmed) ?: trimmed
    }

    fun kinopoisk(value: String): String {
        val trimmed = value.trim()
        val compact = hex(trimmed) ?: return trimmed
        return listOf(compact.substring(0, 8), compact.substring(8, 12), compact.substring(12, 16),
            compact.substring(16, 20), compact.substring(20)).joinToString("-")
    }

    fun validTmdb(value: String): Boolean = tmdb(value).let { it.isEmpty() || hex32.matches(it) || jwt.matches(it) }
    fun validKinopoisk(value: String): Boolean = value.isBlank() || hex(value) != null
}
