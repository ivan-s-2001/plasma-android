package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.providers.sync.objectstore.AccessToken
import app.plasmatv.providers.sync.objectstore.OAuthGrant
import app.plasmatv.providers.sync.objectstore.TokenVault
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * DRIVE-ROOT-CACHE: восстановление кеша ID корневой и групповой папок Google Drive
 * (404/403 по устаревшему ID, выход и повторный вход, смена группы, конкурентное создание и чтение).
 */
class DriveFolderCacheTest {
    private fun response(chain: okhttp3.Interceptor.Chain, code: Int, body: String): Response =
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody())
            .build()

    @Test fun deletedAndRecreatedFolderRecoversFrom404WithOneRetry() = runBlocking {
        var activeRoot = "root-1"
        var activeGroup = "group-1"
        var rootLookups = 0
        var groupLookups = 0
        val uploadedParents = mutableListOf<String>()

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            when {
                request.url.encodedPath == "/drive/v3/files/generateIds" ->
                    response(chain, 200, """{"ids":["obj-1"]}""")
                request.url.encodedPath == "/upload/drive/v3/files" -> {
                    val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    val parent = Regex(""""parents":\["([^"]+)"\]""").find(body)?.groupValues?.get(1).orEmpty()
                    if (parent != activeGroup && parent != activeRoot) {
                        response(chain, 404, """{"error":{"code":404}}""")
                    } else {
                        uploadedParents += parent
                        response(chain, 200, """{"id":"obj-1"}""")
                    }
                }
                request.url.encodedPath == "/drive/v3/files" && "plasmaRoot" in query -> {
                    rootLookups++
                    response(chain, 200, """{"files":[{"id":"$activeRoot"}]}""")
                }
                request.url.encodedPath == "/drive/v3/files" && "plasmaGroup" in query -> {
                    if ("'$activeRoot' in parents" !in query) {
                        response(chain, 404, """{"error":{"code":404}}""")
                    } else {
                        groupLookups++
                        response(chain, 200, """{"files":[{"id":"$activeGroup"}]}""")
                    }
                }
                request.url.encodedPath == "/drive/v3/files" -> {
                    if ("'$activeRoot' in parents" !in query && "'$activeGroup' in parents" !in query) {
                        response(chain, 404, """{"error":{"code":404}}""")
                    } else {
                        response(chain, 200, """{"files":[{"id":"head-1"}]}""")
                    }
                }
                else -> error("Unexpected request ${request.url}")
            }
        }.build()

        val storage = GoogleDriveStorage(client, AccessToken { "fictional" })
        val manifests = storage.objects("b2-heads")
        assertEquals(listOf("head-1"), manifests.list())
        assertEquals("obj-1", storage.objects("b2-gen-1").put("tv-a-1-full", byteArrayOf(1)))
        assertEquals(1, rootLookups)
        assertEquals(1, groupLookups)
        assertEquals(listOf("group-1"), uploadedParents)

        // Другой ТВ удалил и пересоздал корневую и групповую папки: старые ID возвращают 404.
        activeRoot = "root-2"
        activeGroup = "group-2"

        // Отправка пакета по закешированному group-1 получает 404 → сбрасывает кеш, ищет заново и завершается успешно.
        assertEquals("obj-1", storage.objects("b2-gen-1").put("tv-a-2-full", byteArrayOf(2)))
        assertEquals(2, rootLookups)
        assertEquals(2, groupLookups)
        assertEquals(listOf("group-1", "group-2"), uploadedParents)

        // Повторный list манифестов уже использует обновлённый кеш root-2 без нового поиска.
        assertEquals(listOf("head-1"), manifests.list())
        assertEquals(2, rootLookups)

        // Удаление/пересоздание ещё раз — проверка восстановления на list() негруппового namespace.
        activeRoot = "root-3"
        assertEquals(listOf("head-1"), manifests.list())
        assertEquals(3, rootLookups)
    }

    @Test fun forbiddenFolderRecoversOnceWhileQuotaErrorDoesNotResetCache() = runBlocking {
        var activeRoot = "root-1"
        var rootLookups = 0
        var returnQuota = false

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            when {
                "plasmaRoot" in query -> {
                    rootLookups++
                    response(chain, 200, """{"files":[{"id":"$activeRoot"}]}""")
                }
                returnQuota -> response(chain, 403, """{"error":{"errors":[{"reason":"userRateLimitExceeded"}]}}""")
                "'$activeRoot' in parents" !in query ->
                    response(chain, 403, """{"error":{"errors":[{"reason":"insufficientFilePermissions"}]}}""")
                else -> response(chain, 200, """{"files":[{"id":"item-1"}]}""")
            }
        }.build()

        val storage = GoogleDriveStorage(client, AccessToken { "fictional" })
        val manifests = storage.objects("b2-heads")
        assertEquals(listOf("item-1"), manifests.list())
        assertEquals(1, rootLookups)

        // 403 QUOTA не сбрасывает кеш и не повторяет поиск.
        returnQuota = true
        try {
            manifests.list()
            fail("expected QUOTA")
        } catch (e: SyncFailure) {
            assertEquals(SyncError.QUOTA, e.reason)
        }
        assertEquals(1, rootLookups)

        // 403 non-quota по устаревшему ID сбрасывает кеш и восстанавливается одним повтором.
        returnQuota = false
        activeRoot = "root-2"
        assertEquals(listOf("item-1"), manifests.list())
        assertEquals(2, rootLookups)
    }

    @Test fun staleRootDuringGroupFolderCreationRecoversInOneRetry() = runBlocking {
        var activeRoot = "root-1"
        var rootLookups = 0
        var createdUnder: String? = null

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            when {
                request.url.encodedPath == "/drive/v3/files/generateIds" ->
                    response(chain, 200, """{"ids":["obj-1"]}""")
                request.url.encodedPath == "/upload/drive/v3/files" ->
                    response(chain, 200, """{"id":"obj-1"}""")
                request.method == "POST" && request.url.encodedPath == "/drive/v3/files" -> {
                    val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    val parent = Regex(""""parents":\["([^"]+)"\]""").find(body)?.groupValues?.get(1).orEmpty()
                    if (parent != activeRoot) {
                        response(chain, 404, """{"error":{"code":404}}""")
                    } else {
                        createdUnder = parent
                        response(chain, 200, """{"id":"new-group"}""")
                    }
                }
                "plasmaRoot" in query -> {
                    rootLookups++
                    response(chain, 200, """{"files":[{"id":"$activeRoot"}]}""")
                }
                "plasmaGroup" in query -> {
                    if (createdUnder == activeRoot) response(chain, 200, """{"files":[{"id":"new-group"}]}""")
                    else response(chain, 200, """{"files":[]}""")
                }
                else -> response(chain, 200, """{"files":[]}""")
            }
        }.build()

        val storage = GoogleDriveStorage(client, AccessToken { "fictional" })
        storage.objects("b2-heads").list()
        assertEquals(1, rootLookups)

        // Корень удалён и пересоздан до создания папки новой группы.
        activeRoot = "root-2"
        assertEquals("obj-1", storage.objects("b2-new").put("tv-a-1-full", byteArrayOf(1)))
        assertEquals(2, rootLookups)
        assertEquals("root-2", createdUnder)
    }

    @Test fun persistent404RetriesOnlyOnceAndReportsError() = runBlocking {
        var rootLookups = 0
        var listCalls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val query = chain.request().url.queryParameter("q").orEmpty()
            if ("plasmaRoot" in query) {
                rootLookups++
                response(chain, 200, """{"files":[{"id":"root-$rootLookups"}]}""")
            } else {
                listCalls++
                if (listCalls == 1) response(chain, 200, """{"files":[]}""")
                else response(chain, 404, """{"error":{"code":404}}""")
            }
        }.build()

        val storage = GoogleDriveStorage(client, AccessToken { "fictional" })
        val manifests = storage.objects("b2-heads")
        assertEquals(emptyList<String>(), manifests.list()) // заполняет кеш root-1
        assertEquals(1, rootLookups)

        try {
            manifests.list() // 404 по root-1 → сброс → поиск root-2 → 404 по root-2 → выход без цикла
            fail("expected BOOTSTRAP_REQUIRED")
        } catch (e: SyncFailure) {
            assertEquals(SyncError.BOOTSTRAP_REQUIRED, e.reason)
        }
        assertEquals(2, rootLookups)
        assertEquals(3, listCalls)
    }

    @Test fun signOutAndSignInCreatesFreshStorageAndSearchesRootAgain() = runBlocking {
        var storedGrant: OAuthGrant? = null
        val vault = object : TokenVault {
            override suspend fun load() = storedGrant
            override suspend fun save(grant: OAuthGrant) { storedGrant = grant }
            override suspend fun clear() { storedGrant = null }
        }
        var rootLookups = 0
        var currentRoot = "account-a-root"
        val usedParents = mutableListOf<String>()

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val query = request.url.queryParameter("q").orEmpty()
            when {
                path.endsWith("/device/code") -> response(
                    chain, 200,
                    """{"device_code":"dev","user_code":"ABCD-EFGH","verification_url":"https://www.google.com/device","expires_in":600,"interval":1}""",
                )
                path.endsWith("/token") -> response(
                    chain, 200,
                    """{"access_token":"tok-${rootLookups + 1}","refresh_token":"ref-${rootLookups + 1}","expires_in":3600}""",
                )
                "plasmaRoot" in query -> {
                    rootLookups++
                    response(chain, 200, """{"files":[{"id":"$currentRoot"}]}""")
                }
                else -> {
                    Regex("'([^']+)' in parents").find(query)?.groupValues?.get(1)?.let { usedParents += it }
                    response(chain, 200, """{"files":[]}""")
                }
            }
        }.build()

        val provider = GoogleDriveProvider(client, "fixture-client", "fixture-secret", vault)
        provider.authorize()
        val firstCredential = requireNotNull(provider.credentialId())
        val firstDestination = provider.destination(firstCredential)
        firstDestination.inspect()
        firstDestination.inspect()
        assertEquals("в пределах одного маршрута корень ищется один раз", 1, rootLookups)
        assertTrue(usedParents.all { it == "account-a-root" })

        // Выход и повторный вход (новый аккаунт / новый grant): новый экземпляр и новый поиск корня.
        provider.signOut()
        currentRoot = "account-b-root"
        provider.authorize()
        val secondCredential = requireNotNull(provider.credentialId())
        assertNotEquals(firstCredential, secondCredential)

        usedParents.clear()
        val secondDestination = provider.destination(secondCredential)
        secondDestination.inspect()
        assertEquals("после выхода и повторного входа выполняется новый поиск корня", 2, rootLookups)
        assertTrue(usedParents.isNotEmpty() && usedParents.all { it == "account-b-root" })
    }

    @Test fun groupSwitchUsesDistinctGroupFolderAndReusesCachedRoot() = runBlocking {
        var rootLookups = 0
        val groupLookups = mutableListOf<String>()
        val uploadedParents = mutableListOf<String>()

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            when {
                request.url.encodedPath == "/drive/v3/files/generateIds" ->
                    response(chain, 200, """{"ids":["obj-1"]}""")
                request.url.encodedPath == "/upload/drive/v3/files" -> {
                    val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    uploadedParents += Regex(""""parents":\["([^"]+)"\]""").find(body)!!.groupValues[1]
                    response(chain, 200, """{"id":"obj-1"}""")
                }
                "plasmaRoot" in query -> {
                    rootLookups++
                    response(chain, 200, """{"files":[{"id":"root-1"}]}""")
                }
                "plasmaGroup" in query -> {
                    val ns = Regex("value='([^']+)'").find(query)!!.groupValues[1]
                    groupLookups += ns
                    response(chain, 200, """{"files":[{"id":"folder-$ns"}]}""")
                }
                else -> response(chain, 200, """{"files":[]}""")
            }
        }.build()

        val storage = GoogleDriveStorage(client, AccessToken { "fictional" })
        storage.objects("b2-group-a").put("tv-1-full", byteArrayOf(1))
        storage.objects("b2-group-b").put("tv-1-full", byteArrayOf(2))
        storage.objects("b2-group-a").put("tv-2-full", byteArrayOf(3))

        assertEquals(1, rootLookups)
        assertEquals(listOf("b2-group-a", "b2-group-b"), groupLookups)
        assertEquals(listOf("folder-b2-group-a", "folder-b2-group-b", "folder-b2-group-a"), uploadedParents)
    }

    @Test fun concurrentLookupsShareSingleRootLookupAndOldestGroupFolderWins() = runBlocking {
        val rootLookups = AtomicInteger(0)
        var groupCreated = false
        val uploadedParents = mutableListOf<String>()

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            when {
                request.url.encodedPath == "/drive/v3/files/generateIds" ->
                    response(chain, 200, """{"ids":["obj-1"]}""")
                request.url.encodedPath == "/upload/drive/v3/files" -> {
                    val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    uploadedParents += Regex(""""parents":\["([^"]+)"\]""").find(body)!!.groupValues[1]
                    response(chain, 200, """{"id":"obj-1"}""")
                }
                request.method == "POST" && request.url.encodedPath == "/drive/v3/files" -> {
                    groupCreated = true
                    response(chain, 200, """{"id":"fork-group"}""")
                }
                "plasmaRoot" in query -> {
                    rootLookups.incrementAndGet()
                    Thread.sleep(20)
                    response(chain, 200, """{"files":[{"id":"root-1"}]}""")
                }
                "plasmaGroup" in query -> {
                    // Два ТВ создали папку группы одновременно: Drive возвращает их по createdTime,name, побеждает первая.
                    if (!groupCreated) response(chain, 200, """{"files":[]}""")
                    else response(chain, 200, """{"files":[{"id":"oldest-group"},{"id":"fork-group"}]}""")
                }
                else -> response(chain, 200, """{"files":[]}""")
            }
        }.build()

        val storage = GoogleDriveStorage(client, AccessToken { "fictional" })
        val manifests = storage.objects("b2-heads")
        (1..5).map { async { manifests.list() } }.awaitAll()
        assertEquals("параллельные обращения выполняют один поиск корня", 1, rootLookups.get())

        storage.objects("b2-race").put("tv-1-full", byteArrayOf(1))
        assertEquals(listOf("oldest-group"), uploadedParents)
    }
}
