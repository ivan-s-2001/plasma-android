package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.network.FailoverTiming
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/** Credentials belong to the selected endpoint for this attempt. */
fun tmdbApiClient(client: OkHttpClient): OkHttpClient =
    client.newBuilder().followRedirects(false)
        .callTimeout(FailoverTiming.HOST_LIMIT_MS, TimeUnit.MILLISECONDS).build()

fun Request.Builder.tmdbAuthorization(credential: String) {
    if (credential.startsWith("eyJ")) header("Authorization", "Bearer $credential")
}
