package app.plasmatv.providers.sync.yandexdisk

import app.plasmatv.core.network.execute
import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Yandex Disk REST access to the application folder (`app:/`), one subfolder per namespace. Files move through
 * short-lived links: an upload link takes no token, a download link takes the same token as the API.
 * https://yandex.ru/dev/disk-api/doc/ru/concepts/app-folders
 */
class YandexDiskStorage(
    client: OkHttpClient,
    private val token: AccessToken,
    private val throttle: Throttle = Throttle(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val api: HttpUrl = DISK.toHttpUrl(),
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    init {
        require((api.isHttps && api.host == "cloud-api.yandex.net") || loopback(api))
        require(api.username.isEmpty() && api.password.isEmpty() && api.query == null)
    }
    /** Redirects are followed by hand: the storage host of a download gets no token. */
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    // A lost upload response must retry from the create-only link request.
    private val uploadClient = this.client.newBuilder().retryOnConnectionFailure(false).build()

    /** The first request with the token creates the application folder. A Disk that does not give the app its
     * folder is an access problem, never an empty storage. */
    suspend fun prepare() {
        val reply = call(resource(APP).addQueryParameter("limit", "1").addQueryParameter("fields", "type").build())
        if (reply.code == 404) throw SyncFailure(SyncError.AUTHORIZATION)
        if (!reply.successful) throw failure(reply)
        string(json(reply), "type")
    }

    fun objects(namespace: String): ObjectStorage {
        require(namespace.matches(NAME))
        return object : ObjectStorage {
            override suspend fun list() = listNamed().map { it.id }
            override suspend fun listNamed() = list(namespace)
            override suspend fun get(id: String) = download(namespace, id)
            override suspend fun put(name: String, bytes: ByteArray) = upload(namespace, name, bytes)
            override suspend fun delete(id: String) = remove(namespace, id)
        }
    }

    private suspend fun list(namespace: String): List<StoredObject> {
        val found = mutableListOf<Pair<Instant, StoredObject>>()
        val names = mutableSetOf<String>()
        var offset = 0
        while (true) {
            // Sorted by name, which is unique: a file added meanwhile cannot push an older one off a page.
            val reply = call(resource(APP + namespace).addQueryParameter("limit", "$PAGE").addQueryParameter("offset", "$offset")
                .addQueryParameter("sort", "name")
                .addQueryParameter("fields", "_embedded.total,_embedded.items.name,_embedded.items.type,_embedded.items.created").build())
            // Only a missing folder on the first page means "no objects", and only while the app folder answers.
            if (reply.code == 404 && offset == 0) {
                prepare()
                return emptyList()
            }
            if (!reply.successful) throw failure(reply)
            val page = json(reply)["_embedded"] as? JsonObject ?: invalid()
            val total = (page["total"] as? JsonPrimitive)?.intOrNull ?: invalid()
            val items = page["items"] as? JsonArray ?: invalid()
            for (element in items) {
                val item = element as? JsonObject ?: invalid()
                val name = string(item, "name")
                if (!names.add(name)) continue
                // Only files this adapter named are objects (see ObjectFiles).
                if (string(item, "type") != "file" || !ObjectFiles.isObject(name)) continue
                val created = try { OffsetDateTime.parse(string(item, "created")).toInstant() }
                    catch (_: DateTimeParseException) { invalid() }
                found += created to StoredObject(name.removeSuffix(ObjectFiles.SUFFIX), name)
            }
            offset += items.size
            if (offset >= total || items.isEmpty()) {
                // A list that does not add up is retried, never taken as a shorter one.
                if (names.size < total) throw SyncFailure(SyncError.TEMPORARY_FAILURE)
                break
            }
            if (offset > MAX_ENTRIES) invalid()
        }
        // The same order on every device: the dataset resolves concurrent publications by it.
        return found.sortedWith(compareBy({ it.first }, { it.second.id })).map { it.second }
    }

    private suspend fun download(namespace: String, id: String): ByteArray {
        require(id.matches(OBJECT_ID))
        val reply = call(resource("$APP$namespace/$id${ObjectFiles.SUFFIX}", "resources/download").build())
        if (!reply.successful) throw failure(reply)
        var link = link(json(reply))
        var file = send(Request.Builder().url(link).build(), authorized = true)
        var hops = 0
        while (file.code in REDIRECTS) {
            if (++hops > 3) invalid()
            link = trusted(file.location) ?: invalid()
            file = send(Request.Builder().url(link).build(), authorized = false)
        }
        // An expired link is not a lost grant: the next pass asks for a new one.
        if (file.code == 403 || (file.code == 401 && hops > 0)) throw SyncFailure(SyncError.OFFLINE)
        if (!file.successful) throw failure(file)
        return file.body
    }

    private suspend fun upload(namespace: String, name: String, bytes: ByteArray): String {
        require(name.matches(NAME) && bytes.size <= MAX_PACKET_BYTES * 2)
        val file = ObjectFiles.create(name)
        val id = file.removeSuffix(ObjectFiles.SUFFIX)
        val path = "$APP$namespace/$file"
        val request = resource(path, "resources/upload").addQueryParameter("overwrite", "false").build()
        val body = bytes.toRequestBody("application/octet-stream".toMediaType())
        val stored = retryLostUpload {
            var reply = call(request)
            if (reply.code == 404 || (reply.code == 409 && !alreadyExists(reply))) {
                createFolder(namespace)
                reply = call(request)
            }
            if (alreadyExists(reply)) reply else {
                if (!reply.successful) throw failure(reply)
                val put = send(Request.Builder().url(link(json(reply))).put(body).build(), authorized = false,
                    transport = uploadClient)
                if (put.code in setOf(401, 403, 404)) throw SyncFailure(SyncError.OFFLINE)
                put
            }
        }
        if (stored.code == 409) return confirmExistingUpload(id, bytes) { download(namespace, it) }
        if (!stored.successful) throw failure(stored)
        // 202: the server has the bytes but the file is not on the Disk yet. Only a visible file is stored.
        if (stored.code == 202) awaitFile(path)
        return id
    }

    // A 409 whose body is not JSON cannot be confirmed as "the file exists"; it is treated as a
    // not-yet-stored conflict so the folder is created and the upload retried, never INVALID_DATA.
    private fun alreadyExists(reply: HttpReply): Boolean =
        reply.code == 409 && runCatching { (json(reply)["error"] as? JsonPrimitive)?.content }
            .getOrNull() == "DiskResourceAlreadyExistsError"

    private suspend fun awaitFile(path: String) {
        repeat(VISIBILITY_CHECKS) {
            wait(VISIBILITY_PAUSE_MS)
            val reply = call(resource(path).addQueryParameter("fields", "type").build())
            if (reply.successful) return
            if (reply.code != 404) throw failure(reply)
        }
        throw SyncFailure(SyncError.TEMPORARY_FAILURE)
    }

    /** Yandex deletes asynchronously like it uploads: only a visible removal is a removal. */
    private suspend fun remove(namespace: String, id: String) {
        require(id.matches(OBJECT_ID))
        val path = "$APP$namespace/$id${ObjectFiles.SUFFIX}"
        val reply = send(Request.Builder().url(resource(path).build()).delete().header("Accept", "application/json").build(), authorized = true)
        // 404: another device of the same superseded generation removed it first.
        if (reply.code == 404) return
        if (!reply.successful) throw failure(reply)
    }

    private suspend fun createFolder(namespace: String) {
        val request = Request.Builder().url(resource(APP + namespace).build()).put(ByteArray(0).toRequestBody()).build()
        val reply = send(request, authorized = true)
        // 409: another TV created it first.
        if (!reply.successful && reply.code != 409) throw failure(reply)
    }

    private fun resource(path: String, method: String = "resources") =
        api.newBuilder().addPathSegments(method).addQueryParameter("path", path)

    private suspend fun call(url: HttpUrl) = send(Request.Builder().url(url).header("Accept", "application/json").build(), authorized = true)

    private suspend fun send(request: Request, authorized: Boolean, transport: OkHttpClient = client): HttpReply =
        sendRecovering(token.takeIf { authorized }, throttle, wait) { credential ->
            val outgoing = if (credential == null) request
                else request.newBuilder().header("Authorization", "OAuth $credential").build()
            transport.execute(outgoing, io, ::read)
        }

    private fun read(response: Response): HttpReply {
        val limit = if (response.isSuccessful) (MAX_PACKET_BYTES * 2).toLong() else 32_768L
        val tooLarge = response.body.contentLength() > limit || response.body.source().request(limit + 1)
        if (tooLarge && response.isSuccessful) invalid()
        val body = if (tooLarge) byteArrayOf() else response.body.source().buffer.readByteArray()
        return HttpReply(response.code, body, response.header("Location"), response.header("Retry-After"))
    }

    /** The token and the user's data only go to Yandex hosts. */
    private fun trusted(raw: String?): HttpUrl? = raw?.toHttpUrlOrNull()?.takeIf { url ->
        url.username.isEmpty() && url.password.isEmpty() &&
            ((url.isHttps && LINK_DOMAINS.any { url.host == it || url.host.endsWith(".$it") }) ||
                (loopback(api) && loopback(url)))
    }

    private fun link(reply: JsonObject): HttpUrl {
        if ((reply["templated"] as? JsonPrimitive)?.booleanOrNull == true) invalid()
        return trusted(string(reply, "href")) ?: invalid()
    }

    private fun failure(reply: HttpReply) = SyncFailure(when (reply.code) {
        // 403 is also how Yandex refuses a Disk that is over its size.
        403 -> {
            val code = runCatching { (json(reply)["error"] as? JsonPrimitive)?.content }.getOrNull().orEmpty()
            if (QUOTA_WORDS.any { code.contains(it) }) SyncError.QUOTA else SyncError.AUTHORIZATION
        }
        404 -> SyncError.BOOTSTRAP_REQUIRED
        408, 504 -> SyncError.TIMEOUT
        // 413: over the tariff's file size; 423: upload traffic limit or maintenance.
        413, 423, 507 -> SyncError.QUOTA
        in 300..499 -> SyncError.INVALID_DATA
        else -> SyncError.OFFLINE
    })

    private fun json(reply: HttpReply): JsonObject =
        try { syncJson.parseToJsonElement(reply.body.decodeToString()) as? JsonObject ?: invalid() }
        catch (_: IllegalArgumentException) { invalid() }
    private fun string(item: JsonObject, key: String) = (item[key] as? JsonPrimitive)?.contentOrNull ?: invalid()
    private fun invalid(): Nothing = throw SyncFailure(SyncError.INVALID_DATA)

    companion object {
        const val DISK = "https://cloud-api.yandex.net/v1/disk/"
        private const val APP = "app:/"
        private const val PAGE = 200
        private const val MAX_ENTRIES = 1_000_000
        private const val VISIBILITY_CHECKS = 5
        private const val VISIBILITY_PAUSE_MS = 1_000L
        private val NAME = Regex("[a-zA-Z0-9_-]{1,100}")
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val LINK_DOMAINS = listOf("yandex.net", "yandex.ru", "yandex.com")
        private val QUOTA_WORDS = listOf("Space", "Quota", "Limit")
        private fun loopback(url: HttpUrl) = url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1", "::1")
    }
}
