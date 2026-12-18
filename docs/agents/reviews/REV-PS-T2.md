# REV-PS-T2 — ревью настроек и runtime Plasma Sync (PS-T2)

Дата: 2026-12-07. Объект: `53cdfd5` «feat(sync): integrate Plasma Sync settings and scheduler ownership», дифф `5c3b702..HEAD` (28 файлов, +407/−35; ветка `contributor/w12-pst2`). Основания: [исследование Plasma Sync](../../research/plasma-sync-server.md) §7.2/§7.3/§8, отчёт автора [`docs/checks/ps-t2.md`](../../checks/ps-t2.md), [AGENTS.md](../../../AGENTS.md). Файла задания `docs/agents/tasks/PS-T2.md` нет (см. «Вопросы»); критерии восстановлены по исследованию и отчёту автора. Код не изменялся: мутации внесены по одной и откачены (`git checkout --`), в конце ревью дерево чистое; создан только этот отчёт.

**Вердикт: merge после правок.** Реализация соответствует исследованию: нормализованный SHARED-адрес без user info/query/fragment с частной сетью для `http`, токен только в Keystore, единственный watcher принадлежит SyncScheduler, пароль — одноразовое действие пульта. Но тесты не ловят ключевую логику диффа: 4 из 6 точечных мутаций выжили (PST2-1), и строка реестра `sync.plasma.url`, прямо предписанная §7.2 исследования, отсутствует в [22-sync-contract.md](../../22-sync-contract.md) (PST2-2).

## 1. Критерии приёмки

| Критерий (источник) | Результат | Место |
| --- | --- | --- |
| `sync.plasma.url` SHARED: нормализация, без user info/query/fragment, `http://` только когда все адреса резолвятся в loopback/RFC1918/link-local/ULA (§7.2) | выполнено | `PlasmaSyncSettings.kt:8-19`; `SettingsRepository.kt:348-350,509-511`; `SettingsValidation.kt:40-41`; тест `PlasmaSyncSettingsTest.kt:10-20` (мутация M1 убита) |
| Ключ в `SharedSchema.settings` (§7.2, строка T2) | выполнено | `Protocol.kt:113`; `SharedAddressTest.kt:25-28` |
| Правка реестра [22 → «Реестр данных v1»] (§7.2, строка T2) | **не выполнено** — файл не тронут диффом, grep `sync.plasma` → 0 совпадений | `docs/22-sync-contract.md:14-45` — находка PST2-2 |
| Токен — DEVICE secret в Keystore (`sync-plasma-grant.enc`, вне backup); SettingsRepository не принимает его запись (§7.2) | выполнено по коду, **но не покрыто тестами** (мутация M2 выжила) | `SettingsRepository.kt:347,508` (require-фильтры); `AppContainer.kt:130-131` (vault) |
| `secret.set` пароля → один login, пароль не пишется в хранилище; схема отдаёт `set=false`, токен из схемы исключён (§7.2, отчёт автора) | выполнено | `RemoteSettingsHandler.kt:138-143,175`; тест `RemoteSettingsTest.kt:68-81` |
| Долгий login не удерживает mutex снимков настроек (отчёт автора) | выполнено | `RemoteSettingsHandler.kt:81-83` — `secret.set` PLASMA_PASSWORD и `search.servers.test` диспетчеризуются вне `mutex` |
| Единственный watcher маршрута принадлежит SyncScheduler; пауза, ошибка обмена, потеря сети, detach и shutdown отменяют его (отчёт автора, §7.3) | выполнено по коду, путь ошибки **не покрыт** (мутация M4 выжила) | `SyncScheduler.kt:105-114,131,138,158,162`; тест `SyncSchedulerTest.kt:11-27` (только старт/wake/удаление) |
| Ошибка watcher не вызывает быстрый цикл; опрос остаётся fallback (§7.3) | выполнено | `SyncScheduler.kt:112` (`delay(60_000)` перед wake); обмен — `SyncScheduler.kt:140-159` |
| Смена SHARED-адреса очищает grant и не пересылает его новому серверу (§7.2, отчёт автора) | выполнено по коду; прогон probe автором — не перезапущен (нет устройства) | `PlasmaSyncController.kt:41-46`; `AppContainer.kt:170-174` |
| Регистрация без `plasmaSyncEnabled`/BuildConfig-флага (отчёт автора) | выполнено | `app-tv/build.gradle.kts` (−1 строка); grep `PLASMA_SYNC_ENABLED` по исходникам → 0 |
| Адрес не дублируется локально; удаление SHARED-записи не восстанавливает локальную копию (отчёт автора) | выполнено | `SettingsRepository.kt:532` (`it.address && it != PLASMA_URL` исключён из локального хранения); `SettingsRepository.kt:367-368` (setRemote удаляет локальные копии адресных ключей); чтение только из shared-значений (`SettingsRepository.kt:450`) |
| Ошибки/офлайн (§7.3): статус маршрута без URL/токенов; OFFLINE — обычное состояние LAN-сервера | выполнено | `ProviderStatus` (`SyncScheduler.kt:16-28`) не содержит URL/токенов; `PlasmaSyncDataset.kt:102-105` (`requiresNetwork = false`); `SyncCoreTest.kt:10-21` (передача/удаление адреса через независимые маршруты) |
| Приёмка T3: `./gradlew test`, сборка (§8) | выполнено — см. раздел 3 | — |

## 2. Находки

### PST2-1 — P1 | ПОДТВЕРЖДЕНО | тесты не ловят ключевую логику диффа: 4 из 6 мутаций выжили

Места: `SettingsRepository.kt:347,508`; `ApplicationSettingsStore.kt:32-44`; `SyncScheduler.kt:158`; `PlasmaSyncDataset.kt:90-98`.

Дифф заявлен как «integrate Plasma Sync settings and **scheduler ownership**», то есть владелец long-poll и защита токена — его центральная механика. Ни одна из них не покрыта тестами:

1. **M2 — guard токена/пароля.** Убран `require(PLASMA_PASSWORD !in values && PLASMA_TOKEN !in values)` в `setRemote` (`SettingsRepository.kt:347`) и `setAll` (`:508`) → все 504 теста app-tv зелёные (exit 0, 7 с). Регрессия в любом будущем рефакторинге тихо позволит записать DEVICE-токен через общие настройки (SHARED/wire-контракт) — нарушение §7.2 («токен — DEVICE secret, Keystore»). Причина: `RemoteSettingsTest` работает с фейковым `Store`, обходящим `SettingsRepository`; тестов, конструирующих `SettingsRepository` с этими ключами, нет.
2. **M3 — отображение статуса.** Перестановка ветвей `invalidCredentials` ↔ `unreachable` в `plasmaState` (`ApplicationSettingsStore.kt:38-39`) → все 504 теста зелёные (exit 0, 4 с). Сценарий: сервер отклонил учётные данные (revoked) — телефон показывает «unreachable» вместо «invalid credentials» и наоборот; статус — единственный сигнал пользователю о состоянии SYNC (§7.3).
3. **M4 — watcher при ошибке обмена.** `updateWatcher(error == null)` → `updateWatcher(true)` (`SyncScheduler.kt:158`) → `:core:sync:test` зелёные (exit 0, 1 с, задача выполнена без UP-TO-DATE). Сценарий: при retryable-ошибке (OFFLINE) watcher не отменяется и продолжает long-poll параллельно с бэкоффом планировщика (лишние запросы каждые 60 с через `SyncScheduler.kt:112`); на фатальной ошибке лишняя попытка запускается до отмены на `:138`. Новый тест `SyncSchedulerTest.kt:11-27` проверяет только старт, wake и удаление — путь ошибки не достигается.
4. **M5 — пустое тело long-poll (204).** Убран пропуск `if (bytes.isEmpty()) continue` (`PlasmaSyncDataset.kt:94`) → `:providers:sync:plasma-sync:test` зелёные (exit 0, 2 с). Сервер возвращает 204 по истечении тихого окна long-poll (`pollTimeout` ≤ 25 с, `PlasmaSyncClient.kt:44`) — это нормальное состояние простоя маршрута. Без пропуска каждый 204 даёт `decode(empty)` → `SyncFailure(INVALID_DATA)` (`PlasmaSyncClient.kt:137-138`) → watcher умирает, цикл «ошибка → 60 с → wake → обмен → перезапуск» вместо стабильного long-poll. Мутированная строка предшествует диффу, но именно этот дифф делает SyncScheduler единственным продакшн-вызывающим `watchChanges` (`PlasmaSyncController.watchChanges` удалён диффом; grep `.watchChanges(` по `app-tv/src/main` → 0). Opt-in black-box тест не спасает: он завершается до 204-таймаута и пропускается без `PLASMA_SYNC_TEST_BINARY` (`PlasmaSyncTest.kt:85-86`; в прогоне ревью 3/3, skipped=0 — 204-путь не достигнут).

Steelman автора: добавлено пять новых тестов, они убивают 2 из 6 мутаций (M1 — гейт частного адреса, M6 — одноразовый пароль); black-box против реального Go-сервера прошёл (3/3, перезапущен в этом ревью). Но чек-лист 3.6 требует, чтобы тест падал при поломке проверяемой логики; guard токена, жизненный цикл watcher при ошибке и отображение статуса — ключевая логика этого коммита, и она не под тестами.

Критерий исправления: тесты, падающие на каждой из M2–M5: `setAll`/`setRemote` отклоняют `PLASMA_TOKEN`/`PLASMA_PASSWORD`; `plasmaState` даёт корректный `ConnectionReason` для каждой ветви AUTHORIZED (нет маршрута/DISABLED, AUTHORIZATION, иная ошибка, успех); watcher отменяется после обмена с ошибкой; `watchChanges` переживает пустое тело (204) без ошибки.

### PST2-2 — P2 | ПОДТВЕРЖДЕНО | строка `sync.plasma.url` отсутствует в реестре данных v1

Место: [`docs/22-sync-contract.md`](../../22-sync-contract.md):14-45 («Реестр данных v1»); требование — [`plasma-sync-server.md`](../../research/plasma-sync-server.md):246 (§7.2).

§7.2 для ключа `sync.plasma.url` прямо указывает: «Новый ключ реестра: правка [22 → реестр] и `SharedSchema.settings` в задаче T2». Часть `SharedSchema.settings` выполнена (`Protocol.kt:113`), но реестр диффом не тронут: grep `sync.plasma` по `docs/22-sync-contract.md` → 0 совпадений (и на HEAD, и на базе `5c3b702`). Строки нет и для DEVICE-токена (`sync-plasma-grant.enc`) — в реестре есть строки «OAuth tokens» и «tmdb.credential, torrserver.password», плазменного токена нет. Новый SHARED-ключ — часть wire-контракта; AGENTS.md «Определение готово»: «При изменении публичного контракта/решения документы обновлены».

Steelman (нюансы, не отменяющие находку): (а) `tmdb.proxyUrl` — тоже SHARED-адрес — в реестре также отсутствует, то есть реестр уже отстаёт от кода; (б) строка T2 в §8 — документарная задача (реестр, требования self-hosted, 14 Q7, 28; приёмка «ссылки проверены check-links.py»), а коммит выполняет интеграцию приложения (аналог T3) — строку реестра теоретически оставили на отдельный документарный коммит. Однако задача озаглавлена PS-T2, и первый пункт отчёта автора начинается со слова «Реестр и SettingsRepository…», то есть реестр заявлен как часть работы; выполнимой частью требования (§7.2) является и правка реестра, и `SharedSchema.settings` — выполнена только вторая.

Критерий исправления: добавить в таблицу «Реестр данных v1» строки `sync.plasma.url` (SHARED, адрес без user info/query/fragment, как `torrserver.url`; DEVICE-копия не хранится) и токен устройства (DEVICE secret, Keystore `sync-plasma-grant.enc`, вне backup), либо явно зафиксировать в отчёте/дорожной карте, что правка реестра оставлена на отдельную документарную задачу.

## 3. Прогоны

Все прогоны 2026-12-07, локальное время UTC. Зелёная база частично UP-TO-DATE/FROM-CACHE (полный прогон автора 2026-12-02); прогоны мутаций принудительно выполняли задачи (`--rerun`, задачи без маркера UP-TO-DATE в логах).

| Команда | Код выхода | Время | Ключевые строки |
| --- | --- | --- | --- |
| `./gradlew cleanTest test` | 0 | 18.3 s | 305 тестов, все модули |
| `./gradlew test :app-tv:testDebugUnitTest --rerun` (финал, чистое дерево) | 0 | 5.2 s | BUILD SUCCESSFUL; 504 теста app-tv, 0 failures (XML) |
| `./gradlew :app-tv:assembleDebug` | 0 | 2.3 s | BUILD SUCCESSFUL |
| `./gradlew :app-tv:assembleDebugAndroidTest` | 0 | 1.2 s | BUILD SUCCESSFUL — `PlasmaSyncProbe` компилируется |
| `./gradlew :app-tv:lintDebug` | 0 | 8.1 s | BUILD SUCCESSFUL |
| `pnpm --dir remote-web test` | 0 | 10.79 s | 365 passed (26 файлов) |
| `pnpm --dir remote-web build` | 0 | 3.4 s | production-сборка (TS-компиляция `SecretField.tsx`) |
| `python3 docs/agents/check-links.py docs/24-sync-runtime.md providers/sync/plasma-sync/README.md` | 0 | 0.02 s | без вывода |
| `git diff --check` | 0 | <1 s | без вывода |
| `/tmp/plasma-toolchain/go/bin/go build -C ../plasma-sync -o /tmp/opencode/pst2-server ./cmd/plasma-sync` | 0 | 3.0 s | бинарник сервера собран ревьюером |
| `PLASMA_SYNC_TEST_BINARY=/tmp/opencode/pst2-server ./gradlew :providers:sync:plasma-sync:test --rerun` | 0 | 6.9 s | 3/3, skipped=0 — black-box против реального Go-сервера: обмен, идемпотентный commit, обрыв сохранения курсора, рестарт/восстановление, wake long-poll, отзыв с AUTHORIZATION |

## 4. Мутации

Правки внесены по одной, после прогона откачены (`git checkout --`); дерево чистое (git status — только предсуществующие untracked `node_modules/`, `package.json`, `pnpm-lock.yaml`, не тронуты).

| № | Место | Мутация | Результат |
| --- | --- | --- | --- |
| M1 | `PlasmaSyncSettings.kt:16` | гейт частного адреса для `http`: условие `addresses.isEmpty() || addresses.any { !privateAddress(it) }` → `addresses.isEmpty()` | **УБИТА**: `PlasmaSyncSettingsTest.normalizationAndPrivateHttp` (exit 1, 14 s; «504 tests completed, 1 failed», AssertionError `PlasmaSyncSettingsTest.kt:17` — `http://8.8.8.8` принят) |
| M2 | `SettingsRepository.kt:347,508` | убраны require-фильтры `PLASMA_PASSWORD`/`PLASMA_TOKEN` в `setRemote` и `setAll` | **ВЫЖИЛА**: exit 0, 7 s, 504 теста app-tv |
| M3 | `ApplicationSettingsStore.kt:38-39` | перестановка ветвей `invalidCredentials` ↔ `unreachable` в `plasmaState` | **ВЫЖИЛА**: exit 0, 4 s, 504 теста app-tv |
| M4 | `SyncScheduler.kt:158` | `updateWatcher(error == null)` → `updateWatcher(true)` | **ВЫЖИЛА**: exit 0, 1 s, `:core:sync:test` выполнен |
| M5 | `PlasmaSyncDataset.kt:94` | убран пропуск `if (bytes.isEmpty()) continue` (204 long-poll) | **ВЫЖИЛА**: exit 0, 2 s, `:providers:sync:plasma-sync:test` выполнен; black-box не достигает 204 |
| M6 | `logic.ts:159-164` | удалено одноразовое удаление пароля после `secret.set` | **УБИТА**: «forgets the one-shot Plasma Sync password even when login fails» (exit 1, 11 s; 1 failed \| 364 passed) |

## 5. Визуальная проверка

Не применима: дифф не содержит экранов и макетов. TV-экран не менялся (отчёт автора: «TV-экран не менялся»); `remote-web/.../SecretField.tsx` — одна строка (`local(props.field.label, language())`, `language()` импортирован, production-сборка компилируется), поведение покрыто vitest; эмулятор недоступен (`adb devices` — устройств нет, 2026-12-07). Пункты 3.9 чек-листа не проверялись.

## 6. Честность отчёта автора

| Заявление отчёта (`docs/checks/ps-t2.md`) | Факт |
| --- | --- |
| app-tv 504 теста, 0 failures (строка 19) | подтверждено: 504 в XML, 0 failures |
| `pnpm --dir remote-web test`: 26 файлов, 365 тестов (строка 20) | подтверждено: 365 passed, 26 файлов |
| `check-links.py` exit 0 (строка 23) | подтверждено (0.02 s) |
| `git diff --check` exit 0 (строка 24) | подтверждено |
| `:app-tv:assembleDebugAndroidTest` в финальной команде (строка 19) | подтверждено: exit 0 |
| probe на эмуляторе: INSTRUMENTATION_CODE 0, mdnsFound, loginAndKeystoreRestore, addressEditClearsDeviceGrant (строка 22) | **не перезапущено**: устройств нет в среде ревью; скрипт `tools/check-plasma-sync.py` существует и компилируется; сценарий «адрес → login → grant» подтверждён чтением кода (`PlasmaSyncProbe.kt:38-41`, `PlasmaSyncController.kt:41-46`) |
| «Адрес не дублируется локально» (строка 9) | подтверждено кодом: `SettingsRepository.kt:532,367-368` |
| «Долгий login не удерживает mutex снимков» (строка 11) | подтверждено: `RemoteSettingsHandler.kt:81-83` |
| «Единственный watcher принадлежит SyncScheduler; ошибка не вызывает быстрый цикл» (строка 12) | подтверждено кодом; путь ошибки не покрыт тестами — PST2-1 (M4) |
| «Реестр и SettingsRepository: …» (строка 9) | SettingsRepository подтверждён; правка реестра [22] не выполнена — PST2-2 |
| Версии инструментов: JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, Node 24.15.0, pnpm 12.5.1 (строка 31) | согласуется с AGENTS.md (Node/pnpm) и прогонами |

Расхождений «заявлено ≠ выполнено» в проверяемой части не найдено; пробел в реестре учтён в PST2-2.

## 7. Вопросы (без доказательства) и вне объёма

- Файла задания `docs/agents/tasks/PS-T2.md` нет (среди PS-задач в каталоге только `PS-S1.md`); критерии восстановлены по §7.2/§7.3/§8 исследования и отчёту автора. Строка T2 в §8 — документарная задача с приёмкой «ссылки проверены check-links.py», тогда как коммит выполняет интеграцию приложения (аналог T3). Если PS-T2 в дорожной карте означает иной объём, это не отражено в файле задания; на вердикт не влияет (PST2-2 фиксирует сам пробел в реестре).
- Вне объёма: находки REV-PS-T1 (тесты/мутации, NoSuchElementException на повреждённом ответе, поле version) — дифф не затрагивает соответствующие места (`PlasmaSyncClient.decode` не менялся).
- Вне объёма: untracked-файлы в корне репозитория (`node_modules/`, `package.json`, `pnpm-lock.yaml`) — предсуществуют ревью.

## 8. Что не проверено

- Прогон probe на эмуляторе и взаимодействие с сервером через него: `adb devices` пуст (2026-12-07), эмулятор в PATH отсутствует. JVM black-box против Go-сервера перезапущен (3/3) — это не заменяет эмуляторный сценарий (mDNS, Instrumentation, Keystore на устройстве).
- Физический ТВ (Google TV, 4K HDR), читаемость с дивана, HDR/DV/AFR — этап A02 (AGENTS.md).
- Реальные аккаунты Google Drive/OneDrive/Яндекс Диск — автором не проверялись, дифф эти провайдеры не трогает.
- Сравнение TV UI с макетами ±4 dp — TV-экран в диффе не менялся.
- Live-провайдеры каталога/поиска (TMDB, JacRed, TorrServer) — переменные окружения не заданы, тесты пропускаются (AGENTS.md).
- Состояния UI-тоasts/диалогов телефона для новых ошибок Plasma Sync (`CONFIRMATION_REQUIRED`, `UNAUTHORIZED`, `UNREACHABLE`) — веб-форма не запускалась в браузере (автор: «Ручной прогон в мобильном браузере… не выполнялся»).

## 9. Изменённые файлы (ревью)

Только `docs/agents/reviews/REV-PS-T2.md`.

---

## 10. Повторное ревью (REV2-PS-T1-T2)

Дата: 2026-12-07. Объект: HEAD `0bb1972` ветки `contributor/w12-pst2` (PS-T1 + FIX-PS-T1 + PS-T2 + FIX-PS-T2), дифф от merge-base с `main` (`f4a4d5a`): 48 файлов, +2273/−21. Объём: закрытие находок F1–F3 ([REV-PS-T1](REV-PS-T1.md)) и PST2-1/PST2-2 этого ревью; повтор прогонов, мутаций, проверка слияния с `main`; обязательный эмуляторный сценарий `tv34` против локально собранного plasma-sync. Код не изменялся: мутации внесены по одной и откачены (`git checkout --`), в конце дерево чистое; создан только этот раздел.

**Вердикт: merge.** Все пять находок закрыты и перезапущены: 14/14 мутаций убраны (ранее 1/10 и 2/6), повреждённый ответ сервера даёт `SyncFailure(INVALID_DATA)` вместо `NoSuchElementException`, версия discovery заполняется из TXT/`/v1/info`, строки реестра `sync.plasma.url` и DEVICE-токена на месте, слияние с `main` без конфликтов (`git merge-tree` exit 0). Новых находок нет.

### 10.1 Закрытие находок

| Находка | Статус | Свидетельство |
| --- | --- | --- |
| F1 (P1) приёмка T1 по тестам | закрыто | 10/10 мутаций убраны (§10.3); дефолтные JVM-тесты покрывают приёмку: потеря ACK/рестарт `lostCommitAckIsRecoveredAfterRestartUsingTheSameStaging`, обрыв курсора `interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence`, конкурирующие публикации `competingPublicationsOnlyCommitTheFirstHead`, revoked/чужой serverId `realServerExchangeRestartLongPollAndRevocation`, `addressPolicyAndIdentityMismatch`, `mismatchedInfoInvalidatesGrantBeforeAuthenticatedRequest`, второй маршрут рядом с Drive `DriveDatasetTest.plasmaSyncAsSecondRouteKeepsDriveGenerationAndIndependentReceipts` |
| F2 (P2) `NoSuchElementException` на повреждённом ответе | закрыто | `PlasmaSyncMalformedResponseTest.headWithoutAncestorsFailsAsInvalidData` проходит; структурные чтения идут через хелперы (`field/text/array/record/string/nonNegativeLong`), бросающие `SyncFailure(INVALID_DATA)` (`PlasmaSyncClient.kt`) |
| F3 (P3) `version` discovery никогда не заполняется | закрыто | `PlasmaSyncDiscovery.kt:103-113`: TXT `version` в приоритете, иначе `GET /v1/info` через `check` с таймаутом 1 с и сверкой `serverId`, обрезка 40; тесты `PlasmaSyncDiscoveryTest` (3, включая `unavailableInfoLeavesVersionUnknown`) |
| PST2-1 (P1) мутации M2–M5 выжили | закрыто | 4/4 убраны (§10.3): `PlasmaSyncSecretGuardTest` (2 теста), `PlasmaConnectionReasonTest.authorizedFollowsTheRoute`, `SyncSchedulerTest.failedExchangeStopsWatcherUntilRetrySucceeds`, `PlasmaSyncTest.quietLongPollKeepsWatching` |
| PST2-2 (P2) реестр без `sync.plasma.url` | закрыто | [`22-sync-contract.md`](../../22-sync-contract.md):44-45 — строки `sync.plasma.url` (SHARED, без user info/query/fragment, `http://` только частная сеть) и «Токен устройства Plasma Sync» (DEVICE secret, Keystore `sync-plasma-grant.enc`, вне backup) |

### 10.2 Критерии приёмки

| Критерий | Результат | Место |
| --- | --- | --- |
| JVM-тесты приёмки T1 (§8 исследования): ACK/рестарт, обрыв курсора, конкурирующие публикации, revoked, чужой serverId, второй маршрут с Drive | выполнено, все в дефолтном прогоне | см. §10.1 строка F1 |
| Повреждённые/неполные ответы сервера → `SyncFailure(INVALID_DATA)`, не программная ошибка | выполнено | `PlasmaSyncClient.kt` хелперы; `headWithoutAncestorsFailsAsInvalidData` |
| Discovery-версия: TXT приоритет, `/v1/info` с 1 с таймаутом, сверка serverId, неизвестная версия при недоступности | выполнено | `PlasmaSyncDiscovery.kt:103-113`; `PlasmaSyncDiscoveryTest.kt:16-30` |
| Guard DEVICE-секрета в `setRemote`/`setAll` | выполнено и покрыто | `SettingsRepository.kt:355,520`; тесты 2/2 (M2 убита обеими ветками) |
| Статус маршрута: AUTHORIZATION → invalidCredentials, иная ошибка → unreachable | выполнено и покрыто | `ApplicationSettingsStore.kt:22-26`; `PlasmaConnectionReasonTest` |
| Watcher отменяется после обмена с ошибкой и перезапускается после успеха | выполнено и покрыто | `SyncScheduler.kt:158`; `failedExchangeStopsWatcherUntilRetrySucceeds` |
| 204 long-poll не убивает watcher | выполнено и покрыто | `PlasmaSyncDataset.kt:95`; `quietLongPollKeepsWatching` |
| Реестр v1: SHARED-адрес и DEVICE-токен | выполнено | `22-sync-contract.md:44-45` |
| Слияние с `main` без конфликтов | выполнено | `git merge-tree --write-tree main HEAD` → exit 0, дерево `9b00460`, список конфликтов пуст |

### 10.3 Мутации (повтор, по одной, откат после каждой)

| Мутация | Задача Gradle | Вердикт | Упавший тест |
| --- | --- | --- | --- |
| T1-M1 убрать повтор QUOTA с Retry-After | `:providers:sync:plasma-sync:test` | УБИТА (exit 1, 9.9 с) | `quotaWithRetryAfterWaitsAndRetriesOnlyOnce` |
| T1-M2 отключить DNS-гейт приватности | то же | УБИТА (4.3 с) | `httpRejectsMixedPrivateAndPublicDnsAnswersBeforeSendingRequest` |
| T1-M3 не сверять `expectedServerId` | то же | УБИТА (4.3 с) | `mismatchedInfoInvalidatesGrantBeforeAuthenticatedRequest` |
| T1-M4 507 больше не QUOTA (контроль) | то же | УБИТА (3.8 с) | `protocolUnknownFieldsDigestErrorsAndCancellation` |
| T1-M5 снять границу `seq <= cut.version` | то же | УБИТА (4.3 с) | `packetBeyondCutIsRejectedBeforeDelivery` |
| T1-M6 не сохранять ревизию пустой головы | то же | УБИТА (3.3 с) | `competingPublicationsOnlyCommitTheFirstHead` |
| T1-M7 `excludeOwn=false` в exchange | то же | УБИТА (3.9 с) | `interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence` |
| T1-M8 убрать `identityChanged()` | то же | УБИТА (5.0 с) | `addressPolicyAndIdentityMismatch` |
| T1-M9 ослабить regex сегмента до `[^/]{1,128}` | то же | УБИТА (3.8 с) | `generationCannotInjectQueryDelimitersIntoPacketRequest` |
| T1-M10 курсор не продвигается | то же | УБИТА (3.7 с) | `interruptedCursorSaveReplaysPageAndLaterExchangeUsesSavedSequence` |
| T2-M2 убраны оба `require` PLASMA_* | `:app-tv:testDebugUnitTest` | УБИТА (9.8 с) | `PlasmaSyncSecretGuardTest.setAllRejectsPlasmaPasswordAndToken` (+ `setRemote…`) |
| T2-M3 перестановка ветвей статуса | `:app-tv:testDebugUnitTest` | УБИТА (6.5 с) | `PlasmaConnectionReasonTest.authorizedFollowsTheRoute` |
| T2-M4 `updateWatcher(true)` | `:core:sync:test` | УБИТА (2.9 с) | `SyncSchedulerTest.failedExchangeStopsWatcherUntilRetrySucceeds` |
| T2-M5 убрать пропуск 204 | `:providers:sync:plasma-sync:test` | УБИТА (3.4 с) | `PlasmaSyncTest.quietLongPollKeepsWatching` |

Итого 14/14 УБИТА против 1/10 (REV-PS-T1 §5) и 2/6 (REV-PS-T2 §4). После батарея `git status` чист (только предсуществующие untracked-файлы).

### 10.4 Прогоны (2026-12-07, ревьюер)

| Команда | Код выхода, время | Результат |
| --- | --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` | 0, 4.5 с | BUILD SUCCESSFUL (202 up-to-date); по XML 875 тестов, 0 failures, 0 errors, 5 skipped |
| `./gradlew :app-tv:testDebugUnitTest --rerun` | 0, 4 с | свежий прогон app-tv: 528 тестов, 0 падений, 0 пропусков |
| `PLASMA_SYNC_TEST_BINARY=<go-бинарник 4a9a03c> ./gradlew :providers:sync:plasma-sync:test --rerun` | 0, 7 с | 13 тестов, 0 skipped (black-box с реальным сервером, включая 204-путь) |
| `git merge-tree --write-tree main HEAD` | 0 | без конфликтов |
| `go build -o <bin> ./cmd/plasma-sync` (репозиторий `../plasma-sync`) | 0 | сервер собран для black-box и probe |
| `adb -s emulator-5608 shell am instrument -w -e address http://10.0.2.2:18099/ -e password <внешний> app.plasmatv.tv.debug.test/…PlasmaSyncProbe` | INSTRUMENTATION_CODE 0 | `loginAndKeystoreRestore=true`, `addressEditClearsDeviceGrant=true`, `mdnsFound=false` (сервер запущен с `PLASMA_SYNC_MDNS=false`; см. §10.7) |
| `adb -s emulator-5608 emu kill` | 0 | экземпляр остановлен |

### 10.5 Эмулятор и визуальная проверка

`tv34` (port 5608, `-no-window -no-snapshot`), установка `app-tv-debug.apk` и androidTest-APK: `Success`. Скриншоты глазами: главный экран, «Настройки», раздел «Синхронизация», шит «Добавить провайдера». Строки Plasma Sync в TV-UI нет — PS-T3 не начата (дорожная карта), это не дефект диффа; TV-экраны диффом не менялись, сравнение ±4 dp неприменимо. Фокус виден и единственный (Google Диск), OneDrive/Яндекс Диск показаны приглушёнными «Скоро», иконки-облака соответствуют смыслу. После probe: crash-буфер пуст, `FATAL` в logcat нет.

### 10.6 Честность отчётов автора

| Заявление | Факт |
| --- | --- |
| FIX-PS-T1: «поймано 10 из 10» | подтверждено: повтор 10/10, те же тесты |
| FIX-PS-T2: M2–M5 убраны | подтверждено: 4/4 |
| FIX-PS-T2: 875 тестов, 0 failures, 5 skipped | подтверждено: XML-сводка и свежий `:app-tv:testDebugUnitTest --rerun` (528/0) |
| FIX-PS-T2: black-box 13/0 skipped с Go-сервером | подтверждено; прогон прошёл и против более свежего сервера (4a9a03c) |
| FIX-PS-T2: «эмулятор не запускался» | честное ограничение; в этом ревью probe запущен и прошёл |
| FIX-PS-T1: «репозиторий сервера остался на 099d8c3» | на момент отчёта так; репозиторий сейчас на 4a9a03c, black-box и probe проходят и против него |
| FIX-PS-T2: lint «0 ошибок, 35 предупреждений» | `lintDebug` exit 0; предупреждения построчно не аудитировались — не находка |

### 10.7 Вопросы (без доказательства) и вне объёма

- `mdnsFound=false` в probe — ожидаемо (`PLASMA_SYNC_MDNS=false` и QEMU user-mode NAT); живой DNS-SD в LAN и два AVD — T5.
- `PlasmaSyncSecretGuardTest` опирается на `sun.misc.Unsafe` и имя поля `ioDispatcher`: на JDK 21 работает и убивает M2, но сломается при переименовании поля — автор это фиксирует в отчёте; на поддержке можно оставить комментарий в коде.
- Вне объёма: untracked-файлы в корне (`node_modules/`, `package.json`, `pnpm-lock.yaml`) — предсуществуют ревью.

### 10.8 Что не проверено

- Физический ТВ (Google TV, 4K HDR), читаемость с дивана — A02.
- Реальный mDNS в LAN, обмен двух эмуляторов, живой Google Drive/OneDrive/Яндекс Диск — T5/отдельные прогоны.
- Веб-форма телефона в браузере (тоны/диалоги новых ошибок) — не запускалась.