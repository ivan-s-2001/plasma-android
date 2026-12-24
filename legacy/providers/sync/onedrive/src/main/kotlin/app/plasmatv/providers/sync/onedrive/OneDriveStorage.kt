package app.plasmatv.providers.sync.onedrive

import app.plasmatv.core.network.execute
import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import java.time.Instant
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
 * Microsoft Graph access to the application folder (`/me/drive/special/approot`), one subfolder per namespace.
 * Listing pages through `@odata.nextLink`; a delta query is not used, because the objects are immutable and
 * the dataset needs the complete list.
 * https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder
 */
class OneDriveStorage(
    client: OkHttpClient,
    private val token: AccessToken,
    private val throttle: Throttle = Throttle(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val api: HttpUrl = GRAPH.toHttpUrl(),
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    init {
        require((api.isHttps && api.host == "graph.microsoft.com") || loopback(api))
        require(api.username.isEmpty() && api.password.isEmpty() && api.query == null)
    }
    /** Redirects are followed by hand: a download link is requested without the bearer token. */
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** Reading the app folder creates it. A OneDrive that cannot give the app its folder (not provisioned,
     * no licence) is an access problem, never an empty storage. */
    suspend fun prepare() { appRootId() }

    private suspend fun appRootId(): String {
        val url = url("me/drive/special/approot").addQueryParameter("\$select", "id").build()
        val reply = send(Request.Builder().url(url).build())
        if (reply.code == 404) throw SyncFailure(SyncError.AUTHORIZATION)
        if (!reply.successful) throw failure(reply)
        return objectId(json(reply))
    }

    fun objects(namespace: String): ObjectStorage {
        require(namespace.matches(NAME))
        return object : ObjectStorage {
            override suspend fun list() = listNamed().map { it.id }
            override suspend fun listNamed() = list(namespace)
            override suspend fun get(id: String) = download(id)
            override suspend fun put(name: String, bytes: ByteArray) = upload(namespace, name, bytes)
            override suspend fun delete(id: String) = remove(id)
        }
    }

    private suspend fun list(namespace: String): List<StoredObject> {
        var url = url("me/drive/special/approot:").addPathSegment("$namespace:").addPathSegment("children")
            .addQueryParameter("\$select", "id,name,createdDateTime,file").addQueryParameter("\$top", "200").build()
        val found = mutableListOf<Pair<Instant, StoredObject>>()
        val visited = mutableSetOf<HttpUrl>()
        while (true) {
            visited += url
            val reply = send(Request.Builder().url(url).build())
            // Only a missing folder on the first page means "no objects", and only while the app folder answers.
            if (reply.code == 404 && visited.size == 1) {
                prepare()
                return emptyList()
            }
            if (!reply.successful) throw failure(reply)
            val page = json(reply)
            for (element in page["value"] as? JsonArray ?: invalid()) {
                val item = element as? JsonObject ?: invalid()
                // Only files this adapter named are objects (see ObjectFiles).
                if (item["file"] == null) continue
                val name = string(item, "name")
                if (!ObjectFiles.isObject(name)) continue
                val created = try { Instant.parse(string(item, "createdDateTime")) } catch (_: DateTimeParseException) { invalid() }
                found += created to StoredObject(objectId(item), name)
            }
            val next = page["@odata.nextLink"] ?: break
            url = (next as? JsonPrimitive)?.contentOrNull?.toHttpUrlOrNull()?.takeIf(::sameService) ?: invalid()
            if (url in visited) invalid()
        }
        // The same order on every device: the dataset resolves concurrent publications by it.
        return found.sortedWith(compareBy({ it.first }, { it.second.id })).map { it.second }.distinctBy { it.id }
    }

    private suspend fun download(id: String): ByteArray {
        require(id.matches(OBJECT_ID))
        val url = url("me/drive/items").addPathSegment(id).addPathSegment("content").build()
        var reply = send(Request.Builder().url(url).build())
        var hops = 0
        while (reply.code in REDIRECTS) {
            if (++hops > 3) invalid()
            val link = reply.location?.toHttpUrlOrNull()?.takeIf {
                (it.isHttps || (loopback(api) && loopback(it))) && it.username.isEmpty() && it.password.isEmpty()
            } ?: invalid()
            reply = send(Request.Builder().url(link).build(), authorized = false)
            // An expired preauthenticated link is not a lost grant: the next pass gets a new one.
            if (reply.code == 401 || reply.code == 403) throw SyncFailure(SyncError.OFFLINE)
        }
        if (!reply.successful) throw failure(reply)
        return reply.body
    }

    private suspend fun remove(id: String) {
        require(id.matches(OBJECT_ID))
        val reply = send(Request.Builder().url(url("me/drive/items").addPathSegment(id).build()).delete().build())
        // 404: already removed by another device of the same superseded generation.
        if (reply.code != 404 && !reply.successful) throw failure(reply)
    }

    private suspend fun upload(namespace: String, name: String, bytes: ByteArray): String {
        require(name.matches(NAME) && bytes.size <= MAX_PACKET_BYTES * 2)
        val file = ObjectFiles.create(name)
        val path = url("me/drive/special/approot:").addPathSegment(namespace)
        val upload = path.build().newBuilder().addPathSegment("$file:").addPathSegment("content")
            .addQueryParameter("@microsoft.graph.conflictBehavior", "fail").build()
        val request = Request.Builder().url(upload).put(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
        val reply = retryLostUpload {
            val first = send(request)
            if (first.code != 404) first else {
                createFolder(namespace)
                send(request)
            }
        }
        if (reply.code == 409) {
            val lookup = path.addPathSegment(file).addQueryParameter("\$select", "id").build()
            val existing = send(Request.Builder().url(lookup).build())
            if (!existing.successful) throw failure(existing)
            return confirmExistingUpload(objectId(json(existing)), bytes, ::download)
        }
        if (!reply.successful) throw failure(reply)
        return objectId(json(reply))
    }

    private suspend fun createFolder(namespace: String) {
        val metadata = buildJsonObject {
            put("name", namespace)
            putJsonObject("folder") {}
            put("@microsoft.graph.conflictBehavior", "fail")
        }
        val url = url("me/drive/items").addPathSegment(appRootId()).addPathSegment("children").build()
        val reply = send(Request.Builder().url(url).post(metadata.toString().toRequestBody("application/json".toMediaType())).build())
        // 409: another TV created it first.
        if (!reply.successful && reply.code != 409) throw failure(reply)
    }

    private suspend fun send(request: Request, authorized: Boolean = true): HttpReply =
        sendRecovering(token.takeIf { authorized }, throttle, wait) { credential ->
            val outgoing = if (credential == null) request
                else request.newBuilder().header("Authorization", "Bearer $credential").build()
            client.execute(outgoing, io, ::read)
        }

    private fun read(response: Response): HttpReply {
        val limit = if (response.isSuccessful) (MAX_PACKET_BYTES * 2).toLong() else 32_768L
        val tooLarge = response.body.contentLength() > limit || response.body.source().request(limit + 1)
        if (tooLarge && response.isSuccessful) invalid()
        val body = if (tooLarge) byteArrayOf() else response.body.source().buffer.readByteArray()
        return HttpReply(response.code, body, response.header("Location"), response.header("Retry-After"))
    }

    private fun failure(reply: HttpReply) = SyncFailure(when (reply.code) {
        403 -> {
            val code = runCatching { json(reply)["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content }.getOrNull()
            if (code in QUOTA_CODES) SyncError.QUOTA else SyncError.AUTHORIZATION
        }
        404 -> SyncError.BOOTSTRAP_REQUIRED
        408, 504 -> SyncError.TIMEOUT
        423 -> SyncError.TEMPORARY_FAILURE
        507, 509 -> SyncError.QUOTA
        in 300..499 -> SyncError.INVALID_DATA
        else -> SyncError.OFFLINE
    })

    private fun url(path: String) = api.newBuilder().addPathSegments(path)
    private fun sameService(url: HttpUrl) = url.scheme == api.scheme && url.host == api.host && url.port == api.port &&
        url.username.isEmpty() && url.password.isEmpty()
    private fun json(reply: HttpReply): JsonObject =
        try { syncJson.parseToJsonElement(reply.body.decodeToString()) as? JsonObject ?: invalid() }
        catch (_: IllegalArgumentException) { invalid() }
    private fun string(item: JsonObject, key: String) = (item[key] as? JsonPrimitive)?.contentOrNull ?: invalid()
    private fun objectId(item: JsonObject) = string(item, "id").also { if (!it.matches(OBJECT_ID)) invalid() }
    private fun invalid(): Nothing = throw SyncFailure(SyncError.INVALID_DATA)

    companion object {
        const val GRAPH = "https://graph.microsoft.com/v1.0/"
        private val NAME = Regex("[a-zA-Z0-9_-]{1,100}")
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val QUOTA_CODES = setOf("quotaLimitReached", "activityLimitReached", "insufficientStorage")
        private fun loopback(url: HttpUrl) = url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1", "::1")
    }
}
