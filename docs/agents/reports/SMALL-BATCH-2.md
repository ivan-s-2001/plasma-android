# SMALL-BATCH-2 — мелочи после ревью 2026-12-15

> **Дата:** 2026-12-15 · **Ветка:** `small-batch-2-review` от `main` (`85f64c71`)
> **Связанные:** [REV-LANG-CACHE-RESET](../reviews/REV-LANG-CACHE-RESET.md), [REV-SWITCH-PROMPT-PROGRESS-REUSE-3](../reviews/REV-SWITCH-PROMPT-PROGRESS-REUSE-3.md), [shared-components.md](../shared-components.md)

## Что сделано

1. **`REV-LANG-CACHE-RESET` P2 (`8d37f3fb`)**: защищено чтение расписания Watch Next через `SeriesAiringCache.peek(series, expectedLanguage)`. В `AppContainer.kt` передан `cfgSettings.language`, поэтому новый экземпляр `WatchNextUpdates` не подхватывает RU-запись `airing:*` до завершения `CatalogCacheReset` и не публикует RU-заголовок при сбое EN-обновления. Поведение без параметра `expectedLanguage` сохранено, чтобы тесты очистки `airing:*` (`M5`) продолжали ловить отсутствие `airing.clear()`. Добавлены тесты в `SeriesAiringCacheTest` и `WatchNextUpdatesTest` (сначала наблюдался красный прогон, затем зелёный).
2. **`REV-LANG-CACHE-RESET` P3 (`830f0939`)**:
   - В `CatalogCacheResetTest` добавлен тест `configuration change resets adapters, drops old instance, and cancels in-flight load with CatalogCacheInvalidatedException`. Мутация (закомментировать `catalogs.reset()` в `resetLocked()`) проверена: тест падает (`exit 1`).
   - Удалён неиспользуемый публичный метод `CatalogCacheReset.resetAll()`: по grep в репозитории у него не было вызывающих в коде и тестах, а единственным триггером сброса остаётся `onConfiguration` (по правилу минимально достаточной реализации из `AGENTS.md`).
3. **`REV-SWITCH-PROMPT-PROGRESS-REUSE-3` P2 (`d6eb35b6`)**: в `DatasetSwitchPrompt.endLoading` добавлена проверка наличия активного ожидания входа (`questions.any { it.id.route == question.route && it.waiting.initialError == SyncError.AUTHORIZATION }`), чтобы запоздалый `endLoading` после удаления маршрута через `update()` не записывал ошибку в `recoveryErrors` для будущего вопроса того же маршрута, но сохранял ошибку при замене ожидающего `Waiting` внутри одного восстановления. Добавлен тест `lateEndLoadingAfterRouteRemovalDoesNotLeakRecoveryErrorToNewQuestion` в `DatasetSwitchPromptTest` (красный до правки, зелёный после).
4. **`TorrServerSettingsViewModelTest` (`940c3682`)**: при 30-кратном прогоне под 12-поточной нагрузкой CPU на 2-м прогоне воспроизведено падение `returning to a previous target reads fresh, not the stale cache` (`expected:<8388608> but was:<33554432>`). Причина: после `targets.value = ...` тест сразу вызывал `awaitState(..., { it is LoadState.Content })`, не дожидаясь `targets.collect` на `mainDispatcher`, из-за чего `first()` успевал прочитать старый `LoadState.Content` предыдущего адреса до `reload()`. Дополнительно в тестах `FreshReadCache` использовались системные часы (`System::currentTimeMillis`) с 5-секундным окном. Добавлен барьер `switchTarget` (`withContext(mainDispatcher) {}`) и детерминированные часы `{ 1_000_000L }` для `FreshReadCache`. После правки 30/30 прогонов под нагрузкой прошли.

## Что проверено и чем

Все прогоны выполнены `2026-12-15`:

| Проверка | Команда | Код · время | Результат |
| --- | --- | --- | --- |
| Красные тесты п. 1 (до фильтра в `peek`) | `./gradlew :app-tv:testDebugUnitTest --tests '*SeriesAiringCacheTest*' --tests '*WatchNextUpdatesTest*'` | 1 · 11 с | 24 теста, 2 новых упали |
| Зелёные тесты п. 1 | `./gradlew :app-tv:testDebugUnitTest --tests '*SeriesAiringCacheTest*' --tests '*WatchNextUpdatesTest*' --tests '*CatalogCacheResetTest*' --tests '*RecommendationsLanguageSwitchTest*'` | 0 · 7 с | Прошли |
| Мутация M2 п. 2 (без `catalogs.reset()`) | `./gradlew :app-tv:testDebugUnitTest --tests '*CatalogCacheResetTest*'` | 1 · 2 с | 3 теста, новый упал |
| Зелёные тесты п. 2 | `./gradlew :app-tv:testDebugUnitTest --tests '*CatalogCacheResetTest*'` | 0 · 4 с | 3 теста прошли |
| Красный тест п. 3 (до правки `endLoading`) | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*'` | 1 · 2 с | 34 теста, 1 новый упал |
| Зелёные тесты п. 3 | `./gradlew :app-tv:testDebugUnitTest --tests '*DatasetSwitchPromptTest*' --tests '*SwitchWatcherTest*' --tests '*SyncSwitchPromptLayoutTest*'` | 0 · 15 с | Прошли |
| Воспроизведение нестабильности п. 4 (12 CPU load, 30×) | `for i in $(seq 1 30); do ./gradlew :app-tv:testDebugUnitTest --tests '*TorrServerSettingsViewModelTest*' --rerun ...; done` | 1 · 22 с | Упал на 2-м прогоне (`TorrServerSettingsViewModelTest.kt:930`) |
| Стабильность п. 4 после правки (12 CPU load, 30×) | `for i in $(seq 1 30); do ./gradlew :app-tv:testDebugUnitTest --tests '*TorrServerSettingsViewModelTest*' --rerun ...; done` | 0 · 6 м 8 с | 30/30 прогонов по 30 тестов прошли |
| Финальный гейт | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` | 0 · 1 м 44 с | `BUILD SUCCESSFUL` |

## Что НЕ проверено

- Эмулятор (`tv34`), физические ТВ (`<адрес ТВ>`, `<адрес ТВ>`), реальные облака и аккаунты — вне объёма задачи (эмулятор не требовался, аппаратные пункты → `A02, не проверено`).

## Версии инструментов

- Gradle `9.9.1`, Kotlin `2.4.21`, JDK 21.

## Риски и оставшиеся вопросы

- Нет.

## Изменённые файлы

- [SeriesAiringCache.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt)
- [AppContainer.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt)
- [CatalogCacheReset.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt)
- [DatasetSwitchPrompt.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt)
- [SeriesAiringCacheTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCacheTest.kt)
- [WatchNextUpdatesTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdatesTest.kt)
- [CatalogCacheResetTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/CatalogCacheResetTest.kt)
- [DatasetSwitchPromptTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt)
- [TorrServerSettingsViewModelTest.kt](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModelTest.kt)
- [SMALL-BATCH-2.md](SMALL-BATCH-2.md)
