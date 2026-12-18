package app.plasmatv.tv.data.sync

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Logs every sync HTTP call to tag `PlasmaSync`: method, host, result and duration. Never paths,
 * queries, headers, tokens or bodies. Applied only to the sync-scoped client (the shared client
 * stays silent), so a hung route shows exactly which service and which step stopped answering.
 * Failures log the exception class only: messages may quote URLs.
 */
class SyncHttpLogging(private val report: (String) -> Unit = SyncLog::info) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val started = System.currentTimeMillis()
        val prefix = "http: ${request.method} ${request.url.host}"
        return try {
            chain.proceed(request).also { response ->
                report("$prefix → ${response.code} in ${System.currentTimeMillis() - started} ms")
            }
        } catch (e: IOException) {
            report("$prefix → ${e.javaClass.simpleName} in ${System.currentTimeMillis() - started} ms")
            throw e
        }
    }
}
