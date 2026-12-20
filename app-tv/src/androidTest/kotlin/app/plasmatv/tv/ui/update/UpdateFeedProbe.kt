package app.plasmatv.tv.ui.update

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import app.plasmatv.design.LocalUiLanguage
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.data.update.UpdateRepository
import app.plasmatv.tv.ui.PlasmaTheme
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient

class UpdateFeedProbe : Instrumentation() {
    private lateinit var arguments: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        this.arguments = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val scope = CoroutineScope(Dispatchers.Default)
        var activity: ComponentActivity? = null
        try {
            val port = requireNotNull(arguments.getString("port")).toInt()
            val repository = UpdateRepository.create(
                targetContext, localClient(port), scope, Base64.getDecoder().decode(arguments.getString("publicKey")),
            )
            val main = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            activity = main
            runOnMainSync {
                main.setContent {
                    PlasmaTheme {
                        CompositionLocalProvider(LocalUiLanguage provides "ru-RU") { UpdateOfferDialog(repository) }
                    }
                }
                repository.checkNow()
            }
            uiAutomation.serviceInfo = uiAutomation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            val title = "Доступна версия 9.8.7"
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
                if (uiAutomation.windows.any { containsText(it.root, title) }) {
                    check(repository.offer.value?.update?.asset?.sha256 != null)
                    val screenshot = checkNotNull(uiAutomation.takeScreenshot())
                    File(targetContext.cacheDir, "update-feed-probe.png").outputStream().use {
                        check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    result.putString("passed", title)
                    break
                }
                SystemClock.sleep(100)
            }
            check(result.containsKey("passed")) { "no offer appeared, status=${repository.status.value}" }
        } catch (e: Throwable) {
            result.putString("failure", e.stackTraceToString())
        } finally {
            scope.cancel()
            runOnMainSync { activity?.finish() }
            finish(if (result.containsKey("failure")) Activity.RESULT_CANCELED else Activity.RESULT_OK, result)
        }
    }

    private fun containsText(node: AccessibilityNodeInfo?, text: String): Boolean {
        if (node == null) return false
        if (node.text?.toString()?.replace("\u2060", "") == text) return true
        return (0 until node.childCount).any { containsText(node.getChild(it), text) }
    }

    private fun localClient(port: Int): OkHttpClient {
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(
            Base64.getDecoder().decode(arguments.getString("certificate")).inputStream(),
        )
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("local", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            .trustManagers.single() as X509TrustManager
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        return OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust)
            .addInterceptor { chain ->
                val request = chain.request()
                val path = when (request.url.toString()) {
                    "https://plasma-media.github.io/services/update.json" -> "/update.json"
                    "https://plasma-media.github.io/services/update.json.sig" -> "/update.json.sig"
                    else -> throw java.io.IOException("unexpected request in local feed probe")
                }
                chain.proceed(request.newBuilder().url("https://127.0.0.1:$port$path").build())
            }.build()
    }
}
