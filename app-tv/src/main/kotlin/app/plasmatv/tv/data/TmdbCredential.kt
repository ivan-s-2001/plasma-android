package app.plasmatv.tv.data

/** Where the catalog credential comes from. The value itself is never exposed to UI or logs. */
enum class TmdbKeySource { PERSONAL, APP, NONE }

/**
 * Effective TMDB credential: a non-empty personal key from device settings, otherwise the key
 * built into the APK. An invalid personal key is never silently replaced by the app key; the
 * user removes the override explicitly. The app key is never written into user settings.
 */
class TmdbCredentials(private val appKey: String) {
    val hasAppKey: Boolean get() = CatalogCredentials.tmdb(appKey).isNotBlank()

    fun source(personalKey: String): TmdbKeySource = when {
        CatalogCredentials.tmdb(personalKey).isNotBlank() -> TmdbKeySource.PERSONAL
        hasAppKey -> TmdbKeySource.APP
        else -> TmdbKeySource.NONE
    }

    fun effective(personalKey: String): String = CatalogCredentials.tmdb(personalKey).ifEmpty { CatalogCredentials.tmdb(appKey) }
}
