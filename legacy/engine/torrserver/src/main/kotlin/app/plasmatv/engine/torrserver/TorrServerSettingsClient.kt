package app.plasmatv.engine.torrserver

import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Typed client for the TorrServer `POST /settings` API (MatriX branch; field names verified
 * against MatriX.152). Network I/O runs on [ioDispatcher], errors are mapped like in
 * [TorrServerEngine]; coroutine cancellation is not converted into engine errors.
 */
class TorrServerSettingsClient(
    private val config: TorrServerConfig,
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Reads the current settings; unknown server fields are kept for [set]. */
    suspend fun get(): TorrServerSettings =
        TorrServerSettings.fromRaw(call("""{"action":"get"}""") { code, body ->
            if (code !in 200..299) throw torrserverHttpError(code)
            parseSettingsObject(body)
        })

    /**
     * Writes [settings] back as the full object: unknown server fields unchanged, typed fields
     * changed through [TorrServerSettings.copy] overwritten; fields the server omitted and the
     * caller did not change are not added. Only models obtained from [get] or [resetToDefaults]
     * carry the server snapshot and can be written; any other model is refused with
     * [IllegalArgumentException] before any request is sent. Validated first; on violation no
     * request is sent. The request body is built and serialized on [ioDispatcher], not on the
     * caller's thread.
     */
    suspend fun set(settings: TorrServerSettings) {
        val snapshot = requireNotNull(settings.raw) {
            "settings were not obtained from the server; call get() or resetToDefaults() first"
        }
        settings.validateForSet()
        val body = withContext(ioDispatcher) {
            val sets = buildJsonObject {
                snapshot.forEach { (name, value) -> put(name, value) }
                settings.changedFieldNames().forEach { name ->
                    typedSettingJson(settings, name)?.let { put(name, it) }
                }
            }
            buildJsonObject {
                put("action", "set")
                put("sets", sets)
            }.toString()
        }
        call(body) { code, _ ->
            if (code !in 200..299) throw torrserverHttpError(code)
        }
    }

    /** Resets the server settings to their defaults and returns the result of [get]. */
    suspend fun resetToDefaults(): TorrServerSettings {
        call("""{"action":"def"}""") { code, _ ->
            if (code !in 200..299) throw torrserverHttpError(code)
        }
        return get()
    }

    private suspend fun <T> call(body: String, handle: (code: Int, body: String) -> T): T {
        val request = config.requestBuilder(config.baseUrl.resolveBuilder("settings").build())
            .post(body.toRequestBody(JSON))
            .build()
        return torrserverCall(client, request, ioDispatcher, handle)
    }

    private fun parseSettingsObject(body: String): JsonObject {
        val element = try {
            json.parseToJsonElement(body)
        } catch (_: SerializationException) {
            // No cause and no fragment of the response: the parser quotes the whole input in its
            // message, and the response may carry secrets (e.g. TMDBSettings.APIKey).
            throw TorrentEngineException(TorrentEngineError.InvalidResponse("malformed settings JSON"))
        }
        return element as? JsonObject
            ?: throw TorrentEngineException(TorrentEngineError.InvalidResponse("settings response is not a JSON object"))
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        val json = Json { ignoreUnknownKeys = true }
    }
}