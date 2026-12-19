package app.plasmatv.proto.web

import android.util.Log
import android.webkit.JavascriptInterface

/**
 * JS-мост прототипа (CONTRACT §4): `log` → Log.i("UIPROTO", msg);
 * управление плеером и выход из приложения. Вызывается только из WebView,
 * поэтому все методы с @JavascriptInterface и выполняются на UI-потоке.
 */
class ProtoBridge(private val activity: MainActivity) {

    @JavascriptInterface
    fun log(msg: String) {
        Log.i("UIPROTO", msg)
    }

    @JavascriptInterface
    fun play(url: String) {
        activity.runOnUiThread { activity.playVideo(url) }
    }

    @JavascriptInterface
    fun pause() {
        activity.runOnUiThread { activity.videoPlayer?.pause() }
    }

    @JavascriptInterface
    fun seekBy(ms: Long) {
        activity.runOnUiThread {
            val player = activity.videoPlayer ?: return@runOnUiThread
            val duration = player.duration
            if (duration < 0) return@runOnUiThread
            val target = (player.currentPosition + ms).coerceIn(0L, duration)
            player.seekTo(target)
        }
    }

    @JavascriptInterface
    fun stop() {
        activity.runOnUiThread { activity.stopVideo() }
    }

    @JavascriptInterface
    fun position(): Long {
        return activity.videoPlayer?.currentPosition ?: 0L
    }

    @JavascriptInterface
    fun duration(): Long {
        val d = activity.videoPlayer?.duration ?: 0L
        return if (d < 0) 0L else d
    }

    @JavascriptInterface
    fun exit() {
        activity.runOnUiThread { activity.finish() }
    }
}