package app.plasmatv.tv.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

internal fun configureJustPlusPlaylist(intent: Intent, positionMs: Long, title: String?, callback: PendingIntent) {
    val item = Bundle().apply {
        putString("uri", intent.dataString)
        putLong("position_ms", positionMs)
    }
    val playlist = Bundle().apply {
        putString("title", title)
        putParcelableArray("items", arrayOf(item))
        putInt("start_index", 0)
        putParcelable("result_callback", callback)
    }
    intent.putExtra("playlist", playlist)
}

/** Only the selected player receives this session's capability to send a report. */
@Composable
internal fun rememberJustPlusCallback(context: Context, sessionId: String, onReport: (Intent) -> Unit): PendingIntent? {
    val currentReport by rememberUpdatedState(onReport)
    var callback by remember(context, sessionId) { mutableStateOf<PendingIntent?>(null) }
    DisposableEffect(context, sessionId) {
        val app = context.applicationContext
        val action = "${app.packageName}.playback.result.$sessionId"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) currentReport(intent)
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val token = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName), flags)
        callback = token
        onDispose {
            token.cancel()
            app.unregisterReceiver(receiver)
        }
    }
    return callback
}
