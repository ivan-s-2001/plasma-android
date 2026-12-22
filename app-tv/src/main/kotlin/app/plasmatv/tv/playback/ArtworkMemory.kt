package app.plasmatv.tv.playback

/** UI artwork only. Never applied to the video renderer or source selection. */
internal fun artworkMemoryBudgetBytes(heapBytes: Long, constrained: Boolean): Long =
    minOf(heapBytes / (if (constrained) 12 else 7), (if (constrained) 24L else 64L) * MIB)
        .coerceAtLeast(1L * MIB)

internal fun artworkWidth(displayWidth: Int, constrained: Boolean): Int =
    displayWidth.coerceIn(1, if (constrained) 1280 else 1920)
