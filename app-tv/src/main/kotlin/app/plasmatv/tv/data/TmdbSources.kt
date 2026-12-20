package app.plasmatv.tv.data

import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val TMDB_SOURCES_KEY = "tmdb.sources"

@Serializable
enum class TmdbKind { DATA, IMAGE }

@Serializable
data class TmdbCustomSource(val id: String, val kind: TmdbKind, val baseUrl: String)

@Serializable
data class TmdbSources(
    val version: Int = 1,
    val mode: TmdbSourceMode = TmdbSourceMode.AUTO,
    val customSources: List<TmdbCustomSource> = emptyList(),
    val selectedByKind: Map<TmdbKind, String> = emptyMap(),
) {
    val legacyDataUrl: String
        get() = customSources.firstOrNull { it.kind == TmdbKind.DATA }?.baseUrl.orEmpty()

    fun selectedId(kind: TmdbKind): String = selectedByKind[kind] ?: kind.officialId

    fun withMode(next: TmdbSourceMode): TmdbSources = copy(
        mode = next,
        selectedByKind = if (next == TmdbSourceMode.CHOSEN)
            TmdbKind.entries.associateWith(::selectedId) else selectedByKind,
    )

    fun select(kind: TmdbKind, id: String): TmdbSources =
        if (mode == TmdbSourceMode.CHOSEN) copy(selectedByKind = selectedByKind + (kind to id)) else this

    fun remove(id: String): TmdbSources = copy(
        customSources = customSources.filterNot { it.id == id },
        selectedByKind = selectedByKind.mapValues { (kind, selected) ->
            if (id == selected) kind.officialId else selected
        },
    )

    fun withLegacyDataUrl(url: String) = withLegacyUrl(TmdbKind.DATA, url)

    fun withLegacyUrl(kind: TmdbKind, url: String): TmdbSources {
        val first = customSources.firstOrNull { it.kind == kind }
        if (url == first?.baseUrl) return this
        val updated = first?.let { remove(it.id) } ?: this
        return if (url.isBlank()) updated else updated.copy(
            customSources = listOf(TmdbCustomSource(first?.id ?: "legacy:${kind.name}", kind, url)) + updated.customSources,
        )
    }
}

internal val TmdbKind.officialId get() = "official:$name"
internal val TmdbKind.officialBase get() = if (this == TmdbKind.DATA) TmdbConfig.DEFAULT_API else TmdbConfig.DEFAULT_IMAGE
internal fun TmdbKind.base(raw: String): HttpUrl =
    raw.toHttpUrl().let { if (this == TmdbKind.DATA) TmdbConfig.normalizeApiBase(it) else it }

private val sourceJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

internal fun encodeTmdbSources(value: TmdbSources): JsonElement =
    sourceJson.encodeToJsonElement(TmdbSources.serializer(), value)

internal fun readTmdbSources(record: JsonElement?, legacyData: String, legacyImage: String): TmdbSources {
    if (record == null) return TmdbSources()
        .withLegacyUrl(TmdbKind.DATA, cleanTmdbProxy(legacyData).orEmpty())
        .withLegacyUrl(TmdbKind.IMAGE, cleanTmdbProxy(legacyImage).orEmpty())
    val decoded = runCatching { sourceJson.decodeFromJsonElement(TmdbSources.serializer(), record) }.getOrNull()
    // An unreadable configuration must never silently enable mirror failover or forward a key.
    if (decoded == null || decoded.version != 1) return TmdbSources(mode = TmdbSourceMode.DIRECT)
    return decoded.copy(customSources = decoded.customSources.mapNotNull { source ->
        cleanTmdbProxy(source.baseUrl)?.takeIf { it.isNotEmpty() }?.let { source.copy(baseUrl = it) }
    }.filter { it.id.isNotBlank() && !it.id.startsWith("official:") && !it.id.startsWith("manifest:") }.distinctBy { it.id })
}

internal data class TmdbSourceRow(val id: String, val kind: TmdbKind, val base: HttpUrl, val custom: Boolean = false) {
    val official get() = id == kind.officialId
}

private fun AppSettings.manifestRows(kind: TmdbKind): List<TmdbSourceRow> =
    (if (kind == TmdbKind.DATA) serviceManifest?.tmdbApi else serviceManifest?.tmdbImage).orEmpty()
        .mapNotNull { entry -> entry.url.toHttpUrlOrNull()?.let { TmdbSourceRow("manifest:${kind.name}:${entry.id}", kind, it) } }
        .distinctBy { it.id }

internal fun tmdbConfigFrom(s: AppSettings, credential: String): TmdbConfig {
    val sources = s.tmdbSources
    fun custom(kind: TmdbKind) = sources.customSources.filter { it.kind == kind }.map { it.baseUrl }
    fun chosen(kind: TmdbKind): String {
        val id = sources.selectedId(kind)
        if (id == kind.officialId) return kind.officialBase.toString()
        return sources.customSources.firstOrNull { it.kind == kind && it.id == id }?.let { kind.base(it.baseUrl).toString() }
            ?: s.manifestRows(kind).firstOrNull { it.id == id }?.base?.toString().orEmpty()
    }
    return TmdbConfig(credential, language = s.language,
        apiHosts = s.manifestRows(TmdbKind.DATA).map { it.base },
        imageHosts = s.manifestRows(TmdbKind.IMAGE).map { it.base },
        apiMode = sources.mode, imageMode = sources.mode,
        chosenApiHost = chosen(TmdbKind.DATA), chosenImageHost = chosen(TmdbKind.IMAGE),
        customDataUrls = custom(TmdbKind.DATA), customImageUrls = custom(TmdbKind.IMAGE))
}

internal fun AppSettings.tmdbSourceRows(): List<TmdbSourceRow> {
    val builtin = TmdbKind.entries.reversed().flatMap { kind ->
        manifestRows(kind).filterNot { it.base == kind.officialBase }
    }
    fun official(kind: TmdbKind) = TmdbSourceRow(kind.officialId, kind, kind.officialBase)
    val custom = tmdbSources.customSources.map { TmdbSourceRow(it.id, it.kind, it.kind.base(it.baseUrl), custom = true) }
    return listOf(official(TmdbKind.DATA)) + builtin + official(TmdbKind.IMAGE) + custom
}

/** Data credentials must never be sent to a host already designated for images, and vice versa. */
internal fun AppSettings.permitsTmdbProbe(kind: TmdbKind, base: HttpUrl): Boolean {
    if (!base.isHttps || cleanTmdbProxy(base.toString()) != base.toString()) return false
    val opposite = if (kind == TmdbKind.DATA) TmdbKind.IMAGE else TmdbKind.DATA
    return base.host != opposite.officialBase.host &&
        manifestRows(opposite).none { it.base.host == base.host } &&
        tmdbSources.customSources.none { it.kind == opposite && it.kind.base(it.baseUrl).host == base.host }
}
