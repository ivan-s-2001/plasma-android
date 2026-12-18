package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * The single mapping of a failed sync operation to its reason (A48, review W2-a34 P3): the same
 * when was written in five places — the two screens, the data-choice state and both 8b hosts.
 * One mapping here; every host calls it instead of repeating the when.
 */
internal fun syncErrorReason(e: Exception): SyncError = when (e) {
    is SyncFailure -> e.reason
    is SocketTimeoutException -> SyncError.TIMEOUT
    is IOException -> SyncError.OFFLINE
    else -> SyncError.STORAGE
}