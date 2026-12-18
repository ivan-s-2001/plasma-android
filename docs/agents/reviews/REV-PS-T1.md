# REV-PS-T1 — ревью Plasma Sync TV transport

Дата: 2026-12-07. Ветка: `contributor/w12-pst1`, HEAD `5c3b702` (автор codex).
База: `git merge-base HEAD main` = `311c5e07`. Дифф: 13 файлов, +843/−1 (`settings.gradle.kts`, `app-tv/build.gradle.kts`,
модуль `providers/sync/plasma-sync` — 4 исходника + тест + build + README, `app-tv` — discovery/controller/cursor-store/AppContainer, отчёт автора).

**Контекст:** файл задания `docs/agents/tasks/PS-T1.md` отсутствует (в `docs/agents/tasks/` есть только `PS-S1.md`);
критерии приёмки взяты из `docs/research/plasma-sync-server.md` §7–§8 (строка T1) и сверены с OpenAPI сервера
`../plasma-sync` (`099d8c3`). Это расхождение задания с фактом — см. раздел 8.

## 1. Вердикт

**Merge после правок.** Поведение соответствует API v1 и таблице ошибок §3.3 (сверено построчно), интеграционный обмен
воспроизведён против актуального сервера; но приёмка T1 по тестам не выполнена (2 из 6 сценариев отсутствуют, 9 из 10
мутаций выжили, включая проверку DNS-гейта) и повреждённый ответ сервера проводит необработанный `NoSuchElementException`
с путём в падение планировщика — находки P1/P2 ниже.

## 2. Критерии приёмки

| Пункт (research §7.1, §8 T1) | Статус | Где |
| --- | --- | --- |
| Модуль `:providers:sync:plasma-sync`, зависимости `:core:sync`, `:core:network` | выполнено | `providers/sync/plasma-sync/build.gradle.kts` |
| `PlasmaSyncClient`: HTTP v1, заголовки протокола/digest, `problem+json` → `SyncFailure`, отмена прерывает вызов | выполнено | `PlasmaSyncClient.kt`; тесты `PlasmaSyncTest.kt:36-65` (заголовок, Content-Digest, отмена long-poll) |
| `PlasmaSyncDataset`: inspect/block/readPackets/stage/commit, connect → SyncProvider (§3.5), проверка serverId | частично | `PlasmaSyncDataset.kt`; серверный `serverId` проверяется (`:24-30`), но повреждённая структура ответа — находка P2 (F2) |
| `PlasmaSyncProvider`: проверка адреса + `/v1/info`, mDNS-автопоиск, login, устройства/отзыв, destination | выполнено | `PlasmaSyncProvider.kt:40-80`; `PlasmaSyncDiscovery.kt` (сервис `_plasma-sync._tcp` совпадает с сервером `internal/discovery/mdns.go:46`) |
| Токен в `PrivateCredentialFile` (Keystore), `sync-plasma-grant.enc`, вне backup | выполнено | `AppContainer.kt:130-132`; `AndroidCredentialFile.kt:16` (`noBackupFilesDir`, Keystore-обёртка) |
| `PacketCursorStore` (`serverId, generation, seq`), потеря курсора безопасна | выполнено | `PlasmaSyncDataset.kt:7-17`; `RoomPacketCursorStore.kt` (DEVICE meta, повреждённый курсор → старт с нуля) |
| Фабрика `"plasma-sync"` в AppContainer, контроллер по образцу GoogleSyncController, восстановление при старте | выполнено | `AppContainer.kt:134-141, 166-171`; регистрация под `BuildConfig.PLASMA_SYNC_ENABLED` (по умолчанию false) |
| Приёмка: «потеря ACK и рестарт» (MockWebServer) | частично | только opt-in интеграционный тест (`PlasmaSyncTest.kt:123-125, 135-140`); MockWebServer-сценария нет |
| Приёмка: «обрыв страницы до сохранения курсора» | частично | только opt-in (`PlasmaSyncTest.kt:129-133`) |
| Приёмка: «конкурирующие публикации» | **не выполнено** | в модуле нет; в core — ген-барьер (`SyncCoreTest.kt:158`) и STALE_CHOICE (`:169`), но конфликт concurrent-публикаций на провайдере не проверяется нигде |
| Приёмка: `revoked` | выполнено | MockWebServer (`PlasmaSyncTest.kt:46`) + интеграция (`:149-154`: REAUTH_REQUIRED, vault очищен, long-poll закрыт) |
| Приёмка: «чужой serverId» | выполнено | MockWebServer (`PlasmaSyncTest.kt:74-80`) |
| Приёмка: «второй маршрут рядом с Drive» | **не выполнено** | тестов нет |
| Таблица ошибок §3.3 | выполнено | `PlasmaSyncClient.kt:124-134` сверена с §3.3 построчно (401/protocol_unsupported/bootstrap_required/410/generation_conflict/412/staging_expired/429/507/408/504/5xx/413/digest) |
| LAN без валидированного интернета (`requiresNetwork=false`) | выполнено | `PlasmaSyncDataset.kt:104`; тест утверждает (`PlasmaSyncTest.kt:32`) |

## 3. Находки

### F1. P1 | ПОДТВЕРЖДЕНО | приёмка T1 по тестам не выполнена; 9 из 10 мутаций выжили

`providers/sync/plasma-sync/src/test/.../PlasmaSyncTest.kt` (единственный файл тестов модуля до ревью).
Сценарий: приёмка T1 требует «JVM-тесты на MockWebServer: потеря ACK и рестарт, обрыв страницы до сохранения курсора,
конкурирующие публикации, revoked, чужой serverId, второй маршрут рядом с Drive». Фактически: MockWebServer покрывают
только таблицу ошибок, политику адресов и чужой serverId; «потеря ACK/рестарт» и «обрыв курсора» — только в opt-in
тесте с внешним бинарником (в `./gradlew test` по умолчанию пропускается, `skipped=1`); «конкурирующие публикации» и
«второй маршрут рядом с Drive» отсутствуют полностью. Мутации (раздел 5) показали, что дефолтный прогон не закрепляет
ключевую логику диффа: DNS-гейт приватных адресов (`PlasmaSyncClient.kt:36-38` — единственная защита от отправки
grant-запросов на публичный `http`-адрес), повтор QUOTA с `Retry-After` (`:100-102`), сверку `expectedServerId`
(`:55-58`), границу `seq <= cut.version` (`PlasmaSyncDataset.kt:59`), продвижение курсора (`:113`), `excludeOwn`
(`:112`), `identityChanged` (`:26`), валидацию сегмента (`:128`).
Свидетельство: таблица мутаций (раздел 5): убита только M4; прогоны — раздел 4.
Что исправить (критерий): добавить MockWebServer-сценарии приёмки T1 — минимум закрепляющие DNS-гейт (отрицательный
тест: DNS возвращает публичный адрес → INVALID_DATA) и повтор QUOTA с `Retry-After`; «конкурирующие публикации» и
«второй маршрут рядом с Drive» — добавить или вынести в T5 с явной пометкой в отчёте/дорожной карте.

### F2. P2 | ПОДТВЕРЖДЕНО | структурно повреждённый ответ сервера проводит `NoSuchElementException` вместо `SyncFailure(INVALID_DATA)` — путь в падение приложения

`PlasmaSyncDataset.kt:40` (`getValue("ancestors")`), `:57` (`getValue("items")`), `:60` (`getValue("packet")`),
`PlasmaSyncProvider.kt:43` (`getValue("protocols")`).
Сценарий: сервер в LAN (уже получивший пароль при входе) или несоблюдающий спецификацию отвечает на `GET /v1/dataset`
head без обязательного по OpenAPI поля `ancestors` → `inspect()` бросает `NoSuchElementException` → в `exchange()`
(`PlasmaSyncDataset.kt:121`) `exchangeError` не знает этот тип → `else -> throw e` (`Providers.kt:30`) → повторный
прогон через `exchangeOne` (`Providers.kt:20-21`) → необработанное исключение в корутине Worker планировщика
(`SyncScheduler.kt:131`, в `run()` нет catch) → `appScope` без `CoroutineExceptionHandler` (`AppContainer.kt:76`) →
на Android процесс падает. Тот же путь через `check()` при входе и через `loadCut/readPackets`.
Steelman: OpenAPI делает эти поля обязательными, эталонный сервер их всегда присылает, а `exchangeError` намеренно
пробрасывает «programmer errors». Опровержение: источник — внешний ввод (ответ сервера), а не ошибка программиста;
сам модуль всё остальное повреждённое данные мапит в `INVALID_DATA` (`PlasmaSyncDataset.kt:33-34, 37-38, 58-59, 67`;
`PlasmaSyncClient.kt:68, 95`), §3.3: «400 invalid … → INVALID_DATA, PAUSED»; несогласованность защиты создаёт достижимый
путь краша от вредоносного сервера.
Свидетельство: доказывающий тест (красный намеренно, отдельный коммит)
`PlasmaSyncMalformedResponseTest.headWithoutAncestorsFailsAsInvalidData`:
`java.util.NoSuchElementException: Key ancestors is missing in the map.` (BUILD FAILED; ожидался `SyncFailure(INVALID_DATA)`).
Что исправить (критерий): все структурные чтения полей ответа сервера — через `text()`/`jsonObject[]` с откатом в
`SyncFailure(INVALID_DATA)` (как уже сделано для `serverId`, `revision`, `blockCount`, `seq`); доказывающий тест
должен стать зелёным (или поведение осознанно принято владельцем и тест пересмотрен).

### F3. P3 | ПОДТВЕРЖДЕНО | `DiscoveredPlasmaSyncServer.version` не заполняется никогда

`PlasmaSyncDiscovery.kt:74` читает TXT-ключ `version`; сервер публикует в TXT только `protocol=1` и `serverId=`
(plasma-sync `internal/discovery/mdns.go:62`). Следствие: поле `version` всегда null, PS-T3 покажет пустую версию в
списке найденных серверов. Свидетельство: цитаты кода обеих сторон.
Что исправить (критерий): согласовать TXT-ключи между репозиториями или убрать поле из `DiscoveredPlasmaSyncServer`.

## 4. Прогоны

Все прогоны 2026-12-07, Linux amd64, JDK 21, Gradle 9.9.1; до добавления доказывающего теста (F2), если не указано иное.

| Команда | Код выхода | Время | Ключевой вывод |
| --- | --- | --- | --- |
| `./gradlew :providers:sync:plasma-sync:test` | 0 | 14.8 s | `tests="3" skipped="1" failures="0"` (интеграционный пропущен без бинарника) |
| `PLASMA_SYNC_TEST_BINARY=/tmp/rev-ps-t1-server ./gradlew :providers:sync:plasma-sync:test` | 0 | 8.1 s | `tests="3" skipped="0" failures="0"` — бинарник собран из сервера `099d8c3` (`/tmp/plasma-toolchain/go/bin/go build`) |
| `./gradlew test` | 0 | 36.0 s | `TOTAL tests=804 skipped=5 failures=0 errors=0` |
| `./gradlew :app-tv:assembleDebug` | 0 | 3.8 s | BUILD SUCCESSFUL; `BuildConfig.PLASMA_SYNC_ENABLED=false` |
| `./gradlew :app-tv:assembleDebug :app-tv:lintDebug -PplasmaSyncEnabled=true` | 0 | 4.1 s | BUILD SUCCESSFUL; `PLASMA_SYNC_ENABLED=true`; lint: 0 errors, 34 warnings (существующие, к диффу не относятся) |
| `./gradlew :providers:sync:plasma-sync:test --tests '*MalformedResponse*'` (после коммита F2) | ≠0 | 1.2 s | FAILED: `NoSuchElementException: Key ancestors is missing in the map.` — красный тест — доказательство F2 |
| `./gradlew :providers:sync:plasma-sync:test` (после добавления F2) | ≠0 | ~2 s | исходные 3 теста: `failures="0"`; красный только доказывающий тест |

## 5. Мутации

Правки точечные, по одной, откат `git checkout -- <файл>` после каждой; прогон — тесты модуля.

| # | Мутация | Результат |
| --- | --- | --- |
| M1 | Убрать повтор QUOTA с `Retry-After` (`PlasmaSyncClient.kt:101`) | ВЫЖИЛА |
| M2 | Отключить DNS-гейт приватности (`PlasmaSyncClient.kt:36`) | ВЫЖИЛА |
| M3 | Не сверять `expectedServerId` из `/v1/info` (`PlasmaSyncClient.kt:55`) | ВЫЖИЛА |
| M4 | (контроль) 507 больше не QUOTA (`PlasmaSyncClient.kt:130`) | УБИТА — `protocolUnknownFieldsDigestErrorsAndCancellation` |
| M5 | Снять ограничение `seq <= cut.version` (`PlasmaSyncDataset.kt:59`) | ВЫЖИЛА |
| M6 | Не сохранять ревизию пустой головы в `emptyRevision` (`PlasmaSyncDataset.kt:36`) | ВЫЖИЛА |
| M7 | `excludeOwn=false` вместо `true` в exchange (`PlasmaSyncDataset.kt:112`) | ВЫЖИЛА |
| M8 | Убрать `identityChanged()` из `checked()` (`PlasmaSyncDataset.kt:26`) | ВЫЖИЛА |
| M9 | Ослабить `segment()` до `[^/]{1,128}` (`PlasmaSyncDataset.kt:128`) | ВЫЖИЛА |
| M10 | Курсор не продвигается (сохранять `after` вместо `result.first`, `PlasmaSyncDataset.kt:113`) | ВЫЖИЛА |

Итог: 1/10 убита. Рабочее дерево после мутаций проверено `git status` — чисто (кроме untracked `node_modules/`,
`package.json`, `pnpm-lock.yaml`, существовавших до ревью).

## 6. Визуальная проверка

Не применима: дифф не содержит UI-экранов и макетов (изменены только транспорт, DI и не-UI контроллер).

## 7. Честность отчёта автора (`docs/checks/2026-12-02-ps-t1.md`)

| Заявление | Факт |
| --- | --- |
| «804 JVM-теста, 0 падений, 4 skip» | Подтверждается: `./gradlew test` → 804, 0 failures; 5 skip без бинарника, 4 — с ним (интеграционный выполняется) |
| «3/3 plasma-sync против настоящего Go-сервера» | Подтверждается ревьюером: сборка `099d8c3`, 3 теста, 0 skip, 0 failures |
| Автор тестировал против сервера `9c2df9b`; актуальный `099d8c3` | Расхождение не критично: `git diff 9c2df9b..099d8c3` — только `openapi_test.go` (+85 строк тестов сервера); прогон на `099d8c3` прошёл |
| Токен `sync-plasma-grant.enc`, Keystore, вне backup | Подтверждается: `AppContainer.kt:132`, `AndroidCredentialFile.kt:16` |
| DNS-гейт «http только приватные адреса» | Код есть (`PlasmaSyncClient.kt:36-38`), но тестовым прогоном не закреплён (M2 выжила) — см. F1 |
| «Поздний ответ старого grant не удаляет новые credentials» | Подтверждается кодом: `PlasmaSyncProvider.kt:59-64` (`grant !== expected`), токен-лямбда со ссылкой на grant (`:67-69`) |
| 401 → REAUTH_REQUIRED, очистка vault | Подтверждается: `PlasmaSyncClient.kt:103`, интеграционный тест `PlasmaSyncTest.kt:149-154` |

Расхождений «отчёт ≠ факт» не найдено.

## 8. Вопросы (без доказательства) и вне объёма

- `watchChanges` (`PlasmaSyncDataset.kt:90-99`) не повторяется при временных ошибках: любой `SyncFailure` завершает
  foreground-наблюдение; комментарий «Polling remains fallback» (`PlasmaSyncController.kt:41`) неточен — прогресс
  планировщика событийный, не периодический (`SyncScheduler.kt:59-65`). Продакшн-вызовов пока нет (PS-T3): PS-T3 должен
  владеть повтором или оборачивать `watchChanges`. Также `:96` `text("revision").toLong()` — `NumberFormatException` на
  нечисловом значении (тот же класс, что F2, но без вызывающего пути).
- Файл задания `docs/agents/tasks/PS-T1.md` отсутствует; критерии взяты из research §7–§8. Расхождение задания с
  фактом — зафиксировать в задании/диспатче.
- Вне объёма: UI (PS-T3/T4), эмулятор и физический ТВ, задачи T2–T5, модуль google-drive, серверный репозиторий.

## 9. Что не проверено

- Реальный mDNS-поиск на сети (NsdManager недоступен в JVM-тестах; проверена только совместимость имени сервиса и
  фильтра адресов по коду).
- Поведение при публичном `http`-адресе вживую — DNS-гейт проверялся только чтением кода и мутацией (M2).
- 507 «storage full» и лимиты квоты — только через MockWebServer/таблицу ошибок; реальный переполненный сервер не
  поднимался.
- Аппаратный прогон, эмуляторы — не выполнялись (условие A02/R1.HW по AGENTS.md).
- Доказывающий тест F2 оставлен красным намеренно (доказательство); зелёный прогон модуля — только после исправления
  кода автором.