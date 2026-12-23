package app.plasmatv.remote.server

/** Only a parsed origin enters a header: paths, credentials and CSP syntax cannot escape. */
internal fun remoteContentSecurityPolicy(proxy: String): String {
    val origin = runCatching {
        val uri = java.net.URI(proxy)
        require(uri.scheme == "http" || uri.scheme == "https")
        require(uri.host != null && uri.rawUserInfo == null && uri.port in -1..65535)
        java.net.URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
    }.getOrNull()
    return "default-src 'self'; img-src 'self' https:${origin?.let { " $it" }.orEmpty()}; connect-src 'self'"
}
