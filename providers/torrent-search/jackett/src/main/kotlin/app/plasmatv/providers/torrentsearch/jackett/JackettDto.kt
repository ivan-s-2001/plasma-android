package app.plasmatv.providers.torrentsearch.jackett

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Wire format of `api/v2.0/indexers/all/results` (Jackett JSON, also served by JacRed).
 * Every field is optional: both servers omit or null fields depending on version and indexer.
 */
@Serializable
internal data class JackettResponse(
    @SerialName("Results") val results: List<JackettResult>,
    /** Present (true) only on JacRed. */
    val jacred: Boolean? = null,
    @SerialName("Indexers") val indexers: JsonElement? = null,
)

@Serializable
internal data class JackettResult(
    @SerialName("Tracker") val tracker: String? = null,
    @SerialName("TrackerId") val trackerId: String? = null,
    @SerialName("Details") val details: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("PublishDate") val publishDate: String? = null,
    @SerialName("Category") val category: List<Int> = emptyList(),
    @SerialName("Seeders") val seeders: Int? = null,
    @SerialName("Peers") val peers: Int? = null,
    @SerialName("MagnetUri") val magnetUri: String? = null,
    /** Jackett download proxy; contains the API key. */
    @SerialName("Link") val link: String? = null,
    @SerialName("InfoHash") val infoHash: String? = null,
    /** JacRed extension: ISO 639-2 audio languages. */
    val languages: List<String> = emptyList(),
    /** JacRed extension: fields parsed by the aggregator. */
    val info: JacredInfo? = null,
    /** Optional stream list from JacRed. Older versions and indexers may omit it. */
    val ffprobe: JsonElement? = null,
)

@Serializable
internal data class JacredInfo(
    /** Vertical resolution; 480 is also used by JacRed when the title has no explicit resolution. */
    val quality: Int? = null,
    /** `sdr` or `hdr`; Dolby Vision is not distinguished. */
    val videotype: String? = null,
    val voices: List<String> = emptyList(),
    val types: List<String> = emptyList(),
    val seasons: List<Int> = emptyList(),
    /** Release year (field name is misspelled by the server). */
    val relased: Int? = null,
)

@Serializable
internal data class JackettServerInfo(
    @SerialName("app_version") val version: String? = null,
)
