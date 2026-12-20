package app.plasmatv.tv.data.profile

import app.plasmatv.tv.data.tmdbImagePath
import app.plasmatv.tv.data.tmdbImageUrl
import app.plasmatv.tv.data.currentArtwork
import app.plasmatv.tv.data.storedArtwork
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract.WatchNextPrograms as Programs
import android.net.Uri
import android.provider.BaseColumns
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.ui.home.UpNext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The system provider scopes ordinary apps to their own rows. */
internal class WatchNextPublisher(
    private val context: Context,
) {
    private data class Existing(val id: Long, val poster: String?, val engagement: Long, val isNew: Boolean)
    private val posters = mutableMapOf<String, String?>()
    private val summaries = mutableMapOf<MediaId, MediaSummary>()
    suspend fun clear() = publish(emptyList())

    suspend fun publish(
        rows: List<ContinueEntry>,
        imageBase: String? = "",
        news: List<app.plasmatv.tv.ui.favorites.NewEpisode> = emptyList(),
        preserve: Set<String> = emptySet(),
        descriptions: Map<MediaId, MediaSummary> = emptyMap(),
        upcoming: List<Pair<UpNext, MediaSummary>> = emptyList(),
    ) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        try {
            val existing = resolver.query(Programs.CONTENT_URI,
                arrayOf(BaseColumns._ID, Programs.COLUMN_INTERNAL_PROVIDER_ID, Programs.COLUMN_POSTER_ART_URI,
                    Programs.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, Programs.COLUMN_WATCH_NEXT_TYPE), null, null, null)?.use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(cursor.getString(1), Existing(cursor.getLong(0), cursor.getString(2), cursor.getLong(3),
                            cursor.getInt(4) == Programs.WATCH_NEXT_TYPE_NEW))
                    }
                }
            }.orEmpty()
            existing.forEach { (key, program) ->
                posters[key] = if (MediaId.parse(key)?.namespace == MediaId.TMDB) tmdbImagePath(program.poster) else program.poster
            }
            val mostRecent = existing.entries.sortedByDescending { it.value.engagement }
                .map { (key, program) -> ExistingWatchNext(key, program.isNew) }
            val (continuations, fresh, preserved, next) = selectWatchNext(rows, news, preserve, mostRecent, upcoming)
            val newIds = fresh.mapTo(HashSet()) { it.series.id }.apply {
                addAll(next.filter { it.first.isNew }.map { it.first.series })
            }
            val qualified = continuations + next.map { (episode, series) ->
                ContinueEntry(episode.series, episode.episode, SourceKey("watch-next"), "", 0, 0,
                    episode.viewedAtMs, null, series.title)
            } + fresh.map { n ->
                ContinueEntry(n.series.id, n.episode.ref, app.plasmatv.tv.data.history.SourceKey("watch-next"), "", 0, 0,
                    n.episode.airDate!!.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), null, n.series.title)
            }
            val items = qualified.associateBy { it.media.key }
            summaries.keys.retainAll(qualified.map { it.media }.toSet())
            fresh.forEach { summaries[it.series.id] = it.series.storedArtwork() }
            next.forEach { (_, series) -> summaries[series.id] = series.storedArtwork() }
            continuations.forEach { item ->
                descriptions[item.media]?.let { summaries[item.media] = it.storedArtwork() }
            }
            posters.keys.retainAll(items.keys)
            val operations = ArrayList<ContentProviderOperation>()
            for ((key, id) in existing) {
                if (key in items) continue
                val uri = ContentUris.withAppendedId(Programs.CONTENT_URI, id.id)
                if (key !in preserved) {
                    operations += ContentProviderOperation.newDelete(uri).build()
                } else if (imageBase == null && id.poster != null && MediaId.parse(key)?.namespace == MediaId.TMDB) {
                    operations += ContentProviderOperation.newUpdate(uri)
                        .withValue(Programs.COLUMN_POSTER_ART_URI, null).build()
                }
            }
            for ((key, item) in items) {
                val intent = Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("plasma").authority("title")
                    .appendPath(key).build(), context, MainActivity::class.java)
                val values = ContentValues().apply {
                    put(Programs.COLUMN_INTERNAL_PROVIDER_ID, key)
                    val media = summaries[item.media]
                    put(Programs.COLUMN_TITLE, media?.title ?: item.title ?: key)
                    put(Programs.COLUMN_POSTER_ART_URI, watchNextPoster(media, imageBase, posters[key], item.media))
                    item.episode?.let {
                        put(Programs.COLUMN_SEASON_DISPLAY_NUMBER, it.season.toString())
                        put(Programs.COLUMN_EPISODE_DISPLAY_NUMBER, it.episode.toString())
                    }
                    put(Programs.COLUMN_TYPE, if (item.media.type == MediaType.MOVIE) Programs.TYPE_MOVIE else Programs.TYPE_TV_EPISODE)
                    put(Programs.COLUMN_WATCH_NEXT_TYPE, if (item.media in newIds) Programs.WATCH_NEXT_TYPE_NEW else Programs.WATCH_NEXT_TYPE_CONTINUE)
                    put(Programs.COLUMN_INTENT_URI, intent.toUri(Intent.URI_INTENT_SCHEME))
                    put(Programs.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, item.updatedAtMs)
                    put(Programs.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, item.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    put(Programs.COLUMN_DURATION_MILLIS, item.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                }
                val id = existing[key]?.id
                val operation = if (id == null) ContentProviderOperation.newInsert(Programs.CONTENT_URI)
                    else ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Programs.CONTENT_URI, id))
                operations += operation.withValues(values).build()
            }
            if (operations.isNotEmpty()) resolver.applyBatch(requireNotNull(Programs.CONTENT_URI.authority), operations)
        } catch (_: android.os.RemoteException) {
            // A vendor launcher may omit Watch Next. Local history is unaffected.
        } catch (_: android.content.OperationApplicationException) {
        } catch (_: IllegalArgumentException) {
        } catch (_: SecurityException) {
        }
    }
}

/** Resolved for every publication, including an offline fallback from the previous configuration. */
internal fun watchNextPoster(summary: MediaSummary?, imageBase: String?, legacyPoster: String? = null, id: MediaId? = summary?.id): String? =
    if (summary != null) summary.currentArtwork(imageBase).artwork.posterUrl
    else if (id?.namespace == MediaId.TMDB) tmdbImageUrl(legacyPoster, imageBase, "w342") else legacyPoster
