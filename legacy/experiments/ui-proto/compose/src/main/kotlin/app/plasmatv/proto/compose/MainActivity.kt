package app.plasmatv.proto.compose

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
// BuildConfig.FLAVOR больше не читается: клавиши дома маршрутизируются
// одинаково для обоих flavors (задача 199e).
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File

/**
 * Прототип (CONTRACT §1/§3): одно Activity, весь UI — Compose.
 * baseUrl — из intent-экстры (CONTRACT §2): `am start --es baseUrl <url>`.
 * Клавиши D-pad обрабатываются здесь и маршрутизируются в ProtoAppState;
 * фокус карточек — реальный Compose-фокус (focusRequester/onFocusChanged).
 */
class MainActivity : ComponentActivity() {

    private lateinit var state: ProtoAppState
    private var overlayHideJob: Job? = null

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // HTTP-кеш для data.json: тёплый старт не качает данные заново
            // (serve.py шлёт Cache-Control: max-age=3600).
            .cache(Cache(File(cacheDir, "proto-http"), 20L * 1024 * 1024))
            .build()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rawBaseUrl = intent.getStringExtra("baseUrl") ?: "http://10.0.2.2:8765/"
        val baseUrl = if (rawBaseUrl.endsWith("/")) rawBaseUrl else "$rawBaseUrl/"
        state = ProtoAppState(baseUrl)
        state.onExit = { finish() }
        state.onOverlayShown = ::scheduleOverlayHide

        lifecycleScope.launch {
            try {
                state.rows = loadFixture(httpClient, baseUrl).rows
                ProtoLog.debug("rows=${state.rows?.size}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                state.loadError = e.toString()
                android.util.Log.e("ProtoDebug", "fixture load failed", e)
            }
        }

        setContent { ProtoApp(state) }
    }

    /** Оверлей плеера: показывается на любую клавишу, прячется через 4 с простоя (CONTRACT §3.3). */
    private fun scheduleOverlayHide() {
        overlayHideJob?.cancel()
        overlayHideJob = lifecycleScope.launch {
            delay(ProtoMotion.OverlayIdleMs)
            state.overlayVisible = false
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        // 199e: навигация дома одинакова для обоих flavors — ProtoAppState
        // (rememberedColumns, меню рельса). В tsx зона материализует карточки и
        // даёт реальный фокус по ID через TsxFocusRegistry (запрос в HomeEntry);
        // фокус-поиск Compose не используется — порядок ID совпадает с reference.
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> ProtoKey.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> ProtoKey.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> ProtoKey.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> ProtoKey.DOWN
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> ProtoKey.ENTER
            KeyEvent.KEYCODE_BACK -> ProtoKey.BACK
            else -> null
        } ?: return super.dispatchKeyEvent(event)
        return state.handleKey(key)
    }
}