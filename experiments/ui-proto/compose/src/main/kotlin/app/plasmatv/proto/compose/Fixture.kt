package app.plasmatv.proto.compose

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** Модели фикстуры (CONTRACT §2): схема как в fixture/out/data.json. */
@Serializable
data class FixtureRow(val id: String, val title: String, val items: List<FixtureItem>)

@Serializable
data class FixtureItem(
    val id: String,
    val title: String,
    val year: Int,
    val rating: Double,
    val overview: String,
    val poster: String,
    val backdrop: String,
)

@Serializable
data class Fixture(val rows: List<FixtureRow>)

/**
 * data.json по HTTP из baseUrl (CONTRACT §2). OkHttp-кеш (макс-возраст из
 * Cache-Control сервера) — тёплый старт не качает данные заново.
 */
suspend fun loadFixture(client: OkHttpClient, baseUrl: String): Fixture {
    val request = Request.Builder().url(baseUrl + "data.json").build()
    val deferred = CompletableDeferred<Response>()
    client.newCall(request).enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            deferred.completeExceptionally(e)
        }

        override fun onResponse(call: Call, response: Response) {
            deferred.complete(response)
        }
    })
    val response = deferred.await()
    // Чтение тела и разбор — вне главного потока (правила AGENTS: сеть и
    // тяжёлые преобразования вне главного потока).
    return withContext(Dispatchers.IO) {
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("data.json HTTP ${resp.code}")
            }
            val body = resp.body ?: throw IOException("data.json: пустое тело")
            val json = Json { ignoreUnknownKeys = true }
            json.decodeFromString<Fixture>(body.string())
        }
    }
}

/** Полный URL файла фикстуры из baseUrl (CONTRACT §2). */
fun resolveUrl(baseUrl: String, path: String): String =
    if (path.startsWith("http")) path else baseUrl.trimEnd('/') + "/" + path.trimStart('/')