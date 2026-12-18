# REV-SMALL-BATCH-2 — ревью пакета мелочей

> **Дата:** 2026-12-15 · **База:** `85f64c71` (merge LANG-CACHE-RESET; точка ответвления от `main`) · **Проверенный HEAD:** `8d17ad70` (ветка `small-batch-2-review`, 4 коммита + отчёт). Рабочая ветка ревьюера `q-rev-small2` — тот же коммит.
> **Основание:** [отчёт автора](../reports/SMALL-BATCH-2.md), [REV-LANG-CACHE-RESET](REV-LANG-CACHE-RESET.md), [REV-SWITCH-PROMPT-PROGRESS-REUSE-3](REV-SWITCH-PROMPT-PROGRESS-REUSE-3.md), [промпт ревьюера](../prompts/reviewer.md), [реестр общих компонентов](../shared-components.md).

**Вердикт: `merge`.** P0/P1 не выявлены. Все исходные находки закрыты, красные тесты воспроизведены мутациями, гейт зелёный с фактическим исполнением. Одна находка P3 записана (проводка в `AppContainer` не закреплена тестом); P2/P3 — на усмотрение автора.

## Критерии приёмки

| Пункт задания | Итог | Свидетельство |
| --- | --- | --- |
| REV-LANG-CACHE-RESET P2 (гонка чтения расписания Watch Next) закрыта | Выполнено | Языковая защита в `SeriesAiringCache.peek` ([SeriesAiringCache.kt#L53](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt#L53)): запись отдаётся только при `expectedLanguage == null` или совпадении языка; `AppContainer` передаёт `cfgSettings.language` ([AppContainer.kt#L314](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L314)) — новый экземпляр `WatchNextUpdates` не подхватывает RU-запись до `airing.clear()`. Тесты: [SeriesAiringCacheTest.kt#L289](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCacheTest.kt#L289), [WatchNextUpdatesTest.kt#L316](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdatesTest.kt#L316); мутация M1 убивает оба. Замечание: сама проводка в `AppContainer` тестом не закреплена — находка P3 ниже. |
| REV-LANG-CACHE-RESET P3 (мутация M2 выжила — `catalogs.reset()` не доказан тестом) закрыта | Выполнено | Новый тест [CatalogCacheResetTest.kt#L266](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/CatalogCacheResetTest.kt#L266): сброс бросает экземпляр адаптера (`providerCreations` 1→2), отменяет in-flight RU-загрузку с `CatalogCacheInvalidatedException` ([CatalogAdapters.kt#L99](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CatalogAdapters.kt#L99) → [CachingCatalogProvider.kt#L144](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CachingCatalogProvider.kt#L144)). Мутация M2 (закомментировать `catalogs.reset()`) — тест падает, exit 1 (воспроизведено). |
| REV-LANG-CACHE-RESET P3 (`resetAll()` без вызывающих) закрыта | Выполнено | Метод удалён из [CatalogCacheReset.kt](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt); grep по репозиторию: вызывающих в коде и тестах нет, в `docs/` — только исторические упоминания в отчёте и прежнем ревью. Единственный триггер сброса — `onConfiguration`. |
| REV-SWITCH-PROMPT-PROGRESS-REUSE-3 P2 (поздний `endLoading` после удаления маршрута) закрыта | Выполнено | [DatasetSwitchPrompt.kt#L95](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt#L95): ошибка пишется в `recoveryErrors` только если на маршруте есть живой вопрос с `initialError == AUTHORIZATION` (`hasSignIn`). Тест [DatasetSwitchPromptTest.kt#L646](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPromptTest.kt#L646): удаление маршрута → поздний `endLoading(TIMEOUT)` → новый вопрос того же маршрута получает `recoveryError == null`. Мутация M3 (откат прежней логики) — тест падает, exit 1 (воспроизведено). |
| `recoveryErrors` очищаются при удалении маршрута и не теряют ошибку живого вопроса | Выполнено | Очистка: `update()` оставляет в `recoveryErrors` только маршруты с живым sign-in вопросом ([DatasetSwitchPrompt.kt#L127](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt#L127), `retainAll(signInRoutes)`, механизм прежний) плюс новый `endLoading` не пишет ошибку после удаления маршрута. Сохранение ошибки живого вопроса: `hasSignIn == true` → ошибка пишется; покрытие — [SwitchWatcherTest.kt#L357](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt#L357) (TIMEOUT пишется, выживает замену `Waiting` на AUTHORIZATION, строки 376 и 390–391) — зелёный в гейте. Замена ожидающего `Waiting` внутри одного восстановления: новый `QuestionId` того же маршрута с `initialError == AUTHORIZATION` даёт `hasSignIn == true`, ошибка сохраняется — ровно критерий REV-3. |
| Детерминизация `TorrServerSettingsViewModelTest` не ослабляет утверждения | Выполнено | В диффе утверждения не изменены: `8388608L`, `33554432L`, счётчики `get`/`set` те же; ожидания не увеличены (`TIMEOUT_MS = 5000`, `DEBOUNCE_WINDOW_MS = 800` — без изменений). Барьер `switchTarget` ([TorrServerSettingsViewModelTest.kt#L1024](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModelTest.kt#L1024)): `targets.value = next` затем `withContext(mainDispatcher) {}` — возобновление коллектора `targets` ставится в однопоточный Main-экзекьютор ([TorrServerSettingsViewModel.kt#L109](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/TorrServerSettingsViewModel.kt#L109), `Dispatchers.setMain(SingleThreadMain(mainDispatcher))`, строка 122 теста) раньше барьерного блока; FIFO одного потока гарантирует, что к моменту барьера коллектор уже обработал смену цели и перевёл состояние в `Loading` (`reload()`, строка 142 VM). Фиксированные часы `{ 1_000_000L }` убирают зависимость от системного времени (5-секундное окно под нагрузкой); семантика окна при этом покрыта отдельно — [FreshReadCacheTest.kt#L29](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/FreshReadCacheTest.kt#L29) (`aReadAfterTheWindowReadsAgain` с фейковыми часами). Ослабления утверждений нет. |
| Гейт `./gradlew :app-tv:testDebugUnitTest :core:catalog:test` | Выполнено | Фактическое исполнение (обе задачи с `--rerun`): 1256 тестов `:app-tv` + 64 `:core:catalog`, 0 провалов, 0 пропусков, 0 ошибок (подсчёт по XML). Код выхода 0. Два прогона: до мутаций (59,7 с) и после отката (58,4 с). |
| Нет ли готового решения / дублей | Выполнено | Дифф не заводит новых компонентов или механизмов: защита языка — параметр существующего `peek`, `recoveryErrors` — существующая карта, тесты — существующие паттерны. Реестр [shared-components.md#L88](../shared-components.md#L88) (`CatalogCacheReset`), [#L89](../shared-components.md#L89) (`FreshReadCache`), [#L94](../shared-components.md#L94) (`DatasetSwitchPrompt`) — записи не менялись, дублей нет. |

## Находки

1. **P3 · ПОДТВЕРЖДЕНО (тесты).** Проводка языковой защиты в `AppContainer` никем не закреплена. Сценарий: будущая правка убирает `expectedLanguage = cfgSettings.language` из [AppContainer.kt#L314](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L314) (например, «упрощение» до `airingCache::peek`) — ни один тест не падает, гонка из REV-LANG-CACHE-RESET P2 тихо открывается снова. Свидетельство: мутация M4 (полный прогон `:app-tv:testDebugUnitTest --rerun`, 1256 тестов, exit 0, BUILD SUCCESSFUL). `WatchNextUpdatesTest` строит свой лямбда-двойник с тем же параметром, но не наблюдает саму проводку в `AppContainer`. Что исправить (критерий): регрессия проводки должна ловиться тестом. Оговорка: `AppContainer` не конструируется ни в одном JVM-тесте (grep: единственный упоминание в тестах — комментарий в `OnboardingEngineProbeTest`), разрыв структурный и закрывается только интеграционным харнессом или выносом проводки; на усмотрение автора.

## Прогоны

JVM, OpenJDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21. Все прогоны 2026-12-15 (UTC), дерево чистое до и после каждой мутации (`git status --porcelain` пуст).

| Начало | Команда | Код · время | Результат |
| --- | --- | --- | --- |
| 10:33:52 | `./gradlew :app-tv:testDebugUnitTest :core:catalog:test` | 0 · 9,1 с | BUILD SUCCESSFUL, но `testDebugUnitTest` FROM-CACHE — фактического исполнения не было |
| 10:34:32 | `./gradlew :app-tv:testDebugUnitTest --rerun :core:catalog:test --rerun` (гейт, фактическое исполнение) | 0 · 59,7 с | BUILD SUCCESSFUL; 1256 тестов `:app-tv` + 64 `:core:catalog`, 0 провалов/пропусков/ошибок (XML) |
| 10:36:15 | Мутация M1: `./gradlew :app-tv:testDebugUnitTest --rerun --tests '*SeriesAiringCacheTest*' --tests '*WatchNextUpdatesTest*'` | 1 · 8,9 с | 24 теста, 2 новых упали |
| 10:36:34 | Мутация M2: `./gradlew :app-tv:testDebugUnitTest --rerun --tests '*CatalogCacheResetTest*'` | 1 · ~3 с | 3 теста, новый упал |
| 10:36:43 | Мутация M3: `./gradlew :app-tv:testDebugUnitTest --rerun --tests '*DatasetSwitchPromptTest*'` | 1 · ~1 с | 34 теста, 1 новый упал |
| 10:36:50 | Мутация M4: `./gradlew :app-tv:testDebugUnitTest --rerun` | 0 · 1 м 2 с | BUILD SUCCESSFUL — **мутация выжила** (находка 1) |
| 10:39:07 | Гейт после отката всех мутаций: `./gradlew :app-tv:testDebugUnitTest --rerun :core:catalog:test --rerun` | 0 · 58,4 с | BUILD SUCCESSFUL; 1256 + 64 тестов, 0 провалов (XML) |

## Мутации

Каждая правка вносилась по одной, прогон с `--rerun`, затем `git checkout -- <файл>`.

| Мутация | Файл | Класс | Код / время | Падение |
| --- | --- | --- | --- | --- |
| M1: убрать языковую защиту из `peek` (сигнатура сохранена, тело → `stored(series)?.first`) | SeriesAiringCache.kt#L53 | убрать проверку | 1 / 8,9 с | Убита: 2/24 упали — `peek with expectedLanguage ignores cached entry of another language`, `language switch does not publish cached RU airing when EN load fails before airing clear` |
| M2: закомментировать `catalogs.reset()` в `resetLocked()` | CatalogCacheReset.kt#L51 | потерять вызов | 1 / ~3 с | Убита: 1/3 упал — новый тест `configuration change resets adapters, drops old instance, and cancels in-flight load with CatalogCacheInvalidatedException` |
| M3: откатить `endLoading` к прежней логике (без `hasSignIn`) | DatasetSwitchPrompt.kt#L95 | убрать проверку | 1 / ~1 с | Убита: 1/34 упал — `lateEndLoadingAfterRouteRemovalDoesNotLeakRecoveryErrorToNewQuestion` |
| M4: проводка `AppContainer` → `cachedAiring = airingCache::peek` (без `expectedLanguage`) | AppContainer.kt#L314 | потерять параметр | 0 / 1 м 2 с | **ВЫЖИЛА** — находка 1 |

M1–M3 воспроизводят заявления автора о красных прогонах (строки 21, 23, 25 отчёта) с теми же числами.

## Визуальная проверка

Не применима: дифф не содержит UI-изменений (только data/DI/тесты и отчёт).

## Честность отчёта автора

| Заявление автора | Факт |
| --- | --- |
| «Красные тесты п. 1 (до фильтра в `peek`): 24 теста, 2 новых упали» | Воспроизведено (M1): 24 теста, 2 упали, exit 1 — те же числа. |
| «Мутация (закомментировать `catalogs.reset()`): тест падает (exit 1), 3 теста, новый упал» | Воспроизведено (M2): 3 теста, 1 упал, exit 1. |
| «Красный тест п. 3 (до правки `endLoading`): 34 теста, 1 новый упал» | Воспроизведено (M3): 34 теста, 1 упал, exit 1 — те же числа. |
| «Поведение без параметра `expectedLanguage` сохранено, чтобы тесты очистки `airing:*` (M5) продолжали ловить отсутствие `airing.clear()`» | Подтверждено кодом: параметр со значением по умолчанию `null` сохраняет прежний `peek` ([SeriesAiringCache.kt#L53](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt#L53)); новый тест утверждает, что `peek(id)` без параметра отдаёт RU-запись ([SeriesAiringCacheTest.kt#L297](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCacheTest.kt#L297)). |
| «У `resetAll()` не было вызывающих в коде и тестах» | Подтверждено: grep по репозиторию — вызывающих нет; в `docs/` только исторические упоминания. |
| «После правки 30/30 прогонов под нагрузкой прошли» | Не воспроизводилось (~6 мин под 12-поточной нагрузкой); механизм детерминизации проверен по коду (барьер на однопоточном Main-экзекьюторе, фиксированные часы) — см. критерий 6. |
| «Финальный гейт `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:compileDebugAndroidTestKotlin` — 0 · 1 м 44 с» | Не воспроизводился (гейт задания уже: `:app-tv:testDebugUnitTest` + `:core:catalog:test`); гейт задания зелёный с фактическим исполнением. |

## Вопросы (без доказательства)

- Маршрут удалён и снова добавлен как sign-in-вопрос **до** прихода позднего `endLoading` с ошибкой: `hasSignIn == true`, ошибка прошлого восстановления попадёт в новый вопрос того же маршрута. Это согласуется с документированной семантикой `recoveryError` («последняя ошибка восстановления для этого маршрута, выживает замену `Waiting`», [DatasetSwitchPrompt.kt#L44](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/DatasetSwitchPrompt.kt#L44)); окно узкое — `DataChoiceState.dispose()` отменяет job сравнения ([DataChoiceState.kt#L86](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/DataChoiceState.kt#L86)), а отменённый connect вызывает `endLoading(question, null)` без записи. Не воспроизводилось; находкой не признано.

## Вне объёма

- Эмулятор `tv34`, физические ТВ (<адрес ТВ>, <адрес ТВ>), реальные облака и аккаунты — по заданию не требовались; аппаратные пункты → A02, не проверено.
- Расширенный финальный гейт автора (все модули, `assembleDebug`, `lintDebug`) — вне гейта задания.

## Что не проверено

- Воспроизводство нестабильности TorrServer-тестов 30× под нагрузкой (дорого; детерминизация проверена по коду и зелёным гейтам).
- Красные прогоны автора «до правки» воспроизведены эквивалентно мутациями M1/M3 (откат логики правки), а не откатом коммитов.
- Гонка из REV-LANG-CACHE-RESET P2 и сценарий из «Вопросов» — не воспроизводимость на JVM без эмулятора/probe-тестов; вердикты по цепочке кода.
- Аппаратные пункты (HDR/DV/AFR, чтение с дивана) → A02, не проверено.

## Изменённые файлы

- `docs/agents/reviews/REV-SMALL-BATCH-2.md` (этот отчёт). Мутации откатаны (`git checkout --`), рабочее дерево чистое; код и тесты ветки не изменялись.

## Открытые вопросы

Нет.