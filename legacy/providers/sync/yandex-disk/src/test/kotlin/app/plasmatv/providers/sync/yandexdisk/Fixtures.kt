package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.core.sync.PrivateCredentialFile
import app.plasmatv.providers.sync.objectstore.*
import java.time.OffsetDateTime
import java.time.ZoneOffset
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
    reply(buildJsonObject { put("error", error); put("error_description", "fictional") }.toString(), code)
internal fun MockWebServer.next(): RecordedRequest = checkNotNull(takeRequest(5, TimeUnit.SECONDS))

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

/** The part of the Yandex Disk REST API the adapter uses, with its upload and download links. */
internal class FakeDisk(private val server: MockWebServer, private val pageSize: Int = 2) : Dispatcher() {
    class Item(val name: String, val created: OffsetDateTime, val bytes: ByteArray)
    /** Folder name → files by name. */
    val folders = linkedMapOf<String, LinkedHashMap<String, Item>>()
    val requests = mutableListOf<RecordedRequest>()
    var acceptedToken: String? = null
    var intercept: (RecordedRequest) -> MockResponse? = { null }
    var loseNextUpload = false
    var corruptLostUpload = false
    private var counter = 0

    val api get() = server.url("/v1/disk/")
    private fun link(route: String, path: String) = server.url("/$route").newBuilder().addQueryParameter("p", path).build()
    private fun linkReply(route: String, path: String, method: String) =
        reply("""{"href":"${link(route, path)}","method":"$method","templated":false}""")
    private fun find(path: String): Item? = path.removePrefix("app:/").split('/').let { folders[it[0]]?.get(it.getOrNull(1)) }

    @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        intercept(request)?.let { return it }
        val route = request.url.encodedPath
        val credential = request.headers["Authorization"]
        val authorized = credential?.startsWith("OAuth ") == true &&
            acceptedToken?.let { credential == "OAuth $it" } != false
        return when (route) {
            "/upload" -> if (credential != null) reply(code = 400) else {
                val (folder, name) = request.url.queryParameter("p")!!.removePrefix("app:/").split('/')
                folders.getValue(folder)[name] = Item(name,
                    OffsetDateTime.of(2026, 1, 1, 3, 0, 0, 0, ZoneOffset.ofHours(3)).plusSeconds((++counter).toLong()),
                    if (loseNextUpload && corruptLostUpload) byteArrayOf(8) else request.body!!.toByteArray())
                if (loseNextUpload) {
                    loseNextUpload = false
                    return MockResponse.Builder().onResponseStart(mockwebserver3.SocketEffect.CloseSocket()).build()
                }
                reply("", 201)
            }
            "/file" -> if (!authorized) reply(code = 401) else
                reply("", 302, "Location" to link("storage", request.url.queryParameter("p")!!).toString())
            "/storage" -> if (credential != null) reply(code = 400) else
                MockResponse.Builder().body(okio.Buffer().write(find(request.url.queryParameter("p")!!)!!.bytes)).build()
            else -> if (!authorized) reply(code = 401) else api(request, route)
        }
    }

    private fun api(request: RecordedRequest, route: String): MockResponse {
        val path = request.url.queryParameter("path")!!
        val relative = path.removePrefix("app:/")
        return when {
            route == "/v1/disk/resources/upload" ->
                if (relative.substringBefore('/') !in folders) reply("""{"error":"DiskPathDoesntExistsError"}""", 409)
                else if (request.url.queryParameter("overwrite") == "false" && find(path) != null)
                    reply("""{"error":"DiskResourceAlreadyExistsError"}""", 409)
                else linkReply("upload", path, "PUT")
            route == "/v1/disk/resources/download" ->
                if (find(path) == null) reply(code = 404) else linkReply("file", path, "GET")
            request.method == "PUT" ->
                if (relative in folders) reply(code = 409) else { folders[relative] = linkedMapOf(); reply("{}", 201) }
            relative.isEmpty() -> reply("""{"type":"dir"}""")
            '/' in relative -> if (find(path) == null) reply(code = 404) else reply("""{"type":"file"}""")
            else -> listing(relative, request)
        }
    }

    private fun listing(folder: String, request: RecordedRequest): MockResponse {
        val files = folders[folder] ?: return reply("""{"error":"DiskNotFoundError"}""", 404)
        val offset = request.url.queryParameter("offset")!!.toInt()
        val all = files.values.sortedBy { it.name }
        return reply(buildJsonObject {
            putJsonObject("_embedded") {
                put("total", all.size)
                putJsonArray("items") {
                    all.drop(offset).take(pageSize).forEach { item -> addJsonObject {
                        put("name", item.name); put("type", "file"); put("created", item.created.toString())
                    } }
                }
            }
        }.toString())
    }
}
