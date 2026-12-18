package app.plasmatv.providers.sync.googledrive

import app.plasmatv.providers.sync.objectstore.AccessToken
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * DRIVE-ROOT-CACHE (основание A60-6 п. 3): замер поисков ID корневой папки приложения и папки
 * группы на один обмен Google Drive.
 *
 * Обмен B2 выполняет операции хранилища в
 * фиксированном порядке: inspect (list манифестов + list пакетов), put пакета и повторный inspect
 * после записи. [GoogleDriveStorage] кеширует ID корневой папки (`plasmaRoot`) и папок групп
 * (`plasmaGroup`) на время жизни экземпляра хранилища/маршрута, поэтому на один обмен выполняется
 * ровно один поиск корня и один поиск папки группы (было 5 поисков корня и 3 поиска группы с
 * отправкой, 2 поиска корня без отправки).
 */
class DriveFolderLookupMeasurementTest {
    /** Transport-счётчик: считает запросы поиска корневой папки (`plasmaRoot`) и папки группы. */
    private class CountingDrive {
        var rootLookups = 0
        var groupLookups = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val query = request.url.queryParameter("q").orEmpty()
            val body = when {
                request.url.encodedPath == "/upload/drive/v3/files" -> """{"id":"issued"}"""
                request.url.encodedPath == "/drive/v3/files/generateIds" -> """{"ids":["issued"]}"""
                request.url.encodedPath == "/drive/v3/files" -> when {
                    "plasmaRoot" in query -> { rootLookups++; """{"files":[{"id":"plasma-root"}]}""" }
                    "plasmaGroup" in query -> { groupLookups++; """{"files":[{"id":"plasma-group"}]}""" }
                    else -> """{"files":[]}"""
                }
                else -> error("Unexpected request ${request.url}")
            }.toResponseBody()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body).build()
        }.build()
    }

    /**
     * Один обмен с существующим head и отправкой пакета: inspect → put → повторный inspect.
     *
     * Каждый inspect заново ищет корневую папку (манифесты — негрупповой namespace, поиск на каждый
     * вызов; пакетный namespace — новый экземпляр `objects()` на каждый inspect). Запись пакета
     * создаёт ещё один экземпляр и снова ищет корневую папку. Итого пять поисков корневой папки на
     * обмен — больше трёх, которые оценил аудит, потому что повторный inspect после записи добавляет
     * два поиска и ни один ID папки не переиспользуется.
     */
    @Test fun oneExchangeWithAPacketUploadRepeatsTheRootFolderLookup() = runBlocking {
        val drive = CountingDrive()
        val storage = GoogleDriveStorage(drive.client, AccessToken { "fictional" })
        // Манифесты: один экземпляр на весь обмен (поле B2-назначения), негрупповой namespace.
        val manifests = storage.objects("b2-heads")
        // inspect #1: active() → manifests.list(); затем packets(generation).list() (новый экземпляр).
        manifests.list()
        storage.objects("b2-gen-1").list()
        // put пакета: exchange() берёт packets(generation) заново и пишет в него.
        storage.objects("b2-gen-1").put("tv-author-1-full", byteArrayOf(1, 2, 3))
        // повторный inspect после записи: manifests.list(); packets(generation).list() (новый экземпляр).
        manifests.list()
        storage.objects("b2-gen-1").list()
        assertEquals("обмен с отправкой ищет корневую папку один раз", 1, drive.rootLookups)
        assertEquals("обмен с отправкой ищет папку группы один раз", 1, drive.groupLookups)
    }

    /**
     * Обмен без отправки пакета (нет ожидающего батча): только inspect, запись и повторный inspect
     * не выполняются. Один поиск корневой папки и один поиск папки группы.
     */
    @Test fun anExchangeWithoutAnUploadListsEachNamespaceOnce() = runBlocking {
        val drive = CountingDrive()
        val storage = GoogleDriveStorage(drive.client, AccessToken { "fictional" })
        val manifests = storage.objects("b2-heads")
        manifests.list()
        storage.objects("b2-gen-1").list()
        assertEquals("без записи обмен ищет корневую папку один раз", 1, drive.rootLookups)
        assertEquals("папка группы ищется один раз на пакетный namespace", 1, drive.groupLookups)
    }
}