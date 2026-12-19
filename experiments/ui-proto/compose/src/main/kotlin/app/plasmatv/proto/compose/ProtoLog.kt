package app.plasmatv.proto.compose

import android.util.Log

/**
 * Маркеры CONTRACT §4: точные строки через Log.i("UIPROTO", …).
 * FOCUS логируется на первом кадре после приземления фокуса (задача: onFocusChanged + withFrameNanos).
 */
object ProtoLog {
    const val TAG = "UIPROTO"

    fun readyHome() = Log.i(TAG, "READY home")
    fun focus(itemId: String) = Log.i(TAG, "FOCUS $itemId")
    fun readyDetails(itemId: String) = Log.i(TAG, "READY details $itemId")
    fun readyPlayer() = Log.i(TAG, "READY player")
    fun backHome(itemId: String) = Log.i(TAG, "BACK home $itemId")
    fun debug(message: String) = Log.i(TAG, "DEBUG $message")
}