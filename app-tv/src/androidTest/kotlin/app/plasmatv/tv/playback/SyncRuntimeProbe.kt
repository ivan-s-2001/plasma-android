package app.plasmatv.tv.playback

import app.plasmatv.tv.data.sync.CloudSyncController
import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import app.plasmatv.core.sync.*
import app.plasmatv.core.sync.Address
import androidx.room.withTransaction
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.readSyncState
import app.plasmatv.tv.data.history.writeSyncState
import app.plasmatv.tv.data.sync.syncRuntime
import app.plasmatv.tv.data.sync.RoomProviderLinks
import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.tv.data.sync.AndroidCredentialFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

/** Production controller, Room and Drive adapter against synthetic HTTP responses and two isolated databases. */
class SyncRuntimeProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            runBlocking(Dispatchers.IO) { runProbe() }
            result.putString("stream", "SyncRuntimeProbe PASS: code-free join, plain Drive data, explicit choice, cloud exchange and restart\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "SyncRuntimeProbe FAILED: ${e.javaClass.simpleName}: ${e.message?.take(160)}\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private class Drive : Interceptor {
        private class File(val namespace: String, val bytes: ByteArray)
        private val files = ConcurrentHashMap<String, File>()
        private val mime = "application/json".toMediaType()
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/device/code" -> """{"device_code":"fixture-device","user_code":"TEST-123","verification_url":"https://www.google.com/device","expires_in":60,"interval":1}""".toResponseBody(mime)
                "/token" -> """{"access_token":"fixture-access","refresh_token":"fixture-refresh","expires_in":3600}""".toResponseBody(mime)
                "/upload/drive/v3/files" -> {
                    val multipart = request.body as MultipartBody
                    val metadata = syncJson.parseToJsonElement(Buffer().also { multipart.part(0).body.writeTo(it) }.readUtf8()).jsonObject
                    check(metadata.getValue("parents").jsonArray.single().jsonPrimitive.content == "fixture-folder")
                    val namespace = metadata.getValue("appProperties").jsonObject.getValue("plasma").jsonPrimitive.content
                    val bytes = Buffer().also { multipart.part(1).body.writeTo(it) }.readByteArray()
                    val id = UUID.randomUUID().toString()
                    files[id] = File(namespace, bytes)
                    """{"id":"$id"}""".toResponseBody(mime)
                }
                "/drive/v3/files" -> {
                    if (request.method == "POST") {
                        files["fixture-folder"] = File("v1", byteArrayOf())
                        """{"id":"fixture-folder"}""".toResponseBody(mime)
                    } else {
                        val namespace = request.url.queryParameter("q")!!.substringAfter("value='").substringBefore("'")
                        buildJsonObject {
                            putJsonArray("files") {
                                files.forEach { (id, file) -> if (file.namespace == namespace) add(buildJsonObject { put("id", id) }) }
                            }
                        }.toString().toResponseBody(mime)
                    }
                }
                else -> if (request.method == "DELETE") {
                    files.remove(request.url.pathSegments.last())
                    "".toResponseBody()
                } else files.getValue(request.url.pathSegments.last()).bytes.toResponseBody()
            }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }
    }

    private suspend fun runProbe() = coroutineScope {
        val context = targetContext
        val names = listOf("runtime-sync-probe-a.db", "runtime-sync-probe-b.db", "runtime-sync-probe-c.db")
        names.forEach(context::deleteDatabase)
        val databases = names.map { HistoryDatabase.open(context, it) }
        val runtimes = databases.map { syncRuntime(it, this, progressBatchMs = 100) }
        val vaults = names.map { GoogleTokenVault(AndroidCredentialFile(context, "$it.grant.enc")) }
        vaults.forEach { it.clear() }
        val client = OkHttpClient.Builder().addInterceptor(Drive()).build()
        fun controller(index: Int): CloudSyncController {
            val google = GoogleDriveProvider(client, "fixture-client", "fixture-secret", vaults[index])
            val connections = SyncConnections(runtimes[index], RoomProviderLinks(databases[index]),
                mapOf("google-drive" to google::destination))
            return CloudSyncController(this, connections, google)
        }
        val controllers = databases.indices.map(::controller)
        val (a, b, c) = controllers
        val (aRuntime, bRuntime, cRuntime) = runtimes

        suspend fun waitFor(test: suspend () -> Boolean) = withTimeout(10_000) {
            while (!test()) delay(25)
        }
        suspend fun signIn(controller: CloudSyncController) {
            controller.beginSignIn()
            withTimeout(10_000) { controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED } }
        }

        try {
            val favorite = Address("favorites", "tmdb:movie:99101")
            aRuntime.core.change(favorite, JsonPrimitive(true))
            signIn(a)
            check(a.connect() == null && a.enabled.value) // empty Drive: published without a question

            val source = "btih:0000000000000000000000000000000000000002/1"
            val entity = "tmdb:movie:99102"
            val progress = Address("progress", entity, source = source)
            aRuntime.core.change(progress, buildJsonObject {
                put("source", source); put("positionMs", 60_000); put("durationMs", 3_600_000)
                put("finished", false); put("generation", 0); put("session", "runtime-test"); put("sequence", 1)
                put("filePath", "fixture.mkv")
            })
            waitFor { aRuntime.core.packet("google/out").events.isEmpty() }
            signIn(b)
            a.close()
            aRuntime.shutdown() // the first TV is not needed for the second one to join
            check(bRuntime.core.snapshot().records.isEmpty())
            check(b.connect() == null && b.enabled.value) // same Google account, empty TV: no codes, no approval
            check(bRuntime.core.snapshot().records.any { it.address == favorite })
            check(databases[1].dao().progress(entity, source)?.positionMs == 60_000L)

            // Recreate the pre-provider-API local wire format, keeping the real encrypted grant,
            // group access, acknowledged journal entry and a second, undelivered event.
            val delivered = bRuntime.core.change(Address("favorites", "tmdb:movie:99104"), JsonPrimitive(true))
            waitFor { bRuntime.core.packet("google/out").events.isEmpty() }
            b.close()
            bRuntime.detach("google")
            val queued = bRuntime.core.change(Address("favorites", "tmdb:movie:99105"), JsonPrimitive(true))
            val db = databases[1]
            val links = RoomProviderLinks(db)
            val link = syncJson.parseToJsonElement(links.read("google")!!).jsonObject
            links.write("google", JsonObject(link.filterKeys { it in setOf("credential", "group", "enabled") }).toString())
            db.withTransaction {
                val state = syncJson.parseToJsonElement(checkNotNull(db.dao().readSyncState())).jsonObject
                db.dao().writeSyncState(JsonObject(state - setOf("routeEpochs", "publishedGroups", "destinations")).toString())
            }
            check(bRuntime.core.packet("google/out").events.map { it.id } == listOf(queued.id))
            bRuntime.onNetworkChanged(false)
            val restored = controller(1)
            try {
                restored.start()
                waitFor { restored.enabled.value }
                check(bRuntime.core.packet("google/out").events.none { it.id == delivered.id })
                bRuntime.onNetworkChanged(true)
                waitFor { bRuntime.core.packet("google/out").events.isEmpty() }
                val newerFavorite = Address("favorites", "tmdb:movie:99103")
                cRuntime.core.change(newerFavorite, JsonPrimitive(true))
                signIn(c)
                val choice = c.connect() ?: error("both sides hold data: the user must choose")
                check(choice.cloudExists && !c.enabled.value)
                c.confirm(useCloud = false, choice)
                val nextGeneration = cRuntime.core.snapshot().generation
                restored.syncNow()
                waitFor { bRuntime.core.snapshot().generation == nextGeneration }
                check(bRuntime.core.snapshot().records.single().address == newerFavorite)
                check(databases[1].dao().progress(entity, source) == null)
                restored.pause()
                bRuntime.core.change(favorite, JsonPrimitive(true))
                check(bRuntime.core.snapshot().records.any { it.address == favorite })
            } finally {
                restored.close()
            }
        } finally {
            controllers.forEach { it.close() }
            runtimes.forEach { it.shutdown() }
            databases.forEach { it.close() }
            names.forEach(context::deleteDatabase)
            vaults.forEach { it.clear() }
        }
    }
}
