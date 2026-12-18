# P2-BATCH-A60 — закрытие отложенных P2/P3 после A60-4/5 и окна загрузки

> **Дата:** 2026-12-15 · **Ветка:** `p2-p3-batch-a60` (от `main` `f35322be`)

## Сводка по пунктам

### 1. `REV-A60-4-5` — P2 (скелетон эпизодов при ошибке смены конфигурации) + P3

- **Коммит:** `455b5fb2` (`REV-A60-4-5-P2: resume loading season on stale config failure and reattach observer`)
- **Сделано:**
  - **P2:** В `DetailsViewModel.stageConfigurationReload` добавлен хелпер `markStaleAndResumeSeason()` ([CatalogViewModels.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt)): при ошибке загрузки новой карточки или эпизодов выставляется `stale = true`, после чего для активного сезона (`desiredSeason ?: selectedSeason`) в состоянии `LoadState.Loading` (при наличии config-aware загрузчика) вызывается `seasons.load(resumeSeason)` из `displayedConfiguration()`.
  - **P3 (живые обновления активного сезона после `resetWith`):** Тривиально закрыто — добавлен `SeasonEpisodes.observeLoaded(season)` ([SeasonEpisodes.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/SeasonEpisodes.kt)), который после успешной фиксации `stageConfigurationReload` заново подключает наблюдателя активного сезона без сброса в `Loading`.
- **Красный тест:**
  - `DetailsViewModelLanguageTest.configuration change failure while season is loading resumes loading season from displayed configuration` — упал до правки (`AssertionError`, сезон 2 оставался в `LoadState.Loading`).
  - `DetailsViewModelLanguageTest.active season receives live cache updates after successful configuration switch` — упал до правки (`ComparisonFailure`, после `invalidateEpisodes` оставалось `S1E1-en-v1` вместо `S1E1-en-v2`).
  - Команда: `./gradlew :app-tv:testDebugUnitTest --tests '*DetailsViewModelLanguageTest*'` → exit `1` (27 s, 2/10 failed). После правки → exit `0` (13 s, 10/10 passed).
- **Мутация:**
  - Временное отключение `seasons.load(resumeSeason)` и `seasons.observeLoaded(committedSeason)` в `CatalogViewModels.kt` → exit `1` (6 s, оба новых теста упали). После отката мутации → exit `0`.
- **Не сделано и почему:**
  - **P3 (вытеснение экземпляра адаптера в `CatalogAdapters` при stale-состоянии):** не тривиально — требует смены модели владения экземплярами и политик `invalidateAll()` в `CatalogAdapters` (ключ по id адаптера, потенциальное удержание нескольких кешей на один адаптер). Отложено вне рамок пакета.

---

### 2. `REV-A60-4-4` — P2-2 (два фоновых запроса смены конфигурации остаются в кеше профиля после закрытия карточки)

- **Коммит:** `836841a0` (`REV-A60-4-4-P2-2: release unused DetailsViewModel catalog loads on close`)
- **Решение:**
  - **Отменять ли запрос без подписчиков?** Да — использовать существующий контракт `ReleaseWhenUnused` (`CachingCatalogProvider`), не меняя глобальную политику кеша.
  - **Почему не менять политику по умолчанию в `CachingCatalogProvider`:** фоновые читатели (Watch Next, рекомендации) намеренно не передают `ReleaseWhenUnused`, чтобы их запрос пережил собственный таймаут и сохранился в кеше для следующей попытки (покрыто `CachingCatalogProviderTest`).
  - **Почему `ReleaseWhenUnused` безопасен для общего кеша других экранов:**
    - Если другой экран (тоже с `ReleaseWhenUnused`) присоединился к тому же single-flight запросу, `pending.readers == 2`; при закрытии первого экрана счётчик падает до `1` и запрос продолжает работу.
    - Если присоединился фоновый читатель без `ReleaseWhenUnused`, выставляется `pending.keep = true`, и запрос завершается в кеше даже после ухода всех экранов.
    - Если запрос уже завершился до закрытия карточки, результат уже лежит в `entries[key]`.
    - Если карточка была единственным подписчиком, при `ViewModelStore.clear()` счётчик `readers` доходит до `0` при `keep == false` и оба запроса делегата отменяются.
- **Сделано:**
  - Запуски чтения каталога в `DetailsViewModel` (`stageConfigurationReload`, `startDetails`) и `SeasonEpisodes` (`load`, `observeLoaded`) выполняются в контексте `ReleaseWhenUnused` (единообразно с `CatalogFeed`).
- **Красный тест:**
  - `DetailsViewModelLanguageTest.closing details cancels in-flight configuration reload requests when no other reader waits` — упал до правки (`cancelledDetails` = 0 вместо 1).
  - `DetailsViewModelLanguageTest.closing details keeps shared single-flight request alive while another reader waits` — упал до правки (`cancelledEpisodes` = 0 вместо 1).
  - Команда: `./gradlew --offline :app-tv:testDebugUnitTest --tests '*DetailsViewModelLanguageTest*'` → exit `1` (4 s, 2/12 failed). После правки → exit `0` (7 s, 12/12 passed).
- **Мутация:**
  - Убран `ReleaseWhenUnused` из `stagedJob = viewModelScope.launch(...)` → exit `1` (6 s, оба теста P2-2 упали). После восстановления → exit `0`.

---

### 3. `REV-A60-5-2` — P3-2 (`RemoteBackendImpl` без языка) и P3-3 (`noteTitles` при `latestLanguage == null`)

- **Коммит:** `e6ee7467` (`REV-A60-5-2-P3: guard remote airing language and pre-start noteTitles`)
- **Сделано:**
  - **P3-2:** В [RemoteBackendImpl.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt) выделен internal-хелпер `fetchRemoteAiring`, передающий `expectedLanguage = currentSettings.language` и `isCurrent` (проверка поколения профиля и `latestCatalogConfig`) в `SeriesAiringCache.get`; `airingDetails` принимает `currentSettings` и передаёт его в `container.freshAiringDetails(id, settings)`.
  - **P3-3:** В [RecommendationsRepository.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt) `noteTitles` теперь требует инициализированного `latestLanguage` (`val active = latestLanguage ?: return`), чтобы записи до `start()` не могли загрязнить `known` чужим языком.
- **Красный тест:**
  - P3-3: `RecommendationsLanguageSwitchTest.noteDetails before start does not pollute known genres with another language` — до правки exit `1` (3 s, 1/5 failed).
  - P3-2: `LibraryCommandsTest.remoteAiringPassesLanguageAndRejectsStaleConfiguration` — проверяет пропуск кешированной записи другого языка и отмену записи при смене конфигурации в полёте.
  - После правок оба класса: `./gradlew --offline :app-tv:testDebugUnitTest --tests '*RecommendationsLanguageSwitchTest*' --tests '*LibraryCommandsTest*'` → exit `0` (7 s, 10/10 passed).
- **Мутация:**
  - Одновременно откачены `fetchRemoteAiring` (вызов `cache.get(series, load)` без языка/`isCurrent`) и `noteTitles` (`latestLanguage != null`) → exit `1` (4 s, оба новых теста упали). После восстановления → exit `0`.

---

### 4. `REV-SWITCH-PROMPT-LOADING-2` — P2-1 (`SwitchWatcher.kt:53-57`, обрыв сети после тихого переподключения)

- **Коммит:** `2113f0ea` (`REV-SWITCH-PROMPT-LOADING-2-P2-1: narrow SwitchWatcher REFRESHING phases`)
- **Сделано:**
  - В [SwitchWatcher.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt) условие `Wait.REFRESHING` сужено с `status?.phase != ProviderPhase.IDLE` до `(status == null || status.phase == ProviderPhase.DISABLED || status.phase == ProviderPhase.RUNNING)`. При переходе маршрута в `WAITING_NETWORK` или `WAITING_RETRY` после тихого переподключения `SwitchWatcher` сразу переходит в `Wait.NONE` и снимает окно восстановления вместо ожидания 60-с UI-таймаута.
- **Красный тест:**
  - `SwitchWatcherTest.silent relogin drops recovery modal when first sync enters retry on network failure` — до правки (и на мутации) падал с `TimeoutCancellationException` на `watcher.waiting.first { it.isEmpty() }` (exit `1`, 6 s). После правки → exit `0` (3 s; весь `SwitchWatcherTest` — exit `0`, 9 s).
- **Мутация:**
  - Возврат `status?.phase != ProviderPhase.IDLE` → exit `1` (6 s, тест упал по таймауту). После восстановления → exit `0`.

---

### 5. Нестабильный `SwitchWatcherTest` под нагрузкой

- **Коммит:** `803a3e05` (`FLAKY-SWITCH-WATCHER: await controller.enabled after worker attach and observe synchronously`)
- **Диагностика (воспроизведение под CPU-нагрузкой):**
  - При прогоне `SwitchWatcherTest` под busy-loop на все ядра CPU (`nproc` потоков) уже на 2-м прогоне упали 2 теста в `pauseWorkerForAuthorization()` на строке `assertTrue(controller.enabled.value)`:
    - `a post-login timeout closes recovery from a worker authorization pause`
    - `silent relogin drops recovery modal when first sync enters retry on network failure`
  - **Причина:** `CloudSyncController.connect()` сначала вызывает `connection().connect()` (подключает маршрут и запускает воркер `SyncScheduler` на `Dispatchers.Default`), а `mutableEnabled.value = true` выставляет строкой ниже после возврата `connection().connect()`. Под нагрузкой воркер успевал выполнить `exchange()`, перейти в `PAUSED(AUTHORIZATION)` (или `IDLE` в `a question appearing at runtime is collected`) и пробудить `SwitchWatcher`/`awaitWaiting()` раньше, чем корутина `connect()` устанавливала `mutableEnabled.value = true`.
  - Дополнительно в `relogin keeps the mandatory window visible while watcher refreshes the group` сборщик `watcher.waiting` запускался без `Dispatchers.Unconfined` и до `prompt.beginLoading(...)`, что создавало гонку старта коллектора и конфляции промежуточных состояний.
- **Сделано (без ослабления утверждений):**
  - В `pauseWorkerForAuthorization()`, `a question appearing at runtime is collected` и `silent relogin drops recovery modal when first sync enters retry on network failure` перед `assertTrue(controller.enabled.value)` добавлено ожидание `controller.enabled.first { it }`.
  - В `relogin keeps the mandatory window visible while watcher refreshes the group` `prompt.beginLoading(...)` вызывается до запуска `observe` на `Dispatchers.Unconfined`.
- **Проверка 30× под нагрузкой:**
  - 30 последовательных прогонов `./gradlew --offline :app-tv:testDebugUnitTest --rerun --tests "*SwitchWatcherTest*"` при полной загрузке CPU (`nproc` busy-loop) → **30/30 OK, 0 падений** (4m 57s, exit `0`).

---

## Итоговый гейт

| Дата | Команда | Код | Время | Результат |
| --- | --- | --- | --- | --- |
| 2026-12-15 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | `0` | 1m 28s | `BUILD SUCCESSFUL` (231 задача) |

## Не проверено

- Эмулятор (не требовался по заданию).
- Физические ТВ (`<адрес ТВ>`, `<адрес ТВ>`), реальные облака/аккаунты, живой TMDB, читаемость с дивана → A02, не проверено.
- P3 из `REV-A60-4-5` про вытеснение экземпляра адаптера в `CatalogAdapters` не менялся (не тривиально).

## Инструменты

- JDK: OpenJDK `21.0.13.1`
- Gradle: `9.9.1`
- Kotlin: `2.4.21`

## Изменённые файлы

- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/SeasonEpisodes.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt`
- `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/ui/details/DetailsViewModelLanguageTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/remote/LibraryCommandsTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsLanguageSwitchTest.kt`
- `app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt`
- `docs/agents/reports/P2-BATCH-A60.md`
