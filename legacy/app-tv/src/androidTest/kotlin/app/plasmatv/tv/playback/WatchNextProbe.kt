package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.media.tv.TvContract.WatchNextPrograms as Programs
import app.plasmatv.core.model.media.*
import app.plasmatv.tv.data.profile.WatchNextPublisher
import app.plasmatv.tv.ui.favorites.NewEpisode
import kotlinx.coroutines.runBlocking
import java.time.LocalDate

/** Deterministic system-provider acceptance, with no catalog/network dependency. */
class WatchNextProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            runBlocking {
                val publisher = WatchNextPublisher(targetContext)
                fun rows(): List<Pair<String, Int>> = targetContext.contentResolver.query(Programs.CONTENT_URI,
                    arrayOf(Programs.COLUMN_INTERNAL_PROVIDER_ID, Programs.COLUMN_WATCH_NEXT_TYPE), null, null, null)!!.use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) }
                }
                val news = (1..12).map { number ->
                    val id = MediaId.tmdb(MediaType.SERIES, number.toLong())
                    val summary = MediaSummary(id, "Новая серия $number", null, null, null, emptyList(), null,
                        Artwork("https://example.org/poster.jpg", null))
                    NewEpisode(summary, EpisodeSummary(EpisodeRef(id, 1, 2), "Серия", null, LocalDate.now(), null, null))
                }
                publisher.clear()
                publisher.publish(emptyList(), news = news)
                check(rows().size == 10 && rows().all { it.second == Programs.WATCH_NEXT_TYPE_NEW })
                publisher.publish(emptyList(), preserve = setOf(news.first().series.id.key))
                check(rows().single().first == news.first().series.id.key)
                publisher.publish(emptyList()) // Removal from favorites / viewing started.
                check(rows().isEmpty())
                publisher.publish(emptyList(), news = news.take(1))
                publisher.clear() // Profile transition.
                check(rows().isEmpty())
                publisher.publish(emptyList(), news = news.take(1)) // Leave a row for adb content query.
            }
            result.putString("stream", "WatchNextProbe OK: NEW publication, limit, offline preservation, removal, profile clear\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", e.stackTraceToString()); finish(Activity.RESULT_CANCELED, result)
        }
    }
}
