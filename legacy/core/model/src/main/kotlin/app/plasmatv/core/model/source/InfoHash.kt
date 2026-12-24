package app.plasmatv.core.model.source

/**
 * BitTorrent v1 info-hash, normalized to 40 lowercase hex characters.
 *
 * Providers return the same hash in upper/lower hex or base32 form; comparing raw strings
 * would split one torrent into several candidates. Use [parse] or [fromMagnet] to construct.
 */
@JvmInline
value class InfoHash private constructor(val hex: String) {

    override fun toString(): String = hex

    companion object {
        private val HEX_40 = Regex("^[0-9a-fA-F]{40}$")
        private val BASE32_32 = Regex("^[A-Za-z2-7]{32}$")
        private val BTIH = Regex("""(?i)(?:^|[?&])xt=urn:btih:([0-9a-z]+)""")

        /** Accepts 40-char hex or 32-char base32; returns null for anything else (including v2 btmh). */
        fun parse(raw: String): InfoHash? {
            val value = raw.trim()
            return when {
                HEX_40.matches(value) -> InfoHash(value.lowercase())
                BASE32_32.matches(value) -> InfoHash(base32ToHex(value.uppercase()))
                else -> null
            }
        }

        fun fromMagnet(uri: String): InfoHash? {
            if (!uri.startsWith("magnet:", ignoreCase = true)) return null
            val match = BTIH.find(uri.substringAfter('?', "")) ?: return null
            return parse(match.groupValues[1])
        }

        private fun base32ToHex(value: String): String {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
            val out = StringBuilder(40)
            var buffer = 0L
            var bits = 0
            for (ch in value) {
                buffer = (buffer shl 5) or alphabet.indexOf(ch).toLong()
                bits += 5
                while (bits >= 4) {
                    bits -= 4
                    out.append("0123456789abcdef"[((buffer shr bits) and 0xF).toInt()])
                }
            }
            return out.toString()
        }
    }
}
