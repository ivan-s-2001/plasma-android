package app.plasmatv.core.model.source

/**
 * URL that may embed credentials (for example a Jackett `.torrent` link with `apikey`).
 * [toString] is redacted so the value cannot leak through logs, crash reports or UI by accident;
 * read [value] only at the point of an actual network request.
 */
class SecretUrl(val value: String) {
    override fun toString(): String = "SecretUrl(<redacted>)"
    override fun equals(other: Any?): Boolean = other is SecretUrl && other.value == value
    override fun hashCode(): Int = value.hashCode()
}
