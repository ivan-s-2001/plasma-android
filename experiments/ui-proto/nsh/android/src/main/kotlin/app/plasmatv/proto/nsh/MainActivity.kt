package app.plasmatv.proto.nsh

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.longbridge.nsh.NshView

/**
 * Оболочка прототипа nsh (CONTRACT §1/§4): NshView на весь экран, nsh-бандл из
 * ассетов. baseUrl запуска читается из intent-экстры (measure.py: `am start -W
 * --es baseUrl …`) и передаётся приложению через host-канал (NshView.setParams →
 * host.params в TSX). Маркеры UIPROTO (CONTRACT §4) перенаправляются из
 * host-канала приложения (host.post("proto.log")) в Log.i("UIPROTO", …): у nsh
 * свой жёстко зашитый тег «nsh» (crates/nsh-platform-android/src/logger.rs).
 *
 * setContentCulling(false): карточки рядов монтируются целиком — маршрутизация
 * D-pad (App.tsx) применяет фокус программно (ref.focus) и требует существующих
 * ссылок; картинки грузятся только в видимом окне (отклонение от CONTRACT §3,
 * см. README прототипа).
 */
class MainActivity : Activity() {
    private var nsh: NshView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = NshView(this)
        nsh = view
        setContentView(view)
        view.setContentCulling(false)

        val baseUrl = intent.getStringExtra("baseUrl")
        if (!baseUrl.isNullOrEmpty()) {
            view.setParams(mapOf("baseUrl" to baseUrl))
        }

        view.handle("proto.log") { data, _ ->
            if (data is Map<*, *>) {
                val msg = data["msg"]
                if (msg is String && msg.isNotEmpty()) {
                    Log.i("UIPROTO", msg)
                }
            }
        }

        view.loadAssetBundle("nsh")
    }

    override fun onDestroy() {
        nsh?.destroy()
        nsh = null
        super.onDestroy()
    }
}