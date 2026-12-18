# REV-A60-1 — ревью счётчиков и single-flight поиска раздач

Ревьюер: Claude (автор — Codex). Дата: 2026-12-14. Объём: `git diff main...HEAD` ветки `contributor/a60-1-torrent-search`, коммиты `277352f`…`c2e4214`. Контракт: [A60-AUDIT, «План миграции» шаги 1–2](../reports/A60-AUDIT.md#план-миграции), задание `19-a60-1`, отчёт автора [A60-1](../reports/A60-1.md).

## 1. Вердикт

**Merge после правок (малых).** P0 и P1 нет: отмена, ключи, Retry, TTL, hedge, телефон+ТВ и панель плеера работают по контракту и подтверждены мутациями. Остаются один P2 по поведению (панель теряет повторное использование выдачи «Смотреть») и один P2 по тестам счётчиков.

## 2. Критерии приёмки

| Пункт контракта | Статус | Где |
| --- | --- | --- |
| Счётчики: каталог, поиск раздач, stats TorrServer, транспорт; hit/miss/join/stale/error/cancel | выполнено | `NetworkCounters.kt:12-58`, `CachingCatalogProvider.kt` (`measure`), `DefaultSearchCoordinator.kt:278-318`, `TorrServerEngine.kt` (`stats`), `httpEvents` `NetworkCounters.kt:60-91` |
| Только категория и длительность; лог `PlasmaNet` только debug | выполнено | `record` пишет `"<операция> <исход> <мс>"`; `log` задаётся под `BuildConfig.DEBUG` (`AppContainer.kt`, `init`) |
| Тест: секрет и запрос не попадают в метки | частично | есть только для каталога (`CachingCatalogProviderTest`, `search metrics…`); для поиска раздач, HTTP и stats нет — находка P2-2 |
| Single-flight на запрос к серверу | выполнено | `DefaultSearchCoordinator.kt:82-96, 278-318`; тест `concurrent readers share one call…` |
| Ограниченная свежесть, пустой короче | выполнено | `:403-404` (60 с / 5 с); тесты `nonempty answer expires…` (граница 59 999/60 000), `expired empty pinned answer…` (5 000) |
| «Повторить поиск» — refresh мимо кеша | выполнено | `:293-299`; тест `empty answers across both groups… until explicit retry`; панель: `PanelReleaseSearch.kt` (`retries.map { true }`) |
| Отмена, когда ушёл последний подписчик, включая проигравшие hedge | выполнено | `:311-316`; тесты `transport is cancelled only when the last subscriber leaves`, `phone and TV share…` |
| Гонка, пулы, статусы сохранены | выполнено | race/recheck изменены только передачей `refresh`; существующие hedge-тесты зелёные |
| Пробы аудита → обычные тесты | выполнено | `SearchCoordinatorTest.kt` (`concurrent readers…`, `expired empty…`) |
| Независимая отмена, телефон+ТВ, смена адреса/ключа, пустой и повтор | выполнено | 7 новых тестов в `SearchCoordinatorTest`, в т.ч. `late result with old server address or credential…` |
| Панель: Retry — отдельное событие; фильтр/details не перезапускают сеть; тест со счётчиком | выполнено | `PanelReleaseSearch.kt`, `PlaybackChoicePanel.kt:80-92`; `PanelReleaseSearchTest` (1 запрос на 3 смены фильтра, +1 refresh на Retry) |
| TTL предложен с обоснованием | выполнено | A60-1.md, «Свежесть выдачи» |

## 3. Находки

| Важность | Вердикт | file:line | Сценарий → результат | Свидетельство | Что исправить |
| --- | --- | --- | --- | --- | --- |
| P2 | ВЕРОЯТНО | `app-tv/.../ui/CatalogViewModels.kt:520-524` | «Смотреть» нашёл раздачи, видео идёт 2 часа, пользователь открывает вкладку «Раздачи» в панели. До diff: `picker.results` возвращался без сети (`main:CatalogViewModels.kt:520`, `if (!force && pickSearch == …) picker.results?.let { return it }`). Теперь: `coordinatedSearch` → после 60 с живой запрос; если сервер недоступен, панель показывает «Не удалось загрузить раздачи» вместо уже известного списка. Удалено и `playerRequest` (дедуп), это покрывает single-flight, но повторное использование `picker.results` не заменено ничем и не упомянуто в отчёте. | Сравнение `git show main:…CatalogViewModels.kt` (стр. 497, 520) с HEAD; `picker.results` остаётся только на `:502`. Не воспроизведено (UI/эмулятор вне задания). | Решить явно: либо вернуть использование результата «Смотреть» для того же `id/options` без refresh, либо записать изменение поведения (запрос после TTL, отказ при офлайне) в отчёт и docs/32. |
| P2 | ПОДТВЕРЖДЕНО | `core/network/.../NetworkCounters.kt:46,84`, `DefaultSearchCoordinator.kt:288`; `core:network` без тестов | Мутации m8 (`CANCEL`→`ERROR` в `measure`) и m9 (`JOIN`→`MISS` в `attempt`) выжили: `:core:catalog:test :core:torrent-search:test :engine:torrserver:test` — exit 0. `httpEvents` не покрыт вовсе (`:core:network:test NO-SOURCE`). Тест отсутствия секрета есть только для каталога. | Таблица мутаций ниже, логи `m8/m9`. | Тесты: JOIN и CANCEL в поиске раздач (счётчик по `snapshot()`), исход `httpEvents` на MockWebServer, отсутствие запроса/ключа в сообщениях поиска. |
| P3 | ВЕРОЯТНО | `DefaultSearchCoordinator.kt:298` | Retry (`refresh=true`) удаляет годную запись из кеша до результата. Если обновление упало или отменено, прежняя выдача потеряна: следующий обычный поиск идёт в сеть, а не к кешу. | Код: `cache.remove(key)` до создания `Flight`. | Удалять запись при успешном ответе, а не до него (по желанию). |
| P3 | ПОДТВЕРЖДЕНО | `:67-72`, `:84` | Мутации m5 (убрать `baseUrl` из ключа) и m7 (убрать `flights[key] === this@Flight` перед записью в кеш) выжили. Смена адреса/ключа реально защищена идентичностью `provider` (`SearchServerAdapters.endpoints` создаёт новый адаптер при смене типа/URL/ключа). Корректно, но поле `baseUrl` и проверка — мёртвая страховка без теста. | m5/m7 exit 0. | Оставить как есть либо убрать; не блокирует. |

Опровергнутые гипотезы (не находки):
- Гонка «подписчик ушёл между созданием `Flight` и `await`»: между ними нет точек приостановки; `--subscribers` в `finally` всегда парный. Опровергнуто чтением `:278-318` и тестом отмены (m1, m2 валят тесты).
- Исключение провайдера в `async` валит `appScope`: `appScope` — `SupervisorJob` + `CoroutineExceptionHandler` (`AppContainer.kt:86`); исключение уходит подписчикам через `await`.
- `CancellationException` проглатывается: `measure` перебрасывает её (`NetworkCounters.kt:44-47`), `searchEndpoint` ловит только `TorrentSearchException`, `releaseResult` в панели перебрасывает.
- Задержка победителя из-за `cancelAndJoin(NonCancellable)` у проигравших: `coroutineScope` и до diff ждал детей; отличие только если транспорт не отменяется кооперативно — для OkHttp-провайдеров отменяется (A60-1: MockWebServer подтвердил).
- Утечка URL, query, ключа в метки: `record` принимает только enum; сообщение — `"<operation> <outcome> <ms>ms"`.

## 4. Прогоны

| Дата | Команда | Код · время | Итог |
| --- | --- | --- | --- |
| 2026-12-14 | `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` (гейт, один раз) | 0 · 15,3 с | `BUILD SUCCESSFUL`. Тестовые задачи в основном `FROM-CACHE` (кеш сборки по идентичным входам автора); реально выполнялся `:remote:server:test` (прошёл). APK собран, lint: 0 errors, 44 warnings (`lint-results-debug.txt`). |
| 2026-12-14 | `:core:torrent-search:test :core:catalog:test :app-tv:testDebugUnitTest --rerun` после мутаций | 0 · 56 с | Дерево чистое, тесты выполнены заново, зелёные. |
| 2026-12-14 | `:remote:server:test --tests '*connected devices follow*' --rerun` ×5 | 0, 0, 0, 0, 0 · 1,4–2,3 с | Таймаут автора не воспроизведён. |

Сумма XML-результатов после прогона: 1092 теста, 5 пропущено, 0 падений (у автора — 1117; расхождение 25 не объяснено, возможно разный набор модулей/устаревшие XML).

**WebSocket-таймаут.** `:remote:server` не зависит от других модулей проекта (`remote/server/build.gradle.kts`) и не затронут diff (`git diff main...HEAD -- remote` пуст). Тест `connected devices follow open sockets…` (`RemoteServerTest.kt:187`) ждёт через `withTimeout(3000)` реальные сокеты; под полной параллельной загрузкой Gradle это флак уже в `main`. Хуже не стало: в гейте проходит, изолированно ×5 проходит. Не находка, вне объёма.

## 5. Мутации

| № | Мутация | Результат |
| --- | --- | --- |
| m1 | не отменять транспорт при уходе последнего подписчика (`if (cancel)` → `if (false)`) | убита: 3 теста (`transport is cancelled only when the last subscriber leaves`, два hedge-теста) |
| m2 | отменять при уходе любого подписчика (`== 0` → `>= 0`) | убита: `phone and TV share…`, `transport is cancelled only when…` |
| m3 | Retry не обходит кеш (`!refresh && fresh` → `fresh`) | убита: `empty answers across both groups… until explicit retry` |
| m4 | TTL пустого 5 с → 60 с | убита: `expired empty pinned answer is fetched again` |
| m5 | убрать `baseUrl` из `CacheKey` | ВЫЖИЛА (защиту даёт `provider`), P3 |
| m6 | Retry в панели без refresh (`retries.map { true }` → `false`) | убита: `PanelReleaseSearchTest` |
| m7 | запись в кеш без проверки `flights[key] === this@Flight` | ВЫЖИЛА, P3 |
| m8 | `measure`: `CANCEL` → `ERROR` | ВЫЖИЛА, P2 |
| m9 | `attempt`: `JOIN` → `MISS` | ВЫЖИЛА, P2 |

Все правки откатывались `git checkout -- <файл>`; после прогона `git status` чист.

## 6. Визуальная проверка

Не выполнялась (эмулятор исключён заданием). Фокус после «Повторить поиск» в панели (`PlaybackChoicePanel.kt:195-218`: кнопка появляется при пустом ответе, фокус запрашивается только без `sourceOptions`; при Retry список становится `null`, кнопка исчезает и возвращается) — не проверен.

## 7. Честность отчёта автора

| Заявление | Факт |
| --- | --- |
| Гейт exit 0, повтор после первого падения WebSocket-теста | Подтверждено: у меня exit 0; таймаут не воспроизвёлся (§4). |
| Lint 0 errors, 44 warnings | Подтверждено (`lint-results-debug.txt`). |
| 1117 тестов, 5 пропущено | Пропущено 5 совпало; общее число у меня 1092 — не объяснено (P3, вопрос). |
| TTL 60 с / 5 с, LRU 32, ошибки не кешируются | Подтверждено кодом и тестами; ошибки (`Outcome.Failed`) в кеш не попадают. |
| «Совпадающие ожидания учитываются как `join`» | Верно в коде, но тестом не закреплено (m9). |
| Изменения панели перечислены в п. 3 отчёта | Отказ от `picker.results`/`playerRequest` в отчёте не упомянут (P2-1). |

## 8. Вопросы и вне объёма

- Вопрос: нужно ли, чтобы Retry сохранял прежнюю выдачу при сбое обновления (P3 `:298`)?
- Вне объёма: флак `RemoteServerTest.kt:187` под нагрузкой (`withTimeout(3000)`), в `main` существует.

## 9. Что не проверено

Эмулятор и ТВ (фокус, logcat `PlasmaNet`, частота запросов в сеансе), реальные серверы поиска и облака — не использовались. Работа телефона через реальный `RemoteBridge` проверена только фейком в `SearchCoordinatorTest`. Расхождение 1092/1117 не разобрано. Гейт выполнен один раз, тесты в нём в основном из кеша сборки; отдельные модули перезапущены `--rerun` (§4).
