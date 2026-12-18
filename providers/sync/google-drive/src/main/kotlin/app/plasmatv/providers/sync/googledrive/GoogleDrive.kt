package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*

import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.toByteString

/** Drive v3 access to the app-created sync folder in My Drive. */
class GoogleDriveStorage(
    private val client: OkHttpClient,
    private val token: AccessToken,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val api: HttpUrl = "https://www.googleapis.com/".toHttpUrl(),
) {
    init {
        require((api.isHttps && api.host == "www.googleapis.com") ||
            (api.scheme == "http" && api.host in setOf("localhost", "127.0.0.1", "::1")))
        require(api.username.isEmpty() && api.password.isEmpty() && api.query == null)
    }
    private val safeClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private suspend fun call(request: Request): String = callBytes(request).toString(Charsets.UTF_8)
    private class CreateConflict : Exception()

    private suspend fun callBytes(request: Request, detectCreateConflict: Boolean = false): ByteArray {
        try {
            repeat(2) { attempt ->
                val used = token.current()
                var unauthorized = false
                val result = safeClient.execute(request.newBuilder().header("Authorization", "Bearer $used").build(), io) { response ->
                    when (response.code) {
                        in 200..299 -> {
                            val limit = (MAX_PACKET_BYTES * 2).toLong()
                            if (response.body.contentLength() > limit || response.body.source().request(limit + 1)) throw SyncFailure(SyncError.INVALID_DATA)
                            response.body.source().buffer.readByteArray()
                        }
                        401 -> { unauthorized = true; byteArrayOf() }
                        403 -> {
                            val raw = response.readUtf8Limited(32_768)
                            val reasons = runCatching { syncJson.parseToJsonElement(raw).jsonObject["error"]?.jsonObject
                                ?.get("errors")?.jsonArray?.mapNotNull { it.jsonObject["reason"]?.jsonPrimitive?.content } }.getOrNull().orEmpty()
                            throw SyncFailure(if (reasons.any { it in QUOTA_REASONS }) SyncError.QUOTA else SyncError.AUTHORIZATION)
                        }
                        404 -> throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
                        429, 507 -> throw SyncFailure(SyncError.QUOTA)
                        408, 504 -> throw SyncFailure(SyncError.TIMEOUT)
                        409 -> if (detectCreateConflict) throw CreateConflict() else throw SyncFailure(SyncError.INVALID_DATA)
                        in 300..499 -> throw SyncFailure(SyncError.INVALID_DATA)
                        else -> throw SyncFailure(SyncError.OFFLINE)
                    }
                }
                if (!unauthorized) return result
                if (!token.rejected(used, terminal = attempt == 1) || attempt == 1) throw SyncFailure(SyncError.AUTHORIZATION)
            }
            throw SyncFailure(SyncError.AUTHORIZATION)
        } catch (e: OAuthFailure) { throw e.asSyncFailure() }
    }
    private val folderLock = Mutex()
    private var cachedRoot: String? = null
    private val cachedGroups = mutableMapOf<String, String>()
    private data class ResolvedFolder(val id: String, val fromCache: Boolean)

    private fun isStaleFolderFailure(failure: SyncFailure): Boolean =
        failure.reason == SyncError.BOOTSTRAP_REQUIRED || failure.reason == SyncError.AUTHORIZATION

    /** Two TVs publishing at the same moment may both create a folder: the oldest one deterministically wins,
     * so every device converges on it. A folder the user deleted is simply recreated by the next publication. */
    private suspend fun lookupRootLocked(): String? =
        listFiles("'me' in owners and mimeType = 'application/vnd.google-apps.folder' and appProperties has { key='plasmaRoot' and value='v1' }",
            orderBy = "createdTime,name").firstOrNull()?.also { cachedRoot = it }

    private suspend fun resolveRoot(): ResolvedFolder? = folderLock.withLock {
        cachedRoot?.let { return@withLock ResolvedFolder(it, fromCache = true) }
        lookupRootLocked()?.let { ResolvedFolder(it, fromCache = false) }
    }

    private suspend fun resolveGroup(namespace: String, create: Boolean): ResolvedFolder? = folderLock.withLock {
        cachedGroups[namespace]?.let { return@withLock ResolvedFolder(it, fromCache = true) }
        val rootFromCache = cachedRoot != null
        var root = cachedRoot ?: lookupRootLocked() ?: return@withLock null
        fun groupQuery(parentId: String) =
            "'$parentId' in parents and mimeType = 'application/vnd.google-apps.folder' " +
                "and appProperties has { key='plasmaGroup' and value='$namespace' }"
        val present = try {
            listFiles(groupQuery(root), orderBy = "createdTime,name").firstOrNull()
        } catch (failure: SyncFailure) {
            if (!isStaleFolderFailure(failure)) throw failure
            cachedRoot = null
            cachedGroups.clear()
            if (!rootFromCache) throw failure
            root = lookupRootLocked() ?: return@withLock null
            listFiles(groupQuery(root), orderBy = "createdTime,name").firstOrNull()
        }
        if (present != null || !create) {
            return@withLock present?.also { cachedGroups[namespace] = it }
                ?.let { ResolvedFolder(it, fromCache = false) }
        }
        val activeRoot = try {
            makeFolder(root, namespace, "plasmaGroup", namespace)
            root
        } catch (failure: SyncFailure) {
            if (!isStaleFolderFailure(failure)) throw failure
            cachedRoot = null
            cachedGroups.clear()
            if (!rootFromCache) throw failure
            val freshRoot = lookupRootLocked() ?: return@withLock null
            makeFolder(freshRoot, namespace, "plasmaGroup", namespace)
            freshRoot
        }
        listFiles(groupQuery(activeRoot), orderBy = "createdTime,name").firstOrNull()
            ?.also { cachedGroups[namespace] = it }
            ?.let { ResolvedFolder(it, fromCache = false) }
    }

    private suspend fun invalidateFolder(groupFolder: Boolean, namespace: String, staleId: String) = folderLock.withLock {
        if (groupFolder) {
            if (cachedGroups[namespace] == staleId) {
                cachedRoot = null
                cachedGroups.clear()
            }
        } else if (cachedRoot == staleId) {
            cachedRoot = null
            cachedGroups.clear()
        }
    }

    private suspend fun folder(): String? = resolveRoot()?.id

    suspend fun prepareFolder() {
        if (folder() != null) return
        makeFolder("root", "__plasma", "plasmaRoot", "v1")
        // Uploads always target the oldest visible folder, which may be another device's concurrent one.
        if (folder() == null) throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
    }

    private suspend fun makeFolder(parent: String, name: String, key: String, value: String) {
        val metadata = buildJsonObject {
            put("name", name)
            put("mimeType", "application/vnd.google-apps.folder")
            putJsonArray("parents") { add(parent) }
            putJsonObject("appProperties") { put(key, value) }
        }
        val url = api.newBuilder().addPathSegments("drive/v3/files").addQueryParameter("fields", "id").build()
        call(Request.Builder().url(url).post(metadata.toString().toRequestBody("application/json".toMediaType())).build())
    }

    fun objects(namespace: String): ObjectStorage {
        require(namespace.matches(Regex("[a-zA-Z0-9_-]{1,100}")))
        val groupFolder = namespace.startsWith("b2-") && namespace !in setOf("b2-heads", "b2-staged")
        suspend fun resolveParent(create: Boolean = false): ResolvedFolder? =
            if (groupFolder) resolveGroup(namespace, create) else resolveRoot()
        suspend fun <T> withParent(create: Boolean = false, onMissing: () -> T, block: suspend (String) -> T): T {
            val first = resolveParent(create) ?: return onMissing()
            return try {
                block(first.id)
            } catch (failure: SyncFailure) {
                if (!isStaleFolderFailure(failure)) throw failure
                invalidateFolder(groupFolder, namespace, first.id)
                if (!first.fromCache) throw failure
                val retry = resolveParent(create) ?: return onMissing()
                try {
                    block(retry.id)
                } catch (retryFailure: SyncFailure) {
                    if (isStaleFolderFailure(retryFailure)) invalidateFolder(groupFolder, namespace, retry.id)
                    throw retryFailure
                }
            }
        }
        return object : ObjectStorage {
            override suspend fun list(): List<String> = withParent(onMissing = { emptyList() }) { parent ->
                listFiles("'$parent' in parents and appProperties has { key='plasma' and value='$namespace' }",
                    orderBy = "createdTime,name")
            }
            override suspend fun listNamed(): List<StoredObject> {
                val tagged = "'me' in owners and appProperties has { key='plasma' and value='$namespace' }"
                // Readers see both copies if two TVs created the same group folder concurrently.
                if (groupFolder) return search(tagged, "createdTime,name", named = true)
                return withParent(onMissing = { emptyList() }) { parent ->
                    search("'$parent' in parents and $tagged", "createdTime,name", named = true)
                }
            }
            override suspend fun get(id: String) = download(id)
            override suspend fun put(name: String, bytes: ByteArray) = store(name, bytes, verify = false)
            override suspend fun putChecked(name: String, bytes: ByteArray) = store(name, bytes, verify = true)

            private suspend fun store(name: String, bytes: ByteArray, verify: Boolean): String = try {
                withParent(
                    create = true,
                    onMissing = {
                        throw SyncFailure(if (groupFolder) SyncError.TEMPORARY_FAILURE else SyncError.BOOTSTRAP_REQUIRED)
                    },
                ) { parent ->
                    upload(parent, namespace, name, bytes, verify)
                }
            } catch (failure: SyncFailure) {
                if (!groupFolder || failure.reason != SyncError.BOOTSTRAP_REQUIRED) throw failure
                throw SyncFailure(SyncError.TEMPORARY_FAILURE)
            }
            override suspend fun delete(id: String) = remove(id)
        }
    }

    private suspend fun listFiles(query: String, orderBy: String? = null): List<String> =
        search(query, orderBy, named = false).map { it.id }

    private suspend fun search(query: String, orderBy: String?, named: Boolean): List<StoredObject> {
        val objects = mutableListOf<StoredObject>()
        val fields = if (named) "id,name" else "id"
        var page: String? = null
        val pages = mutableSetOf<String>()
        do {
            val url = api.newBuilder().addPathSegments("drive/v3/files")
                .addQueryParameter("spaces", "drive")
                .addQueryParameter("q", "trashed = false and $query")
                .addQueryParameter("fields", "nextPageToken,incompleteSearch,files($fields)").addQueryParameter("pageSize", "1000")
            orderBy?.let { url.addQueryParameter("orderBy", it) }
            page?.let { url.addQueryParameter("pageToken", it) }
            val result = syncJson.parseToJsonElement(call(Request.Builder().url(url.build()).build())).jsonObject
            if (result["incompleteSearch"]?.jsonPrimitive?.booleanOrNull == true) throw SyncFailure(SyncError.OFFLINE)
            val files = result["files"]?.jsonArray ?: throw SyncFailure(SyncError.INVALID_DATA)
            objects += files.map {
                val item = it.jsonObject
                val id = item["id"]?.jsonPrimitive?.contentOrNull ?: throw SyncFailure(SyncError.INVALID_DATA)
                val name = if (named) item["name"]?.jsonPrimitive?.contentOrNull
                    ?: throw SyncFailure(SyncError.INVALID_DATA) else id
                StoredObject(id, name)
            }
            page = result["nextPageToken"]?.jsonPrimitive?.content
            if (page != null && !pages.add(page)) throw SyncFailure(SyncError.INVALID_DATA)
        } while (page != null)
        return objects
    }
    private suspend fun download(id: String): ByteArray {
        val url = api.newBuilder().addPathSegments("drive/v3/files").addPathSegment(id).addQueryParameter("alt", "media").build()
        return callBytes(Request.Builder().url(url).build())
    }
    private suspend fun remove(id: String) {
        require(id.matches(OBJECT_ID))
        val url = api.newBuilder().addPathSegments("drive/v3/files").addPathSegment(id).build()
        try { callBytes(Request.Builder().url(url).delete().build()) }
        catch (e: SyncFailure) { if (e.reason != SyncError.BOOTSTRAP_REQUIRED) throw e } // 404: already gone
    }
    private suspend fun upload(parent: String, namespace: String, name: String, bytes: ByteArray, verify: Boolean): String {
        require(bytes.size <= MAX_PACKET_BYTES * 2)
        val idUrl = api.newBuilder().addPathSegments("drive/v3/files/generateIds")
            .addQueryParameter("count", "1").addQueryParameter("space", "drive").build()
        val issued = syncJson.parseToJsonElement(call(Request.Builder().url(idUrl).build())).jsonObject
        val id = issued["ids"]?.jsonArray?.singleOrNull()?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.matches(OBJECT_ID) } ?: throw SyncFailure(SyncError.INVALID_DATA)
        val metadata = buildJsonObject {
            put("id", id); put("name", name); putJsonArray("parents") { add(parent) }
            putJsonObject("appProperties") { put("plasma", namespace) }
        }
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
        val url = api.newBuilder().addPathSegments("upload/drive/v3/files")
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", if (verify) "id,size,sha256Checksum" else "id").build()
        val request = Request.Builder().url(url).post(body).build()
        val reply = try {
            retryLostUpload { callBytes(request, detectCreateConflict = true) }
        } catch (_: CreateConflict) {
            return confirmExistingUpload(id, bytes, ::download)
        }
        val file = syncJson.parseToJsonElement(reply.decodeToString()).jsonObject
        if (file["id"]?.jsonPrimitive?.contentOrNull != id) throw SyncFailure(SyncError.INVALID_DATA)
        if (verify) checkUpload(id, bytes, file)
        return id
    }

    private suspend fun checkUpload(id: String, bytes: ByteArray, file: JsonObject) {
        val size = file["size"]
        if (size != null && (size as? JsonPrimitive)?.longOrNull != bytes.size.toLong())
            throw SyncFailure(SyncError.INVALID_DATA)
        val checksum = file["sha256Checksum"]
        val matches = if (checksum == null || checksum == JsonNull) {
            download(id).contentEquals(bytes)
        } else withContext(io) {
            bytes.toByteString().sha256().hex().equals((checksum as? JsonPrimitive)?.contentOrNull, ignoreCase = true)
        }
        if (!matches) throw SyncFailure(SyncError.INVALID_DATA)
    }
    private companion object { val QUOTA_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded", "storageQuotaExceeded", "downloadQuotaExceeded") }

}

