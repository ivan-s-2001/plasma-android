package app.plasmatv.proto.web

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.webkit.WebViewAssetLoader

/**
 * Оболочка прототипа (CONTRACT §3, шаг 3): один Activity, FrameLayout из двух слоёв.
 * Нижний слой — нативное видео (Media3 ExoPlayer на SurfaceView через PlayerView,
 * useController=false). Верхний — полноэкранный WebView с прозрачным фоном,
 * грузит бандл из assets через WebViewAssetLoader (appassets.androidplatform.net).
 *
 * Клавиши D-pad передаются WebView как строки; Back — как «Backspace», решение
 * принимает JS: на главной он вызывает bridge.exit(), что завершает Activity.
 */
class MainActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var playerView: PlayerView
    var videoPlayer: ExoPlayer? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = android.widget.FrameLayout(this)

        playerView = PlayerView(this).apply {
            useController = false
            visibility = View.GONE // слой видео скрыт до запуска плеера
        }
        root.addView(
            playerView,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            // Страница бандла — https://appassets.androidplatform.net, фикстура (данные,
            // картинки, видео) — http://10.0.2.2:8765 (CONTRACT §2). Разрешаем смешанный
            // контент: прототип на эмуляторе, HTTP-фикстура — намеренная часть сценария.
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            addJavascriptInterface(ProtoBridge(this@MainActivity), "AndroidBridge")
        }
        val assetLoader = WebViewAssetLoader.Builder()
            .setDomain("appassets.androidplatform.net")
            // http-страница + http-фикстура с 10.0.2.2: без этого WebView блокирует
            // картинки как mixed content (проверено на tv34: MIXED_CONTENT_ALWAYS_ALLOW
            // не спасает; см. REPORT.md, раздел 4).
            .setHttpAllowed(true)
            .addPathHandler("/", WebViewAssetLoader.PathHandler { path ->
                val cleaned = path.trimStart('/')
                try {
                    val stream = assets.open(cleaned)
                    val ext = cleaned.substringAfterLast('.', "")
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                        ?: when (ext) {
                            "js" -> "application/javascript"
                            "json" -> "application/json"
                            "woff2" -> "font/woff2"
                            else -> "application/octet-stream"
                        }
                    val encoding = if (mime.startsWith("text/") || mime.endsWith("json")) "utf-8" else null
                    WebResourceResponse(mime, encoding, stream)
                } catch (e: java.io.FileNotFoundException) {
                    null
                }
            })
            .build()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                return assetLoader.shouldInterceptRequest(request.url)
            }
        }
        val baseUrl = intent.getStringExtra("baseUrl")
        // CONTRACT §2 (исправление 2026-12-19): бандл (index.html, JS, CSS, шрифты)
        // живёт в APK и грузится через WebViewAssetLoader — как в реальном приложении;
        // по HTTP из baseUrl идут только данные, картинки и видео. baseUrl передаётся
        // JS query-параметром; смешанный контент разрешён (MIXED_CONTENT_ALWAYS_ALLOW),
        // serve.py шлёт Access-Control-Allow-Origin: *.
        val loadTarget = if (baseUrl != null) {
            "http://appassets.androidplatform.net/index.html?baseUrl=" + Uri.encode(baseUrl)
        } else {
            "http://appassets.androidplatform.net/index.html"
        }
        webView.loadUrl(loadTarget)
        root.addView(
            webView,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        setContentView(root)
    }

    /** D-pad и Enter/Escape/Back уходят в JS; WebView собственной фокус-логикой не занимается. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val name = keyName(event.keyCode)
            if (name != null) {
                webView.evaluateJavascript("window.onProtoKey && window.onProtoKey('$name')", null)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun keyName(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> "DPAD_LEFT"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "DPAD_RIGHT"
        KeyEvent.KEYCODE_DPAD_UP -> "DPAD_UP"
        KeyEvent.KEYCODE_DPAD_DOWN -> "DPAD_DOWN"
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "Enter"
        KeyEvent.KEYCODE_ESCAPE -> "Escape"
        KeyEvent.KEYCODE_BACK -> "Backspace"
        else -> null
    }

    /**
     * Запуск видео по HTTP из baseUrl (CONTRACT §2): JS передаёт полный URL
     * фикстуры; ExoPlayer использует стандартный HTTP-источник (Range/seek).
     */
    fun playVideo(url: String) {
        val player = videoPlayer
        if (player == null) {
            val newPlayer = ExoPlayer.Builder(this).build()
            videoPlayer = newPlayer
            playerView.setPlayer(newPlayer)
            playerView.visibility = View.VISIBLE
            newPlayer.setMediaItem(MediaItem.fromUri(Uri.parse(url)))
            newPlayer.prepare()
            newPlayer.playWhenReady = true
        } else {
            // Возобновление после паузы.
            player.play()
        }
    }

    /** После закрытия плеера: слой видео скрыт и освобождён (CONTRACT §3). */
    fun stopVideo() {
        videoPlayer?.release()
        videoPlayer = null
        playerView.setPlayer(null)
        playerView.visibility = View.GONE
    }

    override fun onDestroy() {
        stopVideo()
        webView.destroy()
        super.onDestroy()
    }
}