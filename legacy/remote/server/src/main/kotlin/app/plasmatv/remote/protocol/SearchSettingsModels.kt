package app.plasmatv.remote.protocol

import kotlinx.serialization.Serializable

/** Keys are supplied through secret.set/search.server.<id>.apiKey, never through list mutations. */
@Serializable
data class SearchServersArgs(
    val id: String? = null,
    val name: String? = null,
    val url: String? = null,
    val serverType: String? = null,
    val enabled: Boolean? = null,
    val order: List<String>? = null
) : CommandArgs {
    override fun toString(): String = "SearchServersArgs(<redacted>)"
}

@Serializable
data class SearchServerView(
    val id: String, val name: String, val url: String, val serverType: String,
    val builtin: Boolean, val enabled: Boolean, val position: Int, val keyStatus: SecretStatus
)

@Serializable
data class SearchServersResult(
    val servers: List<SearchServerView>, val sourceId: String? = null,
    val status: ConnectionStatus? = null
) : CommandResult
