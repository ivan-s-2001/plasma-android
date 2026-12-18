# LANG-CACHE-RESET — сброс кеша запросов при смене конфигурации каталога

> **Дата:** 2026-12-15 · **Ветка:** `lang-change-clears-request` (от `main` `7626270f`)
> **Основание:** решение владельца 2026-12-15, [REV-P2-BATCH-A60](../reviews/REV-P2-BATCH-A60.md), [реестр общих компонентов](../shared-components.md)

## Что сделано

### 1. Единая точка сброса языко- и конфиг-зависимых кешей

Добавлен единый координатор [CatalogCacheReset.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt), подключённый в [AppContainer.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt) (`catalogCacheReset`, наблюдатель `settings.settings` по паре `(profileId, catalogConfiguration)`). Сброс срабатывает при смене языка, прокси TMDB, ключа TMDB или адаптера каталога в пределах профиля и не срабатывает на первом чтении или переключении профиля. Зафиксирован в [shared-components.md](../shared-components.md).

**Полный перечень очищаемых кешей и проекций:**

| Кеш / проекция | Расположение | Как очищается |
| --- | --- | --- |
| `CachingCatalogProvider` (details, episodes, sections, discover, search, suggestions, genres, collection, imdbId) | `core/catalog/.../CachingCatalogProvider.kt` через `CatalogAdapters` | `CatalogAdapters.reset()` → `CachingCatalogProvider.invalidateAll()` (сброс `entries`, отмена in-flight `requests`, сдвиг поколения) |
| `TmdbCatalogProvider.genres` (in-memory карта жанров) | `providers/catalog/tmdb/.../TmdbCatalogProvider.kt` | Удаляется вместе с экземпляром адаптера в `CatalogAdapters.reset()` |
| `HomePageCache` (первые страницы рядов главной, `home-page:*`) | Room `reco_cache`, псевдо-профиль `catalog` (`AppContainer.catalogStore`) | `catalogStore.clear()` (`HistoryDao.deleteProfileCache("catalog")`) |
| `RoomGenreStore` (сохранённые жанры TMDB, `genres:*`) | Room `reco_cache`, псевдо-профиль `catalog` (`AppContainer.catalogStore`) | `catalogStore.clear()` (`HistoryDao.deleteProfileCache("catalog")`) |
| `SeriesAiringCache` (расписание серий для Главной, Watch Next и телефона, `airing:*`) | Room `reco_cache`, активный профиль | `SeriesAiringCache.clear()` → `store.deleteByPrefix("airing:")` |
| `RecommendationsRepository` (`known`, `stored`, `_latest`, Room `result`, `related:*`) | `app-tv/.../data/recommendations/RecommendationsRepository.kt` | `RecommendationsRepository.clearCatalogCaches()` (вызывается из `CatalogCacheReset` и при смене `configKey` в `start()`) |
| In-memory проекции экранов и фоновых сервисов | `HomeViewModel` (`summaries`, `_recommendationRow`, `CatalogFeed`), `FavoritesViewModel` (`_details`, `requested`), `HistoryViewModel` (`_summaries`), `WatchNextUpdates` | Сброс по смене `catalogConfiguration(settings)`; `WatchNextUpdates` перезапускает `collectLatest` с пустыми `airing`/`descriptions` |

**Не затрагивается (пользовательские и языконезависимые данные):**
- история просмотров (`watch_progress`, `watched`), избранное (`favorites`), прогресс, профили и настройки;
- `CollectionIndex` (ключ `collections` в `reco_cache` — только числовые ID коллекций TMDB, без локализованных строк).

### 2. Закрытие находок REV-P2-BATCH-A60

- **F3 (P3, запасная запись расписания другого языка при сбое обновления):** закрыто двумя уровнями — `CatalogCacheReset` удаляет `airing:*` при смене конфигурации, а [SeriesAiringCache.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt) в ветке `allowStale` дополнительно требует совпадения языка (`startedLang == null || it.third == startedLang`).
- **F2 (P2, `library.continue` теряет результат при смене конфигурации):** в [RemoteBackendImpl.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt) удалён отстающий коллектор `latestCatalogConfig`; перед загрузкой расписания синхронизируется `catalogCacheReset.onConfiguration(...)` и фиксируется монотонный `catalogCacheReset.revision`. Добавлен хелпер `fetchRemoteAiringOrNull(...)`: при смене конфигурации каталога во время загрузки необязательный блок расписания пропускается (`null`), позиции просмотра сохраняются; отмена вызывающей корутины (`ensureActive()`) и смена профиля (`!isProfileCurrent()`) пробрасываются.
- **F1 (P2, скелетон сезона после ошибки смены конфигурации и вытеснения адаптера):** [CachingCatalogProvider.invalidateAll()](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CachingCatalogProvider.kt) отменяет in-flight запросы с причиной `CatalogCacheInvalidatedException : CancellationException`; [SeasonEpisodes.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/SeasonEpisodes.kt) при `e.isCatalogCacheInvalidated()` на активной корутине переводит сезон в `LoadState.Failed` (доступный повтор) вместо зависания на `LoadState.Loading`, сохраняя прежнее поведение для обычной `CancellationException` (`SeasonEpisodesTest`).

### 3. Защиты A60-4/5, ставшие частично избыточными (не удалены)

По условию задачи эти защиты не удалялись, перечислены для возможного последующего упрощения:
1. `SeriesAiringCache`: хранение `language` в `StoredAiring`, проверка языка в `fresh()` и `allowStale`, передача `expectedLanguage` в вызовах (после полного сброса `airing:*` записей другого языка в `reco_cache` не остаётся; остаётся страховкой на окно гонки).
2. `RecoCalculator`: суффикс языка в ключе `related:<mediaKey>:<language>` и проверка `isCurrentGeneration()` перед записью `related:*`.
3. `RecommendationsRepository`: проверка `latestLanguage` в `noteTitles()` и `configKey` в `calculate()` (защита `noteTitles` до `start()` остаётся полезной).
4. `DetailsViewModel`: удержание прежнего языка (`stale = true`) и возобновление загрузки сезона прежней конфигурации при сбое новой (`stageConfigurationReload` / `markStaleAndResumeSeason`) — сохранено ради совместимости с существующими тестами A60-4/5; отдельной задачей можно перевести на прямой переход к ошибке/повтору в новом языке.

## Проверки

### Красные тесты и мутации

| Проверка / мутация | Тест | Код / время | Результат |
| --- | --- | --- | --- |
| Красный тест п. 1 (до правки) | `RecommendationsLanguageSwitchTest` (`language change clears russian recommendations...`) | 1 / 49 с | Падение на `latest.value` (оставался RU) |
| Красные тесты F3 и F1 (до правки) | `SeriesAiringCacheTest.F3*`, `DetailsViewModelLanguageTest.F1*` | 1 / 3 с | Оба упали: F3 вернул `Сериал-ru`, F1 остался `Loading` |
| Мутация M1: закомментировать `catalogStore.clear()` в `CatalogCacheReset` | `CatalogCacheResetTest` | 1 / 3 с | 2/2 упали (`HomePageCache` и `RoomGenreStore` не очистились) |
| Мутация M2: прямой `throw e` в `fetchRemoteAiringOrNull` | `LibraryCommandsTest` | 1 / 3 с | 1/6 упал (`CancellationException` сорвал `library.continue`) |

### Гейт и прогоны (2026-12-15)

| Команда | Код | Время | Результат |
| --- | --- | --- | --- |
| `./gradlew :core:catalog:test :app-tv:testDebugUnitTest --tests '*SeasonEpisodesTest*' --tests '*DetailsViewModelLanguageTest*' --rerun` | 0 | 18 с | `BUILD SUCCESSFUL` |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 0 | 1 м 09 с | `BUILD SUCCESSFUL` (все модули, 1243+ юнит-тестов `:app-tv`, APK, lint, компиляция `androidTest`) |

### Эмулятор `tv34` (`emulator-5632`)

- Запуск: `$ANDROID_HOME/emulator/emulator -avd tv34 -port 5632 -no-window -no-audio -no-boot-anim -no-snapshot-save -gpu swiftshader_indirect`, установка `app-tv/build/outputs/apk/debug/app-tv-debug.apk`.
- Поскольку прямой TCP из эмулятора до `api.themoviedb.org` фильтруется провайдером, использован локальный форвардер через `adb -s emulator-5632 reverse tcp:18080 tcp:18080` и штатная настройка «Свой прокси TMDB».
- Проверено на реальных ответах TMDB:
  1. Главная и карточка фильма на русском (`Мстители: Доктор Дум`, `Фантастика, Боевик`, `В тренде за неделю`, `Популярные фильмы`, кадр `home-ru.png`).
  2. Смена языка профиля `Test` с `Русский` на `English` в Настройки → Профили.
  3. Главная на английском (`Avengers: Doomsday`, `Science Fiction, Action`, `Trending this week`, `Popular movies`, англоязычные постеры, кадр `home-en.png`).
- Эмулятор остановлен: `adb -s emulator-5632 emu kill` (exit 0), `adb devices` пуст.

## Что НЕ проверено

- Открытие карточки фильма на английском на эмуляторе `tv34` (после переключения языка фокус на Главной оставался в боковой панели, кадр карточки на EN в эмуляторе не снят; переключение карточки и сезонов RU→EN подтверждено JVM-тестами `DetailsViewModelLanguageTest` и `CatalogCacheResetTest`).
- Физические ТВ (<адрес ТВ>, <адрес ТВ>), реальные облака и аккаунты → A02, не проверено.
- Инструментальные `androidTest` на эмуляторе (компиляция проверена гейтом `:app-tv:compileDebugAndroidTestKotlin`).

## Версии

- JDK 21, Gradle 9.9.1, Kotlin 2.4.21, Android Emulator 37.2.13.0 (`tv34`, API 34).

## Изменённые файлы

- `core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CachingCatalogProvider.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/history/HistoryDatabase.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecoStorage.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/SeasonEpisodes.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/favorites/FavoritesScreen.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/history/HistoryScreen.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/CatalogCacheResetTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/MemoryRecoStore.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsLanguageSwitchTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCacheTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/remote/LibraryCommandsTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/details/DetailsViewModelLanguageTest.kt`
- `docs/agents/shared-components.md`
- `docs/agents/reports/LANG-CACHE-RESET.md`

## Открытые вопросы

Нет.
