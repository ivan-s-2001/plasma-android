# A44 — перенос JacRed и Jackett в `providers/torrent-search`, ядро поиска `:core:torrent-search`

Исполнитель: codex, `gpt-6.1-sol`, effort `high`. Причина: перенос с разделением общего клиента на протокол и диалект; тонкие места — сохранение отмены HTTP через координатор и одинаковой выдачи JacRed/Jackett.
Общие условия: `docs/agents/tasks/W1-common.md`. Эмулятор: разрешён, порт `5568`.
Зависит от: [A43-impl](A43-impl.md) (влит в `main`). Основание: [ADR 006](../../04-architecture.md#провайдеры), [план поиска](../../32-search-plan.md).

## 1. Цель
Разнести `:data:torrent-search` так: логика ядра (координатор серверов, кеш выдачи, загрузка `.torrent`, очистка magnet, память адаптеров) — в `:core:torrent-search`; протокол Jackett JSON API — в `:providers:torrent-search:jackett`; диалект JacRed — в `:providers:torrent-search:jacred`. Тогда тип сервера добавляется модулем и одной фабрикой в `AppContainer`. Поведение поиска не меняется.

## 2. Границы
Можно менять:
- `settings.gradle.kts`, `app-tv/build.gradle.kts` (только строки `project(...)`);
- создать `core/torrent-search/**`, `providers/torrent-search/jackett/**`, `providers/torrent-search/jacred/**`;
- удалить `data/torrent-search/**` (через `git mv`, остаток — `git rm`);
- удалить `core/model/src/main/kotlin/app/plasmatv/core/model/source/TorrentSearch.kt` (не используется: `grep -rn 'TorrentSearch<\|TorrentSearch(' --include='*.kt' .`);
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`;
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SearchServersSection.kt` — только три выражения `type == SearchServerType.JACKETT` (≈ строки 248, 258, 272);
- документы, только строки с путями модуля: `AGENTS.md` (карта модулей, live-команда JacRed), `README.md` (live-команда JacRed), `docs/03-stack.md` (строки 48–50, столбец модуля), `docs/04-architecture.md` (таблица «Модули»), `docs/06-torrents.md` (строка про `data:torrent-search` и путь fixtures).

Нельзя: `core/catalog/**`, `providers/catalog/**`, `engine/**`, `ui/design/**`, `core/sync/**`, `providers/sync/**`, прочие экраны и ViewModel, `BuiltinSearchServers`, `SearchServerType`, `SearchCoordinator` и модели `core/model/.../source/` кроме удаления `TorrentSearch.kt`, хранение настроек (`SearchServerSettings.kt`, `SearchServerStorage.kt`, `SettingsRepository.kt`), новые зависимости в `gradle/libs.versions.toml`, остальные документы, статусы в `docs/10-roadmap.md`.

## 3. Входы
Текущие файлы `data/torrent-search/src/main/kotlin/app/plasmatv/data/torrentsearch/`:

| Файл | Роль | Куда |
| --- | --- | --- |
| `DefaultSearchCoordinator.kt` (`SearchEndpoint`, `SearchRuntimeStore`, `DefaultSearchCoordinator`) | перебор серверов, кеш, статусы | `:core:torrent-search` |
| `HttpTorrentFileFetcher.kt` | загрузка `.torrent` по `SecretUrl` | `:core:torrent-search` |
| `MagnetTrackers.kt` (`stripTrackerCredentials`, сейчас `internal`) | очистка учётных данных трекеров | `:core:torrent-search`, станет `public` |
| `SearchEndpointConfig.kt` (`AggregatorKind`, `SearchEndpointConfig`) | конфигурация endpoint | `SearchEndpointConfig` без `kind` — `:core:torrent-search`; `AggregatorKind` удаляется |
| `JackettJsonSearchProvider.kt` (+ `HttpUrl.resolveApi`) | HTTP, ошибки, проверка | `:providers:torrent-search:jackett` |
| `JackettDto.kt`, `JackettResultNormalizer.kt` | формат и нормализация | `:providers:torrent-search:jackett` |

Тесты `data/torrent-search/src/test/kotlin/...`: `SearchCoordinatorTest`, `HttpTorrentFileFetcherTest`, `MagnetTrackersTest` → ядро; `JackettJsonSearchProviderTest`, `JackettResultNormalizerTest`, `Fixtures.kt`, `resources/fixtures/**` → `jackett`; `LiveJacredSmokeTest` → `jacred`.
`AppContainer`: `searchProvider(...)`, `probeSearchServer(...)`, `PreparedProvider`, `coordinatorProviders`, `searchCoordinator`, `coordinatorEndpoints()`, `torrentEngine(s)` (`HttpTorrentFileFetcher`).

Пакеты: ядро `app.plasmatv.core.torrentsearch`; `app.plasmatv.providers.torrentsearch.jackett`; `app.plasmatv.providers.torrentsearch.jacred`.

Сохраняются без изменения сигнатур: `SearchEndpoint(server, provider, probe)`, `SearchRuntimeStore`, `DefaultSearchCoordinator(endpoints, runtime, online, wallTimeMs, elapsedTimeMs)`, `HttpTorrentFileFetcher(client, ioDispatcher)`, `stripTrackerCredentials(magnet): String`, все типы `core/model/.../source/` кроме удаляемого `TorrentSearch`.

Вводится в `core/torrent-search/src/main/kotlin/app/plasmatv/core/torrentsearch/SearchServerAdapters.kt`:

```kotlin
package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.core.model.source.TorrentSearchProvider
import okhttp3.HttpUrl

/** Endpoint settings of one search server. [apiKey] is a secret and excluded from [toString]. */
class SearchEndpointConfig(
    val id: ProviderId,
    /** Base URL, e.g. `https://jac-red.ru/`. Path prefixes are kept. */
    val baseUrl: HttpUrl,
    val apiKey: String? = null,
) {
    override fun toString(): String =
        "SearchEndpointConfig(id=$id, baseUrl=${baseUrl.redact()}, apiKey=${if (apiKey.isNullOrEmpty()) "none" else "<redacted>"})"
}

/** One configured server: search plus a check for settings and the server panel. */
interface SearchServerAdapter : TorrentSearchProvider {
    /** Network, HTTP and format failures are [SearchProbeResult] values; only NotConfigured and cancellation throw. */
    suspend fun probe(): SearchProbeResult
}

/** Implementation of one server type, registered by the host. [create] performs no I/O. */
interface SearchServerAdapterFactory {
    val type: SearchServerType
    /** Whether this server type uses an API key; settings show the key field only when true. */
    val acceptsApiKey: Boolean
    fun create(config: SearchEndpointConfig): SearchServerAdapter
}

/** Host registry of server types. Prepares and reuses adapters for [DefaultSearchCoordinator]. Thread-safe. */
class SearchServerAdapters(factories: List<SearchServerAdapterFactory>) {
    /** False for a type without a factory. */
    fun acceptsApiKey(type: SearchServerType): Boolean

    /**
     * New adapter for [server] with `ProviderId(server.id.value)`; blank [apiKey] means none.
     * TorrentSearchException(NotConfigured) when the base URL is not http(s) or the type has no factory.
     */
    fun open(server: SearchServer, apiKey: String?): SearchServerAdapter

    /**
     * Endpoints in [servers] order: `SearchEndpoint(server, adapter, adapter::probe)`. An adapter is reused
     * while the server keeps its type, base URL and key; adapters of servers absent from [servers] are dropped.
     * A missing entry in [apiKeys] means no key. Throws like [open] for a bad URL, as before the move.
     */
    fun endpoints(servers: List<SearchServer>, apiKeys: Map<SearchServerId, String>): List<SearchEndpoint>
}
```

Конструктор `SearchServerAdapters` требует уникальный `type` у фабрик (`require`).

Вводится в `providers/torrent-search/jackett/src/main/kotlin/app/plasmatv/providers/torrentsearch/jackett/JackettDialect.kt`:

```kotlin
package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.model.source.TorrentSearchQuery
import okhttp3.HttpUrl

/** What differs between servers that speak the Jackett JSON API (`api/v2.0/indexers/all/results`). */
interface JackettDialect {
    /** Adds server-specific search parameters after `apikey` and `Query`. */
    fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery)

    /** Leechers from the reported `Peers` and `Seeders`; null when unknown. Negative values are dropped by the caller. */
    fun leechers(peers: Int?, seeders: Int?): Int?

    /** Probe also asks `api/v2.0/server/config` for the version and counts `Indexers`. */
    val reportsServerDetails: Boolean
}

/** Plain Jackett: per-indexer results, `Peers` = seeders + leechers. */
object StandardJackettDialect : JackettDialect {
    override fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery) = Unit
    override fun leechers(peers: Int?, seeders: Int?): Int? = if (peers != null && seeders != null) peers - seeders else null
    override val reportsServerDetails: Boolean get() = true
}
```

Изменения `jackett` (остальной код переносится как есть):

```kotlin
class JackettJsonSearchProvider(
    private val config: SearchEndpointConfig,          // app.plasmatv.core.torrentsearch
    private val client: OkHttpClient,
    private val dialect: JackettDialect,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Instant = Instant::now,
) : SearchServerAdapter
// searchUrl: ветку `if (config.kind == AggregatorKind.JACRED) { … }` заменить на `dialect.addSearchParameters(url, query)`
// probe: `config.kind == AggregatorKind.JACKETT` → `dialect.reportsServerDetails`

internal class JackettResultNormalizer(providerId: ProviderId, dialect: JackettDialect)
// leechers = dialect.leechers(r.peers, seeders)?.takeIf { it >= 0 }

class JackettSearchAdapters(private val client: OkHttpClient, private val ioDispatcher: CoroutineDispatcher) : SearchServerAdapterFactory {
    override val type = SearchServerType.JACKETT
    override val acceptsApiKey = true
    override fun create(config: SearchEndpointConfig): SearchServerAdapter =
        JackettJsonSearchProvider(config, client, StandardJackettDialect, ioDispatcher)
}
```

Вводится в `providers/torrent-search/jacred/src/main/kotlin/app/plasmatv/providers/torrentsearch/jacred/`:

```kotlin
package app.plasmatv.providers.torrentsearch.jacred

/**
 * JacRed: Jackett JSON API with title fields; merges identical hashes; `Peers` = leechers.
 * Observed on JacRed 3.19.0-oss: title + title_original widen matching, is_serial=1 movies, 2 series; year does not filter.
 */
internal object JacredDialect : JackettDialect {
    override fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery) {
        url.addQueryParameter("title", query.title)
        query.originalTitle?.takeIf { it.isNotBlank() }?.let { url.addQueryParameter("title_original", it) }
        query.year?.let { url.addQueryParameter("year", it.toString()) }
        when (query.kind) {
            TorrentSearchQuery.Kind.MOVIE -> url.addQueryParameter("is_serial", "1")
            TorrentSearchQuery.Kind.SERIES -> url.addQueryParameter("is_serial", "2")
            null -> Unit
        }
    }
    override fun leechers(peers: Int?, seeders: Int?): Int? = peers
    override val reportsServerDetails: Boolean get() = false
}

class JacredSearchAdapters(private val client: OkHttpClient, private val ioDispatcher: CoroutineDispatcher) : SearchServerAdapterFactory {
    override val type = SearchServerType.JACRED
    override val acceptsApiKey = false
    override fun create(config: SearchEndpointConfig): SearchServerAdapter =
        JackettJsonSearchProvider(config, client, JacredDialect, ioDispatcher)
}
```

Целевой `AppContainer`:

```kotlin
private val searchServers = SearchServerAdapters(listOf(
    JacredSearchAdapters(httpClient, ioDispatcher),
    JackettSearchAdapters(httpClient, ioDispatcher),
))
internal suspend fun probeSearchServer(server: SearchServer, apiKey: String) = searchServers.open(server, apiKey).probe()
fun searchServerAcceptsApiKey(type: SearchServerType) = searchServers.acceptsApiKey(type)
// searchCoordinator: endpoints = {
//     val servers = settings.current().searchServers.servers
//     searchServers.endpoints(servers, settings.searchServerApiKeys(servers.filterNot { it.isBuiltin }.map { it.id }))
// }
```

## 4. Алгоритм
Каждый шаг — отдельный коммит; после каждого `./gradlew test :app-tv:assembleDebug` зелёный.
1. **`:core:torrent-search`.** `core/torrent-search/build.gradle.kts`: плагин `libs.plugins.kotlin.jvm`, Java/JVM 17, `api(project(":core:model"))`, `api(project(":core:network"))`, `testImplementation(libs.junit)`, `testImplementation(libs.kotlinx.coroutines.test)`, `testImplementation(libs.okhttp.mockwebserver)`. `include(":core:torrent-search")` рядом с `:core:sync`. `git mv` `DefaultSearchCoordinator.kt`, `HttpTorrentFileFetcher.kt`, `MagnetTrackers.kt` (сделать `stripTrackerCredentials` `public`) и их тесты, сменить `package`. `:data:torrent-search` получает `api(project(":core:torrent-search"))` вместо `core:model`/`core:network`. `SearchCoordinatorTest`: поле `release` построить прямо через `SourceCandidate(...)` (без нормализатора); тест `cancelling collection aborts started OkHttp calls…` вынести в `data/torrent-search` как `CoordinatorCancellationTest` (без изменения проверок). `app-tv`: `implementation(project(":core:torrent-search"))`, импорты `AppContainer`. Коммит `refactor(search): ядро поиска в :core:torrent-search`.
2. **Адаптеры и диалекты на месте.** В ядро — `SearchServerAdapters.kt` по п. 3 (с `SearchEndpointConfig` без `kind`) и `SearchServerAdaptersTest`. В `data/torrent-search` (пакет пока прежний): удалить `SearchEndpointConfig.kt` и `AggregatorKind`; добавить `JackettDialect`, `StandardJackettDialect`, `JacredDialect`, `JackettSearchAdapters`, `JacredSearchAdapters` по п. 3; `JackettJsonSearchProvider` и `JackettResultNormalizer` — с `dialect`. Тесты модуля: `AggregatorKind.JACRED` → `JacredDialect`, `AggregatorKind.JACKETT` → `StandardJackettDialect`, конфигурация — `SearchEndpointConfig` ядра. `AppContainer`: удалить `searchProvider`, `PreparedProvider`, `coordinatorProviders`, `coordinatorEndpoints`; `searchServers`, `probeSearchServer`, `endpoints`, `searchServerAcceptsApiKey` — по п. 3. `SearchServersSection.kt`: три `type == SearchServerType.JACKETT` → `container.searchServerAcceptsApiKey(type)`. Коммит `refactor(search): диалекты Jackett API и SearchServerAdapters`.
3. **Перенос в провайдеры.** `providers/torrent-search/jackett`: `git mv` `JackettJsonSearchProvider.kt`, `JackettDto.kt`, `JackettResultNormalizer.kt`, `JackettDialect`/`StandardJackettDialect`, `JackettSearchAdapters`, тесты `JackettJsonSearchProviderTest`, `JackettResultNormalizerTest`, `CoordinatorCancellationTest`, `Fixtures.kt`, `resources/fixtures/**`; `build.gradle.kts` как у `data/torrent-search` (плагины `kotlin.jvm` и `kotlin.serialization`, `api(project(":core:torrent-search"))`, `implementation(libs.kotlinx.serialization.json)`, тестовые как у ядра). Тесты `jackett`, которым нужен JacRed (`JacredDialect` станет `internal` другого модуля), используют тестовый `object PeersAreLeechers : JackettDialect` (leechers = peers, без параметров, `reportsServerDetails = false`); два JacRed-теста `jacred request carries title fields and is_serial, keeps path prefix` и `probe accepts an empty list on JacRed without a marker or conf request` переходят в `jacred`. `providers/torrent-search/jacred`: `JacredDialect` (`internal`), `JacredSearchAdapters`, `JacredSearchAdaptersTest` (через `JacredSearchAdapters(...).create(...)` и `MockWebServer.takeRequest()`), `LiveJacredSmokeTest` (через `JacredSearchAdapters`); `build.gradle.kts`: `libs.plugins.kotlin.jvm`, Java/JVM 17, `api(project(":core:torrent-search"))`, `implementation(project(":providers:torrent-search:jackett"))`, тестовые как у ядра. Пакеты — по п. 3. `settings.gradle.kts`: удалить `include(":data:torrent-search")`, добавить оба модуля рядом с `providers:catalog`/`providers:sync`; каталог `data/torrent-search` удалить. `app-tv`: `project(":data:torrent-search")` → `project(":providers:torrent-search:jackett")` и `project(":providers:torrent-search:jacred")`, импорты `AppContainer`. Коммит `refactor(search): JacRed и Jackett в providers/torrent-search`.
4. **Удалить `TorrentSearch`.** Повторить grep из п. 2, удалить `core/model/.../source/TorrentSearch.kt`. Коммит `refactor(search): удалить неиспользуемый TorrentSearch`.
5. **Документы.** Только строки с путями: `AGENTS.md` — строка `:data:torrent-search` → `:core:torrent-search` «Ядро поиска раздач: перебор серверов, кеш, адаптеры», `:providers:torrent-search:jackett` «Провайдер Jackett JSON API», `:providers:torrent-search:jacred` «Провайдер JacRed (диалект Jackett API)»; live-команда `./gradlew :providers:torrent-search:jacred:test --tests '*Live*'`. `README.md` — та же команда. `docs/04-architecture.md` «Модули» — те же строки. `docs/03-stack.md` строки 48–50 — `core:torrent-search`. `docs/06-torrents.md` — модуль `providers:torrent-search:jackett`, путь `providers/torrent-search/jackett/src/test/resources/fixtures/README.md`. `python3 docs/agents/check-links.py AGENTS.md README.md docs/03-stack.md docs/04-architecture.md docs/06-torrents.md` → 0. Коммит `docs: пути модулей после A44`.
6. Эмулятор `tv34` по п. 8; затем `adb -s emulator-5568 emu kill`.

## 5. Граничные случаи
- Пустая выдача ≠ ошибка: пустой `Results` — пустой список; HTML, обрезанный JSON, 4xx/5xx, 429 с `Retry-After`, таймаут, недоступность — прежние типы `TorrentSearchError` (тесты переезжают без изменений).
- Отмена сбора `SearchCoordinator.search` отменяет все начатые OkHttp-вызовы и не открывает новых (`CoordinatorCancellationTest`).
- Неверный адрес сервера: `open`/`endpoints` бросают `TorrentSearchException(NotConfigured)`, как прежний `searchProvider`.
- Смена ключа, адреса или типа своего сервера → новый адаптер; удалённый сервер — адаптер отброшен; встроенные серверы без ключа.
- JacRed: `Peers` = личеры, параметры `title`/`title_original`/`year`/`is_serial`, без запроса версии; Jackett: `Peers − Seeders`, только `apikey` и `Query`, версия и число индексаторов. Выдача на тех же fixtures побайтно совпадает с прежней.
- Проверка сервера из настроек: JacRed — ключ не передаётся (как сейчас, UI отдаёт пустую строку), Jackett — ключ из поля.
- Офлайн и свой локальный сервер — логика координатора не меняется.
- Секреты: `SearchEndpointConfig.toString()` скрывает ключ; сообщения `TorrentSearchException` не содержат URL; ссылка Jackett с ключом — только `SecretUrl`; magnet очищается от passkey (`MagnetTrackersTest`). Провайдеры не логируют.
- Повторный запуск приложения: сохранённые серверы, ключи и `SearchRuntimeState` читаются без миграции (`SearchServerMigrationTest` в `app-tv` зелёный без изменений).

## 6. Запреты
Не менять поведение, тексты и вёрстку UI, кроме трёх выражений в `SearchServersSection.kt`. Не менять `BuiltinSearchServers`, `SearchServerType`, ключи и формат настроек. Ядро (`:core:torrent-search`) не зависит от модулей провайдеров, в том числе в тестах. `jackett` не зависит от `jacred`. Не добавлять зависимостей в version catalog. Не трогать каталог (A43) и `engine/**`.

## 7. Тесты
Переносятся без изменения проверок: `SearchCoordinatorTest`, `HttpTorrentFileFetcherTest`, `MagnetTrackersTest` → `core/torrent-search/src/test/kotlin/app/plasmatv/core/torrentsearch/`; `JackettJsonSearchProviderTest`, `JackettResultNormalizerTest`, `Fixtures.kt`, fixtures → `providers/torrent-search/jackett/src/test/...`; `LiveJacredSmokeTest` → `providers/torrent-search/jacred/src/test/...`.
Новые:
- `core/.../SearchServerAdaptersTest.kt`: `endpoints keep server order and reuse adapters while type url and key are unchanged`; `changed key url or type creates a new adapter`; `removed servers are dropped`; `missing key means none`; `bad url throws NotConfigured`; `unknown type throws NotConfigured`; `acceptsApiKey follows the factory`; `duplicate factory type is rejected`; `config toString hides api key`.
- `providers/torrent-search/jackett/.../CoordinatorCancellationTest.kt` (перенесённый тест отмены).
- `providers/torrent-search/jackett/.../JackettSearchAdaptersTest.kt`: `jackett adapter sends api key and plain query only`; `probe reports Jackett version and indexer count`.
- `providers/torrent-search/jacred/.../JacredSearchAdaptersTest.kt`: `jacred request carries title fields and is_serial, keeps path prefix`; `probe accepts an empty list on JacRed without a marker or conf request`; `jacred peers are leechers`; `jacred does not accept api key`.

## 8. Команды проверки
- `./gradlew :core:torrent-search:test :providers:torrent-search:jackett:test :providers:torrent-search:jacred:test` → BUILD SUCCESSFUL.
- `./gradlew test` → BUILD SUCCESSFUL.
- `./gradlew :app-tv:assembleDebug :app-tv:lintDebug` → BUILD SUCCESSFUL, новых lint-ошибок нет.
- `grep -rn 'app.plasmatv.data.torrentsearch\|app.plasmatv.providers.torrentsearch' app-tv/src/main/kotlin/app/plasmatv/tv/ui` → пусто (exit 1).
- `grep -rln 'app.plasmatv.providers.torrentsearch' app-tv/src/main` → только `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`.
- `grep -rn 'providers.torrentsearch\|providers:torrent-search' core/torrent-search` → пусто.
- `grep -rn 'data:torrent-search\|data/torrent-search\|data\.torrentsearch\|AggregatorKind' --exclude-dir=build --exclude-dir=.git --exclude-dir=node_modules . | grep -v '^./docs/\(research\|checks\|agents\)/\|^./docs/10-roadmap.md'` → пусто.
- `./gradlew :providers:torrent-search:jacred:test --tests '*Live*'` — без `PLASMA_LIVE_JACRED_URL` пропускается; с переменной извне — зелёный.
- Эмулятор `tv34`, порт `5568`, debug-сборка: карточка → «Смотреть»/раздачи: выдача встроенного JacRed или то же состояние ошибки/офлайна, что до переноса; чип «Источник» → панель серверов и «Проверить все»; «Настройки → Серверы поиска»: добавить свой Jackett — поле ключа видно, для JacRed — скрыто; проверка сервера показывает результат. Скриншоты `/tmp/a44-sources.png`, `/tmp/a44-servers-panel.png`, `/tmp/a44-settings-jackett.png`, `/tmp/a44-settings-jacred.png`: `adb -s emulator-5568 exec-out screencap -p > /tmp/a44-<экран>.png`. Сравнить со сборкой до шага 1 (из отдельного `git worktree`, не `git stash`).

## 9. Готово
`:core:torrent-search`, `:providers:torrent-search:jackett`, `:providers:torrent-search:jacred` собраны; `:data:torrent-search` и `TorrentSearch` удалены; все тесты зелёные, включая новые и `SearchServerMigrationTest`; grep-проверки п. 8 пусты; эмулятор: поиск и настройки серверов ведут себя как до переноса; документы обновлены, ссылки целы; аппаратно → A02, не проверено.

## 10. Стоп-условие
`orca orchestration ask` и завершить ход, если: выдача на fixtures после разделения отличается и разницу нельзя объяснить диалектом; тест ядра требует классов провайдера; сохранить поведение UI без изменения `SearchServerSettings`/хранения нельзя; оказалось, что `TorrentSearch` где-то используется; нужна новая зависимость.

## 11. Отчёт
По формату `AGENTS.md`: что сделано; команды п. 8 с кодом выхода и временем; юнит / эмулятор `tv34` (скриншоты); что не проверено (аппаратно → A02; live без переменной); изменённые и перенесённые файлы (`git diff --stat main...HEAD`); хеши коммитов; риски.
