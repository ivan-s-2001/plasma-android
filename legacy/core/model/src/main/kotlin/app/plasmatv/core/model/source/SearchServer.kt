package app.plasmatv.core.model.source

import java.util.UUID

@JvmInline
value class SearchServerId(val value: String) {
    init {
        require(value.isNotBlank())
    }

    companion object {
        fun own() = SearchServerId(UUID.randomUUID().toString())
    }
}

enum class SearchServerType { JACRED, JACKETT }

enum class SearchServerGroup { A, B, OWN }

data class SearchServer(
    val id: SearchServerId,
    val name: String,
    val baseUrl: String,
    val type: SearchServerType,
    val isBuiltin: Boolean,
    val group: SearchServerGroup,
    val enabled: Boolean,
    val position: Int,
)

sealed interface SearchMode {
    data object Auto : SearchMode
    data class Pinned(val serverId: SearchServerId) : SearchMode
}

/** The APK is the only source of built-in server addresses and groups. */
object BuiltinSearchServers {
    val all: List<SearchServer> = listOf(
        "jac-red.ru" to SearchServerGroup.A,
        "jac.red" to SearchServerGroup.A,
        "jr.maxvol.pro" to SearchServerGroup.A,
        "crab.rip" to SearchServerGroup.A,
        "jacred.su" to SearchServerGroup.A,
        "jac.black" to SearchServerGroup.B,
        "ru.jac.black" to SearchServerGroup.B,
    ).mapIndexed { index, (host, group) ->
        SearchServer(SearchServerId("builtin.$host"), host, "https://$host/", SearchServerType.JACRED,
            isBuiltin = true, group = group, enabled = true, position = index)
    }
}

data class SearchProbeDetails(val version: String? = null, val indexerCount: Int? = null)

sealed interface SearchProbeResult {
    data class Ok(val ms: Long, val details: SearchProbeDetails) : SearchProbeResult
    data object WrongKey : SearchProbeResult
    /** Retry-After in seconds, when supplied by the server. */
    data class RateLimited(val retryAfter: Long?) : SearchProbeResult
    data object BadFormat : SearchProbeResult
    data object Timeout : SearchProbeResult
    data object NetworkError : SearchProbeResult
    data class HttpError(val code: Int) : SearchProbeResult
}
