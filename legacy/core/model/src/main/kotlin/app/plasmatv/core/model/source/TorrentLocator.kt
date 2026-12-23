package app.plasmatv.core.model.source

/** How a torrent engine can obtain the torrent. Credentials are never part of a displayable link. */
sealed interface TorrentLocator {
    val infoHash: InfoHash?

    /** Public magnet link; safe to show and to hand to an external TorrServer. */
    data class Magnet(val uri: String, override val infoHash: InfoHash) : TorrentLocator

    /** `.torrent` download that may require credentials, so the URL is wrapped in [SecretUrl]. */
    data class TorrentFile(val url: SecretUrl, override val infoHash: InfoHash?) : TorrentLocator
}
