package app.plasmatv.core.model.torrent

/** Some inexpensive TVs do not advertise low-RAM despite having at most 2 GiB. */
fun constrainedPlaybackMemory(totalBytes: Long, lowRamDevice: Boolean): Boolean =
    lowRamDevice || totalBytes <= 2L * 1024 * 1024 * 1024
