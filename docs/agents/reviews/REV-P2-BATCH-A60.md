# REV-P2-BATCH-A60 — ревью пакета P2/P3

> **Дата:** 2026-12-15 · **База:** `f35322be` · **Проверенный HEAD:** `f2b42342` (`p2-p3-batch-a60`, 5 коммитов с правками и отдельный коммит отчёта, 10 файлов).

**Вердикт: `merge`.** P0/P1 не выявлены. Два пограничных случая воспроизведены на JVM, ещё один риск следует из пути команды телефона.

## Критерии приёмки

| Исходная находка | Итог | Свидетельство |
| --- | --- | --- |
| REV-A60-4-5 P2, скелетон после ошибки смены конфигурации | Частично. При сбое карточки или эпизодов возобновляется загрузка в показанной конфигурации. Открытие адаптера с текущей конфигурацией во время возобновлённой загрузки снова оставляет скелетон (F1). | [Ветки ошибки и возобновление](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L518), [JVM-тест](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/details/DetailsViewModelLanguageTest.kt#L717), M1. |
| REV-A60-4-5 P3, живые обновления после `resetWith` | Выполнено для активного сезона после успешной смены. Наблюдатель получает результат следующей инвалидации без промежуточного `Loading`. | [Подключение наблюдателя](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/details/SeasonEpisodes.kt#L154), [JVM-тест](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/details/DetailsViewModelLanguageTest.kt#L804), M2. |
| REV-A60-4-5 P3, вытеснение экземпляра адаптера | Остаётся открытой, как указано в отчёте автора. Влияние на возобновлённую загрузку подтверждено (F1). | [Замена экземпляра и инвалидация](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CatalogAdapters.kt#L107). |
| REV-A60-4-4 P2-2, незакрытые фоновые запросы | Выполнено в общем экземпляре кеша. Закрытие карточки отменяет её единоличные запросы. Другой читатель с `ReleaseWhenUnused` получает результат того же запроса, а присоединение читателя без маркера выставляет `keep`. | [Счётчик и условие отмены](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CachingCatalogProvider.kt#L415), [JVM-тест с двумя читателями](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/details/DetailsViewModelLanguageTest.kt#L977), M3 и тесты ядра. |
| REV-A60-5-2 P3-2, язык данных расписания для телефона | Частично. Успешное обновление обходит свежую запись другого языка. Тест хелпера проверяет передачу `isCurrent` и сохранение прежней записи при отмене; сбой обновления и рассинхронизация источников конфигурации остаются (F2–F3). | [Вызов из команды](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L285), [JVM-тест хелпера](../../../app-tv/src/test/kotlin/app/plasmatv/tv/remote/LibraryCommandsTest.kt#L52), M4. |
| REV-A60-5-2 P3-3, запись жанров перед стартом | Выполнено. `noteTitles` пропускает запись до инициализации языка, после неё проверяет переданный язык. | [Проверка языка](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsRepository.kt#L154), [JVM-тест](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/recommendations/RecommendationsLanguageSwitchTest.kt#L334), M5. |
| REV-SWITCH-PROMPT-LOADING-2 P2-1, зависшее окно восстановления после входа | Выполнено для `WAITING_RETRY` на JVM и для `WAITING_NETWORK` по условию в коде. Обе фазы выводят маршрут из `REFRESHING`; обязательный вопрос B2 определяется раньше по `INITIAL_CHOICE_REQUIRED`/состоянию маршрута. | [Ветки выбора и восстановления](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/SwitchWatcher.kt#L46), [JVM-тест](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt#L289), M6. |
| Нестабильность `PAUSED`/`IDLE` до возврата `connect()` | Коммит `803a3e05` меняет только тест. Проверки продолжения обмена и появления вопроса с нужной группой сохранены. | [Включение маршрута после connect](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/CloudSyncController.kt#L178), [проверки после входа](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt#L252), [вопрос во время работы](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt#L369). |

Два состояния в тесте имеют разных производителей. Worker публикует `PAUSED` или `IDLE` через планировщик, а контроллер выставляет `enabled` после возврата `RouteConnection.connect()`. `SwitchWatcher` принимает решение по ошибке и статусу маршрута, поэтому ожидание `enabled` не вводит этот флаг в условие показа. В тесте непрерывности окно переводится в загрузку до переподключения, а наблюдатель стартует с `Dispatchers.Unconfined` до запуска входа. Сохранились проверки отсутствия `HIDDEN`, появления нужной группы и молчаливого принятия доказанного потомка. [Планировщик](../../../core/sync/src/main/kotlin/app/plasmatv/core/sync/SyncScheduler.kt#L175) · [Обязательный выбор B2](../../22-sync-contract.md#файловые-облака-b2) · [Тесты B2](../../../app-tv/src/test/kotlin/app/plasmatv/tv/data/sync/SwitchWatcherTest.kt#L166).

## Находки

1. **P2 · ПОДТВЕРЖДЕНО (F1).** После сбоя EN карточка возобновляет загрузку RU-сезона через правильную конфигурацию. Другой читатель EN до окончания RU-загрузки заменяет экземпляр адаптера, `invalidateAll()` отменяет RU-запрос, а наблюдатель сезона пробрасывает отмену. После открытия шлюза делегата временная JVM-проба получила `expected season 2 Content after stale config failure, got Loading`. Уход отдельного читателя из single-flight работает корректно. Для закрытия случая при чтении другой конфигурации возобновлённый сезон должен дойти до результата или доступного повтора. [Возобновление](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt#L584) · [Замена адаптера](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CatalogAdapters.kt#L118) · [Инвалидация запросов](../../../core/catalog/src/main/kotlin/app/plasmatv/core/catalog/CachingCatalogProvider.kt#L144).
2. **P2 · ВЕРОЯТНО (F2).** После смены языка или прокси `settings.current()` может уже вернуть новую конфигурацию, пока параллельный коллектор ещё хранит старую. Сравнение отменяет запрос свежей конфигурации. При настоящей смене конфигурации во время загрузки отмена проходит тем же путём. Если профиль прежний, исключение выходит из `execute` и транспорт тоже его пробрасывает. Из-за необязательного блока расписания команда `library.continue` теряет весь типизированный результат, включая доступные позиции просмотра. Целевой критерий — согласованный снимок конфигурации и корректный ответ при её смене с сохранением отмены вызывающей корутины. Тест хелпера передаёт свой флаг и этого пути не исполняет. [Коллектор](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L108) · [Проверка и проброс](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L287) · [Обработка отмены](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L230) · [Транспорт](../../../remote/server/src/main/kotlin/app/plasmatv/remote/server/RemoteServer.kt#L175).
3. **P3 · ПОДТВЕРЖДЕНО (F3).** RU-запись расписания лежит в кеше, телефон запрашивает EN, обновление EN падает. `allowStale = true` сохраняет запасной результат при сбое. Фильтр языка применяется при проверке свежести, а запасная ветка возвращает `Show-ru`, что подтвердила временная JVM-проба. Целевой критерий — отдавать запасную запись только на запрошенном языке. [Хелпер телефона](../../../app-tv/src/main/kotlin/app/plasmatv/tv/remote/RemoteBackendImpl.kt#L704) · [Возврат запасного результата](../../../app-tv/src/main/kotlin/app/plasmatv/tv/data/recommendations/SeriesAiringCache.kt#L73).

## Мутации

На 2026-12-15 для каждой строки выполнялась команда `./gradlew :app-tv:testDebugUnitTest --tests '*<класс>*' --rerun` с указанным классом. Каждая правка снималась перед следующим запуском.

| Мутация | Класс | Код / время | Падение |
| --- | --- | --- | --- |
| M1: убрать `seasons.load(resumeSeason)` | `DetailsViewModelLanguageTest` | 1 / 11,67 с | 1/12, сезон 2 остался `Loading`. |
| M2: убрать `seasons.observeLoaded(committedSeason)` | `DetailsViewModelLanguageTest` | 1 / 4,27 с | 1/12, `S1E1-en-v1` вместо `v2`. |
| M3: убрать `ReleaseWhenUnused` из `stagedJob` | `DetailsViewModelLanguageTest` | 1 / 4,11 с | 2/12, счётчик отмены 0 вместо 1 в обоих сценариях закрытия. |
| M4: убрать передачу языка и `isCurrent` из `fetchRemoteAiring` | `LibraryCommandsTest` | 1 / 5,37 с | 1/5, `Show-ru` вместо `Show-en` в первой проверке. |
| M5: вернуть прежнюю проверку языка в `noteTitles` | `RecommendationsLanguageSwitchTest` | 1 / 4,91 с | 1/5, 0 запросов английских жанров вместо 1. |
| M6: вернуть `status?.phase != ProviderPhase.IDLE` | `SwitchWatcherTest` | 1 / 14,60 с | 1/11, ожидание снятия окна завершилось таймаутом 3000 мс. |

## Прогоны

| Дата | Команда | Код / время | Вывод |
| --- | --- | --- | --- |
| 2026-12-15 | `./gradlew :app-tv:testDebugUnitTest` | 0 / 17,11 с | `BUILD SUCCESSFUL`, результат тестовой задачи получен из кеша. |
| 2026-12-15 | `./gradlew :app-tv:testDebugUnitTest --tests '*review*Probe*' --rerun` | 1 / 4,61 с | F3: `Expected refresh error, but fallback returned Show-ru`. |
| 2026-12-15 | `./gradlew :app-tv:testDebugUnitTest --tests '*reviewProbeSeasonSurvivesCurrentConfigReader*' --rerun` | 1 / 2,63 с | F1: `expected season 2 Content after stale config failure, got Loading`. |
| 2026-12-15 | `./gradlew :app-tv:testDebugUnitTest --rerun :core:catalog:test --rerun` | 0 / 56,72 с | `BUILD SUCCESSFUL`. Выполнены 1237 тестов ТВ и 64 теста ядра каталога, включая 11 `SwitchWatcherTest` и 47 `CachingCatalogProviderTest`. Падений и пропусков нет. |

JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21.

## Сверка с отчётом автора

Красные сценарии воспроизведены обратными мутациями. Для M4 красный результат даёт первая проверка языка; второе утверждение о конфигурации проверено на исходном коде хелпера. Отдельная отмена при смене конкретной конфигурации в HTTP-команде остаётся за пределами этого теста. Объявленная безопасность общего запроса подтверждена в пределах одного экземпляра кеша. Отложенное вытеснение экземпляра влияет на восстановление сезона.

## Объём и ограничения

Эмулятор, скриншоты и визуальное сравнение исключены заданием. Физические ТВ, реальные облака и аккаунты → A02, не проверено. Авторский 30-кратный прогон под полной загрузкой CPU, отдельный переход в `WAITING_NETWORK` и расширенный гейт автора не повторялись. Временные мутации и пробы сняты. Изменён только этот отчёт.

## Открытые вопросы

Нет.
