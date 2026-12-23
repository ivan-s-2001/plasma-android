package app.plasmatv.tv.data.services

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.os.Bundle
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** Runs Coil's real memory and disk caches with a local response fixture. */
class TmdbImageCacheProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            runBlocking { checkCacheIsolation() }
            result.putString("stream", "AUTO served network, memory and disk; DIRECT and CHOSEN only tried their endpoints.")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun checkCacheIsolation() {
        val directory = Files.createTempDirectory(targetContext.cacheDir.toPath(), "tmdb-coil").toFile()
        val official = TmdbConfig.DEFAULT_IMAGE
        val mirror = "https://mirror.example/t/p/".toHttpUrl()
        val chosen = "https://selected.example/images/".toHttpUrl()
        val routing = MutableStateFlow(TmdbImageRouting(listOf(official, mirror), listOf(official, mirror), true))
        val hits = CopyOnWriteArrayList<String>()
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        // The fixture sits after the routing interceptor so it observes the actual destination.
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            hits += request.url.host
            check(request.header("Authorization") == null)
            check(request.url.query == null)
            val success = request.url.host == mirror.host
            val code = if (success) 200 else 503
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message(if (success) "OK" else "Unavailable")
                .body((if (success) png else ByteArray(0)).toResponseBody("image/png".toMediaType()))
                .header("Content-Type", "image/png").build()
        }.build()
        val calls = TmdbImageFailover(client) { routing.value }
        val loader = ImageLoader.Builder(targetContext)
            .components {
                add(TmdbImageCachePolicy { routing.value })
                add(OkHttpNetworkFetcherFactory(callFactory = { calls }))
            }
            .diskCache { DiskCache.Builder().directory(directory).build() }
            .build()
        try {
            val request = ImageRequest.Builder(targetContext)
                .data(official.resolve("w342/poster.jpg").toString()).build()
            check((loader.execute(request) as SuccessResult).dataSource == DataSource.NETWORK)
            check((loader.execute(request) as SuccessResult).dataSource == DataSource.MEMORY_CACHE)
            checkNotNull(loader.memoryCache).clear()
            check((loader.execute(request) as SuccessResult).dataSource == DataSource.DISK)
            check(hits.toList() == listOf(official.host, mirror.host)) { hits.toString() }

            routing.value = TmdbImageRouting(listOf(official), listOf(mirror), false)
            check(loader.execute(request) is ErrorResult) { "DIRECT reused AUTO's cached mirror image" }
            checkNotNull(loader.memoryCache).clear()
            routing.value = TmdbImageRouting(listOf(chosen), listOf(mirror), false)
            check(loader.execute(request) is ErrorResult) { "CHOSEN reused AUTO's cached mirror image" }
            check(hits.toList() == listOf(official.host, mirror.host, official.host, chosen.host)) { hits.toString() }
        } finally {
            loader.shutdown()
            directory.deleteRecursively()
        }
    }
}
