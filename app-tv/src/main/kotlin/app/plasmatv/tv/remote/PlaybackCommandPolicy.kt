package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*

internal fun validatePlaybackCommand(args: PlaybackCommandArgs, activeSessionId: String?, confirmed: Boolean) {
    if (args.sessionId != activeSessionId) fail(ErrorCode.STALE_PLAYBACK_SESSION)
    if (args.action == PlaybackAction.stop && !confirmed) fail(ErrorCode.CONFIRMATION_REQUIRED)
}

internal fun relativePosition(position: Long, offset: Long, duration: Long): Long {
    val sum = if (offset > 0 && position > Long.MAX_VALUE - offset) Long.MAX_VALUE else position + offset
    return sum.coerceAtLeast(0).let { if (duration > 0) it.coerceAtMost(duration) else it }
}
