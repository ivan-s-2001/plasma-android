package app.plasmatv.tv.playback

import android.app.ActivityManager
import android.content.Context
import app.plasmatv.core.model.torrent.constrainedPlaybackMemory

internal fun constrainedTv(context: Context): Boolean {
    val manager = context.getSystemService(ActivityManager::class.java) ?: return true
    val info = ActivityManager.MemoryInfo()
    manager.getMemoryInfo(info)
    return constrainedPlaybackMemory(info.totalMem, manager.isLowRamDevice) || info.lowMemory
}
