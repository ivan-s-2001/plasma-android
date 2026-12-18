# REV-LANG-CACHE-RESET — ревью сброса кеша при смене языка

> **Дата:** 2026-12-15 · **База:** `main` `7626270f` · **Проверенный HEAD:** `b9309311` (`lang-change-clears-request`, 4 коммита, 20 файлов).
> **Основание:** решение владельца 2026-12-15, [отчёт автора](../reports/LANG-CACHE-RESET.md), [REV-P2-BATCH-A60](REV-P2-BATCH-A60.md), [реестр общих компонентов](../shared-components.md).

**Вердикт: `merge`.** P0/P1 не выявлены. Одна находка P2 (гонка чтения расписания Watch Next до завершения сброса), две P3 записаны ниже. Критерии 1, 2, 4 выполнены полностью; критерий 3 — частично (находка 1); критерий 5 — требуемые мутации убивают тесты, дополнительно выжила M2 (находка 2).

## Критерии приёмки

| Пункт контракта | Итог | Свидетельство |
| --- | --- | --- |
| 1. `CatalogCacheReset` — единственная точка; вызывается при каждой смене конфигурации каталога (язык, прокси, ключ, адаптер), в том числе с телефона; переиспользует существующие механизмы; второй копии нет | Выполнено | [Коллектор в AppContainer.kt#L262](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L262) по паре `(profileId, catalogConfiguration)`; конфигурация включает адаптер, язык, прокси и действующий TMDB-ключ ([AppContainer.kt#L353](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L353)); телефонная смена языка профиля идёт через те же `settings.settings` (`profiles.edit(remoteLanguage)` → общий стор → `settingsFor`), а `library.continue` синхронизирует точку до чтения ([RemoteBackendImpl.kt#L287](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L287)); механизмы переиспользованы: `CatalogAdapters.reset()` ([CatalogAdapters.kt#L99](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CatalogAdapters.kt#L99)), `RecoStore.clear()`, `RecommendationsRepository.clearCatalogCaches()`; зафиксировано в [shared-components.md#L88](../shared-components.md#L88). Отдельный триггер в `start()` репозитория ([RecommendationsRepository.kt#L207](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L207)) вызывает тот же метод `clearCatalogCaches()` — это защита A60-4/5, а не расходящаяся копия; автор явно сохранил её (отчёт §3). |
| 2. Сбрасывается всё языкозависимое; история, избранное, прогресс, `CollectionIndex` не трогаются | Выполнено | `resetLocked()` ([CatalogCacheReset.kt#L54](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt#L54)): кеш каталога и жанры адаптера — `catalogs.reset()`; `home-page:*` и `genres:*` — `catalogStore.clear()` (псевдопрофиль `catalog`); расписание и рекомендации — `clearCatalogCaches()` (`known`, `stored`, `_latest`, `result`, `related:*`, `airing:*`, [RecommendationsRepository.kt#L344](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L344)). `CollectionIndex` лежит в профильном сторе (ключ `collections`, [AppContainer.kt#L412](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L412), [CollectionIndex.kt#L80](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/CollectionIndex.kt#L80)) и в путь сброса не входит; `watch_progress`/`watched`/`favorites` не затрагиваются. Тесты: `CatalogCacheResetTest` (включая «collection index untouched»), `RecommendationsLanguageSwitchTest`. |
| 3. После сброса нигде не отдаются данные старого языка (тест «RU в кеше → EN → сбой → нет RU») | Частично | Тесты есть и зелёные: [CatalogCacheResetTest.kt#L55](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/CatalogCacheResetTest.kt#L55), [RecommendationsLanguageSwitchTest.kt#L392](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsLanguageSwitchTest.kt#L392), F3 в `SeriesAiringCacheTest` и `LibraryCommandsTest`, F1 в `DetailsViewModelLanguageTest`. Все пути чтения каталога ключуются по конфигурации (новый экземпляр адаптера), `airing.get` проверяет язык. Остаток — находка 1: `cachedAiring` Watch Next читает `peek` без языковой защиты до завершения сброса. |
| 4. Закрыты F1–F3 из REV-P2-BATCH-A60 | Выполнено | F1: `CatalogCacheInvalidatedException` при отмене in-flight ([CachingCatalogProvider.kt#L152](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CachingCatalogProvider.kt#L152)) и переход в `LoadState.Failed` ([SeasonEpisodes.kt#L87](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/SeasonEpisodes.kt#L87)); тест F1, мутация M8. F2: `fetchRemoteAiringOrNull` ([RemoteBackendImpl.kt#L724](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L724)) — смена конфигурации пропускает необязательный блок расписания, отмена вызывающей корутины и смена профиля пробрасываются; тест F2, мутация M9. F3: запасная запись только на запрошенном языке ([SeriesAiringCache.kt#L88](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt#L88)); тест F3, мутация M7. |
| 5. Мутации: убрать вызов сброса / один из сбрасываемых кешей — тест падает | Выполнено | Требуемые мутации убивают тесты: M1 (сброс не срабатывает — 2/2), M3 (`catalogStore.clear()` — 2/2), M4 (`clearProfileCaches()` — 1/2), M5 (`airing.clear()` — 2/8), M6 (`related:*` — 2/8). Дополнительно вне минимума: M7–M9 (F1–F3) убивают тесты, M2 выжила — находка 2, M10 выжила, но эквивалентна по поведению. |

## Находки

1. **P2 · ВЕРОЯТНО.** Смена языка RU→EN: новый экземпляр `WatchNextUpdates` может подхватить RU-запись расписания через `cachedAiring` до того, как `CatalogCacheReset` очистит `airing:*`, и опубликовать RU-заголовок в системный Watch Next; при сбое EN-обновления копия остаётся в памяти и переживает сброс.
   Сценарий: избран сериал, под RU-конфигурацией в Room есть запись `airing:<id>` (её клали Watch Next/главная/телефон). Смена языка RU→EN. Два независимых коллектора `settings.settings` (холодный flow, каждый со своей цепочкой) на `Dispatchers.Default` ([AppContainer.kt#L91](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L91)) стартуют одновременно: (а) коллектор сброса — `resetLocked()` делает 4 Room-операции до `airing.clear()` ([CatalogCacheReset.kt#L54](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt#L54)); (б) коллектор Watch Next — `collectLatest` пересоздаёт `WatchNextUpdates` ([AppContainer.kt#L282](../../../app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt#L282)), и его первая Room-операция — `cachedAiring(id)` = `SeriesAiringCache.peek` ([WatchNextUpdates.kt#L69](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt#L69)), которая не проверяет ни язык, ни поколение ([SeriesAiringCache.kt#L53](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt#L53)). Если peek выполнился до `airing.clear()`, RU-копия попадает в память нового экземпляра и публикуется как новость с RU-заголовком ([WatchNextUpdates.kt#L117](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt#L117) → `WatchNextPublisher.publish` → `TvContract`). При успешном EN-обновлении копия заменяется за бюджет обновления (≤12 с); при сбое — остаётся («a failure keeps what is already known», [WatchNextUpdates.kt#L80](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/profile/WatchNextUpdates.kt#L80)), то есть ровно сценарий «RU в кеше → EN → сбой → нет RU» нарушается на этой поверхности. Поздняя RU-запись в Room после сброса защищена (`isCurrent`/`activeWatchNextConfig`/revision), поэтому это гонка чтения, а не детерминированная утечка. Свидетельство: цепочка file:line выше; порядок двух коллекторов не гарантирован (независимые подписки на холодный flow, многопоточный `Dispatchers.Default`).
   Что исправить (критерий): чтение расписания для Watch Next не должно отдавать запись другого языка/конфигурации (например, языковая защита в `peek` или ожидание завершения сброса перед пересозданием `WatchNextUpdates`); покрыть тестом, что после смены языка публикация Watch Next не содержит записей старого языка.
2. **P3 · ПОДТВЕРЖДЕНО (тесты).** Мутация M2: убрать `catalogs.reset()` из `resetLocked()` — ни один тест не падает: `CatalogCacheResetTest` — единственный потребитель `CatalogCacheReset` (grep по репозиторию), он зелёный, а `AppContainer` (второй вызывающий) в юнит-тестах не конструируется, так что остальные тесты этот вызов наблюдать не могут. Вызов `catalogs.reset()` в точке сброса не доказан ни одним тестом, хотя он бросает экземпляры адаптеров и отменяет in-flight RU-загрузки с причиной `CatalogCacheInvalidatedException` ([CatalogAdapters.kt#L99](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CatalogAdapters.kt#L99)). Поведенческий риск невелик (старый RU-экземпляр достижим только под RU-конфигурацией и заменяется при следующем открытии), но регрессия самого вызова тестами не ловится.
   Что исправить (критерий): тест, что сброс бросает прежний экземпляр адаптера / отменяет in-flight загрузку причиной `CatalogCacheInvalidatedException`.
3. **P3 · ПОДТВЕРЖДЕНО.** `CatalogCacheReset.resetAll()` ([CatalogCacheReset.kt#L50](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt#L50)) — публичный метод без вызывающих в коде и тестах (grep по репозиторию). Пустая API-поверхность «для будущих функций» расходится с правилом минимально достаточной реализации (AGENTS.md).
   Что исправить (критерий): подключить к реальному триггеру или удалить до появления потребителя.

## Прогоны

Все прогоны 2026-12-15, ветка `q-rev-lang` (= HEAD проверяемой ветки), дерево чистое до и после мутаций.

| Команда | Код / время | Вывод |
| --- | --- | --- |
| `./gradlew :core:catalog:test :app-tv:testDebugUnitTest` | 0 / 24 с | `BUILD SUCCESSFUL` (задача тестов из кеша) |
| `./gradlew :core:catalog:test :app-tv:testDebugUnitTest --rerun` | 0 / 57 с | `BUILD SUCCESSFUL`; 64 тестов `:core:catalog` + 1243 теста `:app-tv`, 0 провалов, 0 пропусков (подсчёт по XML-отчётам) |
| `./gradlew :core:catalog:test :app-tv:testDebugUnitTest --rerun` (после отката мутаций) | 0 / 55 с | `BUILD SUCCESSFUL` |

JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21.

## Мутации

Каждая правка вносилась по одной, прогон с `--rerun`, затем `git checkout -- <файл>`. Перед первым прогоном и после последней откату дерево чистое (`git status` пуст).

| Мутация | Класс(ы) | Код / время | Падение |
| --- | --- | --- | --- |
| M1: `onConfiguration` никогда не сбрасывает (`prev != null && false`) | `CatalogCacheResetTest` | 1 / 12 с | 2/2 упали (сброс не сработал) |
| M2: убрать `catalogs.reset()` из `resetLocked()` | `CatalogCacheResetTest` | 0 / 3 с | **ВЫЖИЛА** — находка 2 |
| M3: убрать `catalogStore.clear()` (мутация автора M1) | `CatalogCacheResetTest` | 1 / 4 с | 2/2 упали (`HomePageCache`/`RoomGenreStore` не очищены) |
| M4: убрать `clearProfileCaches()` из `resetLocked()` | `CatalogCacheResetTest` | 1 / 2 с | 1/2 упал (счётчик `profileClears` = 0; тест 1 не ловит — репозиторий сам очищается по `configKey`) |
| M5: убрать `airing.clear()` из `clearCatalogCaches()` | `CatalogCacheResetTest`, `RecommendationsLanguageSwitchTest` | 1 / 5 с | 2/8 упали (RU-запись расписания осталась) |
| M6: убрать `deleteByPrefix(related:)` из `clearCatalogCaches()` | `CatalogCacheResetTest`, `RecommendationsLanguageSwitchTest` | 1 / 3 с | 2/8 упали (кеш `related:*` остался) |
| M7: вернуть прежний `allowStale` без проверки языка (откат F3) | `SeriesAiringCacheTest`, `LibraryCommandsTest` | 1 / 4 с | 2/21 упали (F3 вернул RU-запись) |
| M8: убрать ветку `isCatalogCacheInvalidated` в `SeasonEpisodes.load` (откат F1) | `DetailsViewModelLanguageTest`, `SeasonEpisodesTest` | 1 / 4 с | 1/22 упал (сезон остался `Loading`) |
| M9: `throw e` в `fetchRemoteAiringOrNull` (мутация автора M2, откат F2) | `LibraryCommandsTest` | 1 / 5 с | 1/6 упал (`CancellationException` сорвал `library.continue`) |
| M10: убрать поглощение инвалидации в `observeLoaded` | `DetailsViewModelLanguageTest`, `SeasonEpisodesTest`, `DetailsLanguageTest` | 0 / 4 с | Выжила; находкой не признана: обе ветки не меняют состояние (повторный `throw` лишь завершает корутину), содержимое заменяет перезагрузка конфигурации VM — мутация эквивалентна по поведению |

Заявленные автором мутации M1/M2 воспроизведены (строки M3/M9 таблицы) с тем же результатом.

## Честность отчёта автора

| Заявление автора | Факт |
| --- | --- |
| «Мутация M1: закомментировать `catalogStore.clear()` → 2/2 упали» | Воспроизведено (M3 выше): 2/2 упали, код 1. |
| «Мутация M2: прямой `throw e` в `fetchRemoteAiringOrNull` → 1/6 упал» | Воспроизведено (M9 выше): 1/6 упал, код 1. |
| «1243+ юнит-тестов `:app-tv`» | По XML-отчётам ровно 1243, 0 провалов. |
| «Сброс не срабатывает на первом чтении или переключении профиля» | Подтверждено кодом ([CatalogCacheReset.kt#L38](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/CatalogCacheReset.kt#L38)) и тестом 2 (`CatalogCacheResetTest`). |
| «Красные тесты до правки (F1/F3, п.1)» | Не воспроизводился (требует откат коммита правки); утверждение правдоподобно: новые тесты утверждают очистку, а прежний код в `start()` делал только `known.clear()`. |
| Прогон эмулятора `tv34` (RU→EN на реальных ответах TMDB через форвардер) | Не проверялся ревьюером: эмулятор заданием не требуется; см. «Что не проверено». |

## Вопросы (без доказательства)

- Формулировка решения владельца «без данных старого языка» и сохранённое поведение `DetailsViewModel`: при сбое EN-конфигурации карточка возобновляет загрузку сезона прежней (RU) конфигурации со маркером `stale` ([CatalogViewModels.kt#L522](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L522), [CatalogViewModels.kt#L586](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L586)). Это свежий RU-запрос, не данные кеша (кеш сброшен), поведение принято ранее в REV-P2-BATCH-A60 и явно сохранено автором (отчёт §3.4). Находкой не признано (вне объёма диффа), но если формулировка владельца подразумевает «UI не показывает старый язык даже при сбое нового», нужна отдельная задача.

## Вне объёма

- Физические ТВ (<адрес ТВ>, <адрес ТВ>), реальные облака и аккаунты → A02, не проверено.
- Полный `./gradlew test` по всем модулям автор заявлял дополнительно; ревьюер выполнял только гейт задания.

## Что не проверено

- Прогон автора на эмуляторе `tv34` (включая кадр EN главной) — не повторялся, эмулятор заданием не требуется; переход карточки/сезонов RU→EN подтверждён только JVM-тестами.
- Красные тесты «до правки» — не воспроизводился (см. «Честность»).
- Гонка из находки 1 не воспроизведена на JVM (требовала бы эмулятор или probe-тест с гонкой планировщика); вердикт ВЕРОЯТНО по цепочке кода.
- Аппаратные пункты (HDR/DV/AFR, чтение с дивана) → A02, не проверено.

## Изменённые файлы

- `docs/agents/reviews/REV-LANG-CACHE-RESET.md` (этот отчёт). Мутации откатаны (`git checkout --`), рабочее дерево чистое; код и тесты ветки не изменялись.

## Открытые вопросы

Нет.