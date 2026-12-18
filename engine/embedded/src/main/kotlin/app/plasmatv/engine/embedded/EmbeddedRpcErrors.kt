package app.plasmatv.engine.embedded

import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentFileId

internal object EmbeddedRpcErrors {
    fun encode(error: TorrentEngineError): String = when (error) {
        TorrentEngineError.MetadataTimeout -> "metadata"
        TorrentEngineError.SessionClosed -> "closed"
        TorrentEngineError.Rejected -> "rejected"
        TorrentEngineError.Timeout -> "timeout"
        TorrentEngineError.UnsupportedLocator -> "locator"
        is TorrentEngineError.FileNotFound -> "file"
        else -> "unreachable"
    }

    fun decode(code: String, fileId: TorrentFileId): TorrentEngineError = when (code) {
        "metadata" -> TorrentEngineError.MetadataTimeout
        "closed" -> TorrentEngineError.SessionClosed
        "rejected" -> TorrentEngineError.Rejected
        "timeout" -> TorrentEngineError.Timeout
        "locator" -> TorrentEngineError.UnsupportedLocator
        "file" -> TorrentEngineError.FileNotFound(fileId)
        else -> TorrentEngineError.Unreachable
    }
}
