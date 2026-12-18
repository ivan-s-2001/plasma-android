package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.sync.PrivateCredentialFile
import app.plasmatv.providers.sync.objectstore.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

internal fun random() = UUID.randomUUID().toString()
internal fun reply(body: String = "{}", code: Int = 200, vararg headers: Pair<String, String>) =
    MockResponse.Builder().code(code).body(body).apply { headers.forEach { addHeader(it.first, it.second) } }.build()
internal fun oauthError(error: String, code: Int = 400) =
    reply(buildJsonObject { put("error", error); put("error_description", "AADSTS0: fictional") }.toString(), code)

internal class MemoryVault(var grant: OAuthGrant? = null) : TokenVault {
    override suspend fun load() = grant
    override suspend fun save(grant: OAuthGrant) { this.grant = grant }
    override suspend fun clear() { grant = null }
}

internal class MemoryFile(var value: String? = null) : PrivateCredentialFile {
    override suspend fun read() = value
    override suspend fun write(value: String) { this.value = value }
    override suspend fun clear() { value = null }
}

/** The part of Microsoft Graph the adapter uses: the app folder, its subfolders and their files. */
internal class FakeGraph(private val server: MockWebServer, private val pageSize: Int = 2) : Dispatcher() {
    class Item(val id: String, val name: String, val created: Instant, val bytes: ByteArray)
    val folders = linkedMapOf<String, MutableList<Item>>()
    val requests = mutableListOf<RecordedRequest>()
    var acceptedToken: String? = null
    var intercept: (RecordedRequest) -> MockResponse? = { null }
    var loseNextUpload = false
    var corruptLostUpload = false
    private var counter = 0

    val api get() = server.url("/v1.0/")

    @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        intercept(request)?.let { return it }
        val path = request.url.pathSegments
        if (path.first() == "download") {
            if (request.headers["Authorization"] != null) return reply(code = 400)
            val item = folders.values.flatten().first { it.id == path[1] }
            return MockResponse.Builder().body(okio.Buffer().write(item.bytes)).build()
        }
        val bearer = request.headers["Authorization"]?.removePrefix("Bearer ")
        if (bearer.isNullOrBlank() || acceptedToken?.let { it != bearer } == true) return reply(code = 401)
        val route = path.drop(1).joinToString("/")
        return when {
            route == "me/drive/special/approot" -> reply("""{"id":"ROOT!1"}""")
            route == "me/drive/special/approot/children" && request.method == "POST" ->
                reply("""{"error":{"code":"invalidRequest"}}""", 400)
            route == "me/drive/items/ROOT!1/children" && request.method == "POST" -> {
                val name = Json.parseToJsonElement(request.body!!.utf8()).jsonObject.getValue("name").jsonPrimitive.content
                if (name in folders) reply(code = 409) else { folders[name] = mutableListOf(); reply("""{"id":"F!$name"}""", 201) }
            }
            path.size == 7 && path[4] == "approot:" && path[6] == "children" -> page(path[5].removeSuffix(":"), request)
            path.size == 8 && path[4] == "approot:" && request.method == "PUT" -> {
                val items = folders.getOrPut(path[5]) { mutableListOf() }
                val name = path[6].removeSuffix(":")
                if (request.url.queryParameter("@microsoft.graph.conflictBehavior") == "fail" &&
                    items.any { it.name == name }) return reply("""{"error":{"code":"nameAlreadyExists"}}""", 409)
                items.removeAll { it.name == name }
                val item = Item("F04AA961744A809C!${++counter}", name, Instant.ofEpochMilli(1_000_000L + counter), if (loseNextUpload && corruptLostUpload) byteArrayOf(8) else request.body!!.toByteArray())
                items += item
                if (loseNextUpload) {
                    loseNextUpload = false
                    return MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build()
                }
                reply("""{"id":"${item.id}","file":{"hashes":{"quickXorHash":"AA=="}}}""", 201)
            }
            path.size == 7 && path[4] == "approot:" && request.method == "GET" -> {
                val item = folders[path[5]]?.firstOrNull { it.name == path[6] }
                if (item == null) reply(code = 404) else reply("""{"id":"${item.id}"}""")
            }
            path.size == 6 && path[3] == "items" && path[5] == "content" ->
                if (folders.values.none { items -> items.any { it.id == path[4] } }) reply(code = 404)
                else reply("", 302, "Location" to server.url("/download/${path[4]}?tempauth=fictional").toString())
            else -> reply(code = 404)
        }
    }

    private fun page(folder: String, request: RecordedRequest): MockResponse {
        val items = folders[folder] ?: return reply("""{"error":{"code":"itemNotFound"}}""", 404)
        val from = request.url.queryParameter("\$skiptoken")?.toInt() ?: 0
        // Newest first, as a service is free to answer: the adapter owns the order.
        val slice = items.reversed().drop(from).take(pageSize)
        return reply(buildJsonObject {
            putJsonArray("value") {
                slice.forEach { item -> addJsonObject {
                    put("id", item.id); put("name", item.name); put("createdDateTime", item.created.toString()); putJsonObject("file") {}
                } }
            }
            if (from + pageSize < items.size) put("@odata.nextLink",
                request.url.newBuilder().setQueryParameter("\$skiptoken", "${from + pageSize}").build().toString())
        }.toString())
    }
}

internal fun MockWebServer.next(): RecordedRequest = checkNotNull(takeRequest(5, TimeUnit.SECONDS))
