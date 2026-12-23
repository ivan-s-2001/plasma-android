package app.plasmatv.tv.ui

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.design.StateTone
import app.plasmatv.engine.embedded.EmbeddedEngineException

/**
 * User-facing problem: text plus whether settings can fix it. Never contains URLs with keys.
 * [title] and [tone] shape the error state (18-design-system.md 8.14): what failed and whose part it is;
 * [settingsLabel] names the settings section that fixes it; [icon] is the state icon of the cause
 * (state-torrserver-error.html: the server for TorrServer, the magnifier for search).
 */
data class UserMessage(
    val text: String,
    val fixInSettings: Boolean = false,
    val title: String? = null,
    val tone: StateTone = StateTone.Neutral,
    val settingsLabel: String? = null,
    /** No internet: the screen keeps what works offline (history) and explains the rest with a banner. */
    val offline: Boolean = false,
    /** What went wrong, when the text was made from it: the screen words it again in the language of the profile ([localized]). */
    val cause: Throwable? = null,
    /** The text is the «outdated data» form of [cause]. */
    val stale: Boolean = false,
    /** The address a TorrServer message names ([namingServer]); words again together with [cause]. */
    val server: String? = null,
    /** The icon of the error state (8.14); null falls back to the generic error icon. */
    val icon: PlasmaIcon? = null,
)

/** 8.14, state-*.html: the state icon follows the cause — the server for a torrent engine, the magnifier for search. */
private fun Throwable.stateIcon(): PlasmaIcon = when (this) {
    is TorrentEngineException, is EmbeddedEngineException -> PlasmaIcon.Server
    is TorrentSearchException -> PlasmaIcon.Find
    is CatalogException -> PlasmaIcon.Catalog
    else -> PlasmaIcon.Error
}

/** One text in both interface languages of the app: Russian unless the profile is English. */
private class Words(language: String) {
    private val english = language.startsWith("en", ignoreCase = true)
    operator fun invoke(ru: String, en: String) = if (english) en else ru
}

internal fun CatalogError.toStaleCatalogMessage(language: String = RU): UserMessage = CatalogException(this).toUserMessage(language).stale(language)

private fun UserMessage.stale(language: String): UserMessage {
    val w = Words(language)
    return copy(text = w("Показаны устаревшие данные. ", "Showing outdated data. ") + text, title = w("Данные каталога устарели", "Catalog data is outdated"), stale = true)
}

/** The same problem in [language]; a message that was not made from an exception stays as it is. */
fun UserMessage.localized(language: String): UserMessage {
    val source = cause ?: return this
    var message = source.toUserMessage(language)
    if (stale) message = message.stale(language)
    return server?.let { message.namingServer(it) } ?: message
}

private const val RU = "ru-RU"

fun Throwable.toUserMessage(language: String = RU): UserMessage = toUserMessageText(language).copy(cause = this, icon = stateIcon())

private fun Throwable.toUserMessageText(language: String): UserMessage {
    val w = Words(language)
    val catalogSettings = w("Настройки каталога", "Catalog settings")
    val searchSettings = w("Настройки поиска", "Search settings")
    val torrServerSettings = w("Настройки TorrServer", "TorrServer settings")
    return when (this) {
        is CatalogException -> when (val e = error) {
            CatalogError.NotConfigured -> UserMessage(w("Каталог не настроен. Укажите ключ нужного источника (TMDB или Кинопоиск) в настройках.", "The catalog is not set up. Enter the key for the relevant source (TMDB or Kinopoisk) in settings."), true, w("Каталог не настроен", "Catalog is not set up"), StateTone.Own, catalogSettings)
            CatalogError.Unauthorized -> UserMessage(w("Источник каталога отклонил ключ. Проверьте ключ TMDB или Кинопоиска в настройках.", "The catalog source rejected the key. Check your TMDB or Kinopoisk key in settings."), true, w("Источник не принял ключ", "The source did not accept the key"), StateTone.Own, catalogSettings)
            is CatalogError.SourceUnauthorized -> {
                val name = if (e.namespace == "kinopoisk") w("Кинопоиск", "Kinopoisk") else "TMDB"
                UserMessage(w("$name отклонил ключ. Проверьте ключ этого источника в настройках.", "$name rejected its key. Check that source's key in settings."), true, w("$name не принял ключ", "$name did not accept the key"), StateTone.Own, catalogSettings)
            }
            CatalogError.Unsupported -> UserMessage(w("Этот каталог не поддерживает данный раздел.", "This catalog does not support this section."))
            CatalogError.NotFound -> UserMessage(w("Не найдено в каталоге.", "Not found in the catalog."))
            is CatalogError.RateLimited -> UserMessage(w("Источник каталога просит подождать. Повторите позже.", "The catalog source asks you to wait. Try again later."), title = w("Каталог перегружен", "Catalog is busy"), tone = StateTone.External)
            is CatalogError.HttpError -> UserMessage(w("Каталог ответил ошибкой ${e.httpCode}.", "The catalog returned error ${e.httpCode}."), title = w("Каталог ответил ошибкой", "Catalog returned an error"), tone = StateTone.External)
            CatalogError.Unreachable -> UserMessage(w("Каталог недоступен. Проверьте подключение к интернету.", "The catalog is unavailable. Check your internet connection."), title = w("Каталог недоступен", "Catalog unavailable"), tone = StateTone.External, offline = true)
            CatalogError.Timeout -> UserMessage(w("Каталог не ответил вовремя. Возможно, сервис перегружен или медленное подключение.", "The catalog did not respond in time. The service may be overloaded or the connection slow."), title = w("Каталог не отвечает", "Catalog not responding"), tone = StateTone.External)
            is CatalogError.InvalidResponse -> UserMessage(w("Каталог вернул непонятный ответ.", "The catalog returned an unreadable response."), title = w("Каталог ответил ошибкой", "Catalog returned an error"), tone = StateTone.External)
        }
        is TorrentSearchException -> when (val e = error) {
            TorrentSearchError.NotConfigured -> UserMessage(w("Укажите адрес этого источника в настройках поиска раздач.", "Enter this source's address in the torrent search settings."), true, w("Не задан адрес поиска", "Search address not set"), StateTone.Own, searchSettings)
            is TorrentSearchError.Unauthorized -> UserMessage(w("Поисковый сервер требует ключ API.", "The search server requires an API key."), true, w("Нужен ключ API", "API key needed"), StateTone.Own, searchSettings)
            is TorrentSearchError.RateLimited -> UserMessage(w("Поисковый сервер просит подождать. Повторите позже.", "The search server asks you to wait. Try again later."), title = w("Поиск раздач перегружен", "Torrent search is busy"), tone = StateTone.External)
            is TorrentSearchError.HttpError -> UserMessage(w("Поисковый сервер ответил ошибкой ${e.httpCode}.", "The search server returned error ${e.httpCode}."), e.httpCode == 404, w("Поиск раздач ответил ошибкой", "Torrent search returned an error"), StateTone.External, searchSettings)
            TorrentSearchError.Unreachable -> UserMessage(w("Поисковый сервер недоступен. Проверьте адрес или подключение к интернету.", "The search server is unavailable. Check the address or your internet connection."), false, w("Поиск раздач не отвечает", "Torrent search not responding"), StateTone.External, searchSettings)
            TorrentSearchError.Timeout -> UserMessage(w("Поисковый сервер не ответил вовремя. Возможно, сервис перегружен или недоступен из вашей сети.", "The search server did not respond in time. The service may be overloaded or unreachable from your network."), false, w("Поиск раздач не отвечает", "Torrent search not responding"), StateTone.External, searchSettings)
            is TorrentSearchError.InvalidResponse -> UserMessage(w("Поисковый сервер вернул неожиданный ответ. Проверьте адрес и тип.", "The search server returned an unexpected response. Check the address and type."), true, w("Поиск раздач ответил ошибкой", "Torrent search returned an error"), StateTone.External, searchSettings)
        }
        is EmbeddedEngineException -> when (error) {
            TorrentEngineError.Timeout -> UserMessage(w("Встроенный движок не ответил вовремя. Попробуйте ещё раз.", "The built-in engine did not respond in time. Try again."), title = w("Встроенный движок не отвечает", "Built-in engine not responding"), tone = StateTone.Own)
            TorrentEngineError.Rejected -> UserMessage(w("Встроенный движок отклонил раздачу или файл .torrent недоступен.", "The built-in engine rejected the torrent, or the .torrent file is unavailable."), title = w("Раздачу не удалось открыть", "Could not open the torrent"))
            TorrentEngineError.SessionClosed -> UserMessage(w("Откройте раздачу снова.", "Open the torrent again."), title = w("Раздача закрыта", "Torrent closed"))
            TorrentEngineError.MetadataTimeout, TorrentEngineError.UnsupportedLocator, is TorrentEngineError.FileNotFound ->
                torrentFileMessage(error, w)
            else -> UserMessage(w("Попробуйте открыть раздачу снова.", "Try opening the torrent again."), title = w("Ошибка встроенного движка", "Built-in engine error"), tone = StateTone.Own)
        }
        is TorrentEngineException -> when (val e = error) {
            TorrentEngineError.Unreachable -> UserMessage(w("TorrServer недоступен. Проверьте, что сервер включён и телевизор в той же сети.", "TorrServer is unavailable. Check that the server is on and the TV is on the same network."), false, w("TorrServer не отвечает", "TorrServer not responding"), StateTone.Own, torrServerSettings)
            TorrentEngineError.Timeout -> UserMessage(w("TorrServer не ответил вовремя. Проверьте, что сервер включён и телевизор в той же сети.", "TorrServer did not respond in time. Check that the server is on and the TV is on the same network."), false, w("TorrServer не отвечает", "TorrServer not responding"), StateTone.Own, torrServerSettings)
            is TorrentEngineError.Unauthorized -> UserMessage(w("TorrServer требует вход. Укажите логин и пароль.", "TorrServer requires a login. Enter the username and password."), true, w("TorrServer требует вход", "TorrServer requires a login"), StateTone.Own, torrServerSettings)
            is TorrentEngineError.HttpError -> UserMessage(w("TorrServer ответил ошибкой ${e.httpCode}.", "TorrServer returned error ${e.httpCode}."), title = w("TorrServer ответил ошибкой", "TorrServer returned an error"), tone = StateTone.Own)
            is TorrentEngineError.InvalidResponse -> UserMessage(w("По этому адресу не TorrServer.", "There is no TorrServer at this address."), true, w("Это не TorrServer", "Not a TorrServer"), StateTone.Own, torrServerSettings)
            TorrentEngineError.Rejected -> UserMessage(w("TorrServer её не принял или файл .torrent недоступен (проверьте ключ API поискового сервера).", "TorrServer did not accept it, or the .torrent file is unavailable (check the search server's API key)."), false, w("Раздачу не удалось открыть", "Could not open the torrent"), StateTone.Neutral, searchSettings)
            TorrentEngineError.UnsupportedLocator, TorrentEngineError.MetadataTimeout, is TorrentEngineError.FileNotFound ->
                torrentFileMessage(e, w)
            is TorrentEngineError.UnsupportedVersion -> UserMessage(w("Версия TorrServer не поддерживается: нужен MatriX.", "TorrServer version is not supported: MatriX is required."), true, w("Версия TorrServer не подходит", "TorrServer version not supported"), StateTone.Own, torrServerSettings)
            TorrentEngineError.SessionClosed -> UserMessage(w("Раздача закрыта на сервере. Откройте её снова.", "The torrent was closed on the server. Open it again."), title = w("Раздача закрыта", "Torrent closed"))
        }
        else -> UserMessage(w("Неизвестная ошибка.", "Unknown error."))
    }
}

private fun torrentFileMessage(error: TorrentEngineError, w: Words): UserMessage = when (error) {
    TorrentEngineError.UnsupportedLocator -> UserMessage(w("У раздачи нет magnet-ссылки. Выберите другую.", "The torrent has no magnet link. Choose another one."), title = w("Раздачу не удалось открыть", "Could not open the torrent"))
    TorrentEngineError.MetadataTimeout -> UserMessage(w("Сведения о файлах не пришли: возможно, у раздачи нет пиров. Выберите другую.", "File details did not arrive: the torrent may have no peers. Choose another one."), title = w("Раздача не отвечает", "Torrent not responding"))
    is TorrentEngineError.FileNotFound -> UserMessage(w("Файл не найден в раздаче.", "File not found in the torrent."), title = w("Файл не найден", "File not found"))
    else -> error("Unexpected torrent file error: $error")
}

/**
 * 8.14: an unreachable TorrServer is named by its address, "203.0.113.20:8090 недоступен".
 * Only host and port: never the user info, path or query of [serverUrl].
 * No address at all (A59-P4 2): the server reads as not set, not as unreachable.
 */
fun UserMessage.namingServer(serverUrl: String?): UserMessage {
    if (!TORRSERVER_LABELS.any { settingsLabel == it } || TORRSERVER_NOT_ANSWERING.none { text.startsWith(it) }) return this
    val address = serverUrl?.trim() ?: return this
    if (address.isEmpty()) return unsetServer(serverUrl)
    val uri = runCatching { java.net.URI(if ("://" in address) address else "http://$address") }.getOrNull() ?: return this
    val host = uri.host ?: return this
    return copy(text = text.replaceFirst("TorrServer", if (uri.port > 0) "$host:${uri.port}" else host), server = serverUrl)
}

/** The address is empty: the message says the server is not set, in the language of its text; [serverUrl] travels on for [localized]. */
private fun UserMessage.unsetServer(serverUrl: String?): UserMessage {
    val russian = text.startsWith("TorrServer не")
    return copy(
        text = if (russian) "TorrServer не указан. Укажите адрес сервера в настройках." else "TorrServer is not set. Enter the server address in settings.",
        title = if (russian) "TorrServer не указан" else "TorrServer not set",
        server = serverUrl,
    )
}

private val TORRSERVER_LABELS = listOf("Настройки TorrServer", "TorrServer settings")
private val TORRSERVER_NOT_ANSWERING = listOf("TorrServer не", "TorrServer is unavailable", "TorrServer did not")
