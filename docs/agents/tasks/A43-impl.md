# A43, часть 2 — перенос TMDB в `providers/catalog/tmdb`, ядро каталога `:core:catalog`

Исполнитель: codex, `gpt-6.1-sol`, effort `high`. Причина: механический перенос модуля плюс один новый класс ядра с конкурентной памятью экземпляров; тонкое место — порядок блокировок с `AppContainer` и сброс при смене профиля.
Общие условия: `docs/agents/tasks/W1-common.md`. Эмулятор: разрешён, порт `5566`.
Основание: [ADR 006](../../04-architecture.md#провайдеры), [решение владельца 2026-11-29](../../11-decisions.md#провайдеры-каталога-и-поиска-владелец-2026-11-29).

## 1. Цель
Перенести адаптер TMDB из `:data:tmdb` в `:providers:catalog:tmdb`, а сессионный кеш и память экземпляров каталога из `app-tv` в новый модуль ядра `:core:catalog`. Тогда новый каталог (OMDb, TVDB) добавляется модулем и одной регистрацией в `AppContainer`. Поведение приложения не меняется.

## 2. Границы
Можно менять:
- `settings.gradle.kts`, `app-tv/build.gradle.kts` (только строки `project(...)`);
- создать `core/catalog/**`, `providers/catalog/tmdb/**`;
- удалить `data/tmdb/**` (через `git mv` в новый модуль, остаток — `git rm`);
- `core/model/src/main/kotlin/app/plasmatv/core/model/media/CatalogProvider.kt`, `core/model/src/main/kotlin/app/plasmatv/core/model/media/Catalog.kt`;
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`;
- удалить `app-tv/src/main/kotlin/app/plasmatv/tv/data/catalog/CachingCatalogProvider.kt` и `app-tv/src/test/kotlin/app/plasmatv/tv/data/catalog/CachingCatalogProviderTest.kt` (переезжают);
- документы, только строки с путями модуля: `AGENTS.md` (карта модулей, live-команда TMDB), `README.md` (live-команда TMDB), `docs/04-architecture.md` (таблица «Модули»), `docs/29-recommendations.md` (строки с `data:tmdb`).

Нельзя: `data/torrent-search/**`, `engine/**`, `ui/design/**`, `core/sync/**`, `providers/sync/**`, экраны и ViewModel `app-tv/src/main/kotlin/app/plasmatv/tv/ui/**`, поиск раздач (это A44), поджанры (A07), прокси TMDB (A46), новые зависимости в `gradle/libs.versions.toml`, остальные документы, статусы в `docs/10-roadmap.md`.

## 3. Входы
Текущие файлы:
- `data/tmdb/build.gradle.kts`; `data/tmdb/src/main/kotlin/app/plasmatv/data/tmdb/TmdbCatalogProvider.kt` (`TmdbConfig`, `TmdbCatalogProvider : CatalogProvider, RelatedTitlesSource, CollectionSource`), `TmdbDto.kt`; тесты `TmdbCatalogProviderTest.kt`, `TmdbRelatedTest.kt`, `LiveTmdbSmokeTest.kt`; ресурсы `data/tmdb/src/test/resources/fixtures/tmdb/**`.
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/catalog/CachingCatalogProvider.kt` и его тест.
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`: `catalogs` (≈ строка 180), `catalog(s)`, `relatedSource()`, `collectionSource()`, `cancelProfileWork()`, `tmdb(s)` (≈ 256), поля `tmdbKey`, `tmdbProvider`, `tmdbRaw`.
- Образец модулей: `core/sync/build.gradle.kts`, `providers/sync/google-drive/build.gradle.kts`.

Пакеты: `app.plasmatv.data.tmdb` → `app.plasmatv.providers.catalog.tmdb`; `app.plasmatv.tv.data.catalog.CachingCatalogProvider` → `app.plasmatv.core.catalog.CachingCatalogProvider`.

Сохраняются без изменения сигнатур: `TmdbConfig`, конструктор `TmdbCatalogProvider(config, client, ioDispatcher, clock)`, `CachingCatalogProvider(delegate, scope, …)`, `Catalog`, `AdapterRegistry`, `AdapterInfo`, `AdapterRegistration`, `RelatedTitlesSource`, `CollectionSource`, `MediaId.TMDB`.

Вводится в `core/model/.../media/CatalogProvider.kt`:

```kotlin
/** Optional operations of a catalog adapter. [CatalogProvider.details] and [CatalogProvider.search] are always supported. */
enum class CatalogCapability { DISCOVER, GENRES, EPISODES }

interface CatalogProvider {
    /** Declared, not probed; cheap, no network. Operations outside the set may throw [CatalogError.Unsupported]. */
    val capabilities: Set<CatalogCapability> get() = emptySet()
    // остальные члены без изменений
}
```

В `core/model/.../media/Catalog.kt` добавить член:

```kotlin
    /** Capabilities of the selected adapter; throws [CatalogException] like the other operations. */
    fun capabilities(): Set<CatalogCapability> = active().capabilities
```

Вводится в `core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CatalogAdapters.kt`:

```kotlin
package app.plasmatv.core.catalog

import app.plasmatv.core.model.media.Catalog
import app.plasmatv.core.model.media.CatalogProvider
import app.plasmatv.core.model.provider.AdapterInfo
import kotlinx.coroutines.CoroutineScope

/**
 * One catalog source registered by the host (built-in now, plugin later). [info].id equals the
 * [app.plasmatv.core.model.media.MediaId.namespace] of every item the adapter returns.
 */
class CatalogRegistration<Config>(
    val info: AdapterInfo,
    /**
     * Value of the inputs this adapter reads from Config (credential, language, base URL). Equal keys
     * share one instance and its session cache. May contain secrets: never logged or printed.
     */
    val configKey: (Config) -> Any,
    /** Cheap, no network. Throws CatalogException(NotConfigured) when Config lacks a required input. */
    val create: (Config) -> CatalogProvider,
)

/**
 * Host-side catalog instances: per registration one live adapter for the current configKey,
 * wrapped in [CachingCatalogProvider]. Thread-safe; no lambda is called while the internal lock is held.
 */
class CatalogAdapters<Config>(
    registrations: List<CatalogRegistration<Config>>,
    /** Scope of shared cache loads for a new instance; read once per created instance. */
    private val cacheScope: () -> CoroutineScope,
    /** Runs on every open, also for a cached instance; may throw (e.g. CancellationException on a stale profile). */
    private val checkConfig: (Config) -> Unit = {},
) {
    val options: List<AdapterInfo>

    /** Registration for [id], or the first one for null/unknown. */
    fun selected(id: String?): AdapterInfo

    /** Cached adapter of [id] for [config]; null for an unknown [id]. Exceptions of checkConfig/create propagate. */
    fun open(id: String, config: Config): CatalogProvider?

    /** Undecorated adapter behind [open] (same instance), for consumers with their own cache. */
    fun raw(id: String, config: Config): CatalogProvider?

    /** Catalog API bound to [config]; adapters are opened through [open]. */
    fun catalog(config: Config, activeId: String?): Catalog<Config>

    /** Drops every instance and cache (profile switch). An open racing with reset does not keep its instance. */
    fun reset()
}
```

Семантика `open`/`raw` (обязательна):
1. Неизвестный `id` → `null`. Иначе `checkConfig(config)`, затем `key = configKey(config)`.
2. Под внутренней блокировкой: если хранимый экземпляр этой регистрации имеет `key == key` (по `equals`) — вернуть его; иначе запомнить текущее поколение и снять блокировку.
3. Вне блокировки: `raw = create(config)`; исключение пробрасывается, ничего не сохраняется. `cached = CachingCatalogProvider(raw, cacheScope())`.
4. Под блокировкой: если поколение изменилось (был `reset()`), вернуть созданный экземпляр, не сохраняя. Если другой поток уже сохранил экземпляр с тем же `key`, вернуть его. Иначе сохранить новый, заменив прежний экземпляр этой регистрации.
5. `catalog(config, activeId)` = `Catalog(AdapterRegistry(registrations.map { r -> AdapterRegistration(r.info) { c -> checkNotNull(open(r.info.id, c)) } }), config, activeId)`; реестр строится один раз в конструкторе.

Целевая регистрация в `AppContainer` (единственное место, знающее TMDB):

```kotlin
private val catalogs = CatalogAdapters(
    listOf(CatalogRegistration<AppSettings>(AdapterInfo(MediaId.TMDB, "TMDB"),
        configKey = { s -> tmdbCredentials.effective(s.tmdbKey) to s.language },
        create = { s ->
            val credential = tmdbCredentials.effective(s.tmdbKey)
            if (credential.isBlank()) throw CatalogException(CatalogError.NotConfigured)
            TmdbCatalogProvider(TmdbConfig(credential, language = s.language), httpClient, ioDispatcher)
        })),
    cacheScope = { if (currentProfile.id.value != null) profileWork().scope else appScope },
    checkConfig = { s -> if (s.profileId != null && s.profileId != currentProfile.id.value) throw CancellationException("Profile changed") },
)
```

## 4. Алгоритм
Каждый шаг — отдельный коммит; после каждого `./gradlew test :app-tv:assembleDebug` зелёный.
1. **`:core:catalog`.** Создать `core/catalog/build.gradle.kts`: плагин `libs.plugins.kotlin.jvm`, Java/JVM 17 как в `core/sync`, `api(project(":core:model"))`, `testImplementation(libs.junit)`, `testImplementation(libs.kotlinx.coroutines.test)`. `include(":core:catalog")` рядом с `:core:sync`. `git mv` `CachingCatalogProvider.kt` → `core/catalog/src/main/kotlin/app/plasmatv/core/catalog/`, тест → `core/catalog/src/test/kotlin/app/plasmatv/core/catalog/`; сменить `package`. `app-tv`: `implementation(project(":core:catalog"))`, импорт в `AppContainer`. Коммит `refactor(catalog): CachingCatalogProvider в :core:catalog`.
2. **Возможности.** `CatalogCapability` и `capabilities` в `CatalogProvider`, `Catalog.capabilities()`, в `CachingCatalogProvider` — `override val capabilities get() = delegate.capabilities`. В `TmdbCatalogProvider` (пока в `data/tmdb`) — `override val capabilities = setOf(DISCOVER, GENRES, EPISODES)`. Тесты п. 7. Коммит `feat(catalog): возможности адаптера каталога`.
3. **Перенос TMDB.** `git mv data/tmdb providers/catalog/tmdb`; в `build.gradle.kts` заменить комментарий на `// TMDB API v3 catalog provider. Pure JVM.`, зависимости не менять. Сменить `package` во всех `main`/`test` файлах на `app.plasmatv.providers.catalog.tmdb`. `settings.gradle.kts`: удалить `include(":data:tmdb")`, добавить `include(":providers:catalog:tmdb")` рядом с `providers:sync`. `app-tv`: `project(":data:tmdb")` → `project(":providers:catalog:tmdb")`, импорты в `AppContainer`. Проверить: каталога `data/tmdb` нет. Коммит `refactor(catalog): TMDB в providers/catalog/tmdb`.
4. **`CatalogAdapters`.** Добавить `CatalogAdapters.kt` по п. 3 и тест. В `AppContainer`: заменить `catalogs` на регистрацию из п. 3; `catalogOptions = catalogs.options`; `selectedCatalog(s) = catalogs.selected(s.catalogAdapter)`; `catalog(s) = catalogs.catalog(s, s.catalogAdapter)`; `relatedSource()` и `collectionSource()` — `val s = settings.current(); catalogs.raw(selectedCatalog(s).id, s) as? RelatedTitlesSource ?: throw CatalogException(CatalogError.Unsupported)` (для коллекций — `CollectionSource`); `cancelProfileWork()` — вместо трёх обнулений `catalogs.reset()`; удалить `tmdb(s)`, `tmdbKey`, `tmdbProvider`, `tmdbRaw`. `catalogConfiguration(s)` не менять. Коммит `refactor(catalog): CatalogAdapters вместо памяти TMDB в AppContainer`.
5. **Документы.** Только строки с путями: `AGENTS.md` — строка `:data:tmdb` карты модулей → две строки `:core:catalog` «Ядро каталога: экземпляры адаптеров и кеш» и `:providers:catalog:tmdb` «Провайдер каталога TMDB»; live-команда `./gradlew :providers:catalog:tmdb:test --tests '*Live*'`. `README.md` — та же команда. `docs/04-architecture.md`, таблица «Модули» — те же две строки вместо `:data:tmdb`. `docs/29-recommendations.md` — `data:tmdb` → `providers:catalog:tmdb`. `python3 docs/agents/check-links.py AGENTS.md README.md docs/04-architecture.md docs/29-recommendations.md` → 0. Коммит `docs: пути модулей после A43`.
6. Эмулятор `tv34` по п. 8; затем `adb -s emulator-5566 emu kill`.

## 5. Граничные случаи
- Ключа нет (ни личного, ни встроенного): `catalog(s)` бросает `CatalogException(NotConfigured)` при первой операции, экземпляр не сохраняется, следующий вызов снова пробует `create`; UI показывает ту же ошибку, что до переноса.
- Смена личного ключа или языка: новый `configKey` → новый экземпляр с пустым кешем; старый отбрасывается.
- Смена профиля: `cancelProfileWork()` вызывает `reset()`; `open`, начатый до сброса, не сохраняет экземпляр со старым `cacheScope`; устаревший снимок настроек даёт `CancellationException` из `checkConfig`.
- Блокировки: `CatalogAdapters` не вызывает `cacheScope`/`create`/`checkConfig`/`configKey` под своей блокировкой, поэтому `profileWork()` (`@Synchronized` на `AppContainer`) не создаёт взаимной блокировки с `reset()` из `cancelProfileWork()`.
- Неизвестный namespace карточки (`MediaId("x", …)`) → `CatalogException(NotFound)`, как сейчас.
- Отмена: уход экрана отменяет ожидание, общая загрузка в `cacheScope` продолжается; ошибки и отмена не кешируются (тесты `CachingCatalogProviderTest` переезжают без изменений).
- Секреты: `configKey` содержит ключ — не логировать, не включать в `toString`/сообщения; `TmdbConfig.toString()` остаётся с `<redacted>`.
- Рекомендации: `raw` возвращает тот же экземпляр, что лежит под кешем, — как прежний `tmdbRaw`.

## 6. Запреты
Не менять поведение и тексты UI. Не трогать поиск раздач, `AdapterRegistry`, `MediaId`, ключи настроек. Не добавлять поджанры и прокси. Не делать `TmdbCatalogProvider` зависимым от `:core:catalog`. Не добавлять зависимостей в version catalog. `Color(0x…)`/`.dp` вне `:ui:design` не появляются (UI не меняется).

## 7. Тесты
Переносятся без изменения логики: `CachingCatalogProviderTest` → `core/catalog/src/test/kotlin/app/plasmatv/core/catalog/`; `TmdbCatalogProviderTest`, `TmdbRelatedTest`, `LiveTmdbSmokeTest` и `fixtures/tmdb/**` → `providers/catalog/tmdb/src/test/...` в пакете `app.plasmatv.providers.catalog.tmdb`. `app-tv/.../CatalogRoutingTest.kt` остаётся.
Новые:
- `CachingCatalogProviderTest`: `capabilities are forwarded from the delegate`.
- `TmdbCatalogProviderTest`: `declares discover genres and episodes`.
- `core/catalog/src/test/kotlin/app/plasmatv/core/catalog/CatalogAdaptersTest.kt`:
  `same config key reuses one instance`; `changed config key creates a new instance with an empty cache`; `create failure propagates and is not stored`; `checkConfig runs on every open including cached`; `reset drops instances`; `reset during create does not keep the stale instance` (create вызывает `reset()` внутри); `unknown id returns null`; `raw returns the undecorated instance behind open`; `catalog routes details by namespace and discovery to the selected adapter` (две регистрации); `capabilities of the selected adapter`.

## 8. Команды проверки
- `./gradlew :core:catalog:test :providers:catalog:tmdb:test` → BUILD SUCCESSFUL.
- `./gradlew test` → BUILD SUCCESSFUL.
- `./gradlew :app-tv:assembleDebug :app-tv:lintDebug` → BUILD SUCCESSFUL, новых lint-ошибок нет.
- `grep -rn 'app.plasmatv.data.tmdb\|app.plasmatv.providers.catalog' app-tv/src/main/kotlin/app/plasmatv/tv/ui` → пусто (exit 1).
- `grep -rln 'app.plasmatv.providers.catalog' app-tv/src/main` → только `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`.
- `grep -rn 'data:tmdb\|data/tmdb\|data\.tmdb' --exclude-dir=build --exclude-dir=.git --exclude-dir=node_modules . | grep -v '^./docs/\(research\|checks\|agents\)/\|^./docs/10-roadmap.md'` → пусто.
- `./gradlew :providers:catalog:tmdb:test --tests '*Live*'` — без `PLASMA_LIVE_TMDB_KEY` пропускается; с переменной извне — зелёный (значение не печатать).
- Эмулятор `tv34`, порт `5566`, debug-сборка: главная (ряды загружены или та же ошибка, что до переноса), карточка фильма и сериала с сезоном, «Каталог» с жанром и сортировкой, «Поиск» по «Дюна», «Настройки» → источник ключа TMDB. Скриншоты `/tmp/a43-home.png`, `/tmp/a43-details.png`, `/tmp/a43-catalog.png`, `/tmp/a43-search.png`: `adb -s emulator-5566 exec-out screencap -p > /tmp/a43-<экран>.png`. Сравнить со сборкой до шага 1 (`git stash` запрещён — собрать из `git worktree` или с коммита до шага 1).

## 9. Готово
`:providers:catalog:tmdb` и `:core:catalog` собраны, `:data:tmdb` удалён; все тесты зелёные, включая новые; grep-проверки п. 8 пусты; `AppContainer` не содержит `tmdb(s)`/`tmdbRaw`; эмулятор: каталог ведёт себя как до переноса; документы обновлены, ссылки целы; аппаратно → A02, не проверено.

## 10. Стоп-условие
`orca orchestration ask` и завершить ход, если: перенос требует изменить сигнатуру `CatalogProvider`/`Catalog` сверх п. 3; тест кеша зависит от классов `app-tv`; сохранить поведение `relatedSource`/смены профиля без изменения `RecommendationsRepository` нельзя; эмулятор показывает отличие поведения, причину которого нельзя устранить в границах п. 2.

## 11. Отчёт
По формату `AGENTS.md`: что сделано; команды п. 8 с кодом выхода и временем; юнит / эмулятор `tv34` (скриншоты); что не проверено (аппаратно → A02; live без ключа); изменённые и перенесённые файлы (`git diff --stat main...HEAD`); хеши коммитов; риски.
